package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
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
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * A sheet's settings and roles. The clerk limit ({@code clerk-limit}) is the highest due a clerk
 * may settle: a number with up to two decimals, travelling as a string with two decimals; blank
 * (null) means no limit. The cap ({@code cap}) is the most a person's due-total may be: a number with
 * up to two decimals, or blank (null) for none; a due-total above it shows the cap, an n/a one is not
 * capped. The floor ({@code floor}) is the least a claim's live due may be: a number
 * with up to two decimals (never blank), 1.00 before any is recorded. The terms ({@code terms}) are the
 * number of business days after a claim's date by which it is due (Saturdays, Sundays and the sheet's holidays skipped): a whole number (never blank), 14
 * before any is recorded. A grade may have terms of its own ({@code terms-A}, {@code terms-B}, {@code terms-C}):
 * a whole number of days, or blank for the sheet's terms. A claim's due-by is fixed when it is
 * created from the terms of its person's grade on its date ({@link #termsOn}). A grade may have grace days
 * ({@code grace-A}, {@code grace-B}, {@code grace-C}, dated like the floor): a whole number of days, or blank for none.
 * A claim whose person's grade on its date has a grace in force on that date is overdue only once its due-by plus
 * the grace is before the sheet's today, and its late charge's 30-day boundaries count from there
 * ({@link ClaimController.Late#graced}); its due-by is unchanged.
 * <p>The clerk limit, the cap, the floor, the terms (the sheet's and each grade's) and the late percent
 * and the proof threshold ({@code proof-threshold}: a claim whose due is above the one in force on its date
 * cannot be settled or approved while it has no proofs; blank for none; a grade may have its own, {@code proof-threshold-A}
 * etc., blank for the sheet's, see {@link #proofThresholdOn}) and the note threshold ({@code note-threshold}:
 * a claim whose due is above the one in force on its date cannot be opened with an empty note; blank for none) and the review threshold
 * ({@code review-threshold}: a claim whose due is above the one in force on its date goes to REVIEW when opened; blank for none) are dated ({@link Dated}): each save records its value from a from-date (blank: the sheet's today),
 * keeping those already recorded. A claim takes the floor, late percent, terms and clerk limit in force on its
 * date; a person's cap is the one in force on the date of their latest claim that counts (the sheet's today with none).
 * <p>The policy settings ({@link #POLICY}: the rounding mode, the floor, the cap, the terms, the late percent and the
 * clerk limit) are versioned together: every save of one of them is a new policy version, numbered from 1 in the
 * order made. The current version is their count; the version in force on a date the number whose from-date is on
 * or before it (one with no from-date counts always).
 * <p> The late percent ({@code late-pct}) in force on each 30-day boundary (the due-by plus 30, 60 ... days) is charged on an overdue claim's figure for
 * every full 30 days it is overdue: a percent from 0.00 to 100.00 with up to two decimals (never
 * blank), 0.00 before any is recorded. The rounding mode ({@code rounding}, dated like the floor: half-up or
 * half-even, blank for none) in force on a claim's date decides how it rounds; with none in force, the policy date ({@code policy-date}) decides how claims round (see
 * {@link ClaimController.Rounding}): a date (yyyy-mm-dd), or blank for the sheet's today. Period
 * numbering ({@code period-numbering-from}) numbers claims opened within their period from a date
 * (yyyy-mm-dd) on, or is off when blank. The grace days ({@code grace-days}: a whole number, blank for off,
 * not dated) close every open period whose to-date plus the grace days is before a new today
 * ({@link PeriodController#autoClose}). The entry date ({@code entry-date}: a date, blank for off, not dated) is,
 * while set, the default date of a new claim in place of the sheet's today ({@link #entryDefault}). The escalation gap
 * ({@code escalate-after}: a whole number of days, blank for off, not dated): reminding a claim whose previous
 * reminder was at least that many days before the sheet's today escalates it, once per claim ever
 * ({@link ClaimController#remind}). The maximum of open claims ({@code max-open}: a whole number, blank
 * for none, not dated): opening a claim is refused when its person already has that many OPEN or PENDING
 * claims ({@link #refuseIfMaxOpen}). The pot
 * ({@code pot}: an amount with up to two decimals, blank for none, not dated) is shared out as cuts among
 * the members of each balanced pool (worked out by the screen). The alert threshold ({@code alert-threshold}: an amount
 * with up to two decimals, blank for off, not dated): a change that takes a person's due-total above it writes an ALERT
 * line ({@link Rollup#lines}). The fiscal year start month ({@code fiscal-start-month}: 1 to 12, 1 unless set,
 * not dated) starts each fiscal year, named FY&lt;yyyy&gt; by the calendar year its first day falls in. The parent ({@code parent}: a sheet id, blank for
 * none, not dated) is the sheet whose rates a grade goes by on a date it has none in force on here ({@link Rates}). A role is assigned to a user name: {@code clerk} (the default for any
 * name), {@code steward}, {@code viewer} or {@code restricted}. Stewards settle any claim; a viewer sees everything and changes
 * nothing (see {@link #refuseViewer}); a restricted user's people list shows only their own person (by the user's
 * name) and the people of the crews it leads or belongs to, while every other figure is still over everyone.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    static final String VIEWER = "viewer";
    /** A restricted user lists only their own person and the people of its crews; every other figure is over everyone. */
    static final String RESTRICTED = "restricted";
    /** The roles the permission matrix may list. */
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    /** The roles a user name may be assigned: a viewer sees everything and can change nothing; a restricted user lists only their crews' people. */
    private static final Set<String> ASSIGNABLE = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");
    private static final Pattern PERCENT = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final Pattern GRADE_TERMS = Pattern.compile("terms-[ABC]");
    private static final Pattern GRADE_GRACE = Pattern.compile("grace-[ABC]");
    private static final Pattern GRADE_PROOF_THRESHOLD = Pattern.compile("proof-threshold-[ABC]");
    private static final Pattern GRADE_CLERK_LIMIT = Pattern.compile("clerk-limit-[ABC]");
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");
    private static final Pattern MONTH = Pattern.compile("\\d{1,2}");
    /** The actions of the permission matrix ({@code perm-<action>}), and those the standing rule keeps to stewards. */
    static final List<String> ACTIONS = List.of("open", "settle", "void", "reassign", "close", "reopen", "today");
    private static final Set<String> STEWARD_ONLY = Set.of("reassign", "reopen");

    private SettingsController() {
    }

    record Role(String user, String role) {
    }

    /** A recorded value of a dated setting: its from-date and its value ("" for blank). */
    record Entry(String from, String value) {
    }

    record Settings(String clerkLimit, String cap, String proofThreshold, String floor, int terms, Map<String, Integer> gradeTerms, Map<String, String> gradeGrace, Map<String, String> gradeProofThreshold, Map<String, String> gradeClerkLimit, String latePct, String policyDate, String periodNumberingFrom, String graceDays, List<Role> roles,
            Map<String, List<Entry>> dated, Map<String, String> permissions, String noteThreshold, String entryDate, String pot, String parent, int fiscalStartMonth, String alertThreshold, String roundingMode, String reviewThreshold, String escalateAfter, String reviewSla, String proofKinds, String defaultGrade, String scoreMid, String scoreHigh, String scoreLog, String maxOpen, String pendingSla, int policyVersion, List<String> policyFroms) { // policyVersion: the current policy version (0 with none); policyFroms: each version's from-date, in order ("" for none) // pendingSla: "" when none; // maxOpen: "" when none; // scoreLog: "on", or "" when blank; // scoreMid, scoreHigh: "" when blank; // defaultGrade: "" when blank (A); // proofKinds: "" when none; // reviewSla: "" when none; // escalateAfter: "" when off; // reviewThreshold: "" when none is in force; // roundingMode: "" when none is in force; // alertThreshold: "" when off; // fiscalStartMonth: 1 to 12, 1 unless set; // parent: "" when none; // pot: "" when there is none; // entryDate: "" when off; // noteThreshold: "" when there is none; clerkLimit: null when there is no limit; cap, proofThreshold: "" when there is none; policyDate, periodNumberingFrom: "" when blank; dated: each dated key's recorded values, by from-date
    }

    /** The dated settings: those that carry a figure. */
    private static final List<String> DATED = List.of("clerk-limit", "cap", "floor", "terms", "terms-A", "terms-B", "terms-C", "late-pct", "proof-threshold", "note-threshold", "grace-A", "grace-B", "grace-C", "proof-threshold-A", "proof-threshold-B", "proof-threshold-C", "rounding", "review-threshold", "clerk-limit-A", "clerk-limit-B", "clerk-limit-C");

    /**
     * A dated setting's recorded values, by from-date (a value is null for blank), and its starting
     * value (null when it has none): the value in force on a date is the one with the latest
     * from-date on or before it, else the starting value.
     */
    record Dated(TreeMap<LocalDate, String> values, String start) {

        String on(LocalDate date) {
            Map.Entry<LocalDate, String> e = values.floorEntry(date);
            return e == null ? start : e.getValue();
        }

        BigDecimal moneyOn(LocalDate date) {
            String v = on(date);
            return v == null ? null : new BigDecimal(v).setScale(2);
        }
    }

    /** A dated setting's starting value: 1.00 for the floor, 0.00 for the late percent, 14 for the terms; none otherwise. */
    static String start(String key) {
        return switch (key) {
            case "floor" -> "1.00";
            case "late-pct" -> "0.00";
            case "terms" -> "14";
            default -> null;
        };
    }

    /** A dated setting's recorded values on the sheet; refused when the sheet was never loaded. */
    static Dated dated(Connection c, String sheet, String key) throws SQLException {
        SheetController.today(c, sheet); // the sheet must exist
        TreeMap<LocalDate, String> values = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, setting FROM setting_value WHERE sheet_id = ? AND setting_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.put(rs.getDate(1).toLocalDate(), rs.getString(2));
                }
            }
        }
        return new Dated(values, start(key));
    }

    /** GET /api/sheets/{id}/settings — the settings in force on the sheet's today, the dated settings' recorded values, and the roles. */
    public static void get(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            String limit = ClaimController.money(clerkLimit(c, sheet));
            BigDecimal capValue = cap(c, sheet);
            String cap = capValue == null ? "" : ClaimController.money(capValue);
            LocalDate today = SheetController.today(c, sheet);
            String floor = ClaimController.money(floors(c, sheet).moneyOn(today));
            int terms = Integer.parseInt(dated(c, sheet, "terms").on(today));
            Map<String, Integer> gradeTerms = new TreeMap<>();
            for (String g : List.of("A", "B", "C")) {
                String v = dated(c, sheet, "terms-" + g).on(today);
                if (v != null) {
                    gradeTerms.put(g, Integer.parseInt(v));
                }
            }
            Map<String, String> gradeGrace = new TreeMap<>();
            for (String g : List.of("A", "B", "C")) {
                String v = dated(c, sheet, "grace-" + g).on(today);
                gradeGrace.put(g, v == null ? "" : v);
            }
            Map<String, String> gradeProofThreshold = new TreeMap<>();
            for (String g : List.of("A", "B", "C")) {
                BigDecimal v = dated(c, sheet, "proof-threshold-" + g).moneyOn(today);
                gradeProofThreshold.put(g, v == null ? "" : ClaimController.money(v));
            }
            Map<String, String> gradeClerkLimit = new TreeMap<>();
            for (String g : List.of("A", "B", "C")) {
                BigDecimal v = dated(c, sheet, "clerk-limit-" + g).moneyOn(today);
                gradeClerkLimit.put(g, v == null ? "" : ClaimController.money(v));
            }
            String latePct = ClaimController.money(latePcts(c, sheet).moneyOn(today));
            LocalDate policy = policyDate(c, sheet);
            String rounding = dated(c, sheet, "rounding").on(today);
            String policyDate = policy == null ? "" : policy.toString();
            LocalDate numbering = periodNumberingFrom(c, sheet);
            String numberingFrom = numbering == null ? "" : numbering.toString();
            Integer grace = graceDays(c, sheet);
            Integer escalate = escalateAfter(c, sheet);
            Integer sla = reviewSla(c, sheet);
            BigDecimal potValue = pot(c, sheet);
            BigDecimal alert = alertThreshold(c, sheet);
            LocalDate entry = entryDate(c, sheet);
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
            Map<String, List<Entry>> recorded = new TreeMap<>();
            for (String key : DATED) {
                List<Entry> entries = new ArrayList<>();
                for (Map.Entry<LocalDate, String> e : dated(c, sheet, key).values().entrySet()) {
                    entries.add(new Entry(e.getKey().toString(), e.getValue() == null ? "" : e.getValue()));
                }
                recorded.put(key, entries);
            }
            BigDecimal thresholdValue = proofThresholds(c, sheet).moneyOn(today);
            String threshold = thresholdValue == null ? "" : ClaimController.money(thresholdValue);
            BigDecimal noteValue = noteThresholds(c, sheet).moneyOn(today);
            String noteThreshold = noteValue == null ? "" : ClaimController.money(noteValue);
            BigDecimal reviewValue = reviewThresholds(c, sheet).moneyOn(today);
            String reviewThreshold = reviewValue == null ? "" : ClaimController.money(reviewValue);
            List<LocalDate> froms = policyFroms(c, sheet);
            List<String> fromTexts = froms.stream().map(f -> f == null ? "" : f.toString()).toList();
            Map<String, String> permissions = new TreeMap<>();
            for (String action : ACTIONS) {
                permissions.put(action, permissionSet(c, sheet, action));
            }
            ctx.json(new Settings(limit, cap, threshold, floor, terms, gradeTerms, gradeGrace, gradeProofThreshold, gradeClerkLimit, latePct, policyDate, numberingFrom, grace == null ? "" : grace.toString(), roles, recorded, permissions, noteThreshold, entry == null ? "" : entry.toString(), potValue == null ? "" : ClaimController.money(potValue), parentOf(c, sheet), fiscalStartMonth(c, sheet), alert == null ? "" : ClaimController.money(alert), rounding == null ? "" : rounding, reviewThreshold, escalate == null ? "" : escalate.toString(), sla == null ? "" : sla.toString(), String.join(",", proofKinds(c, sheet)), defaultGradeSet(c, sheet), shownInt(scoreThreshold(c, sheet, "score_mid")), shownInt(scoreThreshold(c, sheet, "score_high")), scoreLog(c, sheet) ? "on" : "", shownInt(maxOpen(c, sheet)), shownInt(pendingSla(c, sheet)), froms.size(), fromTexts));
        }
    }

    /**
     * POST /api/sheets/{id}/settings {key, value, from} — change a setting (clerk-limit, cap, floor,
     * terms, terms-A/B/C, late-pct, policy-date or period-numbering-from). A dated setting records its
     * value from {@code from} (blank: the sheet's today); the policy date and period numbering are not dated.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawKey = body.get("key");
        String key = rawKey == null ? "" : rawKey.toString().trim();
        Object rawValue = body.get("value");
        String text = rawValue == null ? "" : rawValue.toString().trim();
        if (key.equals("grace-days")) {
            setGraceDays(ctx, sheet, user, text);
            return;
        }
        if (key.equals("max-open")) {
            setMaxOpen(ctx, sheet, user, text);
            return;
        }
        if (key.equals("escalate-after")) {
            setEscalateAfter(ctx, sheet, user, text);
            return;
        }
        if (key.equals("default-grade")) {
            setDefaultGrade(ctx, sheet, user, text);
            return;
        }
        if (key.equals("review-sla")) {
            setReviewSla(ctx, sheet, user, text);
            return;
        }
        if (key.equals("pending-sla")) {
            setPendingSla(ctx, sheet, user, text);
            return;
        }
        if (key.equals("score-mid") || key.equals("score-high")) {
            setScoreThreshold(ctx, sheet, user, key, text);
            return;
        }
        if (key.equals("score-log")) {
            setScoreLog(ctx, sheet, user, text);
            return;
        }
        if (key.equals("proof-kinds")) {
            setProofKinds(ctx, sheet, user, text);
            return;
        }
        if (key.equals("pot")) {
            setPot(ctx, sheet, user, text);
            return;
        }
        if (key.equals("alert-threshold")) {
            setAlertThreshold(ctx, sheet, user, text);
            return;
        }
        if (key.equals("fiscal-start-month")) {
            setFiscalStartMonth(ctx, sheet, user, text);
            return;
        }
        if (key.equals("parent")) {
            setParent(ctx, sheet, user, text);
            return;
        }
        if (key.equals("policy-date") || key.equals("period-numbering-from") || key.equals("entry-date")) {
            setUndated(ctx, sheet, user, key, text);
            return;
        }
        if (key.startsWith("perm-") && ACTIONS.contains(key.substring("perm-".length()))) {
            setPermission(ctx, sheet, user, key.substring("perm-".length()), text);
            return;
        }
        if (!DATED.contains(key)) {
            throw new BadRequestResponse("no such setting");
        }
        Object rawFrom = body.get("from");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        LocalDate given;
        if (fromText.isEmpty()) {
            given = null;
        } else {
            try {
                given = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("the from-date must be a date (yyyy-mm-dd), or blank for the sheet's today");
            }
        }
        String stored; // null for blank
        String shown;
        if (key.equals("terms")) {
            if (!DAYS.matcher(text).matches()) {
                throw new BadRequestResponse("the terms must be a whole number of days");
            }
            stored = Integer.toString(Integer.parseInt(text));
            shown = stored;
        } else if (GRADE_TERMS.matcher(key).matches()) {
            if (text.isEmpty()) {
                stored = null;
            } else if (DAYS.matcher(text).matches()) {
                stored = Integer.toString(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse("a grade's terms must be a whole number of days, or blank for the sheet's terms");
            }
            shown = stored == null ? "" : stored;
        } else if (GRADE_GRACE.matcher(key).matches()) {
            if (text.isEmpty()) {
                stored = null;
            } else if (DAYS.matcher(text).matches()) {
                stored = Integer.toString(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse("a grade's grace must be a whole number of days, or blank for none");
            }
            shown = stored == null ? "" : stored;
        } else if (key.equals("rounding")) {
            if (text.isEmpty()) {
                stored = null;
            } else if (text.equals("half-up") || text.equals("half-even")) {
                stored = text;
            } else {
                throw new BadRequestResponse("the rounding mode must be half-up or half-even, or blank for none");
            }
            shown = stored == null ? "" : stored;
        } else if (key.equals("late-pct")) {
            if (!PERCENT.matcher(text).matches() || new BigDecimal(text).compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new BadRequestResponse("the late percent must be from 0.00 to 100.00 with up to two decimals");
            }
            stored = new BigDecimal(text).setScale(2).toPlainString();
            shown = stored;
        } else {
            BigDecimal money = money(key, text);
            stored = money == null ? null : ClaimController.money(money);
            shown = stored == null ? "" : stored;
        }
        String[] current = new String[1];
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist; locks it
            LocalDate today = SheetController.today(c, sheet);
            LocalDate from = given == null ? today : given;
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO setting_value (sheet_id, setting_key, from_date, setting) KEY (sheet_id, setting_key, from_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, key);
                ps.setDate(3, java.sql.Date.valueOf(from));
                ps.setString(4, stored);
                ps.executeUpdate();
            }
            History.setting(c, sheet, key, from, stored);
            if (POLICY.contains(key)) {
                addPolicyVersion(c, sheet, key, from, stored);
            }
            String now = dated(c, sheet, key).on(today);
            current[0] = now == null ? "" : now;
            String entry = Audit.change("SETTING_CHANGED", sheet, user, "key=" + key, "value=" + shown);
            if (given != null) {
                entry += " from=" + given;
            }
            // The cap, the floor and the late percent move live dues, so the rollup lines follow the setting's own line.
            Audit.recordAndCommit(c, Rollup.withLines(entry, c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("key", key, "value", current[0]));
    }

    /** Save the grace days: a whole number of days, or blank for off. Not dated. */
    private static void setGraceDays(Context ctx, String sheet, String user, String text) throws SQLException {
        Integer value;
        if (text.isEmpty()) {
            value = null;
        } else if (DAYS.matcher(text).matches()) {
            value = Integer.parseInt(text);
        } else {
            throw new BadRequestResponse("the grace days must be a whole number of days, or blank for off");
        }
        String shown = value == null ? "" : value.toString();
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET grace_days = ? WHERE id = ?")) {
                ps.setObject(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=grace-days", "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", "grace-days", "value", shown));
    }

    /** Save the proof kinds: a comma separated list of kinds (receipt, photo), or blank for none. Not dated. */
    private static void setProofKinds(Context ctx, String sheet, String user, String text) throws SQLException {
        java.util.LinkedHashSet<String> kinds = new java.util.LinkedHashSet<>();
        if (!text.isEmpty()) {
            for (String part : text.split(",", -1)) {
                String kind = part.trim();
                if (!ClaimController.PROOF_KINDS.contains(kind)) {
                    throw new BadRequestResponse("the proof kinds must be a comma separated list of receipt and photo, or blank for none");
                }
                kinds.add(kind);
            }
        }
        String shown = String.join(",", kinds);
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                ps.setString(1, shown.isEmpty() ? null : shown);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=proof-kinds", "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", "proof-kinds", "value", shown));
    }

    /** The sheet's proof kinds, in the order listed; empty when none. */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_kinds FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                String v = rs.getString(1);
                return v == null || v.isEmpty() ? List.of() : List.of(v.split(","));
            }
        }
    }

    /** Save the escalation gap: a whole number of days, or blank for off. Not dated. */
    private static void setEscalateAfter(Context ctx, String sheet, String user, String text) throws SQLException {
        Integer value;
        if (text.isEmpty()) {
            value = null;
        } else if (DAYS.matcher(text).matches()) {
            value = Integer.parseInt(text);
        } else {
            throw new BadRequestResponse("the escalation gap must be a whole number of days, or blank for off");
        }
        String shown = value == null ? "" : value.toString();
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET escalate_after = ? WHERE id = ?")) {
                ps.setObject(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=escalate-after", "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", "escalate-after", "value", shown));
    }

    /** Save the default grade: one of the grades, or blank for A. Not dated; changes no one. */
    private static void setDefaultGrade(Context ctx, String sheet, String user, String text) throws SQLException {
        if (!text.isEmpty() && !text.matches("[A-Z]{1,3}")) {
            throw new BadRequestResponse("the default grade must be one of the sheet's grades, or blank for A");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            if (!text.isEmpty() && !GradeController.known(c, sheet, text)) {
                throw new BadRequestResponse("the default grade must be one of the sheet's grades, or blank for A");
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                ps.setString(1, text.isEmpty() ? null : text);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=default-grade", "value=" + text));
            return null;
        });
        ctx.json(Map.of("key", "default-grade", "value", text));
    }

    /** The sheet's default grade as set: "" when blank. */
    static String defaultGradeSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                String v = rs.getString(1);
                return v == null ? "" : v;
            }
        }
    }

    /** The grade a new person takes when none is given: the sheet's default grade, A when blank. */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String v = defaultGradeSet(c, sheet);
        // A retired default grade cannot be chosen for a new person: the default falls back to A.
        return v.isEmpty() || GradeController.retired(c, sheet).contains(v) ? "A" : v;
    }

    /** Save the review SLA: a whole number of days, or blank for none. Not dated. */
    private static void setReviewSla(Context ctx, String sheet, String user, String text) throws SQLException {
        Integer value;
        if (text.isEmpty()) {
            value = null;
        } else if (DAYS.matcher(text).matches()) {
            value = Integer.parseInt(text);
        } else {
            throw new BadRequestResponse("the review SLA must be a whole number of days, or blank for none");
        }
        String shown = value == null ? "" : value.toString();
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET review_sla = ? WHERE id = ?")) {
                ps.setObject(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=review-sla", "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", "review-sla", "value", shown));
    }

    /** Save the pending SLA: a whole number of days, or blank for none. Not dated. */
    private static void setPendingSla(Context ctx, String sheet, String user, String text) throws SQLException {
        Integer value;
        if (text.isEmpty()) {
            value = null;
        } else if (DAYS.matcher(text).matches()) {
            value = Integer.parseInt(text);
        } else {
            throw new BadRequestResponse("the pending SLA must be a whole number of days, or blank for none");
        }
        String shown = value == null ? "" : value.toString();
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pending_sla = ? WHERE id = ?")) {
                ps.setObject(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=pending-sla", "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", "pending-sla", "value", shown));
    }

    /** Save the pot: an amount with up to two decimals, or blank for none. Not dated. */
    private static void setPot(Context ctx, String sheet, String user, String text) throws SQLException {
        BigDecimal value;
        if (text.isEmpty()) {
            value = null;
        } else if (LIMIT.matcher(text).matches()) {
            value = new BigDecimal(text).setScale(2);
        } else {
            throw new BadRequestResponse("the pot must be a number with up to two decimals, or blank for none");
        }
        String shown = value == null ? "" : ClaimController.money(value);
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                ps.setBigDecimal(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            // The cap covers a person's due-total plus their cut total, so the pot can move due-totals.
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("SETTING_CHANGED", sheet, user, "key=pot", "value=" + shown),
                    c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("key", "pot", "value", shown));
    }

    /**
     * Save the parent: a sheet id, or blank for none. Not dated. Refused when it is this sheet, when it
     * names a sheet that has this sheet as an ancestor, or when it names a sheet never loaded.
     */
    private static void setParent(Context ctx, String sheet, String user, String text) throws SQLException {
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist; locks it
            if (!text.isEmpty()) {
                if (text.equals(sheet)) {
                    throw new HttpResponseException(422, "a sheet cannot be its own parent");
                }
                if (!SheetController.exists(c, text)) {
                    throw new HttpResponseException(422, "the parent must be a sheet that has been loaded");
                }
                if (Rates.ancestors(c, text, Integer.MAX_VALUE).contains(sheet)) {
                    throw new HttpResponseException(422, "the parent cannot be a sheet that has this sheet as an ancestor");
                }
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM sheet_parent WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                ps.executeUpdate();
            }
            if (!text.isEmpty()) {
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO sheet_parent (sheet_id, parent_id) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, text);
                    ps.executeUpdate();
                }
            }
            // The parent's rates move live dues, so the rollup lines follow the setting's own line.
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("SETTING_CHANGED", sheet, user,
                    "key=parent", "value=" + text), c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("key", "parent", "value", text));
    }

    /** Save the fiscal year start month: a whole number from 1 to 12. Not dated; anything else is refused. */
    private static void setFiscalStartMonth(Context ctx, String sheet, String user, String text) throws SQLException {
        if (!MONTH.matcher(text).matches()) {
            throw new BadRequestResponse("the fiscal year start month must be a whole number from 1 to 12");
        }
        int value = Integer.parseInt(text);
        if (value < 1 || value > 12) {
            throw new BadRequestResponse("the fiscal year start month must be a whole number from 1 to 12");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                ps.setInt(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=fiscal-start-month", "value=" + value));
            return null;
        });
        ctx.json(Map.of("key", "fiscal-start-month", "value", Integer.toString(value)));
    }

    /** The sheet's fiscal year start month, 1 to 12: 1 unless set. */
    static int fiscalStartMonth(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT fiscal_start_month FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? 1 : v;
            }
        }
    }

    /** The sheet's parent as set: "" when none. */
    static String parentOf(Connection c, String sheet) throws SQLException {
        String p = Rates.parent(c, sheet);
        return p == null ? "" : p;
    }

    /** Save the alert threshold: an amount with up to two decimals, or blank for off. Not dated. */
    private static void setAlertThreshold(Context ctx, String sheet, String user, String text) throws SQLException {
        BigDecimal value;
        if (text.isEmpty()) {
            value = null;
        } else if (LIMIT.matcher(text).matches()) {
            value = new BigDecimal(text).setScale(2);
        } else {
            throw new BadRequestResponse("the alert threshold must be a number with up to two decimals, or blank for off");
        }
        String shown = value == null ? "" : ClaimController.money(value);
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                ps.setBigDecimal(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=alert-threshold", "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", "alert-threshold", "value", shown));
    }

    /** The sheet's alert threshold; null when blank (off). */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                BigDecimal v = rs.getBigDecimal(1);
                return v == null ? null : v.setScale(2);
            }
        }
    }

    /** The sheet's pot; null when blank (none). */
    static BigDecimal pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                BigDecimal v = rs.getBigDecimal(1);
                return v == null ? null : v.setScale(2);
            }
        }
    }

    /** Save the maximum of open claims per person: a whole number, or blank for none. Not dated. */
    private static void setMaxOpen(Context ctx, String sheet, String user, String text) throws SQLException {
        Integer value;
        if (text.isEmpty()) {
            value = null;
        } else if (DAYS.matcher(text).matches()) {
            value = Integer.parseInt(text);
        } else {
            throw new BadRequestResponse("the maximum of open claims must be a whole number, or blank for none");
        }
        String shown = value == null ? "" : value.toString();
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET max_open = ? WHERE id = ?")) {
                ps.setObject(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=max-open", "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", "max-open", "value", shown));
    }

    /** The sheet's maximum of open claims per person; null when blank (none). */
    static Integer maxOpen(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT max_open FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** Refuse (422) opening a claim of a person who already has the sheet's maximum of OPEN or PENDING claims. */
    static void refuseIfMaxOpen(Connection c, String sheet, long personId) throws SQLException {
        Integer max = maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ? AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getLong(1) >= max) {
                    throw new io.javalin.http.HttpResponseException(422, "a person may have at most " + max + " open claims");
                }
            }
        }
    }

    /** The sheet's escalation gap in days; null when blank (escalation is off). */
    static Integer escalateAfter(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT escalate_after FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    private static final Pattern WHOLE = Pattern.compile("-?\\d{1,9}");

    /** Save a score threshold (score-mid or score-high): a whole number, or blank for unset. Not dated. */
    private static void setScoreThreshold(Context ctx, String sheet, String user, String key, String text) throws SQLException {
        Integer value;
        if (text.isEmpty()) {
            value = null;
        } else if (WHOLE.matcher(text).matches()) {
            value = Integer.parseInt(text);
        } else {
            throw new BadRequestResponse("a score threshold must be a whole number, or blank for none");
        }
        String column = key.equals("score-mid") ? "score_mid" : "score_high";
        String shown = shownInt(value);
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                ps.setObject(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=" + key, "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", key, "value", shown));
    }

    /** Save the score log switch: on, or blank for off. Not dated. */
    private static void setScoreLog(Context ctx, String sheet, String user, String text) throws SQLException {
        if (!text.isEmpty() && !text.equals("on")) {
            throw new BadRequestResponse("the score log is on, or blank for off");
        }
        boolean on = text.equals("on");
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                ps.setBoolean(1, on);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=score-log", "value=" + text));
            return null;
        });
        ctx.json(Map.of("key", "score-log", "value", text));
    }

    /** Whether the sheet's score log is on. */
    static boolean scoreLog(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT score_log FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                return rs.getBoolean(1);
            }
        }
    }

    private static String shownInt(Integer v) {
        return v == null ? "" : v.toString();
    }

    /** A score threshold of the sheet (column score_mid or score_high); null when blank. */
    static Integer scoreThreshold(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** The sheet's review SLA in days; null when blank (none). */
    static Integer reviewSla(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT review_sla FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** The sheet's pending SLA in days; null when blank (none). */
    static Integer pendingSla(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pending_sla FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** The sheet's grace days; null when blank (auto close is off). */
    static Integer graceDays(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT grace_days FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** Save the policy date, the period numbering date or the entry date: a date, or blank. None is dated. */
    private static void setUndated(Context ctx, String sheet, String user, String key, String text) throws SQLException {
        String column = key.equals("policy-date") ? "policy_date" : key.equals("entry-date") ? "entry_date" : "period_numbering_from";
        Object value;
        String shown;
        if (text.isEmpty()) {
            value = null;
            shown = "";
        } else {
            LocalDate date;
            try {
                date = LocalDate.parse(text);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("the " + key.replace('-', ' ') + " must be a date (yyyy-mm-dd), or blank");
            }
            value = java.sql.Date.valueOf(date);
            shown = date.toString();
        }
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                ps.setObject(1, value);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            if (key.equals("policy-date")) {
                History.setting(c, sheet, key, LocalDate.of(1, 1, 1), shown.isEmpty() ? null : shown);
            }
            // The policy date moves live dues, so the rollup lines follow the setting's own line.
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("SETTING_CHANGED", sheet, user,
                    "key=" + key, "value=" + shown), c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("key", key, "value", shown));
    }

    /**
     * Save an action's entry in the permission matrix: a comma separated list of roles, or blank for
     * the standing rule. Not dated.
     */
    private static void setPermission(Context ctx, String sheet, String user, String action, String text) throws SQLException {
        List<String> parts = new ArrayList<>();
        if (!text.isEmpty()) {
            for (String part : text.split(",", -1)) {
                String role = part.trim().toLowerCase(java.util.Locale.ROOT);
                if (!ROLES.contains(role)) {
                    throw new BadRequestResponse("the roles for " + action + " must be clerk or steward, separated by commas, or blank");
                }
                if (!parts.contains(role)) {
                    parts.add(role);
                }
            }
        }
        String shown = String.join(",", parts);
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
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
            Audit.recordAndCommit(c, Audit.change("SETTING_CHANGED", sheet, user, "key=perm-" + action, "value=" + shown));
            return null;
        });
        ctx.json(Map.of("key", "perm-" + action, "value", shown));
    }

    /** An action's entry in the permission matrix as set: "" when blank (the standing rule). */
    private static String permissionSet(Connection c, String sheet, String action) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT roles FROM sheet_permission WHERE sheet_id = ? AND action = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, action);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "";
            }
        }
    }

    /** Whether a role may take an action: by the permission matrix, else the standing rule. */
    static boolean allowed(Connection c, String sheet, String role, String action) throws SQLException {
        String set = permissionSet(c, sheet, action);
        if (set.isEmpty()) {
            return STEWARD.equals(role) || !STEWARD_ONLY.contains(action);
        }
        return List.of(set.split(",")).contains(role);
    }

    /** Refuse (403) a user whose role may not take an action. */
    static void refuseUnlessAllowed(Connection c, String sheet, String user, String action) throws SQLException {
        if (!allowed(c, sheet, role(c, sheet, user), action)) {
            throw new io.javalin.http.ForbiddenResponse("a " + role(c, sheet, user) + " may not " + action + " here");
        }
    }

    /** The terms for a person's claim dated {@code date}: the person's own terms, else those of the grade in force on it in force on that date, else the sheet's terms in force on that date. */
    static int termsOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        Integer own = PersonController.termsOn(c, personId, date);
        if (own != null) {
            return own;
        }
        String grade = PersonController.gradeOn(c, personId, date);
        String byGrade = grade == null ? null : dated(c, sheet, "terms-" + grade.trim()).on(date);
        return Integer.parseInt(byGrade != null ? byGrade : dated(c, sheet, "terms").on(date));
    }

    /** A money setting's value as typed: null for a blank clerk limit or cap. */
    private static BigDecimal money(String key, String text) {
        BigDecimal value;
        if (text.isEmpty() && (key.equals("clerk-limit") || key.equals("cap") || key.equals("proof-threshold") || GRADE_PROOF_THRESHOLD.matcher(key).matches() || GRADE_CLERK_LIMIT.matcher(key).matches() || key.equals("note-threshold") || key.equals("review-threshold"))) {
            value = null;
        } else if (LIMIT.matcher(text).matches()) {
            value = new BigDecimal(text).setScale(2);
        } else if (key.equals("floor")) {
            throw new BadRequestResponse("the floor must be a number with up to two decimals");
        } else if (key.equals("proof-threshold")) {
            throw new BadRequestResponse("the proof threshold must be a number with up to two decimals, or blank");
        } else if (GRADE_PROOF_THRESHOLD.matcher(key).matches()) {
            throw new BadRequestResponse("a grade's proof threshold must be a number with up to two decimals, or blank for the sheet's");
        } else if (GRADE_CLERK_LIMIT.matcher(key).matches()) {
            throw new BadRequestResponse("a grade's clerk limit must be a number with up to two decimals, or blank for the sheet's");
        } else if (key.equals("note-threshold")) {
            throw new BadRequestResponse("the note threshold must be a number with up to two decimals, or blank");
        } else if (key.equals("review-threshold")) {
            throw new BadRequestResponse("the review threshold must be a number with up to two decimals, or blank");
        } else if (key.equals("cap")) {
            throw new BadRequestResponse("the cap must be a number with up to two decimals, or blank");
        } else {
            throw new BadRequestResponse("the clerk limit must be a number with up to two decimals, or blank");
        }
        return value;
    }

    /** POST /api/sheets/{id}/roles {user, role} — assign a role to a user name. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String by = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawUser = body.get("user");
        String name = rawUser == null ? "" : rawUser.toString().trim();
        if (name.isEmpty() || name.length() > 200) {
            throw new BadRequestResponse("a user name is required");
        }
        Object rawRole = body.get("role");
        String role = rawRole == null ? "" : rawRole.toString().trim();
        if (!ASSIGNABLE.contains(role)) {
            throw new BadRequestResponse("role must be clerk, steward, viewer or restricted");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("ROLE_SET", sheet, by, "user=" + name, "role=" + role));
            return null;
        });
        ctx.json(new Role(name, role));
    }

    /** The sheet's clerk limit in force on its today; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "clerk-limit").moneyOn(SheetController.today(c, sheet));
    }

    /**
     * The clerk limit for a claim of a person dated {@code date}: the limit of the person's grade on that date
     * ({@code clerk-limit-A} etc.) in force on it when one is set, else the sheet's in force on it; null for none.
     */
    static BigDecimal clerkLimit(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        String grade = PersonController.gradeOn(c, personId, date);
        BigDecimal own = grade == null ? null : dated(c, sheet, "clerk-limit-" + grade.trim()).moneyOn(date);
        return own != null ? own : dated(c, sheet, "clerk-limit").moneyOn(date);
    }

    /** The sheet's cap in force on its today: the most a person's due-total may be; null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        return caps(c, sheet).moneyOn(SheetController.today(c, sheet));
    }

    /** The sheet's caps: a person's cap is the one in force on the date of their latest claim that counts. */
    static Dated caps(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "cap");
    }

    /** The policy settings, versioned together: every save of one of them is a new policy version (V126). */
    static final Set<String> POLICY = Set.of("rounding", "floor", "cap", "terms", "late-pct", "clerk-limit");

    /** The sheet's policy versions' from-dates, in version order (null: a version with none, counting always). */
    static List<LocalDate> policyFroms(Connection c, String sheet) throws SQLException {
        List<LocalDate> froms = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date d = rs.getDate(1);
                    froms.add(d == null ? null : d.toLocalDate());
                }
            }
        }
        return froms;
    }

    /** The policy version in force on a date: the number of versions whose from-date is on or before it (or none). */
    static int policyOn(List<LocalDate> froms, LocalDate date) {
        int n = 0;
        for (LocalDate from : froms) {
            if (from == null || !from.isAfter(date)) {
                n++;
            }
        }
        return n;
    }

    /**
     * A policy version as listed: its number, from-date ("" for none), setting, value ("" for blank), claim count,
     * and the due of its claims that count (see {@link PersonController#countsClaimed}), added up.
     */
    public record PolicyVersion(int version, String from, String key, String value, int claims, String dueTotal) {
    }

    /**
     * The sheet's policy versions, oldest first, each with the count of the sheet's claims whose policy version
     * it is (the version in force on the claim's date, see {@link #policyOn}).
     */
    public static void policyVersions(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            List<LocalDate> froms = policyFroms(c, sheet);
            int[] counts = new int[froms.size() + 1];
            BigDecimal[] dues = new BigDecimal[froms.size() + 1];
            java.util.Arrays.fill(dues, BigDecimal.ZERO.setScale(2));
            List<long[]> counting = new ArrayList<>(); // claim id, policy version
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.claim_date, c.id, CASE WHEN " + PersonController.countsClaimed("c")
                            + " THEN TRUE ELSE FALSE END FROM claim c WHERE c.sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int on = policyOn(froms, rs.getDate(1).toLocalDate());
                        counts[on]++;
                        if (rs.getBoolean(3)) {
                            counting.add(new long[] {rs.getLong(2), on});
                        }
                    }
                }
            }
            for (long[] claim : counting) {
                String due = Rollup.claimDue(c, sheet, claim[0]);
                if (!"n/a".equals(due)) {
                    dues[(int) claim[1]] = dues[(int) claim[1]].add(new BigDecimal(due));
                }
            }
            List<PolicyVersion> versions = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version, from_date, setting_key, setting FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int version = rs.getInt(1);
                        java.sql.Date from = rs.getDate(2);
                        String value = rs.getString(4);
                        versions.add(new PolicyVersion(version, from == null ? "" : from.toLocalDate().toString(),
                                rs.getString(3), value == null ? "" : value,
                                version < counts.length ? counts[version] : 0,
                                ClaimController.money(version < dues.length ? dues[version] : BigDecimal.ZERO)));
                    }
                }
            }
            ctx.json(versions);
        }
    }

    /** Record a new policy version: a policy setting's value saved from a from-date. */
    private static void addPolicyVersion(Connection c, String sheet, String key, LocalDate from, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting) "
                        + "SELECT ?, COALESCE(MAX(version), 0) + 1, ?, ?, ? FROM policy_version WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, from == null ? null : java.sql.Date.valueOf(from));
            ps.setString(4, value);
            ps.setString(5, sheet);
            ps.executeUpdate();
        }
    }

    /** A due-total held to the cap: the lesser of the two (unchanged when there is no cap). */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap) {
        return cap == null || dueTotal.compareTo(cap) <= 0 ? dueTotal : cap.setScale(2);
    }

    /**
     * A due-total held to the cap less the person's cut total (in cents), not below 0.00: the cap covers the
     * due-total and the cut total together (unchanged when there is no cap).
     */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap, long cutCents) {
        if (cap == null) {
            return dueTotal;
        }
        BigDecimal room = cap.subtract(BigDecimal.valueOf(cutCents, 2)).max(BigDecimal.ZERO).setScale(2);
        return capped(dueTotal, room);
    }

    /** The sheet's floors: the least a claim's live due may be is the one in force on the claim's date. */
    static Dated floors(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "floor");
    }

    /** The sheet's proof thresholds: a claim whose due is above the one in force on its date needs a proof to be settled or approved; none when blank. */
    static Dated proofThresholds(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "proof-threshold");
    }

    /**
     * The proof threshold in force for a claim of a person on a date: the threshold of the person's grade on
     * that date ({@code proof-threshold-A} etc.) in force on it when one is set, else the sheet's; null for none.
     */
    static BigDecimal proofThresholdOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        String grade = PersonController.gradeOn(c, personId, date);
        BigDecimal own = grade == null ? null : dated(c, sheet, "proof-threshold-" + grade.trim()).moneyOn(date);
        return own != null ? own : proofThresholds(c, sheet).moneyOn(date);
    }

    /** The sheet's note thresholds: a claim whose due is above the one in force on its date cannot be opened with an empty note; none when blank. */
    static Dated noteThresholds(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "note-threshold");
    }

    /** The sheet's review thresholds: a claim whose due is above the one in force on its date goes to REVIEW when opened; none when blank. */
    static Dated reviewThresholds(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "review-threshold");
    }

    /** Each grade's grace days (grace-A, grace-B, grace-C), by grade: a claim takes the one of its person's grade on its date in force on that date; none when blank. */
    static Map<String, Dated> graces(Connection c, String sheet) throws SQLException {
        Map<String, Dated> graces = new TreeMap<>();
        for (String g : List.of("A", "B", "C")) {
            graces.put(g, dated(c, sheet, "grace-" + g));
        }
        return graces;
    }

    /** The sheet's late percents: an overdue claim is charged, for every full 30 days, the one in force on that boundary date. */
    static Dated latePcts(Connection c, String sheet) throws SQLException {
        return dated(c, sheet, "late-pct");
    }

    /** The sheet's period numbering from-date as set; null when blank (period numbering is off). */
    static LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                java.sql.Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's entry date as set; null when blank (off: a new claim defaults to the sheet's today). */
    static LocalDate entryDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT entry_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                java.sql.Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The default date of a new claim: the entry date while it is set, otherwise the sheet's today. */
    static LocalDate entryDefault(Connection c, String sheet) throws SQLException {
        LocalDate entry = entryDate(c, sheet);
        return entry != null ? entry : SheetController.today(c, sheet);
    }

    /** The sheet's policy date as set; null when blank (the sheet's today stands in). */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                java.sql.Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** Whether the user is a viewer on the sheet. */
    static boolean isViewer(Connection c, String sheet, String user) throws SQLException {
        return VIEWER.equals(role(c, sheet, user));
    }

    /**
     * Before every change to a sheet (any POST under /api/sheets/{id}/ but the load, the user's
     * locale, the bulk actions and generating plans): refuse (403) a viewer, before anything is read
     * or written. A bulk action by a viewer goes through with every chosen claim refused instead, and
     * a viewer's generate with every plan date refused (it makes nothing), and a viewer's monthly
     * period generate likewise makes nothing.
     */
    public static void refuseViewer(Context ctx) throws SQLException {
        if (!ctx.method().name().equals("POST")) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.endsWith("/locale") || path.endsWith("/bulk-open") || path.endsWith("/bulk-settle") || path.endsWith("/bulk-void") || path.endsWith("/bulk-redate") || path.endsWith("/bulk-grade")
                || path.endsWith("/bulk-retire") || path.endsWith("/bulk-hold") || path.endsWith("/plans/generate") || path.endsWith("/periods/generate")) {
            return;
        }
        String user = ctx.header("X-User");
        if (user == null || user.isBlank()) {
            return; // the handler refuses it: sign in first
        }
        String sheet = ctx.pathParam("id").trim();
        boolean viewer;
        try (Connection c = Database.dataSource().getConnection()) {
            viewer = isViewer(c, sheet, user.trim());
        }
        if (viewer) {
            throw new io.javalin.http.ForbiddenResponse("a viewer can change nothing");
        }
    }

    /** The signed-in user's role, as {@link #role} gives it. */
    record MyRole(String user, String role) {
    }

    /**
     * GET /api/sheets/{id}/my-role — the signed-in user's role on the sheet (a delegation in force on the
     * sheet's today included); under an as-of date, the role they had then, read from the sheet as it stood.
     */
    public static void myRole(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(new MyRole(user, role(c, sheet, user)));
        }
    }

    /** A user's role on the sheet in every rule: steward while a delegation to them is in force on the sheet's today, else as assigned. */
    static String role(Connection c, String sheet, String user) throws SQLException {
        if (DelegationController.delegator(c, sheet, user) != null) {
            return STEWARD;
        }
        return assignedRole(c, sheet, user);
    }

    /** A user's role on the sheet as assigned: clerk unless assigned otherwise. */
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

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
