package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The sheet's settings, by key; each value may be blank. clerk-limit: the highest due a clerk may
 * settle, an amount 0.00 or more with up to two decimals (kept with two); blank means no limit.
 * floor: the least a claim's live due can be, an amount with up to two decimals (kept with two); it
 * starts at 1.00 and cannot be blank. Changing it moves the live figures, so it records the rollup.
 * terms: the number of business days after a claim's date it is due by, a whole number 0 or more; it starts
 * at 14 and cannot be blank. terms-A, terms-B, terms-C: the terms of a grade, a whole number 0 or more,
 * or blank for the sheet's terms. A claim's due-by is fixed when it is created: the terms-th business
 * day (not a Saturday, Sunday or holiday on the sheet) after its date, by the terms in force on the
 * day it was created (the sheet's today then): the person's own, else their grade's, else the sheet's; later changes to the terms or the claim's date do
 * not move it. An OPEN claim whose due-by (plus its grade's grace, see grace-A/B/C) is before the sheet's today is overdue.
 * late-pct: a percent with up to two decimals (kept with two); it starts at 0.00 and cannot be blank.
 * An overdue claim's due gains, for every full 30 days it is overdue, the late percent in force on that
 * boundary date (its due-by plus 30, 60, 90 ... days) of its figure plus the charges of the boundaries
 * before it (compounding), each rounded like the claim; a boundary whose percent is 0.00 adds nothing. The floor applies first: a claim's live due is its rate
 * figure raised to the floor in force on its date, plus the late charge worked out on that floored
 * figure; a statement binds that figure as shown. A correction has neither. A settled claim keeps the figure frozen when settled.
 * policy-date: a date yyyy-mm-dd, or blank for the sheet's today. A claim dated before the policy
 * date rounds half up; one dated on or after it rounds half to even (every rounding of its live
 * figures: the rate step and the late charge). A correction rounds by the date of the claim it
 * corrects.
 * rounding (dated): half-up or half-even; blank means none. A claim whose round date (as for the
 * policy date) has a rounding mode in force on it rounds every live figure by that mode; one with
 * none in force rounds by the policy date. Changing it moves the figures, so it records the rollup.
 * entry-date (not dated): a date yyyy-mm-dd, or blank for off. While it is set, it is the date a new
 * claim takes when its date is blank, wherever the sheet's today would be taken: the claim form, the
 * quick-add bar, a pasted line with a blank date and a correction (see ClaimController.valid).
 * period-numbering-from: a date yyyy-mm-dd, or blank for off. While it is a date and the sheet's today
 * is on or after it, a claim opened is numbered within its period (see ClaimController).
 * cap: the most a person's due-total can be, an amount 0.00 or more with up to two decimals (kept with
 * two); blank means no cap. It covers a person's due-total plus their cut total: the due-total is held
 * to the cap less the cut total (not below 0.00; n/a is not capped), and every sum of due-totals adds
 * the capped figure; the excess is how far the due-total plus the cut total is above the cap. Changing it moves the figures, so it records the rollup.
 * <p>
 * The settings that carry a figure (clerk-limit, floor, terms, terms-A/B/C, late-pct, cap) are dated:
 * a save records its value from a from-date (blank: the sheet's today), keeping the values already
 * recorded (one with the same from-date is replaced). The value in force on a date is the one with the
 * latest from-date on or before it; before every from-date the key has its starting value (floor 1.00,
 * late-pct 0.00, terms 14; the others none). A claim's floor is the one in force on the claim's date; the
 * terms that fix its due-by those in force on the day it was created (the sheet's today then); its clerk limit
 * the one in force on the claim's date; a person's cap the one in force on the date of their latest claim
 * that counts (the sheet's today with none). policy-date and period-numbering-from are not dated.
 * <p>
 * The policy settings (rounding, floor, cap, terms, late-pct, clerk-limit) are versioned together:
 * every save of one of them is a new policy version, numbered from 1 in the order made (see
 * {@link #POLICY}). The screen shows the current version number (how many there are), and each
 * claim the version in force on its date: the number of versions whose from-date is on or before
 * it (a version with no from-date counts always).
 * grace-days (not dated): a whole number 0 or more; blank means off. When the sheet's today is changed,
 * every open (not soft-closed) period whose to-date plus the grace days is before the new today is closed (see
 * PeriodController.autoClose).
 * escalate-after (not dated): a whole number of days 0 or more; blank means off. Reminding a claim whose
 * previous reminder was at least that many days before the sheet's today escalates it: ESCALATE is written
 * after the REMIND line, once per claim ever (see ClaimController.remind).
 * review-sla (not dated): a whole number of days 0 or more; blank means none. A REVIEW claim whose review
 * day (the sheet's today when it went to REVIEW) plus the SLA days is before the sheet's today is review-late.
 * pending-sla (not dated): likewise for a PENDING claim and its pending day (the sheet's today when it last
 * went to PENDING): one past it is pending-late (the front end works it out).
 * max-open (not dated): a whole number 0 or more; blank means none. Opening a claim (alone, by the bulk
 * button or a paste) is refused while its person already has that many OPEN or PENDING claims.
 * score-mid, score-high (not dated): a whole number (it may be negative); blank means none. While both are
 * set, each person is shown a band: HIGH when their score is at or above score-high, MID when at or above
 * score-mid, else LOW (the front end works it out).
 * score-log (not dated): on, or blank for off. While it is on, changing the sheet's today writes, before
 * the SNAPSHOT lines, a SCORE line per person in list order with their score as it stood on the day left.
 * grace-A, grace-B, grace-C (dated): a grade's grace days, a whole number 0 or more; blank means none.
 * A claim whose person's grade in force on the claim's date has a grace in force on that date is
 * overdue only when its due-by plus the grace days is before the sheet's today, and its late charge's
 * 30-day boundaries are counted from its due-by plus the grace (see Late.lateFrom). Its due-by is unchanged.
 * proof-threshold (dated): an amount 0.00 or more with up to two decimals (kept with two); blank means
 * none. A claim whose due is above the threshold in force on the claim's date cannot be settled or
 * approved while its proofs count is 0 (see ClaimController).
 * proof-threshold-A, proof-threshold-B, proof-threshold-C (dated): a grade's proof threshold, an amount
 * like proof-threshold; blank means none. For a claim, the threshold in force is that of its person's
 * grade in force on the claim's date, by the value in force on that date, when one is set; else the sheet's.
 * clerk-limit-A, clerk-limit-B, clerk-limit-C (dated): a grade's clerk limit, an amount like
 * clerk-limit; blank means none. For a claim, the limit in force is that of its person's grade on the
 * sheet's today, by the value in force on that day, when one is set; else the sheet's.
 * proof-kinds (not dated): the proof kinds a claim above the proof threshold must each have at least one
 * proof of before it can be settled or approved, a comma separated list of receipt and photo (kept
 * trimmed, without repeats, in the order given); blank means none (any one proof will do).
 * note-threshold (dated): an amount 0.00 or more with up to two decimals (kept with two); blank means
 * none. A claim whose live due is above the threshold in force on the claim's date cannot be opened
 * while its note is empty (see ClaimController).
 * review-threshold (dated): an amount like note-threshold; blank means none. A claim whose live due is
 * above the threshold in force on the claim's date goes to REVIEW when opened instead of OPEN, until a
 * steward reviews it (see ClaimController).
 * pot (not dated): an amount 0.00 or more with up to two decimals (kept with two); blank means none.
 * Each member of a balanced pool is shown a cut of it (see pools.svelte.ts on the front end).
 * alert-threshold (not dated): an amount 0.00 or more with up to two decimals (kept with two); blank
 * means off. After a change's rollup lines, each person whose due-total went from at or below it (or
 * no due-total) to above it is written an ALERT line (see Rollup.alerts).
 * perm-open, perm-settle, perm-void, perm-reassign, perm-close, perm-reopen, perm-today (not dated): the roles that
 * may take the action, a comma separated list of clerk and steward (kept trimmed, without repeats, in
 * the order given); blank keeps the standing rule: open, settle, void and close by clerk and steward,
 * reassign and reopen by steward, today (changing the sheet's today) by anyone but a viewer. The opener still cannot settle their own claim, the clerk limit and
 * proof threshold still apply, and approving or rejecting stays with stewards.
 * fiscal-start-month (not dated): the month a fiscal year starts in, a whole number 1 to 12; it is 1
 * unless set and cannot be blank. A fiscal year is named FY<yyyy> by the calendar year of its first day
 * (see PeriodController.generateFiscalYear; the screen shows each period's fiscal year).
 * parent (not dated, and read live even while the sheet is shown as of a date): the id of a parent sheet, or blank for none. It must be a sheet that exists
 * (has been loaded), not the sheet itself, and not a sheet that has this sheet as an ancestor. A
 * grade with no rate in force on a date takes its parent's, up to three levels up (see
 * RateController.Chain). Changing it moves the figures, so it records the rollup.
 * default-grade (not dated): one of the grades A, B or C, or blank for A. A person the quick-add bar
 * adds, and one an import line with a blank grade adds, gets it; changing it changes no one.
 */
public final class SettingController {

    static final String CLERK_LIMIT = "clerk-limit";
    static final String FLOOR = "floor";
    static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");
    static final String TERMS = "terms";
    static final int DEFAULT_TERMS = 14;
    /** The per-grade terms keys: terms-A, terms-B, terms-C. */
    static final List<String> GRADE_TERMS = List.of(TERMS + "-A", TERMS + "-B", TERMS + "-C");
    static final String LATE_PCT = "late-pct";
    static final BigDecimal DEFAULT_LATE_PCT = new BigDecimal("0.00");
    static final String POLICY_DATE = "policy-date";
    /** The rounding mode (dated): half-up or half-even; blank means none (the policy date decides). */
    static final String ROUNDING = "rounding";
    static final String HALF_UP = "half-up";
    static final String HALF_EVEN = "half-even";
    static final String PERIOD_NUMBERING_FROM = "period-numbering-from";
    static final String ENTRY_DATE = "entry-date";
    static final String CAP = "cap";
    /** The pot shared out among a balanced pool's members (not dated); blank means none. */
    static final String POT = "pot";
    /** The due-total above which a person is alerted (not dated); blank means off. */
    static final String ALERT_THRESHOLD = "alert-threshold";
    static final String GRACE_DAYS = "grace-days";
    /** The reminder gap, in days, at or beyond which a reminder escalates the claim (not dated); blank means off. */
    static final String ESCALATE_AFTER = "escalate-after";
    /** The review SLA, in days, after a claim's review day (not dated); blank means none. */
    static final String REVIEW_SLA = "review-sla";
    /** The pending SLA, in days, after a claim's pending day (not dated); blank means none. */
    static final String PENDING_SLA = "pending-sla";
    /** The most OPEN or PENDING claims a person may have (not dated); blank means none. */
    static final String MAX_OPEN = "max-open";
    /** The score thresholds (not dated): whole numbers, blank means none; both set shows each person's band. */
    static final String SCORE_MID = "score-mid";
    static final String SCORE_HIGH = "score-high";
    /** The score log switch (not dated): on, or blank for off. */
    static final String SCORE_LOG = "score-log";
    static final String ON = "on";
    static final String FISCAL_START_MONTH = "fiscal-start-month";
    static final int DEFAULT_FISCAL_START_MONTH = 1;
    /** The per-grade grace keys: grace-A, grace-B, grace-C (dated). */
    static final List<String> GRADE_GRACE = List.of("grace-A", "grace-B", "grace-C");
    static final String PROOF_THRESHOLD = "proof-threshold";
    static final String NOTE_THRESHOLD = "note-threshold";
    /** The proof kinds a claim above the proof threshold needs one of each of (not dated); blank means none. */
    static final String PROOF_KINDS = "proof-kinds";
    /** The kinds a proof may be. */
    static final List<String> KINDS = List.of("receipt", "photo");
    /** The review threshold (dated): above it, a claim opened goes to REVIEW; blank means none. */
    static final String REVIEW_THRESHOLD = "review-threshold";
    /** The per-grade proof threshold keys: proof-threshold-A, -B, -C (dated). */
    static final List<String> GRADE_PROOF_THRESHOLD = List.of(PROOF_THRESHOLD + "-A", PROOF_THRESHOLD + "-B",
            PROOF_THRESHOLD + "-C");
    /** The per-grade clerk limit keys: clerk-limit-A, -B, -C (dated). */
    static final List<String> GRADE_CLERK_LIMIT = List.of(CLERK_LIMIT + "-A", CLERK_LIMIT + "-B", CLERK_LIMIT + "-C");
    /** The permission matrix's actions; each has the undated key perm-<action>. */
    static final List<String> PERM_ACTIONS = List.of("open", "settle", "void", "reassign", "close", "reopen", "today");
    /** The roles each action allows while its perm-<action> setting is blank. */
    private static final Map<String, List<String>> STANDING_PERMS = Map.of(
            "open", List.of(RoleController.CLERK, RoleController.STEWARD),
            "settle", List.of(RoleController.CLERK, RoleController.STEWARD),
            "void", List.of(RoleController.CLERK, RoleController.STEWARD),
            "close", List.of(RoleController.CLERK, RoleController.STEWARD),
            "reassign", List.of(RoleController.STEWARD),
            "reopen", List.of(RoleController.STEWARD),
            "today", List.of(RoleController.CLERK, RoleController.STEWARD));
    static final String PERM_PREFIX = "perm-";
    /** The grade a person added by the quick-add bar or an import line with a blank grade gets (not dated); blank means A. */
    static final String DEFAULT_GRADE = "default-grade";
    /** The parent sheet's id (not dated); blank means none. */
    static final String PARENT = "parent";
    /** The dated keys: each value is recorded from a from-date. */
    static final List<String> DATED = List.of(CLERK_LIMIT, FLOOR, TERMS, TERMS + "-A", TERMS + "-B", TERMS + "-C",
            LATE_PCT, CAP, PROOF_THRESHOLD, NOTE_THRESHOLD, REVIEW_THRESHOLD, "grace-A", "grace-B", "grace-C",
            PROOF_THRESHOLD + "-A", PROOF_THRESHOLD + "-B", PROOF_THRESHOLD + "-C", ROUNDING,
            CLERK_LIMIT + "-A", CLERK_LIMIT + "-B", CLERK_LIMIT + "-C");
    /** The policy settings, versioned together: each save of one is a new policy version. */
    static final List<String> POLICY = List.of(ROUNDING, FLOOR, CAP, TERMS, LATE_PCT, CLERK_LIMIT);
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");
    private static final Pattern WHOLE = Pattern.compile("-?\\d{1,9}");
    private static final Pattern AMOUNT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");

    private SettingController() {
    }

    record SettingInput(String key, String value, String from) {
    }

    record Setting(String key, String value, String from) {
    }

    /** A dated value: the value (null when blank) in force from a date. */
    record DatedValue(String from, String value) {
    }

    /**
     * The sheet's settings: values, the undated keys' values (null when blank); dated, every dated
     * key's recorded values, oldest from-date first.
     */
    record Settings(Map<String, String> values, Map<String, List<DatedValue>> dated, List<PolicyVersion> versions) {
    }

    /** A policy version: its number, the key whose change made it, and its from-date (null: always). */
    record PolicyVersion(int version, String key, String from) {
    }

    /** GET /api/sheets/{id}/settings -> {values: {key: value-or-null}, dated: {key: [{from, value}]}}. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        Map<String, String> values = new LinkedHashMap<>();
        Map<String, List<DatedValue>> dated = new LinkedHashMap<>();
        List<PolicyVersion> versions;
        try (Connection c = Database.dataSource().getConnection()) {
            versions = versions(c, sheet);
            values.put(POLICY_DATE, value(c, sheet, POLICY_DATE));
            values.put(PERIOD_NUMBERING_FROM, value(c, sheet, PERIOD_NUMBERING_FROM));
            values.put(GRACE_DAYS, value(c, sheet, GRACE_DAYS));
            values.put(ESCALATE_AFTER, value(c, sheet, ESCALATE_AFTER));
            values.put(REVIEW_SLA, value(c, sheet, REVIEW_SLA));
            values.put(PENDING_SLA, value(c, sheet, PENDING_SLA));
            values.put(MAX_OPEN, value(c, sheet, MAX_OPEN));
            values.put(SCORE_MID, value(c, sheet, SCORE_MID));
            values.put(SCORE_HIGH, value(c, sheet, SCORE_HIGH));
            values.put(SCORE_LOG, value(c, sheet, SCORE_LOG));
            values.put(ENTRY_DATE, value(c, sheet, ENTRY_DATE));
            values.put(POT, value(c, sheet, POT));
            values.put(ALERT_THRESHOLD, value(c, sheet, ALERT_THRESHOLD));
            values.put(PROOF_KINDS, value(c, sheet, PROOF_KINDS));
            values.put(FISCAL_START_MONTH, String.valueOf(fiscalStartMonth(c, sheet)));
            values.put(DEFAULT_GRADE, value(c, sheet, DEFAULT_GRADE));
            values.put(PARENT, RateController.parentOf(c, sheet)); // live, even as of a date
            for (String action : PERM_ACTIONS) {
                values.put(PERM_PREFIX + action, value(c, sheet, PERM_PREFIX + action));
            }
            Dated all = dated(c, sheet);
            for (String key : DATED) {
                dated.put(key, all.of(key).entrySet().stream()
                        .map(e -> new DatedValue(e.getKey().toString(), e.getValue())).toList());
            }
        }
        ctx.json(new Settings(values, dated, versions));
    }

    /** PUT /api/sheets/{id}/settings {key, value} -> {key, value}: sets (or, blank, clears) a setting. */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        SettingInput in = ctx.bodyAsClass(SettingInput.class);
        String key = in == null || in.key() == null ? "" : in.key().trim();
        String text = in == null || in.value() == null ? "" : in.value().trim();
        String value;
        if (CLERK_LIMIT.equals(key) || CAP.equals(key) || PROOF_THRESHOLD.equals(key)
                || NOTE_THRESHOLD.equals(key) || REVIEW_THRESHOLD.equals(key) || GRADE_PROOF_THRESHOLD.contains(key) || GRADE_CLERK_LIMIT.contains(key) || POT.equals(key)
                || ALERT_THRESHOLD.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (AMOUNT.matcher(text).matches()) {
                value = new BigDecimal(text).setScale(2).toPlainString();
            } else {
                throw new BadRequestResponse(key + " must be an amount 0.00 or more with up to two decimals, or blank");
            }
        } else if (FLOOR.equals(key)) {
            if (AMOUNT.matcher(text).matches()) {
                value = new BigDecimal(text).setScale(2).toPlainString();
            } else {
                throw new BadRequestResponse("floor must be an amount 0.00 or more with up to two decimals");
            }
        } else if (TERMS.equals(key)) {
            if (DAYS.matcher(text).matches()) {
                value = String.valueOf(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse("terms must be a whole number of days, 0 or more");
            }
        } else if (GRACE_DAYS.equals(key) || ESCALATE_AFTER.equals(key) || REVIEW_SLA.equals(key) || PENDING_SLA.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (DAYS.matcher(text).matches()) {
                value = String.valueOf(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse(key + " must be a whole number of days, 0 or more, or blank");
            }
        } else if (MAX_OPEN.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (DAYS.matcher(text).matches()) {
                value = String.valueOf(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse("max-open must be a whole number, 0 or more, or blank");
            }
        } else if (SCORE_MID.equals(key) || SCORE_HIGH.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (WHOLE.matcher(text).matches()) {
                value = String.valueOf(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse(key + " must be a whole number, or blank");
            }
        } else if (SCORE_LOG.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (ON.equals(text)) {
                value = ON;
            } else {
                throw new BadRequestResponse("score-log must be on, or blank");
            }
        } else if (FISCAL_START_MONTH.equals(key)) {
            int month = DAYS.matcher(text).matches() && text.length() <= 2 ? Integer.parseInt(text) : 0;
            if (month < 1 || month > 12) {
                throw new BadRequestResponse("fiscal-start-month must be a whole number 1 to 12");
            }
            value = String.valueOf(month);
        } else if (GRADE_TERMS.contains(key) || GRADE_GRACE.contains(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (DAYS.matcher(text).matches()) {
                value = String.valueOf(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse(key + " must be a whole number of days, 0 or more, or blank");
            }
        } else if (LATE_PCT.equals(key)) {
            if (AMOUNT.matcher(text).matches()) {
                value = new BigDecimal(text).setScale(2).toPlainString();
            } else {
                throw new BadRequestResponse("late-pct must be a percent 0.00 or more with up to two decimals");
            }
        } else if (POLICY_DATE.equals(key) || PERIOD_NUMBERING_FROM.equals(key) || ENTRY_DATE.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else {
                LocalDate date = SheetController.parseDate(text);
                if (date == null) {
                    throw new BadRequestResponse(key + " must be a date yyyy-mm-dd, or blank");
                }
                value = date.toString();
            }
        } else if (key.startsWith(PERM_PREFIX) && PERM_ACTIONS.contains(key.substring(PERM_PREFIX.length()))) {
            if (text.isEmpty()) {
                value = null;
            } else {
                java.util.LinkedHashSet<String> roles = new java.util.LinkedHashSet<>();
                for (String part : text.split(",", -1)) {
                    String role = part.trim();
                    if (!RoleController.ACTING_ROLES.contains(role)) {
                        throw new BadRequestResponse(key + " must be a comma separated list of clerk and steward, or blank");
                    }
                    roles.add(role);
                }
                value = String.join(",", roles);
            }
        } else if (PROOF_KINDS.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else {
                java.util.LinkedHashSet<String> kinds = new java.util.LinkedHashSet<>();
                for (String part : text.split(",", -1)) {
                    String kind = part.trim();
                    if (!KINDS.contains(kind)) {
                        throw new BadRequestResponse("proof-kinds must be a comma separated list of receipt and photo, or blank");
                    }
                    kinds.add(kind);
                }
                value = String.join(",", kinds);
            }
        } else if (ROUNDING.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (HALF_UP.equals(text) || HALF_EVEN.equals(text)) {
                value = text;
            } else {
                throw new BadRequestResponse("rounding must be half-up or half-even, or blank");
            }
        } else if (DEFAULT_GRADE.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (GradeController.CODE.matcher(text).matches()) {
                GradeController.refuseIfUnknown(sheet, text);
                value = text;
            } else {
                throw new BadRequestResponse("default-grade must be one of the sheet's grades, or blank");
            }
        } else if (PARENT.equals(key)) {
            value = text.isEmpty() ? null : text;
        } else {
            throw new BadRequestResponse("no such setting");
        }
        String fromText = in == null || in.from() == null ? "" : in.from().trim();
        boolean isDated = DATED.contains(key);
        LocalDate given = null;
        if (!fromText.isEmpty()) {
            if (!isDated) {
                throw new BadRequestResponse(key + " is not dated");
            }
            given = SheetController.parseDate(fromText);
            if (given == null) {
                throw new BadRequestResponse("a from-date must be a date yyyy-mm-dd, or blank for the sheet's today");
            }
        }
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        LocalDate from = given != null ? given : today;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (PARENT.equals(key) && value != null) {
                    validParent(c, sheet, value);
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                if (isDated) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "MERGE INTO sheet_setting_dated (sheet_id, setting_key, from_date, setting_value) "
                                    + "KEY (sheet_id, setting_key, from_date) VALUES (?, ?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, key);
                        ps.setDate(3, java.sql.Date.valueOf(from));
                        ps.setString(4, value);
                        ps.executeUpdate();
                    }
                    if (POLICY.contains(key)) {
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting_value) VALUES (?, "
                                        + "(SELECT COALESCE(MAX(version), 0) + 1 FROM policy_version WHERE sheet_id = ?), ?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setString(2, sheet);
                            ps.setString(3, key);
                            ps.setDate(4, java.sql.Date.valueOf(from));
                            ps.setString(5, value);
                            ps.executeUpdate();
                        }
                    }
                } else {
                    try (PreparedStatement ps = c.prepareStatement(
                            "MERGE INTO sheet_setting (sheet_id, setting_key, setting_value) KEY (sheet_id, setting_key) "
                                    + "VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, key);
                        ps.setString(3, value);
                        ps.executeUpdate();
                    }
                }
                Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key
                        + " value=" + (value == null ? "" : value)
                        + (given == null ? "" : " from=" + given));
                Rollup.record(c, sheet, user, before);
            }
        }
        ctx.json(new Setting(key, value, isDated ? from.toString() : null));
    }

    /**
     * Refuses a parent that is the sheet itself, a sheet that has never been loaded, or a sheet that
     * has this sheet as an ancestor (which would make a loop).
     */
    private static void validParent(Connection c, String sheet, String parent) throws SQLException {
        if (parent.equals(sheet)) {
            throw new BadRequestResponse("a sheet cannot be its own parent");
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, parent);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("the parent must be a sheet that exists");
                }
            }
        }
        if (RateController.ancestors(c, parent, Integer.MAX_VALUE).contains(sheet)) {
            throw new BadRequestResponse("the parent cannot be a sheet that has this sheet as an ancestor");
        }
    }

    /** Every dated key's recorded values on a sheet, by from-date. */
    static final class Dated {
        private final Map<String, NavigableMap<LocalDate, String>> byKey = new HashMap<>();

        NavigableMap<LocalDate, String> of(String key) {
            return byKey.computeIfAbsent(key, k -> new TreeMap<>());
        }

        /** The value in force on a date: the latest from-date on or before it; null with none (or blank). */
        String on(String key, LocalDate date) {
            if (date == null) {
                return null;
            }
            Map.Entry<LocalDate, String> e = of(key).floorEntry(date);
            return e == null ? null : e.getValue();
        }

        /** The floor in force on a date (1.00 before every from-date). */
        BigDecimal floor(LocalDate date) {
            String v = on(FLOOR, date);
            return v == null ? DEFAULT_FLOOR : new BigDecimal(v).setScale(2);
        }

        /** The late percent in force on a date (0.00 before every from-date). */
        BigDecimal latePct(LocalDate date) {
            String v = on(LATE_PCT, date);
            return v == null ? DEFAULT_LATE_PCT : new BigDecimal(v).setScale(2);
        }

        /** The sheet's terms in force on a date (14 before every from-date). */
        int terms(LocalDate date) {
            String v = on(TERMS, date);
            return v == null ? DEFAULT_TERMS : Integer.parseInt(v);
        }

        /** The cap in force on a date; null with none. */
        BigDecimal cap(LocalDate date) {
            String v = on(CAP, date);
            return v == null ? null : new BigDecimal(v).setScale(2);
        }

        /** The proof threshold in force on a date; null with none. */
        BigDecimal proofThreshold(LocalDate date) {
            String v = on(PROOF_THRESHOLD, date);
            return v == null ? null : new BigDecimal(v).setScale(2);
        }

        /**
         * The proof threshold in force for a claim of a grade on a date: the grade's own when one is
         * set, else the sheet's; null with none.
         */
        BigDecimal proofThreshold(String grade, LocalDate date) {
            String v = grade == null ? null : on(PROOF_THRESHOLD + "-" + grade, date);
            return v == null ? proofThreshold(date) : new BigDecimal(v).setScale(2);
        }

        /** The note threshold in force on a date; null with none. */
        BigDecimal noteThreshold(LocalDate date) {
            String v = on(NOTE_THRESHOLD, date);
            return v == null ? null : new BigDecimal(v).setScale(2);
        }

        /** The review threshold in force on a date; null with none. */
        BigDecimal reviewThreshold(LocalDate date) {
            String v = on(REVIEW_THRESHOLD, date);
            return v == null ? null : new BigDecimal(v).setScale(2);
        }

        /** The clerk limit in force on a date; null with none. */
        BigDecimal clerkLimit(LocalDate date) {
            String v = on(CLERK_LIMIT, date);
            return v == null ? null : new BigDecimal(v);
        }

        /**
         * The clerk limit in force for a claim of a grade on a date: the grade's own when one is set,
         * else the sheet's; null with none.
         */
        BigDecimal clerkLimit(String grade, LocalDate date) {
            String v = grade == null ? null : on(CLERK_LIMIT + "-" + grade, date);
            return v == null ? clerkLimit(date) : new BigDecimal(v);
        }
    }

    /**
     * A line of the policy viewer: a version's number, from-date (null: from the start), key, the value
     * it set (null: blank) and how many of the sheet's claims it is the policy version of.
     */
    record PolicyLine(int version, String from, String key, String value, int claims) {
    }

    /**
     * GET /api/sheets/{id}/policy -> the policy versions, oldest first, each with the number of claims
     * whose policy version it is (the version in force on the claim's date; see {@link #list}).
     */
    public static void policy(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<PolicyLine> out = new java.util.ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<LocalDate> froms = new java.util.ArrayList<>();
            List<Object[]> rows = new java.util.ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version, setting_key, from_date, setting_value FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Date from = rs.getDate(3);
                        froms.add(from == null ? null : from.toLocalDate());
                        rows.add(new Object[] {rs.getInt(1), rs.getString(2), from == null ? null : from.toString(), rs.getString(4)});
                    }
                }
            }
            int[] counts = new int[rows.size() + 1];
            try (PreparedStatement ps = c.prepareStatement("SELECT claim_date FROM claim WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LocalDate date = rs.getDate(1).toLocalDate();
                        int n = 0;
                        for (LocalDate f : froms) {
                            if (f == null || !f.isAfter(date)) {
                                n++;
                            }
                        }
                        counts[n]++;
                    }
                }
            }
            for (Object[] r : rows) {
                int v = (Integer) r[0];
                out.add(new PolicyLine(v, (String) r[2], (String) r[1], (String) r[3], v < counts.length ? counts[v] : 0));
            }
        }
        ctx.json(out);
    }

    /** The sheet's policy versions, in the order made. */
    static List<PolicyVersion> versions(Connection c, String sheet) throws SQLException {
        List<PolicyVersion> out = new java.util.ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version, setting_key, from_date FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date from = rs.getDate(3);
                    out.add(new PolicyVersion(rs.getInt(1), rs.getString(2), from == null ? null : from.toString()));
                }
            }
        }
        return out;
    }

    /** The sheet's dated settings as they stand in the store now. */
    static Dated dated(Connection c, String sheet) throws SQLException {
        Dated d = new Dated();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting_value FROM sheet_setting_dated WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    d.of(rs.getString(1)).put(rs.getDate(2).toLocalDate(), rs.getString(3));
                }
            }
        }
        return d;
    }

    /** The sheet's today; null when it has none. */
    static LocalDate today(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The sheet's alert threshold; null when off. */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, ALERT_THRESHOLD);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** The month (1 to 12) the sheet's fiscal year starts in; 1 unless set. */
    static int fiscalStartMonth(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, FISCAL_START_MONTH);
        return v == null ? DEFAULT_FISCAL_START_MONTH : Integer.parseInt(v);
    }

    /** A setting's value on the sheet; null when blank. */
    /** The proof kinds a claim above the proof threshold needs one of each of; empty with none. */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, PROOF_KINDS);
        return v == null || v.isEmpty() ? List.of() : List.of(v.split(","));
    }

    /** The grade a new person gets from the quick-add bar or a blank import grade: the sheet's default grade, else (none, or retired) A. */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, DEFAULT_GRADE);
        // a retired default grade cannot be chosen: the default falls back to A
        return v == null || v.isEmpty() || GradeController.retired(c, sheet).contains(v) ? "A" : v;
    }

    static String value(Connection c, String sheet, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_value FROM sheet_setting WHERE sheet_id = ? AND setting_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * Whether a user may take an action of the permission matrix on the sheet: their role is among
     * the roles its perm-<action> setting lists, or (blank) those of the standing rule.
     */
    static boolean permitted(Connection c, String sheet, String user, String action) throws SQLException {
        String v = value(c, sheet, PERM_PREFIX + action);
        List<String> roles = v == null ? STANDING_PERMS.get(action) : List.of(v.split(","));
        String role = RoleController.roleOf(c, sheet, user);
        // a restricted user acts as a clerk
        return roles.contains(RoleController.RESTRICTED.equals(role) ? RoleController.CLERK : role);
    }

    /**
     * The clerk limit in force for a person's claim on the claim's date: their grade's (in force on
     * that date) when one is set, else the sheet's; null when there is none.
     */
    static BigDecimal clerkLimit(Connection c, String sheet, long personId, LocalDate claimDate) throws SQLException {
        String grade = claimDate == null ? null : PersonController.gradeOn(c, personId, claimDate);
        return dated(c, sheet).clerkLimit(grade, claimDate);
    }

    /**
     * A person's cap: the one in force on the date of their latest claim that counts (the sheet's
     * today when they have none); null when there is none.
     */
    static BigDecimal cap(Connection c, String sheet, long personId) throws SQLException {
        LocalDate on = today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement("SELECT MAX(claim_date) FROM claim WHERE sheet_id = ? AND person_id = ? AND "
                + Rollup.COUNTS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    on = rs.getDate(1).toLocalDate();
                }
            }
        }
        return dated(c, sheet).cap(on);
    }

    /**
     * A due-total held to the cap less the person's cut total (not below 0.00); no cap (null) leaves it
     * as it is.
     */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap, BigDecimal cutTotal) {
        if (cap == null) {
            return dueTotal;
        }
        BigDecimal room = cap.subtract(cutTotal == null ? BigDecimal.ZERO : cutTotal).max(BigDecimal.ZERO);
        return dueTotal.min(room);
    }

    /** The floor in force on a date: the least a claim of that date's live due can be (1.00 until set). */
    static BigDecimal floor(Connection c, String sheet, LocalDate date) throws SQLException {
        return dated(c, sheet).floor(date);
    }

    /**
     * The due-by a claim created now takes: the terms-th business day after its date, counting from
     * the day after its date and skipping every Saturday, Sunday and holiday on the sheet now
     * (HolidayController.businessDaysAfter). Its terms are those in force on the day it is created (the
     * sheet's today), not on its date: the first of the person's own terms on that day, the terms of
     * the grade the person has on that day (terms-<grade>) in force on it, or the sheet's terms in
     * force on it. Terms 0 leave the claim's date itself.
     */
    static LocalDate dueBy(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return HolidayController.businessDaysAfter(date, termsOf(c, sheet, personId, date),
                HolidayController.holidays(c, sheet));
    }

    /**
     * The terms a claim of the person created now (dated on the date) is fixed with: those in force on
     * the sheet's today, whatever the claim's date.
     */
    static int termsOf(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        LocalDate today = today(c, sheet);
        LocalDate on = today == null ? LocalDate.now() : today;
        Integer personTerms = PersonController.termsOn(c, personId, on);
        if (personTerms != null) {
            return personTerms;
        }
        String grade = PersonController.gradeOn(c, personId, on);
        Dated d = dated(c, sheet);
        String own = grade == null ? null : d.on(TERMS + "-" + grade, on);
        return own != null ? Integer.parseInt(own) : d.terms(on);
    }

    /** The sheet's grace days; null when off. */
    static Integer graceDays(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, GRACE_DAYS);
        return v == null ? null : Integer.valueOf(v);
    }

    /** The sheet's escalation gap in days; null when off. */
    static Integer escalateAfter(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, ESCALATE_AFTER);
        return v == null ? null : Integer.valueOf(v);
    }

    /** The sheet's review SLA in days; null when none. */
    static Integer reviewSla(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, REVIEW_SLA);
        return v == null ? null : Integer.valueOf(v);
    }

    /** The sheet's maximum of OPEN or PENDING claims per person; null when none. */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, MAX_OPEN);
        return v == null ? null : Integer.valueOf(v);
    }

    /** Refuses opening a claim of a person who already has the sheet's max-open OPEN or PENDING claims. */
    static void refuseIfMaxOpen(Connection c, String sheet, long personId) throws SQLException {
        Integer max = maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ?"
                + " AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getInt(1) >= max) {
                    throw new io.javalin.http.ConflictResponse("the person already has " + max + " open claims, the sheet's most");
                }
            }
        }
    }

    /** Whether period numbering is on: the period-numbering-from setting is a date on or before the sheet's today. */
    static boolean periodNumbering(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, PERIOD_NUMBERING_FROM);
        if (v == null) {
            return false;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null && !rs.getDate(1).toLocalDate().isBefore(LocalDate.parse(v));
            }
        }
    }

    /**
     * How a claim rounds: half up when the date it rounds by (its own, or for a correction the date
     * of the claim it corrects) is before the policy date, half to even on or after it.
     */
    /**
     * How a claim rounds: by the rounding mode in force on the date it rounds by, when one is; else
     * by that date against the policy date.
     */
    static RoundingMode rounding(Dated dated, LocalDate policy, LocalDate roundDate) {
        String mode = dated.on(ROUNDING, roundDate);
        if (HALF_UP.equals(mode)) {
            return RoundingMode.HALF_UP;
        }
        if (HALF_EVEN.equals(mode)) {
            return RoundingMode.HALF_EVEN;
        }
        return policyRounding(policy, roundDate);
    }

    private static RoundingMode policyRounding(LocalDate policy, LocalDate roundDate) {
        return policy != null && roundDate != null && roundDate.isBefore(policy) ? RoundingMode.HALF_UP
                : RoundingMode.HALF_EVEN;
    }

    /** The sheet's entry date: the date a claim with a blank date takes; null when off. */
    static LocalDate entryDate(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, ENTRY_DATE);
        return v == null ? null : LocalDate.parse(v);
    }

    /** The sheet's policy date: the policy-date setting, or the sheet's today when it is blank. */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, POLICY_DATE);
        if (v != null) {
            return LocalDate.parse(v);
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /**
     * The date a claim (unaliased, in a query on claim) rounds by: the date of the claim it corrects
     * for a correction, its own date otherwise.
     */
    static final String ROUND_DATE = "COALESCE((SELECT k.claim_date FROM claim k WHERE k.sheet_id = claim.sheet_id "
            + "AND k.person_id = claim.person_id AND k.claim_number = claim.corrects), claim.claim_date)";

    /**
     * What a claim's late charge is worked out from: the sheet's today and late percent, and the
     * policy date that decides its rounding. (A claim's due-by is its own, fixed when created.)
     */
    record Late(LocalDate today, Dated dated, LocalDate policy, Map<Long, NavigableMap<LocalDate, String>> grades) {

        /** The person's grade in force on a date (an undated grade is kept from LocalDate.MIN); null with none. */
        String gradeOn(long personId, LocalDate date) {
            NavigableMap<LocalDate, String> g = grades.get(personId);
            Map.Entry<LocalDate, String> e = g == null || date == null ? null : g.floorEntry(date);
            return e == null ? null : e.getValue();
        }

        /**
         * The date a claim's lateness counts from: its due-by plus the grace days of its person's grade
         * in force on the claim's date, by the grace in force on that date; its due-by with none.
         */
        LocalDate lateFrom(long personId, LocalDate claimDate, LocalDate dueBy) {
            String grade = gradeOn(personId, claimDate);
            String grace = grade == null ? null : dated.on("grace-" + grade, claimDate);
            return grace == null ? dueBy : dueBy.plusDays(Integer.parseInt(grace));
        }

        /** Whether an OPEN or PENDING claim is overdue: the date its lateness counts from is before today. */
        boolean overdue(String status, long personId, LocalDate claimDate, LocalDate dueBy) {
            return today != null && ("OPEN".equals(status) || "PENDING".equals(status))
                    && lateFrom(personId, claimDate, dueBy).isBefore(today);
        }

        /**
         * The late charge on an OPEN (or PENDING) claim's figure: for every full 30 days its due-by is
         * before today, the late percent in force on that boundary date (due-by plus 30, 60, 90 ... days)
         * of the figure plus the charges of the boundaries before it (compounding), each rounded to cents by the claim's date
         * against the policy date (a correction has no late charge, so its own date serves). Zero
         * when the claim is not OPEN or PENDING, not overdue, or has no figure, for a claim whose late
         * charge a steward waived, and for a correction (whose figure is below zero).
         */
        BigDecimal charge(String status, boolean waived, long personId, LocalDate claimDate, LocalDate dueBy, BigDecimal figure) {
            dueBy = lateFrom(personId, claimDate, dueBy);
            if (waived || figure == null || today == null || !("OPEN".equals(status) || "PENDING".equals(status)) || figure.signum() < 0) {
                return BigDecimal.ZERO.setScale(2);
            }
            long days = ChronoUnit.DAYS.between(dueBy, today);
            long periods = days > 0 ? days / 30 : 0;
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (long n = 1; n <= periods; n++) {
                BigDecimal pct = dated.latePct(dueBy.plusDays(30 * n));
                if (pct.signum() == 0) {
                    continue;
                }
                total = total.add(figure.add(total).multiply(pct).divide(BigDecimal.valueOf(100), 2, rounding(dated, policy, claimDate)));
            }
            return total;
        }

        /**
         * A claim's live due: its figure (the rate figure) raised to the floor in force on its date,
         * with the late charge worked out on that floored figure on top (the floor applies first). A
         * correction has no floor (and no charge); null (no figure) stays null.
         */
        BigDecimal withCharge(String status, boolean waived, long personId, BigDecimal amount, LocalDate claimDate, LocalDate dueBy, BigDecimal figure) {
            if (figure == null) {
                return null;
            }
            BigDecimal floored = floored(amount, claimDate, figure);
            return floored.add(charge(status, waived, personId, claimDate, dueBy, floored));
        }

        /** A figure raised to the floor in force on the claim's date (no late charge); a correction has no floor. */
        BigDecimal floored(BigDecimal amount, LocalDate claimDate, BigDecimal figure) {
            return SettingController.floored(amount, figure, dated.floor(claimDate));
        }
    }

    /** The sheet's late terms as they stand in the store now. */
    static Late late(Connection c, String sheet) throws SQLException {
        LocalDate today = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    today = rs.getDate(1).toLocalDate();
                }
            }
        }
        Map<Long, NavigableMap<LocalDate, String>> grades = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.person_id, g.from_date, g.grade FROM person_grade g JOIN person p ON p.id = g.person_id"
                        + " WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date from = rs.getDate(2);
                    grades.computeIfAbsent(rs.getLong(1), k -> new TreeMap<>())
                            .put(from == null ? LocalDate.MIN : from.toLocalDate(), rs.getString(3));
                }
            }
        }
        return new Late(today, dated(c, sheet), policyDate(c, sheet), grades);
    }

    /** A live due raised to the floor; null (no rate) stays null. A correction's due has no floor. */
    static BigDecimal floored(BigDecimal amount, BigDecimal due, BigDecimal floor) {
        return due == null || ClaimController.isCorrection(amount) ? due : due.max(floor);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
