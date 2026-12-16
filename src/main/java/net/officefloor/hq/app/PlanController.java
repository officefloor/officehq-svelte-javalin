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
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount, a start date, every N days and an end date. Generating makes, for
 * every plan on the sheet in the order added, a DRAFT claim with the plan's amount for each plan
 * date (the start, then every N days) up to the end and the sheet's today that has none yet, dated
 * that day with an empty note, by every rule of the claim form. A date the form refuses is skipped,
 * and tried again by the next generate.
 */
public final class PlanController {

    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private PlanController() {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/plans with body {"amount", "start", "every", "end"}:
     * adds a plan (a blank start is the sheet's today). Refused (400) for an amount the claim form
     * would refuse, an interval that is not a whole number of at least 1, or an end before the start.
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
        if (!EVERY.matcher(everyText).matches() || Integer.parseInt(everyText) < 1) {
            throw new BadRequestResponse("every must be a whole number of days, at least 1");
        }
        int every = Integer.parseInt(everyText);
        LocalDate end = SheetController.parseDate(req.end());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            LocalDate start = req.start() == null || req.start().isBlank() ? today : SheetController.parseDate(req.start());
            if (end.isBefore(start)) {
                throw new BadRequestResponse("a plan cannot end before it starts");
            }
            String name = ClaimController.personName(c, sheet, personId); // 404 when no such person
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_plan (sheet_id, person_id, amount, start_date, every_days, end_date) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(start));
                ps.setInt(5, every);
                ps.setDate(6, Date.valueOf(end));
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("PLAN_ADDED", sheet, user, "name", name, "amount", amount.toPlainString(),
                    "start", start.toString(), "every", String.valueOf(every), "end", end.toString()));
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
                for (LocalDate day = LocalDate.parse(plan.start()); !day.isAfter(last); day = day.plusDays(plan.every())) {
                    if (madeOn(c, plan.id(), day)) {
                        continue;
                    }
                    if (make(sheet, user, plan, day)) {
                        made++;
                    }
                }
            }
            ctx.json(new Generated(made, bySheet(c, sheet), PersonController.list(c, sheet)));
        }
    }

    /** Makes the plan's claim for the day; false (writing nothing) when the claim form refuses it. */
    private static boolean make(String sheet, String user, Plan plan, LocalDate day) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                ClaimController.add(c, sheet, user, plan.personId(),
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
                        + "(SELECT COUNT(*) FROM claim_plan_made m WHERE m.plan_id = p.id) "
                        + "FROM claim_plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getInt(5), rs.getDate(6).toLocalDate().toString(), rs.getInt(7)));
                }
            }
        }
        return out;
    }

    /** A plan: its person, amount (two decimals), start, interval in days, end and claims made. */
    public record Plan(long id, long personId, String amount, String start, int every, String end, int generated) {
    }

    /** Body of a plan add. */
    public record PlanRequest(String amount, String start, String every, String end) {
    }

    /** The result of a generate: how many claims were made, and the sheet's plans and people as stored. */
    public record Generated(int made, List<Plan> plans, List<PersonController.Person> people) {
    }
}
