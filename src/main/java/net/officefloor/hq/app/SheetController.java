package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Map;

/** Loading a sheet by id: an id never used before starts an empty sheet. */
public final class SheetController {

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private SheetController() {
    }

    record TodayChange(String today) {
    }

    /**
     * GET /api/sheets/{id} -> {id, today, archived, lastBatch} (the sheet is created on first load); shown as of
     * the screen's as-of date when it has one ({@link AsOfView}), that date standing in for today.
     */
    public static void load(Context ctx) throws Exception {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        try (Connection c = Database.live().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sheet (id, created_by, today) "
                                + "SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            // The only read of the real clock: a new sheet's today starts as the real date.
            ps.setDate(3, Date.valueOf(LocalDate.now()));
            ps.setString(4, id);
            ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException raced) {
            // Another user created the same sheet at the same moment: it exists, which is all we need.
        }
        AsOfView.run(ctx, SheetController::show, false); // a preview date leaves the sheet's real today shown
    }

    private static void show(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        Map<String, Object> sheet = new java.util.LinkedHashMap<>();
        sheet.put("id", id);
        sheet.put("today", today(id).toString());
        sheet.put("archived", isArchived(id));
        try (Connection c = Database.dataSource().getConnection()) {
            sheet.put("lastBatch", ClaimController.lastSettleBatch(c, id)); // null: no batch yet
        }
        ctx.json(sheet);
    }

    /** POST /api/sheets/{id}/archive -> {id, today, archived}: a steward archives the sheet. */
    public static void archive(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        LocalDate today = today(id); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, id, user))) {
                    throw new ForbiddenResponse("only a steward can archive the sheet");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE sheet SET archived = TRUE WHERE id = ? AND archived = FALSE")) {
                    ps.setString(1, id);
                    if (ps.executeUpdate() == 0) {
                        throw new ForbiddenResponse("the sheet is archived");
                    }
                }
                Audit.record("SHEET_ARCHIVED sheet=" + id + " by=" + user);
            }
        }
        ctx.json(Map.of("id", id, "today", today.toString(), "archived", true));
    }

    /** Whether the sheet is archived: then every change to it is refused. */
    static boolean isArchived(String sheetId) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** POST /api/sheets/{id}/today {today: yyyy-mm-dd} -> {id, today}. */
    public static void setToday(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        TodayChange body = ctx.bodyAsClass(TodayChange.class);
        LocalDate date = parseDate(body == null ? null : body.today());
        if (date == null) {
            throw new BadRequestResponse("today must be a date yyyy-mm-dd");
        }
        LocalDate was = today(id);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
            if (!SettingController.permitted(c, id, user, "today")) {
                throw new ForbiddenResponse("your role cannot change the sheet's today");
            }
            ps.setDate(1, Date.valueOf(date));
            ps.setString(2, id);
            synchronized (Audit.class) {
                Rollup.Snapshot before = Rollup.snapshot(c, id);
                if (!date.equals(was)) {
                    // while the score log is on, each person's score as it stood on the day being left
                    if (SettingController.ON.equals(SettingController.value(c, id, SettingController.SCORE_LOG))) {
                        for (Rollup.Figures f : before.people().values()) {
                            Audit.record("SCORE sheet=" + id + " by=" + user + " name=" + f.name()
                                    + " score=" + f.score());
                        }
                    }
                    // each person's due-total as it stood on the day being left, in list order
                    for (Rollup.Figures f : before.people().values()) {
                        Audit.record("SNAPSHOT sheet=" + id + " by=" + user + " name=" + f.name()
                                + " due-total=" + f.dueTotal());
                    }
                    // the sheet as it stands is how it stood at the end of the today it leaves
                    SheetHistory.keep(c, id, was);
                    // and each person keeps their snapshot line
                    try (PreparedStatement snap = c.prepareStatement(
                            "INSERT INTO person_snapshot (person_id, sheet_id, snapshot_day, due_total) VALUES (?, ?, ?, ?)")) {
                        for (Map.Entry<Long, Rollup.Figures> e : before.people().entrySet()) {
                            snap.setLong(1, e.getKey());
                            snap.setString(2, id);
                            snap.setDate(3, Date.valueOf(was));
                            snap.setString(4, e.getValue().dueTotal());
                            snap.addBatch();
                        }
                        snap.executeBatch();
                    }
                }
                if (ps.executeUpdate() == 0) {
                    throw new BadRequestResponse("no such sheet");
                }
                // Changing today has no audit line of its own: only the periods it closes (past their
                // grace days) and the figures it moves.
                if (!date.equals(was)) {
                    ClaimController.releaseLocks(c, id); // a claim's lock lasts only while today stays
                }
                PeriodController.autoClose(c, id, user, date);
                Rollup.record(c, id, user, before);
            }
        }
        ctx.json(Map.of("id", id, "today", date.toString()));
    }

    /**
     * The sheet's today. Every date-dependent decision and default date in the app uses this, never
     * the real clock.
     */
    public static LocalDate today(String sheetId) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("no such sheet");
                }
                Date d = rs.getDate(1);
                return d == null ? LocalDate.now() : d.toLocalDate();
            }
        }
    }

    /** A strict yyyy-mm-dd date, or null when the text is not one. */
    static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim(), ISO_DATE);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
