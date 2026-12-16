package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's holidays. A claim's due-by, fixed at its creation, is moved past the holidays on the
 * sheet then ({@link #nextWorkingDay}); a holiday added later leaves existing due-by dates as they are.
 */
public final class HolidayController {

    private HolidayController() {
    }

    /** POST /api/sheets/{id}/holidays — body {@code {"date"}}; a date already on the list is refused. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        HolidayRequest body = ctx.bodyAsClass(HolidayRequest.class);
        String raw = body == null || body.date() == null ? "" : body.date().trim();
        if (raw.isEmpty()) {
            throw new BadRequestResponse("Enter the holiday's date.");
        }
        LocalDate day;
        try {
            day = LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the holiday's date as YYYY-MM-DD.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_holiday (sheet_id, holiday_date, by_user) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(day));
                ps.setString(3, by);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse(day + " is already on the list of holidays.");
                }
                throw e;
            }
            Audit.change("HOLIDAY_ADDED", sheet, by, "date=" + day);
            ctx.json(list(c, sheet));
        }
    }

    /** GET /api/sheets/{id}/holidays — the sheet's holidays, earliest first. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            ctx.json(list(c, sheet));
        }
    }

    static List<String> list(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT holiday_date FROM sheet_holiday WHERE sheet_id = ? ORDER BY holiday_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate().toString());
                }
            }
        }
        return out;
    }

    /** The day itself when it is not a holiday on the sheet, else the next day that is not. */
    static LocalDate nextWorkingDay(Connection c, String sheet, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM sheet_holiday WHERE sheet_id = ? AND holiday_date = ?")) {
            ps.setString(1, sheet);
            while (true) {
                ps.setDate(2, Date.valueOf(day));
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return day;
                    }
                }
                day = day.plusDays(1);
            }
        }
    }

    public record HolidayRequest(String date) {
    }
}
