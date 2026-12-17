package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A sheet's settings and roles. The clerk limit ({@code clerk-limit}) is the highest due a clerk
 * may settle: a number with up to two decimals, travelling as a string with two decimals; blank
 * (null) means no limit. The floor ({@code floor}) is the least a claim's live due may be: a number
 * with up to two decimals (never blank), 1.00 on a new sheet. The terms ({@code terms}) are the
 * number of days after a claim's date by which it is due: a whole number of days (never blank), 14
 * on a new sheet. The late percent ({@code late-pct}) is charged on an overdue claim's figure for
 * every full 30 days it is overdue: a percent from 0.00 to 100.00 with up to two decimals (never
 * blank), 0.00 on a new sheet. The policy date ({@code policy-date}) decides how claims round (see
 * {@link ClaimController.Rounding}): a date (yyyy-mm-dd), or blank for the sheet's today. Period
 * numbering ({@code period-numbering-from}) numbers claims opened within their period from a date
 * (yyyy-mm-dd) on, or is off when blank. A role is assigned to a user name: {@code clerk} (the default for any
 * name) or {@code steward}. Stewards settle any claim.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");
    private static final Pattern PERCENT = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");

    private SettingsController() {
    }

    record Role(String user, String role) {
    }

    record Settings(String clerkLimit, String floor, int terms, String latePct, String policyDate, String periodNumberingFrom, List<Role> roles) { // clerkLimit: null when there is no limit; policyDate, periodNumberingFrom: "" when blank
    }

    /** GET /api/sheets/{id}/settings — the clerk limit and the roles assigned on the sheet. */
    public static void get(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            String limit = ClaimController.money(clerkLimit(c, sheet));
            String floor = ClaimController.money(floor(c, sheet));
            int terms = terms(c, sheet);
            String latePct = ClaimController.money(latePct(c, sheet));
            LocalDate policy = policyDate(c, sheet);
            String policyDate = policy == null ? "" : policy.toString();
            LocalDate numbering = periodNumberingFrom(c, sheet);
            String numberingFrom = numbering == null ? "" : numbering.toString();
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
            ctx.json(new Settings(limit, floor, terms, latePct, policyDate, numberingFrom, roles));
        }
    }

    /** POST /api/sheets/{id}/settings {key, value} — change a setting (clerk-limit, floor, terms, late-pct, policy-date or period-numbering-from). */
    public static void set(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawKey = body.get("key");
        String key = rawKey == null ? "" : rawKey.toString().trim();
        String column = switch (key) {
            case "clerk-limit" -> "clerk_limit";
            case "floor" -> "due_floor";
            case "terms" -> "terms";
            case "late-pct" -> "late_pct";
            case "policy-date" -> "policy_date";
            case "period-numbering-from" -> "period_numbering_from";
            default -> throw new BadRequestResponse("no such setting");
        };
        Object rawValue = body.get("value");
        String text = rawValue == null ? "" : rawValue.toString().trim();
        Object value;
        String shown;
        if (key.equals("terms")) {
            if (!DAYS.matcher(text).matches()) {
                throw new BadRequestResponse("the terms must be a whole number of days");
            }
            int days = Integer.parseInt(text);
            value = days;
            shown = Integer.toString(days);
        } else if (key.equals("policy-date") || key.equals("period-numbering-from")) {
            if (text.isEmpty()) {
                value = null;
                shown = "";
            } else {
                LocalDate date;
                try {
                    date = LocalDate.parse(text);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("the " + key.replace('-', ' ') + " must be a date (yyyy-mm-dd), or blank");
                }
                value = java.sql.Date.valueOf(date);
                shown = date.toString();
            }
        } else if (key.equals("late-pct")) {
            if (!PERCENT.matcher(text).matches() || new BigDecimal(text).compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new BadRequestResponse("the late percent must be from 0.00 to 100.00 with up to two decimals");
            }
            BigDecimal pct = new BigDecimal(text).setScale(2);
            value = pct;
            shown = pct.toPlainString();
        } else {
            BigDecimal money = money(key, text);
            value = money;
            shown = money == null ? "" : ClaimController.money(money);
        }
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                ps.setObject(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            // The floor, the late percent and the policy date move live dues, so the rollup lines follow the setting's own line.
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("SETTING_CHANGED", sheet, user,
                    "key=" + key, "value=" + shown), c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("key", key, "value", shown));
    }

    /** A money setting's value as typed: null for a blank clerk limit. */
    private static BigDecimal money(String key, String text) {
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
        return value;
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

    /** The sheet's late percent: charged on an overdue claim's figure for every full 30 days overdue. */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                return rs.getBigDecimal(1);
            }
        }
    }

    /** The sheet's period numbering from-date as set; null when blank (period numbering is off). */
    static LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                java.sql.Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's policy date as set; null when blank (the sheet's today stands in). */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                java.sql.Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's terms: the days after a claim's date by which it is due. */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                return rs.getInt(1);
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
