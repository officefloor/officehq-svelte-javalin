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
 * The sheet's holidays: dates skipped, with weekends, when a claim's due-by is counted in business
 * days at its creation (see {@link SettingsController#dueBy}). Adding one re-fixes the due-by of each
 * claim not SETTLED or VOID whose due-by is on or after it. A date already on the list is refused.
 */
public final class HolidayController {

    private HolidayController() {
    }

    /**
     * POST /api/sheets/{id}/holidays with body {"date": "yyyy-MM-dd"}: adds a holiday; refused (409)
     * when the date is already on the list. Writes HOLIDAY_ADDED (then the rollup lines when a
     * re-fixed due-by moved a figure). Returns {"holidays": all holidays, "people": the people with
     * their claims as they are now}.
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
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            refixDueBys(c, sheet, date);
            Audit.commit(c, sheet, user, before, Audit.line("HOLIDAY_ADDED", sheet, user, "date", date.toString()));
            ctx.json(java.util.Map.of("holidays", bySheet(c, sheet), "people", PersonController.list(c, sheet)));
        }
    }

    /**
     * Works out again the due-by of every claim on the sheet not SETTLED or VOID whose due-by is on
     * or after the new holiday {@code date}: the terms-th business day after its date, with the
     * terms it was fixed with, over the holidays now on the sheet. A claim whose due-by a steward
     * set directly keeps no terms and is left as set.
     */
    static void refixDueBys(Connection c, String sheet, LocalDate date) throws SQLException {
        Set<LocalDate> holidays = dates(c, sheet);
        record Row(long id, LocalDate date, int terms, LocalDate dueBy) {
        }
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, claim_date, terms, due_by FROM claim WHERE sheet_id = ? AND status NOT IN ('SETTLED', 'VOID') "
                        + "AND due_by IS NOT NULL AND terms IS NOT NULL AND due_by >= ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new Row(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getInt(3),
                            rs.getDate(4).toLocalDate()));
                }
            }
        }
        try (PreparedStatement up = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ? AND sheet_id = ?")) {
            for (Row r : rows) {
                LocalDate fresh = businessDaysAfter(holidays, r.date(), r.terms());
                if (!fresh.equals(r.dueBy())) {
                    up.setDate(1, Date.valueOf(fresh));
                    up.setLong(2, r.id());
                    up.setString(3, sheet);
                    up.addBatch();
                }
            }
            up.executeBatch();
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
    public static Set<LocalDate> dates(Connection c, String sheet) throws SQLException {
        Set<LocalDate> out = new HashSet<>();
        for (String d : bySheet(c, sheet)) {
            out.add(LocalDate.parse(d));
        }
        return out;
    }

    /**
     * The {@code days}-th business day after {@code date}: counting forward from the day after it,
     * skipping every Saturday, Sunday and one of {@code holidays}. Zero days is the date itself.
     */
    public static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int days) {
        LocalDate d = date;
        for (int left = days; left > 0; ) {
            d = d.plusDays(1);
            if (isBusinessDay(holidays, d)) {
                left--;
            }
        }
        return d;
    }

    /** Whether {@code d} is neither a Saturday, a Sunday nor one of {@code holidays}. */
    public static boolean isBusinessDay(Set<LocalDate> holidays, LocalDate d) {
        java.time.DayOfWeek w = d.getDayOfWeek();
        return w != java.time.DayOfWeek.SATURDAY && w != java.time.DayOfWeek.SUNDAY && !holidays.contains(d);
    }

    /** Body of a holiday add; {@code date} is yyyy-MM-dd. */
    public record HolidayRequest(String date) {
    }
}
