package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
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
 * The sheet's settings: its clerk limit (two decimals, or none), its floor (two decimals, the least
 * a claim's live due can be; 1.00 to start) and the role of each user name
 * (clerk, the default for any name, or steward), and its terms (whole days, 14 to start), and its late percent (two decimals, 0.00 to start: an overdue
 * claim's due gains it of its figure for every full 30 days overdue), and its policy date (blank to
 * start, then the sheet's today: a claim dated before it rounds half up, on or after it half to even),
 * and its period numbering from date (blank, off, to start: while it is a date on or before the sheet's
 * today, a claim opened is numbered within its period), and terms per grade (a grade without its own
 * terms uses the sheet's). A claim's due-by is fixed when it is created: its date plus the terms of
 * its person's grade in force on that date. Its cap (two decimals, or none): a person's due-total
 * is at most the cap; a due-total of n/a is not capped.
 */
public final class SettingsController {

    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");
    private static final Pattern TERMS = Pattern.compile("\\d{1,4}");
    private static final Set<String> ROLES = Set.of("clerk", "steward");
    private static final List<String> GRADES = List.of("A", "B", "C");

    private SettingsController() {
    }

    /**
     * POST /api/sheets/{id}/settings with body {"clerkLimit", "floor", "terms", "latePct", "policyDate", "periodNumberingFrom", "gradeTerms": {grade: days or blank}, "cap"}: saves each setting given
     * (a key left out, null, is unchanged). A blank clerk limit is no limit; the floor needs a value.
     * Each setting saved writes its SETTING_CHANGED line; a floor change is followed by the ROLLUP
     * and TOTALS lines for the figures it moved. Returns the settings.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        SettingsRequest req = ctx.bodyAsClass(SettingsRequest.class);
        boolean setLimit = req != null && req.clerkLimit() != null;
        boolean setFloor = req != null && req.floor() != null;
        boolean setTerms = req != null && req.terms() != null;
        boolean setLate = req != null && req.latePct() != null;
        boolean setPolicy = req != null && req.policyDate() != null;
        boolean setNumbering = req != null && req.periodNumberingFrom() != null;
        boolean setCap = req != null && req.cap() != null;
        boolean setGradeTerms = req != null && req.gradeTerms() != null && !req.gradeTerms().isEmpty();
        if (!setLimit && !setFloor && !setTerms && !setLate && !setPolicy && !setNumbering && !setGradeTerms && !setCap) {
            throw new BadRequestResponse("no setting was given");
        }
        BigDecimal limit = null;
        if (setLimit) {
            String text = req.clerkLimit().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the clerk limit must be 0.00 or more with up to two decimals, or blank");
                }
                limit = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal cap = null;
        if (setCap) {
            String text = req.cap().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the cap must be 0.00 or more with up to two decimals, or blank");
                }
                cap = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal floor = null;
        if (setFloor) {
            String text = req.floor().trim();
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("the floor must be 0.00 or more with up to two decimals");
            }
            floor = new BigDecimal(text).setScale(2);
        }
        Integer terms = null;
        if (setTerms) {
            String text = req.terms().trim();
            if (!TERMS.matcher(text).matches()) {
                throw new BadRequestResponse("the terms must be a whole number of days, 0 or more");
            }
            terms = Integer.parseInt(text);
        }
        // Each grade's own terms given, in grade order; null clears them (the grade uses the sheet's).
        Map<String, Integer> gradeTerms = new java.util.LinkedHashMap<>();
        if (setGradeTerms) {
            for (String grade : req.gradeTerms().keySet()) {
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("grade must be A, B or C");
                }
            }
            for (String grade : GRADES) {
                if (!req.gradeTerms().containsKey(grade) || req.gradeTerms().get(grade) == null) {
                    continue;
                }
                String text = req.gradeTerms().get(grade).trim();
                if (text.isEmpty()) {
                    gradeTerms.put(grade, null);
                } else if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("the terms of grade " + grade + " must be a whole number of days, 0 or more, or blank");
                } else {
                    gradeTerms.put(grade, Integer.parseInt(text));
                }
            }
        }
        BigDecimal latePct = null;
        if (setLate) {
            String text = req.latePct().trim();
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("the late percent must be 0.00 or more with up to two decimals");
            }
            latePct = new BigDecimal(text).setScale(2);
        }
        java.time.LocalDate policyDate = null;
        if (setPolicy) {
            String text = req.policyDate().trim();
            if (!text.isEmpty()) {
                try {
                    policyDate = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("the policy date must be a date (yyyy-MM-dd), or blank");
                }
            }
        }
        java.time.LocalDate numberingFrom = null;
        if (setNumbering) {
            String text = req.periodNumberingFrom().trim();
            if (!text.isEmpty()) {
                try {
                    numberingFrom = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("the period numbering from date must be a date (yyyy-MM-dd), or blank");
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            List<Rollup.Snapshot> before = new ArrayList<>();
            List<String> entries = new ArrayList<>();
            if (setLimit) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET clerk_limit = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, limit);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "clerk-limit", "value", limit == null ? "" : limit.toPlainString()));
            }
            if (setFloor) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET due_floor = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, floor);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "floor", "value", floor.toPlainString()));
            }
            if (setTerms) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET terms = ? WHERE id = ?")) {
                    ps.setInt(1, terms);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "terms", "value", Integer.toString(terms)));
            }
            for (Map.Entry<String, Integer> e : gradeTerms.entrySet()) {
                before.add(Rollup.take(c, sheet));
                if (e.getValue() == null) {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM grade_terms WHERE sheet_id = ? AND grade = ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, e.getKey());
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = c.prepareStatement(
                            "MERGE INTO grade_terms (sheet_id, grade, terms) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, e.getKey());
                        ps.setInt(3, e.getValue());
                        ps.executeUpdate();
                    }
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "terms-" + e.getKey(), "value", e.getValue() == null ? "" : Integer.toString(e.getValue())));
            }
            if (setLate) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET late_pct = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, latePct);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "late-pct", "value", latePct.toPlainString()));
            }
            if (setPolicy) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setDate(1, policyDate == null ? null : java.sql.Date.valueOf(policyDate));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "policy-date", "value", policyDate == null ? "" : policyDate.toString()));
            }
            if (setNumbering) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setDate(1, numberingFrom == null ? null : java.sql.Date.valueOf(numberingFrom));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "period-numbering-from", "value", numberingFrom == null ? "" : numberingFrom.toString()));
            }
            if (setCap) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET cap = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, cap);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "cap", "value", cap == null ? "" : cap.toPlainString()));
            }
            Audit.commitSteps(c, sheet, user, before, entries);
            ctx.json(view(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/roles with body {"user", "role"}: assigns a user name's role. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        RoleRequest req = ctx.bodyAsClass(RoleRequest.class);
        String name = req == null || req.user() == null ? "" : req.user().trim();
        String role = req == null || req.role() == null ? "" : req.role().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a user name is required");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("role must be clerk or steward");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("ROLE_SET", sheet, user, "user", name, "role", role));
            ctx.json(view(c, sheet));
        }
    }

    /** The sheet's settings: {"clerkLimit": two decimals or null, "floor": two decimals, "terms": days, "latePct": two decimals, "policyDate": yyyy-MM-dd or "", "periodNumberingFrom": yyyy-MM-dd or "", "gradeTerms": {grade: days}, "roles": [{user, role}] by name}. */
    public static Map<String, Object> view(Connection c, String sheet) throws SQLException {
        BigDecimal limit = clerkLimit(c, sheet);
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
        Map<String, Object> out = new java.util.HashMap<>();
        out.put("clerkLimit", limit == null ? null : limit.toPlainString());
        out.put("floor", floor(c, sheet).toPlainString());
        out.put("terms", terms(c, sheet));
        out.put("gradeTerms", gradeTerms(c, sheet));
        out.put("latePct", latePct(c, sheet).toPlainString());
        java.time.LocalDate policy = storedPolicyDate(c, sheet);
        out.put("policyDate", policy == null ? "" : policy.toString());
        java.time.LocalDate numbering = periodNumberingFrom(c, sheet);
        out.put("periodNumberingFrom", numbering == null ? "" : numbering.toString());
        BigDecimal cap = cap(c, sheet);
        out.put("cap", cap == null ? null : cap.toPlainString());
        out.put("roles", roles);
        return out;
    }

    /** The sheet's clerk limit, or null when it has none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal v = rs.next() ? rs.getBigDecimal(1) : null;
                return v == null ? null : v.setScale(2);
            }
        }
    }

    /** The sheet's cap: the most a person's due-total can be, or null when it has none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal v = rs.next() ? rs.getBigDecimal(1) : null;
                return v == null ? null : v.setScale(2);
            }
        }
    }

    /** A person's due-total from the sum of their figures: the sum, or the cap when it is above it. */
    static BigDecimal capped(BigDecimal sum, BigDecimal cap) {
        return cap != null && sum.compareTo(cap) > 0 ? cap : sum;
    }

    /** The sheet's floor: the least a claim's live due can be (1.00 until it is changed). */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT due_floor FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal v = rs.next() ? rs.getBigDecimal(1) : null;
                return v == null ? new BigDecimal("1.00") : v.setScale(2);
            }
        }
    }

    /** The sheet's terms in days (14 until they are changed). */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 14;
            }
        }
    }

    /** Each grade's own terms in days, by grade; a grade without its own terms is left out. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet) throws SQLException {
        Map<String, Integer> out = new java.util.TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade, terms FROM grade_terms WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getInt(2));
                }
            }
        }
        return out;
    }

    /**
     * The due-by of a claim of a person dated {@code date}: the date plus the terms of the person's
     * grade in force on that date, or the sheet's terms when that grade has none of its own (or the
     * person has no grade then).
     */
    static java.time.LocalDate dueBy(Connection c, String sheet, long personId, java.time.LocalDate date)
            throws SQLException {
        List<PersonController.DatedGrade> grades = PersonController.gradesBySheet(c, sheet).get(personId);
        String grade = grades == null ? null : PersonController.gradeOn(grades, date);
        Integer own = grade == null ? null : gradeTerms(c, sheet).get(grade);
        return date.plusDays(own != null ? own : terms(c, sheet));
    }

    /** The sheet's late percent (0.00 until it is changed). */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal v = rs.next() ? rs.getBigDecimal(1) : null;
                return v == null ? new BigDecimal("0.00") : v.setScale(2);
            }
        }
    }

    /** The sheet's policy date as stored: null when it is blank. */
    static java.time.LocalDate storedPolicyDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's period numbering from date: null when it is blank (period numbering is off). */
    static java.time.LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's policy date in force: the stored one, or the sheet's today when it is blank. */
    static java.time.LocalDate policyDate(Connection c, String sheet) throws SQLException {
        java.time.LocalDate stored = storedPolicyDate(c, sheet);
        return stored == null ? SheetController.today(c, sheet) : stored;
    }

    /** A user name's role on the sheet: clerk unless they were made steward. */
    static String role(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "clerk";
            }
        }
    }

    /** A user name and its role. */
    public record Role(String user, String role) {
    }

    /** Body of a settings change. */
    public record SettingsRequest(String clerkLimit, String floor, String terms, String latePct, String policyDate, String periodNumberingFrom,
            Map<String, String> gradeTerms, String cap) {
    }

    /** Body of a role assignment. */
    public record RoleRequest(String user, String role) {
    }
}
