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
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount, a start date, every N days (a whole number, at least 1) and an end
 * date on or after the start. Generating makes, for every plan on the sheet in the order they were
 * added, a DRAFT claim with the plan's amount for every plan date (the start, then every N days) up
 * to the end and the sheet's today that the plan has not made one for yet, dated that day with an
 * empty note, by the claim form's rules: a date the form refuses is skipped, and tried again by the
 * next generate.
 */
public final class PlanController {

    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private PlanController() {
    }

    /** One plan as the screen shows it; {@code generated} is how many claims it has made so far. */
    public record Plan(long id, long personId, String amount, String start, int every, String end, int generated) {
    }

    public record PlanRequest(String amount, String start, String every, String end) {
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
        String endRaw = body == null || body.end() == null ? "" : body.end().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            String person = personName(c, sheet, personId);
            // The amount by the claim form's rules (a plan makes ordinary claims, never corrections).
            BigDecimal amount = ClaimController.valid(c, sheet,
                    new ClaimController.ClaimRequest(amountRaw, "", "", null)).amount();
            LocalDate start = startRaw.isEmpty() ? today : date(startRaw, "start");
            if (!EVERY.matcher(everyRaw).matches() || Integer.parseInt(everyRaw) < 1) {
                throw new BadRequestResponse("Enter every how many days as a whole number of at least 1.");
            }
            int every = Integer.parseInt(everyRaw);
            if (endRaw.isEmpty()) {
                throw new BadRequestResponse("Enter the plan's end date.");
            }
            LocalDate end = date(endRaw, "end");
            if (end.isBefore(start)) {
                throw new BadRequestResponse("The plan's end date is before its start.");
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO plan (sheet_id, person_id, amount, start_date, every_days, end_date, by_user) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setInt(5, every);
                ps.setDate(6, Date.valueOf(end));
                ps.setString(7, Audit.user(ctx));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.change("PLAN_ADDED", sheet, Audit.user(ctx), "name=" + person,
                    "amount=" + ClaimController.money(amount), "start=" + start, "every=" + every, "end=" + end);
            ctx.status(201).json(new Plan(id, personId, ClaimController.money(amount), start.toString(), every,
                    end.toString(), 0));
        }
    }

    /** POST /api/sheets/{id}/plans/generate — answers {@code {"made": n}}. */
    public static void generate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        record Made(String person, ClaimController.Valid claim, boolean lateEntry) {
        }
        List<Made> made = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate today = SheetController.today(c, sheet);
                for (Plan p : plans(c, sheet)) {
                    String person = personName(c, sheet, p.personId());
                    LocalDate last = LocalDate.parse(p.end());
                    if (today.isBefore(last)) {
                        last = today;
                    }
                    for (LocalDate d = LocalDate.parse(p.start()); !d.isAfter(last); d = d.plusDays(p.every())) {
                        if (hasMade(c, p.id(), d)) {
                            continue;
                        }
                        ClaimController.Valid v;
                        LocalDate dueBy;
                        try {
                            v = ClaimController.valid(c, sheet,
                                    new ClaimController.ClaimRequest(p.amount(), d.toString(), "", null));
                            dueBy = ClaimController.dueByFor(c, sheet, p.personId(), v.date());
                            PeriodController.refuseIfClosed(c, sheet, dueBy);
                            PersonController.refuseIfRetired(c, sheet, p.personId(), v.date());
                        } catch (HttpResponseException e) {
                            continue; // refused by the claim form: tried again next time
                        }
                        boolean lateEntry = PeriodController.softClosed(c, sheet, dueBy);
                        long claimId = insertClaim(c, sheet, user, p.personId(), v, dueBy, lateEntry);
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO plan_claim (sheet_id, plan_id, claim_date, claim_id) VALUES (?, ?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setLong(2, p.id());
                            ps.setDate(3, Date.valueOf(d));
                            ps.setLong(4, claimId);
                            ps.executeUpdate();
                        }
                        made.add(new Made(person, v, lateEntry));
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
            ClaimController.addedAudit(sheet, user, m.person(), m.claim());
            if (m.lateEntry()) {
                ClaimController.audit("LATE_ENTRY", sheet, user, m.person(), m.claim(), null);
            }
        }
        ctx.json(Map.of("made", made.size()));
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
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pl.id, pl.person_id, pl.amount, pl.start_date, pl.every_days, pl.end_date,"
                        + " (SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = pl.id)"
                        + " FROM plan pl JOIN person p ON p.id = pl.person_id AND p.sheet_id = pl.sheet_id"
                        + " WHERE pl.sheet_id = ? ORDER BY pl.id")) {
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
