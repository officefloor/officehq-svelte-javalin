package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * The sheet's own "today". Every decision that depends on the date, and every default date, must
 * use {@link #today(String)} and never the real clock.
 */
public final class SheetController {

    private SheetController() {
    }

    record SetToday(String id, String user, String today) {
    }

    /** The sheet's today; the sheet must exist. */
    public static LocalDate today(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /** POST /api/sheets/today {id, user, today} -> {id, today}. */
    public static void setToday(Context ctx) throws SQLException {
        SetToday body = ctx.bodyAsClass(SetToday.class);
        String id = trimmed(body.id());
        String user = trimmed(body.user());
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate today;
        try {
            today = LocalDate.parse(trimmed(body.today()));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Today must be a date (YYYY-MM-DD)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, id);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setString(2, id);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                // The user acts as a steward by the new today.
                DelegationController.noteActingFor(c, id, user);
                // With grace days set, the periods now past their grace are closed, as by hand.
                PeriodController.autoClose(c, id, user, today);
                // Changing today has no line of its own; only the figures it moves are audited.
                rollup.audit(c, id, user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("id", id, "today", today.toString()));
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
