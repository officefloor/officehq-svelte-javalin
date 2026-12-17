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
 * it is refused (409) and writes nothing. A claim's due-by, fixed when it is created, counts business
 * days past the holidays on the list at that moment ({@link #dueBy}). A holiday added later leaves existing due-by dates as they are.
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

    /**
     * A claim's due-by: the {@code terms}-th business day after its date, counting forward from the day
     * after it and skipping every Saturday, Sunday and holiday on the sheet's list now (terms 0: the date itself).
     */
    static LocalDate dueBy(Connection c, String sheet, LocalDate date, int terms) throws SQLException {
        return businessDaysAfter(holidays(c, sheet), date, terms);
    }

    /** The {@code days}-th day after {@code date} that is neither a Saturday, a Sunday nor one of the holidays. */
    static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int days) {
        LocalDate d = date;
        for (int counted = 0; counted < days; ) {
            d = d.plusDays(1);
            java.time.DayOfWeek dow = d.getDayOfWeek();
            if (dow != java.time.DayOfWeek.SATURDAY && dow != java.time.DayOfWeek.SUNDAY && !holidays.contains(d)) {
                counted++;
            }
        }
        return d;
    }

    static Set<LocalDate> holidays(Connection c, String sheet) throws SQLException {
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
