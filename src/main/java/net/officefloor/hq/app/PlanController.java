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
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount, a start date, every N days (or monthly on a day of the month) and an end date. Generating makes, for
 * every plan in the order they were added, a DRAFT claim for each plan date up to the end and the
 * sheet's today that has none yet, by the claim form's rules (a date they refuse is skipped).
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.99");
    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");
    private static final Pattern DAY = Pattern.compile("\\d{1,2}");
    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private PlanController() {
    }

    /** How many next dates a plan shows. */
    private static final int NEXT_DATES = 5;

    /**
     * GET /api/sheets/{id}/plans — every plan on the sheet, in the order added, with how many claims each made
     * and its next dates: the first five plan dates after the sheet's today and on or before the end.
     */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> plans = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                        "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.end_date, p.month_day, "
                                + "(SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = p.id) "
                                + ", p.target_sheet FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Plan p = new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3), rs.getDate(4).toLocalDate(),
                            (Integer) rs.getObject(5), rs.getDate(6).toLocalDate(), (Integer) rs.getObject(7),
                            pauses(c, rs.getLong(1)), rs.getString(9));
                    Map<String, Object> m = plan(p, rs.getInt(8), today);
                    m.put("changes", changes(c, p.id()));
                    plans.add(m);
                }
            }
            }
        }
        ctx.json(plans);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/plans {amount, start, every | day, end, sheet} — adds a plan; a
     * sheet given must be one of this sheet's descendants, on which the plan's claims are then made.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        BigDecimal amount = amount(text(body.get("amount")));
        String everyText = text(body.get("every"));
        String dayText = text(body.get("day"));
        Integer every = null;
        Integer day = null;
        if (!everyText.isEmpty() && !dayText.isEmpty()) {
            throw new BadRequestResponse("Give either every N days or a day of the month, not both");
        }
        if (!dayText.isEmpty()) {
            if (!DAY.matcher(dayText).matches() || Integer.parseInt(dayText) < 1 || Integer.parseInt(dayText) > 31) {
                throw new BadRequestResponse("The day of the month must be a whole number from 1 to 31");
            }
            day = Integer.parseInt(dayText);
        } else {
            if (!EVERY.matcher(everyText).matches() || Integer.parseInt(everyText) < 1) {
                throw new BadRequestResponse("Every must be a whole number of days, at least 1");
            }
            every = Integer.parseInt(everyText);
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String name = personName(c, sheet, personId);
                LocalDate start = date(text(body.get("start")), SheetController.today(c, sheet), "start");
                LocalDate end = date(text(body.get("end")), null, "end");
                if (end.isBefore(start)) {
                    throw new BadRequestResponse("The end must not be before the start");
                }
                String target = text(body.get("sheet"));
                if (!target.isEmpty() && !descendantsOf(c, sheet).contains(target)) {
                    throw new BadRequestResponse("The sheet must be one of this sheet's descendants");
                }
                long id;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, end_date, month_day, target_sheet) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setBigDecimal(3, amount);
                    ps.setDate(4, Date.valueOf(start));
                    ps.setObject(5, every, java.sql.Types.INTEGER);
                    ps.setDate(6, Date.valueOf(end));
                    ps.setObject(7, day, java.sql.Types.INTEGER);
                    ps.setString(8, target.isEmpty() ? null : target);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                List<String> fields = new ArrayList<>(List.of("name=" + name, "amount=" + amount.toPlainString(),
                        "start=" + start, day != null ? "day=" + day : "every=" + every, "end=" + end));
                if (!target.isEmpty()) {
                    fields.add("sheet=" + target);
                }
                Audit.change("PLAN_ADDED", sheet, user, fields.toArray(String[]::new));
                c.commit();
                Map<String, Object> m = plan(new Plan(id, personId, amount, start, every, end, day, List.of(),
                        target.isEmpty() ? null : target), 0, SheetController.today(c, sheet));
                m.put("changes", List.of());
                ctx.json(m);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** A pause: from {@code from} (inclusive) to {@code to} (exclusive); {@code to} is null while still paused. */
    private record Pause(LocalDate from, LocalDate to) {
        boolean covers(LocalDate d) {
            return !d.isBefore(from) && (to == null || d.isBefore(to));
        }
    }

    private record Plan(long id, long personId, BigDecimal amount, LocalDate start, Integer every, LocalDate end, Integer day,
                        List<Pause> pauses, String target) {

        Plan(long id, long personId, BigDecimal amount, LocalDate start, Integer every, LocalDate end, Integer day,
             List<Pause> pauses) {
            this(id, personId, amount, start, every, end, day, pauses, null);
        }

        boolean paused() {
            return pauses.stream().anyMatch(p -> p.to() == null);
        }

        boolean skipped(LocalDate d) {
            return pauses.stream().anyMatch(p -> p.covers(d));
        }

        /** The plan dates up to and including {@code last}, in order. */
        List<LocalDate> dates(LocalDate last) {
            List<LocalDate> out = new ArrayList<>();
            if (day != null) {
                for (YearMonth m = YearMonth.from(start); !m.atDay(1).isAfter(last); m = m.plusMonths(1)) {
                    LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
                    if (!d.isBefore(start) && !d.isAfter(last) && !skipped(d)) {
                        out.add(d);
                    }
                }
            } else {
                for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(every)) {
                    if (!skipped(d)) {
                        out.add(d);
                    }
                }
            }
            return out;
        }

        /** The first {@code limit} plan dates after {@code today} and on or before the end, in order. */
        List<LocalDate> nextDates(LocalDate today, int limit) {
            List<LocalDate> out = new ArrayList<>();
            if (paused()) {
                return out;     // paused and not resumed: every date ahead is skipped
            }
            if (day != null) {
                YearMonth m = YearMonth.from(start.isAfter(today) ? start : today);
                for (; out.size() < limit && !m.atDay(1).isAfter(end); m = m.plusMonths(1)) {
                    LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
                    if (!d.isBefore(start) && d.isAfter(today) && !d.isAfter(end) && !skipped(d)) {
                        out.add(d);
                    }
                }
            } else {
                LocalDate d = start;
                if (!d.isAfter(today)) {
                    long steps = java.time.temporal.ChronoUnit.DAYS.between(start, today) / every + 1;
                    d = start.plusDays(steps * every);
                }
                for (; out.size() < limit && !d.isAfter(end); d = d.plusDays(every)) {
                    if (!skipped(d)) {
                        out.add(d);
                    }
                }
            }
            return out;
        }
    }

    /** POST /api/sheets/{id}/plans/generate — makes the plans' due claims; answers {made}. */
    public static void generate(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate today = SheetController.today(c, sheet);
                List<Plan> plans = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, amount, start_date, every_days, end_date, month_day, target_sheet FROM plan WHERE sheet_id = ? ORDER BY id")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            plans.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3),
                                    rs.getDate(4).toLocalDate(), (Integer) rs.getObject(5), rs.getDate(6).toLocalDate(),
                                    (Integer) rs.getObject(7), pauses(c, rs.getLong(1)), rs.getString(8)));
                        }
                    }
                }
                // Each sheet claims are made on, its figures before the change, in the order first reached.
                Map<String, Rollup.Snapshot> befores = new LinkedHashMap<>();
                befores.put(sheet, Rollup.before(c, sheet));
                int made = 0;
                for (Plan p : plans) {
                    String name;
                    try {
                        name = personName(c, sheet, p.personId());
                    } catch (NotFoundResponse e) {
                        continue;
                    }
                    // A plan naming a descendant claims for the person of the same name there, by its rules.
                    String on = p.target() == null ? sheet : p.target();
                    long personId = p.personId();
                    if (p.target() != null) {
                        Map.Entry<Long, String> there = personNamed(c, on, name);
                        if (there == null) {
                            continue;
                        }
                        personId = there.getKey();
                        name = there.getValue();
                        if (!befores.containsKey(on)) {
                            befores.put(on, Rollup.before(c, on));
                        }
                    }
                    LocalDate last = p.end().isBefore(today) ? p.end() : today;
                    for (LocalDate d : p.dates(last)) {
                        if (hasClaim(c, p.id(), d)) {
                            continue;
                        }
                        ClaimController.Fields f;
                        try {
                            Map<String, Object> input = new HashMap<>();
                            input.put("amount", p.amount().setScale(2).toPlainString());
                            input.put("date", d.toString());
                            input.put("note", "");
                            f = ClaimController.fields(input, c, on);
                            PeriodController.refuseIfClosed(c, on, ClaimController.dueByFor(c, on, personId, f.date()));
                            PersonController.refuseIfRetired(c, on, personId, f.date());
                            ClaimController.refuseBadCorrection(c, on, personId, f);
                            // A viewer may make no claim: like a claim the form refuses, it is skipped.
                            SettingsController.refuseViewer(c, on, user);
                            if (!on.equals(sheet)) {
                                SheetController.refuseArchived(c, on);
                            }
                        } catch (HttpResponseException e) {
                            continue;       // refused by the claim form's rules: tried again next time
                        }
                        Map<String, Object> claim = ClaimController.insert(c, on, user, personId, name, f);
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO plan_claim (sheet_id, plan_id, plan_date, claim_id) VALUES (?, ?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setLong(2, p.id());
                            ps.setDate(3, Date.valueOf(d));
                            ps.setLong(4, ((Number) claim.get("id")).longValue());
                            ps.executeUpdate();
                        }
                        made++;
                    }
                }
                for (Map.Entry<String, Rollup.Snapshot> e : befores.entrySet()) {
                    Rollup.audit(c, e.getKey(), user, e.getValue());
                }
                c.commit();
                ctx.json(Map.of("made", made));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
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
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        long planId;
        try {
            planId = Long.parseLong(ctx.pathParam("planId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such plan");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Plan p = null;
                int generated = 0;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, amount, start_date, every_days, end_date, month_day, "
                                + "(SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = plan.id), target_sheet "
                                + "FROM plan WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, planId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such plan");
                        }
                        p = new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3), rs.getDate(4).toLocalDate(),
                                (Integer) rs.getObject(5), rs.getDate(6).toLocalDate(), (Integer) rs.getObject(7),
                                pauses(c, planId), rs.getString(9));
                        generated = rs.getInt(8);
                    }
                }
                if (on && p.paused()) {
                    throw new BadRequestResponse("The plan is already paused");
                }
                if (!on && !p.paused()) {
                    throw new BadRequestResponse("The plan is not paused");
                }
                String name = personName(c, sheet, p.personId());
                LocalDate today = SheetController.today(c, sheet);
                if (on) {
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
                Audit.change(on ? "PLAN_PAUSED" : "PLAN_RESUMED", sheet, user, "name=" + name, "start=" + p.start());
                c.commit();
                Plan now = new Plan(p.id(), p.personId(), p.amount(), p.start(), p.every(), p.end(), p.day(), pauses(c, planId), p.target());
                Map<String, Object> m = plan(now, generated, today);
                m.put("changes", changes(c, planId));
                ctx.json(m);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/plans/{planId}/amount {amount} — changes the plan's amount from the sheet's
     * today: claims generated from then on take the new amount, and those already generated that are
     * still DRAFT are edited to it; claims in any other status keep theirs.
     */
    public static void changeAmount(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        long planId;
        try {
            planId = Long.parseLong(ctx.pathParam("planId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such plan");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        BigDecimal amount = amount(text(body.get("amount")));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Plan p;
                int generated;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, amount, start_date, every_days, end_date, month_day, "
                                + "(SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = plan.id), target_sheet "
                                + "FROM plan WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, planId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such plan");
                        }
                        p = new Plan(rs.getLong(1), rs.getLong(2), amount, rs.getDate(4).toLocalDate(),
                                (Integer) rs.getObject(5), rs.getDate(6).toLocalDate(), (Integer) rs.getObject(7),
                                pauses(c, planId), rs.getString(9));
                        generated = rs.getInt(8);
                    }
                }
                String name = personName(c, sheet, p.personId());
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
                Audit.change("PLAN_CHANGED", sheet, user, "name=" + name, "start=" + p.start(),
                        "amount=" + amount.toPlainString());
                editDrafts(c, planId, user, amount);
                c.commit();
                Map<String, Object> m = plan(p, generated, today);
                m.put("changes", changes(c, planId));
                ctx.json(m);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Sets the amount of every claim the plan generated that is still DRAFT, in the order they were made,
     * each as the claim editor would (writing CLAIM_EDITED), then the rollup of each sheet touched. A draft
     * the editor would refuse (its period closed, its person retired, its editor open by another user, its
     * amount from its lines) keeps its amount; claims in any other status keep theirs.
     */
    private static void editDrafts(Connection c, long planId, String user, BigDecimal amount) throws SQLException {
        List<Map.Entry<String, Long>> drafts = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.sheet_id, cl.id FROM plan_claim pc JOIN claim cl ON cl.id = pc.claim_id "
                        + "WHERE pc.plan_id = ? AND cl.status = 'DRAFT' ORDER BY cl.id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    drafts.add(Map.entry(rs.getString(1), rs.getLong(2)));
                }
            }
        }
        Map<String, Rollup.Snapshot> befores = new LinkedHashMap<>();
        for (Map.Entry<String, Long> d : drafts) {
            if (!befores.containsKey(d.getKey())) {
                befores.put(d.getKey(), Rollup.before(c, d.getKey()));
            }
            try {
                ClaimController.editAmount(c, d.getKey(), user, d.getValue(), amount, null);
            } catch (HttpResponseException e) {
                // refused by the claim editor's rules (before it writes anything): the draft keeps its amount
            }
        }
        for (Map.Entry<String, Rollup.Snapshot> e : befores.entrySet()) {
            Rollup.audit(c, e.getKey(), user, e.getValue());
        }
    }

    /** A plan amount as entered: required, a figure with up to two decimals, not too large. */
    private static BigDecimal amount(String amountText) {
        if (amountText.isEmpty()) {
            throw new BadRequestResponse("An amount is required");
        }
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount must be a figure with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        if (amount.compareTo(MAX_AMOUNT) > 0) {
            throw new BadRequestResponse("The amount is too large");
        }
        return amount;
    }

    /** A plan's amount changes, oldest first: each {date, amount}. */
    private static List<Map<String, Object>> changes(Connection c, long planId) throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT changed_on, amount FROM plan_change WHERE plan_id = ? ORDER BY id")) {
            ps.setLong(1, planId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("date", rs.getDate(1).toLocalDate().toString());
                    m.put("amount", rs.getBigDecimal(2).setScale(2).toPlainString());
                    out.add(m);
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
                    Date to = rs.getDate(2);
                    out.add(new Pause(rs.getDate(1).toLocalDate(), to == null ? null : to.toLocalDate()));
                }
            }
        }
        return out;
    }

    private static boolean hasClaim(Connection c, long planId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM plan_claim WHERE plan_id = ? AND plan_date = ?")) {
            ps.setLong(1, planId);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static Map<String, Object> plan(Plan p, int generated, LocalDate today) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id());
        m.put("personId", p.personId());
        m.put("amount", p.amount().setScale(2).toPlainString());
        m.put("start", p.start().toString());
        m.put("every", p.every());
        m.put("day", p.day());
        m.put("end", p.end().toString());
        m.put("sheet", p.target());
        m.put("generated", generated);
        m.put("paused", p.paused());
        m.put("nextDates", p.nextDates(today, NEXT_DATES).stream().map(LocalDate::toString).toList());
        return m;
    }

    private static LocalDate date(String value, LocalDate blank, String which) {
        if (value.isEmpty()) {
            if (blank == null) {
                throw new BadRequestResponse("The " + which + " date is required");
            }
            return blank;
        }
        try {
            return LocalDate.parse(value, ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + " date must be yyyy-mm-dd");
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

    /** The id and name of the person of that name (compared as names are) on the sheet, or null when none. */
    private static Map.Entry<Long, String> personNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Map.entry(rs.getLong(1), rs.getString(2)) : null;
            }
        }
    }

    /** The sheet's descendants: its children, their children, and so on (the sheet itself left out). */
    private static java.util.Set<String> descendantsOf(Connection c, String sheet) throws SQLException {
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
            while (!todo.isEmpty()) {
                ps.setString(1, todo.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (!child.equals(sheet) && seen.add(child)) {
                            todo.add(child);
                        }
                    }
                }
            }
        }
        return seen;
    }

    private static String sheet(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty() || text(ctx.header("X-User")).isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return sheet;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
