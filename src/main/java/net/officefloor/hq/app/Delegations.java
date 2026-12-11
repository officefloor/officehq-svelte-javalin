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
import java.util.regex.Pattern;

/**
 * Delegations of the steward role: a steward hands the role to a user name from a from-date to a
 * to-date, inclusive, by the sheet's today. While the sheet's today is inside the range the user
 * acts as a steward in every rule (see {@link SettingsController#roleOf}), and every audit line of
 * a change that user makes, except the lines that only report figures, ends with
 * {@code for=<the steward who delegated>} (see {@link #bind} and {@link Audit#record}).
 */
public final class Delegations {

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final int NAME_MAX = 200;

    /** The sheet and steward the current request's user acts for, while a delegation is in force. */
    record ActingFor(String sheet, String steward) {
    }

    private static final ThreadLocal<ActingFor> ACTING_FOR = new ThreadLocal<>();

    private Delegations() {
    }

    /** A delegation as the screen shows it. */
    public record Delegation(String user, String from, String to, String by) {
    }

    /** Body of POST /api/sheets/{id}/delegations; a blank from-date is the sheet's today. */
    public record DelegateRequest(String user, String from, String to) {
    }

    /** The sheet's delegations, in the order they were made. */
    static List<Delegation> list(Connection c, String sheet) throws SQLException {
        List<Delegation> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name, from_date, to_date, by_user FROM sheet_delegation WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Delegation(rs.getString(1), rs.getDate(2).toLocalDate().toString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4)));
                }
            }
        }
        return out;
    }

    /**
     * The steward whose delegation to the user is in force on the sheet's today (the earliest made
     * when several are), or null for none.
     */
    static String delegatorOf(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT d.by_user FROM sheet_delegation d JOIN sheet s ON s.id = d.sheet_id"
                        + " WHERE d.sheet_id = ? AND d.user_name = ? AND s.today BETWEEN d.from_date AND d.to_date"
                        + " ORDER BY d.id FETCH FIRST 1 ROWS ONLY")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * Before every request on a sheet: notes whom the signed-in user acts for, so the audit lines
     * of the change they make carry it. A user who is a steward in their own right acts for no one.
     */
    static void bind(Context ctx) throws SQLException {
        ACTING_FOR.remove();
        String user = ctx.header(SheetController.USER_HEADER);
        if (user == null || user.isBlank()) {
            return;
        }
        String sheet = ctx.pathParam("id");
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.STEWARD.equals(SettingsController.ownRoleOf(c, sheet, user.trim()))) {
                return;
            }
            String steward = delegatorOf(c, sheet, user.trim());
            if (steward != null) {
                ACTING_FOR.set(new ActingFor(sheet, steward));
            }
        }
    }

    /** After every request on a sheet: forget whom the user acted for. */
    static void unbind(Context ctx) {
        ACTING_FOR.remove();
    }

    /** Whom the current request's user acts for on the sheet, or null. */
    static String actingFor(String sheet) {
        ActingFor a = ACTING_FOR.get();
        return a != null && a.sheet().equals(sheet) ? a.steward() : null;
    }

    /**
     * POST /api/sheets/{id}/delegations — a steward (in their own right) delegates the steward role
     * to a user from a from-date to a to-date. Anyone else, or a to-date before the from-date, is
     * refused and writes nothing.
     */
    public static void delegate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = ctx.pathParam("id");
        DelegateRequest body = ctx.bodyAsClass(DelegateRequest.class);
        String name = body == null || body.user() == null ? "" : body.user().trim();
        String fromText = body == null || body.from() == null ? "" : body.from().trim();
        String toText = body == null || body.to() == null ? "" : body.to().trim();
        if (name.isEmpty() || name.length() > NAME_MAX || name.contains(" ")) {
            throw new BadRequestResponse("A user name is required, without spaces");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            LocalDate today = SheetController.today(c, sheet); // refuses an unknown sheet
            if (!SettingsController.STEWARD.equals(SettingsController.ownRoleOf(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward can delegate the steward role");
            }
            LocalDate from = fromText.isEmpty() ? today : date(fromText);
            LocalDate to = date(toText);
            if (to.isBefore(from)) {
                c.rollback();
                throw new BadRequestResponse("The to-date is before the from-date");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_delegation (sheet_id, user_name, from_date, to_date, by_user) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                ps.setString(5, user);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("DELEGATED", sheet, user, "user=" + name,
                    "from=" + from, "to=" + to));
            ctx.json(new Delegation(name, from.toString(), to.toString(), user));
        }
    }

    private static LocalDate date(String text) {
        if (!DATE.matcher(text).matches()) {
            throw new BadRequestResponse("A date is YYYY-MM-DD");
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A date is YYYY-MM-DD");
        }
    }
}
