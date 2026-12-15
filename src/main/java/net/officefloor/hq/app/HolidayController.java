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
 * The sheet's holidays. A claim's due-by, when it is fixed at creation, counts business days: it is the
 * terms-th day after the claim's date that is neither a Saturday, a Sunday nor one of the sheet's
 * holidays. A claim keeps the terms it was fixed with; adding a holiday works the due-by out again, with those
 * terms over the holidays now on the sheet, for every claim that is not SETTLED or VOID and whose due-by is on or
 * after the new holiday.
 */
public final class HolidayController {

    private HolidayController() {
    }

    record AddHoliday(String sheet, String user, String date) {
    }

    /** GET /api/sheets/{sheet}/holidays -> ["YYYY-MM-DD", ...] in date order. */
    public static void list(Context ctx) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> list = new ArrayList<>();
            for (LocalDate d : of(c, ctx.pathParam("sheet"))) {
                list.add(d.toString());
            }
            list.sort(null);
            ctx.json(list);
        }
    }

    /** POST /api/holidays {sheet, user, date} -> {date}; a date already on the list is refused (409). */
    public static void add(Context ctx) throws SQLException {
        AddHoliday body = ctx.bodyAsClass(AddHoliday.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(trimmed(body.date()));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The holiday must be a date (YYYY-MM-DD)");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, sheet); // locks the sheet's row, so two adds of one date cannot both insert
                if (of(c, sheet).contains(date)) {
                    throw new ConflictResponse("That date is already a holiday");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(date));
                    ps.executeUpdate();
                }
                refix(c, sheet, date);
                Audit.record("HOLIDAY_ADDED sheet=" + sheet + " by=" + user + " date=" + date);
                rollup.audit(c, sheet, user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("date", date.toString()));
    }

    private record Fixed(long id, LocalDate date, int terms, LocalDate dueBy) {
    }

    /**
     * Works the due-by out again, with the terms it was fixed with over the sheet's holidays as they are now,
     * for every claim on the sheet that is not SETTLED or VOID, whose due-by a steward did not set directly and whose due-by is on or after {@code holiday};
     * a claim whose due-by moves gets a new version, so the as-of views follow.
     */
    private static void refix(Connection c, String sheet, LocalDate holiday) throws SQLException {
        List<Fixed> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, claim_date, terms, due_by FROM claim WHERE sheet_id = ?"
                + " AND status NOT IN ('SETTLED', 'VOID', 'DELETED') AND NOT due_by_set AND due_by >= ? ORDER BY id FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(holiday));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(new Fixed(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getInt(3), rs.getDate(4).toLocalDate()));
                }
            }
        }
        Set<LocalDate> holidays = of(c, sheet);
        for (Fixed f : claims) {
            LocalDate dueBy = businessDaysAfter(f.date(), f.terms(), holidays);
            if (dueBy.equals(f.dueBy())) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(dueBy));
                ps.setLong(2, f.id());
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            ClaimLog.version(c, sheet, f.id());
        }
    }

    /** The sheet's holidays. */
    static Set<LocalDate> of(Connection c, String sheet) throws SQLException {
        Set<LocalDate> days = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT holiday_date FROM holiday WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    days.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return days;
    }

    /** The due-by of a claim dated {@code date} with {@code terms}: the terms-th business day after it on the sheet. */
    static LocalDate dueBy(Connection c, String sheet, LocalDate date, int terms) throws SQLException {
        return businessDaysAfter(date, terms, of(c, sheet));
    }

    /**
     * The {@code terms}-th business day after {@code date}, counting from the day after and skipping every
     * Saturday, Sunday and day in {@code holidays}; {@code date} itself when the terms are 0.
     */
    static LocalDate businessDaysAfter(LocalDate date, int terms, Set<LocalDate> holidays) {
        LocalDate d = date;
        for (int n = 0; n < terms; ) {
            d = d.plusDays(1);
            if (isBusinessDay(d, holidays)) {
                n++;
            }
        }
        return d;
    }

    /** Whether {@code d} is neither a Saturday, a Sunday nor one of {@code holidays}. */
    static boolean isBusinessDay(LocalDate d, Set<LocalDate> holidays) {
        java.time.DayOfWeek w = d.getDayOfWeek();
        return w != java.time.DayOfWeek.SATURDAY && w != java.time.DayOfWeek.SUNDAY && !holidays.contains(d);
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
