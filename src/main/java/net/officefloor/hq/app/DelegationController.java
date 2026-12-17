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
import java.util.Map;

/**
 * Delegating the steward role. A steward (by the role assigned, not by a delegation) delegates it
 * to a user for a from-date to a to-date, inclusive (DELEGATED user=<user> from=<date> to=<date>).
 * While the sheet's today is inside the range the user acts as a steward in every rule
 * ({@link SettingsController#role}), and every audit line of a change they make then ends with
 * {@code for=<the delegating steward>} ({@link Audit#recordAndCommit}).
 */
public final class DelegationController {

    private DelegationController() {
    }

    record Delegation(long id, String user, String from, String to, String by) {
    }

    /** GET /api/sheets/{id}/delegations — the sheet's delegations, in the order they were made. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Delegation> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, user_name, from_date, to_date, delegated_by FROM sheet_delegation WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Delegation(rs.getLong(1), rs.getString(2), rs.getDate(3).toString(),
                            rs.getDate(4).toString(), rs.getString(5)));
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/delegations {user, from, to} — a steward delegates the steward role. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String by = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String user = text(body.get("user"));
        if (user.isEmpty() || user.length() > 200) {
            throw new BadRequestResponse("a user name is required");
        }
        String fromText = text(body.get("from"));
        String toText = text(body.get("to"));
        Delegation saved = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            if (!SettingsController.STEWARD.equals(SettingsController.assignedRole(c, sheet, by))) {
                throw new ForbiddenResponse("only a steward can delegate the steward role");
            }
            LocalDate today = SheetController.today(c, sheet);
            LocalDate from = fromText.isEmpty() ? today : date(fromText, "from");
            LocalDate to = toText.isEmpty() ? from : date(toText, "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("the to-date must not be before the from-date");
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_delegation (sheet_id, user_name, from_date, to_date, delegated_by) VALUES (?, ?, ?, ?, ?)",
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                ps.setString(5, by);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            Audit.recordAndCommit(c, Audit.change("DELEGATED", sheet, by, "user=" + user, "from=" + from, "to=" + to));
            return new Delegation(id, user, from.toString(), to.toString(), by);
        });
        ctx.json(saved);
    }

    /** The steward who delegated the steward role to the user in force on the sheet's today; null when none. */
    static String delegator(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT d.delegated_by FROM sheet_delegation d JOIN sheet s ON s.id = d.sheet_id "
                        + "WHERE d.sheet_id = ? AND d.user_name = ? AND s.today BETWEEN d.from_date AND d.to_date "
                        + "ORDER BY d.id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static LocalDate date(String text, String field) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the " + field + "-date must be a date (yyyy-mm-dd)");
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : raw.toString().trim();
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
