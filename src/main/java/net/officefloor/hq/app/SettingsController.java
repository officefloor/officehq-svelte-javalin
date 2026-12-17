package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A sheet's settings and roles. The clerk limit ({@code clerk-limit}) is the highest due a clerk
 * may settle: a number with up to two decimals, travelling as a string with two decimals; blank
 * (null) means no limit. The floor ({@code floor}) is the least a claim's live due may be: a number
 * with up to two decimals (never blank), 1.00 on a new sheet. A role is assigned to a user name: {@code clerk} (the default for any
 * name) or {@code steward}. Stewards settle any claim.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    record Role(String user, String role) {
    }

    record Settings(String clerkLimit, String floor, List<Role> roles) { // clerkLimit: null when there is no limit
    }

    /** GET /api/sheets/{id}/settings — the clerk limit and the roles assigned on the sheet. */
    public static void get(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            String limit = ClaimController.money(clerkLimit(c, sheet));
            String floor = ClaimController.money(floor(c, sheet));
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
            ctx.json(new Settings(limit, floor, roles));
        }
    }

    /** POST /api/sheets/{id}/settings {key, value} — change a setting (clerk-limit or floor). */
    public static void set(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawKey = body.get("key");
        String key = rawKey == null ? "" : rawKey.toString().trim();
        String column = switch (key) {
            case "clerk-limit" -> "clerk_limit";
            case "floor" -> "due_floor";
            default -> throw new BadRequestResponse("no such setting");
        };
        Object rawValue = body.get("value");
        String text = rawValue == null ? "" : rawValue.toString().trim();
        BigDecimal value;
        if (text.isEmpty() && key.equals("clerk-limit")) {
            value = null;
        } else if (LIMIT.matcher(text).matches()) {
            value = new BigDecimal(text).setScale(2);
        } else if (key.equals("floor")) {
            throw new BadRequestResponse("the floor must be a number with up to two decimals");
        } else {
            throw new BadRequestResponse("the clerk limit must be a number with up to two decimals, or blank");
        }
        String shown = value == null ? "" : ClaimController.money(value);
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                ps.setBigDecimal(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            // The floor moves every live due, so the rollup lines follow the setting's own line.
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("SETTING_CHANGED", sheet, user,
                    "key=" + key, "value=" + shown), c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("key", key, "value", shown));
    }

    /** POST /api/sheets/{id}/roles {user, role} — assign a role to a user name. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String by = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawUser = body.get("user");
        String name = rawUser == null ? "" : rawUser.toString().trim();
        if (name.isEmpty() || name.length() > 200) {
            throw new BadRequestResponse("a user name is required");
        }
        Object rawRole = body.get("role");
        String role = rawRole == null ? "" : rawRole.toString().trim();
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("role must be clerk or steward");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("ROLE_SET", sheet, by, "user=" + name, "role=" + role));
            return null;
        });
        ctx.json(new Role(name, role));
    }

    /** The sheet's clerk limit; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                return rs.getBigDecimal(1);
            }
        }
    }

    /** The sheet's floor: the least a claim's live due may be. */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT due_floor FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                return rs.getBigDecimal(1);
            }
        }
    }

    /** A user's role on the sheet: clerk unless assigned otherwise. */
    static String role(Connection c, String sheet, String user) throws SQLException {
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
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
