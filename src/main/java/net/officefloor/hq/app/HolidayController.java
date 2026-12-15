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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The sheet's holidays: a list of dates. A claim's due-by, fixed when the claim is created, counts
 * business days past them, Saturdays and Sundays ({@link #businessDaysAfter}): the holidays on the sheet at that moment decide.
 * Adding a holiday re-fixes the due-by of every claim on the sheet that is not SETTLED or VOID and
 * whose due-by is on or after the new holiday: it is worked out again from the claim's date, with the
 * terms it was fixed with (claim.terms), over the holidays now on the sheet. A claim whose overdue
 * state or late charge moves as a result moves the figures, so HOLIDAY_ADDED is followed by the
 * rollup lines. A date already on the list is refused.
 */
public final class HolidayController {

    private HolidayController() {
    }

    record HolidayInput(String date) {
    }

    record Holiday(String date) {
    }

    /** GET /api/sheets/{id}/holidays -> [{date}] by date. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Holiday> list = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT holiday_date FROM holiday WHERE sheet_id = ? ORDER BY holiday_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Holiday(rs.getDate(1).toLocalDate().toString()));
                }
            }
        }
        ctx.json(list);
    }

    /** POST /api/sheets/{id}/holidays {date} -> {date}; a date already on the list is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        HolidayInput in = ctx.bodyAsClass(HolidayInput.class);
        LocalDate date = SheetController.parseDate(in == null ? null : in.date());
        if (date == null) {
            throw new BadRequestResponse("date must be a date yyyy-mm-dd");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (holidays(c, sheet).contains(date)) {
                    throw new ConflictResponse("that date is already a holiday");
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setDate(2, Date.valueOf(date));
                        ps.executeUpdate();
                    }
                    redate(c, sheet, date);
                    c.commit();
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("HOLIDAY_ADDED sheet=" + sheet + " by=" + user + " date=" + date);
                Rollup.record(c, sheet, user, before);
            }
        }
        ctx.json(new Holiday(date.toString()));
    }

    /**
     * Re-fixes the due-by of each claim on the sheet, not SETTLED or VOID, whose due-by is on or after
     * the holiday: its date's terms-th business day over the sheet's holidays now. A due-by a steward
     * set directly stays as set.
     */
    private static void redate(Connection c, String sheet, LocalDate holiday) throws SQLException {
        Set<LocalDate> holidays = holidays(c, sheet);
        try (PreparedStatement sel = c.prepareStatement("SELECT id, claim_date, terms FROM claim WHERE sheet_id = ?"
                + " AND status NOT IN ('SETTLED', 'VOID') AND NOT due_by_set AND due_by >= ?");
                PreparedStatement upd = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            sel.setString(1, sheet);
            sel.setDate(2, Date.valueOf(holiday));
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    upd.setDate(1, Date.valueOf(businessDaysAfter(rs.getDate(2).toLocalDate(), rs.getInt(3), holidays)));
                    upd.setLong(2, rs.getLong(1));
                    upd.addBatch();
                }
            }
            upd.executeBatch();
        }
    }

    /** The sheet's holidays now. */
    static Set<LocalDate> holidays(Connection c, String sheet) throws SQLException {
        Set<LocalDate> set = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT holiday_date FROM holiday WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    set.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return set;
    }

    /**
     * The days-th business day after a date: counting forward from the day after it, skipping every
     * Saturday, Sunday and holiday. 0 days is the date itself.
     */
    static LocalDate businessDaysAfter(LocalDate date, int days, Set<LocalDate> holidays) {
        LocalDate d = date;
        for (int left = days; left > 0;) {
            d = d.plusDays(1);
            if (isBusinessDay(d, holidays)) {
                left--;
            }
        }
        return d;
    }

    private static boolean isBusinessDay(LocalDate date, Set<LocalDate> holidays) {
        DayOfWeek dow = date.getDayOfWeek();
        return dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY && !holidays.contains(date);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
