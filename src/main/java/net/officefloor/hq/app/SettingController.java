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
import java.util.HashMap;
import java.util.List;
import java.util.TreeMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's settings: {@code clerk-limit}, two decimals or blank (no limit); {@code floor}, two
 * decimals (1.00 to start), the least a claim's live due can be; {@code terms}, whole days (14 to
 * start), added to a claim's date to give its due-by; {@code late-pct}, two decimals (0.00 to start),
 * the percent of an overdue claim's figure added for every full 30 days it is overdue, each 30-day
 * boundary (due-by plus 30, 60, 90 ... days) taking the percent in force on that boundary date;
 * {@code policy-date}, yyyy-mm-dd or blank (the sheet's today): a claim dated before it rounds its live
 * figures half up, one dated on or after it half to even (a correction by the claim it corrects' date);
 * {@code period-numbering-from}, yyyy-mm-dd or blank (off): while the sheet's today is on or after it, a
 * claim settled is numbered within its period ({@code <period>-<n>}, or {@code X-<n>} in no period);
 * {@code terms-<grade>}, whole days or blank (the sheet's terms), the terms of that grade's claims;
 * {@code cap}, two decimals or blank (no cap), the most a person's due-total can be;
 * {@code proof-threshold}, two decimals or blank (none): a claim whose due is above the one in force on
 * the claim's date cannot be settled or approved while it has no proof;
 * {@code proof-threshold-<grade>}, two decimals or blank (none: the sheet's proof threshold), the proof
 * threshold of a claim whose person's grade on its date is that grade, in force on the claim's date;
 * {@code clerk-limit-<grade>}, two decimals or blank (none: the sheet's clerk limit), dated, the clerk
 * limit of a claim whose person's grade on the sheet's today is that grade, in force on the sheet's today;
 * {@code rounding}, half-up or half-even or blank (none), dated: a claim whose date has one in force rounds
 * its live figures by it in place of the policy date's rule;
 * {@code note-threshold}, two decimals or blank (none): a claim whose due is above the one in force on
 * the claim's date cannot be opened with an empty note;
 * {@code review-threshold}, two decimals or blank (none), dated: a claim whose due is above the one in
 * force on the claim's date goes to REVIEW when opened, until a steward reviews it (to OPEN);
 * {@code entry-date}, yyyy-mm-dd or blank (off): while set, the default date of a new claim in place of
 * the sheet's today;
 * {@code grace-<grade>}, whole days or blank (none): a claim whose person's grade on its date has a grace
 * in force on that date is overdue only once its due-by plus the grace is before the sheet's today, and
 * its late charge's 30-day boundaries count from there (the due-by shown is unchanged);
 * {@code grace-days}, whole days or blank (off): when the sheet's today changes, every open period whose
 * to-date plus the grace days is before the new today is closed;
 * {@code pot}, two decimals or blank (none), not dated: shared out as cuts among a balanced pool's members;
 * {@code parent}, a sheet id or blank (none), not dated: the sheet whose rates (then its parent's, up to
 * three levels up) a grade takes on a date it has no rate of its own ({@link RateController.Chain});
 * {@code fiscal-start-month}, 1 to 12 (1 to start), not dated: the month a fiscal year starts in;
 * {@code alert-threshold}, two decimals or blank (off), not dated: a change that moves a person's
 * due-total from at or below it (or none) to above it writes an {@code ALERT} line ({@link Rollup});
 * {@code escalate-after}, whole days or blank (off), not dated: reminding a claim whose previous reminder
 * was at least that many days before the sheet's today escalates it ({@code ESCALATE}), once per claim;
 * {@code review-sla}, whole days or blank (none), not dated: a REVIEW claim whose review day (the sheet's
 * today when it went to REVIEW) plus the SLA is before the sheet's today is review-late;
 * {@code score-mid} and {@code score-high}, whole numbers or blank, not dated: while both are set, each
 * person shows a band (HIGH at or above the high one, MID at or above the mid one, else LOW);
 * {@code score-log}, on or blank (off), not dated: while on, changing the sheet's today writes a
 * {@code SCORE} line per person (list order) with their score as it stood on the day being left;
 * {@code proof-kinds}, a comma separated list of proof kinds (receipt, photo) or blank (none), not dated:
 * while set, a claim above its proof threshold needs a proof of each listed kind to be settled or approved.
 * A claim's due-by is fixed when it is created, from the terms in force on the day it is created (the
 * sheet's today then): its person's own, else those of the grade they had that day, else the sheet's.
 * <p>
 * The settings that carry a figure (the floor, the late percent, the terms and each grade's, the clerk
 * limit and the cap) are dated: a save records the value from a from-date (blank: the sheet's today),
 * kept in {@code setting_dated}. A claim takes the floor and late percent in force on its date, the terms in force on the day it is created;
 * the clerk limit is the one in force on the claim's date, and a person's cap the one in force on the
 * date of their latest claim that counts (the sheet's today when none does). The policy settings (the
 * rounding mode, the floor, the cap, the terms, the late percent and the clerk limit) are versioned
 * together: every change to one is a new policy version ({@code policy_version}). Before every from-date a key
 * has its starting value. The policy date, the period numbering date, the entry date and the grace days are not
 * dated.
 */
public final class SettingController {

    public static final String CLERK_LIMIT = "clerk-limit";
    public static final String FLOOR = "floor";
    public static final String TERMS = "terms";
    public static final String LATE_PCT = "late-pct";
    public static final String POLICY_DATE = "policy-date";
    public static final String PERIOD_NUMBERING_FROM = "period-numbering-from";
    public static final String CAP = "cap";
    /** The entry date: while set, the default date of a new claim in place of the sheet's today;
     *  blank (the start) means off. Not dated. */
    public static final String ENTRY_DATE = "entry-date";
    /** The grace days: whole days after a period's to-date before a today change closes it; blank
     *  (the start) means off. Not dated. */
    public static final String GRACE_DAYS = "grace-days";
    /** The pot: two decimals, shared out as cuts among each balanced pool's members; blank (the
     *  start) means none. Not dated. */
    public static final String POT = "pot";
    /** The alert threshold: two decimals; a person's due-total crossing above it is alerted; blank
     *  (the start) means off. Not dated. */
    public static final String ALERT_THRESHOLD = "alert-threshold";
    /** The escalation gap: whole days; a claim reminded at least that many days after its previous
     *  reminder is escalated, once ever; blank (the start) means off. Not dated. */
    public static final String ESCALATE_AFTER = "escalate-after";
    /** The review SLA: whole days; a REVIEW claim whose review day plus it is before the sheet's
     *  today is review-late; blank (the start) means none. Not dated. */
    public static final String REVIEW_SLA = "review-sla";
    /** The pending SLA: whole days; a PENDING claim whose pending day plus it is before the sheet's
     *  today is pending-late; blank (the start) means none. Not dated. */
    public static final String PENDING_SLA = "pending-sla";
    /** The score thresholds: whole numbers; while both are set each person shows a score band;
     *  blank (the start) means none. Not dated. */
    public static final String SCORE_MID = "score-mid";
    public static final String SCORE_HIGH = "score-high";
    /** The maximum of open claims per person: a whole number, 0 or more; opening a claim is refused
     *  while its person already has that many OPEN or PENDING claims; blank (the start) means none.
     *  Not dated. */
    public static final String MAX_OPEN = "max-open";
    /** The score log switch: "on", or blank (the start) for off. Not dated. */
    public static final String SCORE_LOG = "score-log";
    public static final String ON = "on";
    private static final Pattern WHOLE = Pattern.compile("-?\\d{1,6}");
    /** The parent sheet: its id, whose rates a grade takes when it has none in force on this sheet;
     *  blank (the start) means none. Not dated. */
    public static final String PARENT = "parent";
    /** The proof kinds: a comma separated list of the kinds a claim above its proof threshold needs
     *  a proof of each of before it is settled or approved; blank (the start) means none. Not dated. */
    public static final String PROOF_KINDS = "proof-kinds";
    /** A proof that is a receipt: the kind of a proof added with none chosen. */
    public static final String PROOF_RECEIPT = "receipt";
    /** A proof that is a photo. */
    public static final String PROOF_PHOTO = "photo";
    /** The kinds a proof may have. */
    public static final List<String> PROOF_KINDS_ALLOWED = List.of(PROOF_RECEIPT, PROOF_PHOTO);
    /** The default grade: one of the grades, given to a person added by the quick-add bar or by an
     *  import line with a blank grade; blank (the start) means A. Not dated. */
    public static final String DEFAULT_GRADE = "default-grade";
    /** The fiscal year start month: 1 to 12 (1 to start). Not dated. */
    public static final String FISCAL_START_MONTH = "fiscal-start-month";
    private static final Pattern MONTH = Pattern.compile("0?[1-9]|1[0-2]");
    /** The proof threshold: a claim whose due is above the one in force on its date needs a proof
     *  before it is settled or approved; blank (the start) means none. */
    public static final String PROOF_THRESHOLD = "proof-threshold";
    /** The key prefix of a grade's own proof threshold: {@code proof-threshold-A} ...; blank (the
     *  start) means the sheet's proof threshold applies. Dated. */
    public static final String GRADE_PROOF_THRESHOLD = "proof-threshold-";
    /** The key prefix of a grade's own clerk limit: {@code clerk-limit-A} ...; blank (the start)
     *  means the sheet's clerk limit applies. Dated. */
    public static final String GRADE_CLERK_LIMIT = "clerk-limit-";
    /** The note threshold: a claim whose due is above the one in force on its date cannot be opened
     *  with an empty note; blank (the start) means none. */
    public static final String NOTE_THRESHOLD = "note-threshold";
    /** The review threshold: a claim whose due is above the one in force on its date goes to REVIEW
     *  when opened; blank (the start) means none. Dated. */
    public static final String REVIEW_THRESHOLD = "review-threshold";
    /** The rounding mode: {@code half-up} or {@code half-even}; a claim whose date has one in force
     *  rounds every live figure by it, else by the policy date. Blank (the start) means none. Dated. */
    public static final String ROUNDING = "rounding";
    public static final String HALF_UP = "half-up";
    public static final String HALF_EVEN = "half-even";
    /** The key prefix of a grade's own terms: {@code terms-A}, {@code terms-B}, {@code terms-C}. */
    public static final String GRADE_TERMS = "terms-";
    /** The key prefix of a grade's grace days: {@code grace-A}, {@code grace-B}, {@code grace-C}. */
    public static final String GRADE_GRACE = "grace-";
    /** The key prefix of the permission matrix: {@code perm-<action>}, the roles that may take the
     *  action (comma separated), blank for the standing rule; not dated. */
    public static final String PERM = "perm-";
    private static final Pattern DAYS = Pattern.compile("\\d{1,4}");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?|\\.\\d{1,2}");
    private static final Pattern MONEY = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?|\\.\\d{1,2}");

    private SettingController() {
    }

    /** A setting as saved: its key, its value ('' when blank) and its from-date (null: undated). */
    public record Setting(String key, String value, String from) {
    }

    /** A dated setting's record: its value ('' when blank), in force from {@code from}. */
    public record Dated(String from, String value) {
    }

    /** A policy version: its number (from 1, in the order made), the setting whose change made it
     *  its from-date (null: none, in force on every date) and the value the change set. */
    public record PolicyVersion(int number, String key, String from, String value) {
    }

    /** What the settings panel loads: the values in force on the sheet's today, the starting values
     *  of the dated keys, each dated key's records, oldest first, and the policy versions, in order. */
    public record Listing(Map<String, String> values, Map<String, String> starting, Map<String, List<Dated>> dated,
            List<PolicyVersion> versions) {
    }

    /** The policy settings, versioned together: every change to one of them is a new policy version. */
    static final List<String> POLICY_KEYS = List.of(ROUNDING, FLOOR, CAP, TERMS, LATE_PCT, CLERK_LIMIT);

    /** The sheet's policy versions, in the order made. */
    static List<PolicyVersion> policyVersions(Connection c, String sheet) throws SQLException {
        List<PolicyVersion> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version_no, setting_key, from_date, setting_value FROM policy_version WHERE sheet_id = ? ORDER BY version_no")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    out.add(new PolicyVersion(rs.getInt(1), rs.getString(2), from == null ? null : from.toLocalDate().toString(),
                            rs.getString(4)));
                }
            }
        }
        return out;
    }

    /** Records a change to a policy setting as the sheet's next policy version. */
    private static void addPolicyVersion(Connection c, String sheet, String key, LocalDate from, String value)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO policy_version (sheet_id, version_no, setting_key, from_date, setting_value)"
                        + " SELECT ?, COALESCE(MAX(version_no), 0) + 1, ?, ?, ? FROM policy_version WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setObject(3, from == null ? null : Date.valueOf(from));
            ps.setString(4, value);
            ps.setString(5, sheet);
            ps.executeUpdate();
        }
    }

    /** Whether a key's value is dated: every setting that carries a figure. */
    static boolean isDated(String key) {
        return FLOOR.equals(key) || LATE_PCT.equals(key) || TERMS.equals(key) || CLERK_LIMIT.equals(key)
                || CAP.equals(key) || PROOF_THRESHOLD.equals(key) || NOTE_THRESHOLD.equals(key) || REVIEW_THRESHOLD.equals(key) || ROUNDING.equals(key) || (key.startsWith(GRADE_TERMS) && GradeController.isCode(key.substring(GRADE_TERMS.length())))
                || (key.startsWith(GRADE_GRACE) && GradeController.isCode(key.substring(GRADE_GRACE.length())))
                || (key.startsWith(GRADE_PROOF_THRESHOLD) && GradeController.isCode(key.substring(GRADE_PROOF_THRESHOLD.length())))
                || (key.startsWith(GRADE_CLERK_LIMIT) && GradeController.isCode(key.substring(GRADE_CLERK_LIMIT.length())));
    }

    /**
     * A sheet's dated settings: each key's starting value (in force before every from-date; absent
     * or '' for none) and its records by from-date.
     */
    static final class Values {
        private final Map<String, String> starting;
        private final Map<String, TreeMap<LocalDate, String>> dated;

        private Values(Map<String, String> starting, Map<String, TreeMap<LocalDate, String>> dated) {
            this.starting = starting;
            this.dated = dated;
        }

        /** The key's value in force on {@code date}: the latest from-date on or before it, else the
         *  starting value; null when blank. */
        String on(String key, LocalDate date) {
            TreeMap<LocalDate, String> records = dated.get(key);
            Map.Entry<LocalDate, String> e = records == null ? null : records.floorEntry(date);
            String v = e != null ? e.getValue() : starting.get(key);
            return v == null || v.isEmpty() ? null : v;
        }

        BigDecimal money(String key, LocalDate date) {
            String v = on(key, date);
            return v == null ? null : new BigDecimal(v).setScale(2);
        }

        /** The floor in force on {@code date}. */
        BigDecimal floor(LocalDate date) {
            return money(FLOOR, date);
        }

        /** The proof threshold of a claim dated {@code date} of a person of {@code grade}: the grade's
         *  own in force then when one is set, else the sheet's in force then; null when there is none. */
        BigDecimal proofThreshold(String grade, LocalDate date) {
            BigDecimal own = grade == null ? null : money(GRADE_PROOF_THRESHOLD + grade, date);
            return own != null ? own : money(PROOF_THRESHOLD, date);
        }

        /** The note threshold in force on {@code date}; null when there is none. */
        BigDecimal noteThreshold(LocalDate date) {
            return money(NOTE_THRESHOLD, date);
        }

        /** The review threshold in force on {@code date}; null when there is none. */
        BigDecimal reviewThreshold(LocalDate date) {
            return money(REVIEW_THRESHOLD, date);
        }

        /** The rounding mode in force on {@code date}; null when there is none. */
        java.math.RoundingMode rounding(LocalDate date) {
            String v = on(ROUNDING, date);
            return v == null ? null : HALF_UP.equals(v) ? java.math.RoundingMode.HALF_UP : java.math.RoundingMode.HALF_EVEN;
        }

        /** The late percent in force on {@code date}. */
        BigDecimal latePct(LocalDate date) {
            return money(LATE_PCT, date);
        }

        /** The terms of a claim dated {@code date} of a person of {@code grade}: the grade's own in
         *  force then, or the sheet's in force then. */
        int terms(String grade, LocalDate date) {
            String own = grade == null ? null : on(GRADE_TERMS + grade, date);
            return Integer.parseInt(own != null ? own : on(TERMS, date));
        }

        /** The grace days of {@code grade} in force on {@code date}; null when there are none. */
        Integer grace(String grade, LocalDate date) {
            String v = grade == null ? null : on(GRADE_GRACE + grade, date);
            return v == null ? null : Integer.valueOf(v);
        }
    }

    /** Loads a sheet's dated settings (404 when there is no sheet). */
    static Values values(Connection c, String sheet) throws SQLException {
        Map<String, String> starting = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT floor_due, late_pct, terms_days, clerk_limit, cap FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                starting.put(FLOOR, rs.getBigDecimal(1).setScale(2).toPlainString());
                starting.put(LATE_PCT, rs.getBigDecimal(2).setScale(2).toPlainString());
                starting.put(TERMS, Integer.toString(rs.getInt(3)));
                BigDecimal limit = rs.getBigDecimal(4);
                starting.put(CLERK_LIMIT, limit == null ? "" : limit.setScale(2).toPlainString());
                BigDecimal cap = rs.getBigDecimal(5);
                starting.put(CAP, cap == null ? "" : cap.setScale(2).toPlainString());
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, terms_days FROM grade_terms WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    starting.put(GRADE_TERMS + rs.getString(1), Integer.toString(rs.getInt(2)));
                }
            }
        }
        Map<String, TreeMap<LocalDate, String>> dated = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting_value FROM setting_dated WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dated.computeIfAbsent(rs.getString(1), k -> new TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getString(3));
                }
            }
        }
        return new Values(starting, dated);
    }

    /** GET /api/sheets/{id}/settings — each setting's value in force on the sheet's today ('' when
     *  blank), by key, with the dated keys' starting values and records. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Map<String, String> out = new HashMap<>();
        Map<String, List<Dated>> history = new HashMap<>();
        Values values;
        List<String> grades;
        List<PolicyVersion> versions;
        try (Connection c = Database.dataSource().getConnection()) {
            values = values(c, sheet);
            versions = policyVersions(c, sheet);
            grades = GradeController.grades(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            for (String key : datedKeys(grades)) {
                String v = values.on(key, today);
                out.put(key, v == null ? "" : v);
                List<Dated> list = new ArrayList<>();
                TreeMap<LocalDate, String> records = values.dated.get(key);
                if (records != null) {
                    records.forEach((d, v2) -> list.add(new Dated(d.toString(), v2)));
                }
                history.put(key, list);
            }
            LocalDate policy = policyDate(c, sheet);
            out.put(POLICY_DATE, policy == null ? "" : policy.toString());
            LocalDate numbering = periodNumberingFrom(c, sheet);
            out.put(PERIOD_NUMBERING_FROM, numbering == null ? "" : numbering.toString());
            LocalDate entry = entryDate(c, sheet);
            out.put(ENTRY_DATE, entry == null ? "" : entry.toString());
            Integer grace = graceDays(c, sheet);
            out.put(GRACE_DAYS, grace == null ? "" : grace.toString());
            BigDecimal pot = pot(c, sheet);
            out.put(POT, pot == null ? "" : pot.toPlainString());
            BigDecimal alert = alertThreshold(c, sheet);
            out.put(ALERT_THRESHOLD, alert == null ? "" : alert.toPlainString());
            Integer escalate = escalateAfter(c, sheet);
            out.put(ESCALATE_AFTER, escalate == null ? "" : escalate.toString());
            Integer sla = reviewSla(c, sheet);
            out.put(REVIEW_SLA, sla == null ? "" : sla.toString());
            Integer pendingSla = intColumn(c, sheet, "pending_sla");
            out.put(PENDING_SLA, pendingSla == null ? "" : pendingSla.toString());
            Integer scoreMid = intColumn(c, sheet, "score_mid");
            out.put(SCORE_MID, scoreMid == null ? "" : scoreMid.toString());
            Integer scoreHigh = intColumn(c, sheet, "score_high");
            out.put(SCORE_HIGH, scoreHigh == null ? "" : scoreHigh.toString());
            out.put(SCORE_LOG, scoreLog(c, sheet) ? ON : "");
            Integer maxOpen = maxOpen(c, sheet);
            out.put(MAX_OPEN, maxOpen == null ? "" : maxOpen.toString());
            String parent = RateController.parent(c, sheet);
            out.put(PARENT, parent == null ? "" : parent);
            out.put(FISCAL_START_MONTH, Integer.toString(fiscalStartMonth(c, sheet)));
            out.put(PROOF_KINDS, String.join(",", proofKinds(c, sheet)));
            String defaultGrade = defaultGradeSet(c, sheet);
            out.put(DEFAULT_GRADE, defaultGrade == null ? "" : defaultGrade);
            for (String action : RoleController.STANDING.keySet()) {
                out.put(PERM + action, RoleController.permission(c, sheet, action));
            }
        }
        Map<String, String> starting = new HashMap<>();
        for (String key : datedKeys(grades)) {
            String v = values.starting.get(key);
            starting.put(key, v == null ? "" : v);
        }
        ctx.json(new Listing(out, starting, history, versions));
    }

    /** The grade a per-grade key is for, or null when the key is not one. */
    private static String gradeOfKey(String key) {
        for (String prefix : List.of(GRADE_TERMS, GRADE_GRACE, GRADE_PROOF_THRESHOLD, GRADE_CLERK_LIMIT)) {
            if (key.startsWith(prefix) && GradeController.isCode(key.substring(prefix.length()))) {
                return key.substring(prefix.length());
            }
        }
        return null;
    }

    private static List<String> datedKeys(List<String> grades) {
        List<String> keys = new ArrayList<>(List.of(CLERK_LIMIT, FLOOR, TERMS, LATE_PCT, CAP, PROOF_THRESHOLD, NOTE_THRESHOLD, REVIEW_THRESHOLD, ROUNDING));
        for (String g : grades) {
            keys.add(GRADE_TERMS + g);
            keys.add(GRADE_GRACE + g);
            keys.add(GRADE_PROOF_THRESHOLD + g);
            keys.add(GRADE_CLERK_LIMIT + g);
        }
        return keys;
    }

    /** POST /api/sheets/{id}/settings — sets one setting; a dated one from its from-date (blank: the
     *  sheet's today), replacing the value recorded for that from-date. */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        Setting body = ctx.bodyAsClass(Setting.class);
        String key = body == null || body.key() == null ? "" : body.key().trim();
        String raw = body == null || body.value() == null ? "" : body.value().trim();
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        if (isDated(key)) {
            ctx.json(setDated(sheet, by, key, raw, rawFrom));
            return;
        }
        if (key.startsWith(PERM) && RoleController.STANDING.containsKey(key.substring(PERM.length()))) {
            String roles = RoleController.normalizeRoles(raw);
            Database.transaction(c -> {
                SheetController.today(c, sheet); // 404 when the sheet does not exist
                RoleController.setPermission(c, sheet, key.substring(PERM.length()), roles);
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + roles);
                return null;
            });
            ctx.json(new Setting(key, roles, null));
            return;
        }
        if (GRACE_DAYS.equals(key) || ESCALATE_AFTER.equals(key) || REVIEW_SLA.equals(key) || PENDING_SLA.equals(key)) {
            if (!raw.isEmpty() && !DAYS.matcher(raw).matches()) {
                throw new BadRequestResponse(GRACE_DAYS.equals(key)
                        ? "The grace days must be a whole number of days, 0 or more, or blank"
                        : ESCALATE_AFTER.equals(key)
                        ? "The escalation gap must be a whole number of days, 0 or more, or blank"
                        : PENDING_SLA.equals(key)
                        ? "The pending SLA must be a whole number of days, 0 or more, or blank"
                        : "The review SLA must be a whole number of days, 0 or more, or blank");
            }
            String column = GRACE_DAYS.equals(key) ? "grace_days" : ESCALATE_AFTER.equals(key) ? "escalate_after"
                    : PENDING_SLA.equals(key) ? "pending_sla" : "review_sla";
            Integer days = raw.isEmpty() ? null : Integer.parseInt(raw);
            String shown = days == null ? "" : days.toString();
            Database.transaction(c -> {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                    ps.setObject(1, days);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown);
                return null;
            });
            ctx.json(new Setting(key, shown, null));
            return;
        }
        if (MAX_OPEN.equals(key)) {
            if (!raw.isEmpty() && !DAYS.matcher(raw).matches()) {
                throw new BadRequestResponse("The maximum of open claims must be a whole number, 0 or more, or blank");
            }
            Integer max = raw.isEmpty() ? null : Integer.parseInt(raw);
            String shown = max == null ? "" : max.toString();
            Database.transaction(c -> {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET max_open = ? WHERE id = ?")) {
                    ps.setObject(1, max);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown);
                return null;
            });
            ctx.json(new Setting(key, shown, null));
            return;
        }
        if (SCORE_LOG.equals(key)) {
            if (!raw.isEmpty() && !ON.equals(raw)) {
                throw new BadRequestResponse("The score log must be on, or blank");
            }
            boolean on = ON.equals(raw);
            Database.transaction(c -> {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                    ps.setBoolean(1, on);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + raw);
                return null;
            });
            ctx.json(new Setting(key, raw, null));
            return;
        }
        if (SCORE_MID.equals(key) || SCORE_HIGH.equals(key)) {
            if (!raw.isEmpty() && !WHOLE.matcher(raw).matches()) {
                throw new BadRequestResponse(SCORE_MID.equals(key)
                        ? "The mid score threshold must be a whole number, or blank"
                        : "The high score threshold must be a whole number, or blank");
            }
            String column = SCORE_MID.equals(key) ? "score_mid" : "score_high";
            Integer score = raw.isEmpty() ? null : Integer.parseInt(raw);
            String shown = score == null ? "" : score.toString();
            Database.transaction(c -> {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                    ps.setObject(1, score);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown);
                return null;
            });
            ctx.json(new Setting(key, shown, null));
            return;
        }
        if (POT.equals(key)) {
            if (!raw.isEmpty() && !MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The pot must be 0.00 or more, with up to two decimals, or blank");
            }
            BigDecimal pot = raw.isEmpty() ? null : new BigDecimal(raw).setScale(2);
            String shown = pot == null ? "" : pot.toPlainString();
            Database.transaction(c -> {
                // The cuts count against the cap, so the pot moves dues: the change audits the figures it moved.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, pot);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown);
                before.audit(c, by);
                return null;
            });
            ctx.json(new Setting(key, shown, null));
            return;
        }
        if (ALERT_THRESHOLD.equals(key)) {
            if (!raw.isEmpty() && !MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The alert threshold must be 0.00 or more, with up to two decimals, or blank");
            }
            BigDecimal threshold = raw.isEmpty() ? null : new BigDecimal(raw).setScale(2);
            String shown = threshold == null ? "" : threshold.toPlainString();
            Database.transaction(c -> {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, threshold);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown);
                return null;
            });
            ctx.json(new Setting(key, shown, null));
            return;
        }
        if (DEFAULT_GRADE.equals(key)) {
            if (!raw.isEmpty() && !GradeController.isCode(raw)) {
                throw new BadRequestResponse("The default grade must be one of the sheet's grades, or blank");
            }
            Database.transaction(c -> {
                if (!raw.isEmpty()) {
                    GradeController.requireGrade(c, sheet, raw);
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                    ps.setString(1, raw.isEmpty() ? null : raw);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + raw);
                return null;
            });
            ctx.json(new Setting(key, raw, null));
            return;
        }
        if (PROOF_KINDS.equals(key)) {
            List<String> kinds = new ArrayList<>();
            if (!raw.isEmpty()) {
                for (String part : raw.split(",", -1)) {
                    String kind = part.trim();
                    if (!PROOF_KINDS_ALLOWED.contains(kind)) {
                        throw new BadRequestResponse("The proof kinds must be a comma separated list of receipt and photo, or blank");
                    }
                    if (!kinds.contains(kind)) {
                        kinds.add(kind);
                    }
                }
            }
            String shown = String.join(",", kinds);
            Database.transaction(c -> {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                    ps.setString(1, shown.isEmpty() ? null : shown);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown);
                return null;
            });
            ctx.json(new Setting(key, shown, null));
            return;
        }
        if (FISCAL_START_MONTH.equals(key)) {
            if (!MONTH.matcher(raw).matches()) {
                throw new BadRequestResponse("The fiscal year start month must be a month number, 1 to 12");
            }
            int month = Integer.parseInt(raw);
            String shown = Integer.toString(month);
            Database.transaction(c -> {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                    ps.setInt(1, month);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown);
                return null;
            });
            ctx.json(new Setting(key, shown, null));
            return;
        }
        if (PARENT.equals(key)) {
            Database.transaction(c -> {
                // The parent moves the rates a grade takes, so the change audits the figures it moved.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                if (!raw.isEmpty()) {
                    if (raw.equals(sheet)) {
                        throw new BadRequestResponse("A sheet cannot be its own parent");
                    }
                    if (!exists(c, raw)) {
                        throw new BadRequestResponse("The parent must be a sheet that exists");
                    }
                    if (RateController.ancestors(c, raw, Integer.MAX_VALUE).contains(sheet)) {
                        throw new BadRequestResponse("The parent cannot be a sheet that has this sheet as an ancestor");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET parent_id = ? WHERE id = ?")) {
                    ps.setString(1, raw.isEmpty() ? null : raw);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + raw);
                before.audit(c, by);
                return null;
            });
            ctx.json(new Setting(key, raw, null));
            return;
        }
        String column;
        LocalDate stored;
        if (POLICY_DATE.equals(key)) {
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
        } else if (ENTRY_DATE.equals(key)) {
            LocalDate d = null;
            if (!raw.isEmpty()) {
                try {
                    d = LocalDate.parse(raw);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The entry date must be yyyy-mm-dd, or blank");
                }
            }
            column = "entry_date";
            stored = d;
        } else {
            throw new BadRequestResponse("No such setting");
        }
        String value = stored == null ? "" : stored.toString();
        Database.transaction(c -> {
            // The policy date moves rounding, so the change audits the figures it moved.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                ps.setObject(1, stored == null ? null : Date.valueOf(stored));
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + value);
            before.audit(c, by);
            return null;
        });
        ctx.json(new Setting(key, value, null));
    }

    /** Records a dated setting's value from a from-date (blank: the sheet's today). */
    private static Setting setDated(String sheet, String by, String key, String raw, String rawFrom)
            throws SQLException {
        String value;
        if (TERMS.equals(key)) {
            if (!DAYS.matcher(raw).matches()) {
                throw new BadRequestResponse("The terms must be a whole number of days, 0 or more");
            }
            value = Integer.toString(Integer.parseInt(raw));
        } else if (key.startsWith(GRADE_TERMS)) {
            if (!raw.isEmpty() && !DAYS.matcher(raw).matches()) {
                throw new BadRequestResponse("A grade's terms must be a whole number of days, 0 or more, or blank");
            }
            value = raw.isEmpty() ? "" : Integer.toString(Integer.parseInt(raw));
        } else if (key.startsWith(GRADE_GRACE)) {
            if (!raw.isEmpty() && !DAYS.matcher(raw).matches()) {
                throw new BadRequestResponse("A grade's grace days must be a whole number of days, 0 or more, or blank");
            }
            value = raw.isEmpty() ? "" : Integer.toString(Integer.parseInt(raw));
        } else if (CLERK_LIMIT.equals(key) || CAP.equals(key) || PROOF_THRESHOLD.equals(key)
                || NOTE_THRESHOLD.equals(key) || REVIEW_THRESHOLD.equals(key) || key.startsWith(GRADE_PROOF_THRESHOLD)
                || key.startsWith(GRADE_CLERK_LIMIT)) {
            if (!raw.isEmpty() && !MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The " + (CAP.equals(key) ? "cap"
                        : PROOF_THRESHOLD.equals(key) ? "proof threshold"
                        : key.startsWith(GRADE_PROOF_THRESHOLD) ? "grade's proof threshold"
                        : key.startsWith(GRADE_CLERK_LIMIT) ? "grade's clerk limit"
                        : NOTE_THRESHOLD.equals(key) ? "note threshold"
                        : REVIEW_THRESHOLD.equals(key) ? "review threshold" : "clerk limit")
                        + " must be 0.00 or more, with up to two decimals, or blank");
            }
            value = raw.isEmpty() ? "" : new BigDecimal(raw).setScale(2).toPlainString();
        } else if (ROUNDING.equals(key)) {
            if (!raw.isEmpty() && !HALF_UP.equals(raw) && !HALF_EVEN.equals(raw)) {
                throw new BadRequestResponse("The rounding mode must be half-up or half-even, or blank");
            }
            value = raw;
        } else if (FLOOR.equals(key)) {
            if (!MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The floor must be 0.00 or more, with up to two decimals");
            }
            value = new BigDecimal(raw).setScale(2).toPlainString();
        } else {
            if (!PCT.matcher(raw).matches()) {
                throw new BadRequestResponse("The late percent must be 0.00 or more, with up to two decimals");
            }
            value = new BigDecimal(raw).setScale(2).toPlainString();
        }
        LocalDate given = null;
        if (!rawFrom.isEmpty()) {
            try {
                given = LocalDate.parse(rawFrom);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be yyyy-mm-dd, or blank");
            }
        }
        LocalDate fromGiven = given;
        LocalDate from = Database.transaction(c -> {
            // The floor, the late percent and the cap move dues, so the change audits the figures it moved.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            String keyGrade = gradeOfKey(key);
            if (keyGrade != null) {
                GradeController.requireGrade(c, sheet, keyGrade);
            }
            LocalDate f = fromGiven != null ? fromGiven : SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO setting_dated (sheet_id, setting_key, from_date, setting_value) KEY (sheet_id, setting_key, from_date)"
                            + " VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, key);
                ps.setDate(3, Date.valueOf(f));
                ps.setString(4, value);
                ps.executeUpdate();
            }
            if (POLICY_KEYS.contains(key)) {
                addPolicyVersion(c, sheet, key, f, value);
            }
            if (fromGiven != null) {
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + value, "from=" + fromGiven);
            } else {
                Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + value);
            }
            before.audit(c, by);
            return f;
        });
        return new Setting(key, value, from.toString());
    }

    /**
     * The terms a new claim of the person dated {@code date} takes: the person's own terms in force on
     * that date (the latest from-date on or before it) when they have any; else those of the person's grade in force on that date, or the sheet's in force on that
     * date when the grade has none of its own.
     */
    public static int termsOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return termsOn(c, sheet, personId, date, true);
    }

    /**
     * As {@link #termsOn(Connection, String, long, LocalDate)}, but from before a person's own terms
     * were dated: their terms from the beginning of time only. For the migrations that ran then.
     */
    public static int termsOnUndated(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return termsOn(c, sheet, personId, date, false);
    }

    private static int termsOn(Connection c, String sheet, long personId, LocalDate date, boolean dated)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms_days FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Integer own = rs.getObject(1, Integer.class);
                    if (dated) {
                        own = PersonController.termsOn(own,
                                PersonController.datedTerms(c, sheet).getOrDefault(personId, java.util.List.of()), date);
                    }
                    if (own != null) {
                        return own;
                    }
                }
            }
        }
        String grade = PersonController.gradeOn(
                PersonController.grades(c, sheet).getOrDefault(personId, java.util.List.of()), date);
        return values(c, sheet).terms(grade, date);
    }

    /** The sheet's floor in force on {@code date}, two decimals: the least a claim's live due can be. */
    static BigDecimal floor(Connection c, String sheet, LocalDate date) throws SQLException {
        return values(c, sheet).floor(date);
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

    /** The sheet's entry date; null when blank (off). */
    static LocalDate entryDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT entry_date FROM sheet WHERE id = ?")) {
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

    /** The default date of a new claim: the entry date while it is set, else the sheet's today. */
    static LocalDate entryDefault(Connection c, String sheet) throws SQLException {
        LocalDate entry = entryDate(c, sheet);
        return entry != null ? entry : SheetController.today(c, sheet);
    }

    /** The sheet's grace days; null when blank (off). */
    static Integer graceDays(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT grace_days FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                int d = rs.getInt(1);
                return rs.wasNull() ? null : d;
            }
        }
    }

    /** The sheet's fiscal year start month, 1 to 12. */
    static int fiscalStartMonth(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT fiscal_start_month FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getInt(1);
            }
        }
    }

    /** Whether the sheet exists: it has been loaded. */
    static boolean exists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's default grade as set; null when blank. */
    private static String defaultGradeSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                String v = rs.getString(1);
                return v == null || v.isEmpty() ? null : v;
            }
        }
    }

    /** The grade a new person takes when none is given: the sheet's default grade, A when blank or retired. */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String v = defaultGradeSet(c, sheet);
        // A retired default grade falls back to A.
        return v == null || GradeController.retired(c, sheet).contains(v) ? "A" : v;
    }

    /** The sheet's proof kinds, in the order they were listed; empty when blank (none). */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_kinds FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                String v = rs.getString(1);
                return v == null || v.isEmpty() ? List.of() : List.of(v.split(","));
            }
        }
    }

    /** The sheet's pot, two decimals; null when blank (none). */
    static BigDecimal pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                BigDecimal pot = rs.getBigDecimal(1);
                return pot == null ? null : pot.setScale(2);
            }
        }
    }

    /** Whether the sheet's score log is on. */
    static boolean scoreLog(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT score_log FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getBoolean(1);
            }
        }
    }

    /** One of the sheet's whole-number columns (a score threshold); null when blank. */
    private static Integer intColumn(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** The sheet's maximum of open claims per person; null when blank (none). */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        return intColumn(c, sheet, "max_open");
    }

    /** The sheet's review SLA in days; null when blank (none). */
    static Integer reviewSla(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT review_sla FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                int d = rs.getInt(1);
                return rs.wasNull() ? null : d;
            }
        }
    }

    /** The sheet's escalation gap in days; null when blank (off). */
    static Integer escalateAfter(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT escalate_after FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                int d = rs.getInt(1);
                return rs.wasNull() ? null : d;
            }
        }
    }

    /** The sheet's alert threshold, two decimals; null when blank (off). */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                BigDecimal threshold = rs.getBigDecimal(1);
                return threshold == null ? null : threshold.setScale(2);
            }
        }
    }

    /** The clerk limit of a claim dated {@code date} whose person has {@code grade} on the sheet's
     *  today: the grade's own in force on the claim's date when one is set, else the sheet's in force
     *  then; two decimals, null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        Values v = values(c, sheet);
        BigDecimal own = grade == null ? null : v.money(GRADE_CLERK_LIMIT + grade, date);
        return own != null ? own : v.money(CLERK_LIMIT, date);
    }

    /** The sheet's cap in force on {@code date}, two decimals: the most a person's due-total can be;
     *  null when there is none. A person's cap is the one in force on the date of their latest claim
     *  that counts (the sheet's today when none does). */
    static BigDecimal cap(Connection c, String sheet, LocalDate date) throws SQLException {
        return values(c, sheet).money(CAP, date);
    }

    /** A due-total held to the cap: the cap when the sum is above it; the sum otherwise (or with no cap). */
    static BigDecimal capped(BigDecimal sum, BigDecimal cap) {
        return sum == null || cap == null || sum.compareTo(cap) <= 0 ? sum : cap;
    }

    /** The cap a person's due-total is held to: the sheet's cap less their cut total, not below 0.00
     *  (the cap covers the due-total plus the cut total); null when there is no cap. */
    static BigDecimal capLessCut(BigDecimal cap, BigDecimal cut) {
        if (cap == null) {
            return null;
        }
        BigDecimal left = cut == null ? cap : cap.subtract(cut);
        return left.signum() < 0 ? BigDecimal.ZERO.setScale(2) : left.setScale(2);
    }
}
