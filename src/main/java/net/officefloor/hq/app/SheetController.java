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
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setString(2, id);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("no such sheet");
                    }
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

    /** The request body of {@link #setToday(Context)}. */
    public record TodayBody(String today) {
    }

    private static Map<String, Object> sheet(Connection c, String id, LocalDate today) throws SQLException {
        return Map.of("id", id, "today", today.toString(), "archived", archived(c, id));
    }
}
