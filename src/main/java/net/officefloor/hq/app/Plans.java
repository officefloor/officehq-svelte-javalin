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
 *
 * <p>A plan can be paused and resumed (on the sheet's today): a plan date on or after the day it was
 * paused and before the day it was resumed is skipped, not postponed — generate makes nothing for it
 * and the next dates leave it out; a plan paused and not yet resumed shows no next dates.
 *
 * <p>A plan may name one of the sheet's descendants (a sheet that is not one is refused): its claims
 * are then made for the person of the same name on that sheet (none when there is no such person), by
 * that sheet's claim rules and written in that sheet's audit; the plan still counts what it made.
 */
public final class Plans {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private static final Pattern DAY = Pattern.compile("\\d{1,2}");

    private Plans() {
    }

    /** The plan form (a blank start is the sheet's today). */
    public record PlanForm(String amount, String start, String every, String day, String end, String sheet) {
    }

    /**
     * A plan as the screen shows it, with how many claims it has made so far and its next dates (the first
     * five plan dates after the sheet's today and on or before the end, comma and space separated); one of
     * every and day is null. {@code sheet} is the descendant sheet whose person of the same name gets the
     * plan's claims, or null when they are made on the plan's own sheet.
     */
    public record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated, String nextDates, boolean paused, List<String> changes, String sheet) {

        /** How many next dates a plan shows. */
        static final int NEXT_DATES = 5;

        /** The first {@link #NEXT_DATES} plan dates after {@code today} and on or before the end. */
        static String nextDates(String start, Integer every, Integer day, String end, LocalDate today,
                List<Pause> pauses) {
            List<String> out = new ArrayList<>();
            if (Pause.open(pauses)) {
                return "";
            }
            LocalDate from = LocalDate.parse(start);
            LocalDate last = LocalDate.parse(end);
            if (day != null) {
                for (LocalDate month = from.withDayOfMonth(1); !month.isAfter(last) && out.size() < NEXT_DATES;
                        month = month.plusMonths(1)) {
                    LocalDate d = month.withDayOfMonth(Math.min(day, month.lengthOfMonth()));
                    if (!d.isBefore(from) && d.isAfter(today) && !d.isAfter(last) && !Pause.skips(pauses, d)) {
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
                    if (!Pause.skips(pauses, d)) {
                        out.add(d.toString());
                    }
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

    /** A pause of a plan: from the day it was paused up to (not including) the day it was resumed, or open. */
    record Pause(LocalDate pausedOn, LocalDate resumedOn) {

        /** Whether the plan date falls in this pause. */
        boolean skips(LocalDate d) {
            return !d.isBefore(pausedOn) && (resumedOn == null || d.isBefore(resumedOn));
        }

        static boolean skips(List<Pause> pauses, LocalDate d) {
            for (Pause p : pauses) {
                if (p.skips(d)) {
                    return true;
                }
            }
            return false;
        }

        /** Whether the plan is paused now: a pause not yet resumed. */
        static boolean open(List<Pause> pauses) {
            for (Pause p : pauses) {
                if (p.resumedOn() == null) {
                    return true;
                }
            }
            return false;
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
            String targetText = text(form.sheet());
            String target = targetText.isEmpty() ? null : targetText;
            if (target != null && !SheetController.descendantsOf(c, sheet).contains(target)) {
                throw new BadRequestResponse("The plan's sheet must be a descendant of this sheet");
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, end_date, day_of_month, target_sheet_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, every, java.sql.Types.INTEGER);
                ps.setDate(6, Date.valueOf(end));
                ps.setObject(7, day, java.sql.Types.INTEGER);
                ps.setString(8, target);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            List<String> fields = new ArrayList<>(List.of("name=" + person, "amount=" + amount.toPlainString(),
                    "start=" + start, day != null ? "day=" + day : "every=" + every, "end=" + end));
            if (target != null) {
                fields.add("sheet=" + target);
            }
            Audit.change("PLAN_ADDED", sheet, user, fields.toArray(String[]::new));
            ctx.status(201).json(new Plan(id, personId, amount.toPlainString(), start.toString(), every, day,
                    end.toString(), 0, Plan.nextDates(start.toString(), every, day, end.toString(),
                            SheetController.today(c, sheet), List.of()), false, List.of(), target));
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
                // a plan naming a descendant makes its claims there, for the person of the same name
                String claimSheet = sheet;
                long claimPerson = plan.personId();
                if (plan.sheet() != null) {
                    claimSheet = plan.sheet();
                    Long found = personIdByName(c, claimSheet, person);
                    if (found == null) {
                        continue;     // no such person on that sheet: nothing to make
                    }
                    claimPerson = found;
                }
                boolean claimViewer = viewer || (plan.sheet() != null && SettingsController.isViewer(c, claimSheet, user));
                Set<LocalDate> done = madeDates(c, plan.id());
                List<Pause> pauses = pauses(c, plan.id());
                LocalDate end = LocalDate.parse(plan.end());
                LocalDate last = end.isBefore(today) ? end : today;
                for (LocalDate d : plan.datesUpTo(last)) {
                    if (done.contains(d) || Pause.skips(pauses, d)) {
                        continue;
                    }
                    ClaimController.Valid v;
                    try {
                        v = ClaimController.checked(c, claimSheet, claimPerson,
                                new ClaimController.ClaimForm(plan.amount(), d.toString(), ""));
                    } catch (HttpResponseException refused) {
                        continue;     // the form refuses this date: tried again next time
                    }
                    if (claimViewer) {
                        continue;     // a viewer may change nothing: their generate makes no claim
                    }
                    ClaimController.Claim claim = ClaimController.insert(c, claimSheet, user, claimPerson, person, v);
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

    /** Pause the plan from the sheet's today; a plan already paused is refused (400). */
    public static void pause(Context ctx) throws SQLException {
        setPaused(ctx, true);
    }

    /** Resume the plan on the sheet's today; a plan that is not paused is refused (400). */
    public static void resume(Context ctx) throws SQLException {
        setPaused(ctx, false);
    }

    private static void setPaused(Context ctx, boolean pause) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            long personId;
            LocalDate start;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, start_date FROM plan WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, planId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such plan on this sheet");
                    }
                    personId = rs.getLong(1);
                    start = rs.getDate(2).toLocalDate();
                }
            }
            String person = personName(c, sheet, personId);
            boolean paused = Pause.open(pauses(c, planId));
            LocalDate today = SheetController.today(c, sheet);
            if (pause) {
                if (paused) {
                    throw new BadRequestResponse("The plan is already paused");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan_pause (sheet_id, plan_id, paused_on) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, planId);
                    ps.setDate(3, Date.valueOf(today));
                    ps.executeUpdate();
                }
                Audit.change("PLAN_PAUSED", sheet, user, "name=" + person, "start=" + start);
            } else {
                if (!paused) {
                    throw new BadRequestResponse("The plan is not paused");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE plan_pause SET resumed_on = ? WHERE plan_id = ? AND resumed_on IS NULL")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setLong(2, planId);
                    ps.executeUpdate();
                }
                Audit.change("PLAN_RESUMED", sheet, user, "name=" + person, "start=" + start);
            }
            for (Plan plan : of(c, sheet)) {
                if (plan.id() == planId) {
                    ctx.json(plan);
                }
            }
        });
    }

    /** The amount form of a plan. */
    public record AmountForm(String amount) {
    }

    /** Change the plan's amount on the sheet's today; a bad amount is refused (400). */
    public static void changeAmount(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        AmountForm form = ctx.bodyAsClass(AmountForm.class);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            long personId;
            LocalDate start;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, start_date FROM plan WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, planId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such plan on this sheet");
                    }
                    personId = rs.getLong(1);
                    start = rs.getDate(2).toLocalDate();
                }
            }
            String person = personName(c, sheet, personId);
            String amountText = text(form == null ? null : form.amount());
            if (!AMOUNT.matcher(amountText).matches()) {
                throw new BadRequestResponse("An amount is a number with up to two decimals");
            }
            BigDecimal amount = new BigDecimal(amountText).setScale(2);
            if (amount.signum() <= 0) {
                throw new BadRequestResponse("An amount is more than 0.00");
            }
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement("UPDATE plan SET amount = ? WHERE id = ?")) {
                ps.setBigDecimal(1, amount);
                ps.setLong(2, planId);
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
            Audit.change("PLAN_CHANGED", sheet, user, "name=" + person, "start=" + start,
                    "amount=" + amount.toPlainString());
            // the claims it made that are still drafts take the new amount, as the claim editor would edit them
            List<Long> made = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT claim_id FROM plan_claim WHERE plan_id = ? ORDER BY plan_date, claim_id")) {
                ps.setLong(1, planId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        made.add(rs.getLong(1));
                    }
                }
            }
            for (long claimId : made) {
                ClaimController.editPlanDraft(c, user, claimId, amount);
            }
            for (Plan plan : of(c, sheet)) {
                if (plan.id() == planId) {
                    ctx.json(plan);
                }
            }
        });
    }

    /** The plan's amount changes, oldest first, each as {@code <date> amount=<amount>}. */
    private static List<String> changes(Connection c, long planId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT changed_on, amount FROM plan_change WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate() + " amount=" + rs.getBigDecimal(2).setScale(2).toPlainString());
                }
            }
        }
        return out;
    }

    /** The plan's pauses, oldest first. */
    private static List<Pause> pauses(Connection c, long planId) throws SQLException {
        List<Pause> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT paused_on, resumed_on FROM plan_pause WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date resumed = rs.getDate(2);
                    out.add(new Pause(rs.getDate(1).toLocalDate(), resumed == null ? null : resumed.toLocalDate()));
                }
            }
        }
        return out;
    }

    /** The sheet's plans in the order they were added, each with how many claims it has made. */
    static List<Plan> of(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        List<Plan> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.end_date,"
                        + " (SELECT COUNT(*) FROM plan_claim m WHERE m.plan_id = p.id), p.day_of_month, p.target_sheet_id"
                        + " FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String start = rs.getDate(4).toLocalDate().toString();
                    Integer every = rs.getObject(5, Integer.class);
                    Integer day = rs.getObject(8, Integer.class);
                    String end = rs.getDate(6).toLocalDate().toString();
                    List<Pause> pauses = pauses(c, rs.getLong(1));
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                            start, every, day, end, rs.getInt(7), Plan.nextDates(start, every, day, end, today, pauses),
                            Pause.open(pauses), changes(c, rs.getLong(1)), rs.getString(9)));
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

    /** The first person (by id) on the sheet with the name, or null when none. */
    private static Long personIdByName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name = ? ORDER BY id LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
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
