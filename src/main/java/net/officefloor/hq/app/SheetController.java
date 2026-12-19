package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import io.javalin.http.UnauthorizedResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * Sheets: a sheet is loaded by id; an id never used before starts an empty sheet. Each sheet has
 * its own "today", which starts as the real date and is changed on screen. Every date-dependent
 * decision and default date on a sheet uses {@link #today(Connection, String)}, never the clock.
 */
public final class SheetController {

    /** The signed-in user's name, sent by the front end with every request. */
    static final String USER_HEADER = "X-User";

    /**
     * The as-of date of the signed-in user's screen, sent by the front end with every request while
     * it is set: reads then see the sheet as it stood at the end of that date, and every change is
     * refused (see {@code Application}).
     */
    static final String ASOF_HEADER = "X-As-Of";

    /**
     * The preview date of the signed-in user's screen, sent by the front end with its reads while it
     * is set: reads then see the sheet's current records as if its today were that date (see
     * {@link History#preview}). Changes take no notice of it: they use the sheet's real today.
     */
    static final String PREVIEW_HEADER = "X-Preview";

    /**
     * How a request's screen shows sheets: as they stand now (both null), as they stood at the end of
     * an as-of date, or as they stand now previewed with a date as their today. An as-of date wins.
     */
    record Showing(LocalDate asOf, LocalDate preview) {
        boolean now() {
            return asOf == null && preview == null;
        }

        /** A view of the sheet as shown; only when not {@link #now()}. Close it when done. */
        History.AsOf open(String sheet) throws SQLException {
            return asOf != null ? History.asOf(sheet, asOf) : History.preview(sheet, preview);
        }
    }

    /** How a request's screen shows sheets. */
    static Showing showing(Context ctx) {
        return new Showing(asOf(ctx), preview(ctx));
    }

    /** The preview date of a request, or null when the screen has none. */
    static LocalDate preview(Context ctx) {
        String raw = ctx.header(PREVIEW_HEADER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the preview date must be a date (YYYY-MM-DD)");
        }
    }

    private SheetController() {
    }

    /** The signed-in user of a request; refuses a request without one. */
    static String user(Context ctx) {
        String user = ctx.header(USER_HEADER);
        if (user == null || user.isBlank()) {
            throw new UnauthorizedResponse("sign in first");
        }
        return user.trim();
    }

    /** The sheet id of a request's path; refuses a blank one. */
    static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("a sheet id is required");
        }
        return id;
    }

    /** The as-of date of a request, or null when the screen shows the sheet as it stands now. */
    static LocalDate asOf(Context ctx) {
        String raw = ctx.header(ASOF_HEADER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the as-of date must be a date (YYYY-MM-DD)");
        }
    }

    /**
     * A connection to read the sheet through: as it stood at the end of the request's as-of date
     * (see {@link History#view}), as it stands now with the request's preview date as its today (see
     * {@link History#previewView}), or as it stands now. Close it when done.
     */
    static Connection reading(Context ctx, String sheet) throws SQLException {
        LocalDate asOf = asOf(ctx);
        if (asOf != null) {
            return History.view(sheet, asOf);
        }
        LocalDate preview = preview(ctx);
        return preview == null ? Database.dataSource().getConnection() : History.previewView(sheet, preview);
    }

    /** The sheet's today: the date to use for every date-dependent decision on the sheet. */
    static LocalDate today(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such sheet");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /**
     * The figures of a sheet's descendants (with the sheet's own too, when asked for) taken together:
     * people (each counted once, people whose names or aliases match as names are compared being one),
     * due-total and overdue-total in cents (trimmed once over all of their people); with each person's
     * due figure (n/a left out) and overdue figure, and each person's name and aliases as compared
     * (trimmed, lower case), so the screen can take its own sheet's live figures in with them.
     */
    public record DescendantFigures(int sheets, long peopleCount, long dueTotal, long overdueTotal,
            java.util.Map<String, Long> treeGradeDue, java.util.Map<String, Long> treeStatusCounts,
            java.util.List<Long> dueFigures, java.util.List<Long> overdueFigures,
            java.util.List<java.util.List<String>> personKeys,
            java.util.Map<String, Long> descendantStatusCounts, long descendantOverdueCount,
            long settledTotal, long openTotal, long cutTotal,
            java.util.List<Long> settledFigures, java.util.List<Long> openFigures, java.util.List<Long> cutFigures) {
    }

    /** The figures of each person of a sheet, gathered for the tree. */
    private static final class TreePeople {
        final java.util.List<Long> due = new java.util.ArrayList<>();
        final java.util.List<Long> overdue = new java.util.ArrayList<>();
        final java.util.List<java.util.List<String>> keys = new java.util.ArrayList<>();
        final java.util.List<Long> settled = new java.util.ArrayList<>();
        final java.util.List<Long> open = new java.util.ArrayList<>();
        final java.util.List<Long> cut = new java.util.ArrayList<>();

        void add(Connection c, String sheet, Rollup.Snapshot figures) throws SQLException {
            java.util.Map<Long, java.util.List<String>> aliases = PersonController.aliasesByPerson(c, sheet);
            for (java.util.Map.Entry<Long, Rollup.Figures> e : figures.people().entrySet()) {
                Rollup.Figures f = e.getValue();
                if (!"n/a".equals(f.dueTotal())) {
                    due.add(new java.math.BigDecimal(f.dueTotal()).movePointRight(2).longValueExact());
                }
                overdue.add(new java.math.BigDecimal(f.overdueTotal()).movePointRight(2).longValueExact());
                settled.add(f.settledCents());
                open.add(f.openCents());
                cut.add(f.cutCents());
                java.util.List<String> k = new java.util.ArrayList<>();
                k.add(nameKey(f.name()));
                for (String a : aliases.getOrDefault(e.getKey(), java.util.List.of())) {
                    k.add(nameKey(a));
                }
                keys.add(k);
            }
        }

        void add(Connection c, String sheet, Showing asOf, Rollup.Snapshot figures) throws SQLException {
            if (asOf.now()) {
                add(c, sheet, figures);
                return;
            }
            try (History.AsOf then = asOf.open(sheet)) {
                add(then.connection(), sheet, figures);
            }
        }
    }

    /** A name or alias as names are compared: trimmed, ignoring case. */
    private static String nameKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** How many distinct people there are, people sharing any name or alias (directly or through others) being one. */
    static long distinctPeople(java.util.List<java.util.List<String>> keys) {
        int n = keys.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        java.util.Map<String, Integer> firstWith = new java.util.HashMap<>();
        for (int i = 0; i < n; i++) {
            for (String k : keys.get(i)) {
                if (k.isEmpty()) {
                    continue;
                }
                Integer j = firstWith.putIfAbsent(k, i);
                if (j != null) {
                    int a = root(parent, i);
                    int b = root(parent, j);
                    if (a != b) {
                        parent[a] = b;
                    }
                }
            }
        }
        long count = 0;
        for (int i = 0; i < n; i++) {
            if (root(parent, i) == i) {
                count++;
            }
        }
        return count;
    }

    private static int root(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static final java.util.List<String> TREE_STATUSES =
            java.util.List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "VOID", "REVIEW");

    /**
     * Adds a sheet's per-grade due-totals (each person's due-total, n/a as nothing, under the grade in
     * force on the sheet's today; retired people — any retirement date set, as the list shows them — left out) and per-status claim counts into the maps.
     */
    private static void addBreakdown(Connection c, String sheet, Rollup.Snapshot figures,
            java.util.Map<String, Long> gradeDue, java.util.Map<String, Long> statusCounts) throws SQLException {
        LocalDate today;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                today = rs.getDate(1).toLocalDate();
            }
        }
        java.util.Map<Long, java.util.List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, sheet);
        java.util.Set<Long> retired = PersonController.retired(c, sheet);
        for (java.util.Map.Entry<Long, Rollup.Figures> e : figures.people().entrySet()) {
            if (retired.contains(e.getKey()) || "n/a".equals(e.getValue().dueTotal())) {
                continue;
            }
            String grade = PersonController.gradeOn(grades.getOrDefault(e.getKey(), java.util.List.of()), today);
            if (grade == null) {
                continue;
            }
            long cents = new java.math.BigDecimal(e.getValue().dueTotal()).movePointRight(2).longValueExact();
            gradeDue.merge(grade, cents, Long::sum);
        }
        for (java.util.List<ClaimController.Claim> claims : ClaimController.claimsByPerson(c, sheet).values()) {
            for (ClaimController.Claim claim : claims) {
                if (statusCounts.containsKey(claim.status())) {
                    statusCounts.merge(claim.status(), 1L, Long::sum);
                }
            }
        }
    }

    /** As {@link #addBreakdown(Connection, String, Rollup.Snapshot, java.util.Map, java.util.Map)}, as of a date. */
    private static void breakdown(Connection c, String sheet, Showing asOf, Rollup.Snapshot figures,
            java.util.Map<String, Long> gradeDue, java.util.Map<String, Long> statusCounts) throws SQLException {
        if (asOf.now()) {
            addBreakdown(c, sheet, figures, gradeDue, statusCounts);
            return;
        }
        try (History.AsOf then = asOf.open(sheet)) {
            addBreakdown(then.connection(), sheet, figures, gradeDue, statusCounts);
        }
    }

    /**
     * GET /api/sheets/{id}/descendants — the figures of every sheet below this one (its children, the
     * sheets naming it as their parent, then theirs and so on), each sheet's as it shows them itself
     * now, added up. The sheet's own figures are not included: the screen adds them as it shows them;
     * with {@code ?self=true} (the screen shows the sheet as of a date) they are. With an as-of date
     * (the request's {@code X-As-Of}), every sheet's figures are as it stood at the end of that date,
     * with that date as its today (see {@link History#asOf}); the tree is the sheets' as it is now.
     */
    public static void descendants(Context ctx) throws SQLException {
        user(ctx);
        String id = sheetId(ctx);
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add(id);
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(id);
        int sheets = 0;
        TreePeople tree = new TreePeople();
        java.util.Map<String, Long> gradeDue = new java.util.LinkedHashMap<>();
        java.util.Map<String, Long> statusCounts = new java.util.LinkedHashMap<>();
        TREE_STATUSES.forEach(st -> statusCounts.put(st, 0L));
        // The descendants' own figures, the sheet's left out: the steward's dashboard adds them to its live ones.
        java.util.Map<String, Long> descendantCounts = new java.util.LinkedHashMap<>();
        TREE_STATUSES.forEach(st -> descendantCounts.put(st, 0L));
        long descendantOverdue = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            GradeController.codes(c, id).forEach(g -> gradeDue.put(g, 0L));
            Showing asOf = showing(ctx);
            Rollup.Snapshot own = figures(c, id, asOf);
            breakdown(c, id, asOf, own, gradeDue, statusCounts);
            if ("true".equals(ctx.queryParam("self"))) {
                tree.add(c, id, asOf, own);
            }
            while (!queue.isEmpty()) {
                String at = queue.poll();
                java.util.List<String> children = new java.util.ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ? ORDER BY id")) {
                    ps.setString(1, at);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            children.add(rs.getString(1));
                        }
                    }
                }
                for (String child : children) {
                    if (!seen.add(child)) {
                        continue;
                    }
                    queue.add(child);
                    Rollup.Snapshot figures = figures(c, child, asOf);
                    java.util.Map<String, Long> childCounts = new java.util.LinkedHashMap<>();
                    TREE_STATUSES.forEach(st -> childCounts.put(st, 0L));
                    breakdown(c, child, asOf, figures, gradeDue, childCounts);
                    childCounts.forEach((st, n) -> {
                        statusCounts.merge(st, n, Long::sum);
                        descendantCounts.merge(st, n, Long::sum);
                    });
                    for (Rollup.Figures f : figures.people().values()) {
                        descendantOverdue += f.overdueCount();
                    }
                    tree.add(c, child, asOf, figures);
                    sheets++;
                }
            }
        }
        ctx.json(new DescendantFigures(sheets, distinctPeople(tree.keys), Rollup.trimmedSum(tree.due),
                Rollup.trimmedSum(tree.overdue), gradeDue, statusCounts, tree.due, tree.overdue, tree.keys,
                descendantCounts, descendantOverdue, Rollup.trimmedSum(tree.settled), Rollup.trimmedSum(tree.open),
                Rollup.trimmedSum(tree.cut), tree.settled, tree.open, tree.cut));
    }

    /**
     * GET /api/sheets/{id}/compare?other=X — another sheet's per-grade due-totals, each as its own
     * summary shows them (as it stands now, or as it stood at the end of the request's as-of date);
     * {@code exists} is false (and there are no figures) for a sheet that was never started.
     */
    public static void compare(Context ctx) throws SQLException {
        user(ctx);
        sheetId(ctx);
        String other = ctx.queryParam("other");
        other = other == null ? "" : other.trim();
        java.util.Map<String, Long> gradeDue = new java.util.LinkedHashMap<>();
        boolean exists = false;
        if (!other.isEmpty()) {
            try (Connection c = Database.dataSource().getConnection()) {
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                    ps.setString(1, other);
                    try (ResultSet rs = ps.executeQuery()) {
                        exists = rs.next();
                    }
                }
                if (exists) {
                    GradeController.codes(c, other).forEach(g -> gradeDue.put(g, 0L));
                    Showing asOf = showing(ctx);
                    breakdown(c, other, asOf, figures(c, other, asOf), gradeDue, new java.util.HashMap<>());
                }
            }
        }
        ctx.json(Map.of("exists", exists, "gradeDue", gradeDue));
    }

    /** A sheet's figures as it shows them now, or as it stood at the end of an as-of date. */
    private static Rollup.Snapshot figures(Connection c, String sheet, Showing asOf) throws SQLException {
        if (asOf.now()) {
            return Rollup.snapshot(c, sheet);
        }
        try (History.AsOf then = asOf.open(sheet)) {
            return Rollup.snapshot(then.connection(), sheet);
        }
    }

    /** POST /api/sheets/{id}/load — load (and, the first time, start) the sheet. */
    public static void load(Context ctx) throws SQLException {
        String user = user(ctx);
        String id = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet (id, created_by, today) KEY (id) "
                            + "SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
                ps.setString(1, id);
                ps.setString(2, user);
                // The only place the real clock is read: a new sheet's today starts as the real date.
                ps.setDate(3, Date.valueOf(LocalDate.now()));
                ps.setString(4, id);
                ps.executeUpdate();
            }
        }
        try (Connection c = reading(ctx, id)) {
            ctx.json(sheet(c, id, today(c, id)));
        }
    }

    /** Whether the sheet is archived: an archived sheet stays visible and refuses every change. */
    static boolean archived(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/archive — archive the sheet. Only a steward may (others are refused with
     * 403); an archived sheet refuses it as every other change (see {@code Application}).
     */
    public static void archive(Context ctx) throws SQLException {
        String user = user(ctx);
        String id = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, id, user))) {
                throw new ForbiddenResponse("only a steward may archive the sheet");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE sheet SET archived = TRUE WHERE id = ? AND archived = FALSE")) {
                ps.setString(1, id);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the sheet is archived");
                }
            }
            Audit.record("SHEET_ARCHIVED sheet=" + id + " by=" + user);
            ctx.json(sheet(c, id, today(c, id)));
        }
    }

    /** POST /api/sheets/{id}/today — change the sheet's today; body {@code {"today":"YYYY-MM-DD"}}. */
    public static void setToday(Context ctx) throws SQLException {
        String user = user(ctx);
        String id = sheetId(ctx);
        TodayBody body = ctx.bodyAsClass(TodayBody.class);
        LocalDate today;
        try {
            today = LocalDate.parse(body.today() == null ? "" : body.today().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("today must be a date (YYYY-MM-DD)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Before the change takes effect, each person's due-total on the day being left is
                // taken; it is written, in list order, ahead of any period closes and the change's
                // rollup lines, once the new today is set (so the sheet as of the day left does not
                // yet hold it).
                // Only a role the permission matrix allows may change the sheet's today.
                SettingsController.requireAllowed(c, id, user, "today");
                LocalDate left = today(c, id);
                Rollup.Snapshot leaving = today.equals(left) ? null : Rollup.snapshot(c, id);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setString(2, id);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("no such sheet");
                    }
                }
                if (leaving != null && SettingsController.scoreLog(c, id)) {
                    leaving.people().values().forEach(f -> Audit.record("SCORE sheet=" + id + " by=" + user
                            + " name=" + f.name() + " score=" + f.score()));
                }
                if (leaving != null) {
                    snapshot(c, id, user, left, leaving);
                }
                // A changed today releases every claim editor's lock on the sheet.
                ClaimController.unlockAll(c, id);
                // Every open period past its grace days is closed, after the new today is set.
                PeriodController.autoClose(c, id, user, today);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(sheet(c, id, today));
        }
    }

    /** Writes a SNAPSHOT line per person, in list order, with their due-total on the day left. */
    private static void snapshot(Connection c, String id, String user, LocalDate left, Rollup.Snapshot now)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_snapshot (sheet_id, person_id, snapshot_date, due_total) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, Rollup.Figures> e : now.people().entrySet()) {
                ps.setString(1, id);
                ps.setLong(2, e.getKey());
                ps.setDate(3, Date.valueOf(left));
                ps.setString(4, e.getValue().dueTotal());
                ps.executeUpdate();
            }
        }
        now.people().values().forEach(f -> Audit.record("SNAPSHOT sheet=" + id + " by=" + user
                + " name=" + f.name() + " due-total=" + f.dueTotal()));
    }

    /** The request body of {@link #setToday(Context)}. */
    public record TodayBody(String today) {
    }

    private static Map<String, Object> sheet(Connection c, String id, LocalDate today) throws SQLException {
        return Map.of("id", id, "today", today.toString(), "archived", archived(c, id),
                "lastSettleBatch", lastSettleBatch(c, id));
    }

    /** The number of the sheet's last settle batch (see ClaimController#bulkSettle); 0 when none. */
    static int lastSettleBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT settle_batch FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }
}
