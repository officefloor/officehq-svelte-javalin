package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings: the role each user name has (clerk, the default for any name, or steward)
 * and the clerk limit (an amount with two decimals, or none). A clerk settles a claim outright only
 * when its due is at or below the clerk limit; above it the claim goes PENDING until a steward
 * approves or rejects it. A steward settles anything. The floor (an amount with
 * two decimals, 1.00 to start with) is the least a claim's live due can be. The terms (a whole
 * number of days, 14 to start with) is how long after its date a claim is due by; a grade may have
 * terms of its own (terms-A, terms-B, terms-C), and a grade without them uses the sheet's terms. A
 * claim's due-by is fixed when it is created. The late percent
 * (two decimals, 0.00 to start with) is what an overdue claim's due gains of its figure for every
 * full 30 days it is overdue. The policy date (a date, or blank for the sheet's today) decides how
 * a claim's live figures round: see {@link Rounding}. The period numbering from-date (a date, or
 * blank for off) turns on numbering claims within their period: see {@code ClaimController.nextNumber}.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,13}(\\.\\d{1,2})?");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");
    private static final Pattern TERMS = Pattern.compile("\\d{1,4}");
    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final int NAME_MAX = 200;

    private SettingsController() {
    }

    /** A user name's role. */
    public record Role(String user, String role) {
    }

    /** The settings as the screen shows them; {@code clerkLimit} is null for no limit. */
    public record Settings(String clerkLimit, String floor, int terms, String latePct, String policyDate,
            List<Role> roles, String periodNumberingFrom, Map<String, Integer> gradeTerms, String cap) {
    }

    /**
     * Body of POST /api/sheets/{id}/settings: the settings to change. An absent (null) one is left
     * as it is; a blank clerk limit means no limit; a floor and terms are required when sent.
     * {@code gradeTerms} are the terms of grades by grade; a blank one makes the grade use the sheet's terms.
     */
    public record SettingsRequest(String clerkLimit, String floor, String terms, String latePct, String policyDate,
            String periodNumberingFrom, Map<String, String> gradeTerms, String cap) {
    }

    /** Body of POST /api/sheets/{id}/roles. */
    public record RoleRequest(String user, String role) {
    }

    /** GET /api/sheets/{id}/settings — the clerk limit and the roles set, by user name. */
    public static void get(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(settings(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/settings — save the settings sent: the clerk limit, the floor, the terms. */
    public static void save(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        SettingsRequest body = ctx.bodyAsClass(SettingsRequest.class);
        boolean setLimit = body != null && body.clerkLimit() != null;
        boolean setFloor = body != null && body.floor() != null;
        boolean setTerms = body != null && body.terms() != null;
        boolean setLate = body != null && body.latePct() != null;
        boolean setPolicy = body != null && body.policyDate() != null;
        boolean setNumbering = body != null && body.periodNumberingFrom() != null;
        boolean setCap = body != null && body.cap() != null;
        BigDecimal cap = null;
        if (setCap) {
            String text = body.cap().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("A cap is an amount of 0.00 or more with at most two decimals");
                }
                cap = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal limit = null;
        if (setLimit) {
            String text = body.clerkLimit().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("A clerk limit is an amount of 0.00 or more with at most two decimals");
                }
                limit = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal floor = null;
        if (setFloor) {
            String text = body.floor().trim();
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A floor is an amount of 0.00 or more with at most two decimals");
            }
            floor = new BigDecimal(text).setScale(2);
        }
        int terms = 0;
        if (setTerms) {
            String text = body.terms().trim();
            if (!TERMS.matcher(text).matches()) {
                throw new BadRequestResponse("Terms are a whole number of days, 0 or more");
            }
            terms = Integer.parseInt(text);
        }
        Map<String, Integer> gradeTerms = new LinkedHashMap<>();
        if (body != null && body.gradeTerms() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeTerms()).entrySet()) {
                if (!GRADES.contains(e.getKey())) {
                    throw new BadRequestResponse("A grade is A, B or C");
                }
                String text = e.getValue() == null ? "" : e.getValue().trim();
                if (text.isEmpty()) {
                    gradeTerms.put(e.getKey(), null);
                } else if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("Terms are a whole number of days, 0 or more");
                } else {
                    gradeTerms.put(e.getKey(), Integer.parseInt(text));
                }
            }
        }
        BigDecimal latePct = null;
        if (setLate) {
            String text = body.latePct().trim();
            if (!PCT.matcher(text).matches()) {
                throw new BadRequestResponse("A late percent is 0.00 or more with at most two decimals");
            }
            latePct = new BigDecimal(text).setScale(2);
        }
        java.time.LocalDate policyDate = null;
        if (setPolicy) {
            String text = body.policyDate().trim();
            if (!text.isEmpty()) {
                try {
                    policyDate = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("A policy date is YYYY-MM-DD, or blank for the sheet's today");
                }
            }
        }
        java.time.LocalDate numberingFrom = null;
        if (setNumbering) {
            String text = body.periodNumberingFrom().trim();
            if (!text.isEmpty()) {
                try {
                    numberingFrom = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("Period numbering from is YYYY-MM-DD, or blank for off");
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            SheetController.today(c, sheet); // refuses an unknown sheet
            Rollup.Snapshot before = Rollup.take(c, sheet);
            List<String> lines = new ArrayList<>();
            if (setLimit) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET clerk_limit = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, limit);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=clerk-limit",
                        "value=" + (limit == null ? "" : limit.toPlainString())));
            }
            if (setFloor) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET due_floor = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, floor);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=floor", "value=" + floor.toPlainString()));
            }
            if (setTerms) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET terms = ? WHERE id = ?")) {
                    ps.setInt(1, terms);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=terms", "value=" + terms));
            }
            for (Map.Entry<String, Integer> e : gradeTerms.entrySet()) {
                if (e.getValue() == null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM sheet_grade_terms WHERE sheet_id = ? AND grade = ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, e.getKey());
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = c.prepareStatement(
                            "MERGE INTO sheet_grade_terms (sheet_id, grade, terms) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, e.getKey());
                        ps.setInt(3, e.getValue());
                        ps.executeUpdate();
                    }
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=terms-" + e.getKey(),
                        "value=" + (e.getValue() == null ? "" : e.getValue())));
            }
            if (setLate) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET late_pct = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, latePct);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=late-pct",
                        "value=" + latePct.toPlainString()));
            }
            if (setPolicy) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setObject(1, policyDate == null ? null : java.sql.Date.valueOf(policyDate), java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=policy-date",
                        "value=" + (policyDate == null ? "" : policyDate.toString())));
            }
            if (setNumbering) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setObject(1, numberingFrom == null ? null : java.sql.Date.valueOf(numberingFrom),
                            java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=period-numbering-from",
                        "value=" + (numberingFrom == null ? "" : numberingFrom.toString())));
            }
            if (setCap) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET due_cap = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, cap);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=cap",
                        "value=" + (cap == null ? "" : cap.toPlainString())));
            }
            lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            Audit.commitAndRecord(c, lines);
            ctx.json(settings(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/roles — assign a role to a user name. */
    public static void setRole(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        RoleRequest body = ctx.bodyAsClass(RoleRequest.class);
        String name = body == null || body.user() == null ? "" : body.user().trim();
        String role = body == null || body.role() == null ? "" : body.role().trim();
        if (name.isEmpty() || name.length() > NAME_MAX || name.contains(" ")) {
            throw new BadRequestResponse("A user name is required, without spaces");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("A role is clerk or steward");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            SheetController.today(c, sheet); // refuses an unknown sheet
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("ROLE_SET", sheet, user, "user=" + name, "role=" + role));
            ctx.json(new Role(name, role));
        }
    }

    /** The user name's role on the sheet: clerk unless set otherwise. */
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

    /**
     * Whether a clerk settling a claim whose due is {@code due} is above the sheet's clerk limit (the
     * claim then waits, PENDING, for a steward). A due of n/a (null) is within any limit; a sheet
     * with no limit, and a steward, are never over it.
     */
    static boolean overClerkLimit(Connection c, String sheet, String user, BigDecimal due) throws SQLException {
        if (due == null || !CLERK.equals(roleOf(c, sheet, user))) {
            return false;
        }
        BigDecimal limit = clerkLimit(c, sheet);
        return limit != null && due.compareTo(limit) > 0;
    }

    private static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /** The sheet's cap: the most a person's due-total can be; null for none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT due_cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /** The sheet's cap as the screen shows it: two decimals, or blank for none. */
    static String capText(Connection c, String sheet) throws SQLException {
        BigDecimal cap = cap(c, sheet);
        return cap == null ? "" : cap.toPlainString();
    }

    /** The sheet's floor: the least a claim's live due can be. */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT due_floor FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : BigDecimal.ONE.setScale(2);
            }
        }
    }

    /** The sheet's terms: the days after its date by which a claim is due. */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 14;
            }
        }
    }

    /** The terms of a grade: its own when set, else the sheet's terms (also for a null grade). */
    static int termsOf(Connection c, String sheet, String grade) throws SQLException {
        if (grade != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT terms FROM sheet_grade_terms WHERE sheet_id = ? AND grade = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return rs.getInt(1);
                    }
                }
            }
        }
        return terms(c, sheet);
    }

    /** The grades with terms of their own, by grade. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet) throws SQLException {
        Map<String, Integer> by = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, terms FROM sheet_grade_terms WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.put(rs.getString(1), rs.getInt(2));
                }
            }
        }
        return by;
    }

    /** The sheet's late percent: what an overdue claim gains of its figure per full 30 days overdue. */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO.setScale(2);
            }
        }
    }

    /** The policy date set on the sheet as YYYY-MM-DD; blank when it is the sheet's today. */
    static String policyDate(Connection c, String sheet) throws SQLException {
        java.time.LocalDate set = Rounding.storedPolicyDate(c, sheet);
        return set == null ? "" : set.toString();
    }

    /** The sheet's period numbering from-date; null when blank (off). */
    static java.time.LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                java.sql.Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    private static Settings settings(Connection c, String sheet) throws SQLException {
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
        java.time.LocalDate periodNumberingFrom = periodNumberingFrom(c, sheet);
        return new Settings(limit == null ? null : limit.toPlainString(), floor(c, sheet).toPlainString(),
                terms(c, sheet), latePct(c, sheet).toPlainString(), policyDate(c, sheet), roles,
                periodNumberingFrom == null ? "" : periodNumberingFrom.toString(), gradeTerms(c, sheet),
                capText(c, sheet));
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
