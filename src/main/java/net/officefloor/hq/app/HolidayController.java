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
 * The sheet's holidays: dates, each on the list once. A claim's due-by, when it is fixed at
 * creation, is moved past them ({@link #pastHolidays}); a holiday added later leaves existing
 * due-by dates as they are.
 */
public final class HolidayController {

    private HolidayController() {
    }

    public record HolidayInput(String date) {
    }

    /** GET /api/sheets/{id}/holidays — the sheet's holidays (yyyy-mm-dd), by date. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> out = new ArrayList<>();
            for (LocalDate d : dates(c, sheet)) {
                out.add(d.toString());
            }
            ctx.json(out);
        }
    }

    /** POST /api/sheets/{id}/holidays — adds a holiday; refused (409) when the date is already on the list. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        HolidayInput body = ctx.bodyAsClass(HolidayInput.class);
        LocalDate date;
        try {
            date = LocalDate.parse(body == null || body.date() == null ? "" : body.date().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The holiday's date must be yyyy-mm-dd");
        }
        Database.transaction(c -> {
            // Locks the sheet's row (404 when there is none), so holidays are added one at a time.
            Rollup.before(c, sheet);
            if (dates(c, sheet).contains(date)) {
                throw new ConflictResponse("That date is already a holiday");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            Audit.change("HOLIDAY_ADDED", sheet, by, "date=" + date);
            return null;
        });
        ctx.status(201).json(new HolidayInput(date.toString()));
    }

    /** The sheet's holidays, in date order. */
    static Set<LocalDate> dates(Connection c, String sheet) throws SQLException {
        Set<LocalDate> out = new java.util.TreeSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT holiday_date FROM holiday WHERE sheet_id = ? ORDER BY holiday_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return out;
    }

    /** {@code date} when it is not a holiday on the sheet, else the next day that is not one. */
    static LocalDate pastHolidays(Connection c, String sheet, LocalDate date) throws SQLException {
        Set<LocalDate> holidays = new HashSet<>(dates(c, sheet));
        while (holidays.contains(date)) {
            date = date.plusDays(1);
        }
        return date;
    }
}
