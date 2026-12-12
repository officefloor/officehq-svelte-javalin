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
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The holidays of a sheet: dates, each at most once. A claim's due-by, fixed when it is created, is
 * moved past the holidays on the sheet at that moment ({@link #nextWorkingDay}).
 */
public final class HolidayController {

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private HolidayController() {
    }

    /** GET /api/sheets/{id}/holidays — the sheet's holidays, earliest first (yyyy-mm-dd). */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<String> dates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT holiday_date FROM holiday WHERE sheet_id = ? ORDER BY holiday_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dates.add(rs.getDate(1).toLocalDate().toString());
                }
            }
        }
        ctx.json(dates);
    }

    /** POST /api/sheets/{id}/holidays {date} — adds a holiday; a date already on the list is refused. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(text(ctx.bodyAsClass(Map.class).get("date")), ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The holiday must be a date, yyyy-mm-dd");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // Locks the sheet row so two additions of the same date cannot both insert.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("Load the sheet first");
                    }
                }
            }
            if (isHoliday(c, sheet, date)) {
                throw new ConflictResponse("That date is already a holiday", Map.of("reason", "DUPLICATE"));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            Audit.change("HOLIDAY_ADDED", sheet, user, "date=" + date);
            c.commit();
        }
        ctx.json(Map.of("date", date.toString()));
    }

    static boolean isHoliday(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM holiday WHERE sheet_id = ? AND holiday_date = ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** {@code date} itself when it is not a holiday of the sheet, else the next day that is not. */
    static LocalDate nextWorkingDay(Connection c, String sheet, LocalDate date) throws SQLException {
        LocalDate d = date;
        while (isHoliday(c, sheet, d)) {
            d = d.plusDays(1);
        }
        return d;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
