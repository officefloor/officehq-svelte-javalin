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
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's settings: {@code clerk-limit}, two decimals or blank (no limit); {@code floor}, two
 * decimals (1.00 to start), the least a claim's live due can be; {@code terms}, whole days (14 to
 * start), added to a claim's date to give its due-by; {@code late-pct}, two decimals (0.00 to start),
 * the percent of an overdue claim's figure added for every full 30 days it is overdue;
 * {@code policy-date}, yyyy-mm-dd or blank (the sheet's today): a claim dated before it rounds its live
 * figures half up, one dated on or after it half to even (a correction by the claim it corrects' date);
 * {@code period-numbering-from}, yyyy-mm-dd or blank (off): while the sheet's today is on or after it, a
 * claim opened is numbered within its period ({@code <period>-<n>}, or {@code X-<n>} in no period);
 * {@code terms-<grade>}, whole days or blank (the sheet's terms), the terms of that grade's claims;
 * {@code cap}, two decimals or blank (no cap), the most a person's due-total can be.
 * A claim's due-by is fixed when it is created, from the terms of its person's grade on its date.
 */
public final class SettingController {

    public static final String CLERK_LIMIT = "clerk-limit";
    public static final String FLOOR = "floor";
    public static final String TERMS = "terms";
    public static final String LATE_PCT = "late-pct";
    public static final String POLICY_DATE = "policy-date";
    public static final String PERIOD_NUMBERING_FROM = "period-numbering-from";
    public static final String CAP = "cap";
    /** The key prefix of a grade's own terms: {@code terms-A}, {@code terms-B}, {@code terms-C}. */
    public static final String GRADE_TERMS = "terms-";
    private static final java.util.List<String> GRADES = java.util.List.of("A", "B", "C");
    private static final Pattern DAYS = Pattern.compile("\\d{1,4}");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?|\\.\\d{1,2}");
    private static final Pattern MONEY = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?|\\.\\d{1,2}");

    private SettingController() {
    }

    public record Setting(String key, String value) {
    }

    /** GET /api/sheets/{id}/settings — each setting's value ('' when blank), by key. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Map<String, String> out = new HashMap<>();
        try (Connection c = Database.dataSource().getConnection()) {
            BigDecimal limit = clerkLimit(c, sheet);
            out.put(CLERK_LIMIT, limit == null ? "" : limit.toPlainString());
            out.put(FLOOR, floor(c, sheet).toPlainString());
            out.put(TERMS, Integer.toString(terms(c, sheet)));
            Map<String, Integer> byGrade = gradeTerms(c, sheet);
            for (String g : GRADES) {
                Integer t = byGrade.get(g);
                out.put(GRADE_TERMS + g, t == null ? "" : t.toString());
            }
            out.put(LATE_PCT, latePct(c, sheet).toPlainString());
            LocalDate policy = policyDate(c, sheet);
            out.put(POLICY_DATE, policy == null ? "" : policy.toString());
            LocalDate numbering = periodNumberingFrom(c, sheet);
            out.put(PERIOD_NUMBERING_FROM, numbering == null ? "" : numbering.toString());
            BigDecimal cap = cap(c, sheet);
            out.put(CAP, cap == null ? "" : cap.toPlainString());
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/settings — sets one setting. */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        Setting body = ctx.bodyAsClass(Setting.class);
        String key = body == null || body.key() == null ? "" : body.key().trim();
        String raw = body == null || body.value() == null ? "" : body.value().trim();
        if (key.startsWith(GRADE_TERMS) && GRADES.contains(key.substring(GRADE_TERMS.length()))) {
            ctx.json(setGradeTerms(sheet, by, key, key.substring(GRADE_TERMS.length()), raw));
            return;
        }
        String column;
        Object stored;
        if (TERMS.equals(key)) {
            if (!DAYS.matcher(raw).matches()) {
                throw new BadRequestResponse("The terms must be a whole number of days, 0 or more");
            }
            column = "terms_days";
            stored = Integer.parseInt(raw);
        } else if (CLERK_LIMIT.equals(key)) {
            if (!raw.isEmpty() && !MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The clerk limit must be 0.00 or more, with up to two decimals, or blank");
            }
            column = "clerk_limit";
            stored = raw.isEmpty() ? null : new BigDecimal(raw).setScale(2);
        } else if (CAP.equals(key)) {
            if (!raw.isEmpty() && !MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The cap must be 0.00 or more, with up to two decimals, or blank");
            }
            column = "cap";
            stored = raw.isEmpty() ? null : new BigDecimal(raw).setScale(2);
        } else if (FLOOR.equals(key)) {
            if (!MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The floor must be 0.00 or more, with up to two decimals");
            }
            column = "floor_due";
            stored = new BigDecimal(raw).setScale(2);
        } else if (LATE_PCT.equals(key)) {
            if (!PCT.matcher(raw).matches()) {
                throw new BadRequestResponse("The late percent must be 0.00 or more, with up to two decimals");
            }
            column = "late_pct";
            stored = new BigDecimal(raw).setScale(2);
        } else if (POLICY_DATE.equals(key)) {
            LocalDate d = null;
            if (!raw.isEmpty()) {
                try {
                    d = LocalDate.parse(raw);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The policy date must be yyyy-mm-dd, or blank");
                }
            }
            column = "policy_date";
            stored = d;
        } else if (PERIOD_NUMBERING_FROM.equals(key)) {
            LocalDate d = null;
            if (!raw.isEmpty()) {
                try {
                    d = LocalDate.parse(raw);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The period numbering date must be yyyy-mm-dd, or blank");
                }
            }
            column = "period_numbering_from";
            stored = d;
        } else {
            throw new BadRequestResponse("No such setting");
        }
        String value = stored == null ? ""
                : stored instanceof BigDecimal d ? d.toPlainString() : stored.toString();
        Database.transaction(c -> {
            // The floor, the late percent and the cap move dues, so the change audits the figures it moved.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                ps.setObject(1, stored instanceof LocalDate d ? Date.valueOf(d) : stored);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + value);
            before.audit(c, by);
            return null;
        });
        ctx.json(new Setting(key, value));
    }

    /** Sets (or, blank, clears) a grade's own terms. Terms move no figures. */
    private static Setting setGradeTerms(String sheet, String by, String key, String grade, String raw)
            throws SQLException {
        if (!raw.isEmpty() && !DAYS.matcher(raw).matches()) {
            throw new BadRequestResponse("A grade's terms must be a whole number of days, 0 or more, or blank");
        }
        Integer days = raw.isEmpty() ? null : Integer.parseInt(raw);
        String value = days == null ? "" : days.toString();
        Database.transaction(c -> {
            terms(c, sheet); // 404 when there is no sheet
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM grade_terms WHERE sheet_id = ? AND grade = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.executeUpdate();
            }
            if (days != null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO grade_terms (sheet_id, grade, terms_days) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setInt(3, days);
                    ps.executeUpdate();
                }
            }
            Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + value);
            return null;
        });
        return new Setting(key, value);
    }

    /** Each grade's own terms, by grade; a grade without its own is absent. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet) throws SQLException {
        Map<String, Integer> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, terms_days FROM grade_terms WHERE sheet_id = ?")) {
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
     * The terms a new claim of the person dated {@code date} takes: those of the person's grade in
     * force on that date, or the sheet's when the grade has none of its own.
     */
    static int termsOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        String grade = PersonController.gradeOn(
                PersonController.grades(c, sheet).getOrDefault(personId, java.util.List.of()), date);
        Integer own = grade == null ? null : gradeTerms(c, sheet).get(grade);
        return own != null ? own : terms(c, sheet);
    }

    /** The sheet's floor, two decimals: the least a claim's live due can be. */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT floor_due FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getBigDecimal(1).setScale(2);
            }
        }
    }

    /** The sheet's terms: the days from a claim's date to its due-by. */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms_days FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getInt(1);
            }
        }
    }

    /** The sheet's late percent, two decimals: added per full 30 days a claim is overdue. */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_pct FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getBigDecimal(1).setScale(2);
            }
        }
    }

    /** The sheet's policy date; null when blank (the sheet's today). */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The date period numbering starts from; null when blank (off). */
    static LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's clerk limit, two decimals; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                BigDecimal v = rs.getBigDecimal(1);
                return v == null ? null : v.setScale(2);
            }
        }
    }

    /** The sheet's cap, two decimals: the most a person's due-total can be; null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                BigDecimal v = rs.getBigDecimal(1);
                return v == null ? null : v.setScale(2);
            }
        }
    }

    /** A due-total held to the cap: the cap when the sum is above it; the sum otherwise (or with no cap). */
    static BigDecimal capped(BigDecimal sum, BigDecimal cap) {
        return sum == null || cap == null || sum.compareTo(cap) <= 0 ? sum : cap;
    }
}
