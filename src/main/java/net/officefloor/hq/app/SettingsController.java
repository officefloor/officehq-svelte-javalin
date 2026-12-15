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
 * claim's live due can be (starts at 1.00), and the terms, the number of business days after its date a claim is
 * due by (starts at 14), and the late percent, the percent of its figure an overdue claim gains for
 * every full 30 days it is overdue (starts at 0.00), and the policy date (blank: the sheet's today), which
 * decides how a claim's live figures round: half up for a claim dated before it, half to even on or after,
 * and the period numbering from (blank: off), from which on a claim opened is numbered within its period.
 */
public final class SettingsController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    /** A viewer sees every screen and figure and can change nothing. */
    public static final String VIEWER = "viewer";
    /** A restricted user sees on the people list only their own person and the people of their crews; otherwise acts as a clerk. */
    public static final String RESTRICTED = "restricted";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
    /** The roles the permission matrix may name: a viewer may take no action. */
    private static final Set<String> PERM_ROLE_NAMES = Set.of(CLERK, STEWARD);
    static final String CLERK_LIMIT = "clerk-limit";
    /** The key prefix of a grade's clerk limit: clerk-limit-A, -B, -C (dated; blank: the sheet's limit). */
    static final String CLERK_LIMIT_PREFIX = "clerk-limit-";
    static final String FLOOR = "floor";
    /** The cap: the most a person's due-total can be (blank: none). */
    static final String CAP = "cap";
    /** The proof threshold: a claim whose due is above the one in force on its date needs a proof to be settled (blank: none). */
    static final String PROOF_THRESHOLD = "proof-threshold";
    /** The note threshold: a claim whose due is above the one in force on its date cannot be opened with an empty note (blank: none). */
    static final String NOTE_THRESHOLD = "note-threshold";
    /** The review threshold: a claim whose due is above the one in force on its date goes to REVIEW when opened (blank: none). */
    static final String REVIEW_THRESHOLD = "review-threshold";
    static final String TERMS = "terms";
    /** The key prefix of a grade's own terms: terms-A, terms-B, terms-C. */
    static final String TERMS_PREFIX = "terms-";
    /** The key prefix of a grade's grace days: grace-A, grace-B, grace-C (dated; blank: none). A claim of that grade on its
     *  date is overdue, and gathers its late charge, only from its due-by plus them. */
    static final String GRACE_PREFIX = "grace-";

    /** The key prefix of a grade's proof threshold: proof-threshold-A, -B, -C (dated; blank: the sheet's threshold). */
    static final String PROOF_THRESHOLD_PREFIX = "proof-threshold-";
    static final List<String> GRADES = GradeController.BUILT_IN;
    static final String LATE_PCT = "late-pct";
    static final String POLICY_DATE = "policy-date";
    /** The rounding mode: half-up or half-even (dated; blank: none). A claim whose rounding date has one in force
     *  rounds its live figures by it; with none, by the policy date. */
    static final String ROUNDING = "rounding";
    static final Set<String> ROUNDINGS = Set.of("half-up", "half-even");
    static final String PERIOD_NUMBERING_FROM = "period-numbering-from";
    /** The entry date: while set, the default date of a new claim instead of the sheet's today (blank: off; undated). */
    static final String ENTRY_DATE = "entry-date";
    static final String POT = "pot";
    /** The alert threshold: a person whose due-total crosses above it is audited with an ALERT (blank: off; undated). */
    static final String ALERT_THRESHOLD = "alert-threshold";
    /** The parent sheet: whose rates a grade takes when the sheet has none in force (blank: none; undated). */
    static final String PARENT = "parent";
    /** The grace days: a period whose to-date plus them is before a new today is closed then (blank: off; undated). */
    static final String GRACE_DAYS = "grace-days";
    /** The escalation gap in days: a reminder at least this long after the previous one escalates the claim (blank: off; undated). */
    static final String ESCALATE_AFTER = "escalate-after";
    /** The score thresholds for a person's band (blank: no band; whole numbers; undated). */
    static final String SCORE_MID = "score-mid";
    static final String SCORE_HIGH = "score-high";
    /** The score log switch (on, or blank: off; undated): while on, changing today audits each person's score. */
    static final String SCORE_LOG = "score-log";
    private static final java.util.regex.Pattern WHOLE = java.util.regex.Pattern.compile("-?\\d{1,9}");
    /** The review SLA in days: a REVIEW claim whose review day plus them is before the sheet's today is late (blank: none; undated). */
    static final String REVIEW_SLA = "review-sla";
    static final String PENDING_SLA = "pending-sla";
    /** The maximum of OPEN and PENDING claims a person may have: opening one more is refused (blank: none; undated). */
    static final String MAX_OPEN = "max-open";
    /** The proof kinds: a comma separated list of the kinds a claim above the proof threshold needs a proof of each of
     *  before it can be settled or approved (blank: none; undated). */
    static final String PROOF_KINDS = "proof-kinds";
    static final String DEFAULT_GRADE = "default-grade";
    /** The fiscal year start month: 1 to 12 (1 unless set; undated). */
    static final String FISCAL_START_MONTH = "fiscal-start-month";
    private static final Pattern MONTH = Pattern.compile("\\d{1,2}");
    /** The key prefix of the permission matrix: perm-open, perm-settle, ... (undated). */
    static final String PERM_PREFIX = "perm-";
    static final String PERM_OPEN = "open";
    static final String PERM_SETTLE = "settle";
    static final String PERM_VOID = "void";
    static final String PERM_REASSIGN = "reassign";
    static final String PERM_CLOSE = "close";
    static final String PERM_REOPEN = "reopen";
    static final String PERM_TODAY = "today";
    /** The actions of the permission matrix, each with its standing rule: the roles that may take it while its entry is blank. */
    static final Map<String, List<String>> PERM_DEFAULTS = orderedDefaults();
    private static final Pattern DAYS = Pattern.compile("\\d{1,4}");
    private static final Pattern LIMIT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");

    private SettingsController() {
    }

    private static Map<String, List<String>> orderedDefaults() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put(PERM_OPEN, List.of(CLERK, STEWARD));
        m.put(PERM_SETTLE, List.of(CLERK, STEWARD));
        m.put(PERM_VOID, List.of(CLERK, STEWARD));
        m.put(PERM_REASSIGN, List.of(STEWARD));
        m.put(PERM_CLOSE, List.of(CLERK, STEWARD));
        m.put(PERM_REOPEN, List.of(STEWARD));
        m.put(PERM_TODAY, List.of(CLERK, STEWARD));
        return java.util.Collections.unmodifiableMap(m);
    }

    record Role(String user, String role) {
    }

    /**
     * The settings as the screen shows them: those in force on the sheet's today — the clerk limit (two decimals, or
     * null), the floor, the cap, the terms (days), the late percent — the undated ones, the roles set, each grade's terms
     * in force today, and the floor's and the late percent's values by from-date (a claim takes those in force on its date).
     */
    record Settings(String clerkLimit, String floor, String cap, String terms, String latePct, String policyDate, String periodNumberingFrom, List<Role> roles,
            Map<String, String> gradeTerms, Map<String, String> gradeGrace, Map<String, List<DatedSettings.Entry>> gradeGraceDated,
            List<DatedSettings.Entry> floorDated, List<DatedSettings.Entry> latePctDated,
            String proofThreshold, List<DatedSettings.Entry> proofThresholdDated, Map<String, String> permissions,
            String graceDays, List<DelegationController.Delegation> delegations,
            String noteThreshold, List<DatedSettings.Entry> noteThresholdDated, String entryDate,
            Map<String, String> gradeProofThreshold, Map<String, List<DatedSettings.Entry>> gradeProofThresholdDated,
            String pot, String parent, String fiscalStartMonth, String alertThreshold,
            String rounding, List<DatedSettings.Entry> roundingDated,
            String reviewThreshold, List<DatedSettings.Entry> reviewThresholdDated, String escalateAfter, String reviewSla, String proofKinds,
            String defaultGrade, Map<String, String> gradeClerkLimit, String scoreMid, String scoreHigh, String scoreLog, String maxOpen, String pendingSla,
            List<DatedSettings.Entry> capDated, int policyVersion, List<String> policyVersions,
            List<DatedSettings.Version> policyVersionLines) {
    }

    record SetRole(String sheet, String user, String name, String role) {
    }

    record SetSetting(String sheet, String user, String key, String value, String from) {
    }

    /** The answer to a save: the value saved, its from-date (null for an undated setting) and the value in force on the sheet's today. */
    record Saved(String sheet, String user, String key, String value, String from, String current) {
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
            DatedSettings dated = DatedSettings.of(c, sheet);
            List<String> grades = GradeController.of(sheet);
            LocalDate today = dated.today();
            BigDecimal limit = dated.clerkLimitToday();
            BigDecimal cap = dated.capToday();
            BigDecimal threshold = dated.proofThresholdToday();
            BigDecimal noteThreshold = dated.noteThresholdOn(today);
            BigDecimal reviewThreshold = dated.reviewThresholdOn(today);
            ctx.json(new Settings(limit == null ? null : ClaimController.money(limit),
                    ClaimController.money(dated.floorOn(today)),
                    cap == null ? null : ClaimController.money(cap), String.valueOf(dated.termsOn(today)),
                    ClaimController.money(dated.latePctOn(today)), policyDate(c, sheet), periodNumberingFrom(c, sheet), roles,
                    gradeTerms(dated, grades), gradeGrace(dated, grades), gradeGraceDated(dated, grades), dated.series(FLOOR, "1.00"), dated.series(LATE_PCT, "0.00"),
                    threshold == null ? null : ClaimController.money(threshold), dated.series(PROOF_THRESHOLD, ""),
                    permissions(c, sheet), graceDaysText(c, sheet), DelegationController.list(c, sheet),
                    noteThreshold == null ? null : ClaimController.money(noteThreshold), dated.series(NOTE_THRESHOLD, ""), entryDate(c, sheet),
                    gradeProofThreshold(dated, grades), gradeSeries(dated, grades, PROOF_THRESHOLD_PREFIX), pot(c, sheet),
                    parent(c, sheet), String.valueOf(fiscalStartMonth(c, sheet)), alertThreshold(c, sheet),
                    dated.on(ROUNDING, today), dated.series(ROUNDING, ""),
                    reviewThreshold == null ? null : ClaimController.money(reviewThreshold), dated.series(REVIEW_THRESHOLD, ""), escalateAfterText(c, sheet), reviewSlaText(c, sheet),
                    String.join(",", proofKinds(c, sheet)), defaultGradeText(c, sheet), gradeOwn(dated, grades, CLERK_LIMIT_PREFIX),
                    scoreText(c, sheet, "score_mid"), scoreText(c, sheet, "score_high"),
                    scoreLog(c, sheet) ? "on" : "", maxOpenText(c, sheet), slaText(c, sheet, "pending_sla"),
                    dated.series(CAP, ""), dated.policyVersion(), dated.policyVersions(), dated.policyVersionLines()));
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
            throw new BadRequestResponse("The role must be clerk, steward, viewer or restricted");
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
     * POST /api/settings {sheet, user, key, value, from} -> {key, value, from, current}. The policy date and the
     * period numbering from are undated. Every other setting carries a figure and is recorded from a from-date
     * (blank: the sheet's today), keeping the values already recorded; a save from a from-date already recorded
     * replaces that value. The clerk limit, the cap and a grade's terms may be blank (none); the floor, the late
     * percent and the terms may not. A change that moves due-totals audits how it moved the figures.
     */
    public static void setSetting(Context ctx) throws SQLException {
        SetSetting body = ctx.bodyAsClass(SetSetting.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String key = trimmed(body.key());
        String text = trimmed(body.value());
        if (POLICY_DATE.equals(key)) {
            setPolicyDate(ctx, sheet, user, text);
            return;
        }
        if (PERIOD_NUMBERING_FROM.equals(key)) {
            setPeriodNumberingFrom(ctx, sheet, user, text);
            return;
        }
        if (ENTRY_DATE.equals(key)) {
            setEntryDate(ctx, sheet, user, text);
            return;
        }
        if (ALERT_THRESHOLD.equals(key)) {
            setAlertThreshold(ctx, sheet, user, text);
            return;
        }
        if (POT.equals(key)) {
            setPot(ctx, sheet, user, text);
            return;
        }
        if (PARENT.equals(key)) {
            setParent(ctx, sheet, user, text);
            return;
        }
        if (FISCAL_START_MONTH.equals(key)) {
            setFiscalStartMonth(ctx, sheet, user, text);
            return;
        }
        if (GRACE_DAYS.equals(key)) {
            setGraceDays(ctx, sheet, user, text);
            return;
        }
        if (ESCALATE_AFTER.equals(key)) {
            setEscalateAfter(ctx, sheet, user, text);
            return;
        }
        if (SCORE_MID.equals(key) || SCORE_HIGH.equals(key)) {
            setScoreThreshold(ctx, sheet, user, key, text);
            return;
        }
        if (SCORE_LOG.equals(key)) {
            setScoreLog(ctx, sheet, user, text);
            return;
        }
        if (PROOF_KINDS.equals(key)) {
            setProofKinds(ctx, sheet, user, text);
            return;
        }
        if (DEFAULT_GRADE.equals(key)) {
            setDefaultGrade(ctx, sheet, user, text);
            return;
        }
        if (REVIEW_SLA.equals(key)) {
            setReviewSla(ctx, sheet, user, text);
            return;
        }
        if (PENDING_SLA.equals(key)) {
            setSla(ctx, sheet, user, text, PENDING_SLA, "pending_sla", "pending SLA");
            return;
        }
        if (MAX_OPEN.equals(key)) {
            setMaxOpen(ctx, sheet, user, text);
            return;
        }
        if (key.startsWith(PERM_PREFIX) && PERM_DEFAULTS.containsKey(key.substring(PERM_PREFIX.length()))) {
            setPermission(ctx, sheet, user, key, text);
            return;
        }
        List<String> grades = GradeController.of(sheet);
        boolean gradeTerms = key.startsWith(TERMS_PREFIX) && grades.contains(key.substring(TERMS_PREFIX.length()));
        boolean gradeGrace = key.startsWith(GRACE_PREFIX) && grades.contains(key.substring(GRACE_PREFIX.length()));
        boolean gradeProof = key.startsWith(PROOF_THRESHOLD_PREFIX) && grades.contains(key.substring(PROOF_THRESHOLD_PREFIX.length()));
        boolean gradeClerk = key.startsWith(CLERK_LIMIT_PREFIX) && grades.contains(key.substring(CLERK_LIMIT_PREFIX.length()));
        if (!gradeTerms && !gradeGrace && !gradeProof && !gradeClerk && !CLERK_LIMIT.equals(key) && !FLOOR.equals(key) && !CAP.equals(key) && !TERMS.equals(key)
                && !LATE_PCT.equals(key) && !PROOF_THRESHOLD.equals(key) && !NOTE_THRESHOLD.equals(key) && !REVIEW_THRESHOLD.equals(key) && !ROUNDING.equals(key)) {
            throw new NotFoundResponse("No such setting");
        }
        String shown;
        if (ROUNDING.equals(key)) {
            if (!text.isEmpty() && !ROUNDINGS.contains(text)) {
                throw new BadRequestResponse("The rounding must be half-up or half-even, or blank");
            }
            shown = text;
        } else if (gradeTerms || TERMS.equals(key)) {
            if (text.isEmpty() ? TERMS.equals(key) : !DAYS.matcher(text).matches()) {
                throw new BadRequestResponse("The terms must be a whole number of days, 0 or more"
                        + (gradeTerms ? ", or blank" : ""));
            }
            shown = text.isEmpty() ? "" : String.valueOf(Integer.parseInt(text));
        } else if (gradeGrace) {
            if (!text.isEmpty() && !DAYS.matcher(text).matches()) {
                throw new BadRequestResponse("The grace days must be a whole number of days, 0 or more, or blank");
            }
            shown = text.isEmpty() ? "" : String.valueOf(Integer.parseInt(text));
        } else if (text.isEmpty()) {
            if (FLOOR.equals(key) || LATE_PCT.equals(key)) {
                throw new BadRequestResponse("The " + key + " must be 0.00 or more with up to two decimals");
            }
            shown = "";
        } else {
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("The " + key + " must be 0.00 or more with up to two decimals");
            }
            shown = ClaimController.money(new BigDecimal(text).setScale(2));
        }
        String fromText = trimmed(body.from());
        LocalDate given = null;
        if (!fromText.isEmpty()) {
            try {
                given = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be a date (YYYY-MM-DD) or blank");
            }
        }
        LocalDate from = given != null ? given : SheetController.today(sheet); // the sheet must exist
        String current;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            DatedSettings.record(c, sheet, key, from, shown);
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key + " value=" + shown
                    + (given == null ? "" : " from=" + given));
            // The terms fix the due-by only of claims created later, so they move no figure the rollup audits.
            // Nor do the proof, note and review thresholds: they only decide how a claim may be settled or opened.
            if (!gradeTerms && !TERMS.equals(key) && !PROOF_THRESHOLD.equals(key) && !NOTE_THRESHOLD.equals(key)
                    && !REVIEW_THRESHOLD.equals(key) && !gradeProof) {
                rollup.audit(c, sheet, user);
            }
            DatedSettings dated = DatedSettings.of(c, sheet);
            current = switch (key) {
                case FLOOR -> ClaimController.money(dated.floorOn(dated.today()));
                case LATE_PCT -> ClaimController.money(dated.latePctOn(dated.today()));
                case TERMS -> String.valueOf(dated.termsOn(dated.today()));
                default -> dated.on(key, dated.today());
            };
            c.commit();
        }
        ctx.json(new Saved(sheet, user, key, shown.isEmpty() ? null : shown, from.toString(), current));
    }

    /** Each grade's own terms in days in force on the sheet's today, by grade; a grade using the sheet's terms is absent. */
    static Map<String, String> gradeTerms(DatedSettings dated, List<String> grades) {
        Map<String, String> terms = new LinkedHashMap<>();
        for (String g : grades) {
            String v = dated.gradeTermsOn(g, dated.today());
            if (v != null) {
                terms.put(g, v);
            }
        }
        return terms;
    }

    /** Each grade's grace days in force on the sheet's today, by grade; a grade with none is absent. */
    static Map<String, String> gradeGrace(DatedSettings dated, List<String> grades) {
        Map<String, String> grace = new LinkedHashMap<>();
        for (String g : grades) {
            Integer v = dated.graceOf(g, dated.today());
            if (v != null) {
                grace.put(g, String.valueOf(v));
            }
        }
        return grace;
    }

    /** Each grade's own proof threshold in force on the sheet's today, by grade; a grade using the sheet's is absent. */
    static Map<String, String> gradeProofThreshold(DatedSettings dated, List<String> grades) {
        Map<String, String> thresholds = new LinkedHashMap<>();
        for (String g : grades) {
            String v = dated.on(PROOF_THRESHOLD_PREFIX + g, dated.today());
            if (v != null && !v.isEmpty()) {
                thresholds.put(g, v);
            }
        }
        return thresholds;
    }

    /** Each grade's own value of the setting {@code prefix}+grade in force on the sheet's today, by grade; a grade with none is absent. */
    static Map<String, String> gradeOwn(DatedSettings dated, List<String> grades, String prefix) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String g : grades) {
            String v = dated.on(prefix + g, dated.today());
            if (v != null && !v.isEmpty()) {
                values.put(g, v);
            }
        }
        return values;
    }

    /** Each grade's values of the setting {@code prefix}+grade by from-date; a blank value means none. */
    static Map<String, List<DatedSettings.Entry>> gradeSeries(DatedSettings dated, List<String> grades, String prefix) {
        Map<String, List<DatedSettings.Entry>> series = new LinkedHashMap<>();
        for (String g : grades) {
            series.put(g, dated.series(prefix + g, ""));
        }
        return series;
    }

    /** Each grade's grace days by from-date (a claim takes those in force on its date); a blank value means none. */
    static Map<String, List<DatedSettings.Entry>> gradeGraceDated(DatedSettings dated, List<String> grades) {
        Map<String, List<DatedSettings.Entry>> series = new LinkedHashMap<>();
        for (String g : grades) {
            series.put(g, dated.series(GRACE_PREFIX + g, ""));
        }
        return series;
    }

    /**
     * The due-by of a claim created now for the person dated {@code date}: the terms-th business day after
     * its date (see {@link HolidayController#businessDaysAfter}), by the first of the person's own terms, the terms of the grade they had on the sheet's today, and the sheet's terms, each as
     * they stand on the sheet's today (the day the claim is created). It is fixed when the claim is created.
     */
    static LocalDate dueBy(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return HolidayController.dueBy(c, sheet, date, terms(c, sheet, personId, date));
    }

    /**
     * The terms (business days) a claim created now for the person dated {@code date} is fixed with: the first
     * of the person's own terms, the terms of the grade they have on the sheet's today, and the sheet's terms, each
     * looked up on the sheet's today (the day the claim is created), not on its date. They are
     * kept with the claim, so its due-by can be worked out again when a holiday is added.
     */
    static int terms(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        // The terms in force on the day the claim is created (the sheet's today), not on the claim's date.
        DatedSettings dated = DatedSettings.of(c, sheet);
        LocalDate created = dated.today();
        Integer own = PersonController.termsOn(c, personId, sheet, created);
        if (own != null) {
            return own;
        }
        Grades grades = Grades.of(c, personId, sheet);
        String grade = grades == null ? null : grades.on(created);
        return dated.termsOf(grade, created);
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
        ctx.json(new SetSetting(sheet, user, POLICY_DATE, shown, null));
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
        ctx.json(new SetSetting(sheet, user, PERIOD_NUMBERING_FROM, shown, null));
    }

    /**
     * Sets the entry date: a date (YYYY-MM-DD), or blank for off. It only changes the date a claim created
     * later takes by default, so it moves no figure the rollup audits.
     */
    private static void setEntryDate(Context ctx, String sheet, String user, String text) throws SQLException {
        LocalDate date = null;
        if (!text.isEmpty()) {
            try {
                date = LocalDate.parse(text);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The entry date must be a date (YYYY-MM-DD) or blank");
            }
        }
        String shown = date == null ? "" : date.toString();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET entry_date = ? WHERE id = ?")) {
                ps.setDate(1, date == null ? null : Date.valueOf(date));
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + ENTRY_DATE + " value=" + shown);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, ENTRY_DATE, shown, null));
    }

    /**
     * Sets the pot: an amount of at most two decimals, or blank for none. It is not dated; it only moves the
     * cuts a balanced pool's members show, and with them the cap a person's due-total is held to (the cap less
     * their cut total), which the rollup audits.
     */
    private static void setPot(Context ctx, String sheet, String user, String text) throws SQLException {
        BigDecimal pot = null;
        if (!text.isEmpty()) {
            if (!text.matches("\\d{1,15}(\\.\\d{1,2})?")) {
                throw new BadRequestResponse("The pot must be an amount of at most two decimals, or blank");
            }
            pot = new BigDecimal(text).setScale(2);
        }
        String shown = pot == null ? "" : ClaimController.money(pot);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                ps.setBigDecimal(1, pot);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + POT + " value=" + shown);
            rollup.audit(c, sheet, user);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, POT, shown, null));
    }

    /**
     * Sets the parent sheet (blank: none). It must be a sheet that exists, not the sheet itself, nor one that has
     * this sheet as an ancestor. It moves the rates grades take, so it audits how it moved the figures.
     */
    private static void setParent(Context ctx, String sheet, String user, String text) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            if (!text.isEmpty()) {
                if (text.equals(sheet)) {
                    throw new BadRequestResponse("A sheet cannot be its own parent");
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                    ps.setString(1, text);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("The parent must be a sheet that exists");
                        }
                    }
                }
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (String at = text; at != null && seen.add(at); at = Rollup.parentOf(c, at)) {
                    if (at.equals(sheet)) {
                        throw new BadRequestResponse("The parent cannot be a sheet that has this sheet as an ancestor");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET parent_id = ? WHERE id = ?")) {
                ps.setString(1, text.isEmpty() ? null : text);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + PARENT + " value=" + text);
            rollup.audit(c, sheet, user);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, PARENT, text, null));
    }

    /** The sheet's parent sheet id, as named now in the store even in an as-of view (it is not dated); null when none. */
    static String parent(Connection c, String sheet) throws SQLException {
        if (!Database.usingScratch()) {
            return Rollup.parentOf(c, sheet);
        }
        try (Connection store = Database.store().getConnection()) {
            return Rollup.parentOf(store, sheet);
        }
    }

    /**
     * Sets the alert threshold: an amount of at most two decimals, or blank for off. It is not dated and moves no
     * figure the rollup audits; it only decides which later crossings write an ALERT.
     */
    private static void setAlertThreshold(Context ctx, String sheet, String user, String text) throws SQLException {
        BigDecimal threshold = null;
        if (!text.isEmpty()) {
            if (!text.matches("\\d{1,15}(\\.\\d{1,2})?")) {
                throw new BadRequestResponse("The alert threshold must be an amount of at most two decimals, or blank");
            }
            threshold = new BigDecimal(text).setScale(2);
        }
        String shown = threshold == null ? "" : ClaimController.money(threshold);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                ps.setBigDecimal(1, threshold);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + ALERT_THRESHOLD + " value=" + shown);
            c.commit();
        }
        ctx.json(new SetSetting(sheet, user, ALERT_THRESHOLD, shown, null));
    }

    /** The sheet's alert threshold (two decimals); null when it is off. */
    static String alertThreshold(Connection c, String sheet) throws SQLException {
        BigDecimal d = Rollup.alertThreshold(c, sheet);
        return d == null ? null : ClaimController.money(d);
    }

    /** The sheet's pot (two decimals); null when there is none. */
    static String pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal d = rs.next() ? rs.getBigDecimal(1) : null;
                return d == null ? null : ClaimController.money(d);
            }
        }
    }

    /** The sheet's entry date as set (YYYY-MM-DD); blank when it is off. */
    static String entryDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT entry_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? "" : d.toLocalDate().toString();
            }
        }
    }

    /**
     * Sets the grace days: a whole number of days, 0 or more, or blank for off. It is not dated; it takes
     * effect at the next change of the sheet's today, so it moves no figure the rollup audits.
     */
    private static void setGraceDays(Context ctx, String sheet, String user, String text) throws SQLException {
        if (!text.isEmpty() && !DAYS.matcher(text).matches()) {
            throw new BadRequestResponse("The grace days must be a whole number of days, 0 or more, or blank");
        }
        Integer days = text.isEmpty() ? null : Integer.parseInt(text);
        String shown = days == null ? "" : String.valueOf(days);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET grace_days = ? WHERE id = ?")) {
                if (days == null) {
                    ps.setNull(1, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(1, days);
                }
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + GRACE_DAYS + " value=" + shown);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, GRACE_DAYS, shown.isEmpty() ? null : shown, null, shown));
    }

    /**
     * Sets the fiscal year start month: a whole month 1 to 12. It is not dated, and moves no figure the rollup
     * audits; anything else is refused (400).
     */
    private static void setFiscalStartMonth(Context ctx, String sheet, String user, String text) throws SQLException {
        int month = MONTH.matcher(text).matches() ? Integer.parseInt(text) : 0;
        if (month < 1 || month > 12) {
            throw new BadRequestResponse("The fiscal year start month must be a month 1 to 12");
        }
        String shown = String.valueOf(month);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                ps.setInt(1, month);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + FISCAL_START_MONTH + " value=" + shown);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, FISCAL_START_MONTH, shown, null, shown));
    }

    /** The sheet's fiscal year start month, 1 to 12 (1 for a sheet not found). */
    static int fiscalStartMonth(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT fiscal_start_month FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 1;
            }
        }
    }

    /**
     * Sets the escalation gap: a whole number of days, 0 or more, or blank for off. It is not dated, and moves no
     * figure the rollup audits.
     */
    private static void setEscalateAfter(Context ctx, String sheet, String user, String text) throws SQLException {
        if (!text.isEmpty() && !DAYS.matcher(text).matches()) {
            throw new BadRequestResponse("The escalation gap must be a whole number of days, 0 or more, or blank");
        }
        Integer days = text.isEmpty() ? null : Integer.parseInt(text);
        String shown = days == null ? "" : String.valueOf(days);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET escalate_after = ? WHERE id = ?")) {
                if (days == null) {
                    ps.setNull(1, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(1, days);
                }
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + ESCALATE_AFTER + " value=" + shown);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, ESCALATE_AFTER, shown.isEmpty() ? null : shown, null, shown));
    }

    /**
     * Sets the review SLA: a whole number of days, 0 or more, or blank for none. It is not dated, and moves no
     * figure the rollup audits.
     */
    private static void setReviewSla(Context ctx, String sheet, String user, String text) throws SQLException {
        setSla(ctx, sheet, user, text, REVIEW_SLA, "review_sla", "review SLA");
    }

    /**
     * Sets an SLA held in the sheet's column: a whole number of days, 0 or more, or blank for none. It is not
     * dated, and moves no figure the rollup audits.
     */
    private static void setSla(Context ctx, String sheet, String user, String text, String key, String column, String label) throws SQLException {
        if (!text.isEmpty() && !DAYS.matcher(text).matches()) {
            throw new BadRequestResponse("The " + label + " must be a whole number of days, 0 or more, or blank");
        }
        Integer days = text.isEmpty() ? null : Integer.parseInt(text);
        String shown = days == null ? "" : String.valueOf(days);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                if (days == null) {
                    ps.setNull(1, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(1, days);
                }
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key + " value=" + shown);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, key, shown.isEmpty() ? null : shown, null, shown));
    }

    private static void setProofKinds(Context ctx, String sheet, String user, String text) throws SQLException {
        List<String> kinds = new ArrayList<>();
        if (!text.isEmpty()) {
            for (String part : text.split(",", -1)) {
                String k = part.trim();
                if (!ClaimController.PROOF_KINDS.contains(k)) {
                    throw new BadRequestResponse("The proof kinds must be a comma separated list of receipt and photo, or blank");
                }
                if (!kinds.contains(k)) {
                    kinds.add(k);
                }
            }
        }
        String shown = String.join(",", kinds);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                ps.setString(1, shown.isEmpty() ? null : shown);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + PROOF_KINDS + " value=" + shown);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, PROOF_KINDS, shown.isEmpty() ? null : shown, null, shown));
    }

    private static void setDefaultGrade(Context ctx, String sheet, String user, String text) throws SQLException {
        List<String> grades = GradeController.of(sheet);
        if (!text.isEmpty() && !grades.contains(text)) {
            throw new BadRequestResponse("The default grade must be one of " + String.join(", ", grades) + ", or blank for A");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                ps.setString(1, text.isEmpty() ? null : text);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + DEFAULT_GRADE + " value=" + text);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, DEFAULT_GRADE, text.isEmpty() ? null : text, null, text));
    }

    /** The sheet's default grade as set: a grade, or blank when none is set (A applies). */
    private static String defaultGradeText(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String v = rs.next() ? rs.getString(1) : null;
                return v == null ? "" : v;
            }
        }
    }

    /** The grade a new person is given when none is chosen: the sheet's default grade, A when none is set. */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String v = defaultGradeText(c, sheet);
        // a retired default grade cannot be chosen for a new person: A stands in for it
        return v.isEmpty() || GradeController.retired(c, sheet).contains(v) ? "A" : v;
    }

    /** The sheet's proof kinds, in the order set; empty when there are none. */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_kinds FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String v = rs.next() ? rs.getString(1) : null;
                return v == null || v.isEmpty() ? List.of() : List.of(v.split(","));
            }
        }
    }

    /**
     * Sets the maximum of open claims per person: a whole number, 0 or more, or blank for none. It is not dated,
     * and moves no figure the rollup audits.
     */
    private static void setMaxOpen(Context ctx, String sheet, String user, String text) throws SQLException {
        if (!text.isEmpty() && !DAYS.matcher(text).matches()) {
            throw new BadRequestResponse("The maximum of open claims must be a whole number, 0 or more, or blank");
        }
        Integer max = text.isEmpty() ? null : Integer.parseInt(text);
        String shown = max == null ? "" : String.valueOf(max);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET max_open = ? WHERE id = ?")) {
                if (max == null) {
                    ps.setNull(1, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(1, max);
                }
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + MAX_OPEN + " value=" + shown);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, MAX_OPEN, shown.isEmpty() ? null : shown, null, shown));
    }

    /** The sheet's maximum of open claims per person, or null when there is none. */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT max_open FROM sheet WHERE id = ?")) {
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

    private static String maxOpenText(Connection c, String sheet) throws SQLException {
        Integer max = maxOpen(c, sheet);
        return max == null ? "" : String.valueOf(max);
    }

    /** The sheet's review SLA as text: whole days, or blank when there is none. */
    private static String reviewSlaText(Connection c, String sheet) throws SQLException {
        return slaText(c, sheet, "review_sla");
    }

    /** An SLA held in the sheet's column as text: whole days, or blank when there is none. */
    private static String slaText(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return "";
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? "" : String.valueOf(v);
            }
        }
    }

    /**
     * Sets a score threshold (score-mid or score-high): a whole number, or blank for none. It is not dated, and
     * moves no figure the rollup audits.
     */
    private static void setScoreThreshold(Context ctx, String sheet, String user, String key, String text) throws SQLException {
        if (!text.isEmpty() && !WHOLE.matcher(text).matches()) {
            throw new BadRequestResponse("A score threshold must be a whole number, or blank");
        }
        Integer value = text.isEmpty() ? null : Integer.parseInt(text);
        String shown = value == null ? "" : String.valueOf(value);
        String column = SCORE_MID.equals(key) ? "score_mid" : "score_high";
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                if (value == null) {
                    ps.setNull(1, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(1, value);
                }
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key + " value=" + shown);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, key, shown.isEmpty() ? null : shown, null, shown));
    }

    /** Sets the score log switch: "on", or blank for off. It is not dated, and moves no figure the rollup audits. */
    private static void setScoreLog(Context ctx, String sheet, String user, String text) throws SQLException {
        if (!text.isEmpty() && !text.equals("on")) {
            throw new BadRequestResponse("The score log is on, or blank");
        }
        boolean on = text.equals("on");
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                ps.setBoolean(1, on);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + SCORE_LOG + " value=" + text);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, SCORE_LOG, on ? "on" : null, null, text));
    }

    /** Whether the sheet's score log is on; a sheet that does not exist has it off. */
    static boolean scoreLog(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT score_log FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** A score threshold column's value as shown: blank when it is not set. */
    private static String scoreText(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return "";
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? "" : String.valueOf(v);
            }
        }
    }

    /** The sheet's escalation gap in days; null when it is off. */
    static Integer escalateAfter(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT escalate_after FROM sheet WHERE id = ?")) {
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

    private static String escalateAfterText(Connection c, String sheet) throws SQLException {
        Integer d = escalateAfter(c, sheet);
        return d == null ? "" : String.valueOf(d);
    }

    /** The sheet's grace days; null when they are off. */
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

    private static String graceDaysText(Connection c, String sheet) throws SQLException {
        Integer d = graceDays(c, sheet);
        return d == null ? "" : String.valueOf(d);
    }

    /**
     * Sets an entry of the permission matrix: a comma separated list of roles (clerk, steward) that may take
     * the action, or blank for its standing rule. It is not dated, and moves no figure the rollup audits.
     */
    private static void setPermission(Context ctx, String sheet, String user, String key, String text) throws SQLException {
        String action = key.substring(PERM_PREFIX.length());
        List<String> roles = new ArrayList<>();
        if (!text.isEmpty()) {
            for (String part : text.split(",", -1)) {
                String role = part.trim();
                if (!PERM_ROLE_NAMES.contains(role)) {
                    throw new BadRequestResponse("The roles must be a comma separated list of clerk and steward, or blank");
                }
                if (!roles.contains(role)) {
                    roles.add(role);
                }
            }
        }
        String shown = String.join(",", roles);
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (shown.isEmpty()) {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, action);
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO sheet_permission (sheet_id, action, roles) KEY (sheet_id, action) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, action);
                    ps.setString(3, shown);
                    ps.executeUpdate();
                }
            }
            Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key + " value=" + shown);
            c.commit();
        }
        ctx.json(new Saved(sheet, user, key, shown.isEmpty() ? null : shown, null, shown));
    }

    /** The permission matrix entries set on the sheet, by action; an action absent keeps its standing rule. */
    static Map<String, String> permissions(Connection c, String sheet) throws SQLException {
        Map<String, String> set = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT action, roles FROM sheet_permission WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    set.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        Map<String, String> ordered = new LinkedHashMap<>();
        for (String action : PERM_DEFAULTS.keySet()) {
            if (set.containsKey(action)) {
                ordered.put(action, set.get(action));
            }
        }
        return ordered;
    }

    /** Whether the role {@code user} holds on the sheet may take {@code action}, by the sheet's permission matrix. */
    static boolean allowed(Connection c, String sheet, String user, String action) throws SQLException {
        List<String> roles = PERM_DEFAULTS.get(action);
        try (PreparedStatement ps = c.prepareStatement("SELECT roles FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, action);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    roles = List.of(rs.getString(1).split(","));
                }
            }
        }
        String role = roleOf(c, sheet, user);
        // A restricted user takes actions as a clerk does: the role narrows only what the people list shows.
        return roles.contains(RESTRICTED.equals(role) ? CLERK : role);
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

    /**
     * The role {@code name} acts in on the sheet: a steward while a delegation of the steward role to
     * them holds the sheet's today, else the role they hold.
     */
    static String roleOf(Connection c, String sheet, String name) throws SQLException {
        if (DelegationController.delegator(c, sheet, name) != null) {
            return STEWARD;
        }
        return storedRoleOf(c, sheet, name);
    }

    /** The role {@code name} holds on the sheet: clerk unless set otherwise. */
    static String storedRoleOf(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : CLERK;
            }
        }
    }

    /** Whether {@code name} is a viewer on the sheet: one who may change nothing. */
    static boolean isViewer(String sheet, String name) throws SQLException {
        if (sheet == null || name == null || sheet.isBlank() || name.isBlank()) {
            return false;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            return VIEWER.equals(roleOf(c, sheet.trim(), name.trim()));
        }
    }

    /**
     * Before every change: a viewer may change nothing, so a POST by a viewer is refused (409) before it
     * writes anything. Signing in and loading a sheet change nothing and pass; a bulk action, and generating
     * plans or periods, go through and refuse each item themselves.
     */
    public static void refuseViewer(io.javalin.http.Context ctx) throws SQLException {
        if (!"POST".equals(ctx.method().name())) {
            return;
        }
        String path = ctx.path();
        if (path.equals("/api/signin") || path.equals("/api/sheets/load") || path.startsWith("/api/claims/bulk-") || path.equals("/api/people/bulk-grade") || path.equals("/api/people/bulk-retire") || path.equals("/api/people/bulk-hold") || path.equals("/api/plans/generate") || path.equals("/api/periods/generate")) {
            return;
        }
        Map<?, ?> body;
        try {
            body = ctx.bodyAsClass(Map.class);
        } catch (RuntimeException e) {
            return; // the handler refuses a malformed body itself
        }
        if (body == null) {
            return;
        }
        Object sheet = body.get("sheet");
        if (sheet == null) {
            sheet = body.get("id");
        }
        Object user = body.get("user");
        if (sheet instanceof String s && user instanceof String u && isViewer(s, u)) {
            throw new io.javalin.http.ConflictResponse("A viewer may change nothing");
        }
    }

    /** The sheet's clerk limit in force on its today; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        return DatedSettings.of(c, sheet).clerkLimitToday();
    }

    /**
     * The clerk limit in force for a claim of the person {@code personId} dated {@code date}: the own limit of their
     * grade on that date in force on it when one is set, else the sheet's in force on it; null when there is none.
     */
    static BigDecimal clerkLimit(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        DatedSettings dated = DatedSettings.of(c, sheet);
        Grades grades = Grades.of(c, personId, sheet);
        return dated.clerkLimitOf(grades == null ? null : grades.on(date), date);
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
