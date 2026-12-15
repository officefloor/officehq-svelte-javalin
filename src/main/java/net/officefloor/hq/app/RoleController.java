package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HandlerType;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The sheet's roles: each user name is a clerk (the default for any name), a steward, a viewer or
 * restricted (a clerk who sees on the people list only their own person and their crews' people). A
 * clerk may settle a claim only when its due is within the sheet's clerk limit (SettingController); a
 * steward settles anything. A viewer sees everything and changes nothing: {@link #refuseViewer} refuses
 * every change a viewer asks for, except the bulk actions, which go through with every item refused.
 */
public final class RoleController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    static final String VIEWER = "viewer";
    /** Sees on the people list only their own person and the people of the crews it leads or is in;
     *  in every rule of what may be done, a clerk. */
    static final String RESTRICTED = "restricted";
    static final Set<String> ROLES = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
    /** The roles the permission matrix may grant an action to: a viewer is never granted one. */
    static final Set<String> ACTING_ROLES = Set.of(CLERK, STEWARD);
    /** The bulk endpoints: a viewer's request goes through with nothing done (ClaimController.bulk,
     *  PersonController.bulkGrade, PeriodController.generate). */
    private static final Set<String> BULK = Set.of("claims/open", "claims/settle", "claims/void", "claims/reassign", "claims/redate", "people/grade", "people/retire", "people/hold",
            "plans/generate", "periods/generate");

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

    /**
     * GET /api/sheets/{id}/roles/mine -> {user, role}: the role the signed-in user acts in on the sheet
     * ({@link #roleOf}); under an as-of date, the role they acted in then.
     */
    public static void mine(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(new Role(user, roleOf(c, sheet, user)));
        }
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
            throw new BadRequestResponse("role must be clerk, steward, viewer or restricted");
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

    /**
     * Before every sheet endpoint: a change (any non-GET request) by a viewer is refused (403) before it
     * reads or writes anything, and so is any change to an archived sheet. The bulk endpoints are let
     * through; they report every item refused.
     */
    public static void refuseViewer(Context ctx) throws SQLException {
        if (ctx.method() == HandlerType.GET || ctx.method() == HandlerType.HEAD
                || ctx.method() == HandlerType.OPTIONS) {
            return;
        }
        String user = ctx.header(SessionController.USER_HEADER);
        if (user == null || user.isBlank()) {
            return; // the endpoint refuses it as not signed in
        }
        String sheet = ctx.pathParam("id").trim();
        String rest = ctx.path().substring(ctx.path().indexOf("/", "/api/sheets/".length()) + 1);
        if (BULK.contains(rest)) {
            return;
        }
        if (isViewer(sheet, user.trim())) {
            throw new ForbiddenResponse("a viewer cannot change anything");
        }
        if (SheetController.isArchived(sheet)) {
            throw new ForbiddenResponse("the sheet is archived");
        }
    }

    /** Whether a user name is a viewer on the sheet. */
    static boolean isViewer(String sheet, String user) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return VIEWER.equals(roleOf(c, sheet, user));
        }
    }

    /**
     * The role a user name acts in on the sheet, in every rule: steward while a steward's delegation to
     * them holds the sheet's today, otherwise the role assigned to them.
     */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        if (DelegationController.delegatorOf(c, sheet, user) != null) {
            return STEWARD;
        }
        return assignedRole(c, sheet, user);
    }

    /** A user name's assigned role on the sheet: clerk unless assigned otherwise. */
    static String assignedRole(Connection c, String sheet, String user) throws SQLException {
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
