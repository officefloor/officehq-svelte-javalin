package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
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
 * Delegations: a steward delegates the steward role to a user for a from-date to a to-date,
 * inclusive. While the sheet's today is inside the range, the user acts as a steward in every rule
 * (see {@link SettingsController#roleOf}), and every audit line of a change the user makes ends
 * with {@code for=<the steward who delegated>} (see {@link Audit#actingFor}).
 */
public final class DelegationController {

    private DelegationController() {
    }

    /** A delegation as listed. */
    public record Delegation(long id, String user, String from, String to, String by) {
    }

    /** The request body of a delegation; a blank from-date is the sheet's today. */
    public record DelegationBody(String user, String from, String to) {
    }

    /** GET /api/sheets/{id}/delegations — the sheet's delegations, in the order made. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(delegations(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/delegations — delegate the steward role. Refused, writing nothing: by
     * anyone but a steward in their own right (403); a to-date before the from-date (400).
     */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        DelegationBody body = ctx.bodyAsClass(DelegationBody.class);
        String name = body == null || body.user() == null ? "" : body.user().trim();
        if (name.isEmpty() || name.chars().anyMatch(Character::isWhitespace)) {
            throw new BadRequestResponse("the user must be a name without spaces");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.ownRoleOf(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward can delegate the steward role");
            }
            LocalDate from = date(body.from(), today, "the from-date");
            LocalDate to = date(body.to(), today, "the to-date");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("the to-date cannot be before the from-date");
            }
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO delegation (sheet_id, user_name, from_date, to_date, delegated_by) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.setString(5, user);
                    ps.executeUpdate();
                }
                Audit.record("DELEGATED sheet=" + sheet + " by=" + user + " user=" + name + " from=" + from + " to=" + to);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(delegations(c, sheet));
        }
    }

    /**
     * The steward whose delegation a user acts under on the sheet's today (the latest made, by a
     * user who is still a steward in their own right); null when none is in force.
     */
    static String delegator(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT d.delegated_by FROM delegation d JOIN sheet s ON s.id = d.sheet_id "
                        + "JOIN sheet_role r ON r.sheet_id = d.sheet_id AND r.user_name = d.delegated_by AND r.role = ? "
                        + "WHERE d.sheet_id = ? AND d.user_name = ? AND s.today BETWEEN d.from_date AND d.to_date "
                        + "ORDER BY d.id DESC LIMIT 1")) {
            ps.setString(1, SettingsController.STEWARD);
            ps.setString(2, sheet);
            ps.setString(3, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static LocalDate date(String typed, LocalDate today, String what) {
        String v = typed == null ? "" : typed.trim();
        if (v.isEmpty()) {
            return today;
        }
        try {
            return LocalDate.parse(v);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(what + " must be a date (YYYY-MM-DD)");
        }
    }

    private static List<Delegation> delegations(Connection c, String sheet) throws SQLException {
        List<Delegation> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, user_name, from_date, to_date, delegated_by FROM delegation WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Delegation(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5)));
                }
            }
        }
        return out;
    }
}
