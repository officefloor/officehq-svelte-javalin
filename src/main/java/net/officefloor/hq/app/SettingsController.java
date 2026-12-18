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
import java.util.TreeMap;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A sheet's settings: the role of each user name (clerk, the default for any name, or steward) and
 * the clerk limit (the highest due a clerk may settle, two decimals; none when blank) and the floor
 * (the least a claim's live due can be, two decimals; 1.00 to start with, and when saved blank)
 * and the terms (the number of days after its date a claim is due by; 14 to start with, and when
 * saved blank) and the late percent (the percent of its figure an overdue claim's due gains for every
 * full 30 days it is overdue, two decimals; 0.00 to start with, and when saved blank) and the
 * policy date (a claim dated before it rounds half up, one on or after it half to even; none when
 * blank, and then it is the sheet's today) and the period numbering from (while it is a date on or
 * before the sheet's today, a claim opened is numbered within its period; off when blank) and the
 * terms per grade (a grade's own terms, in days; a grade without its own uses the sheet's terms, and
 * saving them blank removes them) and the cap (the most a person's due-total can be, two decimals;
 * none when blank).
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");
    private static final int DEFAULT_TERMS = 14;
    private static final BigDecimal DEFAULT_LATE_PCT = new BigDecimal("0.00");
    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");
    private static final Pattern LIMIT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    /** A user's role on the sheet. */
    public record Role(String user, String role) {
    }

    /**
     * The sheet's settings as the front end sees them; the clerk limit is null when there is none.
     * The floor and the late percent have two decimals; the terms are a whole number of days.
     */
    public record Settings(String clerkLimit, String floor, int terms, String latePct, List<Role> roles,
            String policyDate, String periodNumberingFrom, Map<String, Integer> gradeTerms, String cap) {
    }

    /** The request body of a role set. */
    public record RoleBody(String user, String role) {
    }

    /**
     * The request body of a settings save. A missing key leaves that setting as it is; a blank clerk
     * limit means no limit, a blank floor the default 1.00 and blank terms the default 14 days
     * and a blank late percent the default 0.00 and a blank policy date none (the sheet's today).
     */
    public record SettingsBody(String clerkLimit, String floor, String terms, String latePct, String policyDate,
            String periodNumberingFrom, Map<String, String> gradeTerms, String cap) {
    }

    /** GET /api/sheets/{id}/settings — the sheet's roles and clerk limit. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(settings(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/roles — give a user name a role on the sheet. */
    public static void setRole(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        RoleBody body = ctx.bodyAsClass(RoleBody.class);
        String name = body == null || body.user() == null ? "" : body.user().trim();
        String role = body == null || body.role() == null ? "" : body.role().trim();
        if (name.isEmpty() || name.chars().anyMatch(Character::isWhitespace)) {
            throw new BadRequestResponse("the user must be a name without spaces");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("the role must be clerk or steward");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setString(3, role);
                    ps.executeUpdate();
                }
                Audit.record("ROLE_SET sheet=" + sheet + " by=" + user + " user=" + name + " role=" + role);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(settings(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/settings — save the settings the body has: the clerk limit, the floor, the terms. */
    public static void save(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        SettingsBody body = ctx.bodyAsClass(SettingsBody.class);
        boolean setLimit = body != null && body.clerkLimit() != null;
        boolean setFloor = body != null && body.floor() != null;
        BigDecimal limit = setLimit ? amount(body.clerkLimit(), null, "clerk limit") : null;
        BigDecimal floor = setFloor ? amount(body.floor(), DEFAULT_FLOOR, "floor") : null;
        boolean setTerms = body != null && body.terms() != null;
        int terms = setTerms ? days(body.terms()) : DEFAULT_TERMS;
        boolean setLatePct = body != null && body.latePct() != null;
        BigDecimal latePct = setLatePct ? percent(body.latePct()) : null;
        boolean setPolicyDate = body != null && body.policyDate() != null;
        LocalDate policyDate = setPolicyDate ? date(body.policyDate(), "policy date") : null;
        boolean setNumberingFrom = body != null && body.periodNumberingFrom() != null;
        LocalDate numberingFrom = setNumberingFrom ? date(body.periodNumberingFrom(), "period numbering from") : null;
        boolean setCap = body != null && body.cap() != null;
        BigDecimal cap = setCap ? amount(body.cap(), null, "cap") : null;
        Map<String, Integer> gradeTerms = new TreeMap<>(); // a null value removes the grade's own terms
        if (body != null && body.gradeTerms() != null) {
            for (Map.Entry<String, String> e : body.gradeTerms().entrySet()) {
                if (!GRADES.contains(e.getKey())) {
                    throw new BadRequestResponse("the grade must be A, B or C");
                }
                if (e.getValue() != null) {
                    gradeTerms.put(e.getKey(), e.getValue().trim().isEmpty() ? null : days(e.getValue()));
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            c.setAutoCommit(false);
            try {
                if (setLimit) {
                    update(c, sheet, "clerk_limit", limit);
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=clerk-limit value="
                            + (limit == null ? "" : limit.toPlainString()));
                }
                if (setFloor) {
                    update(c, sheet, "floor", floor);
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=floor value="
                            + floor.toPlainString());
                }
                if (setTerms) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET terms = ? WHERE id = ?")) {
                        ps.setInt(1, terms);
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=terms value=" + terms);
                }
                if (setLatePct) {
                    update(c, sheet, "late_pct", latePct);
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=late-pct value="
                            + latePct.toPlainString());
                }
                if (setPolicyDate) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                        ps.setDate(1, policyDate == null ? null : java.sql.Date.valueOf(policyDate));
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=policy-date value="
                            + (policyDate == null ? "" : policyDate));
                }
                if (setNumberingFrom) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                        ps.setDate(1, numberingFrom == null ? null : java.sql.Date.valueOf(numberingFrom));
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=period-numbering-from value="
                            + (numberingFrom == null ? "" : numberingFrom));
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
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=terms-" + e.getKey() + " value="
                            + (e.getValue() == null ? "" : e.getValue()));
                }
                if (setCap) {
                    update(c, sheet, "cap", cap);
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=cap value="
                            + (cap == null ? "" : cap.toPlainString()));
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(settings(c, sheet));
        }
    }

    /** A typed amount of 0.00 or more with up to two decimals, at scale 2; blank answers the fallback. */
    private static BigDecimal amount(String typed, BigDecimal blank, String what) {
        String raw = typed.trim();
        if (raw.isEmpty()) {
            return blank;
        }
        if (!LIMIT.matcher(raw).matches()) {
            throw new BadRequestResponse("the " + what + " must be an amount of 0.00 or more, with up to two decimals");
        }
        return new BigDecimal(raw).setScale(2);
    }

    /** A typed late percent: 0.00 or more with up to two decimals, at scale 2; blank answers 0.00. */
    private static BigDecimal percent(String typed) {
        String raw = typed.trim();
        if (raw.isEmpty()) {
            return DEFAULT_LATE_PCT;
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("the late percent must be a percent of 0.00 or more, with up to two decimals");
        }
        return new BigDecimal(raw).setScale(2);
    }

    /** The sheet's late percent (0.00 for a sheet never loaded). */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1).setScale(2) : DEFAULT_LATE_PCT;
            }
        }
    }

    /** A typed policy date (YYYY-MM-DD); blank answers none. */
    private static LocalDate date(String typed, String what) {
        String raw = typed.trim();
        if (raw.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the " + what + " must be a date (YYYY-MM-DD), or blank");
        }
    }

    /** The sheet's policy date as saved; null when there is none (it is then the sheet's today). */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's period numbering from as saved; null when it is off. */
    static LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** Typed terms: a whole number of days, 0 or more; blank answers the default 14. */
    private static int days(String typed) {
        String raw = typed.trim();
        if (raw.isEmpty()) {
            return DEFAULT_TERMS;
        }
        if (!DAYS.matcher(raw).matches()) {
            throw new BadRequestResponse("the terms must be a whole number of days, 0 or more");
        }
        return Integer.parseInt(raw);
    }

    /** The sheet's terms in days (14 for a sheet never loaded). */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : DEFAULT_TERMS;
            }
        }
    }

    /** The grades' own terms in days, by grade; a grade without its own is left out. */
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

    /** The terms in days for a grade: its own, else the sheet's; the sheet's when the grade is null. */
    static int termsFor(Connection c, String sheet, String grade) throws SQLException {
        Integer own = grade == null ? null : gradeTerms(c, sheet).get(grade);
        return own != null ? own : terms(c, sheet);
    }

    private static void update(Connection c, String sheet, String column, BigDecimal value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
            ps.setBigDecimal(1, value);
            ps.setString(2, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("no such sheet");
            }
        }
    }

    /** A user name's role on the sheet: clerk unless it was made a steward. */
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

    /** The sheet's cap: the most a person's due-total can be; null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal cap = rs.next() ? rs.getBigDecimal(1) : null;
                return cap == null ? null : cap.setScale(2);
            }
        }
    }

    /** A due-total in cents held to the cap (none when null). */
    static long capped(long dueCents, BigDecimal cap) {
        return cap == null ? dueCents : Math.min(dueCents, cap.movePointRight(2).longValueExact());
    }

    /** The sheet's floor: the least a claim's live due can be (1.00 for a sheet never loaded). */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT floor FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1).setScale(2) : DEFAULT_FLOOR;
            }
        }
    }

    private static Settings settings(Connection c, String sheet) throws SQLException {
        BigDecimal limit = clerkLimit(c, sheet);
        BigDecimal cap = cap(c, sheet);
        LocalDate policyDate = policyDate(c, sheet);
        LocalDate numberingFrom = periodNumberingFrom(c, sheet);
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
        return new Settings(limit == null ? null : limit.setScale(2).toPlainString(),
                floor(c, sheet).toPlainString(), terms(c, sheet),
                latePct(c, sheet).toPlainString(), roles,
                policyDate == null ? null : policyDate.toString(),
                numberingFrom == null ? null : numberingFrom.toString(), gradeTerms(c, sheet),
                cap == null ? null : cap.toPlainString());
    }
}
