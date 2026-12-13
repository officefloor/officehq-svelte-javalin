package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount from a start date every N days up to an end date, or instead monthly
 * on a day of the month (that day in every month from the start's month, a day beyond the month's
 * length falling on its last day, dates before the start left out). Generating makes,
 * for every plan on the sheet in the order they were added, a DRAFT claim with the plan's amount for
 * every plan date (the start, then every N days) up to the end and the sheet's today that has none
 * yet, dated that day with an empty note, by the claim form's rules: a date the form refuses is
 * skipped and tried again on the next generate. Each plan shows its next dates: the first five plan dates
 * after the sheet's today and on or before the end.
 */
public final class Plans {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private static final Pattern DAY = Pattern.compile("\\d{1,2}");

    private Plans() {
    }

    /** The plan form (a blank start is the sheet's today). */
    public record PlanForm(String amount, String start, String every, String day, String end) {
    }

    /**
     * A plan as the screen shows it, with how many claims it has made so far and its next dates (the first
     * five plan dates after the sheet's today and on or before the end, comma and space separated); one of
     * every and day is null.
     */
    public record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated, String nextDates) {

        /** How many next dates a plan shows. */
        static final int NEXT_DATES = 5;

        /** The first {@link #NEXT_DATES} plan dates after {@code today} and on or before the end. */
        static String nextDates(String start, Integer every, Integer day, String end, LocalDate today) {
            List<String> out = new ArrayList<>();
            LocalDate from = LocalDate.parse(start);
            LocalDate last = LocalDate.parse(end);
            if (day != null) {
                for (LocalDate month = from.withDayOfMonth(1); !month.isAfter(last) && out.size() < NEXT_DATES;
                        month = month.plusMonths(1)) {
                    LocalDate d = month.withDayOfMonth(Math.min(day, month.lengthOfMonth()));
                    if (!d.isBefore(from) && d.isAfter(today) && !d.isAfter(last)) {
                        out.add(d.toString());
                    }
                }
            } else {
                LocalDate d = from;
                if (!today.isBefore(from)) {
                    long steps = java.time.temporal.ChronoUnit.DAYS.between(from, today) / every + 1;
                    d = from.plusDays(steps * every);
                }
                for (; !d.isAfter(last) && out.size() < NEXT_DATES; d = d.plusDays(every)) {
                    out.add(d.toString());
                }
            }
            return String.join(", ", out);
        }

        /** The plan's dates from its start up to and including {@code last}, in order. */
        List<LocalDate> datesUpTo(LocalDate last) {
            List<LocalDate> out = new ArrayList<>();
            LocalDate from = LocalDate.parse(start);
            if (day != null) {
                for (LocalDate month = from.withDayOfMonth(1); !month.isAfter(last); month = month.plusMonths(1)) {
                    LocalDate d = month.withDayOfMonth(Math.min(day, month.lengthOfMonth()));
                    if (!d.isBefore(from) && !d.isAfter(last)) {
                        out.add(d);
                    }
                }
            } else {
                for (LocalDate d = from; !d.isAfter(last); d = d.plusDays(every)) {
                    out.add(d);
                }
            }
            return out;
        }
    }

    public record GenerateResult(int made) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(of(c, sheet));
        }
    }

    /** Add a plan for the person; a bad amount, interval or date, or an end before the start, is refused (400). */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PlanForm form = ctx.bodyAsClass(PlanForm.class);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            String person = personName(c, sheet, personId);
            String amountText = text(form == null ? null : form.amount());
            if (!AMOUNT.matcher(amountText).matches()) {
                throw new BadRequestResponse("An amount is a number with up to two decimals");
            }
            BigDecimal amount = new BigDecimal(amountText).setScale(2);
            if (amount.signum() <= 0) {
                throw new BadRequestResponse("An amount is more than 0.00");
            }
            String everyText = text(form.every());
            String dayText = text(form.day());
            Integer every = null;
            Integer day = null;
            if (!dayText.isEmpty()) {
                if (!everyText.isEmpty()) {
                    throw new BadRequestResponse("A plan runs every N days or on a day of the month, not both");
                }
                if (!DAY.matcher(dayText).matches() || Integer.parseInt(dayText) < 1 || Integer.parseInt(dayText) > 31) {
                    throw new BadRequestResponse("A day of the month is a whole number from 1 to 31");
                }
                day = Integer.parseInt(dayText);
            } else {
                if (!EVERY.matcher(everyText).matches() || Integer.parseInt(everyText) < 1) {
                    throw new BadRequestResponse("Every is a whole number of days, at least 1");
                }
                every = Integer.parseInt(everyText);
            }
            String startText = text(form.start());
            LocalDate start = startText.isEmpty() ? SheetController.today(c, sheet) : date(startText);
            String endText = text(form.end());
            if (endText.isEmpty()) {
                throw new BadRequestResponse("An end date is required");
            }
            LocalDate end = date(endText);
            if (end.isBefore(start)) {
                throw new BadRequestResponse("The end is before the start");
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, end_date, day_of_month) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, every, java.sql.Types.INTEGER);
                ps.setDate(6, Date.valueOf(end));
                ps.setObject(7, day, java.sql.Types.INTEGER);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.change("PLAN_ADDED", sheet, user, "name=" + person, "amount=" + amount.toPlainString(),
                    "start=" + start, day != null ? "day=" + day : "every=" + every, "end=" + end);
            ctx.status(201).json(new Plan(id, personId, amount.toPlainString(), start.toString(), every, day,
                    end.toString(), 0, Plan.nextDates(start.toString(), every, day, end.toString(),
                            SheetController.today(c, sheet))));
        });
    }

    /** Make the plans' due claims (see the class); answers how many were made. */
    public static void generate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            LocalDate today = SheetController.today(c, sheet);
            boolean viewer = SettingsController.isViewer(c, sheet, user);
            int made = 0;
            for (Plan plan : of(c, sheet)) {
                String person = personNameOrNull(c, sheet, plan.personId());
                if (person == null) {
                    continue;
                }
                Set<LocalDate> done = madeDates(c, plan.id());
                LocalDate end = LocalDate.parse(plan.end());
                LocalDate last = end.isBefore(today) ? end : today;
                for (LocalDate d : plan.datesUpTo(last)) {
                    if (done.contains(d)) {
                        continue;
                    }
                    ClaimController.Valid v;
                    try {
                        v = ClaimController.checked(c, sheet, plan.personId(),
                                new ClaimController.ClaimForm(plan.amount(), d.toString(), ""));
                    } catch (HttpResponseException refused) {
                        continue;     // the form refuses this date: tried again next time
                    }
                    if (viewer) {
                        throw new ForbiddenResponse("A viewer may change nothing");
                    }
                    ClaimController.Claim claim = ClaimController.insert(c, sheet, user, plan.personId(), person, v);
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO plan_claim (sheet_id, plan_id, plan_date, claim_id) VALUES (?, ?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, plan.id());
                        ps.setDate(3, Date.valueOf(d));
                        ps.setLong(4, claim.id());
                        ps.executeUpdate();
                    }
                    made++;
                }
            }
            ctx.json(new GenerateResult(made));
        });
    }

    /** The sheet's plans in the order they were added, each with how many claims it has made. */
    static List<Plan> of(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        List<Plan> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.end_date,"
                        + " (SELECT COUNT(*) FROM plan_claim m WHERE m.plan_id = p.id), p.day_of_month"
                        + " FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String start = rs.getDate(4).toLocalDate().toString();
                    Integer every = rs.getObject(5, Integer.class);
                    Integer day = rs.getObject(8, Integer.class);
                    String end = rs.getDate(6).toLocalDate().toString();
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                            start, every, day, end, rs.getInt(7), Plan.nextDates(start, every, day, end, today)));
                }
            }
        }
        return out;
    }

    private static Set<LocalDate> madeDates(Connection c, long planId) throws SQLException {
        Set<LocalDate> out = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT plan_date FROM plan_claim WHERE plan_id = ?")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return out;
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private static LocalDate date(String text) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
    }

    private static String personNameOrNull(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        String name = personNameOrNull(c, sheet, personId);
        if (name == null) {
            throw new NotFoundResponse("No such person on this sheet");
        }
        return name;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
