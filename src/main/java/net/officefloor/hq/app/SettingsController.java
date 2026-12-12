package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;

/**
 * A sheet's settings: the role of each user name (clerk by default, or steward), the clerk limit,
 * the floor, the cap, the terms, the late percent, the policy date and the period numbering from-date.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");
    private static final Pattern PCT = Pattern.compile("\\d{1,4}(\\.\\d{1,2})?");
    private static final Pattern DAYS = Pattern.compile("\\d{1,4}");

    private SettingsController() {
    }

    /** GET /api/sheets/{id}/settings — {clerkLimit, floor, terms, latePct, roles: [{user, role}]}. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            List<Map<String, Object>> roles = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT user_name, role FROM sheet_role WHERE sheet_id = ? ORDER BY user_name")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        roles.add(role(rs.getString(1), rs.getString(2)));
                    }
                }
            }
            BigDecimal limit = clerkLimit(c, sheet);
            Map<String, Object> m = new HashMap<>();
            m.put("clerkLimit", limit == null ? null : limit.setScale(2).toPlainString());
            m.put("floor", floor(c, sheet).setScale(2).toPlainString());
            BigDecimal cap = cap(c, sheet);
            m.put("cap", cap == null ? null : cap.setScale(2).toPlainString());
            m.put("terms", terms(c, sheet));
            m.put("gradeTerms", gradeTerms(c, sheet));
            m.put("latePct", latePct(c, sheet).setScale(2).toPlainString());
            LocalDate policy = policyDateSet(c, sheet);
            m.put("policyDate", policy == null ? "" : policy.toString());
            LocalDate numbering = periodNumberingFrom(c, sheet);
            m.put("periodNumberingFrom", numbering == null ? "" : numbering.toString());
            m.put("roles", roles);
            ctx.json(m);
        }
    }

    /** POST /api/sheets/{id}/roles {user, role} — assigns a role to a user name. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String by = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String user = text(body.get("user"));
        String role = text(body.get("role"));
        if (user.isEmpty() || user.length() > 200) {
            throw new BadRequestResponse("A user name is required");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("The role must be clerk or steward");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.change("ROLE_SET", sheet, by, "user=" + user, "role=" + role);
            c.commit();
        }
        ctx.json(role(user, role));
    }

    /**
     * POST /api/sheets/{id}/settings {clerkLimit?, floor?, terms?, latePct?, policyDate?, periodNumberingFrom?} — sets the settings the body
     * carries: the clerk limit (blank: no limit), the floor (blank: the default, 1.00), the terms in
     * days (blank: the default, 14), the late percent (blank: the default, 0.00) and the policy date
     * (blank: the sheet's today). Answers {clerkLimit, floor, terms, latePct, policyDate}.
     */
    public static void save(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String by = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        boolean setLimit = body.containsKey("clerkLimit");
        boolean setFloor = body.containsKey("floor");
        boolean setCap = body.containsKey("cap");
        boolean setTerms = body.containsKey("terms");
        boolean setLate = body.containsKey("latePct");
        boolean setPolicy = body.containsKey("policyDate");
        boolean setNumbering = body.containsKey("periodNumberingFrom");
        // Terms per grade: "terms-<grade>" (blank: the grade uses the sheet's terms).
        Map<String, Integer> gradeTerms = new LinkedHashMap<>();
        for (String grade : GRADES) {
            String key = "terms-" + grade;
            if (body.containsKey(key)) {
                String text = text(body.get(key));
                if (!text.isEmpty() && !DAYS.matcher(text).matches()) {
                    throw new BadRequestResponse("The terms of grade " + grade + " must be a whole number of days, 0 or more");
                }
                gradeTerms.put(grade, text.isEmpty() ? null : Integer.parseInt(text));
            }
        }
        BigDecimal limit = null;
        if (setLimit) {
            String text = text(body.get("clerkLimit"));
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("The clerk limit must be 0.00 or more, with up to two decimals");
                }
                limit = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal floor = DEFAULT_FLOOR;
        if (setFloor) {
            String text = text(body.get("floor"));
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("The floor must be 0.00 or more, with up to two decimals");
                }
                floor = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal cap = null;
        if (setCap) {
            String text = text(body.get("cap"));
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("The cap must be 0.00 or more, with up to two decimals");
                }
                cap = new BigDecimal(text).setScale(2);
            }
        }
        int terms = DEFAULT_TERMS;
        if (setTerms) {
            String text = text(body.get("terms"));
            if (!text.isEmpty()) {
                if (!DAYS.matcher(text).matches()) {
                    throw new BadRequestResponse("The terms must be a whole number of days, 0 or more");
                }
                terms = Integer.parseInt(text);
            }
        }
        BigDecimal late = DEFAULT_LATE_PCT;
        if (setLate) {
            String text = text(body.get("latePct"));
            if (!text.isEmpty()) {
                if (!PCT.matcher(text).matches()) {
                    throw new BadRequestResponse("The late percent must be 0.00 or more, with up to two decimals");
                }
                late = new BigDecimal(text).setScale(2);
            }
        }
        LocalDate policy = null;
        if (setPolicy) {
            String text = text(body.get("policyDate"));
            if (!text.isEmpty()) {
                try {
                    policy = LocalDate.parse(text, ISO_DATE);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The policy date must be a date (yyyy-mm-dd)");
                }
            }
        }
        LocalDate numbering = null;
        if (setNumbering) {
            String text = text(body.get("periodNumberingFrom"));
            if (!text.isEmpty()) {
                try {
                    numbering = LocalDate.parse(text, ISO_DATE);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The period numbering from-date must be a date (yyyy-mm-dd)");
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            if (setLimit) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET clerk_limit = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, limit);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=clerk-limit",
                        "value=" + (limit == null ? "" : limit.toPlainString()));
            }
            if (setFloor) {
                // The floor moves every live due, so the figures it moves are told after it.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET floor = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, floor);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=floor", "value=" + floor.toPlainString());
                Rollup.audit(c, sheet, by, before);
            }
            if (setCap) {
                // The cap bounds every due-total, so the figures it moves are told after it.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET cap = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, cap);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=cap", "value=" + (cap == null ? "" : cap.toPlainString()));
                Rollup.audit(c, sheet, by, before);
            }
            if (setTerms) {
                // A claim's due-by is fixed when it is created, so the terms move no claim already made.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET terms = ? WHERE id = ?")) {
                    ps.setInt(1, terms);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=terms", "value=" + terms);
            }
            for (Map.Entry<String, Integer> e : gradeTerms.entrySet()) {
                try (PreparedStatement ps = c.prepareStatement(e.getValue() == null
                        ? "DELETE FROM grade_terms WHERE sheet_id = ? AND grade = ?"
                        : "MERGE INTO grade_terms (sheet_id, grade, terms) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, e.getKey());
                    if (e.getValue() != null) {
                        ps.setInt(3, e.getValue());
                    }
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=terms-" + e.getKey(),
                        "value=" + (e.getValue() == null ? "" : e.getValue().toString()));
            }
            if (setLate) {
                // The late percent moves the due of every overdue claim not settled.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET late_pct = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, late);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=late-pct", "value=" + late.toPlainString());
                Rollup.audit(c, sheet, by, before);
            }
            if (setPolicy) {
                // The policy date decides how live figures round, so the figures it moves are told after it.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setDate(1, policy == null ? null : java.sql.Date.valueOf(policy));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=policy-date",
                        "value=" + (policy == null ? "" : policy.toString()));
                Rollup.audit(c, sheet, by, before);
            }
            if (setNumbering) {
                // Numbers already given are kept; only claims opened from now on follow it.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setDate(1, numbering == null ? null : java.sql.Date.valueOf(numbering));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=period-numbering-from",
                        "value=" + (numbering == null ? "" : numbering.toString()));
            }
            BigDecimal nowLimit = clerkLimit(c, sheet);
            LocalDate nowNumbering = periodNumberingFrom(c, sheet);
            LocalDate nowPolicy = policyDateSet(c, sheet);
            BigDecimal nowFloor = floor(c, sheet);
            int nowTerms = terms(c, sheet);
            BigDecimal nowLate = latePct(c, sheet);
            Map<String, Object> m = new HashMap<>();
            m.put("clerkLimit", nowLimit == null ? null : nowLimit.setScale(2).toPlainString());
            m.put("floor", nowFloor.setScale(2).toPlainString());
            BigDecimal nowCap = cap(c, sheet);
            m.put("cap", nowCap == null ? null : nowCap.setScale(2).toPlainString());
            m.put("terms", nowTerms);
            m.put("gradeTerms", gradeTerms(c, sheet));
            m.put("latePct", nowLate.setScale(2).toPlainString());
            m.put("policyDate", nowPolicy == null ? "" : nowPolicy.toString());
            m.put("periodNumberingFrom", nowNumbering == null ? "" : nowNumbering.toString());
            c.commit();
            ctx.json(m);
        }
    }

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    /**
     * The sheet's period numbering from-date, or null when it is blank (off). While the sheet's today
     * is on or after it, a claim opened is numbered within its period.
     */
    static LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The policy date set on a sheet, or null when it is blank. */
    static LocalDate policyDateSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /**
     * The sheet's policy date in force: the one set, or the sheet's today when it is blank. A claim
     * dated before it rounds half up; one dated on or after it, half to even.
     */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        LocalDate set = policyDateSet(c, sheet);
        return set != null ? set : SheetController.today(c, sheet);
    }

    /** The late percent of a sheet before it is ever set. */
    static final BigDecimal DEFAULT_LATE_PCT = new BigDecimal("0.00");

    /** The sheet's late percent: charged on an overdue claim's figure for every full 30 days overdue. */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal pct = rs.next() ? rs.getBigDecimal(1) : null;
                return pct == null ? DEFAULT_LATE_PCT : pct;
            }
        }
    }

    /** The floor of a sheet before it is ever set. */
    static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");

    /** The sheet's floor: a claim's live due is at least this figure. */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT floor FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal floor = rs.next() ? rs.getBigDecimal(1) : null;
                return floor == null ? DEFAULT_FLOOR : floor;
            }
        }
    }

    /** The sheet's cap, or null when there is none: a person's due-total is at most this figure. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /** A due-total under the cap: at most the cap; n/a (null) and no cap leave it as it is. */
    static BigDecimal capped(BigDecimal due, BigDecimal cap) {
        return due == null || cap == null || due.compareTo(cap) <= 0 ? due : cap;
    }

    /** The terms of a sheet before they are ever set, in days. */
    static final int DEFAULT_TERMS = 14;

    /** The sheet's terms: a claim is due by its date plus this many days. */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : DEFAULT_TERMS;
            }
        }
    }

    /** The grades that may have terms of their own. */
    static final List<String> GRADES = List.of("A", "B", "C");

    /** The terms each grade has of its own: grade to days, or null when it uses the sheet's terms. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet) throws SQLException {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String grade : GRADES) {
            m.put(grade, null);
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT grade, terms FROM grade_terms WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    m.put(rs.getString(1).trim(), rs.getInt(2));
                }
            }
        }
        return m;
    }

    /** The terms of a grade: its own, or the sheet's when it has none (or the grade is null). */
    static int termsOf(Connection c, String sheet, String grade) throws SQLException {
        if (grade != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT terms FROM grade_terms WHERE sheet_id = ? AND grade = ?")) {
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

    /** The role of a user name on a sheet: clerk unless set otherwise. */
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

    /** The sheet's clerk limit, or null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    private static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("Load the sheet first");
                }
            }
        }
    }

    private static Map<String, Object> role(String user, String role) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("user", user);
        m.put("role", role);
        return m;
    }

    private static String sheet(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty() || text(ctx.header("X-User")).isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return sheet;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
