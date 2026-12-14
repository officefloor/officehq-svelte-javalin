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

/**
 * The sheet's roles: each user name is a clerk (the default for any name) or a steward. A clerk may
 * settle a claim only when its due is within the sheet's clerk limit (SettingController); a steward
 * settles anything.
 */
public final class RoleController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);

    private RoleController() {
    }

    record RoleInput(String user, String role) {
    }

    record Role(String user, String role) {
    }

    /** GET /api/sheets/{id}/roles -> [{user, role}] by user. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Role> roles = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT user_name, role FROM sheet_role WHERE sheet_id = ? ORDER BY user_name")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    roles.add(new Role(rs.getString(1), rs.getString(2)));
                }
            }
        }
        ctx.json(roles);
    }

    /** PUT /api/sheets/{id}/roles {user, role} -> {user, role}: assigns a user name its role. */
    public static void set(Context ctx) throws SQLException {
        String by = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RoleInput in = ctx.bodyAsClass(RoleInput.class);
        String user = in == null || in.user() == null ? "" : in.user().trim();
        String role = in == null || in.role() == null ? "" : in.role().trim();
        if (user.isEmpty()) {
            throw new BadRequestResponse("user is required");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("role must be clerk or steward");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, user);
                    ps.setString(3, role);
                    ps.executeUpdate();
                }
                Audit.record("ROLE_SET sheet=" + sheet + " by=" + by + " user=" + user + " role=" + role);
            }
        }
        ctx.json(new Role(user, role));
    }

    /** A user name's role on the sheet: clerk unless assigned otherwise. */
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

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
