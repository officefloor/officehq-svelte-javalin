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

/**
 * A person's plans: an amount (as a claim's, 0.00 or more with up to two decimals), a start date,
 * either every N days (a whole number, at least 1) or monthly on a day of the month (1 to 31), and an
 * end date (not before the start); anything else is
 * refused (400, 422 for an end before the start) and writes nothing (PLAN_ADDED otherwise).
 *
 * <p>Generating ({@link #generate}) goes through every plan on the sheet in the order they were added
 * and, for each of its plan dates (the start, then every N days; or, monthly, that day in every month
 * from the start's month, a day beyond the month's length falling on its last day, dates before the
 * start left out) up to its end and the sheet's today
 * that it has made no claim for yet, adds a DRAFT claim of its amount dated that day with an empty
 * note, by every rule of the claim form (CLAIM_ADDED as the form writes it). A date the form refuses
 * is skipped, and tried again on the next generate.
 *
 * <p>A plan can be paused and resumed (PLAN_PAUSED / PLAN_RESUMED; pausing a paused plan or resuming
 * a running one is refused, 409). A plan date on or after the day it was paused and before the day it
 * was resumed is skipped, not postponed: generate makes nothing for it and its next dates leave it out
 * (a plan still paused has none).
 *
 * <p>A plan's amount can be changed (PLAN_CHANGED; an amount the claim form would refuse is refused,
 * 400): the claims generated from then on are of the new amount; of those already made, each still a
 * DRAFT is edited to it as the claim form would (CLAIM_EDITED; one the form refuses is skipped), and
 * claims in any other status keep theirs. Each
 * listed plan carries its changes, oldest first, as "&lt;date&gt; amount=&lt;amount&gt;".
 *
 * <p>A plan may name one of the sheet's descendants ({@code sheet}; any other sheet is refused, 409;
 * PLAN_ADDED gains sheet=&lt;id&gt; at its end): its claims are then generated on that sheet, for the
 * person there of the same name (none when there is no such person), by that sheet's rules and
 * written in that sheet's audit; the plan still counts what it made.
 *
 * <p>Each listed plan carries its next dates: its first five plan dates after the sheet's today and on
 * or before its end.
 */
public final class PlanController {

    private PlanController() {
    }

    record Plan(long id, long personId, String amount, String start, Integer every, Integer day, String end, int generated,
            List<String> nextDates, boolean paused, List<String> changes, String sheet) {
    }

    /** A plan's amount changes, oldest first, each as "<date> amount=<amount>". */
    private static List<String> changes(Connection c, long planId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT changed_on, amount FROM plan_change WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getDate(1).toLocalDate() + " amount=" + ClaimController.money(rs.getBigDecimal(2)));
                }
            }
        }
        return out;
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/amount {amount} — change a plan's amount (as a claim's;
     * 400 otherwise). Claims generated from then on are of the new amount; those already made that
     * are still DRAFT are edited to it (PLAN_CHANGED, then CLAIM_EDITED for each), others keep theirs.
     */
    public static void changeAmount(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        BigDecimal amount = ClaimController.amount(body.get("amount"));
        Plan plan = Database.transaction(c -> {
            long personId;
            LocalDate start;
            try (PreparedStatement ps = c.prepareStatement("SELECT person_id, start_date FROM plan WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, planId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new io.javalin.http.NotFoundResponse("no such plan");
                    }
                    personId = rs.getLong(1);
                    start = rs.getDate(2).toLocalDate();
                }
            }
            LocalDate today = SheetController.today(c, sheet);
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
            String person = PersonController.find(c, sheet, personId).name();
            List<String> lines = new ArrayList<>();
            lines.add(Audit.change("PLAN_CHANGED", sheet, user,
                    "name=" + person, "start=" + start, "amount=" + ClaimController.money(amount)));
            lines.addAll(editDrafts(c, sheet, user, planId, amount));
            Audit.recordAndCommit(c, lines);
            return plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst().orElseThrow();
        });
        ctx.json(plan);
    }

    /**
     * Edit each DRAFT the plan generated (on whichever sheet it was made) to {@code amount}, oldest
     * plan date first, as the claim form's amount edit would (CLAIM_EDITED, then that sheet's rollup
     * lines). A DRAFT already of that amount is left as it is, and one the form refuses to edit is
     * skipped; claims in any other status keep theirs. Answers the audit lines, not yet written.
     */
    private static List<String> editDrafts(Connection c, String sheet, String user, long planId, BigDecimal amount)
            throws SQLException {
        List<Map.Entry<String, Long>> drafts = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.sheet_id, k.claim_id FROM plan_claim k JOIN plan p ON p.id = k.plan_id "
                        + "JOIN claim c ON c.id = k.claim_id "
                        + "WHERE k.plan_id = ? AND p.sheet_id = ? AND c.status = 'DRAFT' AND c.amount <> ? "
                        + "ORDER BY k.plan_date, k.claim_id")) {
            ps.setLong(1, planId);
            ps.setString(2, sheet);
            ps.setBigDecimal(3, amount);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    drafts.add(Map.entry(rs.getString(1), rs.getLong(2)));
                }
            }
        }
        Map<String, Rollup.Snapshot> before = new java.util.LinkedHashMap<>();
        Map<String, List<String>> edited = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Long> d : drafts) {
            String on = d.getKey();
            if (!before.containsKey(on)) {
                before.put(on, Rollup.before(c, on));
                edited.put(on, new ArrayList<>());
            }
            Savepoint sp = c.setSavepoint();
            try {
                ClaimController.Fields f = ClaimController.withAmount(c, on, d.getValue(), amount.toPlainString());
                ClaimController.Edited e = ClaimController.editOn(c, on, user, d.getValue(), f, false);
                edited.get(on).add(e.line());
                c.releaseSavepoint(sp);
            } catch (HttpResponseException refused) {
                c.rollback(sp);
            }
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : edited.entrySet()) {
            if (!e.getValue().isEmpty()) {
                out.addAll(Rollup.withLines(e.getValue(), c, e.getKey(), user, before.get(e.getKey())));
            }
        }
        return out;
    }

    /** A pause: from {@code from} (inclusive) to {@code to} (exclusive; null while still paused). */
    record Pause(LocalDate from, LocalDate to) {

        boolean skips(LocalDate d) {
            return !d.isBefore(from) && (to == null || d.isBefore(to));
        }
    }

    static boolean skipped(List<Pause> pauses, LocalDate d) {
        for (Pause p : pauses) {
            if (p.skips(d)) {
                return true;
            }
        }
        return false;
    }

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

    /** POST /api/sheets/{id}/plans/{planId}/pause — pause a running plan (409 when already paused). */
    public static void pause(Context ctx) throws SQLException {
        setPaused(ctx, true);
    }

    /** POST /api/sheets/{id}/plans/{planId}/resume — resume a paused plan (409 when it is running). */
    public static void resume(Context ctx) throws SQLException {
        setPaused(ctx, false);
    }

    private static void setPaused(Context ctx, boolean pause) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long planId = ctx.pathParamAsClass("planId", Long.class).get();
        Plan plan = Database.transaction(c -> {
            long personId;
            LocalDate start;
            try (PreparedStatement ps = c.prepareStatement("SELECT person_id, start_date FROM plan WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, planId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new io.javalin.http.NotFoundResponse("no such plan");
                    }
                    personId = rs.getLong(1);
                    start = rs.getDate(2).toLocalDate();
                }
            }
            List<Pause> pauses = pauses(c, planId);
            boolean paused = !pauses.isEmpty() && pauses.get(pauses.size() - 1).to() == null;
            if (paused == pause) {
                throw new io.javalin.http.ConflictResponse(pause ? "the plan is already paused" : "the plan is not paused");
            }
            LocalDate today = SheetController.today(c, sheet);
            String sql = pause
                    ? "INSERT INTO plan_pause (sheet_id, plan_id, paused_on) VALUES (?, ?, ?)"
                    : "UPDATE plan_pause SET resumed_on = ? WHERE sheet_id = ? AND plan_id = ? AND resumed_on IS NULL";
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
            String person = PersonController.find(c, sheet, personId).name();
            Audit.recordAndCommit(c, Audit.change(pause ? "PLAN_PAUSED" : "PLAN_RESUMED", sheet, user,
                    "name=" + person, "start=" + start));
            return plans(c, sheet).stream().filter(p -> p.id() == planId).findFirst().orElseThrow();
        });
        ctx.json(plan);
    }

    /** GET /api/sheets/{id}/plans — every plan on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(plans(c, sheet));
        }
    }

    private static List<Plan> plans(Connection c, String sheet) throws SQLException {
        List<Plan> out = new ArrayList<>();
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.month_day, p.end_date, "
                        + "(SELECT COUNT(*) FROM plan_claim k WHERE k.plan_id = p.id), p.target_sheet "
                        + "FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate start = rs.getDate(4).toLocalDate();
                    Integer every = rs.getObject(5, Integer.class);
                    Integer day = rs.getObject(6, Integer.class);
                    LocalDate end = rs.getDate(7).toLocalDate();
                    List<Pause> pauses = pauses(c, rs.getLong(1));
                    boolean paused = !pauses.isEmpty() && pauses.get(pauses.size() - 1).to() == null;
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)),
                            start.toString(), every, day, end.toString(), rs.getInt(8),
                            paused ? List.of() : nextDates(start, every, day, end, today, pauses), paused,
                            changes(c, rs.getLong(1)), rs.getString(9)));
                }
            }
        }
        return out;
    }

    /** POST /api/sheets/{id}/people/{personId}/plans {amount, start, every | day, end} — add a plan. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        BigDecimal amount = ClaimController.amount(body.get("amount"));
        LocalDate start = date(body.get("start"), "start");
        LocalDate end = date(body.get("end"), "end");
        String everyText = text(body.get("every"));
        String dayText = text(body.get("day"));
        if (everyText.isEmpty() == dayText.isEmpty()) {
            throw new BadRequestResponse("give either every N days or a day of the month");
        }
        Integer every = everyText.isEmpty() ? null : every(everyText);
        Integer day = dayText.isEmpty() ? null : day(dayText);
        String target = text(body.get("sheet"));
        if (end.isBefore(start)) {
            throw new HttpResponseException(422, "the end date is before the start date");
        }
        Plan plan = Database.transaction(c -> {
            PersonController.Person person = PersonController.find(c, sheet, personId);
            if (!target.isEmpty() && !ConsolidatedController.descendants(c, sheet).contains(target)) {
                throw new HttpResponseException(409, "sheet " + target + " is not a descendant of this sheet");
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, month_day, end_date, target_sheet) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setObject(5, every, java.sql.Types.INTEGER);
                ps.setObject(6, day, java.sql.Types.INTEGER);
                ps.setDate(7, Date.valueOf(end));
                ps.setString(8, target.isEmpty() ? null : target);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            List<String> fields = new ArrayList<>(List.of("name=" + person.name(),
                    "amount=" + ClaimController.money(amount), "start=" + start, every != null ? "every=" + every : "day=" + day, "end=" + end));
            if (!target.isEmpty()) {
                fields.add("sheet=" + target);
            }
            Audit.recordAndCommit(c, Audit.change("PLAN_ADDED", sheet, user, fields.toArray(String[]::new)));
            return new Plan(id, personId, ClaimController.money(amount), start.toString(), every, day, end.toString(), 0,
                    nextDates(start, every, day, end, SheetController.today(c, sheet), List.of()), false, List.of(),
                    target.isEmpty() ? null : target);
        });
        ctx.status(201).json(plan);
    }

    /**
     * POST /api/sheets/{id}/plans/generate — make the plans' due claims: {made}. A plan naming a
     * descendant sheet makes its claims there, for the person of its person's name on that sheet (none
     * when there is no such person), by that sheet's rules and written in that sheet's audit; its dates
     * run up to this sheet's today.
     */
    public static void generate(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        int made = Database.transaction(c -> {
            Map<String, Rollup.Snapshot> before = new java.util.LinkedHashMap<>();
            before.put(sheet, Rollup.before(c, sheet));
            Map<String, List<String>> lines = new java.util.LinkedHashMap<>();
            lines.put(sheet, new ArrayList<>());
            LocalDate today = SheetController.today(c, sheet);
            int count = 0;
            // A viewer's generate goes through with every plan date refused: it makes nothing.
            List<Plan> due = SettingsController.isViewer(c, sheet, user) ? List.of() : plans(c, sheet);
            for (Plan plan : due) {
                String on = plan.sheet() == null ? sheet : plan.sheet();
                Long personId = plan.personId();
                String person;
                if (on.equals(sheet)) {
                    person = PersonController.find(c, sheet, personId).name();
                } else {
                    if (!ConsolidatedController.descendants(c, sheet).contains(on)
                            || SettingsController.isViewer(c, on, user)) {
                        continue;
                    }
                    person = PersonController.find(c, sheet, personId).name();
                    personId = personNamed(c, on, person);
                    if (personId == null) {
                        continue;
                    }
                    person = PersonController.find(c, on, personId).name();
                    if (!before.containsKey(on)) {
                        before.put(on, Rollup.before(c, on));
                        lines.put(on, new ArrayList<>());
                    }
                }
                Set<LocalDate> done = madeDates(c, plan.id());
                List<Pause> pauses = pauses(c, plan.id());
                LocalDate start = LocalDate.parse(plan.start());
                LocalDate last = LocalDate.parse(plan.end());
                if (today.isBefore(last)) {
                    last = today;
                }
                for (LocalDate d : dates(plan, start, last)) {
                    if (done.contains(d) || skipped(pauses, d)) {
                        continue;
                    }
                    Savepoint sp = c.setSavepoint();
                    try {
                        ClaimController.Fields f = new ClaimController.Fields(new BigDecimal(plan.amount()), d, "");
                        ClaimController.refuseUnlessCorrects(c, on, personId, f);
                        ClaimController.Claim added = ClaimController.insert(c, on, user, personId, f);
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO plan_claim (sheet_id, plan_id, plan_date, claim_id) VALUES (?, ?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setLong(2, plan.id());
                            ps.setDate(3, Date.valueOf(d));
                            ps.setLong(4, added.id());
                            ps.executeUpdate();
                        }
                        lines.get(on).addAll(ClaimController.addedLines(f, added, on, user, person));
                        c.releaseSavepoint(sp);
                        count++;
                    } catch (HttpResponseException refused) {
                        c.rollback(sp);
                    }
                }
            }
            List<String> all = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : lines.entrySet()) {
                all.addAll(Rollup.withLines(e.getValue(), c, e.getKey(), user, before.get(e.getKey())));
            }
            Audit.recordAndCommit(c, all);
            return count;
        });
        ctx.json(Map.of("made", made));
    }

    /** The person of the name (compared without regard to case, as names are unique) on the sheet; null when there is none. */
    private static Long personNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?) ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static final int NEXT_DATES = 5;

    /** The first five plan dates after {@code today} and on or before the end, not skipped by a pause, in order. */
    static List<String> nextDates(LocalDate start, Integer every, Integer day, LocalDate end, LocalDate today, List<Pause> pauses) {
        List<String> out = new ArrayList<>();
        if (every != null) {
            LocalDate d = start;
            if (!d.isAfter(today)) {
                long steps = java.time.temporal.ChronoUnit.DAYS.between(start, today) / every + 1;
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

    /** A plan's dates from its start up to {@code last}, in order. */
    private static List<LocalDate> dates(Plan plan, LocalDate start, LocalDate last) {
        List<LocalDate> out = new ArrayList<>();
        if (plan.every() != null) {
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

    /** A merged person's plans become the other's. */
    static void move(Connection c, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE plan SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.executeUpdate();
        }
    }

    /** A person's plans are dropped (the person leaves the sheet). */
    static void drop(Connection c, long personId) throws SQLException {
        for (String sql : List.of(
                "DELETE FROM plan_claim WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan_pause WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan_change WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan WHERE person_id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, personId);
                ps.executeUpdate();
            }
        }
    }

    private static LocalDate date(Object raw, String name) {
        String text = raw == null ? "" : raw.toString().trim();
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(name + " must be a date (yyyy-mm-dd)");
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : raw.toString().trim();
    }

    private static int day(String text) {
        if (!text.matches("\\d{1,2}")) {
            throw new BadRequestResponse("day must be a day of the month, 1 to 31");
        }
        int n = Integer.parseInt(text);
        if (n < 1 || n > 31) {
            throw new BadRequestResponse("day must be a day of the month, 1 to 31");
        }
        return n;
    }

    private static int every(String text) {
        if (!text.matches("\\d{1,6}")) {
            throw new BadRequestResponse("every must be a whole number of days, at least 1");
        }
        int n = Integer.parseInt(text);
        if (n < 1) {
            throw new BadRequestResponse("every must be a whole number of days, at least 1");
        }
        return n;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
