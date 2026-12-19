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
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.Set;
import java.util.TreeSet;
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
 * none when blank) and the proof threshold (a claim whose due is above the one in force on its date
 * cannot be settled or approved while it has no proofs, two decimals; none when blank; a grade may
 * have its own, which for a claim whose person has that grade on the claim's date is the one in
 * force when it has one in force then, else the sheet's) and the note
 * threshold (a claim whose due is above the one in force on its date cannot be opened while its note
 * is empty, two decimals; none when blank) and the review threshold (dated, like the floor: a claim
 * whose due is above the one in force on its date goes to REVIEW when opened instead of OPEN, for a
 * steward to review; two decimals; none when blank) and the
 * permission matrix (for each of open, settle, void, reassign, close, reopen and today, the roles that may
 * take it, a comma separated list; blank keeps the standing rule, see {@link #STANDING}; not dated)
 * and the grace days (a whole number of days; when the sheet's today is changed, every open period
 * whose to-date plus them is before the new today is closed; off when blank; not dated) and the
 * grace per grade (a grade's grace days: a claim whose person has that grade in force on the claim's
 * date, while a grace is in force on that date, is overdue only once its due-by plus them is before
 * the sheet's today, and its late charge's 30-day boundaries count from there; none when blank).
 *
 * The settings that carry a figure (the clerk limit, the floor, the terms, the late percent, the terms
 * per grade, the grace per grade and the cap) are dated: each save records its value from a from-date (the sheet's today
 * by default) in sheet_setting, keeping the values already recorded. A claim's floor, late percent
 * and the terms that fix its due-by are those in force on its date; the clerk limit and the cap
 * those in force on the claim's date too (a person's cap: the one on the date of their latest claim that
 * counts). The clerk limit per grade (clerk-limit-A, -B, -C; blank for
 * none) is dated too: a claim's clerk limit is its person's grade's (the grade on the sheet's today)
 * in force on the claim's date when one is set, else the sheet's. The policy settings (the rounding
 * mode, the floor, the cap, the terms, the late percent and the clerk limit) are versioned together:
 * every save of one is a new policy version (see {@link #policyVersions}). The policy date and the period numbering from are not dated.
 *
 * The parent (not dated) is the id of another sheet, one that has been loaded, whose rates a grade with
 * no rate in force on a date here falls back on, then its parent's and so on up to
 * {@link #PARENT_LEVELS} levels up (see RateController); blank for none. A sheet cannot be its own
 * parent, nor name a sheet that has it as an ancestor.
 *
 * The alert threshold (two decimals; off when blank; not dated): a change that takes a person's
 * due-total from at or below it (or no due-total) to above it is followed by an ALERT line (see Rollup).
 *
 * The escalation gap (escalate-after; a whole number of days; off when blank; not dated): reminding
 * a claim whose previous reminder was at least that many days before the sheet's today writes an
 * ESCALATE line after its REMIND, once per claim ever (see ClaimController#remind).
 *
 * The review SLA (review-sla; a whole number of days; none when blank; not dated): a REVIEW claim
 * whose review day (the sheet's today when it went to REVIEW) plus it is before the sheet's today is
 * review-late.
 *
 * The pending SLA (pending-sla; a whole number of days; none when blank; not dated): a PENDING claim
 * whose pending day (the sheet's today when it last went to PENDING) plus it is before the sheet's
 * today is pending-late.
 *
 * The maximum open claims (max-open; a whole number, 0 or more; none when blank; not dated):
 * opening a claim (alone, by the bulk button or by a paste) is refused while its person already has
 * that many OPEN or PENDING claims (see ClaimController#requireUnderMaxOpen).
 *
 * The score thresholds (score-mid and score-high; whole numbers, may be negative; none when blank;
 * not dated): while both are set each person shows a band — HIGH when their score is at or above the
 * high threshold, MID when at or above the mid one, else LOW.
 *
 * The score log (score-log; on or blank; not dated): while on, changing the sheet's today writes a
 * SCORE line per person, in list order, with their score on the day being left, ahead of the
 * SNAPSHOT lines (see SheetController#setToday).
 *
 * The rounding mode (dated, like the floor): half-up or half-even, blank for none. A claim whose date has
 * one in force rounds every live figure by it; one with none in force on its date rounds by the policy date.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    static final String VIEWER = "viewer";
    /** A restricted user lists only its own person and the people of its crews; in every rule it is a clerk. */
    static final String RESTRICTED = "restricted";
    /** The roles a permission may name. */
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    /** The roles a user name may be given; a viewer sees everything and may change nothing. */
    private static final Set<String> ASSIGNABLE = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
    /** The actions of the permission matrix, in the order they are audited. */
    static final List<String> ACTIONS = List.of("open", "settle", "void", "reassign", "close", "reopen", "today");
    /** The standing rule: the roles that may take an action whose permission is blank. */
    private static final Map<String, String> STANDING = Map.of("open", "clerk,steward", "settle", "clerk,steward",
            "void", "clerk,steward", "close", "clerk,steward", "reassign", "steward", "reopen", "steward",
            "today", "clerk,steward");
    /** The rounding modes a sheet may have in force (blank: none, then the policy date decides). */
    static final String HALF_UP = "half-up";
    static final String HALF_EVEN = "half-even";
    private static final Set<String> ROUNDING_MODES = Set.of(HALF_UP, HALF_EVEN);
    private static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");
    private static final int DEFAULT_TERMS = 14;
    private static final BigDecimal DEFAULT_LATE_PCT = new BigDecimal("0.00");
    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");
    private static final Pattern WHOLE = Pattern.compile("-?\\d{1,9}");
    private static final Pattern LIMIT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");
    /** How many levels up a grade's rate is looked for: the parent, its parent and its parent's parent. */
    static final int PARENT_LEVELS = 3;
    /** Held while a parent is saved, so two saves at once cannot together make a loop of parents. */
    private static final Object PARENT_LOCK = new Object();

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
            String policyDate, String periodNumberingFrom, Map<String, Integer> gradeTerms, String cap,
            List<DatedValue> floorDated, List<DatedValue> latePctDated, String proofThreshold,
            Map<String, String> permissions, Integer graceDays, String noteThreshold, String entryDate,
            Map<String, Integer> gradeGrace, Map<String, String> gradeProofThreshold, String pot, String parent,
            int fiscalStartMonth, String alertThreshold, String rounding, List<DatedValue> roundingDated, String reviewThreshold,
            Integer escalateAfter, Integer reviewSla, String proofKinds, String defaultGrade,
            Map<String, String> gradeClerkLimit, Integer scoreMid, Integer scoreHigh, String scoreLog,
            Integer maxOpen, Integer pendingSla, List<String> policyVersions, List<DatedValue> capDated) {
    }

    /** The request body of a role set. */
    public record RoleBody(String user, String role) {
    }

    /**
     * The request body of a settings save. A missing key leaves that setting as it is; a blank clerk
     * limit means no limit, a blank floor the default 1.00 and blank terms the default 14 days
     * and a blank late percent the default 0.00 and a blank policy date none (the sheet's today).
     * A dated setting (all but the policy date and the period numbering from) is recorded from its
     * from-date (YYYY-MM-DD); a missing or blank from-date means the sheet's today.
     */
    public record SettingsBody(String clerkLimit, String floor, String terms, String latePct, String policyDate,
            String periodNumberingFrom, Map<String, String> gradeTerms, String cap, String clerkLimitFrom,
            String floorFrom, String termsFrom, String latePctFrom, Map<String, String> gradeTermsFrom,
            String capFrom, String proofThreshold, String proofThresholdFrom, Map<String, String> permissions,
            String graceDays, String noteThreshold, String noteThresholdFrom, String entryDate,
            Map<String, String> gradeGrace, Map<String, String> gradeGraceFrom,
            Map<String, String> gradeProofThreshold, Map<String, String> gradeProofThresholdFrom, String pot,
            String parent, String fiscalStartMonth, String alertThreshold, String rounding, String roundingFrom,
            String reviewThreshold, String reviewThresholdFrom, String escalateAfter, String reviewSla,
            String proofKinds, String defaultGrade, Map<String, String> gradeClerkLimit,
            Map<String, String> gradeClerkLimitFrom, String scoreMid, String scoreHigh, String scoreLog,
            String maxOpen, String pendingSla) {
    }

    /** GET /api/sheets/{id}/settings — the sheet's roles and clerk limit. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(settings(c, sheet));
        }
    }

    /**
     * GET /api/sheets/{id}/role — the signed-in user's role on the sheet, a delegation in force on
     * the sheet's today counted: as it stood at the end of the as-of date when one is given.
     */
    public static void myRole(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(Map.of("role", roleOf(c, sheet, user)));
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
        if (!ASSIGNABLE.contains(role)) {
            throw new BadRequestResponse("the role must be clerk, steward, viewer or restricted");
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

    /** POST /api/sheets/{id}/settings — save the settings the body has, each dated ones from its from-date. */
    public static void save(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        SettingsBody body = ctx.bodyAsClass(SettingsBody.class);
        if (body == null) {
            body = new SettingsBody(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        }
        // The dated settings to record, in the order they are audited: key, value as stored, typed from-date.
        List<String[]> dated = new ArrayList<>();
        if (body.clerkLimit() != null) {
            BigDecimal limit = amount(body.clerkLimit(), null, "clerk limit");
            dated.add(new String[] {"clerk-limit", limit == null ? "" : limit.toPlainString(), body.clerkLimitFrom()});
        }
        if (body.gradeClerkLimit() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeClerkLimit()).entrySet()) {
                GradeController.requireCode(e.getKey());
                if (e.getValue() != null) {
                    BigDecimal limit = amount(e.getValue(), null, "clerk limit for grade " + e.getKey());
                    String from = body.gradeClerkLimitFrom() == null ? null : body.gradeClerkLimitFrom().get(e.getKey());
                    dated.add(new String[] {"clerk-limit-" + e.getKey(), limit == null ? "" : limit.toPlainString(), from});
                }
            }
        }
        if (body.floor() != null) {
            dated.add(new String[] {"floor", amount(body.floor(), DEFAULT_FLOOR, "floor").toPlainString(), body.floorFrom()});
        }
        if (body.terms() != null) {
            dated.add(new String[] {"terms", String.valueOf(days(body.terms())), body.termsFrom()});
        }
        if (body.latePct() != null) {
            dated.add(new String[] {"late-pct", percent(body.latePct()).toPlainString(), body.latePctFrom()});
        }
        boolean setPolicyDate = body.policyDate() != null;
        LocalDate policyDate = setPolicyDate ? date(body.policyDate(), "policy date") : null;
        boolean setNumberingFrom = body.periodNumberingFrom() != null;
        LocalDate numberingFrom = setNumberingFrom ? date(body.periodNumberingFrom(), "period numbering from") : null;
        List<String[]> datedAfter = new ArrayList<>(); // audited after the undated ones
        if (body.gradeTerms() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeTerms()).entrySet()) {
                GradeController.requireCode(e.getKey());
                if (e.getValue() != null) {
                    String days = e.getValue().trim().isEmpty() ? "" : String.valueOf(days(e.getValue()));
                    String from = body.gradeTermsFrom() == null ? null : body.gradeTermsFrom().get(e.getKey());
                    datedAfter.add(new String[] {"terms-" + e.getKey(), days, from});
                }
            }
        }
        if (body.cap() != null) {
            BigDecimal cap = amount(body.cap(), null, "cap");
            datedAfter.add(new String[] {"cap", cap == null ? "" : cap.toPlainString(), body.capFrom()});
        }
        if (body.proofThreshold() != null) {
            BigDecimal threshold = amount(body.proofThreshold(), null, "proof threshold");
            datedAfter.add(new String[] {"proof-threshold", threshold == null ? "" : threshold.toPlainString(),
                    body.proofThresholdFrom()});
        }
        if (body.gradeProofThreshold() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeProofThreshold()).entrySet()) {
                GradeController.requireCode(e.getKey());
                if (e.getValue() != null) {
                    BigDecimal threshold = amount(e.getValue(), null, "proof threshold for grade " + e.getKey());
                    String from = body.gradeProofThresholdFrom() == null ? null
                            : body.gradeProofThresholdFrom().get(e.getKey());
                    datedAfter.add(new String[] {"proof-threshold-" + e.getKey(),
                            threshold == null ? "" : threshold.toPlainString(), from});
                }
            }
        }
        if (body.noteThreshold() != null) {
            BigDecimal threshold = amount(body.noteThreshold(), null, "note threshold");
            datedAfter.add(new String[] {"note-threshold", threshold == null ? "" : threshold.toPlainString(),
                    body.noteThresholdFrom()});
        }
        if (body.reviewThreshold() != null) {
            BigDecimal threshold = amount(body.reviewThreshold(), null, "review threshold");
            datedAfter.add(new String[] {"review-threshold", threshold == null ? "" : threshold.toPlainString(),
                    body.reviewThresholdFrom()});
        }
        if (body.gradeGrace() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeGrace()).entrySet()) {
                GradeController.requireCode(e.getKey());
                if (e.getValue() != null) {
                    String raw = e.getValue().trim();
                    if (!raw.isEmpty() && !DAYS.matcher(raw).matches()) {
                        throw new BadRequestResponse("the grace for grade " + e.getKey()
                                + " must be a whole number of days, 0 or more, or blank");
                    }
                    String days = raw.isEmpty() ? "" : String.valueOf(Integer.parseInt(raw));
                    String from = body.gradeGraceFrom() == null ? null : body.gradeGraceFrom().get(e.getKey());
                    datedAfter.add(new String[] {"grace-" + e.getKey(), days, from});
                }
            }
        }
        if (body.rounding() != null) {
            String mode = body.rounding().trim();
            if (!mode.isEmpty() && !ROUNDING_MODES.contains(mode)) {
                throw new BadRequestResponse("the rounding mode must be half-up or half-even, or blank for none");
            }
            datedAfter.add(new String[] {"rounding", mode, body.roundingFrom()});
        }
        // The permissions to save, by action in the matrix's order: the roles as stored ('' for the standing rule).
        Map<String, String> perms = new java.util.LinkedHashMap<>();
        if (body.permissions() != null) {
            for (String action : body.permissions().keySet()) {
                if (!ACTIONS.contains(action)) {
                    throw new BadRequestResponse("the action must be one of " + String.join(", ", ACTIONS));
                }
            }
            for (String action : ACTIONS) {
                String typed = body.permissions().get(action);
                if (typed != null) {
                    perms.put(action, roles(typed));
                }
            }
        }
        boolean setGraceDays = body.graceDays() != null;
        Integer graceDays = null;
        if (setGraceDays && !body.graceDays().trim().isEmpty()) {
            if (!DAYS.matcher(body.graceDays().trim()).matches()) {
                throw new BadRequestResponse("the grace days must be a whole number of days, 0 or more, or blank");
            }
            graceDays = Integer.parseInt(body.graceDays().trim());
        }
        boolean setEscalate = body.escalateAfter() != null;
        Integer escalateAfter = null;
        if (setEscalate && !body.escalateAfter().trim().isEmpty()) {
            if (!DAYS.matcher(body.escalateAfter().trim()).matches()) {
                throw new BadRequestResponse("the escalation gap must be a whole number of days, 0 or more, or blank");
            }
            escalateAfter = Integer.parseInt(body.escalateAfter().trim());
        }
        boolean setReviewSla = body.reviewSla() != null;
        Integer reviewSla = null;
        if (setReviewSla && !body.reviewSla().trim().isEmpty()) {
            if (!DAYS.matcher(body.reviewSla().trim()).matches()) {
                throw new BadRequestResponse("the review SLA must be a whole number of days, 0 or more, or blank");
            }
            reviewSla = Integer.parseInt(body.reviewSla().trim());
        }
        pendingSlaOf(body.pendingSla()); // refuses a pending SLA that is not a whole number before anything is written
        scoreThreshold(body.scoreMid(), "mid"); // refuses a threshold that is not a whole number before anything is written
        scoreThreshold(body.scoreHigh(), "high");
        maxOpenOf(body.maxOpen()); // refuses a maximum that is not a whole number before anything is written
        scoreLogOf(body.scoreLog()); // refuses anything but on or blank before anything is written
        boolean setFiscalStart = body.fiscalStartMonth() != null;
        int fiscalStart = 1;
        if (setFiscalStart && !body.fiscalStartMonth().trim().isEmpty()) {
            String raw = body.fiscalStartMonth().trim();
            if (!raw.matches("[0-9]{1,2}") || Integer.parseInt(raw) < 1 || Integer.parseInt(raw) > 12) {
                throw new BadRequestResponse("the fiscal year start month must be a month, 1 to 12, or blank for 1");
            }
            fiscalStart = Integer.parseInt(raw);
        }
        boolean setEntryDate = body.entryDate() != null;
        if (body.proofKinds() != null) {
            proofKindsOf(body.proofKinds()); // refuses an unknown kind before anything is written
        }
        if (body.defaultGrade() != null) {
            defaultGradeOf(body.defaultGrade()); // refuses a grade that is not one before anything is written
        }
        boolean setPot = body.pot() != null;
        BigDecimal pot = setPot ? amount(body.pot(), null, "pot") : null;
        LocalDate entryDate = setEntryDate ? date(body.entryDate(), "entry date") : null;
        boolean setAlert = body.alertThreshold() != null;
        BigDecimal alert = setAlert ? amount(body.alertThreshold(), null, "alert threshold") : null;
        boolean setParent = body.parent() != null;
        String parent = setParent ? body.parent().trim() : "";
        if (setParent && parent.equals(sheet)) {
            throw new BadRequestResponse("a sheet cannot be its own parent");
        }
        for (String[] d : dated) {
            date(d[2] == null ? "" : d[2], d[0] + " from-date");
        }
        for (String[] d : datedAfter) {
            date(d[2] == null ? "" : d[2], d[0] + " from-date");
        }
        if (setParent) {
            synchronized (PARENT_LOCK) {
                saveWith(ctx, user, sheet, body, dated, datedAfter, perms, setPolicyDate, policyDate,
                        setNumberingFrom, numberingFrom, setGraceDays, graceDays, setEntryDate, entryDate,
                        setPot, pot, setParent, parent, setFiscalStart, fiscalStart, setAlert, alert, setEscalate, escalateAfter,
                        setReviewSla, reviewSla);
            }
        } else {
            saveWith(ctx, user, sheet, body, dated, datedAfter, perms, setPolicyDate, policyDate,
                    setNumberingFrom, numberingFrom, setGraceDays, graceDays, setEntryDate, entryDate,
                    setPot, pot, false, parent, setFiscalStart, fiscalStart, setAlert, alert, setEscalate, escalateAfter,
                        setReviewSla, reviewSla);
        }
    }

    /** Writes the settings a save has checked, in one transaction, then answers them. */
    private static void saveWith(Context ctx, String user, String sheet, SettingsBody body, List<String[]> dated,
            List<String[]> datedAfter, Map<String, String> perms, boolean setPolicyDate, LocalDate policyDate,
            boolean setNumberingFrom, LocalDate numberingFrom, boolean setGraceDays, Integer graceDays,
            boolean setEntryDate, LocalDate entryDate, boolean setPot, BigDecimal pot, boolean setParent,
            String parent, boolean setFiscalStart, int fiscalStart, boolean setAlert, BigDecimal alert,
            boolean setEscalate, Integer escalateAfter, boolean setReviewSla, Integer reviewSla) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
            for (Map<String, String> byGrade : java.util.Arrays.asList(body.gradeTerms(), body.gradeClerkLimit(),
                    body.gradeProofThreshold(), body.gradeGrace())) {
                if (byGrade != null) {
                    for (String g : byGrade.keySet()) {
                        GradeController.requireGrade(c, sheet, g);
                    }
                }
            }
            if (body.defaultGrade() != null) {
                String grade = defaultGradeOf(body.defaultGrade());
                if (!grade.isEmpty() && !GradeController.isGrade(c, sheet, grade)) {
                    throw new BadRequestResponse("the default grade must be one of the sheet's grades, or blank for A");
                }
            }
            if (setParent && !parent.isEmpty()) {
                if (!exists(c, parent)) {
                    throw new BadRequestResponse("the parent must be a sheet that has been loaded");
                }
                if (parent.equals(sheet) || ancestors(c, parent, Integer.MAX_VALUE).contains(sheet)) {
                    throw new BadRequestResponse("the parent cannot be a sheet that has this sheet as an ancestor");
                }
            }
            c.setAutoCommit(false);
            try {
                for (String[] d : dated) {
                    record(c, sheet, user, today, d);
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
                for (String[] d : datedAfter) {
                    record(c, sheet, user, today, d);
                }
                for (Map.Entry<String, String> p : perms.entrySet()) {
                    if (p.getValue().isEmpty()) {
                        try (PreparedStatement ps = c.prepareStatement(
                                "DELETE FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
                            ps.setString(1, sheet);
                            ps.setString(2, p.getKey());
                            ps.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement ps = c.prepareStatement(
                                "MERGE INTO sheet_permission (sheet_id, action, roles) KEY (sheet_id, action) VALUES (?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setString(2, p.getKey());
                            ps.setString(3, p.getValue());
                            ps.executeUpdate();
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=perm-" + p.getKey()
                            + " value=" + p.getValue());
                }
                if (setGraceDays) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET grace_days = ? WHERE id = ?")) {
                        if (graceDays == null) {
                            ps.setNull(1, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(1, graceDays);
                        }
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=grace-days value="
                            + (graceDays == null ? "" : graceDays));
                }
                if (setEntryDate) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET entry_date = ? WHERE id = ?")) {
                        ps.setDate(1, entryDate == null ? null : java.sql.Date.valueOf(entryDate));
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=entry-date value="
                            + (entryDate == null ? "" : entryDate));
                }
                if (setPot) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                        ps.setBigDecimal(1, pot);
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=pot value="
                            + (pot == null ? "" : pot.toPlainString()));
                }
                if (setParent) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET parent_id = ? WHERE id = ?")) {
                        ps.setString(1, parent.isEmpty() ? null : parent);
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=parent value=" + parent);
                }
                if (setFiscalStart) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                        ps.setInt(1, fiscalStart);
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=fiscal-start-month value="
                            + fiscalStart);
                }
                if (setAlert) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                        ps.setBigDecimal(1, alert);
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=alert-threshold value="
                            + (alert == null ? "" : alert.toPlainString()));
                }
                if (setEscalate) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET escalate_after = ? WHERE id = ?")) {
                        if (escalateAfter == null) {
                            ps.setNull(1, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(1, escalateAfter);
                        }
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=escalate-after value="
                            + (escalateAfter == null ? "" : escalateAfter));
                }
                if (setReviewSla) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET review_sla = ? WHERE id = ?")) {
                        if (reviewSla == null) {
                            ps.setNull(1, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(1, reviewSla);
                        }
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=review-sla value="
                            + (reviewSla == null ? "" : reviewSla));
                }
                if (body.pendingSla() != null) {
                    Integer pendingSla = pendingSlaOf(body.pendingSla());
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pending_sla = ? WHERE id = ?")) {
                        if (pendingSla == null) {
                            ps.setNull(1, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(1, pendingSla);
                        }
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=pending-sla value="
                            + (pendingSla == null ? "" : pendingSla));
                }
                if (body.scoreMid() != null) {
                    saveScoreThreshold(c, user, sheet, "score_mid", "score-mid", scoreThreshold(body.scoreMid(), "mid"));
                }
                if (body.scoreHigh() != null) {
                    saveScoreThreshold(c, user, sheet, "score_high", "score-high", scoreThreshold(body.scoreHigh(), "high"));
                }
                if (body.maxOpen() != null) {
                    saveScoreThreshold(c, user, sheet, "max_open", "max-open", maxOpenOf(body.maxOpen()));
                }
                if (body.scoreLog() != null) {
                    boolean on = scoreLogOf(body.scoreLog());
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                        ps.setBoolean(1, on);
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=score-log value="
                            + (on ? "on" : ""));
                }
                if (body.proofKinds() != null) {
                    String kinds = String.join(",", proofKindsOf(body.proofKinds()));
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                        ps.setString(1, kinds.isEmpty() ? null : kinds);
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=proof-kinds value=" + kinds);
                }
                if (body.defaultGrade() != null) {
                    String grade = defaultGradeOf(body.defaultGrade());
                    if (!grade.isEmpty() && !GradeController.isGrade(c, sheet, grade)) {
                        throw new BadRequestResponse("the default grade must be one of the sheet's grades, or blank for A");
                    }
                    try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                        ps.setString(1, grade.isEmpty() ? null : grade);
                        ps.setString(2, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new NotFoundResponse("no such sheet");
                        }
                    }
                    Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=default-grade value=" + grade);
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

    /**
     * Records a dated setting's value from its from-date (the sheet's today when none was typed),
     * replacing a value already recorded on that from-date, and audits it; from=<date> ends the line
     * when a from-date was typed.
     */
    private static void record(Connection c, String sheet, String user, LocalDate today, String[] d)
            throws SQLException {
        LocalDate typed = date(d[2] == null ? "" : d[2], d[0] + " from-date");
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO sheet_setting (sheet_id, setting_key, from_date, setting_value) "
                        + "KEY (sheet_id, setting_key, from_date) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, d[0]);
            ps.setDate(3, java.sql.Date.valueOf(typed == null ? today : typed));
            ps.setString(4, d[1]);
            ps.executeUpdate();
        }
        if (POLICY_KEYS.contains(d[0])) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO policy_version (sheet_id, version_no, setting_key, from_date, setting_value) SELECT ?, "
                            + "COALESCE(MAX(version_no), 0) + 1, ?, ?, ? FROM policy_version WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, d[0]);
                ps.setDate(3, java.sql.Date.valueOf(typed == null ? today : typed));
                ps.setString(4, d[1]);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
        }
        Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + d[0] + " value=" + d[1]
                + (typed == null ? "" : " from=" + typed));
    }

    /** The policy settings: every save of one of them is a new policy version (see {@link #policyVersions}). */
    static final Set<String> POLICY_KEYS = Set.of("rounding", "floor", "cap", "terms", "late-pct", "clerk-limit");

    /**
     * The sheet's policy versions in the order made (version 1 first): each one's from-date, null when it
     * has none (it then counts always). The current version is their number; a claim's is the number
     * whose from-date is on or before its date.
     */
    static List<String> policyVersions(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date FROM policy_version WHERE sheet_id = ? ORDER BY version_no")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date d = rs.getDate(1);
                    out.add(d == null ? null : d.toLocalDate().toString());
                }
            }
        }
        return out;
    }

    /**
     * A policy version as shown: its number, its from-date (null: it counts always), the setting saved
     * with it and its value, the number of the sheet's claims whose policy version it is, and the due
     * of those of them that count in the live totals (see PersonController#countsLive), added up (two decimals).
     */
    public record PolicyVersion(int version, String from, String key, String value, int claims, String dueTotal) {
    }

    /**
     * GET /api/sheets/{id}/policy-versions — the sheet's policy versions, oldest first, each with the
     * number of claims whose version it is (a claim's version: the number of versions whose from-date
     * is on or before its date).
     */
    public static void policyVersionList(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            List<Object[]> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT version_no, from_date, setting_key, setting_value "
                    + "FROM policy_version WHERE sheet_id = ? ORDER BY version_no")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Date d = rs.getDate(2);
                        rows.add(new Object[] { rs.getInt(1), d == null ? null : d.toLocalDate(), rs.getString(3),
                                rs.getString(4) });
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
                        for (Object[] r : rows) {
                            LocalDate from = (LocalDate) r[1];
                            if (from == null || !from.isAfter(date)) {
                                n++;
                            }
                        }
                        counts[n]++;
                    }
                }
            }
            BigDecimal[] dues = new BigDecimal[rows.size() + 1];
            java.util.Arrays.fill(dues, BigDecimal.ZERO.setScale(2));
            LocalDate today = SheetController.today(c, sheet);
            Dated floor = floor(c, sheet);
            StatementController.Late late = StatementController.late(c, sheet);
            Map<String, List<StatementController.Rate>> rates = StatementController.ratesByGrade(c, sheet);
            Map<Long, List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, sheet);
            Map<Long, List<PersonController.Hold>> holds = PersonController.holdsByPerson(c, sheet);
            java.util.Set<Long> retired = PersonController.retiredOn(c, sheet, today);
            for (Map.Entry<Long, List<ClaimController.Claim>> e : ClaimController.claimsByPerson(c, sheet).entrySet()) {
                long person = e.getKey();
                for (ClaimController.Claim claim : e.getValue()) {
                    if (!PersonController.countsLive(claim, holds.getOrDefault(person, List.of()), retired.contains(person))) {
                        continue;
                    }
                    BigDecimal figure = StatementController.due(claim, rates, grades.getOrDefault(person, List.of()), floor, late);
                    if (figure == null) {
                        continue;
                    }
                    LocalDate date = LocalDate.parse(claim.date());
                    int n = 0;
                    for (Object[] r : rows) {
                        LocalDate from = (LocalDate) r[1];
                        if (from == null || !from.isAfter(date)) {
                            n++;
                        }
                    }
                    dues[n] = dues[n].add(figure);
                }
            }
            List<PolicyVersion> out = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                Object[] r = rows.get(i);
                out.add(new PolicyVersion((Integer) r[0], r[1] == null ? null : r[1].toString(), (String) r[2],
                        r[3] == null ? "" : (String) r[3], counts[i + 1], dues[i + 1].setScale(2).toPlainString()));
            }
            ctx.json(out);
        }
    }

    /** A dated setting's value from a date on. */
    public record DatedValue(String from, String value) {
    }

    /**
     * A dated amount setting (the floor, the late percent): the value in force on a date is the one
     * of the latest from-date on or before it, before every from-date the starting value.
     */
    record Dated(BigDecimal start, NavigableMap<LocalDate, BigDecimal> values) {
        BigDecimal on(LocalDate date) {
            Map.Entry<LocalDate, BigDecimal> e = values.floorEntry(date);
            return e == null ? start : e.getValue();
        }

        List<DatedValue> list() {
            List<DatedValue> out = new ArrayList<>();
            values.forEach((d, v) -> out.add(new DatedValue(d.toString(), v.toPlainString())));
            return out;
        }
    }

    /** The values recorded for a dated setting, by from-date (blank for none). */
    private static NavigableMap<LocalDate, String> recorded(Connection c, String sheet, String key)
            throws SQLException {
        NavigableMap<LocalDate, String> out = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, setting_value FROM sheet_setting WHERE sheet_id = ? AND setting_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getDate(1).toLocalDate(), rs.getString(2));
                }
            }
        }
        return out;
    }

    /** A dated setting's value in force on a date; null before every from-date (or blank: none). */
    private static String valueOn(Connection c, String sheet, String key, LocalDate date) throws SQLException {
        Map.Entry<LocalDate, String> e = recorded(c, sheet, key).floorEntry(date);
        return e == null || e.getValue().isEmpty() ? null : e.getValue();
    }

    private static Dated dated(Connection c, String sheet, String key, BigDecimal start) throws SQLException {
        NavigableMap<LocalDate, BigDecimal> values = new TreeMap<>();
        recorded(c, sheet, key).forEach((d, v) -> values.put(d, new BigDecimal(v).setScale(2)));
        return new Dated(start, values);
    }

    /** The sheet's today; the real date for a sheet never loaded. */
    private static LocalDate todayOf(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : LocalDate.now();
            }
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

    /** The sheet's late percents by from-date (0.00 before every from-date). */
    static Dated latePct(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "late-pct", DEFAULT_LATE_PCT);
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

    /** The sheet's entry date as saved; null when it is off (a new claim is then dated the sheet's today). */
    static LocalDate entryDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT entry_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /**
     * The default date of a new claim: the sheet's entry date while it is set, else the sheet's
     * today (refusing a sheet that was never loaded).
     */
    static LocalDate entryDay(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        LocalDate entry = entryDate(c, sheet);
        return entry == null ? today : entry;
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

    /** Whether a sheet of that id has been loaded. */
    private static boolean exists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's parent as saved; null when it has none. */
    static String parent(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent_id FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The sheet's ancestors, nearest first: its parent, its parent's parent and so on, at most
     * {@code levels} of them; a loop of parents stops where it comes back round.
     */
    static List<String> ancestors(Connection c, String sheet, int levels) throws SQLException {
        List<String> out = new ArrayList<>();
        String at = sheet;
        while (out.size() < levels) {
            at = parent(c, at);
            if (at == null || at.equals(sheet) || out.contains(at)) {
                break;
            }
            out.add(at);
        }
        return out;
    }

    /** The sheet a clone was made from as saved; null when it was not cloned. */
    static String clonedFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cloned_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The sheets whose rates a grade on the sheet is looked for on, nearest first: the sheet itself,
     * its ancestors (up to {@link #PARENT_LEVELS}), then, for a clone, the sheet it was cloned from
     * with its own ancestors and source, and so on. Each sheet appears once; a loop stops where it
     * comes back round.
     */
    static List<String> rateChain(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        String at = sheet;
        while (at != null && !out.contains(at)) {
            out.add(at);
            for (String a : ancestors(c, at, PARENT_LEVELS)) {
                if (!out.contains(a)) {
                    out.add(a);
                }
            }
            at = clonedFrom(c, at);
        }
        return out;
    }

    /** The sheet's escalation gap in days as saved; null when it is off. */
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

    /** A typed score threshold: a whole number (may be negative); null when missing or blank. Refuses (400) any other. */
    private static Integer scoreThreshold(String raw, String which) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        if (!WHOLE.matcher(raw.trim()).matches()) {
            throw new BadRequestResponse("the " + which + " score threshold must be a whole number, or blank");
        }
        return Integer.parseInt(raw.trim());
    }

    /** A typed maximum of open claims: null when blank. Refuses (400) anything but a whole number, 0 or more. */
    private static Integer maxOpenOf(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        if (!DAYS.matcher(raw.trim()).matches()) {
            throw new BadRequestResponse("the maximum of open claims must be a whole number, 0 or more, or blank");
        }
        return Integer.parseInt(raw.trim());
    }

    /** The sheet's maximum of OPEN and PENDING claims per person as saved; null when there is none. */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        return scoreThreshold(c, sheet, "max_open");
    }

    /** A typed score log switch: true for on, false when blank. Refuses (400) any other. */
    private static boolean scoreLogOf(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return false;
        }
        if (!raw.trim().equals("on")) {
            throw new BadRequestResponse("the score log must be on, or blank");
        }
        return true;
    }

    /** Whether the sheet's score log is on. */
    static boolean scoreLog(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT score_log FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** Writes one score threshold (null: none) and its SETTING_CHANGED line. */
    private static void saveScoreThreshold(Connection c, String user, String sheet, String column, String key,
            Integer value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
            if (value == null) {
                ps.setNull(1, java.sql.Types.INTEGER);
            } else {
                ps.setInt(1, value);
            }
            ps.setString(2, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("no such sheet");
            }
        }
        Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key + " value="
                + (value == null ? "" : value));
    }

    /** One of the sheet's score thresholds (score_mid or score_high) as saved; null when there is none. */
    static Integer scoreThreshold(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM sheet WHERE id = ?")) {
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

    /** A pending SLA as sent: null when blank; refuses anything but a whole number of days, 0 or more. */
    static Integer pendingSlaOf(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        if (!DAYS.matcher(raw.trim()).matches()) {
            throw new BadRequestResponse("the pending SLA must be a whole number of days, 0 or more, or blank");
        }
        return Integer.parseInt(raw.trim());
    }

    /** The sheet's pending SLA in days as saved; null when there is none. */
    static Integer pendingSla(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pending_sla FROM sheet WHERE id = ?")) {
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

    /** The sheet's review SLA in days as saved; null when there is none. */
    static Integer reviewSla(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT review_sla FROM sheet WHERE id = ?")) {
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

    /** The sheet's alert threshold as saved, at scale 2; null when it is off. */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                BigDecimal v = rs.getBigDecimal(1);
                return v == null ? null : v.setScale(2);
            }
        }
    }

    /** The sheet's pot as saved, at scale 2; null when there is none. */
    static BigDecimal pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                BigDecimal v = rs.getBigDecimal(1);
                return v == null ? null : v.setScale(2);
            }
        }
    }

    /** The sheet's fiscal year start month, 1 to 12 (1 unless set). */
    static int fiscalStartMonth(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT fiscal_start_month FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 1;
            }
        }
    }

    /** The sheet's grace days as saved; null when they are off. */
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

    /** The sheet's terms in days in force on a date (14 before every from-date). */
    static int terms(Connection c, String sheet, LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "terms", date);
        return v == null ? DEFAULT_TERMS : Integer.parseInt(v);
    }

    /** The grades' own terms in days in force on a date, by grade; a grade without its own is left out. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<String, Integer> out = new TreeMap<>();
        for (String g : GradeController.codes(c, sheet)) {
            String v = valueOn(c, sheet, "terms-" + g, date);
            if (v != null) {
                out.put(g, Integer.parseInt(v));
            }
        }
        return out;
    }

    /**
     * The terms in days in force on a date for a grade: its own, else the sheet's; the sheet's when
     * the grade is null.
     */
    static int termsFor(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        String own = grade == null ? null : valueOn(c, sheet, "terms-" + grade, date);
        return own != null ? Integer.parseInt(own) : terms(c, sheet, date);
    }

    /** The grace days recorded per grade, by grade then from-date (blank for none). */
    static Map<String, NavigableMap<LocalDate, String>> graces(Connection c, String sheet) throws SQLException {
        Map<String, NavigableMap<LocalDate, String>> out = new TreeMap<>();
        for (String g : GradeController.codes(c, sheet)) {
            out.put(g, recorded(c, sheet, "grace-" + g));
        }
        return out;
    }

    /**
     * A claim's grace days: those in force on its date for the grade its person has in force on its
     * date; 0 when the person has no grade then or the grade has no grace in force then.
     */
    static int graceFor(Map<String, NavigableMap<LocalDate, String>> graces, List<PersonController.GradeFrom> grades,
            LocalDate date) {
        String grade = PersonController.gradeOn(grades, date);
        NavigableMap<LocalDate, String> values = grade == null ? null : graces.get(grade);
        Map.Entry<LocalDate, String> e = values == null ? null : values.floorEntry(date);
        return e == null || e.getValue().isEmpty() ? 0 : Integer.parseInt(e.getValue());
    }

    /** The grades' grace days in force on a date, by grade; a grade with none is left out. */
    static Map<String, Integer> gradeGrace(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<String, Integer> out = new TreeMap<>();
        for (String g : GradeController.codes(c, sheet)) {
            String v = valueOn(c, sheet, "grace-" + g, date);
            if (v != null) {
                out.put(g, Integer.parseInt(v));
            }
        }
        return out;
    }

    /**
     * A typed permission: a comma separated list of roles, each clerk or steward, answered trimmed,
     * without repeats, in the order typed and joined by commas; blank answers '' (the standing rule).
     */
    private static String roles(String typed) {
        String raw = typed.trim();
        if (raw.isEmpty()) {
            return "";
        }
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String part : raw.split(",", -1)) {
            String role = part.trim();
            if (!ROLES.contains(role)) {
                throw new BadRequestResponse("a permission must be a comma separated list of roles (clerk, steward), or blank");
            }
            out.add(role);
        }
        return String.join(",", out);
    }

    /** The permissions saved on the sheet, by action; an action left out keeps the standing rule. */
    static Map<String, String> permissions(Connection c, String sheet) throws SQLException {
        Map<String, String> out = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT action, roles FROM sheet_permission WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return out;
    }

    /** Whether a user name's role on the sheet may take an action of the permission matrix. */
    static boolean allowed(Connection c, String sheet, String user, String action) throws SQLException {
        String roles = permissions(c, sheet).getOrDefault(action, STANDING.get(action));
        String role = roleOf(c, sheet, user);
        // A restricted user takes actions as a clerk does; only the people it lists are fewer.
        return List.of(roles.split(",")).contains(RESTRICTED.equals(role) ? CLERK : role);
    }

    /** Refuses (403) a user name whose role on the sheet may not take an action of the permission matrix. */
    static void requireAllowed(Connection c, String sheet, String user, String action) throws SQLException {
        if (!allowed(c, sheet, user, action)) {
            throw new io.javalin.http.ForbiddenResponse("your role may not " + action + " on this sheet");
        }
    }

    /** Whether a user name is a viewer on the sheet: it may change nothing. */
    static boolean isViewer(Connection c, String sheet, String user) throws SQLException {
        return VIEWER.equals(roleOf(c, sheet, user));
    }

    /**
     * A user name's role on the sheet in every rule: a steward while a delegation of the steward
     * role to it is in force on the sheet's today, otherwise its own role.
     */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        String own = ownRoleOf(c, sheet, user);
        if (!STEWARD.equals(own) && DelegationController.delegator(c, sheet, user) != null) {
            return STEWARD;
        }
        return own;
    }

    /** A user name's own role on the sheet: clerk unless it was made a steward or a viewer. */
    static String ownRoleOf(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : CLERK;
            }
        }
    }

    /** The sheet's clerk limit in force on the sheet's today; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        String v = valueOn(c, sheet, "clerk-limit", todayOf(c, sheet));
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** The sheet's clerk limit in force on a date; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet, LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "clerk-limit", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * A claim's clerk limit: the one in force on the claim's date for a grade: the grade's own when one
     * is in force then, else the sheet's; the sheet's when the grade is null. Null when there is none.
     */
    static BigDecimal clerkLimitFor(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        String own = grade == null ? null : valueOn(c, sheet, "clerk-limit-" + grade, date);
        return own != null ? new BigDecimal(own).setScale(2) : clerkLimit(c, sheet, date);
    }

    /** The grades' own clerk limits in force on the sheet's today, by grade; a grade without its own is left out. */
    static Map<String, String> gradeClerkLimit(Connection c, String sheet) throws SQLException {
        LocalDate today = todayOf(c, sheet);
        Map<String, String> out = new TreeMap<>();
        for (String g : GradeController.codes(c, sheet)) {
            String v = valueOn(c, sheet, "clerk-limit-" + g, today);
            if (v != null) {
                out.put(g, new BigDecimal(v).setScale(2).toPlainString());
            }
        }
        return out;
    }

    /** The sheet's cap in force on the sheet's today: the most a person's due-total can be; null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        return cap(c, sheet, todayOf(c, sheet));
    }

    /** The sheet's cap in force on a date; null when there is none. */
    static BigDecimal cap(Connection c, String sheet, LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "cap", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The sheet's caps by from-date (blank for none): a person's cap is the one in force on the date of
     * their latest claim that counts (the sheet's today when none counts).
     */
    static NavigableMap<LocalDate, String> caps(Connection c, String sheet) throws SQLException {
        return recorded(c, sheet, "cap");
    }

    /** The cap in force on a date from the caps by from-date; null when there is none. */
    static BigDecimal capOn(NavigableMap<LocalDate, String> caps, LocalDate date) {
        Map.Entry<LocalDate, String> e = caps.floorEntry(date);
        return e == null || e.getValue().isEmpty() ? null : new BigDecimal(e.getValue()).setScale(2);
    }

    /**
     * The sheet's proof threshold in force on a date: a claim of that date whose due is above it
     * needs a proof to be settled or approved; null when there is none.
     */
    static BigDecimal proofThreshold(Connection c, String sheet, LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "proof-threshold", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The proof threshold in force on a date for a grade: the grade's own when one is in force then,
     * else the sheet's; the sheet's when the grade is null. Null when there is none.
     */
    static BigDecimal proofThresholdFor(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        String own = grade == null ? null : valueOn(c, sheet, "proof-threshold-" + grade, date);
        return own != null ? new BigDecimal(own).setScale(2) : proofThreshold(c, sheet, date);
    }

    /** The grades' own proof thresholds in force on a date, by grade; a grade without its own is left out. */
    static Map<String, String> gradeProofThreshold(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<String, String> out = new TreeMap<>();
        for (String g : GradeController.codes(c, sheet)) {
            String v = valueOn(c, sheet, "proof-threshold-" + g, date);
            if (v != null) {
                out.put(g, new BigDecimal(v).setScale(2).toPlainString());
            }
        }
        return out;
    }

    /**
     * The sheet's note threshold in force on a date: a claim of that date whose due is above it
     * cannot be opened with an empty note; null when there is none.
     */
    static BigDecimal noteThreshold(Connection c, String sheet, LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "note-threshold", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The sheet's review threshold in force on a date: a claim of that date whose due is above it goes
     * to REVIEW when opened instead of OPEN; null when there is none.
     */
    static BigDecimal reviewThreshold(Connection c, String sheet, LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "review-threshold", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** A due-total in cents held to the cap (none when null) less the person's cut total in cents, not below 0. */
    static long capped(long dueCents, BigDecimal cap, long cutCents) {
        return cap == null ? dueCents
                : Math.min(dueCents, Math.max(0, cap.movePointRight(2).longValueExact() - cutCents));
    }

    /**
     * The sheet's rounding modes by from-date (half-up, half-even, or blank for none); a claim whose date
     * has one in force rounds its live figures by it, else by the policy date.
     */
    static NavigableMap<LocalDate, String> roundingModes(Connection c, String sheet) throws SQLException {
        return recorded(c, sheet, "rounding");
    }

    /** The sheet's floors by from-date: the least a claim's live due can be (1.00 before every from-date). */
    static Dated floor(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "floor", DEFAULT_FLOOR);
    }

    private static Settings settings(Connection c, String sheet) throws SQLException {
        LocalDate today = todayOf(c, sheet);
        Dated floor = floor(c, sheet);
        Dated latePct = latePct(c, sheet);
        BigDecimal limit = clerkLimit(c, sheet);
        BigDecimal cap = cap(c, sheet);
        BigDecimal proofThreshold = proofThreshold(c, sheet, today);
        BigDecimal noteThreshold = noteThreshold(c, sheet, today);
        BigDecimal reviewThreshold = reviewThreshold(c, sheet, today);
        LocalDate policyDate = policyDate(c, sheet);
        LocalDate numberingFrom = periodNumberingFrom(c, sheet);
        LocalDate entryDate = entryDate(c, sheet);
        BigDecimal pot = pot(c, sheet);
        BigDecimal alert = alertThreshold(c, sheet);
        NavigableMap<LocalDate, String> modes = roundingModes(c, sheet);
        Map.Entry<LocalDate, String> mode = modes.floorEntry(today);
        List<DatedValue> capsDated = new ArrayList<>();
        caps(c, sheet).forEach((d, v) -> capsDated.add(new DatedValue(d.toString(), v)));
        List<DatedValue> modesDated = new ArrayList<>();
        modes.forEach((d, v) -> modesDated.add(new DatedValue(d.toString(), v)));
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
                floor.on(today).toPlainString(), terms(c, sheet, today),
                latePct.on(today).toPlainString(), roles,
                policyDate == null ? null : policyDate.toString(),
                numberingFrom == null ? null : numberingFrom.toString(), gradeTerms(c, sheet, today),
                cap == null ? null : cap.toPlainString(), floor.list(), latePct.list(),
                proofThreshold == null ? null : proofThreshold.toPlainString(), permissions(c, sheet),
                graceDays(c, sheet), noteThreshold == null ? null : noteThreshold.toPlainString(),
                entryDate == null ? null : entryDate.toString(), gradeGrace(c, sheet, today),
                gradeProofThreshold(c, sheet, today), pot == null ? null : pot.toPlainString(), parent(c, sheet),
                fiscalStartMonth(c, sheet), alert == null ? null : alert.toPlainString(),
                mode == null || mode.getValue().isEmpty() ? null : mode.getValue(), modesDated,
                reviewThreshold == null ? null : reviewThreshold.toPlainString(), escalateAfter(c, sheet),
                reviewSla(c, sheet), String.join(",", proofKinds(c, sheet)), recordedDefaultGrade(c, sheet),
                gradeClerkLimit(c, sheet), scoreThreshold(c, sheet, "score_mid"), scoreThreshold(c, sheet, "score_high"),
                scoreLog(c, sheet) ? "on" : null, maxOpen(c, sheet), pendingSla(c, sheet), policyVersions(c, sheet),
                capsDated);
    }

    /** The kinds a proof may have; a proof added with none chosen is a receipt. */
    static final List<String> PROOF_KINDS = List.of("receipt", "photo");

    /**
     * A typed proof kinds list: comma separated kinds, each receipt or photo, spaces around them and
     * empty items ignored, each kept once in the order typed; blank for none. Refuses (400) any other kind.
     */
    static List<String> proofKindsOf(String raw) {
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String kind = part.trim().toLowerCase(java.util.Locale.ROOT);
            if (kind.isEmpty()) {
                continue;
            }
            if (!PROOF_KINDS.contains(kind)) {
                throw new BadRequestResponse("each proof kind must be receipt or photo");
            }
            if (!out.contains(kind)) {
                out.add(kind);
            }
        }
        return out;
    }

    /** The sheet's proof kinds: each a claim above the proof threshold needs a proof of; empty for none. */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_kinds FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String v = rs.next() ? rs.getString(1) : null;
                return v == null ? List.of() : proofKindsOf(v);
            }
        }
    }

    /** A typed default grade: a grade's code (trimmed, any case), or '' for none (A). Refuses (400) anything else. */
    static String defaultGradeOf(String raw) {
        String grade = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if (!grade.isEmpty() && !GradeController.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("the default grade must be one of the sheet's grades, or blank for A");
        }
        return grade;
    }

    /** The sheet's default grade as recorded: null when none was set (A applies). */
    private static String recordedDefaultGrade(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The grade a new person takes when none is given (quick-add, an imported line's blank grade): A unless set. */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String v = recordedDefaultGrade(c, sheet);
        // a retired default grade cannot be chosen for a new person: A applies instead
        return v == null || v.isEmpty() || GradeController.isRetired(c, sheet, v) ? "A" : v;
    }
}
