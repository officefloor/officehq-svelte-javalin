package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A person's statement: records their due-total at that moment and binds each of their claims that
 * counts (see {@link Rollup#COUNTS}; a hold leaves nothing out) to the figure it shows then, late charge (and floor) included, so
 * while bound its late charge no longer follows the sheet's today; a claim already bound keeps its
 * bound figure. Their other claims are unbound (live again).
 */
public final class StatementController {

    private StatementController() {
    }

    /** The person after the statement, and their claims newest first. */
    record Result(PersonController.Person person, List<ClaimController.Claim> claims) {
    }

    /** The body of a statement: the date it is taken as of (blank: now). */
    record StatementInput(String asOf) {
    }

    /** What a statement binds a claim to: whether it counts, its figure (null: none) and n/a. */
    private record Binding(boolean counts, BigDecimal figure, boolean na) {
    }

    /** A statement worked out: each claim's binding by id, the due-total and how many claims counted. */
    private record Outcome(Map<Long, Binding> bindings, String dueTotal, int counted) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement {asOf?} -> {person, claims}. With an as-of
     * date before the sheet's today the statement is worked out on the sheet as it stood at the end
     * of that date ({@link SheetHistory}), that date standing in for today; refused (409) for a date
     * after the sheet's today, or one when the person was not yet on the sheet.
     */
    public static void take(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        StatementInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(StatementInput.class);
        String asOfText = body == null || body.asOf() == null ? "" : body.asOf().trim();
        LocalDate asOf = null;
        if (!asOfText.isEmpty()) {
            asOf = SheetController.parseDate(asOfText);
            if (asOf == null) {
                throw new BadRequestResponse("the as-of date must be a date yyyy-mm-dd");
            }
            if (asOf.isAfter(today)) {
                throw new ConflictResponse("a statement cannot be taken as of a date after the sheet's today");
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                PersonController.Person person = PersonController.find(c, sheet, personId);
                if (person == null) {
                    throw new NotFoundResponse("no such person");
                }
                LocalDate on = asOf == null ? today : asOf;
                Outcome outcome;
                if (on.isBefore(today)) {
                    String schema = SheetHistory.asOf(c, sheet, on);
                    if (schema == null) {
                        throw new ConflictResponse("the person was not on the sheet on that date");
                    }
                    try (Statement st = c.createStatement()) {
                        st.execute("SET SCHEMA " + schema);
                        try {
                            if (!onSheet(c, sheet, personId)) {
                                throw new ConflictResponse("the person was not on the sheet on that date");
                            }
                            outcome = compute(c, sheet, personId, on);
                        } finally {
                            st.execute("SET SCHEMA PUBLIC");
                        }
                    }
                } else {
                    outcome = compute(c, sheet, personId, today);
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    List<Long> ids = new ArrayList<>();
                    try (PreparedStatement read = c.prepareStatement(
                            "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? FOR UPDATE")) {
                        read.setString(1, sheet);
                        read.setLong(2, personId);
                        try (ResultSet rs = read.executeQuery()) {
                            while (rs.next()) {
                                ids.add(rs.getLong(1));
                            }
                        }
                    }
                    try (PreparedStatement bind = c.prepareStatement(
                            "UPDATE claim SET stated = ?, stated_due = ?, stated_na = ? WHERE id = ?")) {
                        for (long id : ids) {
                            // a claim that was not on the sheet then is unstated
                            Binding b = outcome.bindings().getOrDefault(id, new Binding(false, null, false));
                            bind.setBoolean(1, b.counts());
                            bind.setBigDecimal(2, b.figure());
                            bind.setBoolean(3, b.na());
                            bind.setLong(4, id);
                            bind.addBatch();
                        }
                        bind.executeBatch();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO statement (sheet_id, person_id, taken_on, due_total, taken_by) "
                                    + "VALUES (?, ?, ?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, personId);
                        ps.setDate(3, Date.valueOf(on));
                        ps.setString(4, outcome.dueTotal());
                        ps.setString(5, user);
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("STATEMENT sheet=" + sheet + " by=" + user + " name=" + person.name()
                        + " due-total=" + outcome.dueTotal() + " claims=" + outcome.counted()
                        + (asOf == null ? "" : " asof=" + asOf));
                Rollup.record(c, sheet, user, before);
                ctx.json(new Result(PersonController.find(c, sheet, personId),
                        ClaimController.claimsOf(c, sheet, personId)));
            }
        }
    }

    /** Whether the person is on the sheet as the connection sees it. */
    private static boolean onSheet(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * A holder's part of the claim on the current row (see {@link ClaimShares}): frozen on a settled
     * claim, otherwise worked out under the holder's own grade; null when that grade has no rate.
     */
    private static BigDecimal part(Connection c, RateController.Chain rates, SettingController.Late late, ResultSet rs,
            BigDecimal settled, BigDecimal figure, ClaimShares.Held h) throws SQLException {
        if (settled != null) {
            return ClaimShares.part(figure, h.share());
        }
        LocalDate on = rs.getDate(3).toLocalDate();
        return ClaimShares.part(rates, PersonController.gradeOn(c, h.personId(), on), rs.getBigDecimal(2), h.share(),
                on, rs.getLong(14), SettingController.rounding(late.dated(), late.policy(), rs.getDate(7).toLocalDate()));
    }

    /**
     * Works out the person's statement on the sheet as the connection sees it, today being the
     * sheet's today there: each claim that counts (see {@link Rollup#COUNTS}) bound to its figure,
     * the others unbound, and the due-total.
     */
    private static Outcome compute(Connection c, String sheet, long personId, LocalDate today) throws SQLException {
        Map<Long, Binding> bindings = new HashMap<>();
        int counted = 0;
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        boolean fixedFigure = false;
        SettingController.Late late = SettingController.late(c, sheet);
        Map<Long, List<ClaimShares.Held>> sharesOf = ClaimShares.of(c, sheet);
        RateController.Chain rates = RateController.chain(c, sheet);
        // the person's own claims, and the claims of others they hold a share of (see Rollup)
        try (PreparedStatement read = c.prepareStatement(
                "SELECT id, amount, claim_date, status, settled_due, stated_due, " + SettingController.ROUND_DATE
                        + ", due_by, " + Rollup.COUNTS + ", stated, stated_na, waived, person_id, added_seq FROM claim "
                        + "WHERE sheet_id = ? AND (person_id = ? OR id IN "
                        + "(SELECT claim_id FROM claim_share WHERE sheet_id = ? AND person_id = ?))")) {
            read.setString(1, sheet);
            read.setLong(2, personId);
            read.setString(3, sheet);
            read.setLong(4, personId);
            try (ResultSet rs = read.executeQuery()) {
                while (rs.next()) {
                    long owner = rs.getLong(13);
                    boolean own = owner == personId;
                    String status = rs.getString(4);
                    boolean counts = rs.getBoolean(9);
                    BigDecimal figure = null;
                    boolean na = false;
                    if (counts) {
                        if (own) {
                            counted++;
                        }
                        BigDecimal settled = rs.getBigDecimal(5);
                        BigDecimal stated = rs.getBigDecimal(6);
                        boolean boundNa = ClaimController.boundNa(status, rs.getBoolean(10), rs.getBoolean(11));
                        // the figure as shown: a frozen or bound figure as it is, otherwise the
                        // live figure with its late charge (and the floor) on top
                        figure = settled != null ? settled
                                : stated != null ? stated
                                : boundNa ? null
                                : late.withCharge(status, rs.getBoolean(12), owner, rs.getBigDecimal(2),
                                        rs.getDate(3).toLocalDate(), rs.getDate(8).toLocalDate(),
                                        ClaimController.currentDue(c, sheet, owner, rs.getLong(1), rs.getBigDecimal(2),
                                                rs.getDate(3).toLocalDate(), rs.getDate(7).toLocalDate()));
                        if (!own) {
                            // a share of another's claim: the holder's part of its figure, no binding
                            if (figure != null) {
                                for (ClaimShares.Held h : sharesOf.getOrDefault(rs.getLong(1), List.of())) {
                                    BigDecimal part = h.personId() == personId ? part(c, rates, late, rs, settled, figure, h) : null;
                                    if (part != null) {
                                        sum = sum.add(part);
                                        fixedFigure = true;
                                    }
                                }
                            }
                            continue;
                        }
                        // with no figure because the rate that would apply has
                        // ended, the statement binds n/a
                        na = figure == null && (boundNa || ClaimController.rateEnded(c, sheet,
                                personId, rs.getLong(1), rs.getDate(3).toLocalDate()));
                        if (figure != null) {
                            // the statement binds the figure as shown, late charge included
                            sum = sum.add(figure);
                            // less the parts of it others hold a share of
                            for (ClaimShares.Held h : sharesOf.getOrDefault(rs.getLong(1), List.of())) {
                                BigDecimal part = part(c, rates, late, rs, settled, figure, h);
                                if (part != null) {
                                    sum = sum.subtract(part);
                                }
                            }
                            // a figure fixed, or worked out under a grade other than
                            // the one in force today, or under a rate in force on a
                            // date up to today, keeps the due-total a figure
                            fixedFigure |= settled != null || stated != null
                                    || !java.util.Objects.equals(
                                            PersonController.gradeOn(c, personId,
                                                    rs.getDate(3).toLocalDate()),
                                            PersonController.gradeOn(c, personId, today))
                                    || !rs.getDate(3).toLocalDate().isAfter(today);
                        }
                    } else if (!own) {
                        continue;
                    }
                    bindings.put(rs.getLong(1), new Binding(counts, figure, na));
                }
            }
        }
        boolean rateToday = ClaimController.currentDue(c, sheet, personId, null, BigDecimal.ONE, today, today) != null;
        String dueTotal = !rateToday && !fixedFigure ? "n/a"
                : ClaimController.money(SettingController.capped(sum, SettingController.cap(c, sheet, personId),
                        PoolController.cutTotals(c, sheet).get(personId)));
        return new Outcome(bindings, dueTotal, counted);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement/cancel -> {person, claims}: a steward cancels
     * the person's last statement. The claims bound now are those the last statement bound (each
     * statement rebinds); they become live again, and a figure an earlier statement bound is not
     * restored. Refused (403) for anyone but a steward, (409) when the person has no statement.
     */
    public static void cancel(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can cancel a statement");
                }
                PersonController.Person person = PersonController.find(c, sheet, personId);
                if (person == null) {
                    throw new NotFoundResponse("no such person");
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                long statementId;
                String dueTotal;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, due_total FROM statement WHERE sheet_id = ? AND person_id = ? "
                                + "ORDER BY COALESCE(list_order, id) DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("the person has no statement");
                        }
                        statementId = rs.getLong(1);
                        dueTotal = rs.getString(2);
                    }
                }
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE id = ?")) {
                        ps.setLong(1, statementId);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE claim SET stated = FALSE, stated_due = NULL, stated_na = FALSE "
                                    + "WHERE sheet_id = ? AND person_id = ?")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, personId);
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("STATEMENT_CANCELLED sheet=" + sheet + " by=" + user + " name=" + person.name()
                        + " due-total=" + dueTotal);
                Rollup.record(c, sheet, user, before);
                ctx.json(new Result(PersonController.find(c, sheet, personId),
                        ClaimController.claimsOf(c, sheet, personId)));
            }
        }
    }
}
