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
import java.util.ArrayList;
import java.util.List;

/**
 * Delegation of the steward role: a steward delegates it to a user for a from-date and a to-date,
 * inclusive, by the sheet's today. While the sheet's today is inside the range the user acts as a
 * steward in every rule ({@link RoleController#roleOf}), and every audit line of a change they make
 * ends with {@code for=<the steward who delegated>} ({@link Audit#record}).
 */
public final class DelegationController {

    private DelegationController() {
    }

    record DelegationInput(String user, String from, String to) {
    }

    record Delegation(long id, String user, String from, String to, String by) {
    }

    /** GET /api/sheets/{id}/delegations -> [{id, user, from, to, by}] in the order they were made. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Delegation> list = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, user_name, from_date, to_date, delegated_by FROM sheet_delegation "
                                + "WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(read(rs));
                }
            }
        }
        ctx.json(list);
    }

    /**
     * POST /api/sheets/{id}/delegations {user, from, to} -> the delegation. Only a steward (by role, not
     * by a delegation) may delegate; a blank from-date is the sheet's today; a to-date before the
     * from-date is refused.
     */
    public static void add(Context ctx) throws SQLException {
        String by = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        DelegationInput in = ctx.bodyAsClass(DelegationInput.class);
        String user = in == null || in.user() == null ? "" : in.user().trim();
        if (user.isEmpty()) {
            throw new BadRequestResponse("user is required");
        }
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        String fromText = in.from() == null ? "" : in.from().trim();
        LocalDate from = fromText.isEmpty() ? today : SheetController.parseDate(fromText);
        if (from == null) {
            throw new BadRequestResponse("from must be a date yyyy-mm-dd");
        }
        LocalDate to = SheetController.parseDate(in.to());
        if (to == null) {
            throw new BadRequestResponse("to must be a date yyyy-mm-dd");
        }
        if (to.isBefore(from)) {
            throw new BadRequestResponse("to must not be before from");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.assignedRole(c, sheet, by))) {
                    throw new ForbiddenResponse("only a steward can delegate");
                }
                long id;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sheet_delegation (sheet_id, user_name, from_date, to_date, delegated_by) "
                                + "VALUES (?, ?, ?, ?, ?)",
                        new String[] {"id"})) {
                    ps.setString(1, sheet);
                    ps.setString(2, user);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.setString(5, by);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                Audit.record("DELEGATED sheet=" + sheet + " by=" + by + " user=" + user
                        + " from=" + from + " to=" + to);
                ctx.json(new Delegation(id, user, from.toString(), to.toString(), by));
            }
        }
    }

    /**
     * The steward a user acts for on the sheet now: who delegated the steward role to them for a range
     * holding the sheet's today (the earliest such delegation), or null when none does.
     */
    static String delegatorOf(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT d.delegated_by FROM sheet_delegation d JOIN sheet s ON s.id = d.sheet_id "
                        + "WHERE d.sheet_id = ? AND d.user_name = ? "
                        + "AND s.today BETWEEN d.from_date AND d.to_date ORDER BY d.id LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** {@link #delegatorOf(Connection, String, String)} on a connection of its own. */
    static String delegatorOf(String sheet, String user) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return delegatorOf(c, sheet, user);
        }
    }

    private static Delegation read(ResultSet rs) throws SQLException {
        return new Delegation(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                rs.getDate(4).toLocalDate().toString(), rs.getString(5));
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
