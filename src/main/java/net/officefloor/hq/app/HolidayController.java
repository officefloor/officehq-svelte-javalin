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
 * The sheet's holidays. A date is added to the list (HOLIDAY_ADDED date=<date>); a date already on
 * it is refused (409) and writes nothing. A claim's due-by, fixed when it is created, counts business
 * days past the holidays on the list at that moment ({@link #dueBy}). Adding a holiday re-fixes the due-by of every
 * claim on the sheet that is not SETTLED or VOID and whose due-by is on or after the new holiday: it is worked out
 * again from the claim's date, with the terms it was fixed with (those in force on the day it was created), over the holidays now on the sheet
 * ({@link #redate}). HOLIDAY_ADDED is followed by the rollup lines when any figure moved.
 */
public final class HolidayController {

    private HolidayController() {
    }

    /** GET /api/sheets/{id}/holidays — the sheet's holidays, earliest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<String> out = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT holiday FROM sheet_holiday WHERE sheet_id = ? ORDER BY holiday")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate().toString());
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/holidays {date} — add a holiday to the sheet's list. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object raw = body.get("date");
        String text = raw == null ? "" : raw.toString().trim();
        LocalDate date;
        try {
            date = LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the holiday must be a date (yyyy-mm-dd)");
        }
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist; locks it
            if (holidays(c, sheet).contains(date)) {
                throw new ConflictResponse("that date is already a holiday");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_holiday (sheet_id, holiday) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.executeUpdate();
            }
            redate(c, sheet, date);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("HOLIDAY_ADDED", sheet, user, "date=" + date),
                    c, sheet, user, before));
            return null;
        });
        ctx.status(201).json(Map.of("date", date.toString()));
    }

    private record Open(long id, long personId, LocalDate date, LocalDate dueBy, LocalDate created) {
    }

    /**
     * Re-fix the due-by of each claim not SETTLED or VOID whose due-by is on or after {@code holiday}, over
     * the holidays now on the sheet; a claim whose due-by moves is recorded to its history.
     */
    private static void redate(Connection c, String sheet, LocalDate holiday) throws SQLException {
        List<Open> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, claim_date, due_by, created_on FROM claim WHERE sheet_id = ? AND due_by >= ?"
                        + " AND status NOT IN ('SETTLED', 'VOID') AND NOT due_by_set ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(holiday));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(new Open(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate(),
                            rs.getDate(5).toLocalDate()));
                }
            }
        }
        if (claims.isEmpty()) {
            return;
        }
        Set<LocalDate> days = holidays(c, sheet);
        for (Open o : claims) {
            LocalDate dueBy = businessDaysAfter(days, o.date(), SettingsController.termsOn(c, sheet, o.personId(), o.created()));
            if (dueBy.equals(o.dueBy())) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(dueBy));
                ps.setLong(2, o.id());
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            History.claim(c, sheet, o.id());
        }
    }

    /**
     * A claim's due-by: the {@code terms}-th business day after its date, counting forward from the day
     * after it and skipping every Saturday, Sunday and holiday on the sheet's list now (terms 0: the date itself).
     */
    static LocalDate dueBy(Connection c, String sheet, LocalDate date, int terms) throws SQLException {
        return businessDaysAfter(holidays(c, sheet), date, terms);
    }

    /** The {@code days}-th day after {@code date} that is neither a Saturday, a Sunday nor one of the holidays. */
    static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int days) {
        LocalDate d = date;
        for (int counted = 0; counted < days; ) {
            d = d.plusDays(1);
            java.time.DayOfWeek dow = d.getDayOfWeek();
            if (dow != java.time.DayOfWeek.SATURDAY && dow != java.time.DayOfWeek.SUNDAY && !holidays.contains(d)) {
                counted++;
            }
        }
        return d;
    }

    static Set<LocalDate> holidays(Connection c, String sheet) throws SQLException {
        Set<LocalDate> out = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT holiday FROM sheet_holiday WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
