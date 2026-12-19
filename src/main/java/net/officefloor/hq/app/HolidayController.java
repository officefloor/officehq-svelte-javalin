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
 * The sheet's holidays. A claim's due-by, when fixed at creation, counts its terms in business days,
 * skipping weekends and the holidays on the sheet then (see {@link #businessDaysAfter}). Adding a holiday
 * re-fixes the due-by of every claim not SETTLED or VOID whose due-by is on or after it: worked out again
 * from the claim's date, with the terms it was fixed with, over the holidays now on the sheet.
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
                redate(c, sheet, date);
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

    /** Re-fixes the due-by of each claim not SETTLED or VOID whose due-by is on or after the holiday, but one a steward set directly. */
    private static void redate(Connection c, String sheet, LocalDate holiday) throws SQLException {
        Set<LocalDate> days = dates(c, sheet);
        record Due(long id, LocalDate date, int terms) {
        }
        List<Due> dues = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, claim_date, terms FROM claim WHERE sheet_id = ? AND due_by >= ? AND NOT due_by_set "
                        + "AND status NOT IN ('SETTLED', 'VOID') FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(holiday));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dues.add(new Due(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getInt(3)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            for (Due due : dues) {
                ps.setDate(1, Date.valueOf(businessDaysAfter(days, due.date(), due.terms())));
                ps.setLong(2, due.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /**
     * The terms-th business day after the date: counting forward from the day after it, skipping every
     * Saturday, Sunday and holiday on the sheet. With terms 0, the first business day on or after the date.
     */
    static LocalDate businessDaysAfter(Connection c, String sheet, LocalDate date, int terms) throws SQLException {
        return businessDaysAfter(dates(c, sheet), date, terms);
    }

    /** {@link #businessDaysAfter(Connection, String, LocalDate, int)} over the given holidays. */
    static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int terms) {
        LocalDate day = date;
        if (terms <= 0) {
            while (!isBusinessDay(holidays, day)) {
                day = day.plusDays(1);
            }
            return day;
        }
        int counted = 0;
        while (counted < terms) {
            day = day.plusDays(1);
            if (isBusinessDay(holidays, day)) {
                counted++;
            }
        }
        return day;
    }

    private static boolean isBusinessDay(Set<LocalDate> holidays, LocalDate day) {
        java.time.DayOfWeek dow = day.getDayOfWeek();
        return dow != java.time.DayOfWeek.SATURDAY && dow != java.time.DayOfWeek.SUNDAY && !holidays.contains(day);
    }

    static Set<LocalDate> dates(Connection c, String sheet) throws SQLException {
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
