package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Date;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;

/** The roles a sheet assigns to user names: {@code clerk} (the default for any name), {@code steward}
 *  {@code viewer} (sees everything, changes nothing) or {@code restricted} (acts as a clerk, but
 *  lists only the people of the crews of the person with their name, and that person). */
public final class RoleController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    public static final String VIEWER = "viewer";
    public static final String RESTRICTED = "restricted";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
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
            throw new BadRequestResponse("The role must be clerk, steward, viewer or restricted");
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
        STANDING.put("today", List.of(CLERK, STEWARD));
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
        String role = roleOf(c, sheet, user);
        return roles.contains(RESTRICTED.equals(role) ? CLERK : role);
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
     * handler does nothing for a viewer).
     */
    public static void refuseViewer(Context ctx) throws SQLException {
        if (!"POST".equals(ctx.method().name())) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.contains("/claims-bulk/") || path.contains("/people-bulk/")
                || path.endsWith("/plans/generate") || path.endsWith("/periods/generate")) {
            return;
        }
        if (viewer(ctx)) {
            throw new ForbiddenResponse("A viewer may not change the sheet");
        }
    }

    /**
     * The user's role on the sheet: {@code steward} while a delegation of the steward role covers the
     * sheet's today, else as assigned ({@code clerk} unless one was).
     */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        String assigned = assignedRole(c, sheet, user);
        if (!STEWARD.equals(assigned) && delegator(c, sheet, user) != null) {
            return STEWARD;
        }
        return assigned;
    }

    /** The role assigned to the user on the sheet, ignoring delegations: {@code clerk} unless one was. */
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

    public record Delegation(long id, String user, String from, String to, String by) {
    }

    public record DelegationRequest(String user, String from, String to) {
    }

    /**
     * The steward who delegated the steward role to a user not themselves a steward, by a delegation
     * covering the sheet's today (the latest such delegation); {@code null} when none does.
     */
    static String delegator(Connection c, String sheet, String user) throws SQLException {
        if (STEWARD.equals(assignedRole(c, sheet, user))) {
            return null;
        }
        LocalDate today;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                today = rs.getDate(1).toLocalDate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT by_user FROM sheet_delegation WHERE sheet_id = ? AND user_name = ?"
                        + " AND from_date <= ? AND to_date >= ? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            ps.setDate(3, Date.valueOf(today));
            ps.setDate(4, Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Sets, for the rest of the request, who the user acts for on the sheet (see {@link Audit#actingFor}). */
    static void act(Connection c, String sheet, String user) throws SQLException {
        Audit.actingFor(sheet, user, delegator(c, sheet, user));
    }

    /** Before every request on a sheet: who its signed-in user acts for, by the sheet's today. */
    public static void actingBefore(Context ctx) throws SQLException {
        Audit.endActing();
        String user = ctx.sessionAttribute("user");
        if (user == null || user.isBlank()) {
            return;
        }
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            act(c, sheet, user);
        }
    }

    /** After every request: the delegation context ends with it. */
    public static void actingAfter(Context ctx) {
        Audit.endActing();
    }

    /** GET /api/sheets/{id}/delegations — the sheet's delegations of the steward role, oldest first. */
    public static void delegations(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Delegation> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, user_name, from_date, to_date, by_user FROM sheet_delegation"
                                + " WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Delegation(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5)));
                }
            }
        }
        ctx.json(out);
    }

    /**
     * POST /api/sheets/{id}/delegations — a steward delegates the steward role to a user from a date
     * to a date, inclusive (a blank from-date is the sheet's today, a blank to-date the from-date).
     * Refused (403) for anyone not assigned the steward role, (400) when the to-date is before the
     * from-date.
     */
    public static void delegate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        DelegationRequest body = ctx.bodyAsClass(DelegationRequest.class);
        String user = body == null || body.user() == null ? "" : body.user().trim();
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        if (user.isEmpty()) {
            throw new BadRequestResponse("A user name is required");
        }
        Delegation saved = Database.transaction(c -> {
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet does not exist
            if (!STEWARD.equals(assignedRole(c, sheet, by))) {
                throw new ForbiddenResponse("Only a steward can delegate the steward role");
            }
            LocalDate from;
            LocalDate to;
            try {
                from = rawFrom.isEmpty() ? today : LocalDate.parse(rawFrom);
                to = rawTo.isEmpty() ? from : LocalDate.parse(rawTo);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Dates are yyyy-mm-dd");
            }
            if (to.isBefore(from)) {
                throw new BadRequestResponse("The to-date cannot be before the from-date");
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_delegation (sheet_id, user_name, from_date, to_date, by_user) VALUES (?, ?, ?, ?, ?)",
                    new String[] {"ID"})) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                ps.setString(5, by);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.change("DELEGATED", sheet, by, "user=" + user, "from=" + from, "to=" + to);
            return new Delegation(id, user, from.toString(), to.toString(), by);
        });
        ctx.json(saved);
    }
}
