package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings: the role of each user name (clerk, the default for any name, or steward)
 * and the clerk limit (two decimals; null: no limit). A clerk may settle a claim only when its due
 * is at or below the limit (a due of n/a is within any limit); a steward settles anything.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    public record RoleForm(String user, String role) {
    }

    public record SettingsForm(String clerkLimit) {
    }

    public record Role(String user, String role) {
    }

    /** The settings as the screen shows them: every role set, and the clerk limit (null: none). */
    public record Settings(List<Role> roles, String clerkLimit) {
    }

    public static void get(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(settings(c, sheet));
        }
    }

    public static void setRole(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RoleForm form = ctx.bodyAsClass(RoleForm.class);
        String name = form == null || form.user() == null ? "" : form.user().trim();
        String role = form == null || form.role() == null ? "" : form.role().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A user name is required");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("A role is clerk or steward");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.change("ROLE_SET", sheet, user, "user=" + name, "role=" + role);
            ctx.json(settings(c, sheet));
        });
    }

    public static void save(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        SettingsForm form = ctx.bodyAsClass(SettingsForm.class);
        String text = form == null || form.clerkLimit() == null ? "" : form.clerkLimit().trim();
        if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
            throw new BadRequestResponse("A clerk limit is an amount of 0.00 or more with up to two decimals, or blank");
        }
        BigDecimal limit = text.isEmpty() ? null : new BigDecimal(text).setScale(2);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET clerk_limit = ? WHERE id = ?")) {
                ps.setBigDecimal(1, limit);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.change("SETTING_CHANGED", sheet, user, "key=clerk-limit",
                    "value=" + (limit == null ? "" : limit.toPlainString()));
            ctx.json(settings(c, sheet));
        });
    }

    /** The user's role on the sheet: clerk unless set otherwise. */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : CLERK;
            }
        }
    }

    /** The sheet's clerk limit, or null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    private static Settings settings(Connection c, String sheet) throws SQLException {
        List<Role> roles = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name, role FROM sheet_role WHERE sheet_id = ? ORDER BY user_name")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    roles.add(new Role(rs.getString(1), rs.getString(2)));
                }
            }
        }
        BigDecimal limit = clerkLimit(c, sheet);
        return new Settings(roles, limit == null ? null : limit.setScale(2).toPlainString());
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
