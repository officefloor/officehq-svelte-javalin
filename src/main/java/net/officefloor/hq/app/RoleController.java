package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The roles a sheet assigns to user names: {@code clerk} (the default for any name) or {@code steward}. */
public final class RoleController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);

    private RoleController() {
    }

    public record Role(String user, String role) {
    }

    /** GET /api/sheets/{id}/roles — the roles assigned on the sheet, by user name. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Role> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT user_name, role FROM sheet_role WHERE sheet_id = ? ORDER BY user_name")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Role(rs.getString(1), rs.getString(2)));
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/roles — assigns a role to a user name. */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        Role body = ctx.bodyAsClass(Role.class);
        String user = body == null || body.user() == null ? "" : body.user().trim();
        String role = body == null || body.role() == null ? "" : body.role().trim();
        if (user.isEmpty()) {
            throw new BadRequestResponse("A user name is required");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("The role must be clerk or steward");
        }
        Role saved = Database.transaction(c -> {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.change("ROLE_SET", sheet, by, "user=" + user, "role=" + role);
            return new Role(user, role);
        });
        ctx.json(saved);
    }

    /** The user's role on the sheet: {@code clerk} unless one was assigned. */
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
}
