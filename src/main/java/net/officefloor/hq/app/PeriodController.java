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
 * Periods on a sheet: a name (unique on the sheet, without regard to case) and a from and to date,
 * both inclusive; no two periods on a sheet overlap. A claim belongs to the period whose dates
 * contain its date, or to none; the front end works that, and each period's due-total, out from
 * the periods listed here.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /** A period as the front end sees it; dates are YYYY-MM-DD. */
    public record Period(long id, String name, String from, String to) {
    }

    /** The request body of an add. */
    public record PeriodBody(String name, String from, String to) {
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(periods(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/periods — add a period; answers every period as it now is. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        PeriodBody body = ctx.bodyAsClass(PeriodBody.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a period needs a name");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
            // A blank from-date takes the sheet's today.
            LocalDate from = body.from() == null || body.from().isBlank() ? today : date(body.from(), "from");
            LocalDate to = date(body.to(), "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("the to-date must be on or after the from-date");
            }
            c.setAutoCommit(false);
            try {
                // Lock the sheet's row so two users adding overlapping periods at once cannot both
                // pass the overlap check.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("the name is already in use on this sheet");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(to));
                    ps.setDate(3, Date.valueOf(from));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("the period overlaps another period");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.executeUpdate();
                }
                Audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name
                        + " from=" + from + " to=" + to);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    private static List<Period> periods(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Period(rs.getLong(1), rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getDate(4).toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    private static LocalDate date(String raw, String which) {
        try {
            return LocalDate.parse(raw == null ? "" : raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the " + which + "-date must be a date, YYYY-MM-DD");
        }
    }
}
