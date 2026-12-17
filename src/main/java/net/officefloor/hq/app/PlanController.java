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
import java.sql.Types;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount, a start date, every N days (a whole number, at least 1) or monthly
 * on a day of the month (1 to 31), and an end date on or after the start. A monthly plan's dates are
 * that day in every month from the start's month, a day beyond the month's length falling on its
 * last day, dates before the start left out. Generating makes, for every plan on the sheet in the order they were
 * added, a DRAFT claim with the plan's amount for every plan date (the start, then every N days) up
 * to the end and the sheet's today that the plan has not made one for yet, dated that day with an
 * empty note, by the claim form's rules: a date the form refuses is skipped, and tried again by the
 * next generate. A plan may name one of the sheet's descendants: its claims are then made on that
 * sheet for the person of the same name there (none when there is no such person), by that sheet's
 * rules and written in that sheet's audit.
 */
public final class PlanController {

    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private PlanController() {
    }

    /** One pause of a plan: from the day it was paused up to (not including) the day it was resumed, null while paused. */
    public record Pause(String from, String until) {

        boolean covers(LocalDate d) {
            return !d.isBefore(LocalDate.parse(from)) && (until == null || d.isBefore(LocalDate.parse(until)));
        }
    }

    /** One change of a plan's amount: the sheet's today it was made on and the new amount. */
    public record Change(String date, String amount) {
    }

    /**
     * One plan as the screen shows it; {@code generated} is how many claims it has made so far, and
     * {@code nextDates} its first five plan dates after the sheet's today and on or before its end.
     * {@code paused} is whether its latest pause has not been resumed; a plan date a pause covers is
     * skipped, not postponed. {@code sheet} is the descendant sheet it makes its claims on ("" for
     * its own sheet).
     */
    public record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
            int generated, List<String> nextDates, boolean paused, List<Pause> pauses, List<Change> changes,
            String sheet) {

        Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end,
                int generated, LocalDate today, List<Pause> pauses, List<Change> changes, String sheet) {
            this(id, personId, amount, start, every, day, end, generated,
                    next(start, every, day, end, today, pauses),
                    !pauses.isEmpty() && pauses.get(pauses.size() - 1).until() == null, pauses, changes,
                    sheet == null ? "" : sheet);
        }

        private static List<String> next(String start, Integer every, Integer day, String end, LocalDate today,
                List<Pause> pauses) {
            Plan shape = new Plan(0, 0, "", start, every, day, end, 0, List.of(), false, pauses, List.of(), "");
            return shape.dates(LocalDate.parse(end)).stream().filter(d -> d.isAfter(today)).limit(5)
                    .map(LocalDate::toString).toList();
        }

        /** The plan dates from the start up to and including {@code last}, leaving out those a pause covers. */
        List<LocalDate> dates(LocalDate last) {
            List<LocalDate> out = new ArrayList<>();
            LocalDate first = LocalDate.parse(start);
            if (day != null) {
                for (YearMonth m = YearMonth.from(first); !m.atDay(1).isAfter(last); m = m.plusMonths(1)) {
                    LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
                    if (!d.isBefore(first) && !d.isAfter(last)) {
                        out.add(d);
                    }
                }
            } else {
                for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(every)) {
                    out.add(d);
                }
            }
            out.removeIf(d -> pauses.stream().anyMatch(p -> p.covers(d)));
            return out;
        }
    }

    public record PlanRequest(String amount, String start, String every, String day, String end, String sheet) {
    }

    /** GET /api/sheets/{id}/plans — the sheet's plans, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(plans(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people/{personId}/plans — adds a plan to the person. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PlanRequest body = ctx.bodyAsClass(PlanRequest.class);
        String amountRaw = body == null || body.amount() == null ? "" : body.amount().trim();
        String startRaw = body == null || body.start() == null ? "" : body.start().trim();
        String everyRaw = body == null || body.every() == null ? "" : body.every().trim();
        String dayRaw = body == null || body.day() == null ? "" : body.day().trim();
        String endRaw = body == null || body.end() == null ? "" : body.end().trim();
        String target = body == null || body.sheet() == null ? "" : body.sheet().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            String person = personName(c, sheet, personId);
            // The amount by the claim form's rules (a plan makes ordinary claims, never corrections).
            BigDecimal amount = ClaimController.valid(c, sheet,
                    new ClaimController.ClaimRequest(amountRaw, "", "", null)).amount();
            LocalDate start = startRaw.isEmpty() ? today : date(startRaw, "start");
            Integer every = null;
            Integer day = null;
            if (!dayRaw.isEmpty()) {
                if (!everyRaw.isEmpty()) {
                    throw new BadRequestResponse("Enter either every how many days or a day of the month, not both.");
                }
                if (!EVERY.matcher(dayRaw).matches() || Integer.parseInt(dayRaw) < 1 || Integer.parseInt(dayRaw) > 31) {
                    throw new BadRequestResponse("Enter the day of the month as a whole number from 1 to 31.");
                }
                day = Integer.parseInt(dayRaw);
            } else {
                if (!EVERY.matcher(everyRaw).matches() || Integer.parseInt(everyRaw) < 1) {
                    throw new BadRequestResponse("Enter every how many days as a whole number of at least 1.");
                }
                every = Integer.parseInt(everyRaw);
            }
            if (endRaw.isEmpty()) {
                throw new BadRequestResponse("Enter the plan's end date.");
            }
            LocalDate end = date(endRaw, "end");
            if (end.isBefore(start)) {
                throw new BadRequestResponse("The plan's end date is before its start.");
            }
            if (!target.isEmpty() && !isDescendant(sheet, target)) {
                throw new BadRequestResponse("Enter the id of a sheet below this one (a descendant) for the plan.");
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date, by_user, target_sheet) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, every, Types.INTEGER);
                ps.setObject(6, day, Types.INTEGER);
                ps.setDate(7, Date.valueOf(end));
                ps.setString(8, Audit.user(ctx));
                ps.setString(9, target.isEmpty() ? null : target);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            List<String> fields = new ArrayList<>(List.of("name=" + person,
                    "amount=" + ClaimController.money(amount), "start=" + start,
                    day != null ? "day=" + day : "every=" + every, "end=" + end));
            if (!target.isEmpty()) {
                fields.add("sheet=" + target);
            }
            Audit.change("PLAN_ADDED", sheet, Audit.user(ctx), fields.toArray(String[]::new));
            ctx.status(201).json(new Plan(id, personId, ClaimController.money(amount), start.toString(), every, day,
                    end.toString(), 0, today, List.of(), List.of(), target));
        }
    }

    /** POST /api/sheets/{id}/plans/generate — answers {@code {"made": n}}. */
    public static void generate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        if (Viewer.is(ctx)) { // a viewer changes nothing: every plan claim is left unmade
            ctx.json(Map.of("made", 0));
            return;
        }
        record Made(String sheet, String person, ClaimController.Valid claim, boolean lateEntry) {
        }
        List<Made> made = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate today = SheetController.today(c, sheet);
                for (Plan p : plans(c, sheet)) {
                    // A plan naming a descendant makes its claims there, for the person of the same name.
                    String on = p.sheet().isEmpty() ? sheet : p.sheet();
                    String person = personName(c, sheet, p.personId());
                    Long personId = on.equals(sheet) ? Long.valueOf(p.personId()) : personNamed(c, on, person);
                    if (personId == null) {
                        continue;
                    }
                    if (!on.equals(sheet)) {
                        person = personName(c, on, personId);
                    }
                    LocalDate last = LocalDate.parse(p.end());
                    if (today.isBefore(last)) {
                        last = today;
                    }
                    for (LocalDate d : p.dates(last)) {
                        if (hasMade(c, p.id(), d)) {
                            continue;
                        }
                        ClaimController.Valid v;
                        LocalDate dueBy;
                        try {
                            v = ClaimController.valid(c, on,
                                    new ClaimController.ClaimRequest(p.amount(), d.toString(), "", null));
                            dueBy = ClaimController.dueByFor(c, on, personId, v.date());
                            PeriodController.refuseIfClosed(c, on, dueBy);
                            PersonController.refuseIfRetired(c, on, personId, v.date());
                        } catch (HttpResponseException e) {
                            continue; // refused by the claim form: tried again next time
                        }
                        boolean lateEntry = PeriodController.softClosed(c, on, dueBy);
                        long claimId = insertClaim(c, on, user, personId, v, dueBy, lateEntry);
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO plan_claim (sheet_id, plan_id, claim_date, claim_id) VALUES (?, ?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setLong(2, p.id());
                            ps.setDate(3, Date.valueOf(d));
                            ps.setLong(4, claimId);
                            ps.executeUpdate();
                        }
                        made.add(new Made(on, person, v, lateEntry));
                    }
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
        for (Made m : made) {
            ClaimController.addedAudit(m.sheet(), user, m.person(), m.claim());
            if (m.lateEntry()) {
                ClaimController.audit("LATE_ENTRY", m.sheet(), user, m.person(), m.claim(), null);
            }
        }
        ctx.json(Map.of("made", made.size()));
    }

    /** POST /api/sheets/{id}/plans/{planId}/pause — pauses a running plan from the sheet's today. */
    public static void pause(Context ctx) throws SQLException {
        setPaused(ctx, true);
    }

    /** POST /api/sheets/{id}/plans/{planId}/resume — resumes a paused plan from the sheet's today. */
    public static void resume(Context ctx) throws SQLException {
        setPaused(ctx, false);
    }

    private static void setPaused(Context ctx, boolean on) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            Plan plan = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst()
                    .orElseThrow(() -> new NotFoundResponse("No such plan"));
            if (on && plan.paused()) {
                throw new BadRequestResponse("The plan is already paused.");
            }
            if (!on && !plan.paused()) {
                throw new BadRequestResponse("The plan is not paused.");
            }
            LocalDate today = SheetController.today(c, sheet);
            String sql = on
                    ? "INSERT INTO plan_pause (sheet_id, plan_id, paused_on) VALUES (?, ?, ?)"
                    : "UPDATE plan_pause SET resumed_on = ? WHERE sheet_id = ? AND plan_id = ? AND resumed_on IS NULL";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                if (on) {
                    ps.setString(1, sheet);
                    ps.setLong(2, planId);
                    ps.setDate(3, Date.valueOf(today));
                } else {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setString(2, sheet);
                    ps.setLong(3, planId);
                }
                ps.executeUpdate();
            }
            Audit.change(on ? "PLAN_PAUSED" : "PLAN_RESUMED", sheet, Audit.user(ctx),
                    "name=" + personName(c, sheet, plan.personId()), "start=" + plan.start());
            ctx.json(plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst().orElseThrow());
        }
    }

    public record AmountRequest(String amount) {
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/amount — changes the plan's amount from the sheet's today,
     * by the claim form's rules. The claims the plan has made that are still DRAFT take the new
     * amount, each as the claim form would edit it (writing CLAIM_EDITED, on the sheet the claim is
     * on); a draft the claim form would refuse to edit keeps its amount. Claims in any other status
     * keep theirs.
     */
    public static void changeAmount(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        AmountRequest body = ctx.bodyAsClass(AmountRequest.class);
        String raw = body == null || body.amount() == null ? "" : body.amount().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            Plan plan = plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst()
                    .orElseThrow(() -> new NotFoundResponse("No such plan"));
            BigDecimal amount = ClaimController.valid(c, sheet,
                    new ClaimController.ClaimRequest(raw, "", "", null)).amount();
            LocalDate today = SheetController.today(c, sheet);
            String user = Audit.user(ctx);
            List<ClaimController.Edited> edited;
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE plan SET amount = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setBigDecimal(1, amount);
                    ps.setLong(2, planId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan_change (sheet_id, plan_id, changed_on, amount, by_user) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, planId);
                    ps.setDate(3, Date.valueOf(today));
                    ps.setBigDecimal(4, amount);
                    ps.setString(5, user);
                    ps.executeUpdate();
                }
                edited = ClaimController.editDraftAmounts(c, user, planClaims(c, planId), amount);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            Audit.change("PLAN_CHANGED", sheet, user, "name=" + personName(c, sheet, plan.personId()),
                    "start=" + plan.start(), "amount=" + ClaimController.money(amount));
            for (ClaimController.Edited e : edited) {
                ClaimController.audit("CLAIM_EDITED", e.sheet(), user, e.person(), e.claim(), e.number());
            }
            ctx.json(plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst().orElseThrow());
        }
    }

    /** The ids of the claims the plan has made, oldest first. */
    private static List<Long> planClaims(Connection c, long planId) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id FROM plan_claim WHERE plan_id = ? ORDER BY claim_date, id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    private static List<Change> changes(Connection c, long planId) throws SQLException {
        List<Change> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT changed_on, amount FROM plan_change WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Change(rs.getDate(1).toLocalDate().toString(),
                            ClaimController.money(rs.getBigDecimal(2))));
                }
            }
        }
        return out;
    }

    private static List<Pause> pauses(Connection c, long planId) throws SQLException {
        List<Pause> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT paused_on, resumed_on FROM plan_pause WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date until = rs.getDate(2);
                    out.add(new Pause(rs.getDate(1).toLocalDate().toString(),
                            until == null ? null : until.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    private static long insertClaim(Connection c, String sheet, String user, long personId, ClaimController.Valid v,
            LocalDate dueBy, boolean lateEntry) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, v.amount());
            ps.setDate(4, Date.valueOf(v.date()));
            ps.setString(5, v.note());
            ps.setDate(6, Date.valueOf(dueBy));
            ps.setBoolean(7, lateEntry);
            ps.setInt(8, ClaimController.termsFor(c, sheet, personId, v.date()));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                ClaimController.logStatus(c, sheet, id, user);
                return id;
            }
        }
    }

    private static boolean hasMade(Connection c, long planId, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM plan_claim WHERE plan_id = ? AND claim_date = ?")) {
            ps.setLong(1, planId);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's plans of people still on it, in the order they were added. */
    static List<Plan> plans(Connection c, String sheet) throws SQLException {
        List<Plan> out = new ArrayList<>();
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pl.id, pl.person_id, pl.amount, pl.start_date, pl.every_days, pl.month_day, pl.end_date,"
                        + " (SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = pl.id), pl.target_sheet"
                        + " FROM plan pl JOIN person p ON p.id = pl.person_id AND p.sheet_id = pl.sheet_id"
                        + " WHERE pl.sheet_id = ? ORDER BY pl.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)),
                            rs.getDate(4).toLocalDate().toString(), rs.getObject(5, Integer.class),
                            rs.getObject(6, Integer.class), rs.getDate(7).toLocalDate().toString(), rs.getInt(8), today,
                            pauses(c, rs.getLong(1)), changes(c, rs.getLong(1)), rs.getString(9)));
                }
            }
        }
        return out;
    }

    /** The id of the person on the sheet whose name is {@code name} (compared as names are); null when none. */
    private static Long personNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** Whether {@code target} is one of the sheet's descendants (its parent, or its parent's, and so on, is the sheet). */
    private static boolean isDescendant(String sheet, String target) throws SQLException {
        try (Connection p = Database.primary().getConnection()) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String at = SettingsController.parent(p, target); at != null && seen.add(at);
                    at = SettingsController.parent(p, at)) {
                if (at.equals(sheet)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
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

    private static LocalDate date(String raw, String what) {
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the plan's " + what + " date as YYYY-MM-DD.");
        }
    }
}
