package net.officefloor.hq.app;

import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The sheet's holidays: dates a claim's due-by is moved past when it is fixed at creation (see
 * {@link SettingsController#dueBy}). A date already on the list is refused.
 */
public final class HolidayController {

    private HolidayController() {
    }

    /**
     * POST /api/sheets/{id}/holidays with body {"date": "yyyy-MM-dd"}: adds a holiday; refused (409)
     * when the date is already on the list. Writes HOLIDAY_ADDED. Returns all holidays.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        HolidayRequest req = ctx.bodyAsClass(HolidayRequest.class);
        LocalDate date = SheetController.parseDate(req == null ? null : req.date());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (dates(c, sheet).contains(date)) {
                c.rollback();
                throw new ConflictResponse("that date is already a holiday");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("HOLIDAY_ADDED", sheet, user, "date", date.toString()));
            ctx.json(bySheet(c, sheet));
        }
    }

    /** The sheet's holidays, earliest first, as yyyy-MM-dd. */
    public static List<String> bySheet(Connection c, String sheet) throws SQLException {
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

    /** The sheet's holidays as the store holds them now. */
    static Set<LocalDate> dates(Connection c, String sheet) throws SQLException {
        Set<LocalDate> out = new HashSet<>();
        for (String d : bySheet(c, sheet)) {
            out.add(LocalDate.parse(d));
        }
        return out;
    }

    /** {@code date}, or when it is a holiday the next day that is not one. */
    static LocalDate pastHolidays(Connection c, String sheet, LocalDate date) throws SQLException {
        Set<LocalDate> holidays = dates(c, sheet);
        LocalDate d = date;
        while (holidays.contains(d)) {
            d = d.plusDays(1);
        }
        return d;
    }

    /** Body of a holiday add; {@code date} is yyyy-MM-dd. */
    public record HolidayRequest(String date) {
    }
}
