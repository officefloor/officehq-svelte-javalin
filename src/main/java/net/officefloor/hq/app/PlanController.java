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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A person's plans: an amount (as a claim's, 0.00 or more with up to two decimals), a start date,
 * every N days (a whole number, at least 1) and an end date (not before the start); anything else is
 * refused (400, 422 for an end before the start) and writes nothing (PLAN_ADDED otherwise).
 *
 * <p>Generating ({@link #generate}) goes through every plan on the sheet in the order they were added
 * and, for each of its plan dates (the start, then every N days) up to its end and the sheet's today
 * that it has made no claim for yet, adds a DRAFT claim of its amount dated that day with an empty
 * note, by every rule of the claim form (CLAIM_ADDED as the form writes it). A date the form refuses
 * is skipped, and tried again on the next generate.
 */
public final class PlanController {

    private PlanController() {
    }

    record Plan(long id, long personId, String amount, String start, int every, String end, int generated) {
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
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.end_date, "
                        + "(SELECT COUNT(*) FROM plan_claim k WHERE k.plan_id = p.id) "
                        + "FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)),
                            rs.getDate(4).toLocalDate().toString(), rs.getInt(5),
                            rs.getDate(6).toLocalDate().toString(), rs.getInt(7)));
                }
            }
        }
        return out;
    }

    /** POST /api/sheets/{id}/people/{personId}/plans {amount, start, every, end} — add a plan. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        BigDecimal amount = ClaimController.amount(body.get("amount"));
        LocalDate start = date(body.get("start"), "start");
        LocalDate end = date(body.get("end"), "end");
        int every = every(body.get("every"));
        if (end.isBefore(start)) {
            throw new HttpResponseException(422, "the end date is before the start date");
        }
        Plan plan = Database.transaction(c -> {
            PersonController.Person person = PersonController.find(c, sheet, personId);
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, end_date) VALUES (?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setInt(5, every);
                ps.setDate(6, Date.valueOf(end));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.recordAndCommit(c, Audit.change("PLAN_ADDED", sheet, user, "name=" + person.name(),
                    "amount=" + ClaimController.money(amount), "start=" + start, "every=" + every, "end=" + end));
            return new Plan(id, personId, ClaimController.money(amount), start.toString(), every, end.toString(), 0);
        });
        ctx.status(201).json(plan);
    }

    /** POST /api/sheets/{id}/plans/generate — make the plans' due claims: {made}. */
    public static void generate(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        int made = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            List<String> lines = new ArrayList<>();
            int count = 0;
            for (Plan plan : plans(c, sheet)) {
                Set<LocalDate> done = madeDates(c, plan.id());
                LocalDate start = LocalDate.parse(plan.start());
                LocalDate last = LocalDate.parse(plan.end());
                if (today.isBefore(last)) {
                    last = today;
                }
                for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(plan.every())) {
                    if (done.contains(d)) {
                        continue;
                    }
                    Savepoint sp = c.setSavepoint();
                    try {
                        ClaimController.Fields f = new ClaimController.Fields(new BigDecimal(plan.amount()), d, "");
                        ClaimController.refuseUnlessCorrects(c, sheet, plan.personId(), f);
                        String person = PersonController.find(c, sheet, plan.personId()).name();
                        ClaimController.Claim added = ClaimController.insert(c, sheet, user, plan.personId(), f);
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO plan_claim (sheet_id, plan_id, plan_date, claim_id) VALUES (?, ?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setLong(2, plan.id());
                            ps.setDate(3, Date.valueOf(d));
                            ps.setLong(4, added.id());
                            ps.executeUpdate();
                        }
                        lines.addAll(ClaimController.addedLines(f, added, sheet, user, person));
                        c.releaseSavepoint(sp);
                        count++;
                    } catch (HttpResponseException refused) {
                        c.rollback(sp);
                    }
                }
            }
            Audit.recordAndCommit(c, Rollup.withLines(lines, c, sheet, user, before));
            return count;
        });
        ctx.json(Map.of("made", made));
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

    private static int every(Object raw) {
        String text = raw == null ? "" : raw.toString().trim();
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
