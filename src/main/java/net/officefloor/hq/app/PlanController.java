package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount (a number 0.00 or more with up to two decimals), a start date, every N
 * days (a whole number, at least 1) and an end date on or after the start; listed in the order added
 * (PLAN_ADDED). Generating makes, for every plan of the sheet in the order added, a DRAFT claim with
 * the plan's amount and an empty note for each plan date (the start, then every N days) up to the end
 * and the sheet's today that has none yet, dated that day, by the claim form's rules: a date the
 * form refuses is skipped and tried again on the next generate. A plan shows how many claims it has
 * made so far. A plan may instead run monthly on a day of the month (1 to 31): its plan dates are
 * that day in every month from the start's month, a day beyond the month's length falling on its
 * last day, the dates before the start left out (PLAN_ADDED then ends day=&lt;day&gt; end=&lt;date&gt;
 * instead of every=). A plan can be paused and resumed (PLAN_PAUSED / PLAN_RESUMED name= start=), on
 * the sheet's today; pausing a paused plan or resuming a running one is refused. A plan date on or
 * after the day it was paused and before the day it was resumed is skipped, not postponed. A plan's
 * amount can be changed (PLAN_CHANGED name= start= amount=), on the sheet's today, by the same rule
 * as the amount it was added with: the new amount applies to the claims generated from then on,
 * and the claims it already generated that are still DRAFT are edited to it as the claim editor
 * would (CLAIM_EDITED; one the editor refuses keeps its amount); those in any other status keep theirs. A plan lists its changes, oldest first. A plan may name one
 * of the sheet's descendants (PLAN_ADDED then ends sheet=&lt;id&gt;; any other sheet is refused): its
 * claims are then made on that sheet for the person of the same name there (none when there is no
 * such person), by that sheet's rules and written in its audit, and still counted by the plan.
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d{1,15}(\\.\\d{1,2})?");
    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private PlanController() {
    }

    record PlanInput(String amount, String start, String every, String day, String end, String sheet) {
    }

    /**
     * A plan as the client sees it: dates yyyy-mm-dd, every its N days or day its day of the month
     * (the other null), generated the claims it has made so far.
     */
    record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated, boolean paused, List<Pause> pauses, List<Change> changes, String sheet) {

        /** Whether the plan date falls in one of its pauses. */
        boolean skips(LocalDate d) {
            String t = d.toString();
            for (Pause p : pauses) {
                if (t.compareTo(p.from()) >= 0 && (p.until() == null || t.compareTo(p.until()) < 0)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** A pause: from the day it was paused to the day it was resumed (null while still paused). */
    record Pause(String from, String until) {
    }

    /** A change of the plan's amount: the sheet's today it was made on, and the new amount. */
    record Change(String on, String amount) {
    }

    record AmountInput(String amount) {
    }

    /** POST /api/sheets/{id}/plans/{planId}/amount {amount} -> plan. */
    public static void changeAmount(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        AmountInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(AmountInput.class);
        String amountText = in == null || in.amount() == null ? "" : in.amount().trim();
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("amount must be a number 0.00 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Plan plan = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst()
                        .orElseThrow(() -> new NotFoundResponse("no such plan"));
                String name = personName(c, sheet, plan.personId());
                boolean auto = c.getAutoCommit();
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO plan_change (plan_id, sheet_id, changed_on, amount) VALUES (?, ?, ?, ?)")) {
                        ps.setLong(1, planId);
                        ps.setString(2, sheet);
                        ps.setDate(3, Date.valueOf(today));
                        ps.setBigDecimal(4, amount);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE plan SET amount = ? WHERE id = ? AND sheet_id = ?")) {
                        ps.setBigDecimal(1, amount);
                        ps.setLong(2, planId);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(auto);
                }
                Audit.record("PLAN_CHANGED sheet=" + sheet + " by=" + user + " name=" + name + " start="
                        + plan.start() + " amount=" + amount.toPlainString());
                editDrafts(c, user, planId, amount);
            }
            ctx.json(plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst().orElseThrow());
        }
    }

    /**
     * Edits each claim the plan generated that is still DRAFT, in the order made, to the new amount as
     * the claim editor would (CLAIM_EDITED, on the claim's own sheet); a claim already at that amount
     * is left as it is, and one the editor refuses now keeps its amount.
     */
    private static void editDrafts(Connection c, String user, long planId, BigDecimal amount) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pc.claim_id FROM plan_claim pc JOIN claim cl ON cl.id = pc.claim_id"
                        + " WHERE pc.plan_id = ? AND cl.status = 'DRAFT' ORDER BY pc.plan_date, pc.claim_id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        for (long id : ids) {
            String claimSheet;
            try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id FROM claim WHERE id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        continue;
                    }
                    claimSheet = rs.getString(1);
                }
            }
            ClaimController.Claim was = ClaimController.find(c, claimSheet, id);
            if (!"DRAFT".equals(was.status()) || new BigDecimal(was.amount()).compareTo(amount) == 0) {
                continue;
            }
            try {
                ClaimController.edit(c, user, claimSheet, id, new ClaimController.Valid(amount,
                        LocalDate.parse(was.date()), was.note(), was.corrects(), was.ref(),
                        was.tags() == null ? List.of() : was.tags()));
            } catch (HttpResponseException refused) {
                // the claim editor refuses this draft now: it keeps its amount
            }
        }
    }

    /** POST /api/sheets/{id}/plans/{planId}/pause -> plan. */
    public static void pause(Context ctx) throws SQLException {
        setPaused(ctx, true);
    }

    /** POST /api/sheets/{id}/plans/{planId}/resume -> plan. */
    public static void resume(Context ctx) throws SQLException {
        setPaused(ctx, false);
    }

    private static void setPaused(Context ctx, boolean pause) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Plan plan = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst()
                        .orElseThrow(() -> new NotFoundResponse("no such plan"));
                if (plan.paused() == pause) {
                    throw new ConflictResponse(pause ? "the plan is already paused" : "the plan is not paused");
                }
                String name = personName(c, sheet, plan.personId());
                if (pause) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO plan_pause (plan_id, sheet_id, paused_on) VALUES (?, ?, ?)")) {
                        ps.setLong(1, planId);
                        ps.setString(2, sheet);
                        ps.setDate(3, Date.valueOf(today));
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE plan_pause SET resumed_on = ? WHERE plan_id = ? AND resumed_on IS NULL")) {
                        ps.setDate(1, Date.valueOf(today));
                        ps.setLong(2, planId);
                        ps.executeUpdate();
                    }
                }
                Audit.record((pause ? "PLAN_PAUSED" : "PLAN_RESUMED") + " sheet=" + sheet + " by=" + user
                        + " name=" + name + " start=" + plan.start());
            }
            ctx.json(plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst().orElseThrow());
        }
    }

    /** GET /api/sheets/{id}/plans -> [plan] in the order added. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(plans(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people/{personId}/plans {amount, start, every | day, end} -> plan. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PlanInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(PlanInput.class);
        String amountText = in == null || in.amount() == null ? "" : in.amount().trim();
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("amount must be a number 0.00 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        LocalDate start = SheetController.parseDate(in == null ? null : in.start());
        if (start == null) {
            throw new BadRequestResponse("start must be a date yyyy-mm-dd");
        }
        String everyText = in == null || in.every() == null ? "" : in.every().trim();
        String dayText = in == null || in.day() == null ? "" : in.day().trim();
        Integer every = null;
        Integer day = null;
        if (!dayText.isEmpty()) {
            if (!everyText.isEmpty()) {
                throw new BadRequestResponse("a plan runs either every N days or on a day of the month, not both");
            }
            if (!EVERY.matcher(dayText).matches() || Integer.parseInt(dayText) < 1 || Integer.parseInt(dayText) > 31) {
                throw new BadRequestResponse("day must be a day of the month, 1 to 31");
            }
            day = Integer.parseInt(dayText);
        } else {
            if (!EVERY.matcher(everyText).matches() || Integer.parseInt(everyText) < 1) {
                throw new BadRequestResponse("every must be a whole number of days, at least 1");
            }
            every = Integer.parseInt(everyText);
        }
        LocalDate end = SheetController.parseDate(in == null ? null : in.end());
        if (end == null) {
            throw new BadRequestResponse("end must be a date yyyy-mm-dd");
        }
        if (end.isBefore(start)) {
            throw new BadRequestResponse("the end cannot be before the start");
        }
        String target = in == null || in.sheet() == null ? "" : in.sheet().trim();
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            long id;
            synchronized (Audit.class) {
                String name = personName(c, sheet, personId);
                if (!target.isEmpty() && !ConsolidatedController.descendants(c, sheet).contains(target)) {
                    throw new BadRequestResponse("the plan's sheet must be one of this sheet's descendants");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, day_of_month, end_date, target_sheet)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setBigDecimal(3, amount);
                    ps.setDate(4, Date.valueOf(start));
                    ps.setObject(5, every, java.sql.Types.INTEGER);
                    ps.setObject(6, day, java.sql.Types.INTEGER);
                    ps.setDate(7, Date.valueOf(end));
                    ps.setString(8, target.isEmpty() ? null : target);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                Audit.record("PLAN_ADDED sheet=" + sheet + " by=" + user + " name=" + name + " amount="
                        + amount.toPlainString() + " start=" + start + (day != null ? " day=" + day : " every=" + every) + " end=" + end
                        + (target.isEmpty() ? "" : " sheet=" + target));
            }
            ctx.status(201).json(plans(c, sheet).stream().filter(p -> p.id() == id).findFirst().orElseThrow());
        }
    }

    /**
     * POST /api/sheets/{id}/plans/generate -> {made, plans}: the claims made now, and every plan. Like
     * the bulk actions, a viewer (or anyone on an archived sheet) is let through and makes none.
     */
    public static void generate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        int made = 0;
        if (RoleController.isViewer(sheet, user) || SheetController.isArchived(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                ctx.json(Map.of("made", 0, "plans", plans(c, sheet)));
            }
            return;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                for (Plan p : plans(c, sheet)) {
                    // A plan naming a descendant makes its claims there, for the person of the same
                    // name (none when there is no such person), by that sheet's rules and audit.
                    String claimSheet = sheet;
                    long claimPerson = p.personId();
                    if (p.sheet() != null) {
                        claimSheet = p.sheet();
                        Long other = sameName(c, claimSheet, personName(c, sheet, p.personId()));
                        if (other == null || SheetController.isArchived(claimSheet)
                                || RoleController.isViewer(claimSheet, user)) {
                            continue;
                        }
                        claimPerson = other;
                    }
                    LocalDate start = LocalDate.parse(p.start());
                    LocalDate last = LocalDate.parse(p.end());
                    if (today.isBefore(last)) {
                        last = today;
                    }
                    for (LocalDate d : dates(p, start, last)) {
                        if (p.skips(d) || has(c, p.id(), d)) {
                            continue;
                        }
                        long claimId;
                        try {
                            claimId = ClaimController.insert(c, user, claimSheet, claimPerson,
                                    new ClaimController.Valid(new BigDecimal(p.amount()), d, "", null, null));
                        } catch (HttpResponseException refused) {
                            continue; // the claim form refuses this date now: tried again next time
                        }
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO plan_claim (plan_id, plan_date, sheet_id, claim_id) VALUES (?, ?, ?, ?)")) {
                            ps.setLong(1, p.id());
                            ps.setDate(2, Date.valueOf(d));
                            ps.setString(3, sheet);
                            ps.setLong(4, claimId);
                            ps.executeUpdate();
                        }
                        made++;
                    }
                }
            }
            ctx.json(Map.of("made", made, "plans", plans(c, sheet)));
        }
    }

    /** The plan's dates from its start up to last, in order. */
    private static List<LocalDate> dates(Plan p, LocalDate start, LocalDate last) {
        List<LocalDate> out = new ArrayList<>();
        if (p.day() != null) {
            for (YearMonth m = YearMonth.from(start); !m.atDay(1).isAfter(last); m = m.plusMonths(1)) {
                LocalDate d = m.atDay(Math.min(p.day(), m.lengthOfMonth()));
                if (!d.isBefore(start) && !d.isAfter(last)) {
                    out.add(d);
                }
            }
        } else {
            for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(p.every())) {
                out.add(d);
            }
        }
        return out;
    }

    private static boolean has(Connection c, long planId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM plan_claim WHERE plan_id = ? AND plan_date = ?")) {
            ps.setLong(1, planId);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    static List<Plan> plans(Connection c, String sheet) throws SQLException {
        Map<Long, List<Pause>> pauses = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT plan_id, paused_on, resumed_on FROM plan_pause WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date until = rs.getDate(3);
                    pauses.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Pause(
                            rs.getDate(2).toLocalDate().toString(), until == null ? null : until.toLocalDate().toString()));
                }
            }
        }
        Map<Long, List<Change>> changes = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT plan_id, changed_on, amount FROM plan_change WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    changes.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Change(
                            rs.getDate(2).toLocalDate().toString(), rs.getBigDecimal(3).setScale(2).toPlainString()));
                }
            }
        }
        List<Plan> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.day_of_month, p.end_date,"
                        + " (SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = p.id), p.target_sheet"
                        + " FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getObject(5, Integer.class),
                            rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate().toString(), rs.getInt(8),
                            pauses.getOrDefault(rs.getLong(1), List.of()).stream().anyMatch(x -> x.until() == null),
                            pauses.getOrDefault(rs.getLong(1), List.of()),
                            changes.getOrDefault(rs.getLong(1), List.of()), rs.getString(9)));
                }
            }
        }
        return out;
    }

    /** The id of the sheet's person with this name (trimmed, without regard to case); null if none. */
    private static Long sameName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?) ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person");
                }
                return rs.getString(1);
            }
        }
    }

    private static String sheetId(Context ctx) {
        return ctx.pathParam("id").trim();
    }
}
