package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount, a start date, every N days or a day of the month, and an end date. Generating makes, for
 * every plan on the sheet in the order added, a DRAFT claim with the plan's amount for each plan
 * date (the start, then every N days; or the day in every month) up to the end and the sheet's today that has none yet, dated
 * that day with an empty note, by every rule of the claim form. A date the form refuses is skipped,
 * and tried again by the next generate.
 */
public final class PlanController {

    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private PlanController() {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/plans with body {"amount", "start", "every", "day", "end", "sheet"}:
     * adds a plan (a blank start is the sheet's today). Refused (400) for an amount the claim form
     * would refuse, an interval that is not a whole number of at least 1, a day of the month (given
     * instead of an interval) that is not a whole number from 1 to 31, both given, or an end before
     * the start, or a sheet (optional: the descendant the claims are generated on) that is not one
     * of the sheet's descendants.
     * Writes PLAN_ADDED. Returns the sheet's plans.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PlanRequest req = ctx.bodyAsClass(PlanRequest.class);
        if (req == null) {
            throw new BadRequestResponse("a plan needs an amount, a start, an interval and an end");
        }
        ClaimController.ClaimRequest asClaim = new ClaimController.ClaimRequest(req.amount(), null, null, null);
        BigDecimal amount = ClaimController.signedAmount(asClaim);
        ClaimController.corrects(asClaim, amount); // a negative amount without a claim it corrects is refused
        String everyText = req.every() == null ? "" : req.every().trim();
        String dayText = req.day() == null ? "" : req.day().trim();
        Integer every = null;
        Integer day = null;
        if (!dayText.isEmpty()) {
            if (!everyText.isEmpty()) {
                throw new BadRequestResponse("a plan runs either every N days or on a day of the month, not both");
            }
            if (!EVERY.matcher(dayText).matches() || Integer.parseInt(dayText) < 1 || Integer.parseInt(dayText) > 31) {
                throw new BadRequestResponse("the day of the month must be a whole number from 1 to 31");
            }
            day = Integer.parseInt(dayText);
        } else {
            if (!EVERY.matcher(everyText).matches() || Integer.parseInt(everyText) < 1) {
                throw new BadRequestResponse("every must be a whole number of days, at least 1");
            }
            every = Integer.parseInt(everyText);
        }
        LocalDate end = SheetController.parseDate(req.end());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            LocalDate start = req.start() == null || req.start().isBlank() ? today : SheetController.parseDate(req.start());
            if (end.isBefore(start)) {
                throw new BadRequestResponse("a plan cannot end before it starts");
            }
            String name = ClaimController.personName(c, sheet, personId); // 404 when no such person
            String target = req.sheet() == null || req.sheet().isBlank() ? null : req.sheet().trim();
            if (target != null && !descendants(c, sheet).contains(target)) {
                throw new BadRequestResponse("a plan's sheet must be one of the sheet's descendants");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date, target_sheet) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, every);
                ps.setObject(6, day);
                ps.setDate(7, Date.valueOf(end));
                ps.setString(8, target);
                ps.executeUpdate();
            }
            String schedule = day != null ? "day" : "every";
            String scheduleValue = String.valueOf(day != null ? day : every);
            List<String> fields = new ArrayList<>(List.of("name", name, "amount", amount.toPlainString(),
                    "start", start.toString(), schedule, scheduleValue, "end", end.toString()));
            if (target != null) {
                fields.add("sheet");
                fields.add(target);
            }
            Audit.commit(c, Audit.line("PLAN_ADDED", sheet, user, fields.toArray(String[]::new)));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/plans/generate: makes the plans' claims due by the sheet's today, each
     * committed and written (CLAIM_ADDED) on its own. Returns {made, plans, people}.
     */
    public static void generate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        int made = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            for (Plan plan : bySheet(c, sheet)) {
                LocalDate end = LocalDate.parse(plan.end());
                LocalDate last = end.isBefore(today) ? end : today;
                String onSheet = plan.sheet() == null ? sheet : plan.sheet();
                Long onPerson = plan.personId();
                if (plan.sheet() != null) {
                    onPerson = namesake(c, sheet, plan.personId(), plan.sheet());
                    if (onPerson == null) {
                        continue; // no person of the same name on that sheet: nothing to make
                    }
                }
                for (LocalDate day : plan.dates(last)) {
                    if (plan.skipped(day) || madeOn(c, plan.id(), day)) {
                        continue;
                    }
                    if (make(sheet, onSheet, onPerson, user, plan, day)) {
                        made++;
                    }
                }
            }
            ctx.json(new Generated(made, bySheet(c, sheet), PersonController.list(c, sheet)));
        }
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/pause: pauses the plan from the sheet's today. Refused
     * (400) when it is already paused. Writes PLAN_PAUSED. Returns the sheet's plans.
     */
    public static void pause(Context ctx) throws SQLException {
        setPaused(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/resume: resumes a paused plan from the sheet's today.
     * Refused (400) when it is not paused. Writes PLAN_RESUMED. Returns the sheet's plans.
     */
    public static void resume(Context ctx) throws SQLException {
        setPaused(ctx, false);
    }

    private static void setPaused(Context ctx, boolean pause) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
                long personId;
                String start;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, start_date FROM claim_plan WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, planId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new io.javalin.http.NotFoundResponse("no such plan");
                        }
                        personId = rs.getLong(1);
                        start = rs.getDate(2).toLocalDate().toString();
                    }
                }
                boolean paused;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM claim_plan_pause WHERE plan_id = ? AND resumed_on IS NULL")) {
                    ps.setLong(1, planId);
                    try (ResultSet rs = ps.executeQuery()) {
                        paused = rs.next();
                    }
                }
                if (pause == paused) {
                    throw new BadRequestResponse(pause ? "the plan is already paused" : "the plan is not paused");
                }
                String name = ClaimController.personName(c, sheet, personId);
                String sql = pause
                        ? "INSERT INTO claim_plan_pause (sheet_id, plan_id, paused_on) VALUES (?, ?, ?)"
                        : "UPDATE claim_plan_pause SET resumed_on = ? WHERE sheet_id = ? AND plan_id = ? AND resumed_on IS NULL";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    if (pause) {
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
                Audit.commit(c, Audit.line(pause ? "PLAN_PAUSED" : "PLAN_RESUMED", sheet, user,
                        "name", name, "start", start));
                ctx.json(bySheet(c, sheet));
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/amount with body {"amount"}: changes the plan's amount from
     * the sheet's today; the claims it made that are still DRAFT take it (each edited as the
     * claim form would, writing CLAIM_EDITED), the others keep theirs. Refused (400) for an amount the claim form
     * would refuse. Writes PLAN_CHANGED. Returns {plans, people}: the sheet's plans and people.
     */
    public static void changeAmount(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        AmountRequest req = ctx.bodyAsClass(AmountRequest.class);
        if (req == null) {
            throw new BadRequestResponse("a plan change needs an amount");
        }
        ClaimController.ClaimRequest asClaim = new ClaimController.ClaimRequest(req.amount(), null, null, null);
        BigDecimal amount = ClaimController.signedAmount(asClaim);
        ClaimController.corrects(asClaim, amount); // a negative amount without a claim it corrects is refused
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
                long personId;
                String start;
                String onSheet;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, start_date, target_sheet FROM claim_plan WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, planId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new io.javalin.http.NotFoundResponse("no such plan");
                        }
                        personId = rs.getLong(1);
                        start = rs.getDate(2).toLocalDate().toString();
                        onSheet = rs.getString(3) == null ? sheet : rs.getString(3);
                    }
                }
                String name = ClaimController.personName(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim_plan SET amount = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setBigDecimal(1, amount);
                    ps.setLong(2, planId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_plan_change (sheet_id, plan_id, changed_on, amount) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, planId);
                    ps.setDate(3, Date.valueOf(today));
                    ps.setBigDecimal(4, amount);
                    ps.executeUpdate();
                }
                Audit.commit(c, Audit.line("PLAN_CHANGED", sheet, user,
                        "name", name, "start", start, "amount", amount.toPlainString()));
                // The plan's claims still DRAFT take the new amount, each edited as the claim form would.
                for (long claimId : made(c, planId)) {
                    ClaimController.editAmount(onSheet, user, claimId, amount);
                }
                ctx.json(new Changed(bySheet(c, sheet), PersonController.list(c, sheet)));
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Makes the plan's claim for the day; false (writing nothing) when the claim form refuses it. */
    private static boolean make(String sheet, String onSheet, long onPerson, String user, Plan plan, LocalDate day)
            throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                ClaimController.add(c, onSheet, user, onPerson,
                        new ClaimController.ClaimRequest(plan.amount(), day.toString(), "", null),
                        (tx, claimId) -> {
                            try (PreparedStatement ps = tx.prepareStatement(
                                    "INSERT INTO claim_plan_made (sheet_id, plan_id, plan_date, claim_id) VALUES (?, ?, ?, ?)")) {
                                ps.setString(1, sheet);
                                ps.setLong(2, plan.id());
                                ps.setDate(3, Date.valueOf(day));
                                ps.setLong(4, claimId);
                                ps.executeUpdate();
                            }
                        });
                return true;
            } catch (HttpResponseException e) {
                c.rollback();
                return false;
            } catch (SQLException e) {
                c.rollback();
                // Another generate made this date's claim first.
                if ("23505".equals(e.getSQLState())) {
                    return false;
                }
                throw e;
            }
        }
    }

    /** The sheet's descendants: its children, theirs, and so on (the sheet itself left out). */
    private static java.util.Set<String> descendants(Connection c, String sheet) throws SQLException {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        java.util.Deque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        while (!todo.isEmpty()) {
            String at = todo.poll();
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
                ps.setString(1, at);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (!child.equals(sheet) && out.add(child)) {
                            todo.add(child);
                        }
                    }
                }
            }
        }
        return out;
    }

    /** The id of the person on {@code target} with the same name as the sheet's person; null when none. */
    private static Long namesake(Connection c, String sheet, long personId, String target) throws SQLException {
        String name = ClaimController.personName(c, sheet, personId);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name = ? ORDER BY position, id")) {
            ps.setString(1, target);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** The ids of the claims the plan has made, in the order of their plan dates. */
    private static List<Long> made(Connection c, long planId) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id FROM claim_plan_made WHERE plan_id = ? ORDER BY plan_date, claim_id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    private static boolean madeOn(Connection c, long planId, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim_plan_made WHERE plan_id = ? AND plan_date = ?")) {
            ps.setLong(1, planId);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's plans, in the order added, each with how many claims it has made. */
    public static List<Plan> bySheet(Connection c, String sheet) throws SQLException {
        List<Plan> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.end_date, "
                        + "p.month_day, p.target_sheet, "
                        + "(SELECT COUNT(*) FROM claim_plan_made m WHERE m.plan_id = p.id) "
                        + "FROM claim_plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            java.util.Map<Long, List<Pause>> pauses = pauses(c, sheet);
            java.util.Map<Long, List<Change>> changes = changes(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Pause> ps2 = pauses.getOrDefault(rs.getLong(1), List.of());
                    boolean paused = ps2.stream().anyMatch(x -> x.resumed() == null);
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getObject(5, Integer.class),
                            rs.getObject(7, Integer.class), rs.getDate(6).toLocalDate().toString(), rs.getInt(9),
                            rs.getString(8), paused, ps2, changes.getOrDefault(rs.getLong(1), List.of())));
                }
            }
        }
        return out;
    }

    /** The sheet's plans' pauses, by plan, in the order made. */
    private static java.util.Map<Long, List<Pause>> pauses(Connection c, String sheet) throws SQLException {
        java.util.Map<Long, List<Pause>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT plan_id, paused_on, resumed_on FROM claim_plan_pause WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date resumed = rs.getDate(3);
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Pause(
                            rs.getDate(2).toLocalDate().toString(), resumed == null ? null : resumed.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** The sheet's plans' amount changes, by plan, oldest first. */
    private static java.util.Map<Long, List<Change>> changes(Connection c, String sheet) throws SQLException {
        java.util.Map<Long, List<Change>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT plan_id, changed_on, amount FROM claim_plan_change WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Change(
                            rs.getDate(2).toLocalDate().toString(), rs.getBigDecimal(3).toPlainString()));
                }
            }
        }
        return out;
    }

    /**
     * A plan: its person, amount (two decimals), start, either an interval in days ({@code every})
     * or a day of the month ({@code day}, the other null), end, claims made, pauses and amount changes
     * (oldest first; {@code amount} is the one in force now).
     */
    public record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end, int generated,
            String sheet, boolean paused, List<Pause> pauses, List<Change> changes) {

        /** Whether the date falls in a pause: on or after its pause day and before its resume day. */
        boolean skipped(LocalDate d) {
            String iso = d.toString();
            for (Pause p : pauses) {
                if (iso.compareTo(p.paused()) >= 0 && (p.resumed() == null || iso.compareTo(p.resumed()) < 0)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * The plan's dates up to and including {@code last}, in order: the start then every N days,
         * or the day of the month in every month from the start's month (a day beyond the month's
         * length falling on its last day), dates before the start left out.
         */
        List<LocalDate> dates(LocalDate last) {
            List<LocalDate> out = new ArrayList<>();
            LocalDate from = LocalDate.parse(start);
            if (day == null) {
                for (LocalDate d = from; !d.isAfter(last); d = d.plusDays(every)) {
                    out.add(d);
                }
                return out;
            }
            for (YearMonth m = YearMonth.from(from); !m.atDay(1).isAfter(last); m = m.plusMonths(1)) {
                LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
                if (!d.isBefore(from) && !d.isAfter(last)) {
                    out.add(d);
                }
            }
            return out;
        }
    }

    /** A plan's pause: the day it was paused and the day it was resumed (null while paused), yyyy-MM-dd. */
    public record Pause(String paused, String resumed) {
    }

    /** A plan's amount change: the sheet's today it was made on (yyyy-MM-dd) and the new amount. */
    public record Change(String date, String amount) {
    }

    /** Body of a plan amount change. */
    public record AmountRequest(String amount) {
    }

    /** Body of a plan add. */
    public record PlanRequest(String amount, String start, String every, String day, String end, String sheet) {
    }

    /** The result of an amount change: the sheet's plans, and its people with their claims as now stored. */
    public record Changed(List<Plan> plans, List<PersonController.Person> people) {
    }

    /** The result of a generate: how many claims were made, and the sheet's plans and people as stored. */
    public record Generated(int made, List<Plan> plans, List<PersonController.Person> people) {
    }
}
