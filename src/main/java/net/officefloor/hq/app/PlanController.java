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
 * a date the form refuses is skipped, and tried again by the next generate. A plan can be paused and resumed
 * (on the sheet's today): a plan date on or after the day it was paused and before the day it was resumed is
 * skipped, never made. A plan's amount can be changed (on the sheet's today, by the add form's amount rules): the
 * claims generated from then on take the new amount, those already made keep theirs; the plan lists its changes,
 * oldest first. A plan may name one of the sheet's descendants (any other sheet is refused): its claims are then
 * made for the person of the same name on that sheet (none when there is none), by that sheet's claim rules and
 * audited on that sheet, up to this sheet's today; the plan still counts what it made.
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    /** One generate at a time, so two never make a claim for the same plan date. */
    private static final Object GENERATING = new Object();

    private PlanController() {
    }

    record AddPlan(String sheet, String user, String amount, String start, String every, String day, String end,
            String target) {
    }

    record Generate(String sheet, String user) {
    }

    record PauseBody(String sheet, String user) {
    }

    /** One pause of a plan: from the day it was paused, to the day it was resumed (null while still paused). */
    record Pause(String from, String to) {
    }

    record AmountBody(String sheet, String user, String amount) {
    }

    /** One change of a plan's amount: the day it was made and the new amount. */
    record Change(String date, String amount) {
    }

    /** A plan as the screen shows it; {@code generated} is how many claims it has made so far. */
    record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated, boolean paused, List<Pause> pauses,
            List<Change> changes) {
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
                            rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate().toString(), rs.getInt(8),
                            false, List.of(), List.of()));
                }
            }
            for (int i = 0; i < plans.size(); i++) {
                Plan p = plans.get(i);
                List<Pause> pauses = pauses(c, p.id());
                plans.set(i, new Plan(p.id(), p.personId(), p.amount(), p.start(), p.every(), p.day(), p.end(),
                        p.generated(), !pauses.isEmpty() && pauses.get(pauses.size() - 1).to() == null, pauses,
                        changes(c, p.id())));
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
        String target = trimmed(body.target());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!target.isEmpty() && !Rollup.descendants(c, sheet).contains(target)) {
                throw new BadRequestResponse("The plan's sheet must be one of this sheet's descendants");
            }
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
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date,"
                            + " target_sheet_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, every);
                ps.setObject(6, day);
                ps.setDate(7, Date.valueOf(end));
                ps.setString(8, target.isEmpty() ? null : target);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.record("PLAN_ADDED sheet=" + sheet + " by=" + user + " name=" + personName + " amount="
                    + ClaimController.money(amount) + " start=" + start
                    + (every != null ? " every=" + every : " day=" + day) + " end=" + end
                    + (target.isEmpty() ? "" : " sheet=" + target));
            c.commit();
            ctx.json(new Plan(id, personId, ClaimController.money(amount), start.toString(), every, day, end.toString(),
                    0, false, List.of(), List.of()));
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
                    // each sheet a plan makes claims on (this one, or a descendant it names), with its figures before
                    Map<String, Rollup> rollups = new java.util.LinkedHashMap<>();
                    rollups.put(sheet, Rollup.of(c, sheet));
                    record Row(long id, long personId, BigDecimal amount, LocalDate start, Integer every, Integer day,
                            LocalDate end, String target) {
                    }
                    List<Row> plans = new ArrayList<>();
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT id, person_id, amount, start_date, every_days, month_day, end_date, target_sheet_id FROM plan"
                                    + " WHERE sheet_id = ? ORDER BY id")) {
                        ps.setString(1, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                plans.add(new Row(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3),
                                        rs.getDate(4).toLocalDate(), rs.getObject(5, Integer.class),
                                        rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate(), rs.getString(8)));
                            }
                        }
                    }
                    for (Row p : plans) {
                        String on = p.target() == null ? sheet : p.target();
                        Long personId = p.target() == null ? Long.valueOf(p.personId())
                                : namesake(c, sheet, p.personId(), on);
                        if (personId == null) {
                            continue; // no person of the same name on the sheet it names: nothing to make
                        }
                        if (!rollups.containsKey(on)) {
                            rollups.put(on, Rollup.of(c, on));
                        }
                        Set<LocalDate> done = madeDates(c, p.id());
                        List<Pause> pauses = pauses(c, p.id());
                        LocalDate last = p.end().isBefore(today) ? p.end() : today;
                        for (LocalDate d : planDates(p.start(), p.every(), p.day(), last)) {
                            if (done.contains(d) || skipped(pauses, d)) {
                                continue;
                            }
                            Savepoint sp = c.setSavepoint();
                            long claim;
                            try {
                                claim = ClaimController.addPlanned(c, on, user, personId, p.amount(), d);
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
                    for (Map.Entry<String, Rollup> r : rollups.entrySet()) {
                        r.getValue().audit(c, r.getKey(), user);
                    }
                    c.commit();
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                }
            }
        }
        ctx.json(Map.of("made", made));
    }

    /** The id of the first person on {@code target} with the name of person {@code personId} of {@code sheet}; null when none. */
    private static Long namesake(Connection c, String sheet, long personId, String target) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT t.id FROM person p JOIN person t ON t.name = p.name"
                + " WHERE p.id = ? AND p.sheet_id = ? AND t.sheet_id = ? ORDER BY t.id LIMIT 1")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setString(3, target);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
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

    /** POST /api/plans/{id}/pause {sheet, user}: pause a running plan from the sheet's today. */
    public static void pause(Context ctx) throws SQLException {
        pauseOrResume(ctx, true);
    }

    /** POST /api/plans/{id}/resume {sheet, user}: resume a paused plan from the sheet's today. */
    public static void resume(Context ctx) throws SQLException {
        pauseOrResume(ctx, false);
    }

    private static void pauseOrResume(Context ctx, boolean pause) throws SQLException {
        long planId = ctx.pathParamAsClass("id", Long.class).get();
        PauseBody body = ctx.bodyAsClass(PauseBody.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate today = SheetController.today(sheet);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String personName;
                LocalDate start;
                try (PreparedStatement ps = c.prepareStatement("SELECT pe.name, p.start_date FROM plan p"
                        + " JOIN person pe ON pe.id = p.person_id WHERE p.id = ? AND p.sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, planId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such plan on this sheet");
                        }
                        personName = rs.getString(1);
                        start = rs.getDate(2).toLocalDate();
                    }
                }
                List<Pause> pauses = pauses(c, planId);
                boolean paused = !pauses.isEmpty() && pauses.get(pauses.size() - 1).to() == null;
                if (pause == paused) {
                    throw new io.javalin.http.ConflictResponse(
                            pause ? "The plan is already paused" : "The plan is not paused");
                }
                if (pause) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO plan_pause (sheet_id, plan_id, paused_on) VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, planId);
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
                Audit.record((pause ? "PLAN_PAUSED" : "PLAN_RESUMED") + " sheet=" + sheet + " by=" + user + " name="
                        + personName + " start=" + start);
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("ok", true));
    }

    /** POST /api/plans/{id}/amount {sheet, user, amount}: change a plan's amount from the sheet's today. */
    public static void changeAmount(Context ctx) throws SQLException {
        long planId = ctx.pathParamAsClass("id", Long.class).get();
        AmountBody body = ctx.bodyAsClass(AmountBody.class);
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
        LocalDate today = SheetController.today(sheet);
        synchronized (GENERATING) {
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    String personName;
                    LocalDate start;
                    try (PreparedStatement ps = c.prepareStatement("SELECT pe.name, p.start_date FROM plan p"
                            + " JOIN person pe ON pe.id = p.person_id WHERE p.id = ? AND p.sheet_id = ? FOR UPDATE")) {
                        ps.setLong(1, planId);
                        ps.setString(2, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                throw new NotFoundResponse("No such plan on this sheet");
                            }
                            personName = rs.getString(1);
                            start = rs.getDate(2).toLocalDate();
                        }
                    }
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
                    Audit.record("PLAN_CHANGED sheet=" + sheet + " by=" + user + " name=" + personName + " start="
                            + start + " amount=" + ClaimController.money(amount));
                    // the claims it generated that are still DRAFT take the new amount, each as the claim form edits it
                    Map<String, Rollup> rollups = new java.util.LinkedHashMap<>();
                    rollups.put(sheet, Rollup.of(c, sheet));
                    List<Long> generated = new ArrayList<>();
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT pc.claim_id, cl.sheet_id FROM plan_claim pc JOIN claim cl ON cl.id = pc.claim_id"
                                    + " WHERE pc.plan_id = ? ORDER BY pc.plan_date, pc.claim_id")) {
                        ps.setLong(1, planId);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                generated.add(rs.getLong(1));
                                if (!rollups.containsKey(rs.getString(2))) {
                                    rollups.put(rs.getString(2), Rollup.of(c, rs.getString(2)));
                                }
                            }
                        }
                    }
                    for (long claimId : generated) {
                        ClaimController.editPlanned(c, user, claimId, amount);
                    }
                    for (Map.Entry<String, Rollup> r : rollups.entrySet()) {
                        r.getValue().audit(c, r.getKey(), user);
                    }
                    c.commit();
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                }
            }
        }
        ctx.json(Map.of("ok", true));
    }

    /** A plan's amount changes, oldest first. */
    static List<Change> changes(Connection c, long planId) throws SQLException {
        List<Change> changes = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT changed_on, amount FROM plan_change WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    changes.add(new Change(rs.getDate(1).toLocalDate().toString(),
                            ClaimController.money(rs.getBigDecimal(2))));
                }
            }
        }
        return changes;
    }

    /** Whether the plan date {@code d} falls in one of the pauses: on or after its start, before its resume. */
    static boolean skipped(List<Pause> pauses, LocalDate d) {
        String s = d.toString();
        for (Pause p : pauses) {
            if (s.compareTo(p.from()) >= 0 && (p.to() == null || s.compareTo(p.to()) < 0)) {
                return true;
            }
        }
        return false;
    }

    /** A plan's pauses, in the order they were made. */
    static List<Pause> pauses(Connection c, long planId) throws SQLException {
        List<Pause> pauses = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT paused_on, resumed_on FROM plan_pause WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date to = rs.getDate(2);
                    pauses.add(new Pause(rs.getDate(1).toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        return pauses;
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
