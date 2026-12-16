package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.Handler;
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
 * Delegation of the steward role: a steward delegates it to a user for a from-date and a to-date,
 * inclusive, by the sheet's today. While the sheet's today is inside the range the user acts as a
 * steward in every rule, and every audit line of a change they make then ends with
 * {@code for=<the steward who delegated>} (see {@link Audit#change}).
 */
public final class DelegationController {

    private DelegationController() {
    }

    /** POST /api/sheets/{id}/delegations — body {@code {"user", "from", "to"}}; only a steward. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        DelegationRequest body = ctx.bodyAsClass(DelegationRequest.class);
        String user = body == null || body.user() == null ? "" : body.user().trim();
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        if (user.isEmpty()) {
            throw new BadRequestResponse("Enter the user to delegate to.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet does not exist
            if (!SettingsController.STEWARD.equals(SettingsController.ownRoleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only a steward can delegate the steward role.");
            }
            LocalDate from = rawFrom.isEmpty() ? today : date(rawFrom, "from-date");
            LocalDate to = rawTo.isEmpty() ? today : date(rawTo, "to-date");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("The to-date cannot be before the from-date.");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_delegation (sheet_id, user_name, from_date, to_date, by_user) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                ps.setString(5, by);
                ps.executeUpdate();
            }
            Audit.change("DELEGATED", sheet, by, "user=" + user, "from=" + from, "to=" + to);
            ctx.json(list(c, sheet));
        }
    }

    /** GET /api/sheets/{id}/delegations — every delegation on the sheet, oldest first. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            ctx.json(list(c, sheet));
        }
    }

    static List<Delegation> list(Connection c, String sheet) throws SQLException {
        List<Delegation> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, user_name, from_date, to_date, by_user FROM sheet_delegation WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Delegation(rs.getLong(1), rs.getString(2), rs.getDate(3).toString(),
                            rs.getDate(4).toString(), rs.getString(5)));
                }
            }
        }
        return out;
    }

    /**
     * The steward who delegated the steward role to the user for a range holding the sheet's
     * today (the latest such delegation); null when none.
     */
    static String delegatorOf(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT d.by_user FROM sheet_delegation d JOIN sheet s ON s.id = d.sheet_id"
                        + " WHERE d.sheet_id = ? AND d.user_name = ? AND s.today BETWEEN d.from_date AND d.to_date"
                        + " ORDER BY d.id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * Before every change to a sheet: when the signed-in user acts under a delegation on the
     * sheet's today, the audit lines of the request carry whom they act for.
     */
    public static final Handler BEFORE = ctx -> {
        Audit.clearActingFor();
        if (!"POST".equals(ctx.method().name())) {
            return;
        }
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        if (sheet.isEmpty() || user.isEmpty()) {
            return;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            String delegator = delegatorOf(c, sheet, user);
            if (delegator != null) {
                Audit.actingFor(sheet, user, delegator);
            }
        }
    };

    /** After every request: forget whom the request acted for. */
    public static final Handler AFTER = ctx -> Audit.clearActingFor();

    private static LocalDate date(String raw, String what) {
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the " + what + " as YYYY-MM-DD.");
        }
    }

    public record DelegationRequest(String user, String from, String to) {
    }

    public record Delegation(long id, String user, String from, String to, String by) {
    }
}
