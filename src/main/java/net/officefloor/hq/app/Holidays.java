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
 * The sheet's list of holidays. A claim's due-by, when it is fixed at creation, is the terms-th
 * business day after its date: counting forward from the day after, skipping every Saturday, Sunday
 * and holiday on the list then. A holiday added later leaves existing due-by dates as they are.
 */
public final class Holidays {

    private Holidays() {
    }

    public record HolidayForm(String date) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(list(c, sheet));
        }
    }

    /** Add a holiday; a date that is not one (400) or already on the list (409) is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        HolidayForm form = ctx.bodyAsClass(HolidayForm.class);
        String text = form == null || form.date() == null ? "" : form.date().trim();
        LocalDate date;
        try {
            date = LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A holiday is a date as YYYY-MM-DD");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (of(c, sheet).contains(date)) {
                throw new ConflictResponse("The date is already a holiday");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            Audit.change("HOLIDAY_ADDED", sheet, user, "date=" + date);
            ctx.json(list(c, sheet));
        });
    }

    /** The sheet's holidays. */
    static Set<LocalDate> of(Connection c, String sheet) throws SQLException {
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

    /**
     * The terms-th business day after a date on the sheet: counting from the day after, skipping
     * Saturdays, Sundays and the sheet's holidays. Terms of 0 give the date itself.
     */
    static LocalDate businessDaysAfter(Connection c, String sheet, LocalDate date, int terms) throws SQLException {
        return businessDaysAfter(of(c, sheet), date, terms);
    }

    /** The terms-th business day after a date, skipping Saturdays, Sundays and these holidays. */
    public static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int terms) {
        LocalDate d = date;
        for (int left = terms; left > 0; ) {
            d = d.plusDays(1);
            if (isBusinessDay(holidays, d)) {
                left--;
            }
        }
        return d;
    }

    private static boolean isBusinessDay(Set<LocalDate> holidays, LocalDate d) {
        java.time.DayOfWeek w = d.getDayOfWeek();
        return w != java.time.DayOfWeek.SATURDAY && w != java.time.DayOfWeek.SUNDAY && !holidays.contains(d);
    }

    private static List<String> list(Connection c, String sheet) throws SQLException {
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

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
