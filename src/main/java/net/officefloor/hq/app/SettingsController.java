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
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings: the clerk limit (two decimals; blank is no limit), the floor (two
 * decimals, 1.00 unless set: a claim's live due is at least it), the terms (a whole number of
 * days, 14 unless set; a grade may have its own terms, used in place of the sheet's: a claim's
 * due-by is fixed when it is created, at its date plus the terms of its person's grade then), the late percent (two
 * decimals, 0.00 unless set: an overdue claim's due gains it for every full 30 days overdue) and the role of each
 * user name (clerk, the default for any name, or steward). A clerk can settle a claim only when
 * its due is at or below the clerk limit (a due of n/a is within any limit); a steward settles any.
 * The policy date (blank: the sheet's today) decides how a claim's live figures round: a claim
 * dated before it rounds half up, one dated on or after it half to even. Period numbering from (a
 * date; blank is off): while set and the sheet's today is on or after it, a claim opened is
 * numbered within its period. The cap (two decimals; blank is none): a person's due-total is at
 * most it.
 */
public final class SettingsController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final List<String> GRADES_ORDERED = List.of("A", "B", "C");
    private static final Set<String> GRADES = Set.copyOf(GRADES_ORDERED);
    private static final Pattern MONEY = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");

    private SettingsController() {
    }

    /** GET /api/sheets/{id}/settings — the clerk limit (null: none) and the roles set, by name. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(settings(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/settings — body {@code {"clerkLimit": ..., "floor": ..., "terms": ...}}; a key left
     * out (null) is left as it is. A blank clerk limit removes the limit; the floor is required.
     * Every value is checked before anything is written, so a refusal changes nothing.
     */
    public static void save(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        SettingsRequest body = ctx.bodyAsClass(SettingsRequest.class);
        String rawLimit = body == null || body.clerkLimit() == null ? null : body.clerkLimit().trim();
        String rawFloor = body == null || body.floor() == null ? null : body.floor().trim();
        BigDecimal limit = null;
        if (rawLimit != null && !rawLimit.isEmpty()) {
            if (!MONEY.matcher(rawLimit).matches()) {
                throw new BadRequestResponse("Enter the clerk limit as an amount of 0.00 or more, with up to two decimals.");
            }
            limit = new BigDecimal(rawLimit).setScale(2);
        }
        String rawTerms = body == null || body.terms() == null ? null : body.terms().trim();
        Integer terms = null;
        if (rawTerms != null) {
            if (!DAYS.matcher(rawTerms).matches()) {
                throw new BadRequestResponse("Enter the terms as a whole number of days, 0 or more.");
            }
            terms = Integer.parseInt(rawTerms);
        }
        // Terms per grade: a blank value removes the grade's own terms (it then uses the sheet's).
        Map<String, Integer> gradeTerms = new TreeMap<>();
        Set<String> gradeTermsCleared = new TreeSet<>();
        if (body != null && body.gradeTerms() != null) {
            for (Map.Entry<String, String> e : body.gradeTerms().entrySet()) {
                String grade = e.getKey() == null ? "" : e.getKey().trim();
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("Choose a grade: A, B or C.");
                }
                if (e.getValue() == null) {
                    continue;
                }
                String raw = e.getValue().trim();
                if (raw.isEmpty()) {
                    gradeTermsCleared.add(grade);
                } else if (!DAYS.matcher(raw).matches()) {
                    throw new BadRequestResponse("Enter the terms for grade " + grade + " as a whole number of days, 0 or more.");
                } else {
                    gradeTerms.put(grade, Integer.parseInt(raw));
                }
            }
        }
        String rawLate = body == null || body.latePct() == null ? null : body.latePct().trim();
        BigDecimal latePct = null;
        if (rawLate != null) {
            if (!MONEY.matcher(rawLate).matches()) {
                throw new BadRequestResponse("Enter the late percent as a percent of 0.00 or more, with up to two decimals.");
            }
            latePct = new BigDecimal(rawLate).setScale(2);
        }
        String rawPolicy = body == null || body.policyDate() == null ? null : body.policyDate().trim();
        java.time.LocalDate policyDate = null;
        if (rawPolicy != null && !rawPolicy.isEmpty()) {
            String refusal = "Enter the policy date as YYYY-MM-DD, or leave it blank for the sheet's today.";
            if (!DATE.matcher(rawPolicy).matches()) {
                throw new BadRequestResponse(refusal);
            }
            try {
                policyDate = java.time.LocalDate.parse(rawPolicy);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse(refusal);
            }
        }
        String rawNumbering = body == null || body.periodNumberingFrom() == null ? null : body.periodNumberingFrom().trim();
        java.time.LocalDate numberingFrom = null;
        if (rawNumbering != null && !rawNumbering.isEmpty()) {
            String refusal = "Enter the period numbering from date as YYYY-MM-DD, or leave it blank for off.";
            if (!DATE.matcher(rawNumbering).matches()) {
                throw new BadRequestResponse(refusal);
            }
            try {
                numberingFrom = java.time.LocalDate.parse(rawNumbering);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse(refusal);
            }
        }
        String rawCap = body == null || body.cap() == null ? null : body.cap().trim();
        BigDecimal cap = null;
        if (rawCap != null && !rawCap.isEmpty()) {
            if (!MONEY.matcher(rawCap).matches()) {
                throw new BadRequestResponse("Enter the cap as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.");
            }
            cap = new BigDecimal(rawCap).setScale(2);
        }
        BigDecimal floor = null;
        if (rawFloor != null) {
            if (!MONEY.matcher(rawFloor).matches()) {
                throw new BadRequestResponse("Enter the floor as an amount of 0.00 or more, with up to two decimals.");
            }
            floor = new BigDecimal(rawFloor).setScale(2);
        }
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
            }
            if (rawLimit != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET clerk_limit = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, limit);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=clerk-limit",
                        "value=" + (limit == null ? "" : limit.toPlainString()));
            }
            if (floor != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET floor = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, floor);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=floor",
                        "value=" + floor.toPlainString());
            }
            if (terms != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET terms = ? WHERE id = ?")) {
                    ps.setInt(1, terms);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=terms", "value=" + terms);
            }
            for (String grade : GRADES_ORDERED) {
                if (gradeTerms.containsKey(grade)) {
                    int days = gradeTerms.get(grade);
                    try (PreparedStatement ps = c.prepareStatement(
                            "MERGE INTO sheet_grade_terms (sheet_id, grade, terms) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, grade);
                        ps.setInt(3, days);
                        ps.executeUpdate();
                    }
                    Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=terms-" + grade, "value=" + days);
                } else if (gradeTermsCleared.contains(grade)) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM sheet_grade_terms WHERE sheet_id = ? AND grade = ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, grade);
                        ps.executeUpdate();
                    }
                    Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=terms-" + grade, "value=");
                }
            }
            if (latePct != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET late_pct = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, latePct);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=late-pct",
                        "value=" + latePct.toPlainString());
            }
            if (rawPolicy != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setObject(1, policyDate == null ? null : java.sql.Date.valueOf(policyDate), java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=policy-date",
                        "value=" + (policyDate == null ? "" : policyDate.toString()));
            }
            if (rawNumbering != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setObject(1, numberingFrom == null ? null : java.sql.Date.valueOf(numberingFrom), java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=period-numbering-from",
                        "value=" + (numberingFrom == null ? "" : numberingFrom.toString()));
            }
            if (rawCap != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET cap = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, cap);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=cap",
                        "value=" + (cap == null ? "" : cap.toPlainString()));
            }
            ctx.json(settings(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/roles — body {@code {"user": ..., "role": "clerk"|"steward"}}. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        RoleRequest body = ctx.bodyAsClass(RoleRequest.class);
        String user = body == null || body.user() == null ? "" : body.user().trim();
        String role = body == null || body.role() == null ? "" : body.role().trim();
        if (user.isEmpty()) {
            throw new BadRequestResponse("Enter a user name.");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("Choose a role: clerk or steward.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.change("ROLE_SET", sheet, Audit.user(ctx), "user=" + user, "role=" + role);
            ctx.json(settings(c, sheet));
        }
    }

    /** The user's role on the sheet: clerk unless they were made a steward. */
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

    /** The sheet's clerk limit; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /** The sheet's cap: a person's due-total is at most it; null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal cap = rs.next() ? rs.getBigDecimal(1) : null;
                return cap == null ? null : cap.setScale(2);
            }
        }
    }

    /** The due-total capped: at most the sheet's cap (none: as it is). */
    static BigDecimal capped(BigDecimal due, BigDecimal cap) {
        return cap != null && due.compareTo(cap) > 0 ? cap : due;
    }

    /** The sheet's floor: a claim's live due is at least it (1.00 unless set). */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT floor FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1).setScale(2) : new BigDecimal("1.00");
            }
        }
    }

    /** The sheet's terms in days: a claim is due by its date plus them (14 unless set). */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 14;
            }
        }
    }

    /** The grades' own terms, by grade; a grade not listed uses the sheet's terms. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet) throws SQLException {
        Map<String, Integer> out = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade, terms FROM sheet_grade_terms WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getInt(2));
                }
            }
        }
        return out;
    }

    /** The terms in force for the grade: its own, else the sheet's. */
    static int termsFor(Connection c, String sheet, String grade) throws SQLException {
        Integer own = gradeTerms(c, sheet).get(grade);
        return own != null ? own : terms(c, sheet);
    }

    /** The sheet's late percent (0.00 unless set). */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1).setScale(2) : new BigDecimal("0.00");
            }
        }
    }

    /** The sheet's policy date as set; null when blank (the sheet's today is then the policy date). */
    static java.time.LocalDate policyDateSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The policy date in force: the one set, else the sheet's today. */
    static java.time.LocalDate policyDate(Connection c, String sheet) throws SQLException {
        java.time.LocalDate set = policyDateSet(c, sheet);
        return set != null ? set : SheetController.today(c, sheet);
    }

    /** The sheet's period numbering from date; null when blank (period numbering is off). */
    static java.time.LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    private static Settings settings(Connection c, String sheet) throws SQLException {
        BigDecimal limit = clerkLimit(c, sheet);
        BigDecimal floor = floor(c, sheet);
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
        return new Settings(limit == null ? null : limit.setScale(2).toPlainString(), floor.toPlainString(),
                terms(c, sheet), latePct(c, sheet).toPlainString(), roles, policyDateSetString(c, sheet),
                periodNumberingFromString(c, sheet), gradeTerms(c, sheet), capString(c, sheet));
    }

    private static String capString(Connection c, String sheet) throws SQLException {
        BigDecimal cap = cap(c, sheet);
        return cap == null ? "" : cap.toPlainString();
    }

    private static String policyDateSetString(Connection c, String sheet) throws SQLException {
        java.time.LocalDate d = policyDateSet(c, sheet);
        return d == null ? "" : d.toString();
    }

    private static String periodNumberingFromString(Connection c, String sheet) throws SQLException {
        java.time.LocalDate d = periodNumberingFrom(c, sheet);
        return d == null ? "" : d.toString();
    }

    public record SettingsRequest(String clerkLimit, String floor, String terms, String latePct, String policyDate,
            String periodNumberingFrom, Map<String, String> gradeTerms, String cap) {
    }

    public record RoleRequest(String user, String role) {
    }

    public record Role(String user, String role) {
    }

    /** The sheet's settings; {@code clerkLimit} is null when there is no limit. */
    public record Settings(String clerkLimit, String floor, int terms, String latePct, List<Role> roles,
            String policyDate, String periodNumberingFrom, Map<String, Integer> gradeTerms, String cap) {
    }
}
