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
import java.util.List;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount, a start date, every N days (a whole number, at least 1) or monthly
 * on a day of the month (1 to 31), and an end date. A monthly plan's dates are that day in every
 * month from the start's month, a day beyond the month's length falling on its last day, dates
 * before the start left out. Generating makes, for every plan on the sheet in the order they were added, a DRAFT claim
 * with the plan's amount for every plan date (the start, then every N days) up to the end and the
 * sheet's today that has none yet, dated that day with an empty note, by every rule of the claim
 * form. A date the claim form refuses is skipped, and tried again by the next generate.
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");
    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private PlanController() {
    }

    public record PlanInput(String amount, String start, String every, String day, String end) {
    }

    /**
     * A plan as sent to the screen; {@code every} is null for a monthly plan, {@code day} null for
     * one every N days; {@code generated} is how many claims it has made so far; {@code next} is its
     * first five dates after the sheet's today and on or before its end, in order.
     */
    public record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated, List<String> next) {

        /** This plan with {@code next} worked out for the sheet's {@code today}. */
        Plan withNext(LocalDate today) {
            List<String> out = new ArrayList<>();
            LocalDate first = LocalDate.parse(start);
            LocalDate last = LocalDate.parse(end);
            if (day == null) {
                LocalDate d = first;
                if (!d.isAfter(today)) {
                    long steps = (today.toEpochDay() - first.toEpochDay()) / every + 1;
                    d = first.plusDays(steps * every);
                }
                for (; !d.isAfter(last) && out.size() < 5; d = d.plusDays(every)) {
                    out.add(d.toString());
                }
            } else {
                for (YearMonth m = YearMonth.from(first.isAfter(today) ? first : today);
                        !m.atDay(1).isAfter(last) && out.size() < 5; m = m.plusMonths(1)) {
                    LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
                    if (!d.isBefore(first) && d.isAfter(today) && !d.isAfter(last)) {
                        out.add(d.toString());
                    }
                }
            }
            return new Plan(id, personId, amount, start, every, day, end, generated, List.copyOf(out));
        }

        /** The plan's dates from its start up to {@code last}, in order. */
        List<LocalDate> dates(LocalDate last) {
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
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, value);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, everyDays, Types.INTEGER);
                ps.setObject(6, monthDay, Types.INTEGER);
                ps.setDate(7, Date.valueOf(end));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Plan plan = new Plan(id, personId, ClaimController.money(value), start.toString(), everyDays, monthDay,
                    end.toString(), 0, List.of()).withNext(SheetController.today(c, sheet));
            String recurs = monthDay != null ? "day=" + monthDay : "every=" + everyDays;
            Audit.change("PLAN_ADDED", sheet, by, "name=" + name, "amount=" + plan.amount(),
                    "start=" + plan.start(), recurs, "end=" + plan.end());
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
            List<ClaimController.Claim> made = new ArrayList<>();
            for (Plan plan : plans(c, sheet)) {
                LocalDate last = LocalDate.parse(plan.end());
                if (today.isBefore(last)) {
                    last = today;
                }
                for (LocalDate d : plan.dates(last)) {
                    if (hasClaim(c, plan.id(), d)) {
                        continue;
                    }
                    ClaimController.Claim claim = attempt(c, sheet, by, plan, d);
                    if (claim != null) {
                        made.add(claim);
                    }
                }
            }
            return new Generated(made.size(), made, plans(c, sheet));
        }));
        ctx.status(201).json(generated);
    }

    /** Adds the plan's claim for {@code d} by the claim form's rules; null (and nothing kept) when refused. */
    private static ClaimController.Claim attempt(Connection c, String sheet, String by, Plan plan, LocalDate d)
            throws SQLException {
        Savepoint sp = c.setSavepoint();
        try {
            ClaimController.Claim claim = Audit.held(() -> {
                ClaimController.Claim added = ClaimController.insert(c, sheet, by, plan.personId(),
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
                        + " (SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = p.id)"
                        + " FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            List<Plan> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)),
                            rs.getDate(4).toLocalDate().toString(), rs.getObject(5, Integer.class),
                            rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate().toString(), rs.getInt(8), List.of()));
                }
            }
            if (out.isEmpty()) {
                return out;
            }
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
