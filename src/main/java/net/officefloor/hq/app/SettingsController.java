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
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings: the role each user name holds (clerk, the default for any name, or steward)
 * and the clerk limit, the largest due a clerk may settle (blank: no limit).
 */
public final class SettingsController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    record Role(String user, String role) {
    }

    /** The settings as the screen shows them: the clerk limit (two decimals, or null) and the roles set. */
    record Settings(String clerkLimit, List<Role> roles) {
    }

    record SetRole(String sheet, String user, String name, String role) {
    }

    record SetSetting(String sheet, String user, String key, String value) {
    }

    /** GET /api/sheets/{sheet}/settings -> {clerkLimit, roles: [{user, role}] by user}. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        try (Connection c = Database.dataSource().getConnection()) {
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
            ctx.json(new Settings(limit == null ? null : ClaimController.money(limit), roles));
        }
    }

    /** POST /api/roles {sheet, user, name, role} -> {user, role}; assigns the role to the user name. */
    public static void setRole(Context ctx) throws SQLException {
        SetRole body = ctx.bodyAsClass(SetRole.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A user name is required");
        }
        String role = trimmed(body.role());
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("The role must be clerk or steward");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.record("ROLE_SET sheet=" + sheet + " by=" + user + " user=" + name + " role=" + role);
            c.commit();
        }
        ctx.json(new Role(name, role));
    }

    /** POST /api/settings {sheet, user, key, value} -> {key, value}; key is clerk-limit, value blank for no limit. */
    public static void setSetting(Context ctx) throws SQLException {
        SetSetting body = ctx.bodyAsClass(SetSetting.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (!"clerk-limit".equals(trimmed(body.key()))) {
            throw new NotFoundResponse("No such setting");
        }
        String text = trimmed(body.value());
        BigDecimal limit = null;
        if (!text.isEmpty()) {
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("The clerk limit must be 0.00 or more with up to two decimals, or blank");
            }
            limit = new BigDecimal(text).setScale(2);
        }
        String shown = limit == null ? "" : ClaimController.money(limit);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET clerk_limit = ? WHERE id = ?")) {
                ps.setBigDecimal(1, limit);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=clerk-limit value=" + shown);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, "clerk-limit", limit == null ? null : shown));
    }

    /** The role {@code name} holds on the sheet: clerk unless set otherwise. */
    static String roleOf(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : CLERK;
            }
        }
    }

    /** The sheet's clerk limit; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
