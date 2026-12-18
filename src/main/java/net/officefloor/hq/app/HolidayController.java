package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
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
import java.util.Set;

/**
 * The sheet's holidays. A claim's due-by, when fixed at creation, is moved past the holidays on the
 * sheet then (see {@link #pastHolidays}); a holiday added later leaves existing due-by dates as they are.
 */
public final class HolidayController {

    private HolidayController() {
    }

    /** The request body of a holiday. */
    public record HolidayBody(String date) {
    }

    /** GET /api/sheets/{id}/holidays — the sheet's holidays (YYYY-MM-DD), in date order. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(holidays(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/holidays — add a holiday. Refused, writing nothing: a missing or bad date
     * (400); a date already on the list (409).
     */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        HolidayBody body = ctx.bodyAsClass(HolidayBody.class);
        String typed = body == null || body.date() == null ? "" : body.date().trim();
        LocalDate date;
        try {
            date = LocalDate.parse(typed);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the date must be a date (YYYY-MM-DD)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                if (dates(c, sheet).contains(date)) {
                    throw new ConflictResponse(date + " is already a holiday");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(date));
                    ps.executeUpdate();
                }
                Audit.record("HOLIDAY_ADDED sheet=" + sheet + " by=" + user + " date=" + date);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(holidays(c, sheet));
        }
    }

    /** The date, or when it is a holiday on the sheet, the next day that is not one. */
    static LocalDate pastHolidays(Connection c, String sheet, LocalDate date) throws SQLException {
        Set<LocalDate> holidays = dates(c, sheet);
        while (holidays.contains(date)) {
            date = date.plusDays(1);
        }
        return date;
    }

    private static Set<LocalDate> dates(Connection c, String sheet) throws SQLException {
        Set<LocalDate> out = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT holiday_date FROM holiday WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return out;
    }

    private static List<String> holidays(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT holiday_date FROM holiday WHERE sheet_id = ? ORDER BY holiday_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate().toString());
                }
            }
        }
        return out;
    }
}
