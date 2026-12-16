package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Map;

/** Loading a sheet by id (an id never used before starts an empty sheet) and its today date. */
public final class SheetController {

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private SheetController() {
    }

    /** POST /api/sheets/{id}/load with header X-User: returns the sheet as the store holds it now. */
    @SuppressWarnings("unchecked")
    /** Starts an empty sheet with the id when the id was never used; does nothing otherwise. */
    static void start(Connection c, String id, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet (id, created_by, today) "
                        + "SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            // The only read of the real clock: a new sheet's today starts as the real date.
            ps.setDate(3, Date.valueOf(LocalDate.now()));
            ps.setString(4, id);
            ps.executeUpdate();
        }
    }

    public static void load(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        String user = Session.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            start(c, id, user);
        }
        String asOf = ctx.header(AsOfGuard.HEADER);
        if (asOf == null || asOf.isBlank()) {
            ctx.json(view(id, user, preview(ctx)));
        } else {
            LocalDate day = parseDate(asOf);
            Map<String, Object> view = new java.util.HashMap<>(AsOf.view(id, day, (c, rows) -> view(c, rows, user)));
            view.put("id", id);
            // The parent is not dated: the view as of a past date shows the one the sheet has now
            // (the rates of a past date are only those the sheet's own copy from then holds).
            Map<String, Object> settings = new java.util.HashMap<>((Map<String, Object>) view.get("settings"));
            try (Connection c = Database.dataSource().getConnection()) {
                String parent = SettingsController.parent(c, id);
                settings.put("parent", parent == null ? "" : parent);
                // The consolidated figures are dated: the sheet's own and every descendant's (the tree
                // as its parent links stand now), each as it stood at the end of the day, with the
                // day as its today.
                view.put("descendants", treeAsOf(c, id, day));
                // The notes are not copied by date: those added while the sheet's today was on or
                // before the day, from the store as it is now.
                view.put("notes", NoteController.bySheet(c, id, day));
                // The grades are not dated: the view as of a past date shows the grades the sheet has now.
                view.put("grades", GradeController.grades(c, id));
            }
            view.put("settings", settings);
            ctx.json(view);
        }
    }

    /**
     * POST /api/sheets/{id}/today with body {"today": "yyyy-MM-dd"}: changes the sheet's today, then
     * closes every open period whose to-date plus the sheet's grace days is before the new today.
     */
    public static void setToday(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        String user = Session.user(ctx);
        LocalDate today = parseDate(ctx.bodyAsClass(TodayRequest.class).today());
        // The sheet as it stands at the end of the date it moves on from, for statements as of a date.
        LocalDate was;
        try (Connection c = Database.dataSource().getConnection()) {
            was = today(c, id); // 404 when the sheet was never loaded
            if (!SettingsController.allowed(c, id, user, "today")) {
                throw new io.javalin.http.ForbiddenResponse("your role may not change the sheet's today");
            }
        }
        if (!today.equals(was)) {
            AsOf.take(id, was);
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // Lock the sheet's row so the figures before and after are this change's own.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, id);
                ps.executeQuery().close();
            }
            Rollup.Snapshot before = Rollup.take(c, id); // 404 when the sheet was never loaded
            // While the score log is on, each person's score on the day being left, taken before the change.
            java.util.List<java.util.Map.Entry<String, Long>> scores =
                    SettingsController.scoreLog(c, id) ? Rollup.scores(c, id) : java.util.List.of();
            // A SNAPSHOT reports the day being left, so it carries for= when a delegation covered that day.
            String delegator = SettingsController.delegator(c, id, user);
            // A change of today releases every open editor's lock.
            if (!today.equals(today(c, id))) {
                ClaimController.releaseLocks(c, id);
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setString(2, id);
                ps.executeUpdate();
            }
            // A today change has no line of its own: a SNAPSHOT per person of their due-total on the
            // day being left (in list order), the periods it closed (their grace days past), then
            // the figures it moved.
            java.util.List<String> entries = new java.util.ArrayList<>();
            if (!today.equals(before.today())) {
                for (java.util.Map.Entry<String, Long> e : scores) {
                    String line = Audit.line("SCORE", id, user, "name", e.getKey(), "score", e.getValue().toString());
                    entries.add(delegator == null ? line : line + " for=" + delegator);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_snapshot (sheet_id, person_id, left_date, due_total) VALUES (?, ?, ?, ?)")) {
                    for (java.util.Map.Entry<Long, Rollup.Figures> e : before.people().entrySet()) {
                        ps.setString(1, id);
                        ps.setLong(2, e.getKey());
                        ps.setDate(3, Date.valueOf(before.today()));
                        ps.setString(4, e.getValue().dueTotal());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                for (Rollup.Figures f : before.people().values()) {
                    String line = Audit.line("SNAPSHOT", id, user, "name", f.name(), "due-total", f.dueTotal());
                    entries.add(delegator == null ? line : line + " for=" + delegator);
                }
            }
            entries.addAll(PeriodController.autoClose(c, id, user));
            Audit.commit(c, id, user, before, entries);
        }
        ctx.json(view(id, user, preview(ctx)));
    }

    /**
     * POST /api/sheets/{id}/archive: a steward archives the sheet (the archive guard has already
     * refused an archived sheet). Refused (403) for anyone but a steward. Writes SHEET_ARCHIVED.
     */
    public static void archive(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        String user = Session.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, id);
                ps.executeQuery().close();
            }
            if (archived(c, id)) { // 404 when the sheet was never loaded
                c.rollback();
                throw new ForbiddenResponse("the sheet is already archived");
            }
            if (!"steward".equals(SettingsController.role(c, id, user))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can archive the sheet");
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET archived = TRUE WHERE id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("SHEET_ARCHIVED", id, user));
        }
        ctx.json(view(id, user, preview(ctx)));
    }

    /** Whether the sheet is archived, as the store holds it now; 404 when it was never loaded. */
    public static boolean archived(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such sheet");
                }
                return rs.getBoolean(1);
            }
        }
    }

    /** The sheet's today as the store holds it now: the date every date decision uses. */
    public static LocalDate today(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such sheet");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /** A strict yyyy-MM-dd date, or a 400. */
    public static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            throw new BadRequestResponse("a date is required");
        }
        try {
            return LocalDate.parse(text.trim(), ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("not a date: " + text);
        }
    }

    /** The header carrying the preview date the signed-in user's screen shows (absent or blank: none set). */
    public static final String PREVIEW_HEADER = "X-Preview";

    /** The preview date the request's screen shows, or null when none is set; a 400 when not a date. */
    static LocalDate preview(Context ctx) {
        String text = ctx.header(PREVIEW_HEADER);
        return text == null || text.isBlank() ? null : parseDate(text);
    }

    /**
     * The sheet as the store holds it now; with a {@code preview} date, every figure is as if the
     * sheet's today (and each descendant's) were that date, over the records as they are now. The
     * preview is read in a transaction that is rolled back, so nothing is written and nothing a
     * change of today does (snapshots, scores, auto-closing) happens. {@code today} stays the
     * sheet's real today and the user's role is the one in force on it; {@code preview} is the date.
     */
    private static Map<String, Object> view(String id, String user, LocalDate preview) throws SQLException {
        if (preview == null) {
            try (Connection c = Database.dataSource().getConnection()) {
                Map<String, Object> out = view(c, id, user);
                out.put("descendants", descendants(c, id));
                out.put("preview", null);
                return out;
            }
        }
        LocalDate today;
        String role;
        try (Connection c = Database.dataSource().getConnection()) {
            today = today(c, id); // 404 when the sheet was never loaded
            role = SettingsController.role(c, id, user);
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                java.util.Set<String> tree = new java.util.LinkedHashSet<>();
                java.util.Deque<String> queue = new java.util.ArrayDeque<>(java.util.List.of(id));
                while (!queue.isEmpty()) {
                    String at = queue.poll();
                    if (tree.add(at)) {
                        queue.addAll(children(c, at));
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    for (String at : tree) {
                        ps.setDate(1, Date.valueOf(preview));
                        ps.setString(2, at);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                Map<String, Object> out = view(c, id, user);
                out.put("descendants", descendants(c, id));
                out.put("today", today.toString());
                out.put("role", role);
                out.put("preview", preview.toString());
                return out;
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * The figures of every descendant of the sheet (its children, theirs, and so on; the sheet
     * itself left out), each as that sheet shows them, added up: the people count, the due-total
     * and the overdue-total.
     */
    static Map<String, Object> descendants(Connection c, String id) throws SQLException {
        int peopleCount = 0;
        java.math.BigDecimal due = java.math.BigDecimal.ZERO.setScale(2);
        java.math.BigDecimal overdue = java.math.BigDecimal.ZERO.setScale(2);
        Map<String, java.math.BigDecimal> grades = new java.util.TreeMap<>();
        Map<String, Integer> statuses = new java.util.TreeMap<>();
        java.util.List<String> dues = new java.util.ArrayList<>();
        java.util.List<String> overdues = new java.util.ArrayList<>();
        java.util.List<java.util.List<String>> names = new java.util.ArrayList<>();
        java.util.List<String> settleds = new java.util.ArrayList<>();
        java.util.List<String> opens = new java.util.ArrayList<>();
        java.util.List<String> cuts = new java.util.ArrayList<>();
        int[] overdueCount = {0};
        java.util.Set<String> seen = new java.util.HashSet<>(java.util.List.of(id));
        java.util.Deque<String> queue = new java.util.ArrayDeque<>(children(c, id));
        while (!queue.isEmpty()) {
            String at = queue.poll();
            if (!seen.add(at)) {
                continue;
            }
            Rollup.Snapshot s = Rollup.take(c, at);
            overdueCount[0] += addBreakdown(c, at, s, grades, statuses);
            addPeople(s, PersonController.aliasesBySheet(c, at), dues, overdues, names);
            addParts(s, settleds, opens, cuts);
            peopleCount += s.people().size();
            due = due.add(new java.math.BigDecimal(s.dueTotal()));
            overdue = overdue.add(new java.math.BigDecimal(s.overdueTotal()));
            queue.addAll(children(c, at));
        }
        return withParts(settleds, opens, cuts, Map.of("people", peopleCount, "dueTotal", due.toPlainString(), "overdueTotal", overdue.toPlainString(),
                "gradeDueTotals", plain(grades), "statusCounts", statuses,
                "dues", dues, "overdues", overdues, "names", names, "overdueCount", overdueCount[0]));
    }

    /**
     * The consolidated figures of the sheet and every descendant (by the parent links as they stand
     * now), each sheet as it stood at the end of {@code day} with {@code day} as its today; marked
     * {@code withSelf} as the sheet's own are added in.
     */
    static Map<String, Object> treeAsOf(Connection c, String id, LocalDate day) throws SQLException {
        int peopleCount = 0;
        java.math.BigDecimal due = java.math.BigDecimal.ZERO.setScale(2);
        java.math.BigDecimal overdue = java.math.BigDecimal.ZERO.setScale(2);
        Map<String, java.math.BigDecimal> grades = new java.util.TreeMap<>();
        Map<String, Integer> statuses = new java.util.TreeMap<>();
        java.util.List<String> dues = new java.util.ArrayList<>();
        java.util.List<String> overdues = new java.util.ArrayList<>();
        java.util.List<java.util.List<String>> names = new java.util.ArrayList<>();
        java.util.List<String> settleds = new java.util.ArrayList<>();
        java.util.List<String> opens = new java.util.ArrayList<>();
        java.util.List<String> cuts = new java.util.ArrayList<>();
        int[] overdueCount = {0};
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.Deque<String> queue = new java.util.ArrayDeque<>(java.util.List.of(id));
        while (!queue.isEmpty()) {
            String at = queue.poll();
            if (!seen.add(at)) {
                continue;
            }
            Rollup.Snapshot s = AsOf.view(at, day, (cc, sheet) -> {
                Rollup.Snapshot snap = Rollup.take(cc, sheet);
                overdueCount[0] += addBreakdown(cc, sheet, snap, grades, statuses);
                addPeople(snap, PersonController.aliasesBySheet(cc, sheet), dues, overdues, names);
                addParts(snap, settleds, opens, cuts);
                return snap;
            });
            peopleCount += s.people().size();
            due = due.add(new java.math.BigDecimal(s.dueTotal()));
            overdue = overdue.add(new java.math.BigDecimal(s.overdueTotal()));
            queue.addAll(children(c, at));
        }
        return withParts(settleds, opens, cuts, Map.of("people", peopleCount, "dueTotal", due.toPlainString(), "overdueTotal",
                overdue.toPlainString(), "gradeDueTotals", plain(grades), "statusCounts", statuses, "withSelf", true,
                "dues", dues, "overdues", overdues, "names", names, "overdueCount", overdueCount[0]));
    }

    /** The figures with each person's settled-total, open-total and cut total of the tree added. */
    private static Map<String, Object> withParts(java.util.List<String> settleds, java.util.List<String> opens,
            java.util.List<String> cuts, Map<String, Object> figures) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(figures);
        out.put("settleds", settleds);
        out.put("opens", opens);
        out.put("cuts", cuts);
        return out;
    }

    /** Adds a sheet's people's settled-totals, open-totals and cut totals to the tree's, one entry each. */
    private static void addParts(Rollup.Snapshot s, java.util.List<String> settleds, java.util.List<String> opens,
            java.util.List<String> cuts) {
        for (Rollup.Parts p : s.parts().values()) {
            settleds.add(p.settledTotal());
            opens.add(p.openTotal());
            cuts.add(p.cutTotal());
        }
    }

    /**
     * Adds a sheet's people to the tree's, one entry each: their due-total (n/a left out), their
     * overdue-total, and their name and aliases as names are compared (to count each person once
     * across the tree and trim over all its people).
     */
    private static void addPeople(Rollup.Snapshot s, Map<Long, java.util.List<String>> aliases,
            java.util.List<String> dues, java.util.List<String> overdues, java.util.List<java.util.List<String>> names) {
        for (Map.Entry<Long, Rollup.Figures> e : s.people().entrySet()) {
            Rollup.Figures f = e.getValue();
            if (!"n/a".equals(f.dueTotal())) {
                dues.add(f.dueTotal());
            }
            overdues.add(f.overdueTotal());
            java.util.List<String> keys = new java.util.ArrayList<>();
            keys.add(PersonController.nameKey(f.name()));
            for (String alias : aliases.getOrDefault(e.getKey(), java.util.List.of())) {
                keys.add(PersonController.nameKey(alias));
            }
            names.add(keys);
        }
    }

    /**
     * GET /api/sheets/{id}/grade-due-totals: the sheet's summary due-total per grade, as its summary
     * shows them (its people not retired on the grade in force on its today, n/a skipped); a sheet
     * never loaded reports {@code exists: false} and no figures.
     */
    public static void gradeDueTotals(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        Session.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            boolean exists;
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    exists = rs.next();
                }
            }
            if (!exists) {
                ctx.json(Map.of("exists", false, "gradeDueTotals", Map.of()));
                return;
            }
            Map<String, java.math.BigDecimal> grades = new java.util.TreeMap<>();
            addBreakdown(c, id, Rollup.take(c, id), grades, new java.util.TreeMap<>());
            ctx.json(Map.of("exists", true, "gradeDueTotals", plain(grades)));
        }
    }

    /**
     * Adds a sheet's breakdown to the tree's: per grade (the one in force on the sheet's today) the
     * due-totals of its people not retired (n/a skipped), and per status the count of its claims,
     * retired people's included.
     */
    private static int addBreakdown(Connection c, String sheet, Rollup.Snapshot s,
            Map<String, java.math.BigDecimal> grades, Map<String, Integer> statuses) throws SQLException {
        Map<Long, java.util.List<PersonController.DatedGrade>> dated = PersonController.gradesBySheet(c, sheet);
        java.util.Set<Long> retired = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    retired.add(rs.getLong(1));
                }
            }
        }
        for (Map.Entry<Long, Rollup.Figures> e : s.people().entrySet()) {
            if (retired.contains(e.getKey()) || "n/a".equals(e.getValue().dueTotal())) {
                continue;
            }
            String grade = PersonController.gradeOn(dated.getOrDefault(e.getKey(), java.util.List.of()), s.today());
            if (grade != null) {
                grades.merge(grade, new java.math.BigDecimal(e.getValue().dueTotal()), java.math.BigDecimal::add);
            }
        }
        Map<Long, java.util.List<PersonController.Hold>> holds = PersonController.countingHoldsBySheet(c, sheet);
        int overdue = 0;
        for (Map.Entry<Long, java.util.List<ClaimController.Claim>> e : ClaimController.bySheet(c, sheet).entrySet()) {
            java.util.List<PersonController.Hold> held = holds.getOrDefault(e.getKey(), java.util.List.of());
            for (ClaimController.Claim claim : e.getValue()) {
                statuses.merge(claim.status(), 1, Integer::sum);
                // Overdue as the sheet's rollup counts it: open, counting live, past its due-by plus grace.
                if (ClaimController.isOpen(claim) && PersonController.countsLive(claim, held)
                        && ClaimController.graceEnd(c, sheet, claim).isBefore(s.today())) {
                    overdue++;
                }
            }
        }
        return overdue;
    }

    private static Map<String, String> plain(Map<String, java.math.BigDecimal> figures) {
        Map<String, String> out = new java.util.TreeMap<>();
        figures.forEach((k, v) -> out.put(k, v.setScale(2).toPlainString()));
        return out;
    }

    /** The ids of the sheets naming the sheet as their parent. */
    private static java.util.List<String> children(Connection c, String id) throws SQLException {
        java.util.List<String> out = new java.util.ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ? ORDER BY id")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** The sheet as the connection's tables hold it, with their today. */
    private static Map<String, Object> view(Connection c, String id, String user) throws SQLException {
        {
            Map<String, Object> out = new java.util.LinkedHashMap<>(Map.of("id", id, "today", today(c, id).toString(), "archived", archived(c, id),
                    "watched", WatchController.watchedBy(c, id, user),
                    "editing", ClaimController.lockedBy(c, id, user),
                    "people", PersonController.list(c, id),
                    "rates", RateController.bySheet(c, id),
                    "holidays", HolidayController.bySheet(c, id),
                    "periods", PeriodController.bySheet(c, id),
                    "settings", SettingsController.view(c, id)));
            // The user's role on the sheet as it stands (a delegation covering its today counts).
            out.put("role", SettingsController.role(c, id, user));
            out.put("tags", ClaimController.tagsBySheet(c, id));
            out.put("voidReasons", VoidReasonController.bySheet(c, id));
            out.put("notes", NoteController.bySheet(c, id, null));
            out.put("templates", TemplateController.bySheet(c, id));
            out.put("plans", PlanController.bySheet(c, id));
            out.put("pools", PoolController.bySheet(c, id));
            out.put("crews", CrewController.bySheet(c, id));
            out.put("comments", CommentController.bySheet(c, id));
            out.put("lines", LineController.bySheet(c, id));
            out.put("shares", ShareController.bySheet(c, id));
            out.put("grades", GradeController.grades(c, id));
            out.put("retiredGrades", GradeController.retired(c, id));
            int lastBatch = ClaimController.lastBatch(c, id);
            out.put("lastBatch", lastBatch == 0 ? null : lastBatch);
            return out;
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }

    /** Body of a today change. */
    public record TodayRequest(String today) {
    }
}
