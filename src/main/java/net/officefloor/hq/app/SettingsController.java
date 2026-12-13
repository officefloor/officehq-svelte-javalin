package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;

/**
 * A sheet's settings: the role of each user name (clerk by default, steward, viewer, or restricted), the clerk limit,
 * the floor, the cap, the terms, the late percent, the policy date and the period numbering from-date.
 */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    static final String VIEWER = "viewer";
    static final String RESTRICTED = "restricted";
    /** The roles the permission matrix may name. */
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    /** The roles a user name may be assigned. */
    private static final Set<String> ASSIGNABLE = Set.of(CLERK, STEWARD, VIEWER, RESTRICTED);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");
    private static final Pattern PCT = Pattern.compile("\\d{1,4}(\\.\\d{1,2})?");
    private static final Pattern DAYS = Pattern.compile("\\d{1,4}");
    private static final Pattern ROUNDING = Pattern.compile("half-up|half-even");

    private SettingsController() {
    }

    /**
     * GET /api/sheets/{id}/settings — the values in force on the sheet's today: {clerkLimit, floor,
     * cap, terms, gradeTerms, gradeClerkLimit, latePct, proofThreshold, gradeProofThreshold, policyDate, periodNumberingFrom, roles: [{user, role}]}.
     */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            List<Map<String, Object>> roles = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT user_name, role FROM sheet_role WHERE sheet_id = ? ORDER BY user_name")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        roles.add(role(rs.getString(1), rs.getString(2)));
                    }
                }
            }
            Map<String, Object> m = inForce(c, sheet);
            m.put("roles", roles);
            m.put("delegations", DelegationController.list(c, sheet));
            ctx.json(m);
        }
    }

    /** The settings in force on the sheet's today, as the settings panel shows them. */
    private static Map<String, Object> inForce(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        History h = history(c, sheet);
        Map<String, Object> m = new HashMap<>();
        BigDecimal limit = h.clerkLimit(today);
        m.put("clerkLimit", limit == null ? null : limit.setScale(2).toPlainString());
        Map<String, String> gradeClerkLimit = new LinkedHashMap<>();
        for (String grade : GRADES) {
            gradeClerkLimit.put(grade, h.on("clerk-limit-" + grade, today));
        }
        m.put("gradeClerkLimit", gradeClerkLimit);
        m.put("floor", h.floor(today).setScale(2).toPlainString());
        BigDecimal cap = h.cap(today);
        m.put("cap", cap == null ? null : cap.setScale(2).toPlainString());
        m.put("terms", h.terms(today));
        Map<String, Integer> gradeTerms = new LinkedHashMap<>();
        for (String grade : GRADES) {
            String own = h.on("terms-" + grade, today);
            gradeTerms.put(grade, own == null ? null : Integer.parseInt(own));
        }
        m.put("gradeTerms", gradeTerms);
        Map<String, Integer> gradeGrace = new LinkedHashMap<>();
        for (String grade : GRADES) {
            String own = h.on("grace-" + grade, today);
            gradeGrace.put(grade, own == null ? null : Integer.parseInt(own));
        }
        m.put("gradeGrace", gradeGrace);
        Map<String, String> gradeProofThreshold = new LinkedHashMap<>();
        for (String grade : GRADES) {
            gradeProofThreshold.put(grade, h.on("proof-threshold-" + grade, today));
        }
        m.put("gradeProofThreshold", gradeProofThreshold);
        m.put("latePct", h.latePct(today).setScale(2).toPlainString());
        String rounding = h.on("rounding", today);
        m.put("rounding", rounding == null ? "" : rounding);
        BigDecimal threshold = h.proofThreshold(today);
        m.put("proofThreshold", threshold == null ? null : threshold.setScale(2).toPlainString());
        BigDecimal noteThreshold = h.noteThreshold(today);
        m.put("noteThreshold", noteThreshold == null ? null : noteThreshold.setScale(2).toPlainString());
        BigDecimal reviewThreshold = h.reviewThreshold(today);
        m.put("reviewThreshold", reviewThreshold == null ? null : reviewThreshold.setScale(2).toPlainString());
        LocalDate policy = policyDateSet(c, sheet);
        m.put("policyDate", policy == null ? "" : policy.toString());
        LocalDate numbering = periodNumberingFrom(c, sheet);
        m.put("periodNumberingFrom", numbering == null ? "" : numbering.toString());
        Integer grace = graceDays(c, sheet);
        m.put("graceDays", grace == null ? "" : grace.toString());
        Integer escalate = escalateAfter(c, sheet);
        m.put("escalateAfter", escalate == null ? "" : escalate.toString());
        Integer reviewSla = reviewSla(c, sheet);
        m.put("reviewSla", reviewSla == null ? "" : reviewSla.toString());
        Integer pendingSla = pendingSla(c, sheet);
        m.put("pendingSla", pendingSla == null ? "" : pendingSla.toString());
        Integer maxOpen = maxOpen(c, sheet);
        m.put("maxOpen", maxOpen == null ? "" : maxOpen.toString());
        Integer scoreMid = scoreThreshold(c, sheet, "score_mid");
        m.put("scoreMid", scoreMid == null ? "" : scoreMid.toString());
        Integer scoreHigh = scoreThreshold(c, sheet, "score_high");
        m.put("scoreHigh", scoreHigh == null ? "" : scoreHigh.toString());
        m.put("scoreLog", scoreLog(c, sheet) ? "on" : "");
        m.put("fiscalStartMonth", Integer.toString(fiscalStartMonth(c, sheet)));
        LocalDate entry = entryDate(c, sheet);
        m.put("entryDate", entry == null ? "" : entry.toString());
        BigDecimal pot = pot(c, sheet);
        m.put("pot", pot == null ? "" : pot.toPlainString());
        BigDecimal alert = alertThreshold(c, sheet);
        m.put("alertThreshold", alert == null ? "" : alert.toPlainString());
        m.put("proofKinds", String.join(",", proofKinds(c, sheet)));
        String defaultGrade = defaultGradeSet(c, sheet);
        m.put("defaultGrade", defaultGrade == null ? "" : defaultGrade);
        // The parent is not dated: an as-of screen shows it as the store holds it now.
        String parent;
        if (Database.dataSource() == Database.store()) {
            parent = RateController.parentOf(c, sheet);
        } else {
            try (Connection live = Database.store().getConnection()) {
                parent = RateController.parentOf(live, sheet);
            }
        }
        m.put("parent", parent == null ? "" : parent);
        // The values recorded of the settings a claim takes on its date, by from-date, oldest first.
        Map<String, Object> dated = new LinkedHashMap<>();
        List<String> datedShown = new ArrayList<>(List.of("floor", "late-pct", "rounding", "cap", "clerk-limit"));
        for (String grade : GRADES) {
            datedShown.add("grace-" + grade);
        }
        for (String key : datedShown) {
            List<Map<String, Object>> values = new ArrayList<>();
            for (Map.Entry<LocalDate, String> e : h.values().getOrDefault(key, new TreeMap<>()).entrySet()) {
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("from", e.getKey().toString());
                v.put("value", e.getValue());
                values.add(v);
            }
            dated.put(key, values);
        }
        m.put("dated", dated);
        m.put("policyVersions", policyVersions(c, sheet));
        m.put("permissions", permissions(c, sheet));
        return m;
    }

    /** POST /api/sheets/{id}/roles {user, role} — assigns a role to a user name. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String by = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String user = text(body.get("user"));
        String role = text(body.get("role"));
        if (user.isEmpty() || user.length() > 200) {
            throw new BadRequestResponse("A user name is required");
        }
        if (!ASSIGNABLE.contains(role)) {
            throw new BadRequestResponse("The role must be clerk, steward, viewer or restricted");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.change("ROLE_SET", sheet, by, "user=" + user, "role=" + role);
            c.commit();
        }
        ctx.json(role(user, role));
    }

    /** A dated setting: its body key, its stored key, its pattern, and the message when it does not match. */
    private record DatedKey(String field, String key, Pattern pattern, String error, boolean money) {
    }

    /** A dated setting to save: its key, value (null: cleared), from-date and whether one was given. */
    private record DatedSave(DatedKey k, String value, LocalDate from, boolean fromGiven) {
    }

    private static List<DatedKey> datedKeys() {
        List<DatedKey> keys = new ArrayList<>();
        keys.add(new DatedKey("clerkLimit", "clerk-limit", LIMIT,
                "The clerk limit must be 0.00 or more, with up to two decimals", true));
        for (String grade : GRADES) {
            keys.add(new DatedKey("clerk-limit-" + grade, "clerk-limit-" + grade, LIMIT,
                    "The clerk limit of grade " + grade + " must be 0.00 or more, with up to two decimals", true));
        }
        keys.add(new DatedKey("floor", "floor", LIMIT, "The floor must be 0.00 or more, with up to two decimals", true));
        keys.add(new DatedKey("cap", "cap", LIMIT, "The cap must be 0.00 or more, with up to two decimals", true));
        keys.add(new DatedKey("terms", "terms", DAYS, "The terms must be a whole number of days, 0 or more", false));
        for (String grade : GRADES) {
            keys.add(new DatedKey("terms-" + grade, "terms-" + grade, DAYS,
                    "The terms of grade " + grade + " must be a whole number of days, 0 or more", false));
        }
        for (String grade : GRADES) {
            keys.add(new DatedKey("grace-" + grade, "grace-" + grade, DAYS,
                    "The grace days of grade " + grade + " must be a whole number of days, 0 or more", false));
        }
        keys.add(new DatedKey("latePct", "late-pct", PCT,
                "The late percent must be 0.00 or more, with up to two decimals", true));
        keys.add(new DatedKey("proofThreshold", "proof-threshold", LIMIT,
                "The proof threshold must be 0.00 or more, with up to two decimals", true));
        for (String grade : GRADES) {
            keys.add(new DatedKey("proof-threshold-" + grade, "proof-threshold-" + grade, LIMIT,
                    "The proof threshold of grade " + grade + " must be 0.00 or more, with up to two decimals", true));
        }
        keys.add(new DatedKey("rounding", "rounding", ROUNDING,
                "The rounding mode must be half-up or half-even", false));
        keys.add(new DatedKey("noteThreshold", "note-threshold", LIMIT,
                "The note threshold must be 0.00 or more, with up to two decimals", true));
        keys.add(new DatedKey("reviewThreshold", "review-threshold", LIMIT,
                "The review threshold must be 0.00 or more, with up to two decimals", true));
        return keys;
    }

    /**
     * POST /api/sheets/{id}/settings {clerkLimit?, clerk-limit-A?, clerk-limit-B?, clerk-limit-C?, floor?, cap?, terms?, terms-A?, terms-B?, terms-C?, grace-A?, grace-B?, grace-C?,
     * latePct?, proofThreshold?, proof-threshold-A?, proof-threshold-B?, proof-threshold-C?, policyDate?, periodNumberingFrom?, graceDays?, escalateAfter?, reviewSla?, pendingSla?, maxOpen?, scoreMid?, scoreHigh?, fiscalStartMonth?, entryDate?, pot?, alertThreshold?} — sets the settings the body carries. A setting
     * that carries a figure is recorded from its from-date, given as {@code <field>From} (blank: the
     * sheet's today); one already recorded from that date is replaced. A blank clerk limit, cap or proof
     * threshold means none from then on, a blank floor, terms or late percent the starting value (1.00, 14,
     * 0.00), blank terms of a grade the sheet's terms, blank grace days or proof threshold of a grade none (the grade follows the sheet's threshold). A blank policy date is the sheet's today, a
     * blank period numbering from-date turns it off. Answers the values in force on the sheet's today.
     */
    public static void save(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String by = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        boolean setPolicy = body.containsKey("policyDate");
        boolean setNumbering = body.containsKey("periodNumberingFrom");
        boolean setGrace = body.containsKey("graceDays");
        boolean setEscalate = body.containsKey("escalateAfter");
        boolean setReviewSla = body.containsKey("reviewSla");
        boolean setPendingSla = body.containsKey("pendingSla");
        boolean setMaxOpen = body.containsKey("maxOpen");
        boolean setScoreMid = body.containsKey("scoreMid");
        boolean setScoreHigh = body.containsKey("scoreHigh");
        Integer scoreMid = setScoreMid ? wholeNumber(body.get("scoreMid"), "The mid score threshold") : null;
        Integer scoreHigh = setScoreHigh ? wholeNumber(body.get("scoreHigh"), "The high score threshold") : null;
        boolean setScoreLog = body.containsKey("scoreLog");
        boolean scoreLog = false;
        if (setScoreLog) {
            String text = text(body.get("scoreLog"));
            if (!text.isEmpty() && !text.equals("on")) {
                throw new BadRequestResponse("The score log must be on or blank");
            }
            scoreLog = text.equals("on");
        }
        boolean setFiscal = body.containsKey("fiscalStartMonth");
        int fiscal = 1;
        if (setFiscal) {
            String text = text(body.get("fiscalStartMonth"));
            if (!text.isEmpty()) {
                if (!text.matches("\\d{1,2}") || Integer.parseInt(text) < 1 || Integer.parseInt(text) > 12) {
                    throw new BadRequestResponse("The fiscal year start month must be a month, 1 to 12");
                }
                fiscal = Integer.parseInt(text);
            }
        }
        boolean setEntry = body.containsKey("entryDate");
        boolean setPot = body.containsKey("pot");
        boolean setAlert = body.containsKey("alertThreshold");
        BigDecimal alert = null;
        if (setAlert) {
            String text = text(body.get("alertThreshold"));
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("The alert threshold must be 0.00 or more, with up to two decimals");
                }
                alert = new BigDecimal(text).setScale(2);
            }
        }
        boolean setProofKinds = body.containsKey("proofKinds");
        String proofKinds = null;
        if (setProofKinds) {
            List<String> kinds = new ArrayList<>();
            String text = text(body.get("proofKinds"));
            if (!text.isEmpty()) {
                for (String part : text.split(",", -1)) {
                    String kind = part.trim();
                    if (!ClaimController.PROOF_KINDS.contains(kind)) {
                        throw new BadRequestResponse("The proof kinds must be a comma separated list of receipt and photo");
                    }
                    if (!kinds.contains(kind)) {
                        kinds.add(kind);
                    }
                }
            }
            proofKinds = String.join(",", kinds);
        }
        boolean setDefaultGrade = body.containsKey("defaultGrade");
        String defaultGrade = setDefaultGrade ? text(body.get("defaultGrade")) : null;
        if (setDefaultGrade && !defaultGrade.isEmpty() && !GradeController.isCode(defaultGrade)) {
            throw new BadRequestResponse("The default grade must be one of the sheet's grades, or blank");
        }
        boolean setParent = body.containsKey("parent");
        String parent = setParent ? text(body.get("parent")) : null;
        BigDecimal pot = null;
        if (setPot) {
            String text = text(body.get("pot"));
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("The pot must be 0.00 or more, with up to two decimals");
                }
                pot = new BigDecimal(text).setScale(2);
            }
        }
        LocalDate entry = null;
        if (setEntry) {
            String text = text(body.get("entryDate"));
            if (!text.isEmpty()) {
                try {
                    entry = LocalDate.parse(text, ISO_DATE);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The entry date must be a date (yyyy-mm-dd)");
                }
            }
        }
        Integer grace = null;
        if (setGrace) {
            String text = text(body.get("graceDays"));
            if (!text.isEmpty()) {
                if (!DAYS.matcher(text).matches()) {
                    throw new BadRequestResponse("The grace days must be a whole number of days, 0 or more");
                }
                grace = Integer.parseInt(text);
            }
        }
        Integer escalate = null;
        if (setEscalate) {
            String text = text(body.get("escalateAfter"));
            if (!text.isEmpty()) {
                if (!DAYS.matcher(text).matches()) {
                    throw new BadRequestResponse("The escalation gap must be a whole number of days, 0 or more");
                }
                escalate = Integer.parseInt(text);
            }
        }
        Integer reviewSla = null;
        if (setReviewSla) {
            String text = text(body.get("reviewSla"));
            if (!text.isEmpty()) {
                if (!DAYS.matcher(text).matches()) {
                    throw new BadRequestResponse("The review SLA must be a whole number of days, 0 or more");
                }
                reviewSla = Integer.parseInt(text);
            }
        }
        Integer pendingSla = null;
        if (setPendingSla) {
            String text = text(body.get("pendingSla"));
            if (!text.isEmpty()) {
                if (!DAYS.matcher(text).matches()) {
                    throw new BadRequestResponse("The pending SLA must be a whole number of days, 0 or more");
                }
                pendingSla = Integer.parseInt(text);
            }
        }
        Integer maxOpen = null;
        if (setMaxOpen) {
            String text = text(body.get("maxOpen"));
            if (!text.isEmpty()) {
                if (!DAYS.matcher(text).matches()) {
                    throw new BadRequestResponse("The maximum of open claims must be a whole number, 0 or more");
                }
                maxOpen = Integer.parseInt(text);
            }
        }
        List<DatedSave> saves = new ArrayList<>();
        for (DatedKey k : datedKeys()) {
            if (!body.containsKey(k.field())) {
                continue;
            }
            String text = text(body.get(k.field()));
            String value = null;
            if (!text.isEmpty()) {
                if (!k.pattern().matcher(text).matches()) {
                    throw new BadRequestResponse(k.error());
                }
                value = k.money() ? new BigDecimal(text).setScale(2).toPlainString()
                        : k.pattern() == ROUNDING ? text
                        : String.valueOf(Integer.parseInt(text));
            }
            String fromText = text(body.get(k.field() + "From"));
            LocalDate from = null;
            if (!fromText.isEmpty()) {
                try {
                    from = LocalDate.parse(fromText, ISO_DATE);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The from-date must be a date (yyyy-mm-dd)");
                }
            }
            saves.add(new DatedSave(k, value, from, from != null));
        }
        LocalDate policy = null;
        if (setPolicy) {
            String text = text(body.get("policyDate"));
            if (!text.isEmpty()) {
                try {
                    policy = LocalDate.parse(text, ISO_DATE);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The policy date must be a date (yyyy-mm-dd)");
                }
            }
        }
        Map<String, String> perms = new LinkedHashMap<>();
        for (String action : ACTIONS) {
            String field = "perm-" + action;
            if (!body.containsKey(field)) {
                continue;
            }
            List<String> roles = new ArrayList<>();
            for (String part : text(body.get(field)).split(",")) {
                String r = part.trim();
                if (r.isEmpty()) {
                    continue;
                }
                if (!ROLES.contains(r)) {
                    throw new BadRequestResponse("The roles of " + action + " must be clerk or steward, separated by commas");
                }
                if (!roles.contains(r)) {
                    roles.add(r);
                }
            }
            perms.put(action, String.join(",", roles));
        }
        LocalDate numbering = null;
        if (setNumbering) {
            String text = text(body.get("periodNumberingFrom"));
            if (!text.isEmpty()) {
                try {
                    numbering = LocalDate.parse(text, ISO_DATE);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("The period numbering from-date must be a date (yyyy-mm-dd)");
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            if (setDefaultGrade && !defaultGrade.isEmpty() && !GradeController.isGrade(c, sheet, defaultGrade)) {
                // Checked before anything is written, so a refused default grade leaves the whole save unmade.
                throw new BadRequestResponse("The default grade must be one of the sheet's grades, or blank");
            }
            if (setParent && !parent.isEmpty()) {
                // Checked before anything is written, so a refused parent leaves the whole save unmade.
                refuseParent(c, sheet, parent);
            }
            for (DatedSave save : saves) {
                // The floor, the cap and the late percent move live figures, so the figures they move
                // are told after them. A claim's due-by is fixed when it is created, so the terms move
                // no claim already made; the clerk limit moves no figure.
                String key = save.k().key();
                boolean moves = key.equals("floor") || key.equals("cap") || key.equals("late-pct")
                        || key.equals("rounding") || key.startsWith("grace-");
                Rollup.Snapshot before = moves ? Rollup.before(c, sheet) : null;
                LocalDate from = save.from() != null ? save.from() : today;
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO setting_value (sheet_id, setting_key, from_date, setting) "
                                + "KEY (sheet_id, setting_key, from_date) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, key);
                    ps.setDate(3, java.sql.Date.valueOf(from));
                    ps.setString(4, save.value());
                    ps.executeUpdate();
                }
                String shown = save.value() != null ? save.value()
                        : key.equals("floor") ? DEFAULT_FLOOR.toPlainString()
                        : key.equals("late-pct") ? DEFAULT_LATE_PCT.toPlainString()
                        : key.equals("terms") ? String.valueOf(DEFAULT_TERMS)
                        : "";
                if (POLICY_KEYS.contains(key)) {
                    addPolicyVersion(c, sheet, key, from, shown);
                }
                if (save.fromGiven()) {
                    Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown, "from=" + from);
                } else {
                    Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + shown);
                }
                if (moves) {
                    Rollup.audit(c, sheet, by, before);
                }
            }
            if (setPolicy) {
                // The policy date decides how live figures round, so the figures it moves are told after it.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET policy_date = ? WHERE id = ?")) {
                    ps.setDate(1, policy == null ? null : java.sql.Date.valueOf(policy));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=policy-date",
                        "value=" + (policy == null ? "" : policy.toString()));
                Rollup.audit(c, sheet, by, before);
            }
            if (setNumbering) {
                // Numbers already given are kept; only claims opened from now on follow it.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET period_numbering_from = ? WHERE id = ?")) {
                    ps.setDate(1, numbering == null ? null : java.sql.Date.valueOf(numbering));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=period-numbering-from",
                        "value=" + (numbering == null ? "" : numbering.toString()));
            }
            if (setGrace) {
                // Grace days act only when the sheet's today is changed; they move no figure now.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET grace_days = ? WHERE id = ?")) {
                    if (grace == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, grace);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=grace-days", "value=" + (grace == null ? "" : grace));
            }
            if (setEscalate) {
                // The escalation gap acts only when a claim is reminded; it moves no figure now.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET escalate_after = ? WHERE id = ?")) {
                    if (escalate == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, escalate);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=escalate-after", "value=" + (escalate == null ? "" : escalate));
            }
            if (setReviewSla) {
                // The review SLA only marks REVIEW claims late; it moves no figure.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET review_sla = ? WHERE id = ?")) {
                    if (reviewSla == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, reviewSla);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=review-sla", "value=" + (reviewSla == null ? "" : reviewSla));
            }
            if (setPendingSla) {
                // The pending SLA only marks PENDING claims late; it moves no figure.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pending_sla = ? WHERE id = ?")) {
                    if (pendingSla == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, pendingSla);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=pending-sla", "value=" + (pendingSla == null ? "" : pendingSla));
            }
            if (setMaxOpen) {
                // The maximum only refuses opening claims; it moves no figure.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET max_open = ? WHERE id = ?")) {
                    if (maxOpen == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, maxOpen);
                    }
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=max-open", "value=" + (maxOpen == null ? "" : maxOpen));
            }
            if (setScoreMid) {
                // The score thresholds only band each person's score; they move no figure.
                saveScoreThreshold(c, sheet, "score_mid", scoreMid);
                Audit.change("SETTING_CHANGED", sheet, by, "key=score-mid", "value=" + (scoreMid == null ? "" : scoreMid));
            }
            if (setScoreLog) {
                // The score log only writes SCORE lines when the sheet's today changes; it moves no figure.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET score_log = ? WHERE id = ?")) {
                    ps.setBoolean(1, scoreLog);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=score-log", "value=" + (scoreLog ? "on" : ""));
            }
            if (setScoreHigh) {
                saveScoreThreshold(c, sheet, "score_high", scoreHigh);
                Audit.change("SETTING_CHANGED", sheet, by, "key=score-high", "value=" + (scoreHigh == null ? "" : scoreHigh));
            }
            if (setFiscal) {
                // The fiscal year start month only names fiscal years; it moves no figure.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET fiscal_start_month = ? WHERE id = ?")) {
                    ps.setInt(1, fiscal);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=fiscal-start-month", "value=" + fiscal);
            }
            if (setEntry) {
                // The entry date only dates claims made from now on; it moves no figure now.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET entry_date = ? WHERE id = ?")) {
                    ps.setDate(1, entry == null ? null : java.sql.Date.valueOf(entry));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=entry-date", "value=" + (entry == null ? "" : entry.toString()));
            }
            if (setPot) {
                // The pot moves the pools' cuts, and through the cap the due-totals of their members.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET pot = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, pot);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=pot", "value=" + (pot == null ? "" : pot.toPlainString()));
                Rollup.audit(c, sheet, by, before);
            }
            if (setAlert) {
                // The alert threshold moves no figure: it is read when a later change tells its rollup.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET alert_threshold = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, alert);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=alert-threshold",
                        "value=" + (alert == null ? "" : alert.toPlainString()));
            }
            if (setProofKinds) {
                // The proof kinds act only when a claim is settled or approved; they move no figure.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET proof_kinds = ? WHERE id = ?")) {
                    ps.setString(1, proofKinds.isEmpty() ? null : proofKinds);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=proof-kinds", "value=" + proofKinds);
            }
            if (setDefaultGrade) {
                // The default grade is given only to people added later; it changes no one.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET default_grade = ? WHERE id = ?")) {
                    ps.setString(1, defaultGrade.isEmpty() ? null : defaultGrade);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=default-grade", "value=" + defaultGrade);
            }
            if (setParent) {
                // The parent's rates stand in for rates this sheet lacks, so the figures it moves are told after it.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET parent_id = ? WHERE id = ?")) {
                    ps.setString(1, parent.isEmpty() ? null : parent);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=parent", "value=" + parent);
                Rollup.audit(c, sheet, by, before);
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
                Audit.change("SETTING_CHANGED", sheet, by, "key=perm-" + e.getKey(), "value=" + e.getValue());
            }
            // A setting that moves no figure is not told by a rollup, but a statement as of a date reads it.
            net.officefloor.hq.app.History.record(c, sheet);
            Map<String, Object> m = inForce(c, sheet);
            c.commit();
            ctx.json(m);
        }
    }

    /** The policy settings, versioned together: every change to one of them is a new policy version. */
    static final Set<String> POLICY_KEYS = Set.of("rounding", "floor", "cap", "terms", "late-pct", "clerk-limit");

    /** Records a change to a policy setting as the sheet's next policy version, from its from-date, with the value it set. */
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

    /** The sheet's policy versions in the order made: {version, key, from, value} (from blank: counts always). */
    static List<Map<String, Object>> policyVersions(Connection c, String sheet) throws SQLException {
        List<Map<String, Object>> all = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version, setting_key, from_date, setting FROM policy_version WHERE sheet_id = ? ORDER BY version")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> v = new LinkedHashMap<>();
                    v.put("version", rs.getInt(1));
                    v.put("key", rs.getString(2));
                    java.sql.Date d = rs.getDate(3);
                    v.put("from", d == null ? "" : d.toLocalDate().toString());
                    String value = rs.getString(4);
                    v.put("value", value == null ? "" : value);
                    all.add(v);
                }
            }
        }
        return all;
    }

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    /**
     * The sheet's period numbering from-date, or null when it is blank (off). While the sheet's today
     * is on or after it, a claim opened is numbered within its period.
     */
    static LocalDate periodNumberingFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT period_numbering_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The sheet's alert threshold, or null when it is blank (off; not dated). */
    static BigDecimal alertThreshold(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alert_threshold FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal t = rs.next() ? rs.getBigDecimal(1) : null;
                return t == null ? null : t.setScale(2);
            }
        }
    }

    /** The sheet's proof kinds (not dated): the kinds a claim above the proof threshold needs a proof of each; none when blank. */
    static List<String> proofKinds(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_kinds FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String v = rs.next() ? rs.getString(1) : null;
                return v == null || v.isBlank() ? List.of() : List.of(v.split(","));
            }
        }
    }

    /** The sheet's default grade as set (not dated), or null when it is blank. */
    static String defaultGradeSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT default_grade FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String v = rs.next() ? rs.getString(1) : null;
                return v == null || v.isBlank() ? null : v;
            }
        }
    }

    /** The grade a person added without one is given: the sheet's default grade, A when it is blank or retired. */
    static String defaultGrade(Connection c, String sheet) throws SQLException {
        String g = defaultGradeSet(c, sheet);
        // A retired default grade cannot be chosen: the person is given A instead.
        return g == null || GradeController.isRetired(c, sheet, g) ? "A" : g;
    }

    /** The sheet's pot, or null when it is blank (none; not dated). */
    static BigDecimal pot(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal p = rs.next() ? rs.getBigDecimal(1) : null;
                return p == null ? null : p.setScale(2);
            }
        }
    }

    /** The sheet's entry date, or null when it is blank (off: not dated). */
    static LocalDate entryDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT entry_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The date a new claim takes when none is given: the entry date while set, else the sheet's today. */
    static LocalDate claimDefaultDate(Connection c, String sheet) throws SQLException {
        LocalDate entry = entryDate(c, sheet);
        return entry != null ? entry : SheetController.today(c, sheet);
    }

    /** The month (1 to 12) the sheet's fiscal year starts in; 1 unless set. */
    static int fiscalStartMonth(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT fiscal_start_month FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) >= 1 ? rs.getInt(1) : 1;
            }
        }
    }

    /** A whole-number setting from the body, or null when blank; refuses anything else. */
    private static Integer wholeNumber(Object value, String what) {
        String text = text(value);
        if (text.isEmpty()) {
            return null;
        }
        if (!text.matches("-?\\d{1,9}")) {
            throw new BadRequestResponse(what + " must be a whole number");
        }
        return Integer.parseInt(text);
    }

    private static void saveScoreThreshold(Connection c, String sheet, String column, Integer value) throws SQLException {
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

    /** One of the sheet's score thresholds (column score_mid or score_high), or null when blank. */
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

    /** The sheet's maximum of OPEN or PENDING claims per person, or null when blank (none). */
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

    /** The sheet's pending SLA in days, or null when blank (none). */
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

    /** The sheet's review SLA in days, or null when blank (none). */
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

    /** The sheet's escalation gap in days, or null when blank (off). */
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

    /** The sheet's grace days, or null when blank (off). */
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

    /** The policy date set on a sheet, or null when it is blank. */
    static LocalDate policyDateSet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /**
     * The sheet's policy date in force: the one set, or the sheet's today when it is blank. A claim
     * dated before it rounds half up; one dated on or after it, half to even.
     */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        LocalDate set = policyDateSet(c, sheet);
        return set != null ? set : SheetController.today(c, sheet);
    }

    /** The late percent of a sheet before any is recorded. */
    static final BigDecimal DEFAULT_LATE_PCT = new BigDecimal("0.00");

    /** The floor of a sheet before any is recorded. */
    static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");

    /** The terms of a sheet before any are recorded, in days. */
    static final int DEFAULT_TERMS = 14;

    /** The grades that may have terms of their own. */
    static final List<String> GRADES = List.of("A", "B", "C");

    /**
     * The dated settings recorded on a sheet: for each key, its values by from-date (a null value is
     * one cleared). The value in force on a date is the one with the latest from-date on or before it.
     */
    record History(Map<String, TreeMap<LocalDate, String>> values) {

        /** The value of a key in force on a date; null when none is (or it was cleared). */
        String on(String key, LocalDate date) {
            TreeMap<LocalDate, String> dated = values.get(key);
            Map.Entry<LocalDate, String> e = dated == null ? null : dated.floorEntry(date);
            return e == null ? null : e.getValue();
        }

        /** The floor in force on a date: a claim's live due is at least this figure. */
        BigDecimal floor(LocalDate date) {
            String v = on("floor", date);
            return v == null ? DEFAULT_FLOOR : new BigDecimal(v);
        }

        /** The late percent in force on a date: charged on an overdue claim's figure for every full 30 days overdue. */
        BigDecimal latePct(LocalDate date) {
            String v = on("late-pct", date);
            return v == null ? DEFAULT_LATE_PCT : new BigDecimal(v);
        }

        /** The sheet's terms in force on a date: a claim is due by this many business days after its date. */
        int terms(LocalDate date) {
            String v = on("terms", date);
            return v == null ? DEFAULT_TERMS : Integer.parseInt(v);
        }

        /** The terms of a grade in force on a date: its own, or the sheet's when it has none (or the grade is null). */
        int termsOf(String grade, LocalDate date) {
            String own = grade == null ? null : on("terms-" + grade.trim(), date);
            return own == null ? terms(date) : Integer.parseInt(own);
        }

        /** The grace days of a grade in force on a date, or 0 when it has none (or the grade is null). */
        int graceOf(String grade, LocalDate date) {
            String own = grade == null ? null : on("grace-" + grade.trim(), date);
            return own == null ? 0 : Integer.parseInt(own);
        }

        /** The clerk limit in force on a date, or null when there is none. */
        BigDecimal clerkLimit(LocalDate date) {
            String v = on("clerk-limit", date);
            return v == null ? null : new BigDecimal(v);
        }

        /**
         * The clerk limit in force for a person of a grade on a date: the grade's own when one is in
         * force then, else the sheet's; null when neither is.
         */
        BigDecimal clerkLimitOf(String grade, LocalDate date) {
            String own = grade == null ? null : on("clerk-limit-" + grade.trim(), date);
            return own != null ? new BigDecimal(own) : clerkLimit(date);
        }

        /** The proof threshold in force on a date, or null when there is none. */
        BigDecimal proofThreshold(LocalDate date) {
            String v = on("proof-threshold", date);
            return v == null ? null : new BigDecimal(v);
        }

        /**
         * The proof threshold in force for a claim of a grade on a date: the grade's own when one is in
         * force then, else the sheet's; null when neither is.
         */
        BigDecimal proofThresholdOf(String grade, LocalDate date) {
            String own = grade == null ? null : on("proof-threshold-" + grade.trim(), date);
            return own != null ? new BigDecimal(own) : proofThreshold(date);
        }

        /** The review threshold in force on a date, or null when there is none. */
        BigDecimal reviewThreshold(LocalDate date) {
            String v = on("review-threshold", date);
            return v == null ? null : new BigDecimal(v);
        }

        /** The note threshold in force on a date, or null when there is none. */
        BigDecimal noteThreshold(LocalDate date) {
            String v = on("note-threshold", date);
            return v == null ? null : new BigDecimal(v);
        }

        /**
         * The rounding mode in force on a date (a claim's live figures round by it), or null when none
         * is: such a claim rounds as the policy date says.
         */
        java.math.RoundingMode rounding(LocalDate date) {
            String v = on("rounding", date);
            return v == null ? null : v.equals("half-up") ? java.math.RoundingMode.HALF_UP : java.math.RoundingMode.HALF_EVEN;
        }

        /** The cap in force on a date, or null when there is none: a person's due-total is at most this figure. */
        BigDecimal cap(LocalDate date) {
            String v = on("cap", date);
            return v == null ? null : new BigDecimal(v);
        }
    }

    /** The dated settings recorded on a sheet. */
    static History history(Connection c, String sheet) throws SQLException {
        Map<String, TreeMap<LocalDate, String>> values = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting FROM setting_value WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.computeIfAbsent(rs.getString(1), k -> new TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getString(3));
                }
            }
        }
        return new History(values);
    }

    /** The floor in force on a date. */
    static BigDecimal floor(Connection c, String sheet, LocalDate date) throws SQLException {
        return history(c, sheet).floor(date);
    }

    /** The cap in force on the sheet's today, or null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        return history(c, sheet).cap(SheetController.today(c, sheet));
    }

    /** The cap a person's due-total is held to: the cap less their cut total, not below 0.00; no cap stays none. */
    static BigDecimal capLess(BigDecimal cap, BigDecimal cutTotal) {
        if (cap == null) {
            return null;
        }
        BigDecimal left = cap.subtract(cutTotal);
        return left.signum() < 0 ? BigDecimal.ZERO.setScale(2) : left;
    }

    /** A due-total under the cap: at most the cap; n/a (null) and no cap leave it as it is. */
    static BigDecimal capped(BigDecimal due, BigDecimal cap) {
        return due == null || cap == null || due.compareTo(cap) <= 0 ? due : cap;
    }

    /** The terms of a grade in force on a date: its own, or the sheet's when it has none (or the grade is null). */
    static int termsOf(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        return history(c, sheet).termsOf(grade, date);
    }

    /** The role of a user name on a sheet: clerk unless set otherwise. */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        if (DelegationController.delegator(c, sheet, user) != null) {
            return STEWARD;
        }
        return storedRoleOf(c, sheet, user);
    }

    /** The role set for a user name on a sheet (clerk unless set otherwise), not counting delegation. */
    static String storedRoleOf(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : CLERK;
            }
        }
    }

    /** Whether a user name is a viewer on a sheet: one who sees everything and may change nothing. */
    static boolean isViewer(Connection c, String sheet, String user) throws SQLException {
        return VIEWER.equals(roleOf(c, sheet, user));
    }

    /** Refuses (403, reason VIEWER) any change by a viewer. */
    static void refuseViewer(Connection c, String sheet, String user) throws SQLException {
        if (isViewer(c, sheet, user)) {
            throw new io.javalin.http.ForbiddenResponse("A viewer may not change anything", Map.of("reason", "VIEWER"));
        }
    }

    /** The actions the permission matrix covers. */
    static final List<String> ACTIONS = List.of("open", "settle", "void", "reassign", "close", "reopen", "today");

    /** The roles that may take an action under the standing rule (a blank matrix entry). */
    static Set<String> standing(String action) {
        if ("today".equals(action)) {
            return Set.of(CLERK, STEWARD, RESTRICTED);   // anyone but a viewer
        }
        return "reassign".equals(action) || "reopen".equals(action) ? Set.of(STEWARD) : ROLES;
    }

    /** The permission matrix of a sheet as set: each action and its roles ("" when blank: the standing rule). */
    static Map<String, String> permissions(Connection c, String sheet) throws SQLException {
        Map<String, String> m = new LinkedHashMap<>();
        for (String action : ACTIONS) {
            m.put(action, "");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT action, roles FROM sheet_permission WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    m.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return m;
    }

    /** Whether a user's role on a sheet may take an action of the permission matrix. */
    static boolean allowed(Connection c, String sheet, String user, String action) throws SQLException {
        String set = permissions(c, sheet).getOrDefault(action, "");
        Set<String> roles = set.isEmpty() ? standing(action) : Set.of(set.split(","));
        return roles.contains(roleOf(c, sheet, user));
    }

    /**
     * The clerk limit in force for a person's claim on the sheet's today: their grade's (on that day)
     * when one is set, else the sheet's; null when there is none.
     */
    static BigDecimal clerkLimitOf(Connection c, String sheet, long personId) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        return history(c, sheet).clerkLimitOf(PersonController.gradeOn(c, personId, today), today);
    }

    /**
     * The clerk limit in force for a person's claim on its own date: their grade's (on that date)
     * when one is set, else the sheet's; null when there is none.
     */
    static BigDecimal clerkLimitOf(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return history(c, sheet).clerkLimitOf(PersonController.gradeOn(c, personId, date), date);
    }

    /** The clerk limit in force on the sheet's today, or null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        return history(c, sheet).clerkLimit(SheetController.today(c, sheet));
    }

    /**
     * Refuses a parent the sheet may not name: itself, a sheet never loaded, or a sheet that has this
     * sheet among its ancestors (naming it would make a loop).
     */
    private static void refuseParent(Connection c, String sheet, String parent) throws SQLException {
        if (parent.equals(sheet)) {
            throw new BadRequestResponse("A sheet cannot be its own parent");
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ?")) {
            ps.setString(1, parent);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("The parent must be a sheet that has been loaded");
                }
            }
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String at = parent; at != null && seen.add(at); at = RateController.parentOf(c, at)) {
            if (at.equals(sheet)) {
                throw new BadRequestResponse("The parent cannot be a sheet that has this sheet as an ancestor");
            }
        }
    }

    private static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("Load the sheet first");
                }
            }
        }
    }

    private static Map<String, Object> role(String user, String role) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("user", user);
        m.put("role", role);
        return m;
    }

    private static String sheet(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty() || text(ctx.header("X-User")).isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return sheet;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
