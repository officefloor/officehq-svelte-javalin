package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The holidays of a sheet: dates, each at most once. A claim's due-by, fixed when it is created, is
 * counted in business days, skipping weekends and the holidays on the sheet at that moment
 * ({@link #addBusinessDays}). Adding a holiday re-fixes the due-by of the claims it may move
 * ({@link #refix}), with the terms each was fixed with, and is followed by the rollup.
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
            Rollup.Snapshot before = Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            Audit.change("HOLIDAY_ADDED", sheet, user, "date=" + date);
            refix(c, sheet, date);
            Rollup.audit(c, sheet, user, before);
            c.commit();
        }
        ctx.json(Map.of("date", date.toString()));
    }

    /**
     * Re-fixes the due-by of every claim on the sheet that is not SETTLED or VOID and whose due-by is
     * on or after the new holiday: worked out again from the claim's date, with the terms it was
     * fixed with, over the holidays now on the sheet. A due-by a steward set directly stays as set.
     */
    private static void refix(Connection c, String sheet, LocalDate holiday) throws SQLException {
        Set<LocalDate> holidays = holidaysOf(c, sheet);
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT id, claim_date, terms FROM claim WHERE sheet_id = ? AND status NOT IN ('SETTLED', 'VOID') "
                        + "AND due_by >= ? AND terms IS NOT NULL AND NOT due_by_set");
                PreparedStatement upd = c.prepareStatement(
                        "UPDATE claim SET due_by = ? WHERE id = ? AND sheet_id = ?")) {
            sel.setString(1, sheet);
            sel.setDate(2, Date.valueOf(holiday));
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    LocalDate dueBy = addBusinessDays(holidays, rs.getDate(2).toLocalDate(), rs.getInt(3));
                    upd.setDate(1, Date.valueOf(dueBy));
                    upd.setLong(2, rs.getLong(1));
                    upd.setString(3, sheet);
                    upd.addBatch();
                }
            }
            upd.executeBatch();
        }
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

    /** The sheet's holidays, as they stand now. */
    static Set<LocalDate> holidaysOf(Connection c, String sheet) throws SQLException {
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

    /**
     * The {@code days}-th business day after {@code date} (the date itself for 0 days): counting
     * forward from the day after it, skipping every Saturday, Sunday and holiday of the sheet.
     */
    static LocalDate addBusinessDays(Connection c, String sheet, LocalDate date, int days) throws SQLException {
        return addBusinessDays(holidaysOf(c, sheet), date, days);
    }

    /** As {@link #addBusinessDays(Connection, String, LocalDate, int)}, against the given holidays. */
    public static LocalDate addBusinessDays(Set<LocalDate> holidays, LocalDate date, int days) {
        LocalDate d = date;
        int counted = 0;
        while (counted < days) {
            d = d.plusDays(1);
            if (isBusinessDay(holidays, d)) {
                counted++;
            }
        }
        return d;
    }

    /** Whether the date is neither a Saturday, a Sunday nor one of the holidays. */
    public static boolean isBusinessDay(Set<LocalDate> holidays, LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !holidays.contains(date);
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
