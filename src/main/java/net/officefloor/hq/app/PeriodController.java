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

/**
 * The sheet's periods: a name unique on the sheet (without regard to case) and a from and to date,
 * inclusive, with no two periods overlapping. A claim belongs to the period whose dates contain its
 * date, or to none.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /** A period as the screen shows it: dates as YYYY-MM-DD. */
    record Period(long id, String name, String from, String to) {
    }

    record AddPeriod(String sheet, String user, String name, String from, String to) {
    }

    /** GET /api/sheets/{sheet}/periods -> [{id, name, from, to}] by from-date. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Period> periods = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(new Period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                            rs.getDate(4).toLocalDate().toString()));
                }
            }
        }
        ctx.json(periods);
    }

    /**
     * POST /api/periods {sheet, user, name, from, to} -> {id, name, from, to}; refused (400) for a blank
     * name or a bad date or a from after its to, and (409) for a name already on the sheet or dates
     * that overlap another period.
     */
    public static void add(Context ctx) throws SQLException {
        AddPeriod body = ctx.bodyAsClass(AddPeriod.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A period needs a name");
        }
        LocalDate from = date(body.from(), "from");
        LocalDate to = date(body.to(), "to");
        if (from.isAfter(to)) {
            throw new BadRequestResponse("The from-date must be on or before the to-date");
        }
        SheetController.today(sheet); // the sheet must exist
        long id;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Lock the sheet's row, so two adds on one sheet are checked one at a time.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM period WHERE sheet_id = ? AND (name_key = LOWER(?) OR (from_date <= ? AND to_date >= ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(to));
                    ps.setDate(4, Date.valueOf(from));
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) > 0) {
                            throw new ConflictResponse("The name is taken, or the dates overlap another period");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                        PreparedStatement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                Audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name + " from=" + from
                        + " to=" + to);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(new Period(id, name, from.toString(), to.toString()));
    }

    private static LocalDate date(String text, String which) {
        try {
            return LocalDate.parse(trimmed(text));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + "-date must be a date (YYYY-MM-DD)");
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
