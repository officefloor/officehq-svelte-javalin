package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings: the role each user name holds (clerk, the default for any name, or steward)
 * the clerk limit, the largest due a clerk may settle (blank: no limit), and the floor, the least a
 * claim's live due can be (starts at 1.00), and the terms, the number of days after its date a claim is
 * due by (starts at 14), and the late percent, the percent of its figure an overdue claim gains for
 * every full 30 days it is overdue (starts at 0.00), and the policy date (blank: the sheet's today), which
 * decides how a claim's live figures round: half up for a claim dated before it, half to even on or after,
 * and the period numbering from (blank: off), from which on a claim opened is numbered within its period.
 */
public final class SettingsController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    static final String CLERK_LIMIT = "clerk-limit";
    static final String FLOOR = "floor";
    /** The cap: the most a person's due-total can be (blank: none). */
    static final String CAP = "cap";
    static final String TERMS = "terms";
    /** The key prefix of a grade's own terms: terms-A, terms-B, terms-C. */
    static final String TERMS_PREFIX = "terms-";
    static final List<String> GRADES = List.of("A", "B", "C");
    static final String LATE_PCT = "late-pct";
    static final String POLICY_DATE = "policy-date";
    static final String PERIOD_NUMBERING_FROM = "period-numbering-from";
    private static final Pattern DAYS = Pattern.compile("\\d{1,4}");
    private static final Pattern LIMIT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    record Role(String user, String role) {
    }

    /** The settings as the screen shows them: the clerk limit (two decimals, or null), the floor, the terms (days) and the roles set. */
    record Settings(String clerkLimit, String floor, String cap, String terms, String latePct, String policyDate, String periodNumberingFrom, List<Role> roles,
            Map<String, String> gradeTerms) {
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
            BigDecimal cap = Rollup.cap(c, sheet);
            ctx.json(new Settings(limit == null ? null : ClaimController.money(limit),
                    ClaimController.money(floor == null ? new BigDecimal("1.00") : floor),
                    cap == null ? null : ClaimController.money(cap), String.valueOf(terms(c, sheet)),
                    ClaimController.money(latePct(c, sheet)), policyDate(c, sheet), periodNumberingFrom(c, sheet), roles,
                    gradeTerms(c, sheet)));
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
     * POST /api/settings {sheet, user, key, value} -> {key, value}; key is clerk-limit or cap (value blank for
     * none) or floor (value required). A floor or cap change moves due-totals, so it audits how it moved the figures.
     */
    public static void setSetting(Context ctx) throws SQLException {
        SetSetting body = ctx.bodyAsClass(SetSetting.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String key = trimmed(body.key());
        if (key.startsWith(TERMS_PREFIX) && GRADES.contains(key.substring(TERMS_PREFIX.length()))) {
            setGradeTerms(ctx, sheet, user, key, key.substring(TERMS_PREFIX.length()), trimmed(body.value()));
            return;
        }
        if (!CLERK_LIMIT.equals(key) && !FLOOR.equals(key) && !CAP.equals(key) && !TERMS.equals(key) && !LATE_PCT.equals(key)
                && !POLICY_DATE.equals(key) && !PERIOD_NUMBERING_FROM.equals(key)) {
            throw new NotFoundResponse("No such setting");
        }
        String text = trimmed(body.value());
        if (TERMS.equals(key)) {
            setTerms(ctx, sheet, user, text);
            return;
        }
        if (POLICY_DATE.equals(key)) {
            setPolicyDate(ctx, sheet, user, text);
            return;
        }
        if (PERIOD_NUMBERING_FROM.equals(key)) {
            setPeriodNumberingFrom(ctx, sheet, user, text);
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
            String column = FLOOR.equals(key) ? "due_floor" : LATE_PCT.equals(key) ? "late_pct"
                    : CAP.equals(key) ? "due_cap" : "clerk_limit";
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

    /**
     * Sets a grade's own terms: a whole number of days, 0 or more; blank removes them, so the grade uses the
     * sheet's terms again. They fix the due-by only of claims created later, so they move no figure the rollup audits.
     */
    private static void setGradeTerms(Context ctx, String sheet, String user, String key, String grade, String text)
            throws SQLException {
        if (!text.isEmpty() && !DAYS.matcher(text).matches()) {
            throw new BadRequestResponse("The terms must be a whole number of days, 0 or more, or blank");
        }
        String shown = text.isEmpty() ? "" : String.valueOf(Integer.parseInt(text));
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (shown.isEmpty()) {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM grade_terms WHERE sheet_id = ? AND grade = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO grade_terms (sheet_id, grade, days) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setInt(3, Integer.parseInt(shown));
                    ps.executeUpdate();
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key + " value=" + shown);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, key, shown.isEmpty() ? null : shown));
    }

    /** Each grade's own terms in days, by grade; a grade without its own terms is absent. */
    static Map<String, String> gradeTerms(Connection c, String sheet) throws SQLException {
        Map<String, String> terms = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade, days FROM grade_terms WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    terms.put(rs.getString(1), String.valueOf(rs.getInt(2)));
                }
            }
        }
        return terms;
    }

    /** The terms in days of {@code grade}: its own terms, else the sheet's. */
    static int termsOf(Connection c, String sheet, String grade) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT days FROM grade_terms WHERE sheet_id = ? AND grade = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        }
        return terms(c, sheet);
    }

    /**
     * The due-by of a claim created now for the person dated {@code date}: its date plus the terms of the
     * person's grade in force on that date. It is fixed when the claim is created.
     */
    static LocalDate dueBy(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        Grades grades = Grades.of(c, personId, sheet);
        String grade = grades == null ? null : grades.on(date);
        int days = grade == null ? terms(c, sheet) : termsOf(c, sheet, grade);
        return date.plusDays(days);
    }

    /**
     * Sets the policy date: a date (YYYY-MM-DD), or blank for the sheet's today. It moves the rounding of
     * live figures, so it audits how it moved them.
     */
    private static void setPolicyDate(Context ctx, String sheet, String user, String text) throws SQLException {
        LocalDate date = null;
        if (!text.isEmpty()) {
            try {
                date = LocalDate.parse(text);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The policy date must be a date (YYYY-MM-DD) or blank");
            }
        }
        String shown = date == null ? "" : date.toString();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                ps.setDate(1, date == null ? null : Date.valueOf(date));
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + POLICY_DATE + " value=" + shown);
            rollup.audit(c, sheet, user);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, POLICY_DATE, shown));
    }

    /**
     * Sets the period numbering from: a date (YYYY-MM-DD), or blank for off. It changes only how claims
     * opened later are numbered, so it moves no figure the rollup audits.
     */
    private static void setPeriodNumberingFrom(Context ctx, String sheet, String user, String text) throws SQLException {
        LocalDate date = null;
        if (!text.isEmpty()) {
            try {
                date = LocalDate.parse(text);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The period numbering from must be a date (YYYY-MM-DD) or blank");
            }
        }
        String shown = date == null ? "" : date.toString();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                ps.setDate(1, date == null ? null : Date.valueOf(date));
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + PERIOD_NUMBERING_FROM + " value=" + shown);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, PERIOD_NUMBERING_FROM, shown));
    }

    /** The sheet's period numbering from as set (YYYY-MM-DD); blank when it is off. */
    static String periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? "" : d.toLocalDate().toString();
            }
        }
    }

    /** The sheet's policy date as set (YYYY-MM-DD); blank when it follows the sheet's today. */
    static String policyDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? "" : d.toLocalDate().toString();
            }
        }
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
