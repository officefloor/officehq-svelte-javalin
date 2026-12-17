package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings. Those that carry a figure (the clerk limit, floor, terms, late percent, cap)
 * are dated: each value is recorded from a from-date, and the value in force on a date is the latest
 * recorded on or before it (before every from-date, the starting value). The clerk limit (two decimals; blank is no limit), the floor (two
 * decimals, 1.00 unless set: a claim's live due is at least it), the terms (a whole number of
 * days, 14 unless set; a grade may have its own terms, used in place of the sheet's: a claim's
 * due-by is fixed when it is created, at its date plus the terms in force on the day it is created), the late percent (two
 * decimals, 0.00 unless set: an overdue claim's due gains it for every full 30 days overdue) and the role of each
 * user name (clerk, the default for any name, or steward). A clerk can settle a claim only when
 * its due is at or below the clerk limit (a due of n/a is within any limit); a steward settles any.
 * The policy date (blank: the sheet's today) decides how a claim's live figures round: a claim
 * dated before it rounds half up, one dated on or after it half to even. The rounding mode (dated, key rounding;
 * half-up or half-even; blank is none): a claim whose date has one in force rounds every live figure
 * by it in place of the policy date. Period numbering from (a
 * date; blank is off): while set and the sheet's today is on or after it, a claim opened is
 * numbered within its period. The cap (two decimals; blank is none): a person's due-total is at
 * most the cap in force on the date of their latest claim that counts. The policy settings (rounding,
 * floor, cap, terms, late percent and clerk limit) are versioned together: every change to one is a new
 * policy version, numbered from 1 per sheet in the order made (table policy_version); a claim's version
 * is the number of versions whose from-date is on or before its date (no from-date: always counts). Grace per grade (dated, key grace-&lt;grade&gt;; blank is none): a claim whose person's grade
 * in force on its date has a grace in force on that date is overdue only once its due-by plus the
 * grace is before the sheet's today, and its late charge's 30-day boundaries count from there; the
 * due-by itself is unchanged. Proof threshold per grade (dated, key proof-threshold-&lt;grade&gt;; blank is
 * none): for a claim, the threshold in force is its person's grade's threshold in force on the claim's
 * date when one is set, else the sheet's. Clerk limit per grade (dated, key clerk-limit-&lt;grade&gt;; blank
 * is none): for a claim, the limit in force is its person's grade's limit on the claim's date when one
 * is set, else the sheet's on the claim's date. Grace days (a whole number; blank is off; not dated): when the sheet's today is changed,
 * every open period whose to-date plus the grace days is before the new today is closed. The pot (two
 * decimals; blank is none; not dated): each member of a balanced pool is shown a cut of it. The fiscal
 * year start month (1 to 12; 1 unless set; not dated; audited as key=fiscal-start-month): a fiscal year
 * runs twelve months from it and is named FY&lt;yyyy&gt; by the calendar year its first day falls in. The default grade (one of the grades; blank is A; not dated; audited as
 * key=default-grade): the grade the quick-add bar gives a new person and an import line with a blank grade
 * takes; changing it changes no one. The permission matrix (not dated): for each of open, settle, void, reassign, close,
 * reopen and today (changing the sheet's today), the roles that may take it, as a comma separated list (body {@code "permissions"}; audited
 * as key=perm-&lt;action&gt;); a blank entry keeps the standing rule (open, settle, void and close by
 * clerk and steward; reassign and reopen by steward; today by anyone but a viewer).
 */
public final class SettingsController {

    public static final String CLERK = "clerk";
    public static final String STEWARD = "steward";
    public static final String VIEWER = "viewer";
    /** A restricted user acts as a clerk; the people list shows them only their crews' people. */
    public static final String RESTRICTED = "restricted";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    /** The roles a user name can be given; a viewer sees everything and changes nothing. */
    private static final Set<String> ASSIGNABLE_ROLES = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
    private static final List<String> GRADES_ORDERED = List.of("A", "B", "C");
    private static final Set<String> GRADES = Set.copyOf(GRADES_ORDERED);
    private static final Pattern MONEY = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");
    private static final Pattern WHOLE = Pattern.compile("-?\\d{1,9}");
    /** The settings that carry a figure, each recorded from a from-date. */
    static final List<String> DATED_KEYS = List.of("clerk-limit", "floor", "terms", "terms-A", "terms-B", "terms-C",
            "late-pct", "cap", "proof-threshold", "note-threshold", "grace-A", "grace-B", "grace-C",
            "proof-threshold-A", "proof-threshold-B", "proof-threshold-C", "rounding", "review-threshold",
            "clerk-limit-A", "clerk-limit-B", "clerk-limit-C");
    /** The policy settings, versioned together: every change to one of them is a new policy version. */
    static final Set<String> POLICY_KEYS = Set.of("rounding", "floor", "cap", "terms", "late-pct", "clerk-limit");
    /** The actions of the permission matrix, in order, each with the roles the standing rule allows. */
    static final Map<String, String> PERMISSION_DEFAULTS = permissionDefaults();
    /** The rounding modes a sheet may set (dated, key rounding; blank is none). */
    private static final Set<String> ROUNDING_MODES = Set.of("half-up", "half-even");
    /** The kinds a proof can be, in order; a proof with none chosen is a receipt. */
    static final List<String> PROOF_KINDS = List.of("receipt", "photo");
    private static final BigDecimal START_FLOOR = new BigDecimal("1.00");
    private static final BigDecimal START_LATE_PCT = new BigDecimal("0.00");
    private static final int START_TERMS = 14;

    private SettingsController() {
    }

    private static Map<String, String> permissionDefaults() {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("open", CLERK + "," + STEWARD);
        m.put("settle", CLERK + "," + STEWARD);
        m.put("void", CLERK + "," + STEWARD);
        m.put("reassign", STEWARD);
        m.put("close", CLERK + "," + STEWARD);
        m.put("reopen", STEWARD);
        m.put("today", CLERK + "," + STEWARD);
        return java.util.Collections.unmodifiableMap(m);
    }

    /** GET /api/sheets/{id}/settings — the clerk limit (null: none) and the roles set, by name. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(settings(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/settings — body {@code {"clerkLimit": ..., "floor": ..., "terms": ...}}; a key left
     * out (null) is left as it is. A blank clerk limit removes the limit; the floor is required.
     * {@code "from": {"<key>": "YYYY-MM-DD"}} gives a dated key's from-date (blank: the sheet's today);
     * a save from a from-date already recorded replaces that value. SETTING_CHANGED ends in from=
     * when a from-date was given.
     * Every value is checked before anything is written, so a refusal changes nothing.
     */
    public static void save(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        SettingsRequest body = ctx.bodyAsClass(SettingsRequest.class);
        String rawLimit = body == null || body.clerkLimit() == null ? null : body.clerkLimit().trim();
        String rawFloor = body == null || body.floor() == null ? null : body.floor().trim();
        BigDecimal limit = null;
        if (rawLimit != null && !rawLimit.isEmpty()) {
            if (!MONEY.matcher(rawLimit).matches()) {
                throw new BadRequestResponse("Enter the clerk limit as an amount of 0.00 or more, with up to two decimals.");
            }
            limit = new BigDecimal(rawLimit).setScale(2);
        }
        // Clerk limit per grade: a blank value removes the grade's own limit (it then uses the sheet's).
        Map<String, BigDecimal> gradeLimit = new TreeMap<>();
        Set<String> gradeLimitCleared = new TreeSet<>();
        if (body != null && body.gradeClerkLimit() != null) {
            for (Map.Entry<String, String> e : body.gradeClerkLimit().entrySet()) {
                String grade = e.getKey() == null ? "" : e.getKey().trim();
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("Choose a grade: A, B or C.");
                }
                if (e.getValue() == null) {
                    continue;
                }
                String raw = e.getValue().trim();
                if (raw.isEmpty()) {
                    gradeLimitCleared.add(grade);
                } else if (!MONEY.matcher(raw).matches()) {
                    throw new BadRequestResponse("Enter the clerk limit for grade " + grade
                            + " as an amount of 0.00 or more, with up to two decimals, or leave it blank for the sheet's.");
                } else {
                    gradeLimit.put(grade, new BigDecimal(raw).setScale(2));
                }
            }
        }
        String rawTerms = body == null || body.terms() == null ? null : body.terms().trim();
        Integer terms = null;
        if (rawTerms != null) {
            if (!DAYS.matcher(rawTerms).matches()) {
                throw new BadRequestResponse("Enter the terms as a whole number of days, 0 or more.");
            }
            terms = Integer.parseInt(rawTerms);
        }
        // Terms per grade: a blank value removes the grade's own terms (it then uses the sheet's).
        Map<String, Integer> gradeTerms = new TreeMap<>();
        Set<String> gradeTermsCleared = new TreeSet<>();
        if (body != null && body.gradeTerms() != null) {
            for (Map.Entry<String, String> e : body.gradeTerms().entrySet()) {
                String grade = e.getKey() == null ? "" : e.getKey().trim();
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("Choose a grade: A, B or C.");
                }
                if (e.getValue() == null) {
                    continue;
                }
                String raw = e.getValue().trim();
                if (raw.isEmpty()) {
                    gradeTermsCleared.add(grade);
                } else if (!DAYS.matcher(raw).matches()) {
                    throw new BadRequestResponse("Enter the terms for grade " + grade + " as a whole number of days, 0 or more.");
                } else {
                    gradeTerms.put(grade, Integer.parseInt(raw));
                }
            }
        }
        // Grace per grade: a blank value removes the grade's grace (none).
        Map<String, Integer> gradeGrace = new TreeMap<>();
        Set<String> gradeGraceCleared = new TreeSet<>();
        if (body != null && body.gradeGrace() != null) {
            for (Map.Entry<String, String> e : body.gradeGrace().entrySet()) {
                String grade = e.getKey() == null ? "" : e.getKey().trim();
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("Choose a grade: A, B or C.");
                }
                if (e.getValue() == null) {
                    continue;
                }
                String raw = e.getValue().trim();
                if (raw.isEmpty()) {
                    gradeGraceCleared.add(grade);
                } else if (!DAYS.matcher(raw).matches()) {
                    throw new BadRequestResponse("Enter the grace for grade " + grade
                            + " as a whole number of days, 0 or more, or leave it blank for none.");
                } else {
                    gradeGrace.put(grade, Integer.parseInt(raw));
                }
            }
        }
        // Proof threshold per grade: a blank value removes the grade's own threshold (it then uses the sheet's).
        Map<String, BigDecimal> gradeProof = new TreeMap<>();
        Set<String> gradeProofCleared = new TreeSet<>();
        if (body != null && body.gradeProofThreshold() != null) {
            for (Map.Entry<String, String> e : body.gradeProofThreshold().entrySet()) {
                String grade = e.getKey() == null ? "" : e.getKey().trim();
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("Choose a grade: A, B or C.");
                }
                if (e.getValue() == null) {
                    continue;
                }
                String raw = e.getValue().trim();
                if (raw.isEmpty()) {
                    gradeProofCleared.add(grade);
                } else if (!MONEY.matcher(raw).matches()) {
                    throw new BadRequestResponse("Enter the proof threshold for grade " + grade
                            + " as an amount of 0.00 or more, with up to two decimals, or leave it blank for the sheet's.");
                } else {
                    gradeProof.put(grade, new BigDecimal(raw).setScale(2));
                }
            }
        }
        String rawLate = body == null || body.latePct() == null ? null : body.latePct().trim();
        BigDecimal latePct = null;
        if (rawLate != null) {
            if (!MONEY.matcher(rawLate).matches()) {
                throw new BadRequestResponse("Enter the late percent as a percent of 0.00 or more, with up to two decimals.");
            }
            latePct = new BigDecimal(rawLate).setScale(2);
        }
        String rawPolicy = body == null || body.policyDate() == null ? null : body.policyDate().trim();
        java.time.LocalDate policyDate = null;
        if (rawPolicy != null && !rawPolicy.isEmpty()) {
            String refusal = "Enter the policy date as YYYY-MM-DD, or leave it blank for the sheet's today.";
            if (!DATE.matcher(rawPolicy).matches()) {
                throw new BadRequestResponse(refusal);
            }
            try {
                policyDate = java.time.LocalDate.parse(rawPolicy);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse(refusal);
            }
        }
        String rawNumbering = body == null || body.periodNumberingFrom() == null ? null : body.periodNumberingFrom().trim();
        java.time.LocalDate numberingFrom = null;
        if (rawNumbering != null && !rawNumbering.isEmpty()) {
            String refusal = "Enter the period numbering from date as YYYY-MM-DD, or leave it blank for off.";
            if (!DATE.matcher(rawNumbering).matches()) {
                throw new BadRequestResponse(refusal);
            }
            try {
                numberingFrom = java.time.LocalDate.parse(rawNumbering);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse(refusal);
            }
        }
        String rawEntry = body == null || body.entryDate() == null ? null : body.entryDate().trim();
        java.time.LocalDate entryDate = null;
        if (rawEntry != null && !rawEntry.isEmpty()) {
            String refusal = "Enter the entry date as YYYY-MM-DD, or leave it blank for off.";
            if (!DATE.matcher(rawEntry).matches()) {
                throw new BadRequestResponse(refusal);
            }
            try {
                entryDate = java.time.LocalDate.parse(rawEntry);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse(refusal);
            }
        }
        String rawGrace = body == null || body.graceDays() == null ? null : body.graceDays().trim();
        Integer graceDays = null;
        if (rawGrace != null && !rawGrace.isEmpty()) {
            if (!DAYS.matcher(rawGrace).matches()) {
                throw new BadRequestResponse("Enter the grace days as a whole number of days, 0 or more, or leave it blank for off.");
            }
            graceDays = Integer.parseInt(rawGrace);
        }
        String rawFiscal = body == null || body.fiscalStartMonth() == null ? null : body.fiscalStartMonth().trim();
        Integer fiscalStartMonth = null;
        if (rawFiscal != null) {
            if (!rawFiscal.matches("\\d{1,2}") || Integer.parseInt(rawFiscal) < 1 || Integer.parseInt(rawFiscal) > 12) {
                throw new BadRequestResponse("Enter the fiscal year start month as a whole number from 1 to 12.");
            }
            fiscalStartMonth = Integer.parseInt(rawFiscal);
        }
        String rawPot = body == null || body.pot() == null ? null : body.pot().trim();
        BigDecimal pot = null;
        if (rawPot != null && !rawPot.isEmpty()) {
            if (!MONEY.matcher(rawPot).matches()) {
                throw new BadRequestResponse("Enter the pot as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.");
            }
            pot = new BigDecimal(rawPot).setScale(2);
        }
        String rawAlert = body == null || body.alertThreshold() == null ? null : body.alertThreshold().trim();
        BigDecimal alertThreshold = null;
        if (rawAlert != null && !rawAlert.isEmpty()) {
            if (!MONEY.matcher(rawAlert).matches()) {
                throw new BadRequestResponse("Enter the alert threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for off.");
            }
            alertThreshold = new BigDecimal(rawAlert).setScale(2);
        }
        String rawEscalate = body == null || body.escalateAfter() == null ? null : body.escalateAfter().trim();
        Integer escalateAfter = null;
        if (rawEscalate != null && !rawEscalate.isEmpty()) {
            if (!DAYS.matcher(rawEscalate).matches()) {
                throw new BadRequestResponse("Enter the escalation gap as a whole number of days, 0 or more, or leave it blank for off.");
            }
            escalateAfter = Integer.parseInt(rawEscalate);
        }
        String rawScoreMid = body == null || body.scoreMid() == null ? null : body.scoreMid().trim();
        Integer scoreMid = null;
        if (rawScoreMid != null && !rawScoreMid.isEmpty()) {
            if (!WHOLE.matcher(rawScoreMid).matches()) {
                throw new BadRequestResponse("Enter the mid score threshold as a whole number, or leave it blank for none.");
            }
            scoreMid = Integer.parseInt(rawScoreMid);
        }
        String rawScoreLog = body == null || body.scoreLog() == null ? null : body.scoreLog().trim();
        if (rawScoreLog != null && !rawScoreLog.isEmpty() && !rawScoreLog.equals("on")) {
            throw new BadRequestResponse("Enter the score log as on, or leave it blank for off.");
        }
        String rawScoreHigh = body == null || body.scoreHigh() == null ? null : body.scoreHigh().trim();
        Integer scoreHigh = null;
        if (rawScoreHigh != null && !rawScoreHigh.isEmpty()) {
            if (!WHOLE.matcher(rawScoreHigh).matches()) {
                throw new BadRequestResponse("Enter the high score threshold as a whole number, or leave it blank for none.");
            }
            scoreHigh = Integer.parseInt(rawScoreHigh);
        }
        String rawMaxOpen = body == null || body.maxOpen() == null ? null : body.maxOpen().trim();
        Integer maxOpen = null;
        if (rawMaxOpen != null && !rawMaxOpen.isEmpty()) {
            if (!DAYS.matcher(rawMaxOpen).matches()) {
                throw new BadRequestResponse("Enter the maximum open claims as a whole number, 0 or more, or leave it blank for none.");
            }
            maxOpen = Integer.parseInt(rawMaxOpen);
        }
        String rawSla = body == null || body.reviewSla() == null ? null : body.reviewSla().trim();
        Integer reviewSla = null;
        if (rawSla != null && !rawSla.isEmpty()) {
            if (!DAYS.matcher(rawSla).matches()) {
                throw new BadRequestResponse("Enter the review SLA as a whole number of days, 0 or more, or leave it blank for none.");
            }
            reviewSla = Integer.parseInt(rawSla);
        }
        String rawPendingSla = body == null || body.pendingSla() == null ? null : body.pendingSla().trim();
        Integer pendingSla = null;
        if (rawPendingSla != null && !rawPendingSla.isEmpty()) {
            if (!DAYS.matcher(rawPendingSla).matches()) {
                throw new BadRequestResponse("Enter the pending SLA as a whole number of days, 0 or more, or leave it blank for none.");
            }
            pendingSla = Integer.parseInt(rawPendingSla);
        }
        String rawKinds = body == null || body.proofKinds() == null ? null : body.proofKinds().trim();
        String proofKinds = null;
        if (rawKinds != null && !rawKinds.isEmpty()) {
            List<String> kinds = new ArrayList<>();
            for (String part : rawKinds.split(",", -1)) {
                String kind = part.trim();
                if (!PROOF_KINDS.contains(kind)) {
                    throw new BadRequestResponse("Enter the proof kinds as a comma separated list of receipt and photo,"
                            + " or leave it blank for none.");
                }
                if (!kinds.contains(kind)) {
                    kinds.add(kind);
                }
            }
            proofKinds = String.join(",", kinds);
        }
        String rawDefaultGrade = body == null || body.defaultGrade() == null ? null : body.defaultGrade().trim();
        if (rawDefaultGrade != null && !rawDefaultGrade.isEmpty() && !GradeController.isCode(rawDefaultGrade)) {
            throw new BadRequestResponse("Enter the default grade as one of the grades, or leave it blank for A.");
        }
        String rawParent = body == null || body.parent() == null ? null : body.parent().trim();
        String rawCap = body == null || body.cap() == null ? null : body.cap().trim();
        BigDecimal cap = null;
        if (rawCap != null && !rawCap.isEmpty()) {
            if (!MONEY.matcher(rawCap).matches()) {
                throw new BadRequestResponse("Enter the cap as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.");
            }
            cap = new BigDecimal(rawCap).setScale(2);
        }
        String rawRounding = body == null || body.rounding() == null ? null : body.rounding().trim();
        if (rawRounding != null && !rawRounding.isEmpty() && !ROUNDING_MODES.contains(rawRounding)) {
            throw new BadRequestResponse("Enter the rounding mode as half-up or half-even, or leave it blank for none.");
        }
        String rawThreshold = body == null || body.proofThreshold() == null ? null : body.proofThreshold().trim();
        BigDecimal threshold = null;
        if (rawThreshold != null && !rawThreshold.isEmpty()) {
            if (!MONEY.matcher(rawThreshold).matches()) {
                throw new BadRequestResponse("Enter the proof threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.");
            }
            threshold = new BigDecimal(rawThreshold).setScale(2);
        }
        String rawNoteThreshold = body == null || body.noteThreshold() == null ? null : body.noteThreshold().trim();
        BigDecimal noteThreshold = null;
        if (rawNoteThreshold != null && !rawNoteThreshold.isEmpty()) {
            if (!MONEY.matcher(rawNoteThreshold).matches()) {
                throw new BadRequestResponse("Enter the note threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.");
            }
            noteThreshold = new BigDecimal(rawNoteThreshold).setScale(2);
        }
        String rawReviewThreshold = body == null || body.reviewThreshold() == null ? null : body.reviewThreshold().trim();
        BigDecimal reviewThreshold = null;
        if (rawReviewThreshold != null && !rawReviewThreshold.isEmpty()) {
            if (!MONEY.matcher(rawReviewThreshold).matches()) {
                throw new BadRequestResponse("Enter the review threshold as an amount of 0.00 or more, with up to two decimals, or leave it blank for none.");
            }
            reviewThreshold = new BigDecimal(rawReviewThreshold).setScale(2);
        }
        // The permission matrix: each entry a comma separated list of roles; blank keeps the standing rule.
        Map<String, String> perms = new java.util.LinkedHashMap<>();
        if (body != null && body.permissions() != null) {
            for (String action : PERMISSION_DEFAULTS.keySet()) {
                String raw = body.permissions().get(action);
                if (raw != null) {
                    perms.put(action, normaliseRoles(action, raw));
                }
            }
            for (String key : body.permissions().keySet()) {
                if (!PERMISSION_DEFAULTS.containsKey(key)) {
                    throw new BadRequestResponse("Choose an action: open, settle, void, reassign, close, reopen or today.");
                }
            }
        }
        BigDecimal floor = null;
        if (rawFloor != null) {
            if (!MONEY.matcher(rawFloor).matches()) {
                throw new BadRequestResponse("Enter the floor as an amount of 0.00 or more, with up to two decimals.");
            }
            floor = new BigDecimal(rawFloor).setScale(2);
        }
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
            }
            if (rawParent != null && !rawParent.isEmpty()) {
                checkParent(sheet, rawParent);
            }
            if (rawDefaultGrade != null && !rawDefaultGrade.isEmpty()
                    && !GradeController.grades(c, sheet).contains(rawDefaultGrade)) {
                throw new BadRequestResponse("Enter the default grade as one of the grades, or leave it blank for A.");
            }
            // Every from-date is checked before anything is written.
            java.time.LocalDate today = SheetController.today(c, sheet);
            Map<String, java.time.LocalDate> froms = new TreeMap<>();
            for (String key : DATED_KEYS) {
                froms.put(key, fromDate(body, key));
            }
            if (rawLimit != null) {
                recordDated(ctx, c, sheet, "clerk-limit", limit == null ? null : limit.toPlainString(), froms, today);
            }
            for (String grade : GRADES_ORDERED) {
                if (gradeLimit.containsKey(grade)) {
                    recordDated(ctx, c, sheet, "clerk-limit-" + grade, gradeLimit.get(grade).toPlainString(), froms, today);
                } else if (gradeLimitCleared.contains(grade)) {
                    recordDated(ctx, c, sheet, "clerk-limit-" + grade, null, froms, today);
                }
            }
            if (floor != null) {
                recordDated(ctx, c, sheet, "floor", floor.toPlainString(), froms, today);
            }
            if (terms != null) {
                recordDated(ctx, c, sheet, "terms", String.valueOf(terms), froms, today);
            }
            for (String grade : GRADES_ORDERED) {
                if (gradeTerms.containsKey(grade)) {
                    recordDated(ctx, c, sheet, "terms-" + grade, String.valueOf(gradeTerms.get(grade)), froms, today);
                } else if (gradeTermsCleared.contains(grade)) {
                    recordDated(ctx, c, sheet, "terms-" + grade, null, froms, today);
                }
            }
            for (String grade : GRADES_ORDERED) {
                if (gradeGrace.containsKey(grade)) {
                    recordDated(ctx, c, sheet, "grace-" + grade, String.valueOf(gradeGrace.get(grade)), froms, today);
                } else if (gradeGraceCleared.contains(grade)) {
                    recordDated(ctx, c, sheet, "grace-" + grade, null, froms, today);
                }
            }
            if (latePct != null) {
                recordDated(ctx, c, sheet, "late-pct", latePct.toPlainString(), froms, today);
            }
            if (rawPolicy != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setObject(1, policyDate == null ? null : java.sql.Date.valueOf(policyDate), java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=policy-date",
                        "value=" + (policyDate == null ? "" : policyDate.toString()));
            }
            if (rawNumbering != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setObject(1, numberingFrom == null ? null : java.sql.Date.valueOf(numberingFrom), java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=period-numbering-from",
                        "value=" + (numberingFrom == null ? "" : numberingFrom.toString()));
            }
            if (rawEntry != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET entry_date = ? WHERE id = ?")) {
                    ps.setObject(1, entryDate == null ? null : java.sql.Date.valueOf(entryDate), java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=entry-date",
                        "value=" + (entryDate == null ? "" : entryDate.toString()));
            }
            if (rawGrace != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET grace_days = ? WHERE id = ?")) {
                    ps.setObject(1, graceDays, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=grace-days",
                        "value=" + (graceDays == null ? "" : graceDays.toString()));
            }
            if (fiscalStartMonth != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                    ps.setInt(1, fiscalStartMonth);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=fiscal-start-month",
                        "value=" + fiscalStartMonth);
            }
            if (rawPot != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, pot);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                // The pot as it stood on each day is kept too (from the sheet's today), for the cut history.
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO setting_dated (sheet_id, setting_key, from_date, setting_value) KEY (sheet_id, setting_key, from_date)"
                                + " VALUES (?, 'pot', ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, java.sql.Date.valueOf(SheetController.today(c, sheet)));
                    ps.setString(3, pot == null ? null : pot.toPlainString());
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=pot",
                        "value=" + (pot == null ? "" : pot.toPlainString()));
            }
            if (rawAlert != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, alertThreshold);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=alert-threshold",
                        "value=" + (alertThreshold == null ? "" : alertThreshold.toPlainString()));
            }
            if (rawEscalate != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET escalate_after = ? WHERE id = ?")) {
                    ps.setObject(1, escalateAfter, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=escalate-after",
                        "value=" + (escalateAfter == null ? "" : escalateAfter.toString()));
            }
            if (rawScoreLog != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                    ps.setBoolean(1, rawScoreLog.equals("on"));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=score-log", "value=" + rawScoreLog);
            }
            if (rawScoreMid != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_mid = ? WHERE id = ?")) {
                    ps.setObject(1, scoreMid, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=score-mid",
                        "value=" + (scoreMid == null ? "" : scoreMid.toString()));
            }
            if (rawScoreHigh != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_high = ? WHERE id = ?")) {
                    ps.setObject(1, scoreHigh, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=score-high",
                        "value=" + (scoreHigh == null ? "" : scoreHigh.toString()));
            }
            if (rawMaxOpen != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET max_open = ? WHERE id = ?")) {
                    ps.setObject(1, maxOpen, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=max-open",
                        "value=" + (maxOpen == null ? "" : maxOpen.toString()));
            }
            if (rawSla != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET review_sla = ? WHERE id = ?")) {
                    ps.setObject(1, reviewSla, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=review-sla",
                        "value=" + (reviewSla == null ? "" : reviewSla.toString()));
            }
            if (rawPendingSla != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pending_sla = ? WHERE id = ?")) {
                    ps.setObject(1, pendingSla, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=pending-sla",
                        "value=" + (pendingSla == null ? "" : pendingSla.toString()));
            }
            if (rawKinds != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                    ps.setString(1, proofKinds);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=proof-kinds",
                        "value=" + (proofKinds == null ? "" : proofKinds));
            }
            if (rawDefaultGrade != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                    ps.setString(1, rawDefaultGrade.isEmpty() ? null : rawDefaultGrade);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=default-grade", "value=" + rawDefaultGrade);
            }
            if (rawParent != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET parent_id = ? WHERE id = ?")) {
                    ps.setString(1, rawParent.isEmpty() ? null : rawParent);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=parent", "value=" + rawParent);
            }
            if (rawCap != null) {
                recordDated(ctx, c, sheet, "cap", cap == null ? null : cap.toPlainString(), froms, today);
            }
            if (rawRounding != null) {
                recordDated(ctx, c, sheet, "rounding", rawRounding.isEmpty() ? null : rawRounding, froms, today);
            }
            if (rawThreshold != null) {
                recordDated(ctx, c, sheet, "proof-threshold", threshold == null ? null : threshold.toPlainString(), froms,
                        today);
            }
            for (String grade : GRADES_ORDERED) {
                if (gradeProof.containsKey(grade)) {
                    recordDated(ctx, c, sheet, "proof-threshold-" + grade, gradeProof.get(grade).toPlainString(), froms, today);
                } else if (gradeProofCleared.contains(grade)) {
                    recordDated(ctx, c, sheet, "proof-threshold-" + grade, null, froms, today);
                }
            }
            if (rawNoteThreshold != null) {
                recordDated(ctx, c, sheet, "note-threshold", noteThreshold == null ? null : noteThreshold.toPlainString(),
                        froms, today);
            }
            if (rawReviewThreshold != null) {
                recordDated(ctx, c, sheet, "review-threshold",
                        reviewThreshold == null ? null : reviewThreshold.toPlainString(), froms, today);
            }
            for (Map.Entry<String, String> e : perms.entrySet()) {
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
                Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=perm-" + e.getKey(), "value=" + e.getValue());
            }
            ctx.json(settings(c, sheet));
        }
    }

    /** The roles listed, trimmed and joined by commas ("" when blank); refuses a name that is not a role. */
    private static String normaliseRoles(String action, String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        List<String> out = new ArrayList<>();
        for (String part : trimmed.split(",", -1)) {
            String role = part.trim();
            if (!ROLES.contains(role)) {
                throw new BadRequestResponse("Enter the roles that may " + action
                        + " as a comma separated list of clerk and steward, or leave it blank for the standing rule.");
            }
            if (!out.contains(role)) {
                out.add(role);
            }
        }
        return String.join(",", out);
    }

    /** The roles set for the action on the sheet; "" when none is set (the standing rule applies). */
    private static Map<String, String> permissionsSet(Connection c, String sheet) throws SQLException {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String action : PERMISSION_DEFAULTS.keySet()) {
            out.put(action, "");
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT action, roles FROM sheet_permission WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return out;
    }

    /** Whether the user's role on the sheet may take the action under its permission matrix. */
    static boolean allowed(Connection c, String sheet, String user, String action) throws SQLException {
        String roles = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT roles FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, action);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    roles = rs.getString(1);
                }
            }
        }
        if (roles == null || roles.isBlank()) {
            roles = PERMISSION_DEFAULTS.get(action);
        }
        String role = roleOf(c, sheet, user);
        if (RESTRICTED.equals(role)) {
            role = CLERK; // a restricted user takes actions as a clerk
        }
        return List.of(roles.split(",")).contains(role);
    }

    /** POST /api/sheets/{id}/roles — body {@code {"user": ..., "role": "clerk"|"steward"|"viewer"|"restricted"}}. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        RoleRequest body = ctx.bodyAsClass(RoleRequest.class);
        String user = body == null || body.user() == null ? "" : body.user().trim();
        String role = body == null || body.role() == null ? "" : body.role().trim();
        if (user.isEmpty()) {
            throw new BadRequestResponse("Enter a user name.");
        }
        if (!ASSIGNABLE_ROLES.contains(role)) {
            throw new BadRequestResponse("Choose a role: clerk, steward, viewer or restricted.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.change("ROLE_SET", sheet, Audit.user(ctx), "user=" + user, "role=" + role);
            ctx.json(settings(c, sheet));
        }
    }

    /**
     * The role the user acts in on the sheet: steward while a delegation of the steward role to
     * them holds the sheet's today, otherwise their own role.
     */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        if (DelegationController.delegatorOf(c, sheet, user) != null) {
            return STEWARD;
        }
        return ownRoleOf(c, sheet, user);
    }

    /** The user's own role on the sheet: clerk unless they were made a steward or a viewer. */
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

    /** The from-date given for the key: blank (or left out) is the sheet's today; null when blank. */
    private static java.time.LocalDate fromDate(SettingsRequest body, String key) {
        String raw = body == null || body.from() == null || body.from().get(key) == null ? "" : body.from().get(key).trim();
        if (raw.isEmpty()) {
            return null;
        }
        String refusal = "Enter the from-date for " + key + " as YYYY-MM-DD, or leave it blank for the sheet's today.";
        if (!DATE.matcher(raw).matches()) {
            throw new BadRequestResponse(refusal);
        }
        try {
            return java.time.LocalDate.parse(raw);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse(refusal);
        }
    }

    /**
     * Records the key's value (null: blank) from its from-date (none given: the sheet's today),
     * replacing a value already recorded from that date, and audits it (with from= when one was given).
     */
    private static void recordDated(Context ctx, Connection c, String sheet, String key, String value,
            Map<String, java.time.LocalDate> froms, java.time.LocalDate today) throws SQLException {
        java.time.LocalDate given = froms.get(key);
        java.time.LocalDate from = given != null ? given : today;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO setting_dated (sheet_id, setting_key, from_date, setting_value) KEY (sheet_id, setting_key, from_date)"
                        + " VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, java.sql.Date.valueOf(from));
            ps.setString(4, value);
            ps.executeUpdate();
        }
        if (POLICY_KEYS.contains(key)) {
            recordPolicyVersion(c, sheet, key, from, value);
        }
        if (given != null) {
            Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=" + key, "value=" + (value == null ? "" : value),
                    "from=" + given);
        } else {
            Audit.change("SETTING_CHANGED", sheet, Audit.user(ctx), "key=" + key, "value=" + (value == null ? "" : value));
        }
    }

    /** Records a change to a policy setting as the sheet's next policy version, from the from-date. */
    private static void recordPolicyVersion(Connection c, String sheet, String key, java.time.LocalDate from,
            String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting_value)"
                        + " SELECT ?, COALESCE(MAX(version), 0) + 1, ?, ?, ? FROM policy_version WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setObject(3, from == null ? null : java.sql.Date.valueOf(from), java.sql.Types.DATE);
            ps.setString(4, value);
            ps.setString(5, sheet);
            ps.executeUpdate();
        }
    }

    /**
     * GET /api/sheets/{id}/policy — the sheet's policy versions, oldest first: each with its number,
     * from-date ("" when it has none), the key and value its change set, and how many of the sheet's
     * claims (a deleted one counts nowhere) have it as their policy version.
     */
    public static void policy(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<PolicyLine> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT pv.version, pv.from_date, pv.setting_key, pv.setting_value,"
                                + " (SELECT COUNT(*) FROM claim cl WHERE cl.sheet_id = pv.sheet_id AND cl.status <> 'DELETED'"
                                + "   AND (SELECT COUNT(*) FROM policy_version p2 WHERE p2.sheet_id = pv.sheet_id"
                                + "        AND (p2.from_date IS NULL OR p2.from_date <= cl.claim_date)) = pv.version)"
                                + " FROM policy_version pv WHERE pv.sheet_id = ? ORDER BY pv.version")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date d = rs.getDate(2);
                    out.add(new PolicyLine(rs.getInt(1), d == null ? "" : d.toLocalDate().toString(), rs.getString(3),
                            Objects.requireNonNullElse(rs.getString(4), ""), rs.getInt(5), "0.00"));
                }
            }
            if (!out.isEmpty()) {
                java.util.Map<Integer, java.math.BigDecimal> dues = policyDues(c, sheet, out);
                out.replaceAll(l -> new PolicyLine(l.version(), l.from(), l.key(), l.value(), l.claims(),
                        dues.getOrDefault(l.version(), java.math.BigDecimal.ZERO.setScale(2)).toPlainString()));
            }
        }
        ctx.json(out);
    }

    /**
     * Per policy version: the due of its claims that count toward the totals ({@link ClaimController#counts}),
     * each claim's figure as the totals take it (late charge and floor included; one with none, n/a,
     * adds nothing), added up. A claim's version is the number of versions from on or before its date.
     */
    private static java.util.Map<Integer, java.math.BigDecimal> policyDues(Connection c, String sheet, List<PolicyLine> versions)
            throws SQLException {
        java.util.Map<Integer, java.math.BigDecimal> out = new java.util.HashMap<>();
        java.time.LocalDate today = SheetController.today(c, sheet);
        ClaimController.Late late = ClaimController.late(c, sheet);
        java.util.Map<Long, List<PersonController.Hold>> holds = today == null ? java.util.Map.of()
                : PersonController.countingHoldsBySheet(c, sheet, today);
        for (java.util.Map.Entry<Long, List<ClaimController.Claim>> e : ClaimController.claimsBySheet(c, sheet).entrySet()) {
            List<PersonController.Hold> held = holds.getOrDefault(e.getKey(), List.of());
            for (ClaimController.Claim claim : e.getValue()) {
                if ("DELETED".equals(claim.status()) || !ClaimController.counts(claim, held)) {
                    continue;
                }
                java.time.LocalDate dated = java.time.LocalDate.parse(claim.date());
                int version = (int) versions.stream()
                        .filter(v -> v.from().isEmpty() || !java.time.LocalDate.parse(v.from()).isAfter(dated)).count();
                if (version == 0) {
                    continue;
                }
                java.math.BigDecimal figure = ClaimController.withLate(ClaimController.figureOf(c, sheet, claim), late, claim);
                if (figure != null) {
                    out.merge(version, figure, java.math.BigDecimal::add);
                }
            }
        }
        out.replaceAll((k, v) -> v.setScale(2, java.math.RoundingMode.HALF_EVEN));
        return out;
    }

    /**
     * One policy version as listed: its number, from-date ("" when none), key, value, claim count and
     * the due-total of those of its claims that count.
     */
    public record PolicyLine(int version, String from, String key, String value, int claims, String dueTotal) {
    }

    /** The from-date of each of the sheet's policy versions, in version order ("" when it has none). */
    static List<String> policyVersions(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date d = rs.getDate(1);
                    out.add(d == null ? "" : d.toLocalDate().toString());
                }
            }
        }
        return out;
    }

    /** Every value recorded for the sheet's dated settings: by key, then by from-date (a blank value is ""). */
    static Map<String, java.util.NavigableMap<java.time.LocalDate, String>> history(Connection c, String sheet)
            throws SQLException {
        Map<String, java.util.NavigableMap<java.time.LocalDate, String>> out = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting_value FROM setting_dated WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String v = rs.getString(3);
                    out.computeIfAbsent(rs.getString(1), k -> new TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), v == null ? "" : v);
                }
            }
        }
        return out;
    }

    /** The key's value in force on the date: the one with the latest from-date on or before it; null when none or blank. */
    static String valueOn(Connection c, String sheet, String key, java.time.LocalDate date) throws SQLException {
        if (date == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_value FROM setting_dated WHERE sheet_id = ? AND setting_key = ? AND from_date <= ?"
                        + " ORDER BY from_date DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                String v = rs.next() ? rs.getString(1) : null;
                return v == null || v.isEmpty() ? null : v;
            }
        }
    }

    /** The key's value in force on the date in a history read by {@link #history}; null when none or blank. */
    static String valueOn(Map<String, java.util.NavigableMap<java.time.LocalDate, String>> history, String key,
            java.time.LocalDate date) {
        java.util.NavigableMap<java.time.LocalDate, String> values = history.get(key);
        Map.Entry<java.time.LocalDate, String> e = values == null || date == null ? null : values.floorEntry(date);
        return e == null || e.getValue().isEmpty() ? null : e.getValue();
    }

    /** The sheet's clerk limit in force on the date; null when there is none. */
    static BigDecimal clerkLimitOn(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "clerk-limit", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The clerk limit in force on the date (a claim's own date) for a claim of the grade: the grade's
     * own limit in force then when one is set (key clerk-limit-&lt;grade&gt;), else the sheet's; null when none.
     */
    static BigDecimal clerkLimitOn(Connection c, String sheet, String grade, java.time.LocalDate date)
            throws SQLException {
        if (grade != null) {
            String v = valueOn(c, sheet, "clerk-limit-" + grade, date);
            if (v != null) {
                return new BigDecimal(v).setScale(2);
            }
        }
        return clerkLimitOn(c, sheet, date);
    }

    /**
     * The cap in force on the date (the date of a person's latest claim that counts): a person's
     * due-total is at most it; null when there is none.
     */
    static BigDecimal capOn(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "cap", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** The due-total capped: at most the sheet's cap (none: as it is). */
    static BigDecimal capped(BigDecimal due, BigDecimal cap) {
        return cap != null && due.compareTo(cap) > 0 ? cap : due;
    }

    /**
     * The proof threshold in force on the date: a claim whose due is above it cannot be settled or
     * approved while it has no proofs; null when there is none.
     */
    static BigDecimal proofThresholdOn(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "proof-threshold", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The proof threshold in force for a claim of the grade dated on the date: the grade's own
     * threshold in force then when one is set (key proof-threshold-&lt;grade&gt;), else the sheet's.
     */
    static BigDecimal proofThresholdOn(Connection c, String sheet, String grade, java.time.LocalDate date)
            throws SQLException {
        if (grade != null) {
            String v = valueOn(c, sheet, "proof-threshold-" + grade, date);
            if (v != null) {
                return new BigDecimal(v).setScale(2);
            }
        }
        return proofThresholdOn(c, sheet, date);
    }

    /**
     * The note threshold in force on the date: a claim whose due is above it cannot be opened while
     * its note is empty; null when there is none.
     */
    static BigDecimal noteThresholdOn(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "note-threshold", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The review threshold in force on the date: a claim whose due is above it goes to REVIEW when
     * opened, for a steward to review into OPEN; null when there is none.
     */
    static BigDecimal reviewThresholdOn(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "review-threshold", date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The rounding mode in force on the date, from the history read by {@link #history}; null when
     * none (the claim then rounds by the policy date).
     */
    static java.math.RoundingMode roundingOn(Map<String, java.util.NavigableMap<java.time.LocalDate, String>> history,
            java.time.LocalDate date) {
        String v = valueOn(history, "rounding", date);
        if (v == null) {
            return null;
        }
        return "half-up".equals(v) ? java.math.RoundingMode.HALF_UP : java.math.RoundingMode.HALF_EVEN;
    }

    /** The floor in force on the date: a claim's live due is at least it (1.00 before any is recorded). */
    static BigDecimal floorOn(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "floor", date);
        return v == null ? START_FLOOR : new BigDecimal(v).setScale(2);
    }

    /** The floor in force on the date, from the history read by {@link #history} (1.00 before any is recorded). */
    static BigDecimal floorOn(Map<String, java.util.NavigableMap<java.time.LocalDate, String>> history,
            java.time.LocalDate date) {
        String v = valueOn(history, "floor", date);
        return v == null ? START_FLOOR : new BigDecimal(v).setScale(2);
    }

    /** The sheet's terms in force on the date, in days (14 before any is recorded). */
    static int termsOn(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "terms", date);
        return v == null ? START_TERMS : Integer.parseInt(v);
    }

    /** The terms in force for the grade on the date: its own, else the sheet's. */
    static int termsFor(Connection c, String sheet, String grade, java.time.LocalDate date) throws SQLException {
        String own = valueOn(c, sheet, "terms-" + grade, date);
        return own != null ? Integer.parseInt(own) : termsOn(c, sheet, date);
    }

    /** The late percent in force on the date, from the history read by {@link #history} (0.00 before any is recorded). */
    static BigDecimal latePctOn(Map<String, java.util.NavigableMap<java.time.LocalDate, String>> history,
            java.time.LocalDate date) {
        String v = valueOn(history, "late-pct", date);
        return v == null ? START_LATE_PCT : new BigDecimal(v).setScale(2);
    }

    /** The sheet's policy date as set; null when blank (the sheet's today is then the policy date). */
    static java.time.LocalDate policyDateSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The policy date in force: the one set, else the sheet's today. */
    static java.time.LocalDate policyDate(Connection c, String sheet) throws SQLException {
        java.time.LocalDate set = policyDateSet(c, sheet);
        return set != null ? set : SheetController.today(c, sheet);
    }

    /** The sheet's period numbering from date; null when blank (period numbering is off). */
    static java.time.LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's entry date; null when blank (off). */
    static java.time.LocalDate entryDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT entry_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The default date of a new claim: the entry date while set, else the sheet's today. */
    static java.time.LocalDate entryDefault(Connection c, String sheet) throws SQLException {
        java.time.LocalDate set = entryDate(c, sheet);
        return set != null ? set : SheetController.today(c, sheet);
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

    /**
     * The sheet's proof kinds, in the order set; empty when blank (none). While set, a claim due
     * above the proof threshold needs a proof of each listed kind to be settled or approved.
     */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        String v = proofKindsString(c, sheet);
        return v.isEmpty() ? List.of() : List.of(v.split(","));
    }

    /**
     * The grade a new person takes when none is given: the sheet's default grade, A when blank or
     * when the default grade is retired.
     */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String set = defaultGradeString(c, sheet);
        return set.isEmpty() || GradeController.isRetired(c, sheet, set) ? "A" : set;
    }

    private static String defaultGradeString(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Objects.requireNonNullElse(rs.getString(1), "") : "";
            }
        }
    }

    private static String proofKindsString(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_kinds FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Objects.requireNonNullElse(rs.getString(1), "") : "";
            }
        }
    }

    /** The sheet's review SLA in days; null when blank (none). */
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

    /** Whether the sheet's score log is on. */
    static boolean scoreLog(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT score_log FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** The most OPEN or PENDING claims a person may have; null: none. */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        return sheetInt(c, sheet, "max_open");
    }

    /** A whole-number column of the sheet (a score threshold); null when blank. */

    private static Integer sheetInt(Connection c, String sheet, String column) throws SQLException {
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

    /** The sheet's escalation gap in days; null when blank (off). */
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

    /** The sheet's grace days; null when blank (off). */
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

    /**
     * Refuses a parent that is the sheet itself, a sheet that has never been loaded, or a sheet that
     * has this sheet as an ancestor.
     */
    private static void checkParent(String sheet, String parent) throws SQLException {
        if (parent.equals(sheet)) {
            throw new BadRequestResponse("A sheet cannot be its own parent.");
        }
        try (Connection p = Database.primary().getConnection()) {
            if (!sheetExists(p, parent)) {
                throw new BadRequestResponse("Enter the id of a sheet that has been loaded as the parent.");
            }
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String at = parent; at != null && seen.add(at); at = parent(p, at)) {
                if (at.equals(sheet)) {
                    throw new BadRequestResponse("The parent cannot be a sheet that has this sheet as an ancestor.");
                }
            }
        }
    }

    private static boolean sheetExists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's parent sheet id; null when none. */
    static String parent(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent_id FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's pot; null when blank (none). */
    static BigDecimal pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /** The sheet's alert threshold; null when blank (off). */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    private static Settings settings(Connection c, String sheet) throws SQLException {
        java.time.LocalDate today = SheetController.today(c, sheet);
        Map<String, java.util.NavigableMap<java.time.LocalDate, String>> history = history(c, sheet);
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
        Map<String, Integer> gradeTerms = new TreeMap<>();
        for (String grade : GRADES_ORDERED) {
            String own = valueOn(history, "terms-" + grade, today);
            if (own != null) {
                gradeTerms.put(grade, Integer.parseInt(own));
            }
        }
        Map<String, List<Dated>> dated = new TreeMap<>();
        for (Map.Entry<String, java.util.NavigableMap<java.time.LocalDate, String>> e : history.entrySet()) {
            List<Dated> list = new ArrayList<>();
            e.getValue().forEach((from, value) -> list.add(new Dated(from.toString(), value)));
            dated.put(e.getKey(), list);
        }
        String limit = valueOn(history, "clerk-limit", today);
        String floor = valueOn(history, "floor", today);
        String terms = valueOn(history, "terms", today);
        String cap = valueOn(history, "cap", today);
        return new Settings(limit, floor == null ? START_FLOOR.toPlainString() : floor,
                terms == null ? START_TERMS : Integer.parseInt(terms), latePctOn(history, today).toPlainString(), roles,
                policyDateSetString(c, sheet), periodNumberingFromString(c, sheet), gradeTerms, cap == null ? "" : cap,
                dated, permissionsSet(c, sheet), graceString(c, sheet), entryDateString(c, sheet),
                potString(c, sheet), Objects.requireNonNullElse(parent(c, sheet), ""), fiscalStartMonth(c, sheet), alertThresholdString(c, sheet),
                Objects.toString(escalateAfter(c, sheet), ""), Objects.toString(reviewSla(c, sheet), ""),
                proofKindsString(c, sheet), defaultGradeString(c, sheet),
                Objects.toString(sheetInt(c, sheet, "score_mid"), ""), Objects.toString(sheetInt(c, sheet, "score_high"), ""),
                scoreLog(c, sheet) ? "on" : "", Objects.toString(maxOpen(c, sheet), ""),
                Objects.toString(sheetInt(c, sheet, "pending_sla"), ""), policyVersions(c, sheet));
    }

    private static String potString(Connection c, String sheet) throws SQLException {
        BigDecimal p = pot(c, sheet);
        return p == null ? "" : p.setScale(2).toPlainString();
    }

    private static String alertThresholdString(Connection c, String sheet) throws SQLException {
        BigDecimal t = alertThreshold(c, sheet);
        return t == null ? "" : t.setScale(2).toPlainString();
    }

    private static String graceString(Connection c, String sheet) throws SQLException {
        Integer g = graceDays(c, sheet);
        return g == null ? "" : g.toString();
    }

    private static String policyDateSetString(Connection c, String sheet) throws SQLException {
        java.time.LocalDate d = policyDateSet(c, sheet);
        return d == null ? "" : d.toString();
    }

    private static String entryDateString(Connection c, String sheet) throws SQLException {
        java.time.LocalDate d = entryDate(c, sheet);
        return d == null ? "" : d.toString();
    }

    private static String periodNumberingFromString(Connection c, String sheet) throws SQLException {
        java.time.LocalDate d = periodNumberingFrom(c, sheet);
        return d == null ? "" : d.toString();
    }

    public record SettingsRequest(String clerkLimit, String floor, String terms, String latePct, String policyDate,
            String periodNumberingFrom, Map<String, String> gradeTerms, String cap, Map<String, String> from,
            String proofThreshold, Map<String, String> permissions, String graceDays, String noteThreshold,
            String entryDate, Map<String, String> gradeGrace, Map<String, String> gradeProofThreshold, String pot, String parent,
            String fiscalStartMonth, String alertThreshold, String rounding, String reviewThreshold,
            String escalateAfter, String reviewSla, String proofKinds, String defaultGrade,
            Map<String, String> gradeClerkLimit, String scoreMid, String scoreHigh, String scoreLog, String maxOpen, String pendingSla) {
    }

    public record RoleRequest(String user, String role) {
    }

    public record Role(String user, String role) {
    }

    /** The sheet's settings; {@code clerkLimit} is null when there is no limit. */
    public record Settings(String clerkLimit, String floor, int terms, String latePct, List<Role> roles,
            String policyDate, String periodNumberingFrom, Map<String, Integer> gradeTerms, String cap,
            Map<String, List<Dated>> history, Map<String, String> permissions, String graceDays,
            String entryDate, String pot, String parent, int fiscalStartMonth, String alertThreshold,
            String escalateAfter, String reviewSla, String proofKinds, String defaultGrade,
            String scoreMid, String scoreHigh, String scoreLog, String maxOpen, String pendingSla,
            List<String> policyVersions) {
    }

    /** A value recorded from a date; a blank value is "". */
    public record Dated(String from, String value) {
    }
}
