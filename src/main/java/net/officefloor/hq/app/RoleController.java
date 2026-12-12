package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;

/** The roles a sheet assigns to user names: {@code clerk} (the default for any name), {@code steward}
 *  or {@code viewer} (sees everything, changes nothing). */
public final class RoleController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    public static final String VIEWER = "viewer";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD, VIEWER);
    /** The roles a permission entry may list: a viewer takes no action. */
    private static final Set<String> ACTING_ROLES = Set.of(CLERK, STEWARD);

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
            throw new BadRequestResponse("The role must be clerk, steward or viewer");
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

    /** The actions the permission matrix covers, each with the roles allowed by the standing rule. */
    static final Map<String, List<String>> STANDING = new LinkedHashMap<>();
    static {
        STANDING.put("open", List.of(CLERK, STEWARD));
        STANDING.put("settle", List.of(CLERK, STEWARD));
        STANDING.put("void", List.of(CLERK, STEWARD));
        STANDING.put("reassign", List.of(STEWARD));
        STANDING.put("close", List.of(CLERK, STEWARD));
        STANDING.put("reopen", List.of(STEWARD));
    }

    /** A permission entry as saved: the roles of a comma separated list, trimmed, without repeats, in
     *  the order typed; '' for a blank entry. Refused (400) when a role is not clerk or steward. */
    static String normalizeRoles(String raw) {
        Set<String> roles = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String r = part.trim();
            if (r.isEmpty()) {
                continue;
            }
            if (!ACTING_ROLES.contains(r)) {
                throw new BadRequestResponse("A permission lists roles from clerk and steward, comma separated, or is blank");
            }
            roles.add(r);
        }
        return String.join(",", roles);
    }

    /** The sheet's permission entry for {@code action}: '' when blank (the standing rule). */
    static String permission(Connection c, String sheet, String action) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT roles FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, action);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "";
            }
        }
    }

    /** Records the sheet's permission entry for {@code action} ('' restores the standing rule). */
    static void setPermission(Connection c, String sheet, String action, String roles) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO sheet_permission (sheet_id, action, roles) KEY (sheet_id, action) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, action);
            ps.setString(3, roles);
            ps.executeUpdate();
        }
    }

    /** Whether the user's role may take {@code action} on the sheet: as its permission entry lists,
     *  or by the standing rule when the entry is blank. */
    static boolean allowed(Connection c, String sheet, String user, String action) throws SQLException {
        String entry = permission(c, sheet, action);
        List<String> roles = entry.isEmpty() ? STANDING.get(action) : List.of(entry.split(","));
        return roles.contains(roleOf(c, sheet, user));
    }

    /** Whether the user is a viewer on the sheet. */
    static boolean viewer(Connection c, String sheet, String user) throws SQLException {
        return VIEWER.equals(roleOf(c, sheet, user));
    }

    /** Whether the signed-in user of the request is a viewer on the request's sheet. */
    static boolean viewer(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = SessionController.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            return viewer(c, sheet, user);
        }
    }

    /**
     * Before every change to a sheet: a viewer is refused (403) and nothing is written. Loading a
     * sheet is not a change; a bulk change by a viewer goes through with nothing done (each bulk
     * handler counts every selected claim as refused).
     */
    public static void refuseViewer(Context ctx) throws SQLException {
        if (!"POST".equals(ctx.method().name())) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.contains("/claims-bulk/")) {
            return;
        }
        if (viewer(ctx)) {
            throw new ForbiddenResponse("A viewer may not change the sheet");
        }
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
