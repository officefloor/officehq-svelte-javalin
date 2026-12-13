package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Sign-in and sheet loading. The signed-in user is sent by the client in the X-User header. */
public final class SheetController {

    private SheetController() {
    }

    /** POST /api/signin {name} — there is no password; the trimmed name is the user. */
    public static void signIn(Context ctx) throws SQLException {
        String name = text(ctx.bodyAsClass(Map.class).get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        ctx.json(Map.of("user", name, "locale", LocaleController.of(name), "hiddenColumns", ColumnsController.of(name)));
    }

    /** POST /api/sheets/{id}/load — loads a sheet, starting an empty one if never used. */
    public static void load(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO sheet (id, created_by) KEY (id) "
                                + "SELECT ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setString(3, id);
            ps.executeUpdate();
            // Shown as of a date, the sheet is as it stood then, and the as-of date is its today.
            LocalDate asOf = AsOf.requested(ctx);
            if (asOf != null) {
                ctx.json(Map.of("id", id, "today", asOf.toString(), "archived", AsOf.read(id, asOf, a -> isArchived(a, id))));
                return;
            }
            ctx.json(Map.of("id", id, "today", today(c, id).toString(), "archived", isArchived(c, id)));
        }
    }

    /** POST /api/sheets/{id}/archive — a steward archives the sheet; anyone else, or a second archive, is refused. */
    public static void archive(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, id, user))) {
                throw new ForbiddenResponse("Only a steward can archive the sheet", Map.of("reason", "NOT_STEWARD"));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE sheet SET archived = TRUE WHERE id = ? AND archived = FALSE")) {
                ps.setString(1, id);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The sheet is already archived", Map.of("reason", "ARCHIVED"));
                }
            }
            Audit.change("SHEET_ARCHIVED", id, user);
            c.commit();
        }
        ctx.json(Map.of("id", id, "archived", true));
    }

    /** Whether a sheet is archived: everything on it stays visible and every change is refused. */
    static boolean isArchived(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** Refuses (409, reason ARCHIVED) any change to an archived sheet. */
    static void refuseArchived(Connection c, String sheetId) throws SQLException {
        if (isArchived(c, sheetId)) {
            throw new ConflictResponse("The sheet is archived", Map.of("reason", "ARCHIVED"));
        }
    }

    /** POST /api/sheets/{id}/today {today} — sets the sheet's today (yyyy-MM-dd). */
    public static void setToday(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate date = parseDate(text(ctx.bodyAsClass(Map.class).get("today")));
        if (date == null) {
            throw new BadRequestResponse("Today must be a date as yyyy-mm-dd");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // The permission matrix decides which roles may change the sheet's today.
            if (!SettingsController.allowed(c, id, user, "today")) {
                throw new io.javalin.http.ForbiddenResponse("Your role may not change the sheet's today", Map.of("reason", "ROLE"));
            }
            // Setting today has no audit line of its own; the figures it moves are told.
            Rollup.Snapshot before = Rollup.before(c, id);
            LocalDate leaving = today(c, id);
            boolean changed = !date.equals(leaving);
            // A change of today releases every claim lock on the sheet (open editors are closed).
            if (changed) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND locked_by IS NOT NULL")) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, id);
                if (ps.executeUpdate() == 0) {
                    throw new BadRequestResponse("Load the sheet first");
                }
            }
            // Each person's due-total as it stood on the day being left (taken before the change), told
            // before any period closes and before the figures the change moves.
            if (changed) {
                // While the score log is on, each person's score on the day being left, before the SNAPSHOT lines.
                if (SettingsController.scoreLog(c, id)) {
                    Rollup.scores(id, user, before);
                }
                Rollup.snapshot(c, id, user, before, leaving);
            }
            // Periods past their grace days close now, before the figures the change moves are told.
            PeriodController.autoClose(c, id, user, date);
            Rollup.audit(c, id, user, before);
            c.commit();
        }
        ctx.json(Map.of("id", id, "today", date.toString()));
    }

    /**
     * The sheet's today: the date set on the sheet, or the real date when none has been set.
     * Every date decision and default date on a sheet must use this, never the real clock.
     */
    public static LocalDate today(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    return rs.getDate(1).toLocalDate();
                }
            }
        }
        return LocalDate.now();
    }

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private static LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value, ISO_DATE);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * GET /api/sheets/{id}/descendants — the figures of the sheet's descendants (its children, the
     * sheets naming it as their parent, their children, and so on; the sheet itself left out), each
     * as that sheet shows them, added up: {@code people}, {@code dueTotal}, {@code overdueTotal} and {@code overdueCount} (how many of their counting claims are overdue); each of their people's figures
     * ({@code persons}: {@code keys}, the lower-cased name and aliases names are compared by, {@code due},
     * null when n/a, {@code overdue}, {@code settled}, {@code open} and {@code cut}); and
     * the sheet's own figures ({@code self}: {@code people}, {@code dueTotal}, {@code overdueTotal}).
     * Sent with an as-of date, every figure is as of that date: each sheet of the tree (its parent is not dated, as everywhere) as it stood at the end of
     * that day, with that date as the sheet's today. Sent with a preview date instead, each sheet of
     * the tree is read as it stands now with the preview date as its today.
     */
    public static void descendants(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        int people = 0;
        BigDecimal due = BigDecimal.ZERO;
        BigDecimal overdue = BigDecimal.ZERO;
        int overdueCount = 0;
        Map<String, Object> self = null;
        List<Map<String, Object>> figures = new ArrayList<>();
        Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
        GradeController.BUILT_IN.forEach(g -> gradeDue.put(g, BigDecimal.ZERO));
        Map<String, Integer> statusCount = new LinkedHashMap<>();
        Rollup.STATUSES.forEach(st -> statusCount.put(st, 0));
        try (Connection c = Database.store().getConnection()) {
            Set<String> seen = new LinkedHashSet<>();
            seen.add(sheet);
            Deque<String> todo = new ArrayDeque<>();
            todo.add(sheet);
            while (!todo.isEmpty()) {
                String at = todo.poll();
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ? ORDER BY id")) {
                    ps.setString(1, at);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String child = rs.getString(1);
                            if (seen.add(child)) {
                                todo.add(child);
                            }
                        }
                    }
                }
                Rollup.Totals t = AsOf.view(ctx, c, at, ac -> Rollup.totals(ac, at));
                if (at.equals(sheet)) {
                    Map<String, Object> own = new LinkedHashMap<>();
                    own.put("people", t.people());
                    own.put("dueTotal", t.dueTotal().setScale(2).toPlainString());
                    own.put("overdueTotal", t.overdueTotal().setScale(2).toPlainString());
                    self = own;
                    continue;
                }
                people += t.people();
                due = due.add(t.dueTotal());
                List<Rollup.PersonFigures> pf = AsOf.view(ctx, c, at, ac -> Rollup.personFigures(ac, at));
                for (Rollup.PersonFigures f : pf) {
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put("keys", new ArrayList<>(f.keys()));
                    one.put("due", f.due() == null ? null : f.due().setScale(2).toPlainString());
                    one.put("overdue", f.overdue().setScale(2).toPlainString());
                    one.put("settled", f.settled().setScale(2).toPlainString());
                    one.put("open", f.open().setScale(2).toPlainString());
                    one.put("cut", f.cut().setScale(2).toPlainString());
                    figures.add(one);
                }
                Rollup.Breakdown b = AsOf.view(ctx, c, at, ac -> Rollup.breakdown(ac, at));
                b.gradeDue().forEach((g, v) -> gradeDue.merge(g, v, BigDecimal::add));
                b.statusCount().forEach((st, n) -> statusCount.merge(st, n, Integer::sum));
                overdue = overdue.add(t.overdueTotal());
                overdueCount += t.overdueCount();
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("people", people);
        m.put("dueTotal", due.setScale(2).toPlainString());
        m.put("overdueTotal", overdue.setScale(2).toPlainString());
        m.put("overdueCount", overdueCount);
        Map<String, String> grades = new LinkedHashMap<>();
        gradeDue.forEach((g, v) -> grades.put(g, v.setScale(2).toPlainString()));
        m.put("gradeDue", grades);
        m.put("statusCount", statusCount);
        m.put("self", self);
        m.put("persons", figures);
        ctx.json(m);
    }

    /**
     * GET /api/sheets/{id}/compare/{other} — the other sheet's summary figures to compare with:
     * {@code exists}, whether the other sheet is in the store, and {@code gradeDue}, per grade the
     * due-totals of the people on it (retired left out) as its summary shows them, 0.00 for a grade
     * with no one on it. Sent with an as-of date, the figures are as the other sheet stood at the
     * end of that day; with a preview date, as it stands now with that date as its today.
     */
    public static void compare(Context ctx) throws SQLException {
        String other = ctx.pathParam("other").trim();
        boolean exists;
        Map<String, String> grades = new LinkedHashMap<>();
        try (Connection c = Database.store().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, other);
                try (ResultSet rs = ps.executeQuery()) {
                    exists = !other.isEmpty() && rs.next();
                }
            }
            if (exists) {
                Rollup.Breakdown b = AsOf.view(ctx, c, other, ac -> Rollup.breakdown(ac, other));
                b.gradeDue().forEach((g, v) -> grades.put(g, v.setScale(2).toPlainString()));
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("exists", exists);
        m.put("gradeDue", grades);
        ctx.json(m);
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
