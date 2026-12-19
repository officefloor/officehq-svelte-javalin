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
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount (up to two decimals, not below zero), a start date, every N days (a
 * whole number, at least 1) and an end date (not before the start). Generating makes, for every plan
 * on the sheet in the order they were added, a DRAFT claim with the plan's amount for every plan date
 * (the start, then every N days) up to the end and the sheet's today that it has made none for yet,
 * dated that day with an empty note, by the claim form's rules: a date the form refuses is skipped,
 * and tried again by the next generate. A plan may instead run monthly on a day of the month (1 to
 * 31): its dates are that day in every month from the start's month (a day beyond the month's length
 * falling on its last day), dates before the start left out. A plan can be paused and resumed: a plan
 * date on or after the sheet's today it was paused on and before the one it was resumed on (or any
 * time on while it stays paused) is skipped, not postponed — generate makes nothing for it and the
 * next dates leave it out. A plan may name one of the sheet's descendants: its claims are then made for
 * the person of the same name on that sheet (none when there is no such person), by that sheet's
 * rules and written in that sheet's audit; the plan still counts what it made.
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final Pattern EVERY = Pattern.compile("\\d+");

    private PlanController() {
    }

    /**
     * A plan as the front end sees it; generated is how many claims it has made so far; nextDates its
     * first five plan dates after the sheet's today and on or before its end, comma and space separated,
     * paused dates left out (none while paused); paused whether it is paused now. pauses are the
     * plan's pause spans, used on the server only; changes its amount changes, oldest first.
     */
    public record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end, int generated,
            String sheet, String nextDates, boolean paused, @com.fasterxml.jackson.annotation.JsonIgnore List<Pause> pauses,
            List<Change> changes) {
    }

    /** A change of a plan's amount: the sheet's today it was made on and the new amount. */
    public record Change(String date, String amount) {
    }

    /** The request body of an amount change. */
    public record AmountBody(String amount) {
    }

    /** A pause span: from the day paused, up to (not including) the day resumed, or open when null. */
    public record Pause(LocalDate pausedOn, LocalDate resumedOn) {
        boolean covers(LocalDate d) {
            return !d.isBefore(pausedOn) && (resumedOn == null || d.isBefore(resumedOn));
        }
    }

    /** The request body of an add. */
    public record PlanBody(String amount, String start, String every, String day, String end, String sheet) {
    }

    /** How a generate went: how many claims it made. */
    public record Generated(int made) {
    }

    /** GET /api/sheets/{id}/plans — the sheet's plans, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(plans(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/plans — add a plan to a person. Refused (400), writing
     * nothing: an amount that is not a number of 0.00 or more with up to two decimals; a start or end
     * that is not a date; an every that is not a whole number of at least 1; an end before the start.
     * Refused (404) for a person not on the sheet. Answers the sheet's plans.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PlanBody body = ctx.bodyAsClass(PlanBody.class);
        if (body == null) {
            throw new BadRequestResponse("fill in the plan");
        }
        String rawAmount = body.amount() == null ? "" : body.amount().trim();
        if (!AMOUNT.matcher(rawAmount).matches()) {
            throw new BadRequestResponse("the amount must be a number of 0.00 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(rawAmount).setScale(2);
        LocalDate start = date(body.start(), "start");
        LocalDate end = date(body.end(), "end");
        String rawEvery = body.every() == null ? "" : body.every().trim();
        String rawDay = body.day() == null ? "" : body.day().trim();
        Integer every = null;
        Integer day = null;
        if (!rawDay.isEmpty()) {
            if (!rawEvery.isEmpty()) {
                throw new BadRequestResponse("a plan runs either every N days or on a day of the month, not both");
            }
            if (!EVERY.matcher(rawDay).matches() || rawDay.length() > 2 || Integer.parseInt(rawDay) < 1
                    || Integer.parseInt(rawDay) > 31) {
                throw new BadRequestResponse("the day must be a whole number from 1 to 31");
            }
            day = Integer.parseInt(rawDay);
        } else {
            if (!EVERY.matcher(rawEvery).matches() || rawEvery.length() > 6 || Integer.parseInt(rawEvery) < 1) {
                throw new BadRequestResponse("every must be a whole number of days, at least 1");
            }
            every = Integer.parseInt(rawEvery);
        }
        if (end.isBefore(start)) {
            throw new BadRequestResponse("a plan cannot end before it starts");
        }
        String target = body.sheet() == null || body.sheet().trim().isEmpty() ? null : body.sheet().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            String name = personName(c, sheet, personId);
            if (target != null && !descendants(c, sheet).contains(target)) {
                throw new BadRequestResponse("the plan's sheet must be one of this sheet's descendants");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date, target_sheet_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, every, java.sql.Types.INTEGER);
                ps.setObject(6, day, java.sql.Types.INTEGER);
                ps.setDate(7, Date.valueOf(end));
                ps.setString(8, target);
                ps.executeUpdate();
            }
            Audit.record("PLAN_ADDED sheet=" + sheet + " by=" + user + " name=" + name
                    + " amount=" + amount.toPlainString() + " start=" + start + (day != null ? " day=" + day : " every=" + every) + " end=" + end
                    + (target != null ? " sheet=" + target : ""));
            ctx.status(201).json(plans(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/plans/generate — make the plans' claims due by the sheet's today (see the
     * class comment). One change: written in one transaction, its audit lines once it commits. A
     * viewer's generate goes through and makes nothing.
     */
    public static void generate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        List<String> lines = new ArrayList<>();
        int made = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            if (SettingsController.isViewer(c, sheet, user)) {
                ctx.json(new Generated(0)); // a viewer's generate goes through and makes nothing
                return;
            }
            List<Plan> plans = plans(c, sheet);
            // the descendants the plans make claims on: each one's rollup lines follow its claims
            java.util.TreeSet<String> targets = new java.util.TreeSet<>();
            for (Plan plan : plans) {
                if (plan.sheet() != null && !plan.sheet().equals(sheet)) {
                    targets.add(plan.sheet());
                }
            }
            made = generate(c, sheet, user, today, plans, new ArrayList<>(targets), lines);
        }
        lines.forEach(Audit::record);
        ctx.json(new Generated(made));
    }

    /** Generates the plans' claims holding the lock of every target sheet (in order of id). */
    private static int generate(Connection c, String sheet, String user, LocalDate today, List<Plan> plans,
            List<String> targets, List<String> lines) throws SQLException {
        if (!targets.isEmpty()) {
            synchronized (Rollup.lock(targets.get(0))) {
                return generate(c, sheet, user, today, plans, targets.subList(1, targets.size()), lines);
            }
        }
        java.util.Map<String, Rollup.Snapshot> before = new java.util.LinkedHashMap<>();
        java.util.Map<String, List<String>> targetLines = new java.util.LinkedHashMap<>();
        int made = 0;
        c.setAutoCommit(false);
        try {
                for (Plan plan : plans) {
                    String on = plan.sheet() == null ? sheet : plan.sheet();
                    Long personId = plan.personId();
                    if (!on.equals(sheet)) {
                        if (!descendants(c, sheet).contains(on)) {
                            continue; // no longer a descendant: nothing to make there
                        }
                        personId = personNamed(c, on, personName(c, sheet, plan.personId()));
                        if (personId == null) {
                            continue; // no one of that name there: nothing made, tried again next time
                        }
                        if (!before.containsKey(on)) {
                            before.put(on, Rollup.snapshot(c, on));
                        }
                    }
                    List<String> out = on.equals(sheet) ? lines : targetLines.computeIfAbsent(on, k -> new ArrayList<>());
                    Set<LocalDate> done = madeDates(c, plan.id());
                    LocalDate last = LocalDate.parse(plan.end());
                    if (today.isBefore(last)) {
                        last = today;
                    }
                    BigDecimal amount = new BigDecimal(plan.amount());
                    for (LocalDate d : planDates(plan, last)) {
                        if (done.contains(d) || skipped(plan, d)) {
                            continue;
                        }
                        long claimId;
                        try {
                            claimId = ClaimController.addDraft(c, on, user, personId, amount, d, out);
                        } catch (HttpResponseException refused) {
                            continue; // the claim form refuses this date: tried again next time
                        }
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO plan_made (sheet_id, plan_id, made_date, claim_id) VALUES (?, ?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setLong(2, plan.id());
                            ps.setDate(3, Date.valueOf(d));
                            ps.setLong(4, claimId);
                            ps.executeUpdate();
                        }
                        made++;
                    }
                }
                for (java.util.Map.Entry<String, Rollup.Snapshot> e : before.entrySet()) {
                    List<String> out = targetLines.computeIfAbsent(e.getKey(), k -> new ArrayList<>());
                    out.addAll(Rollup.lines(e.getKey(), user, e.getValue(), Rollup.snapshot(c, e.getKey())));
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        targetLines.values().forEach(l -> l.forEach(Audit::record));
        return made;
    }

    /** Every sheet below the sheet in the tree of parents (its children, their children and so on);
     *  never the sheet itself, a loop of parents stopping where it comes back round. */
    static Set<String> descendants(Connection c, String sheet) throws SQLException {
        Set<String> out = new java.util.LinkedHashSet<>();
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(List.of(sheet));
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ? ORDER BY id")) {
            while (!queue.isEmpty()) {
                ps.setString(1, queue.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (!child.equals(sheet) && out.add(child)) {
                            queue.add(child);
                        }
                    }
                }
            }
        }
        return out;
    }

    /** The id of the person on the sheet with that name (trimmed, ignoring case), or null. */
    private static Long personNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/pause — pause a plan as of the sheet's today. Refused (409),
     * writing nothing, when it is already paused; (404) for a plan not on the sheet. Answers the
     * sheet's plans.
     */
    public static void pause(Context ctx) throws SQLException {
        pauseOrResume(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/resume — resume a paused plan as of the sheet's today.
     * Refused (409), writing nothing, when it is not paused; (404) for a plan not on the sheet.
     * Answers the sheet's plans.
     */
    public static void resume(Context ctx) throws SQLException {
        pauseOrResume(ctx, false);
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/amount — change a plan's amount as of the sheet's today:
     * the claims generated from then on take the new amount, and those already generated that are
     * still DRAFT are edited to it as the claim form would (CLAIM_EDITED each, after PLAN_CHANGED, in
     * the order they were made); claims in any other status, or that the form would refuse, keep theirs.
     * Refused (400), writing nothing, for an amount that is not a number of 0.00 or more with up to
     * two decimals; (404) for a plan not on the sheet. Answers the sheet's plans.
     */
    public static void changeAmount(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        AmountBody body = ctx.bodyAsClass(AmountBody.class);
        String raw = body == null || body.amount() == null ? "" : body.amount().trim();
        if (!AMOUNT.matcher(raw).matches()) {
            throw new BadRequestResponse("the amount must be a number of 0.00 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(raw).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            Plan plan = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst()
                    .orElseThrow(() -> new NotFoundResponse("no such plan"));
            LocalDate today = SheetController.today(c, sheet);
            String name = personName(c, sheet, plan.personId());
            List<String> edited = new ArrayList<>();
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("UPDATE plan SET amount = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setBigDecimal(1, amount);
                    ps.setLong(2, planId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan_change (sheet_id, plan_id, changed_on, amount) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, planId);
                    ps.setDate(3, Date.valueOf(today));
                    ps.setBigDecimal(4, amount);
                    ps.executeUpdate();
                }
                List<Long> made = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT claim_id FROM plan_made WHERE plan_id = ? AND claim_id IS NOT NULL ORDER BY claim_id")) {
                    ps.setLong(1, planId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            made.add(rs.getLong(1));
                        }
                    }
                }
                for (long claimId : made) {
                    ClaimController.editDraftAmount(c, user, claimId, amount, edited);
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            Audit.record("PLAN_CHANGED sheet=" + sheet + " by=" + user + " name=" + name + " start=" + plan.start()
                    + " amount=" + amount.toPlainString());
            edited.forEach(Audit::record);
            ctx.json(plans(c, sheet));
        }
    }

    private static void pauseOrResume(Context ctx, boolean pause) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            Plan plan = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst()
                    .orElseThrow(() -> new NotFoundResponse("no such plan"));
            LocalDate today = SheetController.today(c, sheet);
            if (pause) {
                if (plan.paused()) {
                    throw new ConflictResponse("this plan is already paused");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan_pause (sheet_id, plan_id, paused_on) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, planId);
                    ps.setDate(3, Date.valueOf(today));
                    ps.executeUpdate();
                }
            } else {
                if (!plan.paused()) {
                    throw new ConflictResponse("this plan is not paused");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE plan_pause SET resumed_on = ? WHERE plan_id = ? AND resumed_on IS NULL")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setLong(2, planId);
                    ps.executeUpdate();
                }
            }
            String name = personName(c, sheet, plan.personId());
            Audit.record((pause ? "PLAN_PAUSED" : "PLAN_RESUMED") + " sheet=" + sheet + " by=" + user + " name=" + name
                    + " start=" + plan.start());
            ctx.json(plans(c, sheet));
        }
    }

    /** Whether a plan date falls in one of the plan's pauses, so is skipped. */
    static boolean skipped(Plan plan, LocalDate d) {
        for (Pause p : plan.pauses()) {
            if (p.covers(d)) {
                return true;
            }
        }
        return false;
    }

    /** A plan's dates from its start up to and including last, in order. */
    static List<LocalDate> planDates(Plan plan, LocalDate last) {
        List<LocalDate> out = new ArrayList<>();
        LocalDate start = LocalDate.parse(plan.start());
        if (plan.day() == null) {
            for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(plan.every())) {
                out.add(d);
            }
            return out;
        }
        for (YearMonth m = YearMonth.from(start); !m.atDay(1).isAfter(last); m = m.plusMonths(1)) {
            LocalDate d = m.atDay(Math.min(plan.day(), m.lengthOfMonth()));
            if (!d.isBefore(start) && !d.isAfter(last)) {
                out.add(d);
            }
        }
        return out;
    }

    /** A plan's first five dates after today and on or before its end, paused dates left out (none
     *  while it is paused), comma and space separated. */
    static String nextDates(Plan plan, LocalDate today) {
        LocalDate end = LocalDate.parse(plan.end());
        if (!end.isAfter(today) || plan.paused()) {
            return "";
        }
        List<String> next = new ArrayList<>();
        LocalDate start = LocalDate.parse(plan.start());
        if (plan.day() == null) {
            LocalDate d = start;
            if (!d.isAfter(today)) {
                long steps = java.time.temporal.ChronoUnit.DAYS.between(start, today) / plan.every() + 1;
                d = start.plusDays(steps * plan.every());
            }
            for (; next.size() < 5 && !d.isAfter(end); d = d.plusDays(plan.every())) {
                if (!skipped(plan, d)) {
                    next.add(d.toString());
                }
            }
        } else {
            YearMonth m = YearMonth.from(start.isAfter(today) ? start : today);
            for (; next.size() < 5 && !m.atDay(1).isAfter(end); m = m.plusMonths(1)) {
                LocalDate d = m.atDay(Math.min(plan.day(), m.lengthOfMonth()));
                if (d.isAfter(today) && !d.isBefore(start) && !d.isAfter(end) && !skipped(plan, d)) {
                    next.add(d.toString());
                }
            }
        }
        return String.join(", ", next);
    }

    /** Moves a person's plans to another person (a merge). */
    static void movePlans(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE plan SET person_id = ? WHERE sheet_id = ? AND person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setLong(3, fromId);
            ps.executeUpdate();
        }
    }

    /** Removes a person's plans from the sheet. */
    static void removePlans(Connection c, String sheet, long personId) throws SQLException {
        for (String sql : List.of(
                "DELETE FROM plan_made WHERE sheet_id = ? AND plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan_pause WHERE sheet_id = ? AND plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan_change WHERE sheet_id = ? AND plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan WHERE sheet_id = ? AND person_id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.executeUpdate();
            }
        }
    }

    private static Set<LocalDate> madeDates(Connection c, long planId) throws SQLException {
        Set<LocalDate> out = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT made_date FROM plan_made WHERE plan_id = ?")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return out;
    }

    static List<Plan> plans(Connection c, String sheet) throws SQLException {
        List<Plan> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.month_day, p.end_date, "
                        + "(SELECT COUNT(*) FROM plan_made m WHERE m.plan_id = p.id), p.target_sheet_id "
                        + "FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getObject(5, Integer.class),
                            rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate().toString(), rs.getInt(8), rs.getString(9), "", false, new ArrayList<>(),
                            List.of()));
                }
            }
        }
        if (out.isEmpty()) {
            return out;
        }
        java.util.Map<Long, List<Pause>> pauses = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT plan_id, paused_on, resumed_on FROM plan_pause WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date resumed = rs.getDate(3);
                    pauses.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Pause(rs.getDate(2).toLocalDate(), resumed == null ? null : resumed.toLocalDate()));
                }
            }
        }
        java.util.Map<Long, List<Change>> changes = new java.util.HashMap<>();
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
        LocalDate today = SheetController.today(c, sheet);
        List<Plan> shown = new ArrayList<>();
        for (Plan p : out) {
            List<Pause> ps = pauses.getOrDefault(p.id(), List.of());
            boolean paused = ps.stream().anyMatch(x -> x.resumedOn() == null);
            Plan withPauses = new Plan(p.id(), p.personId(), p.amount(), p.start(), p.every(), p.day(), p.end(),
                    p.generated(), p.sheet(), "", paused, ps, List.of());
            shown.add(new Plan(p.id(), p.personId(), p.amount(), p.start(), p.every(), p.day(), p.end(), p.generated(), p.sheet(),
                    nextDates(withPauses, today), paused, ps, changes.getOrDefault(p.id(), List.of())));
        }
        return shown;
    }

    private static LocalDate date(String raw, String what) {
        String s = raw == null ? "" : raw.trim();
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the " + what + " must be a date (YYYY-MM-DD)");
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
}
