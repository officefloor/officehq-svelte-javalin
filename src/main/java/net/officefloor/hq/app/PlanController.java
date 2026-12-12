package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount, a start date, every N days (a whole number, at least 1) or monthly
 * on a day of the month (1 to 31), and an end date. A monthly plan's dates are that day in every
 * month from the start's month, a day beyond the month's length falling on its last day, dates
 * before the start left out. Generating makes, for every plan on the sheet in the order they were added, a DRAFT claim
 * with the plan's amount for every plan date (the start, then every N days) up to the end and the
 * sheet's today that has none yet, dated that day with an empty note, by every rule of the claim
 * form. A date the claim form refuses is skipped, and tried again by the next generate. A plan can
 * be paused and resumed: a plan date on or after the day it was paused and before the day it was
 * resumed is skipped (not postponed) — generate makes nothing for it and it is left out of the next
 * dates. A plan's amount can be changed: the claims generated from then on have the new amount, those
 * already generated keep theirs; each change is kept as the sheet's today then and the new amount.
 * A plan may name one of the sheet's descendants: its claims are then generated, up to this sheet's
 * today, for the person of the same name on that sheet (none when there is no such person), by that
 * sheet's rules and written in that sheet's audit; the plan still counts what it made.
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");
    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private PlanController() {
    }

    public record PlanInput(String amount, String start, String every, String day, String end, String sheet) {
    }

    /**
     * A plan as sent to the screen; {@code every} is null for a monthly plan, {@code day} null for
     * one every N days; {@code generated} is how many claims it has made so far; {@code next} is its
     * first five dates after the sheet's today and on or before its end, in order.
     */
    public record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated, List<String> next, boolean paused, List<Pause> pauses, List<Change> changes,
            String sheet) {

        /** This plan with {@code next} worked out for the sheet's {@code today}. */
        Plan withNext(LocalDate today) {
            List<String> out = new ArrayList<>();
            if (!paused) {
                for (LocalDate d : dates(LocalDate.parse(end))) {
                    if (out.size() >= 5) {
                        break;
                    }
                    if (d.isAfter(today)) {
                        out.add(d.toString());
                    }
                }
            }
            return new Plan(id, personId, amount, start, every, day, end, generated, List.copyOf(out), paused, pauses,
                    changes, sheet);
        }

        /** Whether {@code d} falls in one of the plan's pauses, and so is skipped. */
        boolean skipped(LocalDate d) {
            for (Pause p : pauses) {
                if (!d.isBefore(LocalDate.parse(p.from())) && (p.to() == null || d.isBefore(LocalDate.parse(p.to())))) {
                    return true;
                }
            }
            return false;
        }

        /** The plan's dates from its start up to {@code last}, in order, leaving out paused ones. */
        List<LocalDate> dates(LocalDate last) {
            List<LocalDate> out = new ArrayList<>();
            for (LocalDate d : allDates(last)) {
                if (!skipped(d)) {
                    out.add(d);
                }
            }
            return out;
        }

        /** The plan's dates from its start up to {@code last}, in order. */
        private List<LocalDate> allDates(LocalDate last) {
            List<LocalDate> out = new ArrayList<>();
            LocalDate first = LocalDate.parse(start);
            if (day == null) {
                for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(every)) {
                    out.add(d);
                }
                return out;
            }
            for (YearMonth m = YearMonth.from(first); !m.atDay(1).isAfter(last); m = m.plusMonths(1)) {
                LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
                if (!d.isBefore(first) && !d.isAfter(last)) {
                    out.add(d);
                }
            }
            return out;
        }
    }

    /** A pause of a plan: from the day it was paused to the day it was resumed (null while paused). */
    public record Pause(String from, String to) {
    }

    /** A change of a plan's amount: on {@code date} (the sheet's today then) it became {@code amount}. */
    public record Change(String date, String amount) {
    }

    /** The body of a change of a plan's amount. */
    public record AmountInput(String amount) {
    }

    /** How many claims a generate made, and the claims themselves in the order made. */
    public record Generated(int made, List<ClaimController.Claim> claims, List<Plan> plans) {
    }

    /** GET /api/sheets/{id}/plans — the sheet's plans, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(plans(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/plans — adds a plan for the person; refused (400) when
     * the amount is not one of 0 or more with up to two decimals, the interval not a whole number of
     * at least 1, a date not yyyy-mm-dd, or the end before the start.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        PlanInput body = ctx.bodyAsClass(PlanInput.class);
        String amount = body == null || body.amount() == null ? "" : body.amount().trim();
        String every = body == null || body.every() == null ? "" : body.every().trim();
        String dayRaw = body == null || body.day() == null ? "" : body.day().trim();
        String target = body == null || body.sheet() == null ? "" : body.sheet().trim();
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("The amount must be a number of 0 or more with up to two decimals");
        }
        if (!every.isEmpty() && !dayRaw.isEmpty()) {
            throw new BadRequestResponse("Give either every N days or a day of the month, not both");
        }
        Integer days = null;
        Integer day = null;
        if (!dayRaw.isEmpty()) {
            if (!EVERY.matcher(dayRaw).matches() || Integer.parseInt(dayRaw) < 1 || Integer.parseInt(dayRaw) > 31) {
                throw new BadRequestResponse("The day of the month must be a whole number from 1 to 31");
            }
            day = Integer.parseInt(dayRaw);
        } else {
            if (!EVERY.matcher(every).matches() || Integer.parseInt(every) < 1) {
                throw new BadRequestResponse("Every must be a whole number of days, at least 1");
            }
            days = Integer.parseInt(every);
        }
        BigDecimal value = new BigDecimal(amount).setScale(2);
        Integer everyDays = days;
        Integer monthDay = day;
        Plan added = Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when there is no sheet; locks it
            LocalDate start = date(body.start(), SheetController.today(c, sheet));
            LocalDate end = date(body.end(), SheetController.today(c, sheet));
            if (end.isBefore(start)) {
                throw new BadRequestResponse("The end must not be before the start");
            }
            String name = personName(c, sheet, personId);
            if (!target.isEmpty() && !SheetController.descendants(c, sheet).contains(target)) {
                throw new BadRequestResponse("The plan's sheet must be one of this sheet's descendants");
            }
            String targetSheet = target.isEmpty() ? null : target;
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date, target_sheet) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, value);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, everyDays, Types.INTEGER);
                ps.setObject(6, monthDay, Types.INTEGER);
                ps.setDate(7, Date.valueOf(end));
                ps.setString(8, targetSheet);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Plan plan = new Plan(id, personId, ClaimController.money(value), start.toString(), everyDays, monthDay,
                    end.toString(), 0, List.of(), false, List.of(), List.of(), targetSheet).withNext(SheetController.today(c, sheet));
            String recurs = monthDay != null ? "day=" + monthDay : "every=" + everyDays;
            List<String> fields = new ArrayList<>(List.of("name=" + name, "amount=" + plan.amount(),
                    "start=" + plan.start(), recurs, "end=" + plan.end()));
            if (targetSheet != null) {
                fields.add("sheet=" + targetSheet);
            }
            Audit.change("PLAN_ADDED", sheet, by, fields.toArray(String[]::new));
            return plan;
        });
        ctx.status(201).json(added);
    }

    /** POST /api/sheets/{id}/plans/generate — makes the plans' due claims; answers how many. */
    public static void generate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        if (RoleController.viewer(ctx)) {
            // a viewer's generate, like a viewer's bulk change, goes through with nothing made
            try (Connection c = Database.dataSource().getConnection()) {
                ctx.status(201).json(new Generated(0, List.of(), plans(c, sheet)));
            }
            return;
        }
        // Records are written only once the whole generate has been stored.
        Generated generated = Audit.held(() -> Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when there is no sheet; locks it for the whole generate
            LocalDate today = SheetController.today(c, sheet);
            List<ClaimController.Claim> made = new ArrayList<>(); // this sheet's claims made
            int count = 0;
            for (Plan plan : plans(c, sheet)) {
                String on = plan.sheet() == null ? sheet : plan.sheet();
                Long personId = plan.sheet() == null ? Long.valueOf(plan.personId())
                        : namesake(c, sheet, plan.personId(), plan.sheet());
                if (personId == null) {
                    continue; // no person of that name on the plan's sheet: nothing to make
                }
                LocalDate last = LocalDate.parse(plan.end());
                if (today.isBefore(last)) {
                    last = today;
                }
                for (LocalDate d : plan.dates(last)) {
                    if (hasClaim(c, plan.id(), d)) {
                        continue;
                    }
                    ClaimController.Claim claim = attempt(c, on, by, plan, personId, d);
                    if (claim != null) {
                        count++;
                        if (on.equals(sheet)) {
                            made.add(claim);
                        }
                    }
                }
            }
            return new Generated(count, made, plans(c, sheet));
        }));
        ctx.status(201).json(generated);
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/pause — pauses the plan from the sheet's today; refused
     * (400) when it is already paused.
     */
    public static void pause(Context ctx) throws SQLException {
        setPaused(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/resume — resumes the plan from the sheet's today; refused
     * (400) when it is not paused.
     */
    public static void resume(Context ctx) throws SQLException {
        setPaused(ctx, false);
    }

    private static void setPaused(Context ctx, boolean on) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        String by = SessionController.user(ctx);
        Plan plan = Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when there is no sheet; locks it
            LocalDate today = SheetController.today(c, sheet);
            Plan found = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst()
                    .orElseThrow(() -> new NotFoundResponse("No such plan"));
            if (found.paused() == on) {
                throw new BadRequestResponse(on ? "The plan is already paused" : "The plan is not paused");
            }
            if (on) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan_pause (plan_id, paused_on) VALUES (?, ?)")) {
                    ps.setLong(1, planId);
                    ps.setDate(2, Date.valueOf(today));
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
            String name = personName(c, sheet, found.personId());
            Audit.change(on ? "PLAN_PAUSED" : "PLAN_RESUMED", sheet, by, "name=" + name, "start=" + found.start());
            return plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst().orElseThrow();
        });
        ctx.json(plan);
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/amount — changes the plan's amount from the sheet's today:
     * the claims generated from then on have the new amount, and those already generated that are
     * still DRAFT take it too, each as the claim editor would save it (writing {@code CLAIM_EDITED});
     * a draft the editor would refuse keeps its amount, as do claims in any other status. Refused
     * (400) when the amount is not one of 0 or more with up to two decimals.
     */
    public static void changeAmount(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        String by = SessionController.user(ctx);
        AmountInput body = ctx.bodyAsClass(AmountInput.class);
        String amount = body == null || body.amount() == null ? "" : body.amount().trim();
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("The amount must be a number of 0 or more with up to two decimals");
        }
        BigDecimal value = new BigDecimal(amount).setScale(2);
        // Records are written only once the whole change has been stored.
        AmountChanged changed = Audit.held(() -> Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when there is no sheet; locks it
            LocalDate today = SheetController.today(c, sheet);
            Plan found = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst()
                    .orElseThrow(() -> new NotFoundResponse("No such plan"));
            String name = personName(c, sheet, found.personId());
            try (PreparedStatement ps = c.prepareStatement("UPDATE plan SET amount = ? WHERE id = ?")) {
                ps.setBigDecimal(1, value);
                ps.setLong(2, planId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan_change (plan_id, changed_on, amount) VALUES (?, ?, ?)")) {
                ps.setLong(1, planId);
                ps.setDate(2, Date.valueOf(today));
                ps.setBigDecimal(3, value);
                ps.executeUpdate();
            }
            Audit.change("PLAN_CHANGED", sheet, by, "name=" + name, "start=" + found.start(),
                    "amount=" + ClaimController.money(value));
            String on = found.sheet() == null ? sheet : found.sheet();
            List<ClaimController.Claim> edited = new ArrayList<>(); // this sheet's drafts edited
            for (long claimId : drafts(c, planId)) {
                ClaimController.Claim claim = reprice(c, on, by, claimId, ClaimController.money(value));
                if (claim != null && on.equals(sheet)) {
                    edited.add(ClaimController.withLog(c, sheet, claim));
                }
            }
            Plan plan = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst().orElseThrow();
            return new AmountChanged(plan, edited);
        }));
        ctx.json(changed);
    }

    /** The answer to a change of a plan's amount: the plan, and this sheet's drafts it edited. */
    public record AmountChanged(Plan plan, List<ClaimController.Claim> claims) {
    }

    /** The plan's generated claims that are still DRAFT, oldest date first. */
    private static List<Long> drafts(Connection c, long planId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pc.claim_id FROM plan_claim pc JOIN claim cl ON cl.id = pc.claim_id"
                        + " WHERE pc.plan_id = ? AND cl.status = 'DRAFT' ORDER BY pc.claim_date, pc.claim_id")) {
            ps.setLong(1, planId);
            List<Long> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
            return out;
        }
    }

    /** Sets a draft's amount by the claim editor's rules; null (and nothing kept) when refused. */
    private static ClaimController.Claim reprice(Connection c, String sheet, String by, long claimId, String amount)
            throws SQLException {
        Savepoint sp = c.setSavepoint();
        try {
            ClaimController.Claim claim = Audit.held(() -> ClaimController.editAmount(c, sheet, by, claimId, amount));
            c.releaseSavepoint(sp);
            return claim;
        } catch (HttpResponseException refused) {
            c.rollback(sp);
            return null;
        }
    }

    /** Adds the plan's claim for {@code d} by the claim form's rules; null (and nothing kept) when refused. */
    private static ClaimController.Claim attempt(Connection c, String sheet, String by, Plan plan, long personId,
            LocalDate d) throws SQLException {
        Savepoint sp = c.setSavepoint();
        try {
            ClaimController.Claim claim = Audit.held(() -> {
                ClaimController.Claim added = ClaimController.insert(c, sheet, by, personId,
                        new ClaimController.ClaimInput(plan.amount(), d.toString(), "", "", ""));
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan_claim (plan_id, claim_date, claim_id) VALUES (?, ?, ?)")) {
                    ps.setLong(1, plan.id());
                    ps.setDate(2, Date.valueOf(d));
                    ps.setLong(3, added.id());
                    ps.executeUpdate();
                }
                return added;
            });
            c.releaseSavepoint(sp);
            return claim;
        } catch (HttpResponseException refused) {
            c.rollback(sp);
            return null;
        }
    }

    private static boolean hasClaim(Connection c, long planId, LocalDate d) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM plan_claim WHERE plan_id = ? AND claim_date = ?")) {
            ps.setLong(1, planId);
            ps.setDate(2, Date.valueOf(d));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static List<Plan> plans(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.month_day, p.end_date,"
                        + " (SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = p.id), p.target_sheet"
                        + " FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            List<Plan> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)),
                            rs.getDate(4).toLocalDate().toString(), rs.getObject(5, Integer.class),
                            rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate().toString(), rs.getInt(8), List.of(), false, List.of(), List.of(),
                            rs.getString(9)));
                }
            }
            if (out.isEmpty()) {
                return out;
            }
            Map<Long, List<Pause>> pauses = new HashMap<>();
            try (PreparedStatement pp = c.prepareStatement(
                    "SELECT pp.plan_id, pp.paused_on, pp.resumed_on FROM plan_pause pp JOIN plan p ON p.id = pp.plan_id"
                            + " WHERE p.sheet_id = ? ORDER BY pp.id")) {
                pp.setString(1, sheet);
                try (ResultSet rs = pp.executeQuery()) {
                    while (rs.next()) {
                        Date to = rs.getDate(3);
                        pauses.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                                .add(new Pause(rs.getDate(2).toLocalDate().toString(), to == null ? null : to.toLocalDate().toString()));
                    }
                }
            }
            Map<Long, List<Change>> changes = new HashMap<>();
            try (PreparedStatement pc = c.prepareStatement(
                    "SELECT ch.plan_id, ch.changed_on, ch.amount FROM plan_change ch JOIN plan p ON p.id = ch.plan_id"
                            + " WHERE p.sheet_id = ? ORDER BY ch.id")) {
                pc.setString(1, sheet);
                try (ResultSet rs = pc.executeQuery()) {
                    while (rs.next()) {
                        changes.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Change(
                                rs.getDate(2).toLocalDate().toString(), ClaimController.money(rs.getBigDecimal(3))));
                    }
                }
            }
            out.replaceAll(p -> {
                List<Pause> list = List.copyOf(pauses.getOrDefault(p.id(), List.of()));
                boolean paused = !list.isEmpty() && list.get(list.size() - 1).to() == null;
                return new Plan(p.id(), p.personId(), p.amount(), p.start(), p.every(), p.day(), p.end(),
                        p.generated(), p.next(), paused, list, List.copyOf(changes.getOrDefault(p.id(), List.of())),
                        p.sheet());
            });
            LocalDate today = SheetController.today(c, sheet);
            out.replaceAll(p -> p.withNext(today));
            return out;
        }
    }

    /** A date as typed: yyyy-mm-dd, or blank for {@code blank}; refused (400) otherwise. */
    private static LocalDate date(String raw, LocalDate blank) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return blank;
        }
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A date must be yyyy-mm-dd");
        }
    }

    /** The live person on {@code target} named as the sheet's person {@code personId}; null when none. */
    private static Long namesake(Connection c, String sheet, long personId, String target) throws SQLException {
        String name;
        try {
            name = personName(c, sheet, personId);
        } catch (NotFoundResponse gone) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name = ? AND merged_into IS NULL AND transferred_to IS NULL ORDER BY id")) {
            ps.setString(1, target);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM person WHERE id = ? AND sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }
}
