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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's plans: an amount (a number 0.00 or more with up to two decimals), a start date, every N
 * days (a whole number, at least 1) and an end date on or after the start; listed in the order added
 * (PLAN_ADDED). Generating makes, for every plan of the sheet in the order added, a DRAFT claim with
 * the plan's amount and an empty note for each plan date (the start, then every N days) up to the end
 * and the sheet's today that has none yet, dated that day, by the claim form's rules: a date the
 * form refuses is skipped and tried again on the next generate. A plan shows how many claims it has
 * made so far.
 */
public final class PlanController {

    private static final Pattern AMOUNT = Pattern.compile("\\d{1,15}(\\.\\d{1,2})?");
    private static final Pattern EVERY = Pattern.compile("\\d{1,6}");

    private PlanController() {
    }

    record PlanInput(String amount, String start, String every, String end) {
    }

    /** A plan as the client sees it: dates yyyy-mm-dd, generated the claims it has made so far. */
    record Plan(long id, long personId, String amount, String start, int every, String end, int generated) {
    }

    /** GET /api/sheets/{id}/plans -> [plan] in the order added. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(plans(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people/{personId}/plans {amount, start, every, end} -> plan. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PlanInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(PlanInput.class);
        String amountText = in == null || in.amount() == null ? "" : in.amount().trim();
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("amount must be a number 0.00 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        LocalDate start = SheetController.parseDate(in == null ? null : in.start());
        if (start == null) {
            throw new BadRequestResponse("start must be a date yyyy-mm-dd");
        }
        String everyText = in == null || in.every() == null ? "" : in.every().trim();
        if (!EVERY.matcher(everyText).matches() || Integer.parseInt(everyText) < 1) {
            throw new BadRequestResponse("every must be a whole number of days, at least 1");
        }
        int every = Integer.parseInt(everyText);
        LocalDate end = SheetController.parseDate(in == null ? null : in.end());
        if (end == null) {
            throw new BadRequestResponse("end must be a date yyyy-mm-dd");
        }
        if (end.isBefore(start)) {
            throw new BadRequestResponse("the end cannot be before the start");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            long id;
            synchronized (Audit.class) {
                String name = personName(c, sheet, personId);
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
                Audit.record("PLAN_ADDED sheet=" + sheet + " by=" + user + " name=" + name + " amount="
                        + amount.toPlainString() + " start=" + start + " every=" + every + " end=" + end);
            }
            ctx.status(201).json(plans(c, sheet).stream().filter(p -> p.id() == id).findFirst().orElseThrow());
        }
    }

    /** POST /api/sheets/{id}/plans/generate -> {made, plans}: the claims made now, and every plan. */
    public static void generate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        int made = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                for (Plan p : plans(c, sheet)) {
                    LocalDate start = LocalDate.parse(p.start());
                    LocalDate last = LocalDate.parse(p.end());
                    if (today.isBefore(last)) {
                        last = today;
                    }
                    for (LocalDate d = start; !d.isAfter(last); d = d.plusDays(p.every())) {
                        if (has(c, p.id(), d)) {
                            continue;
                        }
                        long claimId;
                        try {
                            claimId = ClaimController.insert(c, user, sheet, p.personId(),
                                    new ClaimController.Valid(new BigDecimal(p.amount()), d, "", null, null));
                        } catch (HttpResponseException refused) {
                            continue; // the claim form refuses this date now: tried again next time
                        }
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO plan_claim (plan_id, plan_date, sheet_id, claim_id) VALUES (?, ?, ?, ?)")) {
                            ps.setLong(1, p.id());
                            ps.setDate(2, Date.valueOf(d));
                            ps.setString(3, sheet);
                            ps.setLong(4, claimId);
                            ps.executeUpdate();
                        }
                        made++;
                    }
                }
            }
            ctx.json(Map.of("made", made, "plans", plans(c, sheet)));
        }
    }

    private static boolean has(Connection c, long planId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM plan_claim WHERE plan_id = ? AND plan_date = ?")) {
            ps.setLong(1, planId);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    static List<Plan> plans(Connection c, String sheet) throws SQLException {
        List<Plan> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.person_id, p.amount, p.start_date, p.every_days, p.end_date,"
                        + " (SELECT COUNT(*) FROM plan_claim pc WHERE pc.plan_id = p.id)"
                        + " FROM plan p WHERE p.sheet_id = ? ORDER BY p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Plan(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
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
                    throw new NotFoundResponse("no such person");
                }
                return rs.getString(1);
            }
        }
    }

    private static String sheetId(Context ctx) {
        return ctx.pathParam("id").trim();
    }
}
