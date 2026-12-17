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
 * (null) means no limit. The cap ({@code cap}) is the most a person's due-total may be: a number with
 * up to two decimals, or blank (null) for none; a due-total above it shows the cap, an n/a one is not
 * capped. The floor ({@code floor}) is the least a claim's live due may be: a number
 * with up to two decimals (never blank), 1.00 on a new sheet. The terms ({@code terms}) are the
 * number of days after a claim's date by which it is due: a whole number of days (never blank), 14
 * on a new sheet. A grade may have terms of its own ({@code terms-A}, {@code terms-B}, {@code terms-C}):
 * a whole number of days, or blank for the sheet's terms. A claim's due-by is fixed when it is
 * created from the terms of its person's grade on its date ({@link #termsOn}). The late percent ({@code late-pct}) is charged on an overdue claim's figure for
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
    private static final Pattern GRADE_TERMS = Pattern.compile("terms-[ABC]");
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");

    private SettingsController() {
    }

    record Role(String user, String role) {
    }

    record Settings(String clerkLimit, String cap, String floor, int terms, Map<String, Integer> gradeTerms, String latePct, String policyDate, String periodNumberingFrom, List<Role> roles) { // clerkLimit: null when there is no limit; cap: "" when there is none; policyDate, periodNumberingFrom: "" when blank
    }

    /** GET /api/sheets/{id}/settings — the clerk limit and the roles assigned on the sheet. */
    public static void get(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            String limit = ClaimController.money(clerkLimit(c, sheet));
            BigDecimal capValue = cap(c, sheet);
            String cap = capValue == null ? "" : ClaimController.money(capValue);
            String floor = ClaimController.money(floor(c, sheet));
            int terms = terms(c, sheet);
            Map<String, Integer> gradeTerms = gradeTerms(c, sheet);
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
            ctx.json(new Settings(limit, cap, floor, terms, gradeTerms, latePct, policyDate, numberingFrom, roles));
        }
    }

    /** POST /api/sheets/{id}/settings {key, value} — change a setting (clerk-limit, cap, floor, terms, late-pct, policy-date or period-numbering-from). */
    public static void set(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawKey = body.get("key");
        String key = rawKey == null ? "" : rawKey.toString().trim();
        if (GRADE_TERMS.matcher(key).matches()) {
            setGradeTerms(ctx, sheet, user, key, body.get("value"));
            return;
        }
        String column = switch (key) {
            case "clerk-limit" -> "clerk_limit";
            case "cap" -> "due_cap";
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
            // The cap, the floor, the late percent and the policy date move live dues, so the rollup lines follow the setting's own line.
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("SETTING_CHANGED", sheet, user,
                    "key=" + key, "value=" + shown), c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("key", key, "value", shown));
    }

    /** Save a grade's own terms ({@code terms-<grade>}): a whole number of days, or blank for the sheet's terms. */
    private static void setGradeTerms(Context ctx, String sheet, String user, String key, Object rawValue) throws SQLException {
        String grade = key.substring("terms-".length());
        String text = rawValue == null ? "" : rawValue.toString().trim();
        Integer days;
        if (text.isEmpty()) {
            days = null;
        } else if (DAYS.matcher(text).matches()) {
            days = Integer.parseInt(text);
        } else {
            throw new BadRequestResponse("a grade's terms must be a whole number of days, or blank for the sheet's terms");
        }
        String shown = days == null ? "" : days.toString();
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            if (days == null) {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM grade_terms WHERE sheet_id = ? AND grade = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO grade_terms (sheet_id, grade, terms) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setInt(3, days);
                    ps.executeUpdate();
                }
            }
            // A due-by is fixed when its claim is created, so no live figure moves.
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=" + key, "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", key, "value", shown));
    }

    /** The grades with terms of their own, and those terms. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet) throws SQLException {
        Map<String, Integer> terms = new java.util.TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade, terms FROM grade_terms WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    terms.put(rs.getString(1), rs.getInt(2));
                }
            }
        }
        return terms;
    }

    /** The terms for a person's claim dated {@code date}: those of the grade in force on it, else the sheet's. */
    static int termsOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE((SELECT t.terms FROM grade_terms t WHERE t.sheet_id = s.id AND t.grade = "
                        + PersonController.gradeOn("?", "?") + "), s.terms) FROM sheet s WHERE s.id = ?")) {
            ps.setLong(1, personId);
            ps.setDate(2, java.sql.Date.valueOf(date));
            ps.setString(3, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                return rs.getInt(1);
            }
        }
    }

    /** A money setting's value as typed: null for a blank clerk limit or cap. */
    private static BigDecimal money(String key, String text) {
        BigDecimal value;
        if (text.isEmpty() && (key.equals("clerk-limit") || key.equals("cap"))) {
            value = null;
        } else if (LIMIT.matcher(text).matches()) {
            value = new BigDecimal(text).setScale(2);
        } else if (key.equals("floor")) {
            throw new BadRequestResponse("the floor must be a number with up to two decimals");
        } else if (key.equals("cap")) {
            throw new BadRequestResponse("the cap must be a number with up to two decimals, or blank");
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

    /** The sheet's cap: the most a person's due-total may be; null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT due_cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                return rs.getBigDecimal(1);
            }
        }
    }

    /** A due-total held to the cap: the lesser of the two (unchanged when there is no cap). */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap) {
        return cap == null || dueTotal.compareTo(cap) <= 0 ? dueTotal : cap.setScale(2);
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
