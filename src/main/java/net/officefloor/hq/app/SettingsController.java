package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HandlerType;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
 * (whole business days; 14 to start with): a claim is due by the terms-th business day after its date. And the late percent
 * (two decimals; 0.00 to start with): an overdue claim gains, for every full 30 days, the percent in
 * force on that boundary date of its figure.
 * And the terms per grade (whole days, or blank): a claim of a person whose grade has its own terms
 * is due by that many business days after its date; a grade without them uses the sheet's terms. A claim's due-by is
 * fixed when it is created. And the grace per grade (whole days, or blank: none; dated, grace-A..C): a claim of a
 * person whose grade in force on its date has a grace in force on that date is overdue only once its due-by plus
 * the grace is before the sheet's today, and its late charge's 30-day boundaries count from there.
 * <p>
 * Every setting that carries a figure is dated: a save records its value from a from-date (the
 * sheet's today when none is given). A claim's floor, late percent and terms are those in force on
 * its date, and so is its clerk limit; a person's cap is the one in force on the date of their latest claim
 * that counts. And the clerk limit per grade (two decimals, or blank: none; dated, clerk-limit-A..C): the
 * limit for a claim is its person's grade's (the grade on the sheet's today) in force on the claim's date
 * when one is set, else the sheet's.
 * <p>
 * The policy settings (rounding, floor, cap, terms, late-pct, clerk-limit) are versioned together: every
 * change to one of them is a new policy version (see {@link #POLICY}), numbered from 1 in the order made.
 * <p>
 * And the parent (a sheet id, or blank: none; not dated): a grade with no rate in force on a date on
 * this sheet takes the parent's rate for it, then the parent's parent's, up to three levels up (see
 * {@link RateController#rateOn}). The parent must be a sheet that exists, not the sheet itself, and not a
 * sheet that has this sheet as an ancestor.
 * <p>
 * And the fiscal year start month (1 to 12; 1 unless set, not dated): a fiscal year FY&lt;yyyy&gt; runs
 * from the first of that month in calendar year yyyy for twelve months.
 * <p>
 * And the alert threshold (two decimals, or blank: off; not dated): see {@link Rollup#audit}.
 * And the proof kinds (a comma separated list of receipt and photo, or blank: none; not dated): while set, a
 * claim above the proof threshold needs a proof of each listed kind to be settled or approved.
 * And the escalation gap (whole days, or blank: off; not dated): see {@link ClaimController#remind}.
 * <p>
 * And the review threshold (two decimals, or blank: none; dated, review-threshold): a claim whose due is
 * above the threshold in force on its date goes to REVIEW when opened, for a steward to review.
 * And the review SLA (whole days, or blank: none; not dated, review-sla): a REVIEW claim whose review
 * day (the sheet's today on which it went to REVIEW) plus the SLA is before the sheet's today is late.
 * And the maximum of open claims per person (a whole number, or blank: none; not dated, max-open):
 * opening a claim is refused while its person already has that many OPEN or PENDING claims.
 * And the pending SLA (whole days, or blank: none; not dated, pending-sla): a PENDING claim whose pending
 * day (the sheet's today on which it last went to PENDING) plus the SLA is before the sheet's today is late.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    /** A viewer sees everything and may change nothing. */
    static final String VIEWER = "viewer";
    /**
     * A restricted user sees on the people list only the people of the crews their person leads or
     * belongs to, and that person; every other figure is over everyone. They may act as a clerk.
     */
    static final String RESTRICTED = "restricted";
    /** The roles of the permission matrix: those that may take an action. */
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    /** The roles a user may be given. */
    private static final Set<String> ASSIGNABLE = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
    private static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");
    private static final BigDecimal DEFAULT_LATE_PCT = new BigDecimal("0.00");
    private static final Pattern PERCENT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");
    static final int DEFAULT_TERMS = 14;
    static final int DEFAULT_FISCAL_START_MONTH = 1;
    private static final Pattern TERMS = Pattern.compile("\\d{1,4}");
    private static final Pattern WHOLE = Pattern.compile("-?\\d{1,6}");
    static final List<String> GRADES = List.of("A", "B", "C");
    /** The settings that carry a figure, and so are dated (with each grade's terms, terms-A..C). */
    private static final Set<String> DATED = Set.of("floor", "late-pct", "terms", "clerk-limit", "cap", "proof-threshold",
            "note-threshold", "rounding", "review-threshold");
    /** The policy settings: versioned together, every change to one of them a new policy version. */
    static final Set<String> POLICY = Set.of("rounding", "floor", "cap", "terms", "late-pct", "clerk-limit");
    /** The rounding modes a sheet may set (dated; blank: none, the policy date decides). */
    private static final Map<String, RoundingMode> ROUNDING_MODES = Map.of("half-up", RoundingMode.HALF_UP,
            "half-even", RoundingMode.HALF_EVEN);
    /** The actions of the permission matrix, in order, with the roles each takes when its entry is blank. */
    static final Map<String, List<String>> PERMISSION_DEFAULTS = permissionDefaults();
    /** The keys of each grade's dated grace. */
    private static final Set<String> GRACE_KEYS = Set.of("grace-A", "grace-B", "grace-C");
    /** The keys of each grade's dated proof threshold. */
    private static final Set<String> PROOF_THRESHOLD_KEYS = Set.of("proof-threshold-A", "proof-threshold-B",
            "proof-threshold-C");
    /** The keys of each grade's dated clerk limit. */
    private static final Set<String> CLERK_LIMIT_KEYS = Set.of("clerk-limit-A", "clerk-limit-B", "clerk-limit-C");
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    private static Map<String, List<String>> permissionDefaults() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("open", List.of(CLERK, STEWARD));
        m.put("settle", List.of(CLERK, STEWARD));
        m.put("void", List.of(CLERK, STEWARD));
        m.put("reassign", List.of(STEWARD));
        m.put("close", List.of(CLERK, STEWARD));
        m.put("reopen", List.of(STEWARD));
        m.put("today", List.of(CLERK, STEWARD));
        return java.util.Collections.unmodifiableMap(m);
    }

    /** A typed permission entry as stored: its roles trimmed, without repeats, comma separated ("" for blank). */
    private static String permissionValue(String action, String text) {
        List<String> roles = new ArrayList<>();
        for (String part : text.split(",", -1)) {
            String role = part.trim();
            if (role.isEmpty()) {
                if (text.trim().isEmpty()) {
                    continue;
                }
                throw new BadRequestResponse("The roles for " + action + " are a comma separated list of clerk and steward, or blank");
            }
            if (!ROLES.contains(role)) {
                throw new BadRequestResponse("The roles for " + action + " are a comma separated list of clerk and steward, or blank");
            }
            if (!roles.contains(role)) {
                roles.add(role);
            }
        }
        return String.join(",", roles);
    }

    /** The roles entry set for an action ("" when blank: the standing rule). */
    private static String permissionSet(Connection c, String sheet, String action) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT roles FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, action);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "";
            }
        }
    }

    /** Whether the user's role on the sheet may take an action of the permission matrix. */
    static boolean allowed(Connection c, String sheet, String user, String action) throws SQLException {
        String set = permissionSet(c, sheet, action);
        List<String> roles = set.isEmpty() ? PERMISSION_DEFAULTS.get(action) : List.of(set.split(","));
        String role = roleOf(c, sheet, user);
        return roles.contains(RESTRICTED.equals(role) ? CLERK : role);
    }

    public record RoleForm(String user, String role) {
    }

    /** The settings to save; a key left null is not saved (and not recorded). */
    public record SettingsForm(String clerkLimit, String floor, String terms, String latePct, String policyDate,
            String periodNumberingFrom, Map<String, String> gradeTerms, String cap, Map<String, String> from,
            String proofThreshold, Map<String, String> permissions, String graceDays, String noteThreshold,
            String entryDate, Map<String, String> gradeGrace, Map<String, String> gradeProofThreshold, String pot, String parent, String fiscalStartMonth, String alertThreshold,
            String rounding, String reviewThreshold, String escalateAfter, String reviewSla, String proofKinds,
            String defaultGrade, Map<String, String> gradeClerkLimit, String scoreMid, String scoreHigh, String scoreLog,
            String maxOpen, String pendingSla) {
    }

    public record Role(String user, String role) {
    }

    /** The settings as the screen shows them: every role set, the clerk limit (null: none), the floor, the terms, the late percent. */
    /** {@code gradeTerms}: each grade's own terms in days ("" when it uses the sheet's terms). */
    public record Settings(List<Role> roles, String clerkLimit, String floor, int terms, String latePct,
            String policyDate, String periodNumberingFrom, Map<String, String> gradeTerms, String cap,
            Map<String, List<DatedValue>> history, String proofThreshold, Map<String, String> permissions,
            String graceDays, String noteThreshold, String entryDate, Map<String, String> gradeGrace,
            Map<String, String> gradeProofThreshold, String pot, String parent, int fiscalStartMonth, String alertThreshold,
            String rounding, String reviewThreshold, String escalateAfter, String reviewSla, String proofKinds,
            String defaultGrade, Map<String, String> gradeClerkLimit, String scoreMid, String scoreHigh, String scoreLog,
            String maxOpen, String pendingSla, List<PolicyVersion> policyVersions) {
    }

    /**
     * A policy version: its number, the setting it changed, the from-date it holds from (null: always)
     * and the value it set ('' when blank).
     */
    public record PolicyVersion(int version, String key, String from, String value) {
    }

    /** A dated setting's value recorded from a date (null: blank). */
    public record DatedValue(String from, String value) {
    }

    public static void get(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(settings(c, sheet));
        }
    }

    /** The role the signed-in user acts in on the sheet (on the as-of date while one is shown). */
    public static void myRole(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(Map.of("role", roleOf(c, sheet, user)));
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
        if (!ASSIGNABLE.contains(role)) {
            throw new BadRequestResponse("A role is clerk, steward, viewer or restricted");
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
        String thresholdText = form == null || form.proofThreshold() == null ? null : form.proofThreshold().trim();
        if (thresholdText != null && !thresholdText.isEmpty() && !LIMIT.matcher(thresholdText).matches()) {
            throw new BadRequestResponse("A proof threshold is an amount of 0.00 or more with up to two decimals, or blank");
        }
        BigDecimal threshold = thresholdText == null || thresholdText.isEmpty() ? null
                : new BigDecimal(thresholdText).setScale(2);
        String roundingText = form == null || form.rounding() == null ? null : form.rounding().trim();
        if (roundingText != null && !roundingText.isEmpty() && !ROUNDING_MODES.containsKey(roundingText)) {
            throw new BadRequestResponse("A rounding mode is half-up or half-even, or blank for none");
        }
        String noteThresholdText = form == null || form.noteThreshold() == null ? null : form.noteThreshold().trim();
        if (noteThresholdText != null && !noteThresholdText.isEmpty() && !LIMIT.matcher(noteThresholdText).matches()) {
            throw new BadRequestResponse("A note threshold is an amount of 0.00 or more with up to two decimals, or blank");
        }
        BigDecimal noteThreshold = noteThresholdText == null || noteThresholdText.isEmpty() ? null
                : new BigDecimal(noteThresholdText).setScale(2);
        String reviewText = form == null || form.reviewThreshold() == null ? null : form.reviewThreshold().trim();
        if (reviewText != null && !reviewText.isEmpty() && !LIMIT.matcher(reviewText).matches()) {
            throw new BadRequestResponse("A review threshold is an amount of 0.00 or more with up to two decimals, or blank");
        }
        BigDecimal reviewThreshold = reviewText == null || reviewText.isEmpty() ? null
                : new BigDecimal(reviewText).setScale(2);
        String potText = form == null || form.pot() == null ? null : form.pot().trim();
        if (potText != null && !potText.isEmpty() && !LIMIT.matcher(potText).matches()) {
            throw new BadRequestResponse("A pot is an amount of 0.00 or more with up to two decimals, or blank");
        }
        BigDecimal pot = potText == null || potText.isEmpty() ? null : new BigDecimal(potText).setScale(2);
        String alertText = form == null || form.alertThreshold() == null ? null : form.alertThreshold().trim();
        if (alertText != null && !alertText.isEmpty() && !LIMIT.matcher(alertText).matches()) {
            throw new BadRequestResponse("An alert threshold is an amount of 0.00 or more with up to two decimals, or blank");
        }
        BigDecimal alertThreshold = alertText == null || alertText.isEmpty() ? null
                : new BigDecimal(alertText).setScale(2);
        // the fiscal year start month: 1 to 12; blank takes its default (1)
        String fiscalText = form == null || form.fiscalStartMonth() == null ? null : form.fiscalStartMonth().trim();
        if (fiscalText != null && !fiscalText.isEmpty() && (!fiscalText.matches("\\d{1,2}")
                || Integer.parseInt(fiscalText) < 1 || Integer.parseInt(fiscalText) > 12)) {
            throw new BadRequestResponse("The fiscal year start month is a whole number from 1 to 12");
        }
        Integer fiscalStartMonth = fiscalText == null ? null
                : fiscalText.isEmpty() ? DEFAULT_FISCAL_START_MONTH : Integer.valueOf(fiscalText);
        String termsText = form == null || form.terms() == null ? null : form.terms().trim();
        if (termsText != null && !termsText.isEmpty() && !TERMS.matcher(termsText).matches()) {
            throw new BadRequestResponse("Terms are a whole number of days, 0 or more");
        }
        String graceText = form == null || form.graceDays() == null ? null : form.graceDays().trim();
        if (graceText != null && !graceText.isEmpty() && !TERMS.matcher(graceText).matches()) {
            throw new BadRequestResponse("Grace days are a whole number of days, 0 or more, or blank for off");
        }
        Integer graceDays = graceText == null || graceText.isEmpty() ? null : Integer.valueOf(graceText);
        String escalateText = form == null || form.escalateAfter() == null ? null : form.escalateAfter().trim();
        if (escalateText != null && !escalateText.isEmpty() && !TERMS.matcher(escalateText).matches()) {
            throw new BadRequestResponse("An escalation gap is a whole number of days, 0 or more, or blank for off");
        }
        Integer escalateAfter = escalateText == null || escalateText.isEmpty() ? null : Integer.valueOf(escalateText);
        String scoreMidText = form == null || form.scoreMid() == null ? null : form.scoreMid().trim();
        if (scoreMidText != null && !scoreMidText.isEmpty() && !WHOLE.matcher(scoreMidText).matches()) {
            throw new BadRequestResponse("A mid score threshold is a whole number, or blank for none");
        }
        Integer scoreMid = scoreMidText == null || scoreMidText.isEmpty() ? null : Integer.valueOf(scoreMidText);
        String scoreHighText = form == null || form.scoreHigh() == null ? null : form.scoreHigh().trim();
        if (scoreHighText != null && !scoreHighText.isEmpty() && !WHOLE.matcher(scoreHighText).matches()) {
            throw new BadRequestResponse("A high score threshold is a whole number, or blank for none");
        }
        Integer scoreHigh = scoreHighText == null || scoreHighText.isEmpty() ? null : Integer.valueOf(scoreHighText);
        String scoreLogText = form == null || form.scoreLog() == null ? null : form.scoreLog().trim();
        if (scoreLogText != null && !scoreLogText.isEmpty() && !scoreLogText.equals("on")) {
            throw new BadRequestResponse("The score log is on, or blank for off");
        }
        String reviewSlaText = form == null || form.reviewSla() == null ? null : form.reviewSla().trim();
        if (reviewSlaText != null && !reviewSlaText.isEmpty() && !TERMS.matcher(reviewSlaText).matches()) {
            throw new BadRequestResponse("A review SLA is a whole number of days, 0 or more, or blank for none");
        }
        Integer reviewSla = reviewSlaText == null || reviewSlaText.isEmpty() ? null : Integer.valueOf(reviewSlaText);
        String maxOpenText = form == null || form.maxOpen() == null ? null : form.maxOpen().trim();
        if (maxOpenText != null && !maxOpenText.isEmpty() && !TERMS.matcher(maxOpenText).matches()) {
            throw new BadRequestResponse("A maximum of open claims is a whole number, 0 or more, or blank for none");
        }
        Integer maxOpen = maxOpenText == null || maxOpenText.isEmpty() ? null : Integer.valueOf(maxOpenText);
        String pendingSlaText = form == null || form.pendingSla() == null ? null : form.pendingSla().trim();
        if (pendingSlaText != null && !pendingSlaText.isEmpty() && !TERMS.matcher(pendingSlaText).matches()) {
            throw new BadRequestResponse("A pending SLA is a whole number of days, 0 or more, or blank for none");
        }
        Integer pendingSla = pendingSlaText == null || pendingSlaText.isEmpty() ? null : Integer.valueOf(pendingSlaText);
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
        String entryText = form == null || form.entryDate() == null ? null : form.entryDate().trim();
        LocalDate entryParsed = null;
        if (entryText != null && !entryText.isEmpty()) {
            try {
                entryParsed = LocalDate.parse(entryText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("An entry date is a date (YYYY-MM-DD), or blank for off");
            }
        }
        LocalDate entry = entryParsed;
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
        // each grade's grace to save, in grade order; null: blank, no grace
        Map<String, Integer> gradeGrace = new LinkedHashMap<>();
        Map<String, String> graceForm = form == null || form.gradeGrace() == null ? Map.of() : form.gradeGrace();
        for (String grade : graceForm.keySet()) {
            if (!GRADES.contains(grade)) {
                throw new BadRequestResponse("A grade is A, B or C");
            }
        }
        for (String grade : GRADES) {
            String text = graceForm.get(grade);
            if (text == null) {
                continue;
            }
            text = text.trim();
            if (!text.isEmpty() && !TERMS.matcher(text).matches()) {
                throw new BadRequestResponse("Grace for grade " + grade + " is a whole number of days, 0 or more, or blank");
            }
            gradeGrace.put(grade, text.isEmpty() ? null : Integer.valueOf(text));
        }
        // each grade's proof threshold to save, in grade order; null: blank, none (the sheet's applies)
        Map<String, BigDecimal> gradeThreshold = new LinkedHashMap<>();
        Map<String, String> thresholdForm = form == null || form.gradeProofThreshold() == null ? Map.of()
                : form.gradeProofThreshold();
        for (String grade : thresholdForm.keySet()) {
            if (!GRADES.contains(grade)) {
                throw new BadRequestResponse("A grade is A, B or C");
            }
        }
        for (String grade : GRADES) {
            String text = thresholdForm.get(grade);
            if (text == null) {
                continue;
            }
            text = text.trim();
            if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A proof threshold for grade " + grade
                        + " is an amount of 0.00 or more with up to two decimals, or blank");
            }
            gradeThreshold.put(grade, text.isEmpty() ? null : new BigDecimal(text).setScale(2));
        }
        // each grade's clerk limit to save, in grade order; null: blank, none (the sheet's applies)
        Map<String, BigDecimal> gradeLimit = new LinkedHashMap<>();
        Map<String, String> limitForm = form == null || form.gradeClerkLimit() == null ? Map.of()
                : form.gradeClerkLimit();
        for (String grade : limitForm.keySet()) {
            if (!GRADES.contains(grade)) {
                throw new BadRequestResponse("A grade is A, B or C");
            }
        }
        for (String grade : GRADES) {
            String text = limitForm.get(grade);
            if (text == null) {
                continue;
            }
            text = text.trim();
            if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A clerk limit for grade " + grade
                        + " is an amount of 0.00 or more with up to two decimals, or blank");
            }
            gradeLimit.put(grade, text.isEmpty() ? null : new BigDecimal(text).setScale(2));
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
        // each permission entry to save, in action order; "" is blank
        Map<String, String> permForm = form == null || form.permissions() == null ? Map.of() : form.permissions();
        for (String action : permForm.keySet()) {
            if (!PERMISSION_DEFAULTS.containsKey(action)) {
                throw new BadRequestResponse("An action is open, settle, void, reassign, close or reopen");
            }
        }
        Map<String, String> permissions = new LinkedHashMap<>();
        for (String action : PERMISSION_DEFAULTS.keySet()) {
            String text = permForm.get(action);
            if (text != null) {
                permissions.put(action, permissionValue(action, text));
            }
        }
        Map<String, String> fromForm = form == null || form.from() == null ? Map.of() : form.from();
        Map<String, LocalDate> fromGiven = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : fromForm.entrySet()) {
            String text = e.getValue() == null ? "" : e.getValue().trim();
            if (!DATED.contains(e.getKey()) && !e.getKey().startsWith("terms-") && !GRACE_KEYS.contains(e.getKey())
                    && !PROOF_THRESHOLD_KEYS.contains(e.getKey()) && !CLERK_LIMIT_KEYS.contains(e.getKey())) {
                throw new BadRequestResponse("Only a setting that carries a figure takes a from-date");
            }
            if (!text.isEmpty()) {
                try {
                    fromGiven.put(e.getKey(), LocalDate.parse(text));
                } catch (DateTimeParseException ex) {
                    throw new BadRequestResponse("A from-date is a date (YYYY-MM-DD), or blank for the sheet's today");
                }
            }
        }
        // the proof kinds: a comma separated list of receipt and photo, each once; blank: none
        String kindsText = form == null || form.proofKinds() == null ? null : form.proofKinds().trim();
        String kinds = kindsText == null ? null : proofKindsValue(kindsText);
        // the default grade: one of the grades, or blank (meaning A)
        String defaultGradeText = form == null || form.defaultGrade() == null ? null : form.defaultGrade().trim();
        if (defaultGradeText != null && !defaultGradeText.isEmpty() && !RetiredGrades.CODE.matcher(defaultGradeText).matches()) {
            throw new BadRequestResponse("A default grade is one of the sheet's grades, or blank for A");
        }
        String parentText = form == null || form.parent() == null ? null : form.parent().trim();
        if (parentText != null && parentText.equals(sheet)) {
            throw new BadRequestResponse("A sheet cannot be its own parent");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (defaultGradeText != null && !defaultGradeText.isEmpty()
                    && !RetiredGrades.all(c, sheet).contains(defaultGradeText)) {
                throw new BadRequestResponse("A default grade is one of the sheet's grades, or blank for A");
            }
            if (parentText != null && !parentText.isEmpty()) {
                if (!SheetController.exists(c, parentText)) {
                    throw new BadRequestResponse("The parent must be a sheet that exists");
                }
                if (SheetController.wouldCycle(c, sheet, parentText)) {
                    throw new BadRequestResponse("The parent cannot be a sheet that has this sheet as an ancestor");
                }
            }
            LocalDate today = SheetController.today(c, sheet);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            if (parentText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET parent_id = ? WHERE id = ?")) {
                    ps.setString(1, parentText.isEmpty() ? null : parentText);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=parent", "value=" + parentText);
            }
            if (limitText != null) {
                record(c, sheet, user, "clerk-limit", limit == null ? null : limit.toPlainString(), fromGiven, today);
            }
            for (Map.Entry<String, BigDecimal> e : gradeLimit.entrySet()) {
                record(c, sheet, user, "clerk-limit-" + e.getKey(),
                        e.getValue() == null ? null : e.getValue().toPlainString(), fromGiven, today);
            }
            if (floor != null) {
                record(c, sheet, user, "floor", floor.toPlainString(), fromGiven, today);
            }
            if (terms != null) {
                record(c, sheet, user, "terms", String.valueOf(terms), fromGiven, today);
            }
            for (Map.Entry<String, Integer> e : gradeTerms.entrySet()) {
                record(c, sheet, user, "terms-" + e.getKey(), e.getValue() == null ? null : String.valueOf(e.getValue()),
                        fromGiven, today);
            }
            for (Map.Entry<String, Integer> e : gradeGrace.entrySet()) {
                record(c, sheet, user, "grace-" + e.getKey(), e.getValue() == null ? null : String.valueOf(e.getValue()),
                        fromGiven, today);
            }
            if (latePct != null) {
                record(c, sheet, user, "late-pct", latePct.toPlainString(), fromGiven, today);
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
            if (entryText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET entry_date = ? WHERE id = ?")) {
                    ps.setDate(1, entry == null ? null : Date.valueOf(entry));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=entry-date",
                        "value=" + (entry == null ? "" : entry.toString()));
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
            if (graceText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET grace_days = ? WHERE id = ?")) {
                    if (graceDays == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, graceDays);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=grace-days",
                        "value=" + (graceDays == null ? "" : String.valueOf(graceDays)));
            }
            if (escalateText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET escalate_after = ? WHERE id = ?")) {
                    if (escalateAfter == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, escalateAfter);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=escalate-after",
                        "value=" + (escalateAfter == null ? "" : String.valueOf(escalateAfter)));
            }
            if (scoreMidText != null) {
                saveWhole(c, sheet, "score_mid", scoreMid);
                Audit.change("SETTING_CHANGED", sheet, user, "key=score-mid",
                        "value=" + (scoreMid == null ? "" : String.valueOf(scoreMid)));
            }
            if (scoreHighText != null) {
                saveWhole(c, sheet, "score_high", scoreHigh);
                Audit.change("SETTING_CHANGED", sheet, user, "key=score-high",
                        "value=" + (scoreHigh == null ? "" : String.valueOf(scoreHigh)));
            }
            if (scoreLogText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                    ps.setBoolean(1, !scoreLogText.isEmpty());
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=score-log", "value=" + scoreLogText);
            }
            if (reviewSlaText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET review_sla = ? WHERE id = ?")) {
                    if (reviewSla == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, reviewSla);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=review-sla",
                        "value=" + (reviewSla == null ? "" : String.valueOf(reviewSla)));
            }
            if (maxOpenText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET max_open = ? WHERE id = ?")) {
                    if (maxOpen == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, maxOpen);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=max-open",
                        "value=" + (maxOpen == null ? "" : String.valueOf(maxOpen)));
            }
            if (pendingSlaText != null) {
                saveWhole(c, sheet, "pending_sla", pendingSla);
                Audit.change("SETTING_CHANGED", sheet, user, "key=pending-sla",
                        "value=" + (pendingSla == null ? "" : String.valueOf(pendingSla)));
            }
            if (potText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, pot);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=pot",
                        "value=" + (pot == null ? "" : pot.toPlainString()));
            }
            if (alertText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, alertThreshold);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=alert-threshold",
                        "value=" + (alertThreshold == null ? "" : alertThreshold.toPlainString()));
            }
            if (kinds != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                    ps.setString(1, kinds.isEmpty() ? null : kinds);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=proof-kinds", "value=" + kinds);
            }
            if (defaultGradeText != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                    ps.setString(1, defaultGradeText.isEmpty() ? null : defaultGradeText);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=default-grade", "value=" + defaultGradeText);
            }
            if (fiscalStartMonth != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                    ps.setInt(1, fiscalStartMonth);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=fiscal-start-month", "value=" + fiscalStartMonth);
            }
            if (capText != null) {
                record(c, sheet, user, "cap", cap == null ? null : cap.toPlainString(), fromGiven, today);
            }
            if (thresholdText != null) {
                record(c, sheet, user, "proof-threshold", threshold == null ? null : threshold.toPlainString(),
                        fromGiven, today);
            }
            for (Map.Entry<String, BigDecimal> e : gradeThreshold.entrySet()) {
                record(c, sheet, user, "proof-threshold-" + e.getKey(),
                        e.getValue() == null ? null : e.getValue().toPlainString(), fromGiven, today);
            }
            if (noteThresholdText != null) {
                record(c, sheet, user, "note-threshold", noteThreshold == null ? null : noteThreshold.toPlainString(),
                        fromGiven, today);
            }
            if (reviewText != null) {
                record(c, sheet, user, "review-threshold",
                        reviewThreshold == null ? null : reviewThreshold.toPlainString(), fromGiven, today);
            }
            if (roundingText != null) {
                record(c, sheet, user, "rounding", roundingText.isEmpty() ? null : roundingText, fromGiven, today);
            }
            for (Map.Entry<String, String> e : permissions.entrySet()) {
                if (e.getValue().isEmpty()) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, e.getKey());
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = c.prepareStatement(
                            "MERGE INTO sheet_permission (sheet_id, action, roles) KEY (sheet_id, action) VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, e.getKey());
                        ps.setString(3, e.getValue());
                        ps.executeUpdate();
                    }
                }
                Audit.change("SETTING_CHANGED", sheet, user, "key=perm-" + e.getKey(), "value=" + e.getValue());
            }
            // the floor moves every live due, and with them the figures
            Rollup.audit(c, sheet, user, before);
            ctx.json(settings(c, sheet));
        });
    }

    /**
     * Record a dated setting's value (null: blank) from its from-date (the sheet's today when none was
     * given), replacing a value already recorded from that date, with its audit record.
     */
    private static void record(Connection c, String sheet, String user, String key, String value,
            Map<String, LocalDate> fromGiven, LocalDate today) throws SQLException {
        LocalDate given = fromGiven.get(key);
        LocalDate from = given != null ? given : today;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO setting_value (sheet_id, setting_key, from_date, setting) KEY (sheet_id, setting_key, from_date)"
                        + " VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, Date.valueOf(from));
            ps.setString(4, value);
            ps.executeUpdate();
        }
        History.setting(c, sheet, key, from, value);
        if (POLICY.contains(key)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting)"
                            + " SELECT ?, COALESCE(MAX(version), 0) + 1, ?, ?, ? FROM policy_version WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, key);
                ps.setDate(3, Date.valueOf(from));
                ps.setString(4, value);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
        }
        if (given != null) {
            Audit.change("SETTING_CHANGED", sheet, user, "key=" + key, "value=" + (value == null ? "" : value),
                    "from=" + given);
        } else {
            Audit.change("SETTING_CHANGED", sheet, user, "key=" + key, "value=" + (value == null ? "" : value));
        }
    }

    /** A dated setting's value recorded in force on a date: present with null for a blank; absent when none is recorded on or before it. */
    private static java.util.Optional<String> valueOn(Connection c, String sheet, String key, LocalDate date)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting FROM setting_value WHERE sheet_id = ? AND setting_key = ? AND from_date <= ?"
                        + " ORDER BY from_date DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return java.util.Optional.ofNullable(rs.getString(1));
            }
        }
    }

    private static BigDecimal moneyOn(Connection c, String sheet, String key, LocalDate date, BigDecimal start)
            throws SQLException {
        java.util.Optional<String> v = valueOn(c, sheet, key, date);
        if (v == null || v.isEmpty()) {
            return start;
        }
        return new BigDecimal(v.get()).setScale(2);
    }

    /** The floor in force on a date: no live due of a claim of that date is below it. */
    static BigDecimal floor(Connection c, String sheet, LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "floor", date, DEFAULT_FLOOR);
    }

    /** The late percent in force on a date: an overdue claim gains it of its figure at each 30-day boundary falling on that date. */
    static BigDecimal latePct(Connection c, String sheet, LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "late-pct", date, DEFAULT_LATE_PCT);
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

    /** The sheet's entry date, or null when it is off. */
    static LocalDate entryDateSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT entry_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The date a new claim given no date takes: the entry date while it is set, else the sheet's today. */
    static LocalDate claimDefaultDate(Connection c, String sheet) throws SQLException {
        LocalDate entry = entryDateSet(c, sheet);
        return entry != null ? entry : SheetController.today(c, sheet);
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

    /** The sheet's grace days, or null when they are off. */
    static Integer graceDays(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT grace_days FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** The sheet's fiscal year start month (1 to 12; 1 unless set). */
    static int fiscalStartMonth(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT fiscal_start_month FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : DEFAULT_FISCAL_START_MONTH;
            }
        }
    }

    /** Saves a whole-number, undated sheet setting into its column (null: blank). */
    private static void saveWhole(Connection c, String sheet, String column, Integer value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
            if (value == null) {
                ps.setNull(1, java.sql.Types.INTEGER);
            } else {
                ps.setInt(1, value);
            }
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
    }

    /** Whether the sheet's score log is on (not dated; a sheet never used is off). */
    static boolean scoreLog(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT score_log FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** A whole-number, undated sheet setting from its column, or null when it is blank. */
    private static Integer whole(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int v = rs.getInt(1);
                    return rs.wasNull() ? null : v;
                }
                return null;
            }
        }
    }

    /** The sheet's escalation gap in days, or null when it is off. */
    static Integer escalateAfter(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT escalate_after FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int v = rs.getInt(1);
                    return rs.wasNull() ? null : v;
                }
                return null;
            }
        }
    }

    /** The sheet's maximum of OPEN or PENDING claims per person, or null when there is none. */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        return whole(c, sheet, "max_open");
    }

    /** The sheet's review SLA in days, or null when there is none. */
    static Integer reviewSla(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT review_sla FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int v = rs.getInt(1);
                    return rs.wasNull() ? null : v;
                }
                return null;
            }
        }
    }

    /** A typed proof kinds list as stored: its kinds trimmed, without repeats, comma separated ("" for blank). */
    private static String proofKindsValue(String text) {
        if (text.isEmpty()) {
            return "";
        }
        List<String> kinds = new ArrayList<>();
        for (String part : text.split(",", -1)) {
            String kind = part.trim();
            if (!ClaimController.PROOF_KINDS.contains(kind)) {
                throw new BadRequestResponse("The proof kinds are a comma separated list of receipt and photo, or blank");
            }
            if (!kinds.contains(kind)) {
                kinds.add(kind);
            }
        }
        return String.join(",", kinds);
    }

    /** The sheet's default grade as set ("" when blank). */
    static String defaultGradeSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String v = rs.next() ? rs.getString(1) : null;
                return v == null ? "" : v;
            }
        }
    }

    /** The grade a person added without one is given: the sheet's default grade, A when blank. */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String set = defaultGradeSet(c, sheet);
        // a retired default grade falls back to A
        return set.isEmpty() || RetiredGrades.of(c, sheet).contains(set) ? "A" : set;
    }

    /** The sheet's proof kinds, in the order set (none: empty). */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_kinds FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String v = rs.next() ? rs.getString(1) : null;
                return v == null || v.isEmpty() ? List.of() : List.of(v.split(","));
            }
        }
    }

    /** The sheet's alert threshold, or null when it is off. */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBigDecimal(1) != null ? rs.getBigDecimal(1).setScale(2) : null;
            }
        }
    }

    /** The sheet's pot, or null when there is none. */
    static BigDecimal pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBigDecimal(1) != null ? rs.getBigDecimal(1).setScale(2) : null;
            }
        }
    }

    /** The sheet's policy date in force: as set, else the sheet's today. */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        LocalDate set = policyDateSet(c, sheet);
        return set != null ? set : SheetController.today(c, sheet);
    }

    /** The rounding mode in force on a date, or null when none is (blank or never set). */
    static RoundingMode roundingMode(Connection c, String sheet, LocalDate date) throws SQLException {
        java.util.Optional<String> v = valueOn(c, sheet, "rounding", date);
        return v == null || v.isEmpty() ? null : ROUNDING_MODES.get(v.get());
    }

    /** A stored rounding mode's value as a mode (null for none). */
    static RoundingMode roundingMode(String value) {
        return value == null ? null : ROUNDING_MODES.get(value);
    }

    /**
     * How a claim dated on a date rounds: by the rounding mode in force on that date; with none, half
     * up before the policy date, half to even on or after it.
     */
    static RoundingMode rounding(Connection c, String sheet, LocalDate claimDate) throws SQLException {
        RoundingMode set = roundingMode(c, sheet, claimDate);
        if (set != null) {
            return set;
        }
        return claimDate.isBefore(policyDate(c, sheet)) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN;
    }

    /** The sheet's terms in days in force on a date. */
    static int terms(Connection c, String sheet, LocalDate date) throws SQLException {
        java.util.Optional<String> v = valueOn(c, sheet, "terms", date);
        return v == null || v.isEmpty() ? DEFAULT_TERMS : Integer.parseInt(v.get());
    }

    /** A grade's own terms in force on a date, or null when it uses the sheet's terms. */
    static Integer gradeTerms(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        java.util.Optional<String> v = valueOn(c, sheet, "terms-" + grade, date);
        return v == null || v.isEmpty() ? null : Integer.valueOf(v.get());
    }

    /** The terms in days for a claim of this date of a person of this grade: the grade's own in force on the date, else the sheet's (also for a null grade). */
    static int termsFor(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        Integer own = grade == null ? null : gradeTerms(c, sheet, grade, date);
        return own != null ? own : terms(c, sheet, date);
    }

    /** A grade's grace in days in force on a date, or null when it has none. */
    static Integer gradeGrace(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        java.util.Optional<String> v = valueOn(c, sheet, "grace-" + grade, date);
        return v == null || v.isEmpty() ? null : Integer.valueOf(v.get());
    }

    /** The grace in days for a claim of this date of a person of this grade: the grade's in force on the date, else 0. */
    static int graceFor(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        Integer own = grade == null ? null : gradeGrace(c, sheet, grade, date);
        return own == null ? 0 : own;
    }

    /**
     * Before every change to a sheet: a viewer's request is refused (403) before it writes
     * anything. Reads pass, and so do the bulk actions, which answer a viewer with nothing done
     * and every selected item refused.
     */
    public static void refuseViewer(Context ctx) throws SQLException {
        if (ctx.method() == HandlerType.GET || ctx.method() == HandlerType.HEAD
                || ctx.method() == HandlerType.OPTIONS) {
            return;
        }
        String[] parts = ctx.path().split("/");
        // /api/sheets/{id}/...
        if (parts.length < 5) {
            return;
        }
        String last = parts[parts.length - 1];
        if (last.startsWith("bulk-")) {
            return;
        }
        // generating plans' claims changes nothing for a viewer: Plans.generate makes them no claim
        if (parts.length == 6 && parts[4].equals("plans") && last.equals("generate")) {
            return;
        }
        // generating monthly periods answers a viewer with none made: PeriodController.generate makes them none
        if (parts.length == 6 && parts[4].equals("periods") && last.equals("generate")) {
            return;
        }
        String sheet = URLDecoder.decode(parts[3], StandardCharsets.UTF_8).trim();
        String user = ctx.header("X-User");
        if (sheet.isEmpty() || user == null || user.isBlank()) {
            return;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            if (isViewer(c, sheet, user.trim())) {
                throw new ForbiddenResponse("A viewer may change nothing");
            }
        }
    }

    /** Whether the user is a viewer on the sheet: one who may change nothing. */
    static boolean isViewer(Connection c, String sheet, String user) throws SQLException {
        return roleOf(c, sheet, user).equals(VIEWER);
    }

    /** The role the user acts in on the sheet: steward while a delegation is in force on the sheet's today, else the role assigned. */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        if (Delegations.delegatorOf(c, sheet, user) != null) {
            return STEWARD;
        }
        return assignedRole(c, sheet, user);
    }

    /** The user's assigned role on the sheet: clerk unless set otherwise. */
    static String assignedRole(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : CLERK;
            }
        }
    }

    /** The cap in force on the sheet's today, or null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        return cap(c, sheet, SheetController.today(c, sheet));
    }

    /** The cap in force on a date, or null when there is none. */
    static BigDecimal cap(Connection c, String sheet, LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "cap", date, null);
    }

    /**
     * A person's cap: the one in force on the date of their latest claim that counts (the sheet's
     * today when none counts); null when there is none. A person's due-total is at most it.
     */
    static BigDecimal capFor(Connection c, String sheet, LocalDate latestClaim) throws SQLException {
        return cap(c, sheet, latestClaim != null ? latestClaim : SheetController.today(c, sheet));
    }

    /**
     * The policy versions, oldest first, one line each: its number, its from-date (start when it holds from
     * always), the setting it changed with its value, and how many of the sheet's claims it is the policy
     * version of (a claim's policy version: how many versions hold from on or before its date).
     */
    public static void policyLines(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            List<String[]> versions = new ArrayList<>();
            List<LocalDate> froms = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version, setting_key, from_date, setting FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Date from = rs.getDate(3);
                        String value = rs.getString(4);
                        versions.add(new String[] { String.valueOf(rs.getInt(1)),
                                from == null ? "start" : from.toLocalDate().toString(),
                                rs.getString(2) + "=" + (value == null ? "" : value) });
                        froms.add(from == null ? null : from.toLocalDate());
                    }
                }
            }
            int[] counts = new int[versions.size() + 1];
            try (PreparedStatement ps = c.prepareStatement("SELECT claim_date FROM claim WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LocalDate date = rs.getDate(1).toLocalDate();
                        int on = 0;
                        for (LocalDate from : froms) {
                            if (from == null || !from.isAfter(date)) on++;
                        }
                        counts[on]++;
                    }
                }
            }
            List<String> out = new ArrayList<>();
            for (int i = 0; i < versions.size(); i++) {
                String[] v = versions.get(i);
                out.add(v[0] + " " + v[1] + " " + v[2] + " " + counts[i + 1]);
            }
            ctx.json(out);
        }
    }

    /** The policy versions, in the order made. */
    static List<PolicyVersion> policyVersions(Connection c, String sheet) throws SQLException {
        List<PolicyVersion> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version, setting_key, from_date, setting FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    String value = rs.getString(4);
                    out.add(new PolicyVersion(rs.getInt(1), rs.getString(2), from == null ? null : from.toLocalDate().toString(),
                            value == null ? "" : value));
                }
            }
        }
        return out;
    }

    /** A due-total held to the sheet's cap; n/a (null) is not capped. */
    static BigDecimal capped(Connection c, String sheet, BigDecimal dueTotal) throws SQLException {
        if (dueTotal == null) {
            return null;
        }
        return capped(dueTotal, cap(c, sheet), BigDecimal.ZERO);
    }

    /**
     * A due-total held to the cap less the person's cut total (not below 0.00): the cap covers the
     * due-total and the cut total together. n/a (null) is not capped, nor is anything with no cap.
     */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap, BigDecimal cut) {
        if (dueTotal == null || cap == null) {
            return dueTotal;
        }
        BigDecimal room = cap.subtract(cut == null ? BigDecimal.ZERO : cut).max(BigDecimal.ZERO).setScale(2);
        return dueTotal.compareTo(room) > 0 ? room : dueTotal;
    }

    /** The proof threshold in force on a date, or null when there is none. */
    static BigDecimal proofThreshold(Connection c, String sheet, LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "proof-threshold", date, null);
    }

    /** A grade's own proof threshold in force on a date, or null when it has none. */
    static BigDecimal gradeProofThreshold(Connection c, String sheet, String grade, LocalDate date)
            throws SQLException {
        return moneyOn(c, sheet, "proof-threshold-" + grade, date, null);
    }

    /**
     * The proof threshold for a claim of this date of a person of this grade: the grade's own in force on
     * the date when one is set, else the sheet's in force on it (also for a null grade); null when none.
     */
    static BigDecimal proofThresholdFor(Connection c, String sheet, String grade, LocalDate date)
            throws SQLException {
        BigDecimal own = grade == null ? null : gradeProofThreshold(c, sheet, grade, date);
        return own != null ? own : proofThreshold(c, sheet, date);
    }

    /** The note threshold in force on a date, or null when there is none. */
    static BigDecimal noteThreshold(Connection c, String sheet, LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "note-threshold", date, null);
    }

    /** The review threshold in force on a date, or null when there is none. */
    static BigDecimal reviewThreshold(Connection c, String sheet, LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "review-threshold", date, null);
    }

    /** The clerk limit in force on the sheet's today, or null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        return moneyOn(c, sheet, "clerk-limit", SheetController.today(c, sheet), null);
    }

    /** A grade's own clerk limit in force on a date, or null when it has none. */
    static BigDecimal gradeClerkLimit(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "clerk-limit-" + grade, date, null);
    }

    /**
     * The clerk limit for a claim of a date of a person of a grade: the grade's own in force on the
     * claim's date when set, else the sheet's in force on it; null when there is none.
     */
    static BigDecimal clerkLimitFor(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        BigDecimal own = grade == null ? null : gradeClerkLimit(c, sheet, grade, date);
        return own != null ? own : moneyOn(c, sheet, "clerk-limit", date, null);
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
        LocalDate entry = entryDateSet(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        BigDecimal cap = cap(c, sheet);
        BigDecimal threshold = proofThreshold(c, sheet, today);
        BigDecimal noteThreshold = noteThreshold(c, sheet, today);
        BigDecimal reviewThreshold = reviewThreshold(c, sheet, today);
        Integer grace = graceDays(c, sheet);
        Integer escalate = escalateAfter(c, sheet);
        Integer scoreMid = whole(c, sheet, "score_mid");
        Integer scoreHigh = whole(c, sheet, "score_high");
        Integer reviewSla = reviewSla(c, sheet);
        Integer maxOpen = maxOpen(c, sheet);
        Integer pendingSla = whole(c, sheet, "pending_sla");
        BigDecimal pot = pot(c, sheet);
        BigDecimal alertThreshold = alertThreshold(c, sheet);
        String parent = SheetController.parent(c, sheet);
        Map<String, String> gradeTerms = new LinkedHashMap<>();
        for (String grade : GRADES) {
            Integer own = gradeTerms(c, sheet, grade, today);
            gradeTerms.put(grade, own != null ? String.valueOf(own) : "");
        }
        Map<String, String> gradeGrace = new LinkedHashMap<>();
        for (String grade : GRADES) {
            Integer own = gradeGrace(c, sheet, grade, today);
            gradeGrace.put(grade, own != null ? String.valueOf(own) : "");
        }
        Map<String, String> gradeThreshold = new LinkedHashMap<>();
        for (String grade : GRADES) {
            BigDecimal own = gradeProofThreshold(c, sheet, grade, today);
            gradeThreshold.put(grade, own != null ? own.toPlainString() : "");
        }
        Map<String, String> gradeLimit = new LinkedHashMap<>();
        for (String grade : GRADES) {
            BigDecimal own = gradeClerkLimit(c, sheet, grade, today);
            gradeLimit.put(grade, own != null ? own.setScale(2).toPlainString() : "");
        }
        Map<String, String> permissions = new LinkedHashMap<>();
        for (String action : PERMISSION_DEFAULTS.keySet()) {
            permissions.put(action, permissionSet(c, sheet, action));
        }
        return new Settings(roles, limit == null ? null : limit.setScale(2).toPlainString(),
                floor(c, sheet, today).toPlainString(), terms(c, sheet, today),
                latePct(c, sheet, today).toPlainString(), policy == null ? "" : policy.toString(),
                numbering == null ? "" : numbering.toString(), gradeTerms,
                cap == null ? "" : cap.toPlainString(), history(c, sheet),
                threshold == null ? "" : threshold.toPlainString(), permissions,
                grace == null ? "" : String.valueOf(grace),
                noteThreshold == null ? "" : noteThreshold.toPlainString(),
                entry == null ? "" : entry.toString(), gradeGrace, gradeThreshold,
                pot == null ? "" : pot.toPlainString(), parent == null ? "" : parent, fiscalStartMonth(c, sheet),
                alertThreshold == null ? "" : alertThreshold.toPlainString(),
                roundingName(roundingMode(c, sheet, today)),
                reviewThreshold == null ? "" : reviewThreshold.toPlainString(),
                escalate == null ? "" : String.valueOf(escalate),
                reviewSla == null ? "" : String.valueOf(reviewSla),
                String.join(",", proofKinds(c, sheet)), defaultGradeSet(c, sheet), gradeLimit,
                scoreMid == null ? "" : String.valueOf(scoreMid),
                scoreHigh == null ? "" : String.valueOf(scoreHigh), scoreLog(c, sheet) ? "on" : "",
                maxOpen == null ? "" : String.valueOf(maxOpen),
                pendingSla == null ? "" : String.valueOf(pendingSla), policyVersions(c, sheet));
    }

    private static String roundingName(RoundingMode mode) {
        return mode == RoundingMode.HALF_UP ? "half-up" : mode == RoundingMode.HALF_EVEN ? "half-even" : "";
    }

    /** Every dated setting's recorded values, by key, oldest from-date first. */
    private static Map<String, List<DatedValue>> history(Connection c, String sheet) throws SQLException {
        Map<String, List<DatedValue>> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting FROM setting_value WHERE sheet_id = ? ORDER BY setting_key, from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                            .add(new DatedValue(rs.getDate(2).toLocalDate().toString(), rs.getString(3)));
                }
            }
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
