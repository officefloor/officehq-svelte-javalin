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
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Delegation of the steward role: a steward lets a user act as a steward from a from-date to a
 * to-date, both inclusive, by the sheet's today. While the sheet's today is inside the range the
 * user is a steward in every rule, and the audit lines of the changes it makes name the steward who
 * delegated ({@code for=<steward>}).
 */
public final class DelegationController {

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private DelegationController() {
    }

    /**
     * POST /api/sheets/{id}/delegations {user, from, to} — a steward delegates the steward role. A
     * blank from-date is the sheet's today, a blank to-date the from-date. Refused (403) for anyone
     * but a steward by role (a delegated one may not delegate further), and (400) for a to-date before the from-date.
     */
    public static void delegate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = text(ctx.header("X-User"));
        if (sheet.isEmpty() || by.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String user = text(body.get("user"));
        if (user.isEmpty() || user.length() > 200) {
            throw new BadRequestResponse("A user name is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("Load the sheet first");
                    }
                }
            }
            if (!SettingsController.STEWARD.equals(SettingsController.storedRoleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only a steward can delegate the steward role",
                        Map.of("reason", "NOT_STEWARD"));
            }
            LocalDate today = SheetController.today(c, sheet);
            LocalDate from = date(text(body.get("from")), today, "The from-date");
            LocalDate to = date(text(body.get("to")), from, "The to-date");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("The to-date must not be before the from-date");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_delegation (sheet_id, user_name, from_date, to_date, delegated_by) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                ps.setString(5, by);
                ps.executeUpdate();
            }
            Audit.change("DELEGATED", sheet, by, "user=" + user, "from=" + from, "to=" + to);
            c.commit();
            ctx.json(list(c, sheet));
        }
    }

    /** The delegations of a sheet, oldest first: [{user, from, to, by}]. */
    static List<Map<String, Object>> list(Connection c, String sheet) throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, user_name, from_date, to_date, delegated_by FROM sheet_delegation WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("user", rs.getString(2));
                    m.put("from", rs.getDate(3).toLocalDate().toString());
                    m.put("to", rs.getDate(4).toLocalDate().toString());
                    m.put("by", rs.getString(5));
                    out.add(m);
                }
            }
        }
        return out;
    }

    /**
     * The steward who delegated the steward role to a user, when the sheet's today is inside a
     * delegation to it (the latest such delegation counts); null when there is none.
     */
    static String delegator(Connection c, String sheet, String user) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT delegated_by FROM sheet_delegation WHERE sheet_id = ? AND user_name = ? "
                        + "AND from_date <= ? AND to_date >= ? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            ps.setDate(3, Date.valueOf(today));
            ps.setDate(4, Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static LocalDate date(String value, LocalDate blank, String what) {
        if (value.isEmpty()) {
            return blank;
        }
        try {
            return LocalDate.parse(value, ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(what + " must be a date as yyyy-mm-dd");
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
