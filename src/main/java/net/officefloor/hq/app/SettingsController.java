package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings: the role of each user name (clerk, the default for any name, or steward)
 * and the clerk limit (two decimals; null: no limit). A clerk may settle a claim only when its due
 * is at or below the limit (a due of n/a is within any limit); a steward settles anything. And the
 * floor (two decimals; 1.00 to start with): a claim's live due is at least the floor. And the terms
 * (whole days; 14 to start with): a claim is due by its date plus the terms. And the late percent
 * (two decimals; 0.00 to start with): an overdue claim gains it of its figure every full 30 days.
 * And the terms per grade (whole days, or blank): a claim of a person whose grade has its own terms
 * is due by its date plus those; a grade without them uses the sheet's terms. A claim's due-by is
 * fixed when it is created.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");
    private static final BigDecimal DEFAULT_LATE_PCT = new BigDecimal("0.00");
    private static final Pattern PERCENT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");
    static final int DEFAULT_TERMS = 14;
    private static final Pattern TERMS = Pattern.compile("\\d{1,4}");
    static final List<String> GRADES = List.of("A", "B", "C");
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    public record RoleForm(String user, String role) {
    }

    /** The settings to save; a key left null is not saved (and not recorded). */
    public record SettingsForm(String clerkLimit, String floor, String terms, String latePct, String policyDate,
            String periodNumberingFrom, Map<String, String> gradeTerms, String cap) {
    }

    public record Role(String user, String role) {
    }

    /** The settings as the screen shows them: every role set, the clerk limit (null: none), the floor, the terms, the late percent. */
    /** {@code gradeTerms}: each grade's own terms in days ("" when it uses the sheet's terms). */
    public record Settings(List<Role> roles, String clerkLimit, String floor, int terms, String latePct,
            String policyDate, String periodNumberingFrom, Map<String, String> gradeTerms, String cap) {
    }

    public static void get(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(settings(c, sheet));
        }
    }

    public static void setRole(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RoleForm form = ctx.bodyAsClass(RoleForm.class);
        String name = form == null || form.user() == null ? "" : form.user().trim();
        String role = form == null || form.role() == null ? "" : form.role().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A user name is required");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("A role is clerk or steward");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.change("ROLE_SET", sheet, user, "user=" + name, "role=" + role);
            ctx.json(settings(c, sheet));
        });
    }

    public static void save(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        SettingsForm form = ctx.bodyAsClass(SettingsForm.class);
        String limitText = form == null || form.clerkLimit() == null ? null : form.clerkLimit().trim();
        String floorText = form == null || form.floor() == null ? null : form.floor().trim();
        if (limitText != null && !limitText.isEmpty() && !LIMIT.matcher(limitText).matches()) {
            throw new BadRequestResponse("A clerk limit is an amount of 0.00 or more with up to two decimals, or blank");
        }
        if (floorText != null && !floorText.isEmpty() && !LIMIT.matcher(floorText).matches()) {
            throw new BadRequestResponse("A floor is an amount of 0.00 or more with up to two decimals");
        }
        String capText = form == null || form.cap() == null ? null : form.cap().trim();
        if (capText != null && !capText.isEmpty() && !LIMIT.matcher(capText).matches()) {
            throw new BadRequestResponse("A cap is an amount of 0.00 or more with up to two decimals, or blank");
        }
        BigDecimal cap = capText == null || capText.isEmpty() ? null : new BigDecimal(capText).setScale(2);
        String termsText = form == null || form.terms() == null ? null : form.terms().trim();
        if (termsText != null && !termsText.isEmpty() && !TERMS.matcher(termsText).matches()) {
            throw new BadRequestResponse("Terms are a whole number of days, 0 or more");
        }
        String lateText = form == null || form.latePct() == null ? null : form.latePct().trim();
        if (lateText != null && !lateText.isEmpty() && !PERCENT.matcher(lateText).matches()) {
            throw new BadRequestResponse("A late percent is 0.00 or more with up to two decimals");
        }
        String policyText = form == null || form.policyDate() == null ? null : form.policyDate().trim();
        LocalDate policyDate = null;
        if (policyText != null && !policyText.isEmpty()) {
            try {
                policyDate = LocalDate.parse(policyText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A policy date is a date (YYYY-MM-DD), or blank for the sheet's today");
            }
        }
        LocalDate policy = policyDate;
        String numberingText = form == null || form.periodNumberingFrom() == null ? null : form.periodNumberingFrom().trim();
        LocalDate numberingDate = null;
        if (numberingText != null && !numberingText.isEmpty()) {
            try {
                numberingDate = LocalDate.parse(numberingText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Period numbering from is a date (YYYY-MM-DD), or blank for off");
            }
        }
        LocalDate numberingFrom = numberingDate;
        // each grade's own terms to save, in grade order; null: blank, the grade uses the sheet's terms
        Map<String, Integer> gradeTerms = new LinkedHashMap<>();
        Map<String, String> gradeForm = form == null || form.gradeTerms() == null ? Map.of() : form.gradeTerms();
        for (String grade : GRADES) {
            String text = gradeForm.get(grade);
            if (text == null) {
                continue;
            }
            text = text.trim();
            if (!text.isEmpty() && !TERMS.matcher(text).matches()) {
                throw new BadRequestResponse("Terms for grade " + grade + " are a whole number of days, 0 or more, or blank");
            }
            gradeTerms.put(grade, text.isEmpty() ? null : Integer.valueOf(text));
        }
        for (String grade : gradeForm.keySet()) {
            if (!GRADES.contains(grade)) {
                throw new BadRequestResponse("A grade is A, B or C");
            }
        }
        // a blank late percent takes its default
        BigDecimal latePct = lateText == null ? null
                : lateText.isEmpty() ? DEFAULT_LATE_PCT : new BigDecimal(lateText).setScale(2);
        // blank terms take their default
        Integer terms = termsText == null ? null
                : termsText.isEmpty() ? DEFAULT_TERMS : Integer.valueOf(termsText);
        BigDecimal limit = limitText == null || limitText.isEmpty() ? null : new BigDecimal(limitText).setScale(2);
        // a blank floor takes its default
        BigDecimal floor = floorText == null ? null
                : floorText.isEmpty() ? DEFAULT_FLOOR : new BigDecimal(floorText).setScale(2);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            if (limitText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET clerk_limit = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, limit);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=clerk-limit",
                        "value=" + (limit == null ? "" : limit.toPlainString()));
            }
            if (floor != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET floor = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, floor);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=floor", "value=" + floor.toPlainString());
            }
            if (terms != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET terms = ? WHERE id = ?")) {
                    ps.setInt(1, terms);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=terms", "value=" + terms);
            }
            for (Map.Entry<String, Integer> e : gradeTerms.entrySet()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM grade_terms WHERE sheet_id = ? AND grade = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, e.getKey());
                    ps.executeUpdate();
                }
                if (e.getValue() != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO grade_terms (sheet_id, grade, terms) VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, e.getKey());
                        ps.setInt(3, e.getValue());
                        ps.executeUpdate();
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=terms-" + e.getKey(),
                        "value=" + (e.getValue() == null ? "" : e.getValue()));
            }
            if (latePct != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET late_pct = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, latePct);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=late-pct", "value=" + latePct.toPlainString());
            }
            if (policyText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setDate(1, policy == null ? null : Date.valueOf(policy));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=policy-date",
                        "value=" + (policy == null ? "" : policy.toString()));
            }
            if (numberingText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setDate(1, numberingFrom == null ? null : Date.valueOf(numberingFrom));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=period-numbering-from",
                        "value=" + (numberingFrom == null ? "" : numberingFrom.toString()));
            }
            if (capText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET cap = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, cap);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=cap",
                        "value=" + (cap == null ? "" : cap.toPlainString()));
            }
            // the floor moves every live due, and with them the figures
            Rollup.audit(c, sheet, user, before);
            ctx.json(settings(c, sheet));
        });
    }

    /** The sheet's floor: no live due is below it. */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT floor FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBigDecimal(1) != null ? rs.getBigDecimal(1).setScale(2) : DEFAULT_FLOOR;
            }
        }
    }

    /** The sheet's late percent: an overdue claim gains it of its figure every full 30 days. */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBigDecimal(1) != null ? rs.getBigDecimal(1).setScale(2) : DEFAULT_LATE_PCT;
            }
        }
    }

    /** The sheet's policy date as set, or null when it is blank (then the sheet's today is used). */
    static LocalDate policyDateSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The sheet's period numbering from-date, or null when it is off. */
    static LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The sheet's policy date in force: as set, else the sheet's today. */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        LocalDate set = policyDateSet(c, sheet);
        return set != null ? set : SheetController.today(c, sheet);
    }

    /** How a claim dated on a date rounds: half up before the policy date, half to even on or after it. */
    static RoundingMode rounding(Connection c, String sheet, LocalDate claimDate) throws SQLException {
        return claimDate.isBefore(policyDate(c, sheet)) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN;
    }

    /** The sheet's terms in days: a claim is due by its date plus these. */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : DEFAULT_TERMS;
            }
        }
    }

    /** Each grade's own terms in days, by grade; a grade without them is not in the map. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet) throws SQLException {
        Map<String, Integer> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, terms FROM grade_terms WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getInt(2));
                }
            }
        }
        return out;
    }

    /** The terms in days for a claim of a person of this grade: the grade's own, else the sheet's (also for a null grade). */
    static int termsFor(Connection c, String sheet, String grade) throws SQLException {
        Integer own = grade == null ? null : gradeTerms(c, sheet).get(grade);
        return own != null ? own : terms(c, sheet);
    }

    /** The user's role on the sheet: clerk unless set otherwise. */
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

    /** The sheet's cap, or null when there is none: a person's due-total is at most it. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBigDecimal(1) != null ? rs.getBigDecimal(1).setScale(2) : null;
            }
        }
    }

    /** A due-total held to the sheet's cap; n/a (null) is not capped. */
    static BigDecimal capped(Connection c, String sheet, BigDecimal dueTotal) throws SQLException {
        if (dueTotal == null) {
            return null;
        }
        BigDecimal cap = cap(c, sheet);
        return cap != null && dueTotal.compareTo(cap) > 0 ? cap : dueTotal;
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
        LocalDate policy = policyDateSet(c, sheet);
        LocalDate numbering = periodNumberingFrom(c, sheet);
        Map<String, Integer> own = gradeTerms(c, sheet);
        BigDecimal cap = cap(c, sheet);
        Map<String, String> gradeTerms = new LinkedHashMap<>();
        for (String grade : GRADES) {
            gradeTerms.put(grade, own.containsKey(grade) ? String.valueOf(own.get(grade)) : "");
        }
        return new Settings(roles, limit == null ? null : limit.setScale(2).toPlainString(),
                floor(c, sheet).toPlainString(), terms(c, sheet),
                latePct(c, sheet).toPlainString(), policy == null ? "" : policy.toString(),
                numbering == null ? "" : numbering.toString(), gradeTerms,
                cap == null ? "" : cap.toPlainString());
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
