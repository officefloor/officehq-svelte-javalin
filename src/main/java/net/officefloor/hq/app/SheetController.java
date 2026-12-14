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
        Breakdown ownBreakdown;
        List<Map<String, Object>> ownMembers;
        try (Connection c = Database.dataSource().getConnection()) {
            ensure(c, id, user);
            own = Rollup.snapshot(c, id);
            ownBreakdown = breakdown(c, id, own);
            ownMembers = members(c, id, own);
        }
        AsOf.live();
        List<String> sheets;
        try (Connection c = Database.dataSource().getConnection()) {
            sheets = descendantsOf(c, id);
        }
        int people = 0;
        java.math.BigDecimal due = java.math.BigDecimal.ZERO.setScale(2);
        java.math.BigDecimal overdue = java.math.BigDecimal.ZERO.setScale(2);
        Breakdown tree;
        try (Connection c = Database.dataSource().getConnection()) {
            tree = new Breakdown(RetiredGrades.all(c, id));
        }
        List<Map<String, Object>> members = new ArrayList<>();
        for (String sheet : sheets) {
            SheetFigures f = asOf == null ? liveFigures(sheet) : AsOf.readAsOf(sheet, asOf, () -> liveFigures(sheet));
            Rollup.Snapshot s = f.snapshot();
            people += s.people().size();
            due = due.add(s.dueTotal());
            overdue = overdue.add(s.overdueTotal());
            tree.add(f.breakdown());
            members.addAll(f.members());
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("peopleCount", people);
        out.put("dueTotal", due.setScale(2).toPlainString());
        out.put("overdueTotal", overdue.setScale(2).toPlainString());
        out.put("gradeDueTotals", tree.gradeDueTotalsJson());
        out.put("statusCounts", tree.statusCounts);
        out.put("overdueCount", tree.overdueCount);
        out.put("ownPeopleCount", own.people().size());
        out.put("ownDueTotal", own.dueTotal().toPlainString());
        out.put("ownOverdueTotal", own.overdueTotal().toPlainString());
        out.put("ownGradeDueTotals", ownBreakdown.gradeDueTotalsJson());
        out.put("ownStatusCounts", ownBreakdown.statusCounts);
        out.put("ownOverdueCount", ownBreakdown.overdueCount);
        out.put("members", members);
        out.put("ownMembers", ownMembers);
        ctx.json(out);
    }

    /**
     * Another sheet's summary due-total per grade, for comparing this sheet with it: {@code exists} false
     * (and no totals) when no sheet has that id; looking does not create it. While a sheet is shown as of
     * a date, the other sheet is read as it stood at the end of that day. It reads; it records nothing.
     */
    public static void gradeTotals(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String id = sheetId(ctx);
        LocalDate asOf = AsOf.date();
        AsOf.live();
        try (Connection c = Database.dataSource().getConnection()) {
            if (!exists(c, id)) {
                ctx.json(Map.of("exists", false, "gradeDueTotals", Map.of()));
                return;
            }
        }
        SheetFigures f = asOf == null ? liveFigures(id) : AsOf.readAsOf(id, asOf, () -> liveFigures(id));
        ctx.json(Map.of("exists", true, "gradeDueTotals", f.breakdown().gradeDueTotalsJson()));
    }

    /** The claim statuses, in the order the figures list them. */
    private static final List<String> STATUSES = List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "VOID", "REVIEW");

    /** A sheet's figures with its breakdown by grade and by status. */
    private record SheetFigures(Rollup.Snapshot snapshot, Breakdown breakdown, List<Map<String, Object>> members) {
    }

    /**
     * The sheet's people as the consolidated figures need them, in list order: each one's due-total
     * (null: n/a), overdue-total, settled-total, open-total, cut total and the names they go by (name, then aliases).
     */
    private static List<Map<String, Object>> members(Connection c, String sheet, Rollup.Snapshot snapshot)
            throws SQLException {
        Map<Long, List<String>> aliases = PersonAliases.bySheet(c, sheet);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<Long, Rollup.Figures> e : snapshot.people().entrySet()) {
            Rollup.Figures f = e.getValue();
            List<String> names = new ArrayList<>(List.of(f.name()));
            names.addAll(aliases.getOrDefault(e.getKey(), List.of()));
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("dueTotal", f.dueTotal() == null ? null : f.dueTotal().setScale(2).toPlainString());
            m.put("overdueTotal", f.overdueTotal().setScale(2).toPlainString());
            m.put("settledTotal", f.settledTotal().toPlainString());
            m.put("openTotal", f.openTotal().toPlainString());
            m.put("cutTotal", f.cutTotal().toPlainString());
            m.put("names", names);
            out.add(m);
        }
        return out;
    }

    /**
     * Per grade: the due-totals of the people on it on the sheet's today (retired people left out,
     * n/a as no figure) added up; per status: the count of claims in it.
     */
    private static final class Breakdown {
        final Map<String, java.math.BigDecimal> gradeDueTotals = new java.util.LinkedHashMap<>();
        final Map<String, Integer> statusCounts = new java.util.LinkedHashMap<>();
        /** How many overdue claims count, over the sheet's people. */
        int overdueCount;

        Breakdown() {
            this(SettingsController.GRADES);
        }

        Breakdown(List<String> grades) {
            for (String g : grades) {
                gradeDueTotals.put(g, java.math.BigDecimal.ZERO.setScale(2));
            }
            for (String s : STATUSES) {
                statusCounts.put(s, 0);
            }
        }

        void add(Breakdown other) {
            other.gradeDueTotals.forEach((g, v) -> gradeDueTotals.merge(g, v, java.math.BigDecimal::add));
            other.statusCounts.forEach((s, n) -> statusCounts.merge(s, n, Integer::sum));
            overdueCount += other.overdueCount;
        }

        Map<String, String> gradeDueTotalsJson() {
            Map<String, String> out = new java.util.LinkedHashMap<>();
            gradeDueTotals.forEach((g, v) -> out.put(g, v.setScale(2).toPlainString()));
            return out;
        }
    }

    /** The sheet's breakdown by grade and by status, from its snapshot. */
    private static Breakdown breakdown(Connection c, String sheet, Rollup.Snapshot snapshot) throws SQLException {
        Breakdown out = new Breakdown(RetiredGrades.all(c, sheet));
        LocalDate today = today(c, sheet);
        Map<Long, List<PersonGrades.GradeFrom>> grades = PersonGrades.bySheet(c, sheet);
        Map<Long, LocalDate> retired = PersonController.retiredBySheet(c, sheet);
        for (Rollup.Figures f : snapshot.people().values()) {
            out.overdueCount += f.overdueCount();
        }
        for (Map.Entry<Long, Rollup.Figures> e : snapshot.people().entrySet()) {
            if (retired.containsKey(e.getKey()) || e.getValue().dueTotal() == null) {
                continue;
            }
            String grade = PersonGrades.on(grades.getOrDefault(e.getKey(), List.of()), today);
            if (grade != null && out.gradeDueTotals.containsKey(grade)) {
                out.gradeDueTotals.merge(grade, e.getValue().dueTotal(), java.math.BigDecimal::add);
            }
        }
        for (List<ClaimController.Claim> claims : ClaimController.bySheet(c, sheet).values()) {
            for (ClaimController.Claim claim : claims) {
                out.statusCounts.computeIfPresent(claim.status(), (s, n) -> n + 1);
            }
        }
        return out;
    }

    /** A sheet's figures and breakdown, read through the data source as this thread is served now. */
    private static SheetFigures liveFigures(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            Rollup.Snapshot s = Rollup.snapshot(c, sheet);
            return new SheetFigures(s, breakdown(c, sheet, s), members(c, sheet, s));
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
            List<String> lines = new ArrayList<>();
            for (String sheet : treeSheetsFrom(c, id)) {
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

    /**
     * Every person of the sheet's tree, one row per person as {@code [sheet id, name, grade in force on
     * that sheet's today (blank: none), due-total (n/a: none)]}: the sheet's own people first in list
     * order, then the other sheets' people by sheet id (each sheet's in its list order). Read as the
     * sheets stand now. It reads; it records nothing.
     */
    public static void treeExport(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        AsOf.live();
        try (Connection c = Database.dataSource().getConnection()) {
            ensure(c, id, user);
            List<List<String>> rows = new ArrayList<>();
            for (String sheet : treeSheetsFrom(c, id)) {
                Map<Long, List<PersonGrades.GradeFrom>> grades = PersonGrades.bySheet(c, sheet);
                java.time.LocalDate today = today(c, sheet);
                for (Map.Entry<Long, Rollup.Figures> e : Rollup.snapshot(c, sheet).people().entrySet()) {
                    Rollup.Figures f = e.getValue();
                    String grade = PersonGrades.on(grades.getOrDefault(e.getKey(), List.of()), today);
                    rows.add(List.of(sheet, f.name(), grade == null ? "" : grade,
                            f.dueTotal() == null ? "n/a" : f.dueTotal().setScale(2).toPlainString()));
                }
            }
            ctx.json(Map.of("rows", rows));
        }
    }

    /** The sheets of the sheet's tree: the sheet itself first, then the others by sheet id. */
    private static List<String> treeSheetsFrom(Connection c, String id) throws SQLException {
        List<String> others = new ArrayList<>(treeSheets(c, id));
        others.remove(id);
        java.util.Collections.sort(others);
        List<String> sheets = new ArrayList<>(List.of(id));
        sheets.addAll(others);
        return sheets;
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
            // the permission matrix: which roles may change the sheet's today
            if (!SettingsController.allowed(c, id, user, "today")) {
                throw new io.javalin.http.ForbiddenResponse("Your role may not change the sheet's today");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, id);
            LocalDate was = today(c, id);
            // the day being left: each person's due-total as it stood, before the change takes effect
            if (!today.equals(was)) {
                if (SettingsController.scoreLog(c, id)) {
                    Rollup.auditScores(id, user, before);
                }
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
        LocalDate preview = Preview.date();
        if (preview != null && AsOf.view() == null) {
            realToday(c, id); // an unknown sheet is still refused
            return preview;
        }
        return realToday(c, id);
    }

    /** The sheet's stored today, whatever date the screen previews. */
    static LocalDate realToday(Connection c, String id) throws SQLException {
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
        return Map.of("id", id, "today", realToday(c, id).toString(), "archived", isArchived(c, id),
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
