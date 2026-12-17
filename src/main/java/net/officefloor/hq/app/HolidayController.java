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
 * The sheet's holidays. A claim's due-by, fixed at its creation, counts its terms in business days,
 * skipping the weekends and the holidays on the sheet then ({@link #businessDaysAfter}). A holiday
 * added later re-fixes the due-by of every claim that is not SETTLED or VOID and whose due-by is on
 * or after it ({@link #redate}).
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
            redate(c, sheet, day);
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

    /**
     * Works out again, over the sheet's holidays now, the due-by of every claim of the sheet that is
     * not SETTLED or VOID and whose due-by is on or after the holiday: from the claim's date, with the
     * terms it was fixed with. A due-by a steward set directly stays as set.
     */
    private static void redate(Connection c, String sheet, LocalDate holiday) throws SQLException {
        java.util.Set<LocalDate> holidays = new java.util.HashSet<>();
        for (String d : list(c, sheet)) {
            holidays.add(LocalDate.parse(d));
        }
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT id, claim_date, terms, due_by FROM claim WHERE sheet_id = ? AND status NOT IN ('SETTLED', 'VOID', 'DELETED')"
                        + " AND NOT due_by_set AND due_by >= ?");
                PreparedStatement upd = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            sel.setString(1, sheet);
            sel.setDate(2, Date.valueOf(holiday));
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    LocalDate dueBy = businessDaysAfter(holidays, rs.getDate(2).toLocalDate(), rs.getInt(3));
                    if (!dueBy.equals(rs.getDate(4).toLocalDate())) {
                        upd.setDate(1, Date.valueOf(dueBy));
                        upd.setLong(2, rs.getLong(1));
                        upd.executeUpdate();
                    }
                }
            }
        }
    }

    /**
     * The terms-th business day after the date: counting forward from the day after it, skipping every
     * Saturday, Sunday and holiday on the sheet. With terms 0 it is the date itself.
     */
    static LocalDate businessDaysAfter(Connection c, String sheet, LocalDate date, int terms) throws SQLException {
        java.util.Set<LocalDate> holidays = new java.util.HashSet<>();
        for (String d : list(c, sheet)) {
            holidays.add(LocalDate.parse(d));
        }
        return businessDaysAfter(holidays, date, terms);
    }

    /** As above, against the given holidays. */
    public static LocalDate businessDaysAfter(java.util.Set<LocalDate> holidays, LocalDate date, int terms) {
        LocalDate day = date;
        int counted = 0;
        while (counted < terms) {
            day = day.plusDays(1);
            java.time.DayOfWeek dow = day.getDayOfWeek();
            if (dow != java.time.DayOfWeek.SATURDAY && dow != java.time.DayOfWeek.SUNDAY && !holidays.contains(day)) {
                counted++;
            }
        }
        return day;
    }

    public record HolidayRequest(String date) {
    }
}
