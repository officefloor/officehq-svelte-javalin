package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings: its clerk limit (two decimals, or none), its floor (two decimals, the least
 * a claim's live due can be; 1.00 to start) and the role of each user name
 * (clerk, the default for any name, or steward), and its terms (whole days, 14 to start), and its late percent (two decimals, 0.00 to start: an overdue
 * claim's due gains it of its figure for every full 30 days overdue), and its policy date (blank to
 * start, then the sheet's today: a claim dated before it rounds half up, on or after it half to even),
 * and its rounding mode (half-up or half-even, dated, blank for none: a claim with one in force on its
 * date rounds every live figure by it in place of the policy date),
 * and its period numbering from date (blank, off, to start: while it is a date on or before the sheet's
 * today, a claim settled is numbered within its period), and terms per grade (a grade without its own
 * terms uses the sheet's), and grace days per grade (blank for none; a claim is overdue, and its late
 * charge's 30-day boundaries counted, from its due-by plus the grace of its person's grade on its
 * date). A claim's due-by is fixed when it is created: its date plus the terms of
 * its person's grade in force on that date. Its cap (two decimals, or none): a person's due-total
 * is at most the cap; a due-total of n/a is not capped.
 * Its proof threshold per grade (two decimals, dated, blank for none): a claim's proof threshold is
 * that of its person's grade in force on its date when one is set then, else the sheet's.
 * <p>
 * The settings carrying a figure (the clerk limit, floor, terms, each grade's terms and grace, late percent
 * and cap) are dated: each value holds from its from-date. A claim's floor, late percent and the
 * terms fixing its due-by and its clerk limit are those in force on the claim's date; a person's cap is
 * the one in force on the date of their latest claim that counts. The policy settings (rounding, floor,
 * cap, terms, late percent and clerk limit) are versioned together: every save of one is a new version. The policy date and period numbering date are not dated.
 * <p>
 * Its grace days (a whole number of days, blank for off; not dated): when the sheet's today is
 * changed, every open period whose to-date plus the grace days is before the new today is closed.
 */
public final class SettingsController {

    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");
    private static final Pattern TERMS = Pattern.compile("\\d{1,4}");
    private static final Set<String> ROLES = Set.of("clerk", "steward");

    /** The roles a user name may be assigned: those of the permission matrix, viewer, who may change nothing, and restricted, who sees on the people list only their crews and themselves. */
    private static final Set<String> ASSIGNABLE = Set.of("clerk", "steward", "viewer", "restricted");
    private static final List<String> GRADES = List.of("A", "B", "C");
    /** The settings that are dated: each value holds from a from-date. */
    private static final Set<String> DATED = Set.of("clerk-limit", "floor", "terms", "terms-A", "terms-B", "terms-C", "grace-A", "grace-B", "grace-C", "late-pct", "cap", "proof-threshold", "proof-threshold-A", "proof-threshold-B", "proof-threshold-C", "clerk-limit-A", "clerk-limit-B", "clerk-limit-C", "note-threshold", "review-threshold", "rounding");
    /** The rounding modes a sheet may have: a claim with one in force on its date rounds by it. */
    /** The policy settings, versioned together: every save of one of them is a new policy version. */
    static final Set<String> POLICY = Set.of("rounding", "floor", "cap", "terms", "late-pct", "clerk-limit");
    private static final Set<String> ROUNDINGS = Set.of("half-up", "half-even");

    /** The actions of the permission matrix, in order, and the roles each may be taken by when its entry is blank. */
    static final Map<String, List<String>> STANDING = permissionsStanding();

    private static Map<String, List<String>> permissionsStanding() {
        Map<String, List<String>> m = new java.util.LinkedHashMap<>();
        m.put("open", List.of("clerk", "steward"));
        m.put("settle", List.of("clerk", "steward"));
        m.put("void", List.of("clerk", "steward"));
        m.put("reassign", List.of("steward"));
        m.put("close", List.of("clerk", "steward"));
        m.put("reopen", List.of("steward"));
        // Changing the sheet's today: anyone but a viewer.
        m.put("today", List.of("clerk", "steward", "restricted"));
        return java.util.Collections.unmodifiableMap(m);
    }

    private SettingsController() {
    }

    /**
     * POST /api/sheets/{id}/settings with body {"clerkLimit", "floor", "terms", "latePct", "policyDate", "periodNumberingFrom", "gradeTerms": {grade: days or blank}, "gradeGrace": {grade: days or blank}, "cap", "from": {key: yyyy-MM-dd or blank}}: saves each setting given
     * (a key left out, null, is unchanged). A blank clerk limit is no limit; the floor needs a value.
     * Each setting saved writes its SETTING_CHANGED line; a floor change is followed by the ROLLUP
     * and TOTALS lines for the figures it moved. A dated setting (see {@link #DATED}) is recorded
     * from its from-date, the sheet's today when none is given; a from-date already recorded for it
     * has its value replaced, and its SETTING_CHANGED line ends with from=date when one was given.
     * Returns the settings.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        SettingsRequest req = ctx.bodyAsClass(SettingsRequest.class);
        boolean setLimit = req != null && req.clerkLimit() != null;
        boolean setFloor = req != null && req.floor() != null;
        boolean setTerms = req != null && req.terms() != null;
        boolean setRounding = req != null && req.rounding() != null;
        boolean setLate = req != null && req.latePct() != null;
        boolean setPolicy = req != null && req.policyDate() != null;
        boolean setNumbering = req != null && req.periodNumberingFrom() != null;
        boolean setGrace = req != null && req.graceDays() != null;
        boolean setEntry = req != null && req.entryDate() != null;
        boolean setCap = req != null && req.cap() != null;
        boolean setPot = req != null && req.pot() != null;
        boolean setAlert = req != null && req.alertThreshold() != null;
        boolean setEscalate = req != null && req.escalateAfter() != null;
        boolean setScoreMid = req != null && req.scoreMid() != null;
        boolean setScoreHigh = req != null && req.scoreHigh() != null;
        boolean setScoreLog = req != null && req.scoreLog() != null;
        boolean setReviewSla = req != null && req.reviewSla() != null;
        boolean setPendingSla = req != null && req.pendingSla() != null;
        boolean setMaxOpen = req != null && req.maxOpen() != null;
        boolean setProofKinds = req != null && req.proofKinds() != null;
        boolean setDefaultGrade = req != null && req.defaultGrade() != null;
        boolean setParent = req != null && req.parent() != null;
        boolean setFiscal = req != null && req.fiscalStartMonth() != null;
        boolean setProof = req != null && req.proofThreshold() != null;
        boolean setNote = req != null && req.noteThreshold() != null;
        boolean setReview = req != null && req.reviewThreshold() != null;
        boolean setGradeTerms = req != null && req.gradeTerms() != null && !req.gradeTerms().isEmpty();
        boolean setGradeGrace = req != null && req.gradeGrace() != null && !req.gradeGrace().isEmpty();
        boolean setGradeProof = req != null && req.gradeProof() != null && !req.gradeProof().isEmpty();
        boolean setGradeLimit = req != null && req.gradeLimit() != null && !req.gradeLimit().isEmpty();
        // Each permission entry given, in action order: the roles as a comma separated list ("" for blank).
        Map<String, String> perms = new java.util.LinkedHashMap<>();
        if (req != null && req.permissions() != null) {
            for (String action : req.permissions().keySet()) {
                if (!STANDING.containsKey(action)) {
                    throw new BadRequestResponse("there is no permission for " + action);
                }
            }
            for (String action : STANDING.keySet()) {
                String text = req.permissions().get(action);
                if (text == null) {
                    continue;
                }
                perms.put(action, normalRoles(text));
            }
        }
        boolean setPerms = !perms.isEmpty();
        if (!setPerms && !setLimit && !setFloor && !setRounding && !setTerms && !setLate && !setPolicy && !setNumbering && !setGrace && !setEntry && !setGradeTerms && !setGradeGrace && !setGradeProof && !setGradeLimit && !setCap && !setProof && !setNote && !setReview && !setPot && !setAlert && !setEscalate && !setScoreMid && !setScoreHigh && !setScoreLog && !setReviewSla && !setPendingSla && !setMaxOpen && !setDefaultGrade && !setProofKinds && !setParent && !setFiscal) {
            throw new BadRequestResponse("no setting was given");
        }
        BigDecimal limit = null;
        if (setLimit) {
            String text = req.clerkLimit().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the clerk limit must be 0.00 or more with up to two decimals, or blank");
                }
                limit = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal cap = null;
        if (setCap) {
            String text = req.cap().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the cap must be 0.00 or more with up to two decimals, or blank");
                }
                cap = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal proofThreshold = null;
        if (setProof) {
            String text = req.proofThreshold().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the proof threshold must be 0.00 or more with up to two decimals, or blank");
                }
                proofThreshold = new BigDecimal(text).setScale(2);
            }
        }
        // Each grade's own proof threshold given, in grade order; null clears it (the grade uses the sheet's).
        Map<String, BigDecimal> gradeProof = new java.util.LinkedHashMap<>();
        if (setGradeProof) {
            for (String grade : req.gradeProof().keySet()) {
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("grade must be A, B or C");
                }
            }
            for (String grade : GRADES) {
                String text = req.gradeProof().get(grade);
                if (text == null) {
                    continue;
                }
                text = text.trim();
                if (text.isEmpty()) {
                    gradeProof.put(grade, null);
                } else if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the proof threshold of grade " + grade + " must be 0.00 or more with up to two decimals, or blank");
                } else {
                    gradeProof.put(grade, new BigDecimal(text).setScale(2));
                }
            }
        }
        // Each grade's own clerk limit given, in grade order; null clears it (the grade uses the sheet's).
        Map<String, BigDecimal> gradeLimit = new java.util.LinkedHashMap<>();
        if (setGradeLimit) {
            for (String grade : req.gradeLimit().keySet()) {
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("grade must be A, B or C");
                }
            }
            for (String grade : GRADES) {
                String text = req.gradeLimit().get(grade);
                if (text == null) {
                    continue;
                }
                text = text.trim();
                if (text.isEmpty()) {
                    gradeLimit.put(grade, null);
                } else if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the clerk limit of grade " + grade + " must be 0.00 or more with up to two decimals, or blank");
                } else {
                    gradeLimit.put(grade, new BigDecimal(text).setScale(2));
                }
            }
        }
        BigDecimal noteThreshold = null;
        if (setNote) {
            String text = req.noteThreshold().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the note threshold must be 0.00 or more with up to two decimals, or blank");
                }
                noteThreshold = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal reviewThreshold = null;
        if (setReview) {
            String text = req.reviewThreshold().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the review threshold must be 0.00 or more with up to two decimals, or blank");
                }
                reviewThreshold = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal floor = null;
        if (setFloor) {
            String text = req.floor().trim();
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("the floor must be 0.00 or more with up to two decimals");
            }
            floor = new BigDecimal(text).setScale(2);
        }
        String rounding = null;
        if (setRounding) {
            String text = req.rounding().trim();
            if (!text.isEmpty() && !ROUNDINGS.contains(text)) {
                throw new BadRequestResponse("the rounding mode must be half-up or half-even, or blank");
            }
            rounding = text.isEmpty() ? null : text;
        }
        Integer terms = null;
        if (setTerms) {
            String text = req.terms().trim();
            if (!TERMS.matcher(text).matches()) {
                throw new BadRequestResponse("the terms must be a whole number of days, 0 or more");
            }
            terms = Integer.parseInt(text);
        }
        // Each grade's own terms given, in grade order; null clears them (the grade uses the sheet's).
        Map<String, Integer> gradeTerms = new java.util.LinkedHashMap<>();
        if (setGradeTerms) {
            for (String grade : req.gradeTerms().keySet()) {
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("grade must be A, B or C");
                }
            }
            for (String grade : GRADES) {
                if (!req.gradeTerms().containsKey(grade) || req.gradeTerms().get(grade) == null) {
                    continue;
                }
                String text = req.gradeTerms().get(grade).trim();
                if (text.isEmpty()) {
                    gradeTerms.put(grade, null);
                } else if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("the terms of grade " + grade + " must be a whole number of days, 0 or more, or blank");
                } else {
                    gradeTerms.put(grade, Integer.parseInt(text));
                }
            }
        }
        // Each grade's grace days given, in grade order; null clears them (the grade has none).
        Map<String, Integer> gradeGrace = new java.util.LinkedHashMap<>();
        if (setGradeGrace) {
            for (String grade : req.gradeGrace().keySet()) {
                if (!GRADES.contains(grade)) {
                    throw new BadRequestResponse("grade must be A, B or C");
                }
            }
            for (String grade : GRADES) {
                if (!req.gradeGrace().containsKey(grade) || req.gradeGrace().get(grade) == null) {
                    continue;
                }
                String text = req.gradeGrace().get(grade).trim();
                if (text.isEmpty()) {
                    gradeGrace.put(grade, null);
                } else if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("the grace days of grade " + grade + " must be a whole number of days, 0 or more, or blank");
                } else {
                    gradeGrace.put(grade, Integer.parseInt(text));
                }
            }
        }
        BigDecimal latePct = null;
        BigDecimal pot = null;
        if (setPot) {
            String text = req.pot().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the pot must be 0.00 or more with up to two decimals, or blank");
                }
                pot = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal alertThreshold = null;
        if (setAlert) {
            String text = req.alertThreshold().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("the alert threshold must be 0.00 or more with up to two decimals, or blank");
                }
                alertThreshold = new BigDecimal(text).setScale(2);
            }
        }
        Integer fiscalStartMonth = null;
        if (setFiscal) {
            String text = req.fiscalStartMonth().trim();
            if (!text.matches("[0-9]{1,2}") || Integer.parseInt(text) < 1 || Integer.parseInt(text) > 12) {
                throw new BadRequestResponse("the fiscal year start month must be a whole number from 1 to 12");
            }
            fiscalStartMonth = Integer.parseInt(text);
        }
        if (setLate) {
            String text = req.latePct().trim();
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("the late percent must be 0.00 or more with up to two decimals");
            }
            latePct = new BigDecimal(text).setScale(2);
        }
        java.time.LocalDate policyDate = null;
        if (setPolicy) {
            String text = req.policyDate().trim();
            if (!text.isEmpty()) {
                try {
                    policyDate = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("the policy date must be a date (yyyy-MM-dd), or blank");
                }
            }
        }
        java.time.LocalDate numberingFrom = null;
        if (setNumbering) {
            String text = req.periodNumberingFrom().trim();
            if (!text.isEmpty()) {
                try {
                    numberingFrom = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("the period numbering from date must be a date (yyyy-MM-dd), or blank");
                }
            }
        }
        java.time.LocalDate entryDate = null;
        if (setEntry) {
            String text = req.entryDate().trim();
            if (!text.isEmpty()) {
                try {
                    entryDate = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("the entry date must be a date (yyyy-MM-dd), or blank");
                }
            }
        }
        Integer escalateAfter = null;
        if (setEscalate) {
            String text = req.escalateAfter().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("the escalation gap must be a whole number of days, 0 or more, or blank");
                }
                escalateAfter = Integer.parseInt(text);
            }
        }
        Integer scoreMid = setScoreMid ? scoreThreshold(req.scoreMid(), "mid") : null;
        Integer scoreHigh = setScoreHigh ? scoreThreshold(req.scoreHigh(), "high") : null;
        boolean scoreLog = false;
        if (setScoreLog) {
            String text = req.scoreLog().trim();
            if (!text.isEmpty() && !text.equals("on")) {
                throw new BadRequestResponse("the score log must be on, or blank");
            }
            scoreLog = !text.isEmpty();
        }
        Integer reviewSla = null;
        if (setReviewSla) {
            String text = req.reviewSla().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("the review SLA must be a whole number of days, 0 or more, or blank");
                }
                reviewSla = Integer.parseInt(text);
            }
        }
        // The pending SLA in days: a whole number, 0 or more; blank (null) means none.
        Integer pendingSla = null;
        if (setPendingSla) {
            String text = req.pendingSla().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("the pending SLA must be a whole number of days, 0 or more, or blank");
                }
                pendingSla = Integer.parseInt(text);
            }
        }
        // The maximum of open claims per person: a whole number; blank (null) means none.
        Integer maxOpen = null;
        if (setMaxOpen) {
            String text = req.maxOpen().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("the maximum of open claims must be a whole number, 0 or more, or blank");
                }
                maxOpen = Integer.parseInt(text);
            }
        }
        // The default grade: one of the grades; blank (null) means A.
        String defaultGrade = null;
        if (setDefaultGrade) {
            String text = req.defaultGrade().trim();
            if (!text.isEmpty()) {
                if (!GradeController.isGrade(sheet, text)) {
                    throw new BadRequestResponse("the default grade must be one of the sheet's grades, or blank");
                }
                defaultGrade = text;
            }
        }
        // The proof kinds: each a kind a proof may be, listed once, in the order typed; blank for none.
        String proofKinds = null;
        if (setProofKinds) {
            List<String> kinds = new ArrayList<>();
            String text = req.proofKinds().trim();
            if (!text.isEmpty()) {
                for (String part : text.split(",", -1)) {
                    String kind = part.trim();
                    if (!ClaimController.PROOF_KINDS.contains(kind)) {
                        throw new BadRequestResponse("the proof kinds must be a comma separated list of receipt and photo, or blank");
                    }
                    if (!kinds.contains(kind)) {
                        kinds.add(kind);
                    }
                }
            }
            proofKinds = String.join(",", kinds);
        }
        Integer graceDays = null;
        if (setGrace) {
            String text = req.graceDays().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("the grace days must be a whole number of days, 0 or more, or blank");
                }
                graceDays = Integer.parseInt(text);
            }
        }
        // The from-date given for each dated key (blank or left out: the sheet's today).
        Map<String, java.time.LocalDate> froms = new java.util.HashMap<>();
        if (req != null && req.from() != null) {
            for (Map.Entry<String, String> e : req.from().entrySet()) {
                String text = e.getValue() == null ? "" : e.getValue().trim();
                if (!DATED.contains(e.getKey())) {
                    throw new BadRequestResponse("the setting " + e.getKey() + " is not dated");
                }
                if (text.isEmpty()) {
                    continue;
                }
                try {
                    froms.put(e.getKey(), java.time.LocalDate.parse(text));
                } catch (java.time.format.DateTimeParseException ex) {
                    throw new BadRequestResponse("the from-date of " + e.getKey() + " must be a date (yyyy-MM-dd), or blank");
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            List<Rollup.Snapshot> before = new ArrayList<>();
            List<String> entries = new ArrayList<>();
            java.time.LocalDate today = SheetController.today(c, sheet);
            if (setLimit) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "clerk-limit", limit == null ? null : limit.toPlainString(), froms, today));
            }
            for (Map.Entry<String, BigDecimal> e : gradeLimit.entrySet()) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "clerk-limit-" + e.getKey(),
                        e.getValue() == null ? null : e.getValue().toPlainString(), froms, today));
            }
            if (setFloor) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "floor", floor.toPlainString(), froms, today));
            }
            if (setRounding) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "rounding", rounding, froms, today));
            }
            if (setTerms) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "terms", Integer.toString(terms), froms, today));
            }
            for (Map.Entry<String, Integer> e : gradeTerms.entrySet()) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "terms-" + e.getKey(),
                        e.getValue() == null ? null : Integer.toString(e.getValue()), froms, today));
            }
            for (Map.Entry<String, Integer> e : gradeGrace.entrySet()) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "grace-" + e.getKey(),
                        e.getValue() == null ? null : Integer.toString(e.getValue()), froms, today));
            }
            if (setLate) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "late-pct", latePct.toPlainString(), froms, today));
            }
            if (setPolicy) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setDate(1, policyDate == null ? null : java.sql.Date.valueOf(policyDate));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "policy-date", "value", policyDate == null ? "" : policyDate.toString()));
            }
            if (setNumbering) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setDate(1, numberingFrom == null ? null : java.sql.Date.valueOf(numberingFrom));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "period-numbering-from", "value", numberingFrom == null ? "" : numberingFrom.toString()));
            }
            if (setGrace) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET grace_days = ? WHERE id = ?")) {
                    if (graceDays == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, graceDays);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "grace-days", "value", graceDays == null ? "" : graceDays.toString()));
            }
            if (setEntry) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET entry_date = ? WHERE id = ?")) {
                    ps.setDate(1, entryDate == null ? null : java.sql.Date.valueOf(entryDate));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "entry-date", "value", entryDate == null ? "" : entryDate.toString()));
            }
            if (setCap) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "cap", cap == null ? null : cap.toPlainString(), froms, today));
            }
            if (setPot) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, pot);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO pot_value (sheet_id, set_on, pot) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setObject(2, today);
                    ps.setBigDecimal(3, pot);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "pot", "value", pot == null ? "" : pot.toPlainString()));
            }
            if (setAlert) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, alertThreshold);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "alert-threshold", "value", alertThreshold == null ? "" : alertThreshold.toPlainString()));
            }
            if (setEscalate) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET escalate_after = ? WHERE id = ?")) {
                    if (escalateAfter == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, escalateAfter);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "escalate-after", "value", escalateAfter == null ? "" : escalateAfter.toString()));
            }
            if (setScoreMid) {
                before.add(Rollup.take(c, sheet));
                setScoreColumn(c, sheet, "score_mid", scoreMid);
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "score-mid", "value", scoreMid == null ? "" : scoreMid.toString()));
            }
            if (setScoreHigh) {
                before.add(Rollup.take(c, sheet));
                setScoreColumn(c, sheet, "score_high", scoreHigh);
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "score-high", "value", scoreHigh == null ? "" : scoreHigh.toString()));
            }
            if (setScoreLog) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                    ps.setBoolean(1, scoreLog);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "score-log", "value", scoreLog ? "on" : ""));
            }
            if (setReviewSla) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET review_sla = ? WHERE id = ?")) {
                    if (reviewSla == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, reviewSla);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "review-sla", "value", reviewSla == null ? "" : reviewSla.toString()));
            }
            if (setPendingSla) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pending_sla = ? WHERE id = ?")) {
                    if (pendingSla == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, pendingSla);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "pending-sla", "value", pendingSla == null ? "" : pendingSla.toString()));
            }
            if (setMaxOpen) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET max_open = ? WHERE id = ?")) {
                    if (maxOpen == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, maxOpen);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "max-open", "value", maxOpen == null ? "" : maxOpen.toString()));
            }
            if (setDefaultGrade) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                    ps.setString(1, defaultGrade);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "default-grade", "value", defaultGrade == null ? "" : defaultGrade));
            }
            if (setProofKinds) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                    ps.setString(1, proofKinds.isEmpty() ? null : proofKinds);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user, "key", "proof-kinds", "value", proofKinds));
            }
            if (setFiscal) {
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                    ps.setInt(1, fiscalStartMonth);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user,
                        "key", "fiscal-start-month", "value", Integer.toString(fiscalStartMonth)));
            }
            if (setParent) {
                String parent = req.parent().trim();
                if (!parent.isEmpty()) {
                    checkParent(c, sheet, parent);
                }
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET parent_id = ? WHERE id = ?")) {
                    ps.setString(1, parent.isEmpty() ? null : parent);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                entries.add(Audit.line("SETTING_CHANGED", sheet, user, "key", "parent", "value", parent));
            }
            if (setProof) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "proof-threshold",
                        proofThreshold == null ? null : proofThreshold.toPlainString(), froms, today));
            }
            for (Map.Entry<String, BigDecimal> e : gradeProof.entrySet()) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "proof-threshold-" + e.getKey(),
                        e.getValue() == null ? null : e.getValue().toPlainString(), froms, today));
            }
            if (setNote) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "note-threshold",
                        noteThreshold == null ? null : noteThreshold.toPlainString(), froms, today));
            }
            if (setReview) {
                before.add(Rollup.take(c, sheet));
                entries.add(record(c, sheet, user, "review-threshold",
                        reviewThreshold == null ? null : reviewThreshold.toPlainString(), froms, today));
            }
            for (Map.Entry<String, String> e : perms.entrySet()) {
                before.add(Rollup.take(c, sheet));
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
                entries.add(Audit.line("SETTING_CHANGED", sheet, user, "key", "perm-" + e.getKey(), "value", e.getValue()));
            }
            Audit.commitSteps(c, sheet, user, before, entries);
            ctx.json(view(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/roles with body {"user", "role"}: assigns a user name's role. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        RoleRequest req = ctx.bodyAsClass(RoleRequest.class);
        String name = req == null || req.user() == null ? "" : req.user().trim();
        String role = req == null || req.role() == null ? "" : req.role().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a user name is required");
        }
        if (!ASSIGNABLE.contains(role)) {
            throw new BadRequestResponse("role must be clerk, steward, viewer or restricted");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("ROLE_SET", sheet, user, "user", name, "role", role));
            ctx.json(view(c, sheet));
        }
    }

    /** The sheet's settings, each dated one as in force on the sheet's today: {"clerkLimit": two decimals or null, "floor": two decimals, "terms": days, "latePct": two decimals, "policyDate": yyyy-MM-dd or "", "periodNumberingFrom": yyyy-MM-dd or "", "graceDays": days or "", "gradeTerms": {grade: days}, "gradeGrace": {grade: days}, "roles": [{user, role}] by name, "history": {key: [{from, value}]}}. */
    public static Map<String, Object> view(Connection c, String sheet) throws SQLException {
        BigDecimal limit = clerkLimit(c, sheet);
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
        Map<String, Object> out = new java.util.HashMap<>();
        out.put("clerkLimit", limit == null ? null : limit.toPlainString());
        java.time.LocalDate today = SheetController.today(c, sheet);
        out.put("floor", floor(c, sheet, today).toPlainString());
        out.put("terms", terms(c, sheet, today));
        out.put("gradeTerms", gradeTerms(c, sheet, today));
        out.put("gradeGrace", gradeGrace(c, sheet, today));
        out.put("latePct", latePct(c, sheet, today).toPlainString());
        String mode = rounding(c, sheet, today);
        out.put("rounding", mode == null ? "" : mode);
        java.time.LocalDate policy = storedPolicyDate(c, sheet);
        out.put("policyDate", policy == null ? "" : policy.toString());
        java.time.LocalDate numbering = periodNumberingFrom(c, sheet);
        out.put("periodNumberingFrom", numbering == null ? "" : numbering.toString());
        Integer grace = graceDays(c, sheet);
        out.put("graceDays", grace == null ? "" : grace.toString());
        java.time.LocalDate entry = entryDate(c, sheet);
        out.put("entryDate", entry == null ? "" : entry.toString());
        BigDecimal cap = cap(c, sheet);
        out.put("cap", cap == null ? null : cap.toPlainString());
        BigDecimal pot = pot(c, sheet);
        out.put("pot", pot == null ? null : pot.toPlainString());
        out.put("potHistory", potHistory(c, sheet));
        BigDecimal alert = alertThreshold(c, sheet);
        out.put("alertThreshold", alert == null ? null : alert.toPlainString());
        Integer escalate = escalateAfter(c, sheet);
        out.put("escalateAfter", escalate == null ? "" : escalate.toString());
        Integer mid = scoreSetting(c, sheet, "score_mid");
        out.put("scoreMid", mid == null ? "" : mid.toString());
        Integer high = scoreSetting(c, sheet, "score_high");
        out.put("scoreHigh", high == null ? "" : high.toString());
        out.put("scoreLog", scoreLog(c, sheet) ? "on" : "");
        Integer sla = reviewSla(c, sheet);
        out.put("reviewSla", sla == null ? "" : sla.toString());
        Integer pendingSla = pendingSla(c, sheet);
        out.put("pendingSla", pendingSla == null ? "" : pendingSla.toString());
        Integer max = maxOpen(c, sheet);
        out.put("maxOpen", max == null ? "" : max.toString());
        String storedGrade = storedDefaultGrade(c, sheet);
        out.put("defaultGrade", storedGrade == null ? "" : storedGrade);
        out.put("proofKinds", String.join(",", proofKinds(c, sheet)));
        String parent = parent(c, sheet);
        out.put("parent", parent == null ? "" : parent);
        out.put("fiscalStartMonth", Integer.toString(fiscalStartMonth(c, sheet)));
        out.put("parentRates", RateController.ancestorRates(c, sheet));
        BigDecimal proof = proofThreshold(c, sheet, today);
        out.put("proofThreshold", proof == null ? null : proof.toPlainString());
        out.put("gradeProof", gradeProof(c, sheet, today));
        out.put("gradeLimit", gradeLimit(c, sheet, today));
        BigDecimal note = noteThreshold(c, sheet, today);
        out.put("noteThreshold", note == null ? null : note.toPlainString());
        BigDecimal review = reviewThreshold(c, sheet, today);
        out.put("reviewThreshold", review == null ? null : review.toPlainString());
        out.put("roles", roles);
        out.put("delegations", delegations(c, sheet));
        out.put("permissions", permissions(c, sheet));
        out.put("history", history(c, sheet));
        out.put("policyVersions", policyVersions(c, sheet));
        out.put("policyHistory", policyHistory(c, sheet));
        return out;
    }

    /**
     * Records a dated setting's value (null: none) from its from-date, or the sheet's today when none
     * was given, replacing a value already recorded from that date. Returns its SETTING_CHANGED line.
     */
    private static String record(Connection c, String sheet, String user, String key, String value,
            Map<String, java.time.LocalDate> froms, java.time.LocalDate today) throws SQLException {
        java.time.LocalDate given = froms.get(key);
        java.time.LocalDate from = given == null ? today : given;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO setting_value (sheet_id, setting_key, from_date, setting) KEY (sheet_id, setting_key, from_date) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, java.sql.Date.valueOf(from));
            ps.setString(4, value);
            ps.executeUpdate();
        }
        if (POLICY.contains(key)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting) SELECT ?, "
                            + "COALESCE(MAX(version), 0) + 1, ?, ?, ? FROM policy_version WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, key);
                ps.setDate(3, java.sql.Date.valueOf(from));
                ps.setString(4, value);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
        }
        String shown = value == null ? "" : value;
        return given == null
                ? Audit.line("SETTING_CHANGED", sheet, user, "key", key, "value", shown)
                : Audit.line("SETTING_CHANGED", sheet, user, "key", key, "value", shown, "from", given.toString());
    }

    /**
     * The sheet's policy versions in the order made (version 1 first): each one's from-date
     * (yyyy-MM-dd), or null when it has none (it counts always).
     */
    static List<String> policyVersions(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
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
     * The sheet's policy versions in the order made (version 1 first), each as
     * {"version", "key", "from": yyyy-MM-dd or null, "value": text or null}.
     */
    static List<Map<String, Object>> policyHistory(Connection c, String sheet) throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version, setting_key, from_date, setting FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> v = new java.util.LinkedHashMap<>();
                    v.put("version", rs.getInt(1));
                    v.put("key", rs.getString(2));
                    java.sql.Date d = rs.getDate(3);
                    v.put("from", d == null ? null : d.toLocalDate().toString());
                    v.put("value", rs.getString(4));
                    out.add(v);
                }
            }
        }
        return out;
    }

    /** Every dated value recorded, by key: [{"from": yyyy-MM-dd, "value": text or null}] by from-date. */
    static Map<String, List<Dated>> history(Connection c, String sheet) throws SQLException {
        Map<String, List<Dated>> out = new java.util.TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting FROM setting_value WHERE sheet_id = ? ORDER BY setting_key, from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                            .add(new Dated(rs.getDate(2).toLocalDate().toString(), rs.getString(3)));
                }
            }
        }
        return out;
    }

    /**
     * A dated setting's value in force on {@code date}: the one recorded with the latest from-date
     * on or before it; null when it is none or nothing is recorded on or before it.
     */
    private static String valueOn(Connection c, String sheet, String key, java.time.LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting FROM setting_value WHERE sheet_id = ? AND setting_key = ? AND from_date <= ? "
                        + "ORDER BY from_date DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static BigDecimal moneyOn(Connection c, String sheet, String key, java.time.LocalDate date, BigDecimal start)
            throws SQLException {
        String v = valueOn(c, sheet, key, date);
        return v == null ? start : new BigDecimal(v).setScale(2);
    }

    /** The sheet's clerk limit in force on its today, or null when it has none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        return moneyOn(c, sheet, "clerk-limit", SheetController.today(c, sheet), null);
    }

    /** Each grade's own clerk limit in force on {@code date}, by grade; a grade without one then is left out. */
    static Map<String, String> gradeLimit(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        Map<String, String> out = new java.util.TreeMap<>();
        for (String grade : GRADES) {
            BigDecimal v = moneyOn(c, sheet, "clerk-limit-" + grade, date, null);
            if (v != null) {
                out.put(grade, v.toPlainString());
            }
        }
        return out;
    }

    /**
     * The clerk limit in force for a claim of the person dated {@code date}: the limit, in force on
     * that date, of the person's grade then when one is set; else the sheet's in force then. Null
     * when there is none.
     */
    static BigDecimal clerkLimitFor(Connection c, String sheet, long personId, java.time.LocalDate date)
            throws SQLException {
        List<PersonController.DatedGrade> grades = PersonController.gradesBySheet(c, sheet).get(personId);
        String grade = grades == null ? null : PersonController.gradeOn(grades, date);
        BigDecimal own = grade == null ? null : moneyOn(c, sheet, "clerk-limit-" + grade, date, null);
        return own != null ? own : moneyOn(c, sheet, "clerk-limit", date, null);
    }

    /**
     * The sheet's proof threshold in force on {@code date}, or null when it has none: a claim dated
     * then whose due is above it is not settled or approved while it has no proof.
     */
    static BigDecimal proofThreshold(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "proof-threshold", date, null);
    }

    /** Each grade's own proof threshold in force on {@code date}, by grade; a grade without one then is left out. */
    static Map<String, String> gradeProof(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        Map<String, String> out = new java.util.TreeMap<>();
        for (String grade : GRADES) {
            BigDecimal v = moneyOn(c, sheet, "proof-threshold-" + grade, date, null);
            if (v != null) {
                out.put(grade, v.toPlainString());
            }
        }
        return out;
    }

    /**
     * The proof threshold in force for a claim of the person dated {@code date}: the threshold, in
     * force on that date, of the person's grade in force on that date when one is set; else the
     * sheet's in force then. Null when there is none.
     */
    static BigDecimal proofThresholdFor(Connection c, String sheet, long personId, java.time.LocalDate date)
            throws SQLException {
        List<PersonController.DatedGrade> grades = PersonController.gradesBySheet(c, sheet).get(personId);
        String grade = grades == null ? null : PersonController.gradeOn(grades, date);
        BigDecimal own = grade == null ? null : moneyOn(c, sheet, "proof-threshold-" + grade, date, null);
        return own != null ? own : proofThreshold(c, sheet, date);
    }

    /**
     * The sheet's note threshold in force on {@code date}, or null when it has none: a claim dated
     * then whose due is above it is not opened while its note is empty.
     */
    static BigDecimal noteThreshold(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "note-threshold", date, null);
    }

    /**
     * The sheet's review threshold in force on {@code date}, or null when it has none: a claim dated
     * then whose due is above it goes to REVIEW when opened.
     */
    static BigDecimal reviewThreshold(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "review-threshold", date, null);
    }

    /** The sheet's cap in force on its today: the most a person's due-total can be, or null when it has none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        return moneyOn(c, sheet, "cap", SheetController.today(c, sheet), null);
    }

    /** The sheet's cap in force on {@code date}, or null when it has none. */
    static BigDecimal capOn(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "cap", date, null);
    }

    /**
     * A person's cap: the one in force on the date of their latest claim among {@code counted} (the
     * claims that count in their due-total), or on the sheet's today when none counts.
     */
    static BigDecimal capFor(Connection c, String sheet, List<ClaimController.Claim> counted) throws SQLException {
        java.time.LocalDate date = null;
        for (ClaimController.Claim claim : counted) {
            java.time.LocalDate d = java.time.LocalDate.parse(claim.date());
            if (date == null || d.isAfter(date)) {
                date = d;
            }
        }
        return capOn(c, sheet, date == null ? SheetController.today(c, sheet) : date);
    }

    /** A person's due-total from the sum of their figures: the sum, or the cap when it is above it. */
    static BigDecimal capped(BigDecimal sum, BigDecimal cap) {
        return cap != null && sum.compareTo(cap) > 0 ? cap : sum;
    }

    /**
     * A person's due-total from the sum of their figures and their cut total: the cap covers both,
     * so the due-total is held to the cap less the cut total (not below 0.00).
     */
    static BigDecimal capped(BigDecimal sum, BigDecimal cap, BigDecimal cut) {
        if (cap == null) {
            return sum;
        }
        BigDecimal room = cap.subtract(cut == null ? BigDecimal.ZERO : cut).max(BigDecimal.ZERO.setScale(2));
        return capped(sum, room);
    }

    /** The sheet's floor in force on {@code date}: the least a claim's live due can be (1.00 to start). */
    static BigDecimal floor(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "floor", date, new BigDecimal("1.00"));
    }

    /** The sheet's rounding mode in force on {@code date}: "half-up", "half-even", or null for none. */
    static String rounding(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        return valueOn(c, sheet, "rounding", date);
    }

    /** The sheet's terms in days in force on {@code date} (14 to start). */
    static int terms(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        String v = valueOn(c, sheet, "terms", date);
        return v == null ? 14 : Integer.parseInt(v);
    }

    /** Each grade's own terms in days in force on {@code date}, by grade; a grade without its own terms then is left out. */
    static Map<String, Integer> gradeTerms(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        Map<String, Integer> out = new java.util.TreeMap<>();
        for (String grade : GRADES) {
            String v = valueOn(c, sheet, "terms-" + grade, date);
            if (v != null) {
                out.put(grade, Integer.parseInt(v));
            }
        }
        return out;
    }

    /**
     * The due-by of a claim of a person dated {@code date} created now: the terms-th business day after
     * the date (see {@link HolidayController#businessDaysAfter}), for the terms in force on the day the
     * claim is created (the sheet's today, see {@link #termsFor}).
     */
    static java.time.LocalDate dueBy(Connection c, String sheet, long personId, java.time.LocalDate date)
            throws SQLException {
        return HolidayController.businessDaysAfter(HolidayController.dates(c, sheet), date,
                termsFor(c, sheet, personId, date));
    }

    /**
     * The terms in days a claim of the person dated {@code date} created now gets (see {@link #dueBy}):
     * those in force on the day it is created, the sheet's today, whatever its date.
     */
    public static int termsFor(Connection c, String sheet, long personId, java.time.LocalDate date)
            throws SQLException {
        return termsOn(c, sheet, personId, SheetController.today(c, sheet));
    }

    /**
     * The terms in days in force on {@code date} for the person: the person's own terms then, or else
     * the terms then of the grade they had that day, or else the sheet's terms then (when that grade
     * has none of its own, or the person had no grade then).
     */
    public static int termsOn(Connection c, String sheet, long personId, java.time.LocalDate date)
            throws SQLException {
        Integer person = PersonController.ownTerms(c, sheet, personId, date);
        if (person != null) {
            return person;
        }
        List<PersonController.DatedGrade> grades = PersonController.gradesBySheet(c, sheet).get(personId);
        String grade = grades == null ? null : PersonController.gradeOn(grades, date);
        Integer own = grade == null ? null : gradeTerms(c, sheet, date).get(grade);
        return own != null ? own : terms(c, sheet, date);
    }

    /** Each grade's grace days in force on {@code date}, by grade; a grade without grace then is left out. */
    static Map<String, Integer> gradeGrace(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        Map<String, Integer> out = new java.util.TreeMap<>();
        for (String grade : GRADES) {
            String v = valueOn(c, sheet, "grace-" + grade, date);
            if (v != null) {
                out.put(grade, Integer.parseInt(v));
            }
        }
        return out;
    }

    /**
     * The date a claim of the person dated {@code date} with due-by {@code dueBy} is counted overdue
     * from: its due-by plus the grace days, in force on the claim's date, of the person's grade in
     * force on that date; the due-by itself when that grade has none then (or the person no grade).
     */
    static java.time.LocalDate graceEnd(Connection c, String sheet, long personId, java.time.LocalDate date,
            java.time.LocalDate dueBy) throws SQLException {
        List<PersonController.DatedGrade> grades = PersonController.gradesBySheet(c, sheet).get(personId);
        String grade = grades == null ? null : PersonController.gradeOn(grades, date);
        if (grade == null) {
            return dueBy;
        }
        String v = valueOn(c, sheet, "grace-" + grade, date);
        return v == null ? dueBy : dueBy.plusDays(Integer.parseInt(v));
    }

    /** The sheet's late percent in force on {@code date} (0.00 to start). */
    static BigDecimal latePct(Connection c, String sheet, java.time.LocalDate date) throws SQLException {
        return moneyOn(c, sheet, "late-pct", date, new BigDecimal("0.00"));
    }

    /** The sheet's policy date as stored: null when it is blank. */
    static java.time.LocalDate storedPolicyDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's period numbering from date: null when it is blank (period numbering is off). */
    static java.time.LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /**
     * Refuses {@code parent} as the parent of {@code sheet} when it is the sheet itself, a sheet
     * never loaded, or a sheet that has {@code sheet} as an ancestor.
     */
    private static void checkParent(Connection c, String sheet, String parent) throws SQLException {
        if (parent.equals(sheet)) {
            throw new BadRequestResponse("a sheet cannot be its own parent");
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ?")) {
            ps.setString(1, parent);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("there is no sheet " + parent);
                }
            }
        }
        Set<String> seen = new java.util.HashSet<>();
        for (String at = parent(c, parent); at != null && seen.add(at); at = parent(c, at)) {
            if (at.equals(sheet)) {
                throw new BadRequestResponse("the sheet " + parent + " has this sheet as an ancestor");
            }
        }
    }

    /** The sheet's parent sheet id: null when it has none. */
    static String parent(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent_id FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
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

    /** The sheet's alert threshold: null when it is blank (off). */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /**
     * Every save of the sheet's pot in the order saved: {"from": the sheet's today it was saved on
     * (yyyy-MM-dd), "value": two decimals, or null for blank}. The pot at the end of a day is the
     * latest saved on or before it.
     */
    static List<Dated> potHistory(Connection c, String sheet) throws SQLException {
        List<Dated> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT set_on, pot FROM pot_value WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal v = rs.getBigDecimal(2);
                    out.add(new Dated(rs.getString(1), v == null ? null : v.toPlainString()));
                }
            }
        }
        return out;
    }

    /** The sheet's pot: null when it is blank (none). */
    static BigDecimal pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /** The sheet's entry date: null when it is blank (off). */
    static java.time.LocalDate entryDate(Connection c, String sheet) throws SQLException {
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
     * today (404 when the sheet was never loaded).
     */
    static java.time.LocalDate claimDefaultDate(Connection c, String sheet) throws SQLException {
        java.time.LocalDate today = SheetController.today(c, sheet);
        java.time.LocalDate entry = entryDate(c, sheet);
        return entry == null ? today : entry;
    }

    /**
     * The sheet's proof kinds, in order (empty when none): while any are set, a claim whose due is
     * above its proof threshold needs a proof of each before it is settled or approved.
     */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_kinds FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String kinds = rs.next() ? rs.getString(1) : null;
                return kinds == null || kinds.isEmpty() ? List.of() : List.of(kinds.split(","));
            }
        }
    }

    /** The sheet's default grade as stored: null when blank. */
    static String storedDefaultGrade(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The grade a new person gets when none is given: the sheet's default grade, A when blank. */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String grade = storedDefaultGrade(c, sheet);
        // A retired default grade cannot be chosen: A is given instead.
        return grade == null || GradeController.isRetired(c, sheet, grade) ? "A" : grade;
    }

    /** The sheet's maximum of open claims per person: null when blank (none). */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT max_open FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int max = rs.getInt(1);
                return rs.wasNull() ? null : max;
            }
        }
    }

    /** The sheet's pending SLA in days: null when blank (none). */
    static Integer pendingSla(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pending_sla FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int days = rs.getInt(1);
                return rs.wasNull() ? null : days;
            }
        }
    }

    /** The sheet's review SLA in days: null when blank (none). */
    static Integer reviewSla(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT review_sla FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int days = rs.getInt(1);
                return rs.wasNull() ? null : days;
            }
        }
    }

    private static final Pattern SCORE = Pattern.compile("-?\\d{1,6}");

    /** A score threshold typed into the settings: a whole number, or null when blank. */
    private static Integer scoreThreshold(String raw, String which) {
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (!SCORE.matcher(text).matches()) {
            throw new BadRequestResponse("the " + which + " score threshold must be a whole number, or blank");
        }
        int n = Integer.parseInt(text);
        return n == 0 ? 0 : n;
    }

    /** Stores a score threshold column (score_mid or score_high); null blanks it. */
    private static void setScoreColumn(Connection c, String sheet, String column, Integer value) throws SQLException {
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

    /** Whether the sheet's score log is on. */
    static boolean scoreLog(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT score_log FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** A score threshold of the sheet (score_mid or score_high): null when blank. */
    static Integer scoreSetting(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int n = rs.getInt(1);
                return rs.wasNull() ? null : n;
            }
        }
    }

    /** The sheet's escalation gap in days: null when blank (off). */
    static Integer escalateAfter(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT escalate_after FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int days = rs.getInt(1);
                return rs.wasNull() ? null : days;
            }
        }
    }

    /** The sheet's grace days: null when blank (off). */
    static Integer graceDays(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT grace_days FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int days = rs.getInt(1);
                return rs.wasNull() ? null : days;
            }
        }
    }

    /** The sheet's policy date in force: the stored one, or the sheet's today when it is blank. */
    static java.time.LocalDate policyDate(Connection c, String sheet) throws SQLException {
        java.time.LocalDate stored = storedPolicyDate(c, sheet);
        return stored == null ? SheetController.today(c, sheet) : stored;
    }

    /**
     * A user name's role on the sheet in every rule: steward while a delegation of the steward role
     * to them covers the sheet's today, otherwise their assigned role.
     */
    static String role(Connection c, String sheet, String user) throws SQLException {
        if (delegator(c, sheet, user) != null) {
            return "steward";
        }
        return assignedRole(c, sheet, user);
    }

    /**
     * The steward who delegated the steward role to a user by a delegation covering the sheet's
     * today (the latest made, when several do), or null when none does.
     */
    static String delegator(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT d.delegator FROM sheet_delegation d JOIN sheet s ON s.id = d.sheet_id "
                        + "WHERE d.sheet_id = ? AND d.user_name = ? AND s.today BETWEEN d.from_date AND d.to_date "
                        + "ORDER BY d.id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/delegations with body {"user", "from", "to"}: a steward (by their
     * assigned role) delegates the steward role to a user from a from-date (blank: the sheet's
     * today) to a to-date, inclusive. Refused (403) for anyone but a steward, (400) for a to-date
     * before the from-date. Writes DELEGATED user= from= to=. Returns the settings.
     */
    public static void delegate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        DelegateRequest req = ctx.bodyAsClass(DelegateRequest.class);
        String name = req == null || req.user() == null ? "" : req.user().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a user name is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            java.time.LocalDate today = SheetController.today(c, sheet);
            if (!"steward".equals(assignedRole(c, sheet, user))) {
                throw new io.javalin.http.ForbiddenResponse("only a steward can delegate the steward role");
            }
            java.time.LocalDate from = req.from() == null || req.from().isBlank() ? today : SheetController.parseDate(req.from());
            java.time.LocalDate to = SheetController.parseDate(req.to());
            if (to.isBefore(from)) {
                throw new BadRequestResponse("the to-date cannot be before the from-date");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_delegation (sheet_id, user_name, delegator, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, user);
                ps.setDate(4, java.sql.Date.valueOf(from));
                ps.setDate(5, java.sql.Date.valueOf(to));
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("DELEGATED", sheet, user, "user", name, "from", from.toString(), "to", to.toString()));
            ctx.json(view(c, sheet));
        }
    }

    /** The sheet's delegations, in the order made. */
    static List<Delegation> delegations(Connection c, String sheet) throws SQLException {
        List<Delegation> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name, delegator, from_date, to_date FROM sheet_delegation WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Delegation(rs.getString(1), rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getDate(4).toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** A user name's assigned role on the sheet: clerk unless they were made steward or viewer. */
    static String assignedRole(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "clerk";
            }
        }
    }

    /**
     * A permission entry as typed, checked and tidied: each role trimmed, in the order typed, once
     * each, joined by commas; "" for blank. Refused (400) when a role is not clerk or steward.
     */
    private static String normalRoles(String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String part : trimmed.split(",", -1)) {
            String role = part.trim();
            if (!ROLES.contains(role)) {
                throw new BadRequestResponse("each role of a permission must be clerk or steward");
            }
            out.add(role);
        }
        return String.join(",", out);
    }

    /** Each action's permission entry saved, by action: the roles as a comma separated list ("" when blank). */
    static Map<String, String> permissions(Connection c, String sheet) throws SQLException {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String action : STANDING.keySet()) {
            out.put(action, "");
        }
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

    /**
     * Whether a user may take an action of the permission matrix: their role is in its entry, or in
     * the standing rule when the entry is blank.
     */
    static boolean allowed(Connection c, String sheet, String user, String action) throws SQLException {
        List<String> roles = STANDING.get(action);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT roles FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, action);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && !rs.getString(1).isEmpty()) {
                    roles = List.of(rs.getString(1).split(","));
                }
            }
        }
        return roles.contains(role(c, sheet, user));
    }

    /** A user name and its role. */
    public record Role(String user, String role) {
    }

    /** A dated setting's value (null: none) from a date. */
    public record Dated(String from, String value) {
    }

    /** Body of a settings change. */
    public record SettingsRequest(String clerkLimit, String floor, String rounding, String terms, String latePct, String policyDate, String periodNumberingFrom,
            Map<String, String> gradeTerms, String cap, Map<String, String> from, String proofThreshold,
            Map<String, String> permissions, String graceDays, String noteThreshold, String entryDate,
            Map<String, String> gradeGrace, Map<String, String> gradeProof, Map<String, String> gradeLimit, String pot, String parent, String fiscalStartMonth,
            String alertThreshold, String reviewThreshold, String escalateAfter, String reviewSla, String proofKinds, String defaultGrade, String scoreMid, String scoreHigh, String scoreLog, String maxOpen, String pendingSla) {
    }

    /** A delegation of the steward role: to a user, by a steward, from and to a date inclusive. */
    public record Delegation(String user, String by, String from, String to) {
    }

    /** Body of a delegation. */
    public record DelegateRequest(String user, String from, String to) {
    }

    /** Body of a role assignment. */
    public record RoleRequest(String user, String role) {
    }
}
