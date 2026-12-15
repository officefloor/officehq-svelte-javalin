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
import java.util.Map;

/**
 * Delegation of the steward role: a steward delegates it to a user for a from-date to a to-date,
 * inclusive, by the sheet's today. While the sheet's today is inside the range the user acts as a
 * steward in every rule, and the audit lines of the changes the user makes then carry
 * {@code for=<the steward who delegated>}.
 */
public final class DelegationController {

    private DelegationController() {
    }

    record Delegate(String sheet, String user, String name, String from, String to) {
    }

    record Delegation(String user, String from, String to, String by) {
    }

    /** GET-side: the sheet's delegations, in the order they were made. */
    static List<Delegation> list(Connection c, String sheet) throws SQLException {
        List<Delegation> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name, from_date, to_date, delegated_by FROM sheet_delegation WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Delegation(rs.getString(1), rs.getDate(2).toLocalDate().toString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4)));
                }
            }
        }
        return list;
    }

    /** POST /api/delegations {sheet, user, name, from, to} -> {user, from, to, by}. Only a steward may delegate. */
    public static void delegate(Context ctx) throws SQLException {
        Delegate body = ctx.bodyAsClass(Delegate.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A user name is required");
        }
        LocalDate today = SheetController.today(sheet); // the sheet must exist
        LocalDate from = date(body.from(), today, "from-date");
        LocalDate to = date(body.to(), from, "to-date");
        if (to.isBefore(from)) {
            throw new BadRequestResponse("The to-date may not be before the from-date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // Only a steward by role delegates: a delegate does not delegate further.
            if (!SettingsController.STEWARD.equals(SettingsController.storedRoleOf(c, sheet, user))) {
                throw new ConflictResponse("Only a steward may delegate the steward role");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_delegation (sheet_id, user_name, from_date, to_date, delegated_by) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                ps.setString(5, user);
                ps.executeUpdate();
            }
            Audit.record("DELEGATED sheet=" + sheet + " by=" + user + " user=" + name + " from=" + from + " to=" + to);
            c.commit();
        }
        ctx.json(new Delegation(name, from.toString(), to.toString(), user));
    }

    /**
     * The steward who delegated the steward role to {@code user} for a range holding the sheet's today
     * (as {@code c} sees it); null when none does. The latest such delegation wins.
     */
    static String delegator(Connection c, String sheet, String user) throws SQLException {
        if (sheet == null || user == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT d.delegated_by FROM sheet_delegation d JOIN sheet s ON s.id = d.sheet_id"
                        + " WHERE d.sheet_id = ? AND d.user_name = ? AND d.from_date <= s.today AND d.to_date >= s.today"
                        + " ORDER BY d.id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * Before every change: notes who the signed-in user acts for on the sheet, so the audit lines of the
     * change carry it. A change that moves the sheet's today notes it again once it has.
     */
    public static void noteActingFor(Context ctx) throws SQLException {
        Audit.actingFor(null, null, null);
        if (!"POST".equals(ctx.method().name())) {
            return;
        }
        Map<?, ?> body;
        try {
            body = ctx.bodyAsClass(Map.class);
        } catch (RuntimeException e) {
            return;
        }
        if (body == null) {
            return;
        }
        Object sheet = body.get("sheet");
        if (sheet == null) {
            sheet = body.get("id");
        }
        Object user = body.get("user");
        if (sheet instanceof String s && user instanceof String u && !s.isBlank() && !u.isBlank()) {
            try (Connection c = Database.dataSource().getConnection()) {
                noteActingFor(c, s.trim(), u.trim());
            }
        }
    }

    /** Notes who {@code user} acts for on the sheet, by the sheet's today as {@code c} sees it. */
    static void noteActingFor(Connection c, String sheet, String user) throws SQLException {
        Audit.actingFor(sheet, user, delegator(c, sheet, user));
    }

    private static LocalDate date(String text, LocalDate fallback, String what) {
        String t = trimmed(text);
        if (t.isEmpty()) {
            return fallback;
        }
        try {
            return LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + what + " must be a date (YYYY-MM-DD) or blank");
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
