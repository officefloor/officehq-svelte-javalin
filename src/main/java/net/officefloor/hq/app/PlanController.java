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
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount (more than 0, up to two decimals), a start date, either every N days (a whole number,
 * at least 1) or monthly on a day of the month (1 to 31), and an end date (never before the start). A monthly plan's
 * dates are that day in every month from the start's month, a day beyond the month's length falling on its last
 * day, dates before the start left out. Generating makes, for every plan of the sheet in the order
 * they were added, a DRAFT claim with the plan's amount for each plan date (the start, then every N days) up to
 * the end and the sheet's today that has none yet, dated that day with an empty note, by the claim form's rules:
 * a date the form refuses is skipped, and tried again by the next generate.
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    /** One generate at a time, so two never make a claim for the same plan date. */
    private static final Object GENERATING = new Object();

    private PlanController() {
    }

    record AddPlan(String sheet, String user, String amount, String start, String every, String day, String end) {
    }

    record Generate(String sheet, String user) {
    }

    /** A plan as the screen shows it; {@code generated} is how many claims it has made so far. */
    record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated) {
    }

    /** GET /api/sheets/{sheet}/plans -> [Plan], in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Plan> plans = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.month_day, p.end_date,"
                                + " (SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = p.id)"
                                + " FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    plans.add(new Plan(rs.getLong(1), rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)),
                            rs.getDate(4).toLocalDate().toString(), rs.getObject(5, Integer.class),
                            rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate().toString(), rs.getInt(8)));
                }
            }
        }
        ctx.json(plans);
    }

    /** POST /api/people/{id}/plans {sheet, user, amount, start, every, end} -> the plan. */
    public static void add(Context ctx) throws SQLException {
        long personId = ctx.pathParamAsClass("id", Long.class).get();
        AddPlan body = ctx.bodyAsClass(AddPlan.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String amountText = trimmed(body.amount());
        if (!AMOUNT.matcher(amountText).matches() || new BigDecimal(amountText).signum() <= 0) {
            throw new BadRequestResponse("The amount must be more than 0, with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        String everyText = trimmed(body.every());
        String dayText = trimmed(body.day());
        if (everyText.isEmpty() == dayText.isEmpty()) {
            throw new BadRequestResponse("Give either every N days or a day of the month, not both");
        }
        Integer every = null;
        Integer day = null;
        if (!everyText.isEmpty()) {
            if (!EVERY.matcher(everyText).matches() || Integer.parseInt(everyText) < 1) {
                throw new BadRequestResponse("Every must be a whole number of days, at least 1");
            }
            every = Integer.parseInt(everyText);
        } else {
            if (!EVERY.matcher(dayText).matches() || Integer.parseInt(dayText) < 1 || Integer.parseInt(dayText) > 31) {
                throw new BadRequestResponse("The day of the month must be a whole number from 1 to 31");
            }
            day = Integer.parseInt(dayText);
        }
        LocalDate start = date(body.start(), "start");
        LocalDate end = date(body.end(), "end");
        if (end.isBefore(start)) {
            throw new BadRequestResponse("The end date must be on or after the start date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            String personName;
            try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person on this sheet");
                    }
                    personName = rs.getString(1);
                }
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, every);
                ps.setObject(6, day);
                ps.setDate(7, Date.valueOf(end));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.record("PLAN_ADDED sheet=" + sheet + " by=" + user + " name=" + personName + " amount="
                    + ClaimController.money(amount) + " start=" + start
                    + (every != null ? " every=" + every : " day=" + day) + " end=" + end);
            c.commit();
            ctx.json(new Plan(id, personId, ClaimController.money(amount), start.toString(), every, day, end.toString(),
                    0));
        }
    }

    /** POST /api/plans/generate {sheet, user} -> {made, plans}: how many claims were made, and every plan afresh. */
    public static void generate(Context ctx) throws SQLException {
        Generate body = ctx.bodyAsClass(Generate.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (SettingsController.isViewer(sheet, user)) {
            // a viewer makes nothing: every plan date is refused, and nothing is written
            ctx.json(Map.of("made", 0));
            return;
        }
        int made = 0;
        synchronized (GENERATING) {
            LocalDate today = SheetController.today(sheet);
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    Rollup rollup = Rollup.of(c, sheet);
                    record Row(long id, long personId, BigDecimal amount, LocalDate start, Integer every, Integer day,
                            LocalDate end) {
                    }
                    List<Row> plans = new ArrayList<>();
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT id, person_id, amount, start_date, every_days, month_day, end_date FROM plan"
                                    + " WHERE sheet_id = ? ORDER BY id")) {
                        ps.setString(1, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                plans.add(new Row(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3),
                                        rs.getDate(4).toLocalDate(), rs.getObject(5, Integer.class),
                                        rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate()));
                            }
                        }
                    }
                    for (Row p : plans) {
                        Set<LocalDate> done = madeDates(c, p.id());
                        LocalDate last = p.end().isBefore(today) ? p.end() : today;
                        for (LocalDate d : planDates(p.start(), p.every(), p.day(), last)) {
                            if (done.contains(d)) {
                                continue;
                            }
                            Savepoint sp = c.setSavepoint();
                            long claim;
                            try {
                                claim = ClaimController.addPlanned(c, sheet, user, p.personId(), p.amount(), d);
                            } catch (HttpResponseException refused) {
                                c.rollback(sp); // the claim form refuses this date: tried again next time
                                continue;
                            }
                            try (PreparedStatement ps = c.prepareStatement(
                                    "INSERT INTO plan_claim (sheet_id, plan_id, plan_date, claim_id) VALUES (?, ?, ?, ?)")) {
                                ps.setString(1, sheet);
                                ps.setLong(2, p.id());
                                ps.setDate(3, Date.valueOf(d));
                                ps.setLong(4, claim);
                                ps.executeUpdate();
                            }
                            made++;
                        }
                    }
                    rollup.audit(c, sheet, user);
                    c.commit();
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                }
            }
        }
        ctx.json(Map.of("made", made));
    }

    /** A plan's dates from its start up to {@code last}: every N days, or monthly on a day of the month. */
    static List<LocalDate> planDates(LocalDate start, Integer every, Integer day, LocalDate last) {
        List<LocalDate> dates = new ArrayList<>();
        if (every != null) {
            for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(every)) {
                dates.add(d);
            }
            return dates;
        }
        for (YearMonth m = YearMonth.from(start); !m.atDay(1).isAfter(last); m = m.plusMonths(1)) {
            LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
            if (!d.isBefore(start) && !d.isAfter(last)) {
                dates.add(d);
            }
        }
        return dates;
    }

    private static Set<LocalDate> madeDates(Connection c, long planId) throws SQLException {
        Set<LocalDate> dates = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT plan_date FROM plan_claim WHERE plan_id = ?")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dates.add(rs.getDate(1).toLocalDate());
                }
            }
        }
        return dates;
    }

    private static LocalDate date(String text, String what) {
        try {
            return LocalDate.parse(trimmed(text));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + what + " date must be a date (YYYY-MM-DD)");
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
