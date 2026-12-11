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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount (0.00 or more, at most two decimals), a start date, either every N
 * days (a whole number, at least 1) or monthly on a day of the month (1 to 31), and an end date on
 * or after the start. A monthly plan's dates are that day in every month from the start's month, a
 * day beyond the month's length falling on its last day, dates before the start left out. Generating makes, for every plan
 * on the sheet in the order they were added, a DRAFT claim with the plan's amount and an empty note
 * for every plan date (the start, then every N days) up to the end and the sheet's today that the
 * plan has not made a claim for yet, dated that day, by the claim form's rules: a date the claim
 * form would refuse is skipped, and tried again by the next generate.
 *
 * <p>A plan can be paused and resumed, on the sheet's today. A plan date on or after the day it was
 * paused and before the day it was resumed (or any date from the pause on, while it is not resumed)
 * is skipped, not postponed: generate makes nothing for it and the plan's next dates leave it out.
 *
 * <p>A plan's amount can be changed, on the sheet's today. The new amount applies to the claims
 * generated from then on; claims it already generated that are still DRAFT take it too, each as
 * the claim form would edit it (writing CLAIM_EDITED), while claims in any other status keep
 * theirs. Each plan lists its changes, oldest
 * first, as {@code <date> amount=<amount>}.
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final Pattern EVERY = Pattern.compile("\\d{1,5}");
    private static final Pattern DAY = Pattern.compile("\\d{1,2}");

    private PlanController() {
    }

    /**
     * A plan as the screen shows it; {@code generated} is how many claims it has made so far, and
     * {@code nextDates} its first five plan dates after the sheet's today and on or before its end,
     * leaving out the dates its pauses skip; {@code paused} whether it is paused now; {@code changes}
     * its amount changes, oldest first, each as {@code <date> amount=<amount>}.
     */
    public record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated, List<String> nextDates, boolean paused, List<String> changes, String sheet) {
    }

    /** Body of POST /api/sheets/{id}/plans/{planId}/amount. */
    public record AmountRequest(String amount) {
    }

    /** A pause of a plan: from {@code from} (inclusive) to {@code to} (exclusive), or on while {@code to} is null. */
    record Pause(LocalDate from, LocalDate to) {

        boolean skips(LocalDate d) {
            return !d.isBefore(from) && (to == null || d.isBefore(to));
        }
    }

    private static boolean skipped(List<Pause> pauses, LocalDate d) {
        for (Pause p : pauses) {
            if (p.skips(d)) {
                return true;
            }
        }
        return false;
    }

    private static boolean paused(List<Pause> pauses) {
        return pauses.stream().anyMatch(p -> p.to() == null);
    }

    /** How many of a plan's next dates are shown. */
    private static final int NEXT_DATES = 5;

    /** A plan's first five dates after {@code today} and on or before its end, in date order. */
    static List<String> nextDates(LocalDate start, Integer every, Integer day, LocalDate end, LocalDate today,
            List<Pause> pauses) {
        List<String> out = new ArrayList<>();
        if (paused(pauses)) {
            return out; // every date after today is on or after the open pause's day
        }
        if (day == null) {
            LocalDate d = start;
            if (!d.isAfter(today)) {
                long steps = (today.toEpochDay() - start.toEpochDay()) / every + 1;
                d = start.plusDays(steps * every);
            }
            for (; !d.isAfter(end) && out.size() < NEXT_DATES; d = d.plusDays(every)) {
                if (!skipped(pauses, d)) {
                    out.add(d.toString());
                }
            }
            return out;
        }
        YearMonth m = YearMonth.from(start.isAfter(today) ? start : today);
        for (; !m.atDay(1).isAfter(end) && out.size() < NEXT_DATES; m = m.plusMonths(1)) {
            LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
            if (!d.isBefore(start) && d.isAfter(today) && !d.isAfter(end) && !skipped(pauses, d)) {
                out.add(d.toString());
            }
        }
        return out;
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/plans. */
    public record PlanRequest(String amount, String start, String every, String day, String end, String sheet) {
    }

    /** A generate done: how many claims it made, the claims (in the order made) and every plan now. */
    public record Generated(int made, List<ClaimController.Claim> claims, List<Plan> plans) {
    }

    /** GET /api/sheets/{id}/plans — every plan on the sheet, in the order added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(plans(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people/{personId}/plans — add a plan for a person. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PlanRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(PlanRequest.class);
        if (body == null) {
            throw new BadRequestResponse("An amount, a start, an interval and an end are required");
        }
        BigDecimal amount = amount(body.amount());
        LocalDate start = date(body.start(), "start");
        LocalDate end = date(body.end(), "end");
        boolean monthly = body.day() != null && !body.day().isBlank();
        if (monthly && body.every() != null && !body.every().isBlank()) {
            throw new BadRequestResponse("A plan runs either every N days or monthly on a day, not both");
        }
        Integer every = monthly ? null : every(body.every());
        Integer day = monthly ? day(body.day()) : null;
        if (end.isBefore(start)) {
            throw new BadRequestResponse("A plan's end cannot be before its start");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                String name = ClaimController.personName(c, sheet, personId);
                String target = body.sheet() == null || body.sheet().isBlank() ? null : body.sheet().trim();
                if (target != null && !Parents.descendants(c, sheet).contains(target)) {
                    throw new BadRequestResponse("A plan's sheet is one of this sheet's descendants");
                }
                long id;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date, target_sheet) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setBigDecimal(3, amount);
                    ps.setDate(4, Date.valueOf(start));
                    ps.setObject(5, every);
                    ps.setObject(6, day);
                    ps.setDate(7, Date.valueOf(end));
                    ps.setString(8, target);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                Audit.commitAndRecord(c, Audit.entry("PLAN_ADDED", sheet, user, "name=" + name,
                        "amount=" + amount.toPlainString(), "start=" + start,
                        monthly ? "day=" + day : "every=" + every, "end=" + end)
                        + (target == null ? "" : " sheet=" + target));
                LocalDate today = SheetController.today(c, sheet);
                ctx.status(201).json(new Plan(id, personId, amount.toPlainString(), start.toString(), every, day,
                        end.toString(), 0, nextDates(start, every, day, end, today, List.of()), false, List.of(), target));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** A plan date to make a claim for, once the claim form's rules have let it through. */
    private record Due(long planId, String sheet, long personId, String name, BigDecimal amount, LocalDate date,
            LocalDate dueBy, int terms) {
    }

    /** POST /api/sheets/{id}/plans/generate — make the plans' claims that are due and not made yet. */
    public static void generate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // A viewer, anyone on an archived sheet, or a screen shown as of a date makes nothing.
                if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                        || AsOf.of(ctx) != null) {
                    c.rollback();
                    ctx.json(new Generated(0, List.of(), plans(c, sheet)));
                    return;
                }
                List<PlanRow> rows = planRows(c, sheet);
                // The sheets written: this one, then each descendant a plan names, in the order named.
                List<String> sheets = new ArrayList<>(List.of(sheet));
                for (PlanRow plan : rows) {
                    if (plan.target() != null && !sheets.contains(plan.target())) {
                        sheets.add(plan.target());
                    }
                }
                lockAll(c, sheets);
                java.util.Map<String, Rollup.Snapshot> before = new java.util.LinkedHashMap<>();
                for (String s : sheets) {
                    before.put(s, Rollup.take(c, s));
                }
                LocalDate today = SheetController.today(c, sheet);
                // Every plan date due and not yet made, checked by the claim form's rules before
                // anything is written (a refusal rolls back the transaction it is checked in).
                List<Due> due = new ArrayList<>();
                for (PlanRow plan : rows) {
                    // A plan naming a descendant makes its claims there, for the person of the same
                    // name (none when there is no such person), by that sheet's rules.
                    String on = plan.target() == null ? sheet : plan.target();
                    Long personId = plan.target() == null ? Long.valueOf(plan.personId())
                            : personNamed(c, on, plan.name());
                    if (personId == null || (plan.target() != null && SheetController.isArchived(c, on))) {
                        continue;
                    }
                    Set<LocalDate> made = madeDates(c, plan.id());
                    List<Pause> pauses = pauses(c, plan.id());
                    LocalDate last = plan.end().isBefore(today) ? plan.end() : today;
                    for (LocalDate d : plan.dates(last)) {
                        if (made.contains(d) || skipped(pauses, d)) {
                            continue;
                        }
                        try {
                            int terms = ClaimController.terms(c, on, personId, d);
                            LocalDate dueBy = HolidayController.businessDaysAfter(c, on, d, terms);
                            PeriodController.refuseIfClosed(c, on, dueBy);
                            PersonController.refuseIfRetired(c, on, personId, d);
                            due.add(new Due(plan.id(), on, personId, plan.name(), plan.amount(), d, dueBy, terms));
                        } catch (HttpResponseException refused) {
                            // skipped: tried again next time; the refusal ended the transaction
                            c.rollback();
                            lockAll(c, sheets);
                        }
                    }
                }
                List<String> audit = new ArrayList<>();
                List<ClaimController.Claim> claims = new ArrayList<>();
                for (Due d : due) {
                    long id;
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, terms) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, d.sheet());
                        ps.setLong(2, d.personId());
                        ps.setBigDecimal(3, d.amount());
                        ps.setDate(4, Date.valueOf(d.date()));
                        ps.setString(5, "");
                        ps.setDate(6, Date.valueOf(d.dueBy()));
                        ps.setInt(7, d.terms());
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            id = keys.getLong(1);
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO plan_claim (plan_id, plan_date, claim_id) VALUES (?, ?, ?)")) {
                        ps.setLong(1, d.planId());
                        ps.setDate(2, Date.valueOf(d.date()));
                        ps.setLong(3, id);
                        ps.executeUpdate();
                    }
                    ClaimLog.append(c, d.sheet(), id, user);
                    audit.add(ClaimController.addedEntry(d.sheet(), user, d.name(), d.amount(), d.date(), null));
                    boolean late = ClaimController.markLate(c, d.sheet(), id, d.dueBy());
                    if (late) {
                        audit.add(ClaimController.auditEntry("LATE_ENTRY", d.sheet(), user, d.name(), d.amount(),
                                d.date(), null));
                    }
                    if (!d.sheet().equals(sheet)) {
                        continue; // made on another sheet: not shown here
                    }
                    claims.add(new ClaimController.Claim(id, d.personId(), d.amount().toPlainString(),
                            d.date().toString(), "", "DRAFT", null, null, null, false, null, null,
                            d.dueBy().toString(), ClaimLog.of(c, id), null, 0, null).late(late));
                }
                for (String s : sheets) {
                    audit.addAll(Rollup.lines(before.get(s), Rollup.take(c, s), s, user));
                }
                Audit.commitAndRecord(c, audit);
                ctx.json(new Generated(due.size(), claims, plans(c, sheet)));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private record PlanRow(long id, long personId, String name, BigDecimal amount, LocalDate start, Integer every,
            Integer day, LocalDate end, String target) {

        /** The plan's dates from its start up to {@code last}, in date order. */
        List<LocalDate> dates(LocalDate last) {
            List<LocalDate> out = new ArrayList<>();
            if (day == null) {
                for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(every)) {
                    out.add(d);
                }
                return out;
            }
            for (YearMonth m = YearMonth.from(start); !m.atDay(1).isAfter(last); m = m.plusMonths(1)) {
                LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
                if (!d.isBefore(start) && !d.isAfter(last)) {
                    out.add(d);
                }
            }
            return out;
        }
    }

    private static List<PlanRow> planRows(Connection c, String sheet) throws SQLException {
        List<PlanRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pl.id, pl.person_id, p.name, pl.amount, pl.start_date, pl.every_days, pl.month_day, pl.end_date, "
                        + "pl.target_sheet FROM plan pl JOIN person p ON p.id = pl.person_id WHERE pl.sheet_id = ? ORDER BY pl.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new PlanRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getBigDecimal(4),
                            rs.getDate(5).toLocalDate(), rs.getObject(6, Integer.class), rs.getObject(7, Integer.class),
                            rs.getDate(8).toLocalDate(), rs.getString(9)));
                }
            }
        }
        return out;
    }

    /** Locks the sheets in a fixed order (by id), so two generates never wait on each other's locks. */
    private static void lockAll(Connection c, List<String> sheets) throws SQLException {
        for (String s : new java.util.TreeSet<>(sheets)) {
            Rollup.lockSheet(c, s);
        }
    }

    /** The id of the sheet's person with this name (the first added, ignoring case); null when none. */
    private static Long personNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND LOWER(name) = LOWER(?) ORDER BY id LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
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

    /** A plan's pauses, in the order made. */
    private static List<Pause> pauses(Connection c, long planId) throws SQLException {
        List<Pause> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT paused_on, resumed_on FROM plan_pause WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date to = rs.getDate(2);
                    out.add(new Pause(rs.getDate(1).toLocalDate(), to == null ? null : to.toLocalDate()));
                }
            }
        }
        return out;
    }

    /** POST /api/sheets/{id}/plans/{planId}/pause — pause a running plan from the sheet's today. */
    public static void pause(Context ctx) throws SQLException {
        pauseOrResume(ctx, true);
    }

    /** POST /api/sheets/{id}/plans/{planId}/resume — resume a paused plan from the sheet's today. */
    public static void resume(Context ctx) throws SQLException {
        pauseOrResume(ctx, false);
    }

    private static void pauseOrResume(Context ctx, boolean pause) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                String name;
                LocalDate start;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, pl.start_date FROM plan pl JOIN person p ON p.id = pl.person_id "
                                + "WHERE pl.id = ? AND pl.sheet_id = ?")) {
                    ps.setLong(1, planId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such plan");
                        }
                        name = rs.getString(1);
                        start = rs.getDate(2).toLocalDate();
                    }
                }
                boolean paused = paused(pauses(c, planId));
                if (pause == paused) {
                    throw new ConflictResponse(pause ? "The plan is already paused" : "The plan is not paused");
                }
                LocalDate today = SheetController.today(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(pause
                        ? "INSERT INTO plan_pause (plan_id, paused_on) VALUES (?, ?)"
                        : "UPDATE plan_pause SET resumed_on = ? WHERE plan_id = ? AND resumed_on IS NULL")) {
                    if (pause) {
                        ps.setLong(1, planId);
                        ps.setDate(2, Date.valueOf(today));
                    } else {
                        ps.setDate(1, Date.valueOf(today));
                        ps.setLong(2, planId);
                    }
                    ps.executeUpdate();
                }
                Audit.commitAndRecord(c, Audit.entry(pause ? "PLAN_PAUSED" : "PLAN_RESUMED", sheet, user,
                        "name=" + name, "start=" + start));
                ctx.json(plans(c, sheet));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** A plan's amount changes, oldest first, each as {@code <date> amount=<amount>}. */
    private static List<String> changes(Connection c, long planId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT changed_on, amount FROM plan_change WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate() + " amount=" + rs.getBigDecimal(2).toPlainString());
                }
            }
        }
        return out;
    }

    /** POST /api/sheets/{id}/plans/{planId}/amount — change a plan's amount from the sheet's today on. */
    public static void changeAmount(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        AmountRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(AmountRequest.class);
        BigDecimal amount = amount(body == null ? null : body.amount());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                String name;
                LocalDate start;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, pl.start_date FROM plan pl JOIN person p ON p.id = pl.person_id "
                                + "WHERE pl.id = ? AND pl.sheet_id = ?")) {
                    ps.setLong(1, planId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such plan");
                        }
                        name = rs.getString(1);
                        start = rs.getDate(2).toLocalDate();
                    }
                }
                LocalDate today = SheetController.today(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE plan SET amount = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, amount);
                    ps.setLong(2, planId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan_change (plan_id, changed_on, amount) VALUES (?, ?, ?)")) {
                    ps.setLong(1, planId);
                    ps.setDate(2, Date.valueOf(today));
                    ps.setBigDecimal(3, amount);
                    ps.executeUpdate();
                }
                List<String> lines = new ArrayList<>();
                lines.add(Audit.entry("PLAN_CHANGED", sheet, user, "name=" + name,
                        "start=" + start, "amount=" + amount.toPlainString()));
                editDrafts(c, planId, user, amount, lines);
                Audit.commitAndRecord(c, lines);
                ctx.json(plans(c, sheet));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Gives the plan's generated claims that are still DRAFT the new amount, oldest plan date first,
     * each as the claim form would edit it (a refusal refuses the whole change); claims in any other
     * status keep theirs.
     */
    private static void editDrafts(Connection c, long planId, String user, BigDecimal amount, List<String> lines)
            throws SQLException {
        record Draft(long id, String sheet) {
        }
        List<Draft> drafts = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.sheet_id FROM plan_claim pc JOIN claim cl ON cl.id = pc.claim_id "
                        + "WHERE pc.plan_id = ? AND cl.status = 'DRAFT' ORDER BY pc.plan_date, cl.id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    drafts.add(new Draft(rs.getLong(1), rs.getString(2)));
                }
            }
        }
        if (drafts.isEmpty()) {
            return;
        }
        lockAll(c, drafts.stream().map(Draft::sheet).distinct().toList());
        for (Draft d : drafts) {
            Rollup.Snapshot before = Rollup.take(c, d.sheet());
            ClaimController.editAmountIn(c, d.sheet(), user, d.id(), amount, null, lines);
            lines.addAll(Rollup.lines(before, Rollup.take(c, d.sheet()), d.sheet(), user));
        }
    }

    /** Every plan on the sheet, in the order added, with how many claims each has made. */
    static List<Plan> plans(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        List<Plan> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pl.id, pl.person_id, pl.amount, pl.start_date, pl.every_days, pl.month_day, pl.end_date, pl.target_sheet, "
                        + "(SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = pl.id) "
                        + "FROM plan pl WHERE pl.sheet_id = ? ORDER BY pl.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate start = rs.getDate(4).toLocalDate();
                    Integer every = rs.getObject(5, Integer.class);
                    Integer day = rs.getObject(6, Integer.class);
                    LocalDate end = rs.getDate(7).toLocalDate();
                    List<Pause> pauses = pauses(c, rs.getLong(1));
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).toPlainString(),
                            start.toString(), every, day, end.toString(), rs.getInt(9),
                            nextDates(start, every, day, end, today, pauses), paused(pauses),
                            changes(c, rs.getLong(1)), rs.getString(8)));
                }
            }
        }
        return out;
    }

    private static BigDecimal amount(String text) {
        String amount = text == null ? "" : text.trim();
        if (amount.isEmpty()) {
            throw new BadRequestResponse("A plan needs an amount");
        }
        if (!AMOUNT.matcher(amount).matches() || amount.length() > 15) {
            throw new BadRequestResponse("An amount is 0.00 or more, with at most two decimals");
        }
        return new BigDecimal(amount).setScale(2);
    }

    private static LocalDate date(String text, String what) {
        if (text == null || text.isBlank()) {
            throw new BadRequestResponse("A plan needs a " + what + " date");
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A " + what + " date is YYYY-MM-DD");
        }
    }

    private static int every(String text) {
        String every = text == null ? "" : text.trim();
        if (!EVERY.matcher(every).matches() || Integer.parseInt(every) < 1) {
            throw new BadRequestResponse("A plan's interval is a whole number of days, at least 1");
        }
        return Integer.parseInt(every);
    }

    private static int day(String text) {
        String day = text == null ? "" : text.trim();
        if (!DAY.matcher(day).matches() || Integer.parseInt(day) < 1 || Integer.parseInt(day) > 31) {
            throw new BadRequestResponse("A plan's day of the month is a whole number from 1 to 31");
        }
        return Integer.parseInt(day);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
