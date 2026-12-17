package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ConflictResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * Sheets: loading an id that was never used starts an empty sheet. Each sheet has its own
 * "today" ({@link #today(Connection, String)}); every date decision and default date in the app
 * uses it, never the real clock.
 */
public final class SheetController {

    private SheetController() {
    }

    /** POST /api/sheets/{id}/load — opens the sheet, creating it empty when new. */
    public static void load(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        // The sheet itself is made, even while the screen shows sheets as of a date (AsOf).
        try (Connection c = Database.primary().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("MERGE INTO sheet (id) KEY (id) VALUES (?)")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(view(c, id, AsOf.preview(ctx)));
        }
    }

    /** POST /api/sheets/{id}/today — body {@code {"date": "YYYY-MM-DD"}} sets the sheet's today. */
    public static void setToday(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        TodayRequest body = ctx.bodyAsClass(TodayRequest.class);
        String raw = body == null || body.date() == null ? "" : body.date().trim();
        LocalDate date;
        try {
            date = LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter today as a date (YYYY-MM-DD).");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            // The permission matrix decides which roles may change the sheet's today.
            if (!SettingsController.allowed(c, id, Audit.user(ctx), "today")) {
                throw new ConflictResponse("Your role may not change the sheet's today.");
            }
            // The sheet as it stands at the end of the today it is leaving, for a statement as of
            // a date (Snapshot).
            LocalDate leaving = today(c, id);
            // Each person's due-total as it stood on the day being left.
            Rollup.Snapshot figures = date.equals(leaving) ? null : Rollup.snapshot(id);
            boolean scoreLog = figures != null && SettingsController.scoreLog(c, id);
            if (!date.equals(leaving)) {
                Snapshot.take(id, leaving);
            }
            c.setAutoCommit(false);
            java.util.List<PeriodController.Period> closed;
            try {
                LocalDate was = today(c, id);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(date));
                    ps.setString(2, id);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                // Each person's snapshot line for the day being left.
                if (figures != null) {
                    for (Map.Entry<Long, Rollup.Figures> f : figures.people().entrySet()) {
                        PersonController.addSnapshotLine(c, f.getKey(), leaving, f.getValue().due());
                    }
                }
                // A new today gives up every claim editor's lock.
                if (!date.equals(was)) {
                    ClaimController.releaseLocks(c, id);
                }
                // Auto close: the open periods past their grace days, closed as a close by hand would.
                closed = PeriodController.autoClose(c, id, date);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            String user = Audit.user(ctx);
            if (scoreLog) {
                for (Rollup.Figures f : figures.people().values()) {
                    Audit.change("SCORE", id, user, "name=" + f.name(), "score=" + f.score());
                }
            }
            if (figures != null) {
                for (Rollup.Figures f : figures.people().values()) {
                    Audit.change("SNAPSHOT", id, user, "name=" + f.name(), "due-total=" + f.due());
                }
            }
            for (PeriodController.Period p : closed) {
                Audit.change("PERIOD_CLOSED", id, user, "period=" + p.name(), "total=" + p.closedTotal(), "auto=yes");
            }
            ctx.json(view(c, id));
        }
    }

    /** The sheet as the screen shows it: its id, its today, whether it is archived and its parent sheet
     *  ("" when none; as it is now, even as of a date). */
    static Map<String, Object> view(Connection c, String id) throws SQLException {
        return view(c, id, null);
    }

    /** As {@link #view(Connection, String)}; with a {@code preview} date the descendants' figures are
     *  worked out as if their today were that date, over their current records. */
    static Map<String, Object> view(Connection c, String id, LocalDate preview) throws SQLException {
        String parent;
        try (Connection p = Database.primary().getConnection()) {
            parent = SettingsController.parent(p, id);
        }
        return Map.of("id", id, "today", today(c, id).toString(), "archived", Archive.is(c, id),
                "parent", parent == null ? "" : parent, "descendants",
                Database.isAsOf() ? descendants(id, today(c, id)) : descendants(id, null, preview));
    }

    /**
     * The figures of the sheet's descendants (the sheets naming it as their parent, theirs, and so
     * on; the sheet itself left out): per person of them, their due-total ("n/a" when none), their
     * overdue-total, settled-total, open-total and cut total, and their name and aliases as names are compared (the screen trims and counts
     * over the whole tree); each sheet's figures as that sheet shows them, added up: per grade the due-totals of the people
     * on it (retired people left out; none counted as 0), and the count of their counted overdue claims; per status the count of claims in it. The
     * screen adds the sheet's own. The
     * family is the tree as it is now; as of a date ({@code asOf}), every sheet of it is taken as it
     * stood at the end of that date, with the date as its today, and the figures include the
     * sheet's own as of the date too (the screen's own are then left out).
     */
    static Map<String, Object> descendants(String id, LocalDate asOf) throws SQLException {
        return descendants(id, asOf, null);
    }

    /** As {@link #descendants(String, LocalDate)}; with a {@code preview} date (and no as-of date) each
     *  descendant's figures are worked out over its current records as if its today were that date. */
    static Map<String, Object> descendants(String id, LocalDate asOf, LocalDate preview) throws SQLException {
        return Database.now(() -> familyFigures(id, asOf, preview));
    }

    private static Map<String, Object> familyFigures(String id, LocalDate asOf, LocalDate preview) throws SQLException {
        boolean withOwn = asOf != null;
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        seen.add(id);
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(id);
        java.util.List<String> found = new java.util.ArrayList<>();
        if (withOwn) {
            found.add(id);
        }
        // The family as it is now, even as of a date (as the parent itself is shown).
        try (Connection p = Database.primary().getConnection();
                PreparedStatement ps = p.prepareStatement("SELECT id FROM sheet WHERE parent_id = ? ORDER BY id")) {
            while (!queue.isEmpty()) {
                ps.setString(1, queue.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (seen.add(child)) {
                            found.add(child);
                            queue.add(child);
                        }
                    }
                }
            }
        }
        java.util.List<Map<String, Object>> members = new java.util.ArrayList<>();
        Map<String, java.math.BigDecimal> grades = new java.util.TreeMap<>();
        Map<String, Integer> statuses = new java.util.TreeMap<>();
        for (String child : found) {
            Rollup.Snapshot s = asOf != null ? AsOf.snapshot(child, asOf)
                    : preview != null ? AsOf.previewSnapshot(child, preview) : Rollup.snapshot(child);
            for (Rollup.Figures f : s.people().values()) {
                members.add(Map.of("due", f.due(), "overdue", ClaimController.money(f.overdue()),
                        "keys", java.util.List.copyOf(f.keys()), "overdueCount", f.overdueCount(),
                        "settled", ClaimController.money(f.settledTotal()), "open", ClaimController.money(f.openTotal()),
                        "cut", ClaimController.money(f.cutTotal())));
                if (!f.retired() && f.grade() != null) {
                    java.math.BigDecimal d = "n/a".equals(f.due()) ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(f.due());
                    grades.merge(f.grade(), d, java.math.BigDecimal::add);
                }
            }
            s.statuses().forEach((status, n) -> statuses.merge(status, n, Integer::sum));
        }
        Map<String, String> gradeDue = new java.util.TreeMap<>();
        grades.forEach((g, d) -> gradeDue.put(g, ClaimController.money(d)));
        return Map.of("members", members, "gradeDue", gradeDue, "statuses", statuses);
    }

    /**
     * GET /api/sheets/{id}/compare?other=X — the other sheet's figures to compare this sheet with:
     * whether it exists and, per grade, the due-totals of the people on it on its own today
     * (retired people left out; none counted as 0), as its summary shows them. As of a date, the
     * other sheet is taken as it stood at the end of that date. Reads only.
     */
    public static void compare(Context ctx) throws SQLException {
        String other = ctx.queryParam("other") == null ? "" : ctx.queryParam("other").trim();
        if (other.isEmpty()) {
            throw new BadRequestResponse("Enter the id of the sheet to compare with.");
        }
        LocalDate asOf = null;
        if (Database.isAsOf()) {
            try (Connection c = Database.dataSource().getConnection()) {
                asOf = today(c, sheetId(ctx));
            }
        }
        LocalDate date = asOf;
        LocalDate preview = AsOf.preview(ctx);
        ctx.json(Database.now(() -> {
            boolean exists;
            try (Connection p = Database.primary().getConnection();
                    PreparedStatement ps = p.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, other);
                try (ResultSet rs = ps.executeQuery()) {
                    exists = rs.next();
                }
            }
            Map<String, String> gradeDue = new java.util.TreeMap<>();
            if (exists) {
                Rollup.Snapshot s = date != null ? AsOf.snapshot(other, date)
                        : preview != null ? AsOf.previewSnapshot(other, preview) : Rollup.snapshot(other);
                Map<String, java.math.BigDecimal> grades = new java.util.TreeMap<>();
                for (Rollup.Figures f : s.people().values()) {
                    if (!f.retired() && f.grade() != null) {
                        java.math.BigDecimal d = "n/a".equals(f.due()) ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(f.due());
                        grades.merge(f.grade(), d, java.math.BigDecimal::add);
                    }
                }
                grades.forEach((g, d) -> gradeDue.put(g, ClaimController.money(d)));
            }
            return Map.of("exists", exists, "gradeDue", gradeDue);
        }));
    }

    /** The sheet's today: the date every date decision and default date on the sheet uses. */
    public static LocalDate today(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }

    public record TodayRequest(String date) {
    }
}
