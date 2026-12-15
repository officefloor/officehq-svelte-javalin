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
 * the clerk limit, the largest due a clerk may settle (blank: no limit), and the floor, the least a
 * claim's live due can be (starts at 1.00), and the terms, the number of days after its date a claim is
 * due by (starts at 14), and the late percent, the percent of its figure an overdue claim gains for
 * every full 30 days it is overdue (starts at 0.00).
 */
public final class SettingsController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    static final String CLERK_LIMIT = "clerk-limit";
    static final String FLOOR = "floor";
    static final String TERMS = "terms";
    static final String LATE_PCT = "late-pct";
    private static final Pattern DAYS = Pattern.compile("\\d{1,4}");
    private static final Pattern LIMIT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    record Role(String user, String role) {
    }

    /** The settings as the screen shows them: the clerk limit (two decimals, or null), the floor, the terms (days) and the roles set. */
    record Settings(String clerkLimit, String floor, String terms, String latePct, List<Role> roles) {
    }

    record SetRole(String sheet, String user, String name, String role) {
    }

    record SetSetting(String sheet, String user, String key, String value) {
    }

    /** GET /api/sheets/{sheet}/settings -> {clerkLimit, floor, roles: [{user, role}] by user}. */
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
            BigDecimal floor = Rollup.floor(c, sheet);
            ctx.json(new Settings(limit == null ? null : ClaimController.money(limit),
                    ClaimController.money(floor == null ? new BigDecimal("1.00") : floor), String.valueOf(terms(c, sheet)),
                    ClaimController.money(latePct(c, sheet)), roles));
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

    /**
     * POST /api/settings {sheet, user, key, value} -> {key, value}; key is clerk-limit (value blank for no
     * limit) or floor (value required). A floor change moves live dues, so it audits how it moved the figures.
     */
    public static void setSetting(Context ctx) throws SQLException {
        SetSetting body = ctx.bodyAsClass(SetSetting.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String key = trimmed(body.key());
        if (!CLERK_LIMIT.equals(key) && !FLOOR.equals(key) && !TERMS.equals(key) && !LATE_PCT.equals(key)) {
            throw new NotFoundResponse("No such setting");
        }
        String text = trimmed(body.value());
        if (TERMS.equals(key)) {
            setTerms(ctx, sheet, user, text);
            return;
        }
        BigDecimal value = null;
        if (!text.isEmpty()) {
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("The " + key + " must be 0.00 or more with up to two decimals");
            }
            value = new BigDecimal(text).setScale(2);
        } else if (FLOOR.equals(key) || LATE_PCT.equals(key)) {
            throw new BadRequestResponse("The " + key + " must be 0.00 or more with up to two decimals");
        }
        String shown = value == null ? "" : ClaimController.money(value);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            String column = FLOOR.equals(key) ? "due_floor" : LATE_PCT.equals(key) ? "late_pct" : "clerk_limit";
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                ps.setBigDecimal(1, value);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key + " value=" + shown);
            rollup.audit(c, sheet, user);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, key, value == null ? null : shown));
    }

    /** Sets the terms: a whole number of days, 0 or more. They move no figure the rollup audits. */
    private static void setTerms(Context ctx, String sheet, String user, String text) throws SQLException {
        if (!DAYS.matcher(text).matches()) {
            throw new BadRequestResponse("The terms must be a whole number of days, 0 or more");
        }
        int days = Integer.parseInt(text);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET terms = ? WHERE id = ?")) {
                ps.setInt(1, days);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + TERMS + " value=" + days);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, TERMS, String.valueOf(days)));
    }

    /** The sheet's terms in days: 14 unless changed. */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 14;
            }
        }
    }

    /** The sheet's late percent: 0.00 unless changed. */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO.setScale(2);
            }
        }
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
