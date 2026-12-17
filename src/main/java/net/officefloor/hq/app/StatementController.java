package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A person's statement. Taking one records their due-total at that moment and binds each of their
 * claims that counts (OPEN, PENDING or SETTLED) to the figure it has then: a settled claim's frozen due, a
 * claim already bound its bound figure (a PENDING claim its live one: while pending it is not bound), otherwise its amount at the rate of the grade the person had
 * on the claim's date, in force on that date (n/a when the rate that would apply has ended: it is bound to n/a). From then on the claim shows and totals that figure, whatever later
 * rate or grade changes would make it, until the person's next statement rebinds it. A claim that
 * does not count (nor an open one dated within one of the person's holds, unless already bound) is left
 * unbound (live again).
 *
 * <p>A statement binds the rate figure, under any late charge and floor, never the charge or the floor
 * themselves: an overdue claim's charge keeps following the sheet's today ({@link ClaimController.Late}),
 * and the floor in force on the claim's date is applied last, on top of the bound figure and its charge.
 *
 * <p>The due-total is the sum of the counting claims' dues, each overdue OPEN claim's with its late
 * charge on top and each unsettled one at least the floor, held to the sheet's cap; n/a (not capped) when the person's grade has no
 * rate on the sheet's today and no counting claim has a figure (frozen, bound or live). The STATEMENT line is
 * {@code name=<name> due-total=<due-total> claims=<count of counting claims>}.
 */
public final class StatementController {

    private StatementController() {
    }

    /** POST /api/sheets/{id}/people/{personId}/statement — take the person's statement. */
    public static void take(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<String, Object> result = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            SettingsController.Dated floor = SettingsController.floors(c, sheet);
            ClaimController.Late late = ClaimController.Late.of(c, sheet);
            ClaimController.Rounding rounding = ClaimController.Rounding.of(c, sheet);
            String name;
            String grade;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such person on this sheet");
                    }
                    name = rs.getString(1);
                }
            }
            record Bind(long id, boolean stated, BigDecimal figure, boolean na) { // na: bound to n/a, its rate had ended
            }
            List<Bind> binds = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            boolean kept = false; // a counting claim has a figure (frozen, bound or live)
            int counting = 0;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.id, c.status, c.amount, c.settled_due, c.stated, c.stated_due, r.pct, c.claim_date, " + ClaimController.ROUND_ON + ", c.due_by, "
                            + PersonController.countsLive("c") + ", c.stated_na, EXISTS (SELECT 1 FROM rate r3 WHERE r3.sheet_id = c.sheet_id AND r3.grade = "
                            + PersonController.gradeOn("c.person_id", "c.claim_date") + " AND r3.from_key <= c.claim_date) FROM claim c "
                            + "LEFT JOIN rate r ON r.sheet_id = c.sheet_id AND r.grade = " + PersonController.gradeOn("c.person_id", "c.claim_date") + " AND r.from_key = ("
                            + "SELECT MAX(r2.from_key) FROM rate r2 WHERE r2.sheet_id = c.sheet_id AND r2.grade = r.grade "
                            + "AND r2.from_key <= c.claim_date) AND (r.to_date IS NULL OR r.to_date >= c.claim_date) "
                            + "WHERE c.sheet_id = ? AND c.person_id = ? ORDER BY c.id FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String status = rs.getString(2);
                        // An open claim dated within a hold, and not bound already, does not count either.
                        if (!rs.getBoolean(11)) {
                            binds.add(new Bind(rs.getLong(1), false, null, false));
                            continue;
                        }
                        java.math.RoundingMode mode = rounding.mode(rs.getDate(9).toLocalDate());
                        BigDecimal settled = rs.getBigDecimal(4);
                        // A PENDING claim is not bound by an earlier statement: it is bound now to its live figure.
                        BigDecimal bound = rs.getBoolean(5) && !status.equals("PENDING") ? rs.getBigDecimal(6) : null;
                        // A claim already bound to n/a keeps it; one whose rate has ended is bound to n/a now.
                        boolean na = settled == null && rs.getBoolean(5) && rs.getBoolean(12) && !status.equals("PENDING");
                        BigDecimal figure = settled != null ? settled
                                : bound != null ? bound
                                : na ? null
                                : ClaimController.due(rs.getBigDecimal(3), rs.getBigDecimal(7), mode); // the rate figure, unfloored
                        if (figure == null && rs.getBoolean(13)) {
                            na = true; // a rate had started for its date, so the one that would apply has ended
                        }
                        if (figure != null) {
                            kept = true;
                        }
                        BigDecimal charged = settled != null ? settled
                                : late.live(status, rs.getDate(8).toLocalDate(), rs.getDate(10).toLocalDate(), rs.getBigDecimal(3), figure,
                                        floor.moneyOn(rs.getDate(8).toLocalDate()), mode);
                        if (charged != null) {
                            total = total.add(charged);
                        }
                        counting++;
                        binds.add(new Bind(rs.getLong(1), true, figure, na));
                    }
                }
            }
            grade = PersonController.find(c, sheet, personId).grade(); // the grade in force on today
            String dueTotal = kept || hasRate(c, sheet, grade, today)
                    ? SettingsController.capped(total, SettingsController.cap(c, sheet)).toPlainString() : "n/a";
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = ?, stated_due = ?, stated_na = ? WHERE id = ? AND sheet_id = ?")) {
                for (Bind b : binds) {
                    ps.setBoolean(1, b.stated());
                    ps.setBigDecimal(2, b.figure());
                    ps.setBoolean(3, b.na());
                    ps.setLong(4, b.id());
                    ps.setString(5, sheet);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count + 1, stated_total = ?, statement_date = ? "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, dueTotal);
                ps.setDate(2, Date.valueOf(today));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            PersonController.Person person = PersonController.find(c, sheet, personId);
            List<ClaimController.Claim> claims = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + ClaimController.COLUMNS + " FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_order DESC")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        claims.add(ClaimController.claim(rs));
                    }
                }
            }
            List<ClaimController.Claim> logged = ClaimController.withLogs(c, sheet, claims);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("STATEMENT", sheet, user,
                    "name=" + name, "due-total=" + dueTotal, "claims=" + counting), c, sheet, user, before));
            return Map.of("person", person, "claims", logged);
        });
        ctx.json(result);
    }

    /** Whether the grade has a rate in force on the date. */
    private static boolean hasRate(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM rate r WHERE r.sheet_id = ? AND r.grade = ? AND r.from_key = (SELECT MAX(r2.from_key) "
                        + "FROM rate r2 WHERE r2.sheet_id = r.sheet_id AND r2.grade = r.grade AND r2.from_key <= ?) "
                        + "AND (r.to_date IS NULL OR r.to_date >= ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            ps.setDate(4, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
