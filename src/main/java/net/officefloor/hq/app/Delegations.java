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
 * Delegations of the steward role: a steward gives a user the steward role for a from-date to a
 * to-date, inclusive. While the sheet's today is inside the range, the user acts as a steward in
 * every rule, and the audit lines of the user's changes end with {@code for=<the steward>}.
 */
public final class Delegations {

    private Delegations() {
    }

    public record DelegateForm(String user, String from, String to) {
    }

    /** A delegation as the screen shows it. */
    public record Delegation(long id, String user, String from, String to, String steward) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(list(c, sheet));
        }
    }

    /** Delegate the steward role; only a steward by role may (403), and the range must not run backwards (400). */
    public static void delegate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        DelegateForm form = ctx.bodyAsClass(DelegateForm.class);
        String name = form == null || form.user() == null ? "" : form.user().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A user name is required");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.STEWARD.equals(SettingsController.assignedRole(c, sheet, user))) {
                throw new ForbiddenResponse("Only a steward can delegate the steward role");
            }
            LocalDate today = SheetController.today(c, sheet);
            LocalDate from = date(form.from(), "from-date", today);
            LocalDate to = date(form.to(), "to-date", from);
            if (to.isBefore(from)) {
                throw new BadRequestResponse("The to-date is before the from-date");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO delegation (sheet_id, user_name, from_date, to_date, steward) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                ps.setString(5, user);
                ps.executeUpdate();
            }
            Audit.change("DELEGATED", sheet, user, "user=" + name, "from=" + from, "to=" + to);
            ctx.json(list(c, sheet));
        });
    }

    /** The steward who delegated the role to the user for the sheet's today, or null when none did (the latest wins). */
    static String delegatorOf(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT d.steward FROM delegation d JOIN sheet s ON s.id = d.sheet_id"
                        + " WHERE d.sheet_id = ? AND d.user_name = ? AND s.today BETWEEN d.from_date AND d.to_date"
                        + " ORDER BY d.id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static List<Delegation> list(Connection c, String sheet) throws SQLException {
        List<Delegation> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, user_name, from_date, to_date, steward FROM delegation WHERE sheet_id = ? ORDER BY id")) {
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

    private static LocalDate date(String text, String which, LocalDate blank) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return blank;
        }
        try {
            return LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + " is a date as YYYY-MM-DD");
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
