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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The sheet's holidays: a list of dates, each at most once. A claim's due-by, fixed when the claim
 * is created, is its terms counted in business days, skipping weekends and the holidays on the sheet then.
 * Adding a holiday works out again the due-by of each claim not SETTLED or VOID whose due-by is on or
 * after it, from its date with the terms it was fixed with, over the holidays on the sheet now.
 */
public final class HolidayController {

    private HolidayController() {
    }

    /** A holiday on the sheet: its date (YYYY-MM-DD). */
    public record Holiday(String date) {
    }

    /** Body of POST /api/sheets/{id}/holidays. */
    public record HolidayRequest(String date) {
    }

    /** GET /api/sheets/{id}/holidays — the sheet's holidays (YYYY-MM-DD), earliest first. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(dates(c, sheet).stream().sorted().map(LocalDate::toString).toList());
        }
    }

    /** POST /api/sheets/{id}/holidays — add a date to the list; a date already on it is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        HolidayRequest body = ctx.bodyAsClass(HolidayRequest.class);
        if (body == null || body.date() == null || body.date().isBlank()) {
            throw new BadRequestResponse("A holiday needs a date");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(body.date().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A holiday is a date as YYYY-MM-DD");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            if (dates(c, sheet).contains(date)) {
                c.rollback();
                throw new ConflictResponse(date + " is already a holiday");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO holiday (sheet_id, holiday_date) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            refix(c, sheet, date);
            List<String> lines = new ArrayList<>();
            lines.add(Audit.entry("HOLIDAY_ADDED", sheet, user, "date=" + date));
            lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            Audit.commitAndRecord(c, lines);
            ctx.status(201).json(new Holiday(date.toString()));
        }
    }

    /**
     * Works out again the due-by of every claim on the sheet that is neither SETTLED nor VOID and
     * whose due-by is on or after {@code holiday} and was not set directly by a steward: the terms-th business day after its date, for the
     * terms it was fixed with, over the holidays on the sheet now.
     */
    private static void refix(Connection c, String sheet, LocalDate holiday) throws SQLException {
        Set<LocalDate> holidays = dates(c, sheet);
        record Due(long id, LocalDate date, int terms, LocalDate dueBy) {
        }
        List<Due> dues = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, claim_date, terms, due_by FROM claim WHERE sheet_id = ? AND due_by >= ? "
                        + "AND status NOT IN ('SETTLED', 'VOID', 'DELETED') AND terms IS NOT NULL AND NOT due_by_set")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(holiday));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dues.add(new Due(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getInt(3),
                            rs.getDate(4).toLocalDate()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ? AND sheet_id = ?")) {
            for (Due due : dues) {
                LocalDate dueBy = businessDaysAfter(holidays, due.date(), due.terms());
                if (!dueBy.equals(due.dueBy())) {
                    ps.setDate(1, Date.valueOf(dueBy));
                    ps.setLong(2, due.id());
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
        }
    }

    /**
     * The {@code terms}-th business day after {@code date}: counting forward from the day after it,
     * skipping every Saturday, Sunday and holiday on the sheet now. Terms of 0 or less leave the date.
     */
    static LocalDate businessDaysAfter(Connection c, String sheet, LocalDate date, int terms) throws SQLException {
        return businessDaysAfter(dates(c, sheet), date, terms);
    }

    /** The {@code terms}-th day after {@code date} that is neither a weekend nor one of {@code holidays}. */
    static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int terms) {
        int counted = 0;
        while (counted < terms) {
            date = date.plusDays(1);
            if (isBusinessDay(holidays, date)) {
                counted++;
            }
        }
        return date;
    }

    static boolean isBusinessDay(Set<LocalDate> holidays, LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !holidays.contains(date);
    }

    static Set<LocalDate> dates(Connection c, String sheet) throws SQLException {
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

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
