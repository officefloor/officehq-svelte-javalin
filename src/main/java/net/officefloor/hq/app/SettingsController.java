package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's settings: the role each user name has (clerk, the default for any name, or steward)
 * and the clerk limit (an amount with two decimals, or none). A clerk settles a claim outright only
 * when its due is at or below the clerk limit; above it the claim goes PENDING until a steward
 * approves or rejects it. A grade may have a clerk limit of its own (clerk-limit-A, clerk-limit-B,
 * clerk-limit-C; dated, blank for none): the limit in force for a claim is its person's grade's on the
 * sheet's today when one is set, else the sheet's. A steward settles anything. The floor (an amount with
 * two decimals, 1.00 to start with) is the least a claim's live due can be. The terms (a whole
 * number of days, 14 to start with) is how long after its date a claim is due by; a grade may have
 * terms of its own (terms-A, terms-B, terms-C), and a grade without them uses the sheet's terms. A
 * grade may have grace days (grace-A, grace-B, grace-C; dated, blank for none): a claim whose
 * person's grade on its date has grace in force on that date is overdue only once its due-by plus
 * them is before the sheet's today, and its late charge counts from there (see {@link Late}). A
 * claim's due-by is fixed when it is created. The late percent
 * (two decimals, 0.00 to start with) is what an overdue claim's due gains of its figure for every
 * full 30 days it is overdue. The policy date (a date, or blank for the sheet's today) decides how
 * a claim's live figures round: see {@link Rounding}. The period numbering from-date (a date, or
 * blank for off) turns on numbering claims within their period: see {@code ClaimController.nextNumber}.
 *
 * <p>The settings that carry a figure — the clerk limit, the floor, the terms (the sheet's and each
 * grade's), the late percent and the cap — are dated: a save records the value from a from-date
 * (the sheet's today when none is given), keeping the values already recorded. See
 * {@link DatedSettings}. A claim's floor and late percent are those in force on its date, its terms
 * those in force on the day it was created (the sheet's today then); the clerk limit and the cap those in force on the sheet's today. The proof threshold (an amount with two
 * decimals, or blank for none) is dated too: a claim whose due is above the one in force on its date
 * cannot be settled or approved while its proofs count is 0. A grade may have a proof threshold of
 * its own (proof-threshold-A, proof-threshold-B, proof-threshold-C; dated, blank for none): a claim's
 * threshold is its person's grade's (on the claim's date) in force on its date when one is set, else
 * the sheet's. The policy date and the period
 * numbering from-date are not dated. The grace days (a whole number of days, or blank for off; not
 * dated) close a period automatically once the sheet's today passes its to-date plus them: see
 * {@code PeriodController.autoClose}. The pot (an amount with two decimals, or blank for none; not
 * dated) is shared out over each balanced pool's members: see {@link PoolController}. The parent (a
 * sheet id, or blank for none; not dated) is the sheet whose rates a grade takes on a date when this
 * sheet has none in force then: see {@link Parents}. It must be a sheet that exists, not this sheet,
 * and not one that has this sheet as an ancestor. The fiscal year start month (a whole number 1 to 12,
 * 1 unless set; not dated) is the month a fiscal year starts in: see {@link PeriodController}.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    /** A viewer sees everything and can change nothing. */
    static final String VIEWER = "viewer";
    /**
     * A restricted user acts as a clerk in every rule, but is listed only the person with their name
     * and the people of the crews that person leads or belongs to (the front end's people list).
     */
    static final String RESTRICTED = "restricted";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
    /** The roles a permission entry may list: a viewer may take no action. */
    private static final Set<String> PERM_ROLES = Set.of(CLERK, STEWARD);
    /** The actions of the permission matrix, in its order. */
    static final List<String> PERM_ACTIONS = List.of("open", "settle", "void", "reassign", "close", "reopen", "today");
    /** The standing rule: who may take an action whose permission entry is blank. */
    private static final Map<String, List<String>> STANDING = Map.of(
            "open", List.of(CLERK, STEWARD), "settle", List.of(CLERK, STEWARD), "void", List.of(CLERK, STEWARD),
            "close", List.of(CLERK, STEWARD), "reassign", List.of(STEWARD), "reopen", List.of(STEWARD),
            "today", List.of(CLERK, STEWARD));
    private static final Pattern LIMIT = Pattern.compile("\\d{1,13}(\\.\\d{1,2})?");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");
    private static final Pattern TERMS = Pattern.compile("\\d{1,4}");
    private static final int NAME_MAX = 200;

    private SettingsController() {
    }

    /** A user name's role. */
    public record Role(String user, String role) {
    }

    /**
     * The settings as the screen shows them: each dated one as in force on the sheet's today
     * ({@code clerkLimit} null for no limit), and {@code dated} every value recorded, by key.
     */
    public record Settings(String clerkLimit, String floor, int terms, String latePct, String policyDate,
            List<Role> roles, String periodNumberingFrom, Map<String, Integer> gradeTerms, String cap,
            Map<String, List<DatedSettings.Value>> dated, String proofThreshold, Map<String, String> permissions,
            String graceDays, List<Delegations.Delegation> delegations, String noteThreshold, String entryDate,
            Map<String, Integer> gradeGrace, String pot, String parent, int fiscalStartMonth, String alertThreshold, String rounding, String reviewThreshold, String escalateAfter, String reviewSla, String proofKinds, String defaultGrade,
            String scoreMid, String scoreHigh, String scoreLog, String maxOpen, String pendingSla,
            List<String> policyVersions) {
    }

    /**
     * Body of POST /api/sheets/{id}/settings: the settings to change. An absent (null) one is left
     * as it is; a blank clerk limit means no limit; a floor and terms are required when sent.
     * {@code gradeTerms} are the terms of grades by grade; a blank one makes the grade use the sheet's terms.
     * {@code gradeGrace} are the grace days of grades by grade; a blank one is none.
     * {@code gradeProofThreshold} are the proof thresholds of grades by grade; a blank one is none.
     * {@code gradeClerkLimit} are the clerk limits of grades by grade; a blank one makes the grade use the sheet's.
     * {@code from} is the from-date of each dated setting sent, by key (floor, late-pct, terms,
     * terms-A, terms-B, terms-C, grace-A, grace-B, grace-C, clerk-limit, cap, proof-threshold, note-threshold, review-threshold, rounding); an absent or blank one is the sheet's today.
     * {@code permissions} are the roles that may take an action (comma separated), by action (see
     * {@link #PERM_ACTIONS}); a blank one keeps the standing rule. They are not dated.
     * {@code proofKinds} are the kinds of proof (receipt, photo; comma separated) a claim above the
     * proof threshold needs one of each of before it is settled or approved; blank for none. Not dated.
     * {@code defaultGrade} is the grade (A, B or C) a quick-added person and an import line with a blank
     * grade get; blank for A. Not dated.
     */
    public record SettingsRequest(String clerkLimit, String floor, String terms, String latePct, String policyDate,
            String periodNumberingFrom, Map<String, String> gradeTerms, String cap, Map<String, String> from,
            String proofThreshold, Map<String, String> permissions, String graceDays, String noteThreshold,
            String entryDate, Map<String, String> gradeGrace, Map<String, String> gradeProofThreshold,
            String pot, String parent, String fiscalStartMonth, String alertThreshold, String rounding,
            String reviewThreshold, String escalateAfter, String reviewSla, String proofKinds, String defaultGrade,
            Map<String, String> gradeClerkLimit, String scoreMid, String scoreHigh, String scoreLog, String maxOpen, String pendingSla) {
    }

    /** Body of POST /api/sheets/{id}/roles. */
    public record RoleRequest(String user, String role) {
    }

    /** GET /api/sheets/{id}/settings — the clerk limit and the roles set, by user name. */
    public static void get(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(settings(c, sheet));
        }
    }

    /** The signed-in user's role on the sheet, as GET /api/sheets/{id}/my-role answers it. */
    public record MyRole(String role) {
    }

    /**
     * GET /api/sheets/{id}/my-role — the role the signed-in user acts in on the sheet (see
     * {@link #roleOf}); under an as-of date, the role they had then.
     */
    public static void myRole(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(new MyRole(roleOf(c, sheet, user)));
        }
    }

    /** POST /api/sheets/{id}/settings — save the settings sent, each dated one from its from-date. */
    public static void save(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        SettingsRequest body = ctx.bodyAsClass(SettingsRequest.class);
        Map<String, String> fromText = body == null || body.from() == null ? Map.of() : body.from();
        // The dated values to record, in the order their audit lines go: key -> value (null: blank).
        Map<String, String> dated = new LinkedHashMap<>();
        if (body != null && body.clerkLimit() != null) {
            String text = body.clerkLimit().trim();
            if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A clerk limit is an amount of 0.00 or more with at most two decimals");
            }
            dated.put(DatedSettings.CLERK_LIMIT, text.isEmpty() ? null : new BigDecimal(text).setScale(2).toPlainString());
        }
        if (body != null && body.gradeClerkLimit() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeClerkLimit()).entrySet()) {
                if (!Grades.isCode(e.getKey())) {
                    throw new BadRequestResponse("A grade is one to three capital letters");
                }
                String text = e.getValue() == null ? "" : e.getValue().trim();
                if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("A clerk limit is an amount of 0.00 or more with at most two decimals");
                }
                dated.put(DatedSettings.CLERK_LIMIT + "-" + e.getKey(),
                        text.isEmpty() ? null : new BigDecimal(text).setScale(2).toPlainString());
            }
        }
        if (body != null && body.floor() != null) {
            String text = body.floor().trim();
            if (!LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A floor is an amount of 0.00 or more with at most two decimals");
            }
            dated.put(DatedSettings.FLOOR, new BigDecimal(text).setScale(2).toPlainString());
        }
        if (body != null && body.terms() != null) {
            String text = body.terms().trim();
            if (!TERMS.matcher(text).matches()) {
                throw new BadRequestResponse("Terms are a whole number of days, 0 or more");
            }
            dated.put(DatedSettings.TERMS, String.valueOf(Integer.parseInt(text)));
        }
        if (body != null && body.gradeTerms() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeTerms()).entrySet()) {
                if (!Grades.isCode(e.getKey())) {
                    throw new BadRequestResponse("A grade is one to three capital letters");
                }
                String text = e.getValue() == null ? "" : e.getValue().trim();
                if (!text.isEmpty() && !TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("Terms are a whole number of days, 0 or more");
                }
                dated.put(DatedSettings.TERMS + "-" + e.getKey(),
                        text.isEmpty() ? null : String.valueOf(Integer.parseInt(text)));
            }
        }
        if (body != null && body.gradeGrace() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeGrace()).entrySet()) {
                if (!Grades.isCode(e.getKey())) {
                    throw new BadRequestResponse("A grade is one to three capital letters");
                }
                String text = e.getValue() == null ? "" : e.getValue().trim();
                if (!text.isEmpty() && !TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("Grace days are a whole number of days, 0 or more, or blank for none");
                }
                dated.put(DatedSettings.GRACE + "-" + e.getKey(),
                        text.isEmpty() ? null : String.valueOf(Integer.parseInt(text)));
            }
        }
        if (body != null && body.latePct() != null) {
            String text = body.latePct().trim();
            if (!PCT.matcher(text).matches()) {
                throw new BadRequestResponse("A late percent is 0.00 or more with at most two decimals");
            }
            dated.put(DatedSettings.LATE_PCT, new BigDecimal(text).setScale(2).toPlainString());
        }
        boolean setPolicy = body != null && body.policyDate() != null;
        java.time.LocalDate policyDate = null;
        if (setPolicy) {
            String text = body.policyDate().trim();
            if (!text.isEmpty()) {
                try {
                    policyDate = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("A policy date is YYYY-MM-DD, or blank for the sheet's today");
                }
            }
        }
        boolean setNumbering = body != null && body.periodNumberingFrom() != null;
        java.time.LocalDate numberingFrom = null;
        if (setNumbering) {
            String text = body.periodNumberingFrom().trim();
            if (!text.isEmpty()) {
                try {
                    numberingFrom = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("Period numbering from is YYYY-MM-DD, or blank for off");
                }
            }
        }
        if (body != null && body.cap() != null) {
            String text = body.cap().trim();
            if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A cap is an amount of 0.00 or more with at most two decimals");
            }
            dated.put(DatedSettings.CAP, text.isEmpty() ? null : new BigDecimal(text).setScale(2).toPlainString());
        }
        if (body != null && body.proofThreshold() != null) {
            String text = body.proofThreshold().trim();
            if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A proof threshold is an amount of 0.00 or more with at most two decimals");
            }
            dated.put(DatedSettings.PROOF_THRESHOLD,
                    text.isEmpty() ? null : new BigDecimal(text).setScale(2).toPlainString());
        }
        if (body != null && body.gradeProofThreshold() != null) {
            for (Map.Entry<String, String> e : new TreeMap<>(body.gradeProofThreshold()).entrySet()) {
                if (!Grades.isCode(e.getKey())) {
                    throw new BadRequestResponse("A grade is one to three capital letters");
                }
                String text = e.getValue() == null ? "" : e.getValue().trim();
                if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("A proof threshold is an amount of 0.00 or more with at most two decimals");
                }
                dated.put(DatedSettings.PROOF_THRESHOLD + "-" + e.getKey(),
                        text.isEmpty() ? null : new BigDecimal(text).setScale(2).toPlainString());
            }
        }
        if (body != null && body.noteThreshold() != null) {
            String text = body.noteThreshold().trim();
            if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A note threshold is an amount of 0.00 or more with at most two decimals");
            }
            dated.put(DatedSettings.NOTE_THRESHOLD,
                    text.isEmpty() ? null : new BigDecimal(text).setScale(2).toPlainString());
        }
        if (body != null && body.reviewThreshold() != null) {
            String text = body.reviewThreshold().trim();
            if (!text.isEmpty() && !LIMIT.matcher(text).matches()) {
                throw new BadRequestResponse("A review threshold is an amount of 0.00 or more with at most two decimals");
            }
            dated.put(DatedSettings.REVIEW_THRESHOLD,
                    text.isEmpty() ? null : new BigDecimal(text).setScale(2).toPlainString());
        }
        if (body != null && body.rounding() != null) {
            String text = body.rounding().trim();
            if (!text.isEmpty() && !text.equals(DatedSettings.HALF_UP) && !text.equals(DatedSettings.HALF_EVEN)) {
                throw new BadRequestResponse("A rounding mode is half-up or half-even, or blank for none");
            }
            dated.put(DatedSettings.ROUNDING, text.isEmpty() ? null : text);
        }
        // The permission entries to record, in the matrix's order: action -> roles (null: blank).
        Map<String, String> perms = new LinkedHashMap<>();
        if (body != null && body.permissions() != null) {
            for (String action : body.permissions().keySet()) {
                if (!PERM_ACTIONS.contains(action)) {
                    throw new BadRequestResponse("A permission is for open, settle, void, reassign, close, reopen or today");
                }
            }
            for (String action : PERM_ACTIONS) {
                if (body.permissions().containsKey(action)) {
                    perms.put(action, permRoles(body.permissions().get(action)));
                }
            }
        }
        boolean setGrace = body != null && body.graceDays() != null;
        Integer graceDays = null;
        if (setGrace) {
            String text = body.graceDays().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("Grace days are a whole number of days, 0 or more, or blank for off");
                }
                graceDays = Integer.parseInt(text);
            }
        }
        boolean setEscalate = body != null && body.escalateAfter() != null;
        Integer escalateAfter = null;
        if (setEscalate) {
            String text = body.escalateAfter().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("The escalation gap is a whole number of days, 0 or more, or blank for off");
                }
                escalateAfter = Integer.parseInt(text);
            }
        }
        boolean setMaxOpen = body != null && body.maxOpen() != null;
        Integer maxOpen = null;
        if (setMaxOpen) {
            String text = body.maxOpen().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("The maximum of open claims is a whole number, 0 or more, or blank for none");
                }
                maxOpen = Integer.parseInt(text);
            }
        }
        boolean setProofKinds = body != null && body.proofKinds() != null;
        String proofKinds = null;
        if (setProofKinds) {
            List<String> kinds = new ArrayList<>();
            for (String part : body.proofKinds().split(",", -1)) {
                String kind = part.trim();
                if (kind.isEmpty() && body.proofKinds().trim().isEmpty()) {
                    continue;
                }
                if (!ClaimController.PROOF_KINDS.contains(kind)) {
                    throw new BadRequestResponse("Proof kinds are a comma separated list of receipt and photo, or blank for none");
                }
                if (!kinds.contains(kind)) {
                    kinds.add(kind);
                }
            }
            proofKinds = kinds.isEmpty() ? null : String.join(",", kinds);
        }
        boolean setDefaultGrade = body != null && body.defaultGrade() != null;
        String defaultGrade = null;
        if (setDefaultGrade) {
            String text = body.defaultGrade().trim();
            if (!text.isEmpty()) {
                if (!Grades.isCode(text)) {
                    throw new BadRequestResponse("The default grade is one of the sheet's grades, or blank for A");
                }
                defaultGrade = text;
            }
        }
        boolean setReviewSla = body != null && body.reviewSla() != null;
        Integer reviewSla = null;
        if (setReviewSla) {
            String text = body.reviewSla().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("The review SLA is a whole number of days, 0 or more, or blank for none");
                }
                reviewSla = Integer.parseInt(text);
            }
        }
        boolean setPendingSla = body != null && body.pendingSla() != null;
        Integer pendingSla = null;
        if (setPendingSla) {
            String text = body.pendingSla().trim();
            if (!text.isEmpty()) {
                if (!TERMS.matcher(text).matches()) {
                    throw new BadRequestResponse("The pending SLA is a whole number of days, 0 or more, or blank for none");
                }
                pendingSla = Integer.parseInt(text);
            }
        }
        boolean setScoreMid = body != null && body.scoreMid() != null;
        Integer scoreMid = setScoreMid ? scoreThreshold(body.scoreMid(), "mid") : null;
        boolean setScoreHigh = body != null && body.scoreHigh() != null;
        Integer scoreHigh = setScoreHigh ? scoreThreshold(body.scoreHigh(), "high") : null;
        boolean setScoreLog = body != null && body.scoreLog() != null;
        boolean scoreLog = false;
        if (setScoreLog) {
            String text = body.scoreLog().trim();
            if (!text.isEmpty() && !text.equals("on")) {
                throw new BadRequestResponse("The score log is on, or blank for off");
            }
            scoreLog = !text.isEmpty();
        }
        boolean setEntry = body != null && body.entryDate() != null;
        java.time.LocalDate entryDate = null;
        if (setEntry) {
            String text = body.entryDate().trim();
            if (!text.isEmpty()) {
                try {
                    entryDate = java.time.LocalDate.parse(text);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("An entry date is YYYY-MM-DD, or blank for off");
                }
            }
        }
        boolean setPot = body != null && body.pot() != null;
        BigDecimal pot = null;
        if (setPot) {
            String text = body.pot().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("A pot is an amount of 0.00 or more with at most two decimals, or blank for none");
                }
                pot = new BigDecimal(text).setScale(2);
            }
        }
        boolean setAlert = body != null && body.alertThreshold() != null;
        BigDecimal alertThreshold = null;
        if (setAlert) {
            String text = body.alertThreshold().trim();
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("An alert threshold is an amount of 0.00 or more with at most two decimals, or blank for off");
                }
                alertThreshold = new BigDecimal(text).setScale(2);
            }
        }
        boolean setFiscal = body != null && body.fiscalStartMonth() != null;
        int fiscalStartMonth = 1;
        if (setFiscal) {
            String text = body.fiscalStartMonth().trim();
            if (!text.matches("\\d{1,2}") || Integer.parseInt(text) < 1 || Integer.parseInt(text) > 12) {
                throw new BadRequestResponse("A fiscal year start month is a whole number from 1 to 12");
            }
            fiscalStartMonth = Integer.parseInt(text);
        }
        boolean setParent = body != null && body.parent() != null;
        String parent = setParent && !body.parent().isBlank() ? body.parent().trim() : null;
        // Each dated value's from-date: the one given, else (blank) the sheet's today.
        Map<String, java.time.LocalDate> given = new LinkedHashMap<>();
        for (String key : dated.keySet()) {
            String text = fromText.get(key) == null ? "" : fromText.get(key).trim();
            if (!text.isEmpty()) {
                try {
                    given.put(key, java.time.LocalDate.parse(text));
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("A from-date is YYYY-MM-DD, or blank for the sheet's today");
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            java.time.LocalDate today = SheetController.today(c, sheet); // refuses an unknown sheet
            if (setDefaultGrade && defaultGrade != null && !Grades.exists(c, sheet, defaultGrade)) {
                c.rollback();
                throw new BadRequestResponse("The default grade is one of the sheet's grades, or blank for A");
            }
            if (parent != null) {
                String refused = parent.equals(sheet) ? "A sheet can not be its own parent"
                        : !Parents.exists(c, parent) ? "The parent must be a sheet that has been loaded"
                        : Parents.isSelfOrAncestor(c, parent, sheet) ? "The parent can not be a sheet that has this sheet as an ancestor"
                        : null;
                if (refused != null) {
                    c.rollback();
                    throw new BadRequestResponse(refused);
                }
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            List<String> lines = new ArrayList<>();
            List<String> datedLines = new ArrayList<>();
            for (Map.Entry<String, String> e : dated.entrySet()) {
                java.time.LocalDate from = given.get(e.getKey());
                DatedSettings.record(c, sheet, e.getKey(), from == null ? today : from, e.getValue());
                DatedSettings.recordVersion(c, sheet, e.getKey(), from == null ? today : from, e.getValue());
                List<String> fields = new ArrayList<>(List.of("key=" + e.getKey(),
                        "value=" + (e.getValue() == null ? "" : e.getValue())));
                if (from != null) {
                    fields.add("from=" + from);
                }
                datedLines.add(Audit.entry("SETTING_CHANGED", sheet, user, fields.toArray(String[]::new)));
            }
            // The audit lines in the order the settings have always gone: clerk limit, floor, terms,
            // the grades' terms, the grades' grace days, late percent, policy date, period numbering, cap, proof threshold, the grades' proof thresholds, note threshold, review threshold.
            Map<String, String> trailing = new LinkedHashMap<>();
            int i = 0;
            for (String key : dated.keySet()) {
                if (key.equals(DatedSettings.CAP) || key.startsWith(DatedSettings.PROOF_THRESHOLD)
                        || key.equals(DatedSettings.NOTE_THRESHOLD) || key.equals(DatedSettings.REVIEW_THRESHOLD)) {
                    trailing.put(key, datedLines.get(i));
                } else {
                    lines.add(datedLines.get(i));
                }
                i++;
            }
            if (setPolicy) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setObject(1, policyDate == null ? null : java.sql.Date.valueOf(policyDate), java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=policy-date",
                        "value=" + (policyDate == null ? "" : policyDate.toString())));
            }
            if (setNumbering) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setObject(1, numberingFrom == null ? null : java.sql.Date.valueOf(numberingFrom),
                            java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=period-numbering-from",
                        "value=" + (numberingFrom == null ? "" : numberingFrom.toString())));
            }
            lines.addAll(trailing.values());
            for (Map.Entry<String, String> e : perms.entrySet()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, e.getKey());
                    ps.executeUpdate();
                }
                if (e.getValue() != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO sheet_permission (sheet_id, action, roles) VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, e.getKey());
                        ps.setString(3, e.getValue());
                        ps.executeUpdate();
                    }
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=perm-" + e.getKey(),
                        "value=" + (e.getValue() == null ? "" : e.getValue())));
            }
            if (setGrace) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET grace_days = ? WHERE id = ?")) {
                    ps.setObject(1, graceDays, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=grace-days",
                        "value=" + (graceDays == null ? "" : graceDays.toString())));
            }
            if (setEscalate) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET escalate_after = ? WHERE id = ?")) {
                    ps.setObject(1, escalateAfter, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=escalate-after",
                        "value=" + (escalateAfter == null ? "" : escalateAfter.toString())));
            }
            if (setMaxOpen) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET max_open = ? WHERE id = ?")) {
                    ps.setObject(1, maxOpen, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=max-open",
                        "value=" + (maxOpen == null ? "" : maxOpen.toString())));
            }
            if (setReviewSla) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET review_sla = ? WHERE id = ?")) {
                    ps.setObject(1, reviewSla, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=review-sla",
                        "value=" + (reviewSla == null ? "" : reviewSla.toString())));
            }
            if (setPendingSla) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pending_sla = ? WHERE id = ?")) {
                    ps.setObject(1, pendingSla, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=pending-sla",
                        "value=" + (pendingSla == null ? "" : pendingSla.toString())));
            }
            if (setScoreMid) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_mid = ? WHERE id = ?")) {
                    ps.setObject(1, scoreMid, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=score-mid",
                        "value=" + (scoreMid == null ? "" : scoreMid.toString())));
            }
            if (setScoreHigh) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_high = ? WHERE id = ?")) {
                    ps.setObject(1, scoreHigh, java.sql.Types.INTEGER);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=score-high",
                        "value=" + (scoreHigh == null ? "" : scoreHigh.toString())));
            }
            if (setScoreLog) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                    ps.setBoolean(1, scoreLog);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=score-log",
                        "value=" + (scoreLog ? "on" : "")));
            }
            if (setProofKinds) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                    ps.setString(1, proofKinds);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=proof-kinds",
                        "value=" + (proofKinds == null ? "" : proofKinds)));
            }
            if (setDefaultGrade) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                    ps.setString(1, defaultGrade);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=default-grade",
                        "value=" + (defaultGrade == null ? "" : defaultGrade)));
            }
            if (setEntry) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET entry_date = ? WHERE id = ?")) {
                    ps.setObject(1, entryDate == null ? null : java.sql.Date.valueOf(entryDate), java.sql.Types.DATE);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=entry-date",
                        "value=" + (entryDate == null ? "" : entryDate.toString())));
            }
            if (setPot) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, pot);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=pot",
                        "value=" + (pot == null ? "" : pot.toPlainString())));
            }
            if (setAlert) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, alertThreshold);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=alert-threshold",
                        "value=" + (alertThreshold == null ? "" : alertThreshold.toPlainString())));
            }
            if (setParent) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET parent = ? WHERE id = ?")) {
                    ps.setString(1, parent);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=parent",
                        "value=" + (parent == null ? "" : parent)));
            }
            if (setFiscal) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                    ps.setInt(1, fiscalStartMonth);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                lines.add(Audit.entry("SETTING_CHANGED", sheet, user, "key=fiscal-start-month",
                        "value=" + fiscalStartMonth));
            }
            lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            Audit.commitAndRecord(c, lines);
            ctx.json(settings(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/roles — assign a role to a user name. */
    public static void setRole(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        RoleRequest body = ctx.bodyAsClass(RoleRequest.class);
        String name = body == null || body.user() == null ? "" : body.user().trim();
        String role = body == null || body.role() == null ? "" : body.role().trim();
        if (name.isEmpty() || name.length() > NAME_MAX || name.contains(" ")) {
            throw new BadRequestResponse("A user name is required, without spaces");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("A role is clerk, steward, viewer or restricted");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            SheetController.today(c, sheet); // refuses an unknown sheet
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("ROLE_SET", sheet, user, "user=" + name, "role=" + role));
            ctx.json(new Role(name, role));
        }
    }

    /**
     * A permission entry as typed: null when blank (the standing rule), else its roles trimmed and
     * joined by commas; refused unless each is clerk or steward.
     */
    private static String permRoles(String typed) {
        String text = typed == null ? "" : typed.trim();
        if (text.isEmpty()) {
            return null;
        }
        List<String> roles = new ArrayList<>();
        for (String part : text.split(",", -1)) {
            String role = part.trim();
            if (!PERM_ROLES.contains(role)) {
                throw new BadRequestResponse("A permission is a comma separated list of clerk and steward, or blank");
            }
            if (!roles.contains(role)) {
                roles.add(role);
            }
        }
        return String.join(",", roles);
    }

    /** The permission entries set on the sheet, by action; an action not set is absent. */
    private static Map<String, String> permissions(Connection c, String sheet) throws SQLException {
        Map<String, String> set = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT action, roles FROM sheet_permission WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    set.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return set;
    }

    /**
     * Whether the user's role may take the action (one of {@link #PERM_ACTIONS}) on the sheet: by the
     * roles its permission entry lists, else by the standing rule.
     */
    static boolean allowed(Connection c, String sheet, String user, String action) throws SQLException {
        String roles = permissions(c, sheet).get(action);
        List<String> may = roles == null ? STANDING.get(action) : List.of(roles.split(","));
        return may.contains(actsAs(roleOf(c, sheet, user)));
    }

    /** The role a role acts as in the rules: a restricted user acts as a clerk. */
    private static String actsAs(String role) {
        return RESTRICTED.equals(role) ? CLERK : role;
    }

    /** Whether the user name is a viewer on the sheet, who may change nothing. */
    static boolean isViewer(Connection c, String sheet, String user) throws SQLException {
        return VIEWER.equals(roleOf(c, sheet, user));
    }

    /**
     * The role the user name acts in on the sheet: a steward while a steward's delegation to them
     * is in force on the sheet's today, else their own role.
     */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        String own = ownRoleOf(c, sheet, user);
        if (!STEWARD.equals(own) && Delegations.delegatorOf(c, sheet, user) != null) {
            return STEWARD;
        }
        return own;
    }

    /** The user name's own role on the sheet: clerk unless set otherwise. */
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

    /**
     * Whether a clerk settling {@code claim} with due {@code due} is above the clerk limit in force on
     * the claim's date (its person's grade's own when one is set then, else the sheet's) (the claim then waits, PENDING, for a steward). A due of n/a (null) is within
     * any limit; no limit, and a steward, are never over it.
     */
    static boolean overClerkLimit(Connection c, String sheet, String user, ClaimController.Claim claim,
            BigDecimal due) throws SQLException {
        if (due == null || !CLERK.equals(actsAs(roleOf(c, sheet, user)))) {
            return false;
        }
        BigDecimal limit = DatedSettings.of(c, sheet).clerkLimitOf(Late.of(c, sheet).gradeOf(claim),
                java.time.LocalDate.parse(claim.date()));
        return limit != null && due.compareTo(limit) > 0;
    }

    /** The policy date set on the sheet as YYYY-MM-DD; blank when it is the sheet's today. */
    static String policyDate(Connection c, String sheet) throws SQLException {
        java.time.LocalDate set = Rounding.storedPolicyDate(c, sheet);
        return set == null ? "" : set.toString();
    }

    /** The sheet's period numbering from-date; null when blank (off). */
    static java.time.LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                java.sql.Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's maximum of OPEN or PENDING claims per person; null when blank (none). */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT max_open FROM sheet WHERE id = ?")) {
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

    /**
     * Refuses (409) opening a claim of the person when the sheet has a maximum of open claims and
     * the person already has that many OPEN or PENDING claims. Rolls the transaction back first.
     */
    static void refuseIfMaxOpen(Connection c, String sheet, long personId) throws SQLException {
        Integer max = maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM claim WHERE sheet_id = ? "
                + "AND person_id = ? AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getLong(1) >= max) {
                    c.rollback();
                    throw new io.javalin.http.ConflictResponse("This person already has " + max
                            + " open or pending claims, the most the sheet allows");
                }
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
                int days = rs.getInt(1);
                return rs.wasNull() ? null : days;
            }
        }
    }

    /** A score threshold as typed: a whole number (may be negative); null when blank (unset). */
    private static Integer scoreThreshold(String typed, String which) {
        String text = typed.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (!text.matches("-?\\d{1,9}")) {
            throw new BadRequestResponse("The " + which + " score threshold is a whole number, or blank for none");
        }
        return Integer.parseInt(text);
    }

    /** The sheet's score threshold ({@code score_mid} or {@code score_high}) as text; blank when unset. */
    static String scoreThreshold(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return "";
                }
                int value = rs.getInt(1);
                return rs.wasNull() ? "" : String.valueOf(value);
            }
        }
    }

    /** The sheet's pending SLA in days; null when blank (none). */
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

    /** The sheet's review SLA in days; null when blank (none). */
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

    /**
     * The sheet's proof kinds (receipt, photo), in the order set; empty when none are set. While
     * set, a claim above the proof threshold needs a proof of each before it is settled or approved.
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

    /** The sheet's default grade as set (A, B or C); null when blank. */
    private static String defaultGradeSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String grade = rs.next() ? rs.getString(1) : null;
                return grade == null || grade.isEmpty() ? null : grade;
            }
        }
    }

    /**
     * The grade a person added without one gets: the sheet's default grade, A while it is blank.
     * Not dated.
     */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String grade = defaultGradeSet(c, sheet);
        // a retired default grade is not chosen: a person added without a grade gets A
        return grade == null || Grades.isRetired(c, sheet, grade) ? "A" : grade;
    }

    /** The sheet's grace days; null when blank (off). */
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

    /** The sheet's entry date; null when blank (off). */
    static java.time.LocalDate entryDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT entry_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                java.sql.Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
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

    /** The sheet's alert threshold with two decimals; null when blank (off). */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /** The sheet's pot with two decimals; null when blank (none). */
    static BigDecimal pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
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
        java.time.LocalDate today = SheetController.today(c, sheet);
        DatedSettings dated = DatedSettings.of(c, sheet);
        BigDecimal limit = dated.clerkLimitOn(today);
        BigDecimal cap = dated.capOn(today);
        BigDecimal proofThreshold = dated.proofThresholdOn(today);
        BigDecimal noteThreshold = dated.noteThresholdOn(today);
        BigDecimal reviewThreshold = dated.reviewThresholdOn(today);
        Map<String, Integer> gradeTerms = new TreeMap<>();
        for (String g : Grades.all(c, sheet)) {
            Integer own = dated.gradeTermsOn(g, today);
            if (own != null) {
                gradeTerms.put(g, own);
            }
        }
        Map<String, Integer> gradeGrace = new TreeMap<>();
        for (String g : Grades.all(c, sheet)) {
            Integer grace = dated.graceOn(g, today);
            if (grace != null) {
                gradeGrace.put(g, grace);
            }
        }
        java.time.LocalDate periodNumberingFrom = periodNumberingFrom(c, sheet);
        return new Settings(limit == null ? null : limit.toPlainString(), dated.floorOn(today).toPlainString(),
                dated.termsOn(today), dated.latePctOn(today).toPlainString(), policyDate(c, sheet), roles,
                periodNumberingFrom == null ? "" : periodNumberingFrom.toString(), gradeTerms,
                cap == null ? "" : cap.toPlainString(), dated.history(),
                proofThreshold == null ? "" : proofThreshold.toPlainString(), permissions(c, sheet),
                graceDays(c, sheet) == null ? "" : String.valueOf(graceDays(c, sheet)),
                Delegations.list(c, sheet), noteThreshold == null ? "" : noteThreshold.toPlainString(),
                entryDate(c, sheet) == null ? "" : entryDate(c, sheet).toString(), gradeGrace,
                pot(c, sheet) == null ? "" : pot(c, sheet).setScale(2).toPlainString(),
                Objects.requireNonNullElse(Parents.parentOf(c, sheet), ""), fiscalStartMonth(c, sheet),
                alertThreshold(c, sheet) == null ? "" : alertThreshold(c, sheet).setScale(2).toPlainString(),
                Objects.requireNonNullElse(roundingText(dated, today), ""),
                reviewThreshold == null ? "" : reviewThreshold.toPlainString(),
                escalateAfter(c, sheet) == null ? "" : String.valueOf(escalateAfter(c, sheet)),
                reviewSla(c, sheet) == null ? "" : String.valueOf(reviewSla(c, sheet)),
                String.join(",", proofKinds(c, sheet)),
                Objects.requireNonNullElse(defaultGradeSet(c, sheet), ""),
                scoreThreshold(c, sheet, "score_mid"), scoreThreshold(c, sheet, "score_high"),
                scoreLog(c, sheet) ? "on" : "",
                maxOpen(c, sheet) == null ? "" : String.valueOf(maxOpen(c, sheet)),
                pendingSla(c, sheet) == null ? "" : String.valueOf(pendingSla(c, sheet)),
                DatedSettings.policyVersions(c, sheet));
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

    /** The rounding mode in force on {@code date} as its setting text; null for none. */
    private static String roundingText(DatedSettings dated, java.time.LocalDate date) {
        java.math.RoundingMode mode = dated.roundingOn(date);
        return mode == null ? null : mode == java.math.RoundingMode.HALF_UP ? DatedSettings.HALF_UP : DatedSettings.HALF_EVEN;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
