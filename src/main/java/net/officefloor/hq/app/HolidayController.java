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
 * The sheet's holidays: a list of dates, each at most once. A claim's due-by, fixed when the claim
 * is created, falls on no holiday on the sheet then: it is moved to the next day that is not one.
 */
public final class HolidayController {

    private HolidayController() {
    }

    /** A holiday on the sheet: its date (YYYY-MM-DD). */
    public record Holiday(String date) {
    }

    /** Body of POST /api/sheets/{id}/holidays. */
    public record HolidayRequest(String date) {
    }

    /** GET /api/sheets/{id}/holidays — the sheet's holidays (YYYY-MM-DD), earliest first. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(dates(c, sheet).stream().sorted().map(LocalDate::toString).toList());
        }
    }

    /** POST /api/sheets/{id}/holidays — add a date to the list; a date already on it is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        HolidayRequest body = ctx.bodyAsClass(HolidayRequest.class);
        if (body == null || body.date() == null || body.date().isBlank()) {
            throw new BadRequestResponse("A holiday needs a date");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(body.date().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A holiday is a date as YYYY-MM-DD");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            if (dates(c, sheet).contains(date)) {
                c.rollback();
                throw new ConflictResponse(date + " is already a holiday");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("HOLIDAY_ADDED", sheet, user, "date=" + date));
            ctx.status(201).json(new Holiday(date.toString()));
        }
    }

    /** {@code date}, or the next day after it that is not a holiday on the sheet. */
    static LocalDate pastHolidays(Connection c, String sheet, LocalDate date) throws SQLException {
        Set<LocalDate> holidays = dates(c, sheet);
        while (holidays.contains(date)) {
            date = date.plusDays(1);
        }
        return date;
    }

    private static Set<LocalDate> dates(Connection c, String sheet) throws SQLException {
        Set<LocalDate> dates = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT holiday_date FROM holiday WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dates.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return dates;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
