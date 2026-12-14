package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HandlerType;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Loading a sheet by id (an id never used before starts an empty sheet) and changing its today.
 * The sheet's today is the only "current date" in the app: use {@link #today(Connection, String)}
 * wherever a decision or a default depends on the date, never the real clock.
 */
public final class SheetController {

    private SheetController() {
    }

    public record TodayChange(String today) {
    }

    public static void load(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ensure(c, id, user);
            ctx.json(view(c, id));
        }
    }

    /**
     * The figures of the sheet's descendants (its children, the sheets naming it as their parent, their
     * children, and so on), added up: how many people they have, and their due-totals and
     * overdue-totals, each as that sheet shows it; with the sheet's own figures too. While the sheet is
     * shown as of a date, every sheet of the tree is read as it stood at the end of that day, with that
     * date as its today; the tree itself is the one it is now.
     */
    public static void descendants(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        LocalDate asOf = AsOf.date();
        // the sheet's own figures, as of the date while one is shown
        Rollup.Snapshot own;
        try (Connection c = Database.dataSource().getConnection()) {
            ensure(c, id, user);
            own = Rollup.snapshot(c, id);
        }
        AsOf.live();
        List<String> sheets;
        try (Connection c = Database.dataSource().getConnection()) {
            sheets = descendantsOf(c, id);
        }
        int people = 0;
        java.math.BigDecimal due = java.math.BigDecimal.ZERO.setScale(2);
        java.math.BigDecimal overdue = java.math.BigDecimal.ZERO.setScale(2);
        for (String sheet : sheets) {
            Rollup.Snapshot s = asOf == null ? liveSnapshot(sheet) : AsOf.readAsOf(sheet, asOf, () -> liveSnapshot(sheet));
            people += s.people().size();
            due = due.add(s.dueTotal());
            overdue = overdue.add(s.overdueTotal());
        }
        ctx.json(Map.of("peopleCount", people, "dueTotal", due.setScale(2).toPlainString(),
                "overdueTotal", overdue.setScale(2).toPlainString(),
                "ownPeopleCount", own.people().size(), "ownDueTotal", own.dueTotal().toPlainString(),
                "ownOverdueTotal", own.overdueTotal().toPlainString()));
    }

    /** A sheet's figures, read through the data source as this thread is served now. */
    private static Rollup.Snapshot liveSnapshot(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return Rollup.snapshot(c, sheet);
        }
    }

    /**
     * Every person, over the sheet and every other sheet of its tree, whose name or an alias contains
     * the typed text {@code q} (case ignored; blank: everyone), one line per person as
     * {@code <sheet id> <name> (<grade in force today>) <due-total>}: the sheet's own people first in list order, then the other
     * sheets' people by sheet id (each sheet's in its list order). Read as the sheets stand now.
     */
    public static void search(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        String q = ctx.queryParam("q");
        String text = q == null ? "" : q.trim().toLowerCase(java.util.Locale.ROOT);
        AsOf.live();
        try (Connection c = Database.dataSource().getConnection()) {
            ensure(c, id, user);
            List<String> others = new ArrayList<>(treeSheets(c, id));
            others.remove(id);
            java.util.Collections.sort(others);
            List<String> sheets = new ArrayList<>(List.of(id));
            sheets.addAll(others);
            List<String> lines = new ArrayList<>();
            for (String sheet : sheets) {
                Map<Long, List<String>> aliases = PersonAliases.bySheet(c, sheet);
                Map<Long, List<PersonGrades.GradeFrom>> grades = PersonGrades.bySheet(c, sheet);
                java.time.LocalDate today = today(c, sheet);
                for (Map.Entry<Long, Rollup.Figures> e : Rollup.snapshot(c, sheet).people().entrySet()) {
                    Rollup.Figures f = e.getValue();
                    boolean match = f.name().toLowerCase(java.util.Locale.ROOT).contains(text)
                            || aliases.getOrDefault(e.getKey(), List.of()).stream()
                                    .anyMatch(a -> a.toLowerCase(java.util.Locale.ROOT).contains(text));
                    if (match) {
                        String grade = PersonGrades.on(grades.getOrDefault(e.getKey(), List.of()), today);
                        lines.add(sheet + " " + f.name() + (grade == null ? "" : " (" + grade + ")") + " "
                                + (f.dueTotal() == null ? "n/a" : f.dueTotal().setScale(2).toPlainString()));
                    }
                }
            }
            ctx.json(Map.of("lines", lines));
        }
    }

    /** The sheet's descendants, nearest first; the sheet itself is never one of them. */
    static List<String> descendantsOf(Connection c, String id) throws SQLException {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(id));
        for (int i = -1; i < out.size(); i++) {
            String at = i < 0 ? id : out.get(i);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM PUBLIC.sheet WHERE parent_id = ? ORDER BY id")) {
                ps.setString(1, at);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (seen.add(rs.getString(1))) {
                            out.add(rs.getString(1));
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * Archive the sheet; only a steward may (403). An archived sheet stays visible and every
     * change to it is refused, archiving it again included (see {@link #refuseArchived}).
     */
    public static void archive(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        Database.inTransaction(c -> {
            ensure(c, id, user);
            if (!SettingsController.roleOf(c, id, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can archive the sheet");
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET archived = TRUE WHERE id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            Audit.change("SHEET_ARCHIVED", id, user);
            ctx.json(view(c, id));
        });
    }

    /**
     * Before every change to a sheet: an archived sheet refuses it (423 Locked). Bulk actions are
     * let through and count every selected claim as refused.
     */
    public static void refuseArchived(Context ctx) throws SQLException {
        if (ctx.method() == HandlerType.GET || ctx.method() == HandlerType.HEAD
                || ctx.method() == HandlerType.OPTIONS) {
            return;
        }
        String[] parts = ctx.path().split("/");
        // /api/sheets/{id}/...
        if (parts.length < 5 || parts[parts.length - 1].startsWith("bulk-")) {
            return;
        }
        String sheet = URLDecoder.decode(parts[3], StandardCharsets.UTF_8).trim();
        if (sheet.isEmpty()) {
            return;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            if (isArchived(c, sheet)) {
                throw new HttpResponseException(HttpStatus.LOCKED.getCode(), "The sheet is archived");
            }
        }
    }

    /** Whether the sheet is archived; a sheet never used is not. */
    static boolean isArchived(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    public static void setToday(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        TodayChange body = ctx.bodyAsClass(TodayChange.class);
        LocalDate today = parseDate(body == null ? null : body.today());
        Database.inTransaction(c -> {
            ensure(c, id, user);
            Rollup.Snapshot before = Rollup.snapshot(c, id);
            LocalDate was = today(c, id);
            // the day being left: each person's due-total as it stood, before the change takes effect
            if (!today.equals(was)) {
                Rollup.auditSnapshot(c, id, user, was, before);
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setString(2, id);
                ps.executeUpdate();
            }
            // a change of today lets go of every claim's editor lock
            if (!today.equals(was)) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = NULL WHERE sheet_id = ?")) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                }
            }
            // periods past their grace days close, then the figures it moved (no record of its own)
            PeriodController.autoClose(c, id, user);
            Rollup.audit(c, id, user, before);
            ctx.json(view(c, id));
        });
    }

    /** The sheet's today: the date every date-dependent rule and default date uses. */
    public static LocalDate today(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    return rs.getDate(1).toLocalDate();
                }
            }
        }
        throw new BadRequestResponse("Unknown sheet");
    }

    /** Create the sheet if it has never been used; a new sheet's today is the real date. */
    static void ensure(Connection c, String id, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }
        try (PreparedStatement ins = c.prepareStatement(
                "MERGE INTO sheet (id, created_by, today) KEY (id) VALUES (?, ?, ?)")) {
            ins.setString(1, id);
            ins.setString(2, user);
            ins.setDate(3, Date.valueOf(LocalDate.now()));
            ins.executeUpdate();
        }
        AsOf.started(c, id);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            throw new BadRequestResponse("A date is required");
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
    }

    private static Map<String, Object> view(Connection c, String id) throws SQLException {
        String parent = parent(c, id);
        return Map.of("id", id, "today", today(c, id).toString(), "archived", isArchived(c, id),
                "parent", parent == null ? "" : parent);
    }

    /** How many levels up a rate is looked for: the parent, its parent, and its parent's parent. */
    static final int MAX_ANCESTORS = 3;

    /** Whether a sheet exists: it has been loaded. */
    static boolean exists(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * The sheet the sheet names as its parent, or null when none. The parent is not dated: it is read
     * as it stands now, also while the sheet is shown as of a date.
     */
    static String parent(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent_id FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's ancestors, nearest first: its parent, the parent's parent, up to {@link #MAX_ANCESTORS} levels. */
    static List<String> ancestors(Connection c, String id) throws SQLException {
        List<String> out = new ArrayList<>();
        String at = id;
        while (out.size() < MAX_ANCESTORS) {
            at = parent(c, at);
            if (at == null || at.equals(id) || out.contains(at)) {
                break;
            }
            out.add(at);
        }
        return out;
    }

    /** The sheet the sheet was cloned from, or null when it is not a clone. */
    static String clonedFrom(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cloned_from FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The sheets a grade's rate is looked for on when the sheet has none of its own in force, nearest
     * first: its ancestors (see {@link #ancestors}); then, for a clone, the sheet it was cloned from,
     * that sheet's ancestors, its own source, and so on. A sheet is listed once.
     */
    static List<String> rateSources(Connection c, String id) throws SQLException {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(id));
        for (String at = id; at != null; at = clonedFrom(c, at)) {
            if (!at.equals(id)) {
                if (!seen.add(at)) {
                    break;
                }
                out.add(at);
            }
            for (String ancestor : ancestors(c, at)) {
                if (seen.add(ancestor)) {
                    out.add(ancestor);
                }
            }
        }
        return out;
    }

    /** Whether naming {@code candidate} as the sheet's parent would make the sheet its own ancestor. */
    static boolean wouldCycle(Connection c, String id, String candidate) throws SQLException {
        Set<String> seen = new HashSet<>();
        String at = candidate;
        while (at != null && seen.add(at)) {
            if (at.equals(id)) {
                return true;
            }
            at = parent(c, at);
        }
        return false;
    }

    /**
     * Every sheet of the sheet's tree, the sheet itself included: the tree's root (the sheet's topmost
     * ancestor) and all of the root's descendants.
     */
    static List<String> treeSheets(Connection c, String id) throws SQLException {
        String root = id;
        Set<String> seen = new HashSet<>(Set.of(id));
        for (String at = parent(c, id); at != null && seen.add(at); at = parent(c, at)) {
            root = at;
        }
        List<String> out = new ArrayList<>(List.of(root));
        out.addAll(descendantsOf(c, root));
        if (!out.contains(id)) {
            out.add(id);
        }
        return out;
    }
}
