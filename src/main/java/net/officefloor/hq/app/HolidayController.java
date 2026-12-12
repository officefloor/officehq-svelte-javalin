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
import java.util.List;
import java.util.Set;

/**
 * The sheet's holidays: dates, each on the list once. A claim's due-by, when it is fixed at
 * creation, counts business days past them ({@link #dueBy}); a holiday added later re-fixes the
 * due-by of every claim not SETTLED or VOID whose due-by is on or after it ({@link #redate}).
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
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (dates(c, sheet).contains(date)) {
                throw new ConflictResponse("That date is already a holiday");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            redate(c, sheet, date);
            Audit.change("HOLIDAY_ADDED", sheet, by, "date=" + date);
            before.audit(c, by);
            return null;
        });
        ctx.status(201).json(new HolidayInput(date.toString()));
    }

    /**
     * Works out again, over the sheet's holidays now, the due-by of every claim on the sheet that is not
     * SETTLED or VOID and whose due-by is on or after {@code from}: from the claim's date, with the
     * terms it was fixed with. A due-by a steward set directly stays as set.
     */
    static void redate(Connection c, String sheet, LocalDate from) throws SQLException {
        Set<LocalDate> holidays = dates(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, claim_date, terms_days, due_by FROM claim WHERE sheet_id = ?"
                        + " AND status NOT IN ('SETTLED', 'VOID', 'DELETED') AND NOT due_by_set AND due_by >= ?");
                PreparedStatement up = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate dueBy = businessDaysAfter(holidays, rs.getDate(2).toLocalDate(), rs.getInt(3));
                    if (!dueBy.equals(rs.getDate(4).toLocalDate())) {
                        up.setDate(1, Date.valueOf(dueBy));
                        up.setLong(2, rs.getLong(1));
                        up.executeUpdate();
                    }
                }
            }
        }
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

    /**
     * The due-by of a claim dated {@code date} with {@code terms}: the terms-th business day after
     * the date, counting forward from the day after it and skipping every Saturday, Sunday and
     * holiday on the sheet. Terms of 0: the claim's date itself.
     */
    static LocalDate dueBy(Connection c, String sheet, LocalDate date, int terms) throws SQLException {
        return businessDaysAfter(dates(c, sheet), date, terms);
    }

    /** The {@code n}-th business day after {@code date} (a weekday not in {@code holidays}). */
    public static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int n) {
        LocalDate d = date;
        for (int left = n; left > 0; ) {
            d = d.plusDays(1);
            if (isBusinessDay(holidays, d)) {
                left--;
            }
        }
        return d;
    }

    static boolean isBusinessDay(Set<LocalDate> holidays, LocalDate d) {
        java.time.DayOfWeek w = d.getDayOfWeek();
        return w != java.time.DayOfWeek.SATURDAY && w != java.time.DayOfWeek.SUNDAY && !holidays.contains(d);
    }
}
