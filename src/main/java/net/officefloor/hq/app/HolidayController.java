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
import java.util.Map;
import java.util.Set;

/**
 * The sheet's holidays. A date is added to the list (HOLIDAY_ADDED date=<date>); a date already on
 * it is refused (409) and writes nothing. A claim's due-by, fixed when it is created, is moved past
 * the holidays on the list at that moment ({@link #pastHolidays}): when it falls on a holiday it is
 * the next day that is not one. A holiday added later leaves existing due-by dates as they are.
 */
public final class HolidayController {

    private HolidayController() {
    }

    /** GET /api/sheets/{id}/holidays — the sheet's holidays, earliest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<String> out = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT holiday FROM sheet_holiday WHERE sheet_id = ? ORDER BY holiday")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate().toString());
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/holidays {date} — add a holiday to the sheet's list. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object raw = body.get("date");
        String text = raw == null ? "" : raw.toString().trim();
        LocalDate date;
        try {
            date = LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the holiday must be a date (yyyy-mm-dd)");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            if (holidays(c, sheet).contains(date)) {
                throw new ConflictResponse("that date is already a holiday");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_holiday (sheet_id, holiday) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("HOLIDAY_ADDED", sheet, user, "date=" + date));
            return null;
        });
        ctx.status(201).json(Map.of("date", date.toString()));
    }

    /** The date, or when it falls on one of the sheet's holidays, the next day that is not one. */
    static LocalDate pastHolidays(Connection c, String sheet, LocalDate date) throws SQLException {
        Set<LocalDate> holidays = holidays(c, sheet);
        while (holidays.contains(date)) {
            date = date.plusDays(1);
        }
        return date;
    }

    private static Set<LocalDate> holidays(Connection c, String sheet) throws SQLException {
        Set<LocalDate> out = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT holiday FROM sheet_holiday WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
