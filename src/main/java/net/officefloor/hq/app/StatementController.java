package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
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
 * claim already bound its bound figure, otherwise its amount at the rate of the grade the person had
 * on the claim's date, in force on that date, with its late charge and floor (n/a when no rate applies to it, as when the rate that would apply has ended or none was set: it is bound to n/a). From then on the claim shows and totals that figure, whatever later
 * rate or grade changes would make it, until the person's next statement rebinds it. A claim that
 * does not count (nor an open one dated within one of the person's holds, unless already bound) is left
 * unbound (live again).
 *
 * <p>A statement binds a claim's due as shown, late charge and floor included: while bound, the claim
 * shows and totals that figure and its late charge no longer follows the sheet's today. The next
 * statement binds the figure as shown then, so a bound figure stays as it is until the statement is
 * cancelled. A settled claim's frozen figure is unaffected.
 *
 * <p>The due-total is the sum of the counting claims' dues, each overdue OPEN claim's with its late
 * charge on top and each unsettled one at least the floor, held to the sheet's cap; n/a (not capped) when the person's grade has no
 * rate on the sheet's today and no counting claim has a figure (frozen, bound or live). The STATEMENT line is
 * {@code name=<name> due-total=<due-total> claims=<count of counting claims>}.
 *
 * <p>A statement may be taken as of a date ({@code asof}) on or before the sheet's today (a later one is
 * refused, 422; so is one before the person was added, 409). It binds the claims that counted at the end
 * of that date to their figures as they stood then ({@link AsOf}: every change made while the sheet's
 * today was on or before it counts, every later one does not), that date standing in for the sheet's
 * today in every figure; the person's other claims are unbound. The person shows that date as the
 * statement date and that day's due-total as the stated total, and the STATEMENT line ends with
 * {@code asof=<date>}.
 *
 * <p>Each statement is kept in the {@code statement} table, so a steward can cancel the last one
 * ({@link #cancel}) and the person then shows the one before it.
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
        LocalDate asof = asOf(ctx);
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
            if (asof != null && asof.isAfter(today)) {
                throw new HttpResponseException(422, "a statement cannot be taken as of a date after the sheet's today");
            }
            if (asof != null && !AsOf.present(c, sheet, personId, asof)) {
                throw new ConflictResponse("this person was not on the sheet on that date");
            }
            record Bind(long id, boolean stated, BigDecimal figure, boolean na) { // na: bound to n/a, its rate had ended
            }
            List<Bind> binds = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            boolean kept = false; // a counting claim has a figure (frozen, bound or live)
            int counting = 0;
            String dueTotal;
            if (asof != null && asof.isBefore(today)) {
                // As of an earlier date: the sheet as it stood at its end, that date standing in for today.
                AsOf.Statement stated = AsOf.statement(c, sheet, personId, asof);
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY id FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            AsOf.Bind b = stated.binds().get(rs.getLong(1));
                            binds.add(b == null ? new Bind(rs.getLong(1), false, null, false)
                                    : new Bind(rs.getLong(1), true, b.figure(), b.na()));
                        }
                    }
                }
                counting = stated.counting();
                dueTotal = stated.dueTotal();
            } else {
            LocalDate latest = null; // the date of the latest claim that counts: the cap is the one in force on it
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.id, c.status, c.amount, c.settled_due, c.stated, c.stated_due, " + ClaimController.RATE + ", c.claim_date, " + ClaimController.ROUND_ON + ", c.due_by, "
                            + PersonController.countsLive("c") + ", c.stated_na, EXISTS (SELECT 1 FROM rate r3 WHERE r3.sheet_id = c.sheet_id AND r3.grade = "
                            + PersonController.gradeOn("c.person_id", "c.claim_date") + " AND r3.from_key <= c.claim_date), " + PersonController.gradeOn("c.person_id", "c.claim_date") + ", c.waived FROM claim c "
                            + "WHERE c.sheet_id = ? AND c.person_id = ? ORDER BY c.id FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String status = rs.getString(2);
                        // A claim that does not count (e.g. once its person has retired), and not bound already, is left unbound.
                        if (!rs.getBoolean(11)) {
                            binds.add(new Bind(rs.getLong(1), false, null, false));
                            continue;
                        }
                        LocalDate claimDate = rs.getDate(8).toLocalDate();
                        if (latest == null || claimDate.isAfter(latest)) {
                            latest = claimDate;
                        }
                        java.math.RoundingMode mode = rounding.mode(rs.getDate(9).toLocalDate());
                        BigDecimal settled = rs.getBigDecimal(4);
                        BigDecimal bound = rs.getBoolean(5) ? rs.getBigDecimal(6) : null;
                        // A claim already bound to n/a keeps it; one whose rate has ended is bound to n/a now.
                        boolean na = settled == null && rs.getBoolean(5) && rs.getBoolean(12);
                        BigDecimal figure = settled != null ? settled
                                : bound != null ? bound
                                : na ? null
                                : ClaimController.due(rs.getBigDecimal(3), rs.getBigDecimal(7), mode); // the rate figure, unfloored
                        if (figure == null) {
                            na = true; // no figure (no rate applies to its date): bound to n/a, whatever later rates or grades
                        }
                        if (figure != null) {
                            kept = true;
                        }
                        // The figure as shown, late charge and floor included, is what the statement binds;
                        // one already bound stays as it is.
                        BigDecimal charged = settled != null ? settled
                                : bound != null ? bound
                                : late.live(status, rs.getBoolean(15), rs.getString(14), rs.getDate(8).toLocalDate(), rs.getDate(10).toLocalDate(), rs.getBigDecimal(3), figure,
                                        floor.moneyOn(rs.getDate(8).toLocalDate()), mode);
                        if (charged != null) {
                            total = total.add(charged);
                        }
                        counting++;
                        binds.add(new Bind(rs.getLong(1), true, charged, na));
                    }
                }
            }
            grade = PersonController.find(c, sheet, personId).grade(); // the grade in force on today
            dueTotal = kept || hasRate(c, sheet, grade, today)
                    ? SettingsController.capped(total, SettingsController.caps(c, sheet).moneyOn(latest == null ? today : latest), Cuts.totals(c, sheet, today).getOrDefault(personId, 0L)).toPlainString() : "n/a";
            // A person holding a part of a shared claim, or sharing one of theirs, states the due-total as
            // shown: each holder's part counts for the holder, the rest for the claim's own person.
            if (sharesInvolve(c, sheet, personId) && before.people().containsKey(personId)) {
                dueTotal = before.people().get(personId).dueTotal();
            }
            }
            LocalDate stmtDate = asof != null ? asof : today;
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
            History.claimsOf(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count + 1, stated_total = ?, statement_date = ? "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, dueTotal);
                ps.setDate(2, Date.valueOf(stmtDate));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (sheet_id, person_id, seq, due_total, statement_date, taken_on) "
                            + "SELECT sheet_id, id, statement_count, ?, ?, ? FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, dueTotal);
                ps.setDate(2, Date.valueOf(stmtDate));
                ps.setDate(3, Date.valueOf(today));
                ps.setLong(4, personId);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
            Map<String, Object> view = view(c, sheet, personId);
            String line = Audit.change("STATEMENT", sheet, user, "name=" + name, "due-total=" + dueTotal, "claims=" + counting);
            if (asof != null) {
                line += " asof=" + asof;
            }
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return view;
        });
        ctx.json(result);
    }

    /** Whether the person holds a part of a shared claim, or one of their claims is shared. */
    private static boolean sharesInvolve(java.sql.Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim_share s WHERE s.sheet_id = ? AND (s.person_id = ? OR s.claim_id IN "
                        + "(SELECT id FROM claim WHERE sheet_id = ? AND person_id = ?)) FETCH FIRST 1 ROW ONLY")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.setLong(4, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unstate — a steward cancels the person's last
     * statement. The claims it bound are unbound (live again: a figure an earlier statement bound is
     * not restored), the statement count goes down by one and the person shows the statement before
     * it (or none). Anyone but a steward is refused (403), and so is a person with no statement
     * (409). The line is {@code STATEMENT_CANCELLED name=<name> due-total=<its due-total>}.
     */
    public static void cancel(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<String, Object> result = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            String name;
            int count;
            String dueTotal;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, statement_count, stated_total FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such person on this sheet");
                    }
                    name = rs.getString(1);
                    count = rs.getInt(2);
                    dueTotal = rs.getString(3);
                }
            }
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward can cancel a statement");
            }
            if (count <= 0) {
                throw new ConflictResponse("this person has no statement to cancel");
            }
            // The statement before the last one, if its record is kept.
            String priorTotal = null;
            Date priorDate = null;
            if (count > 1) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT due_total, statement_date FROM statement WHERE sheet_id = ? AND person_id = ? AND seq = ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setInt(3, count - 1);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            priorTotal = rs.getString(1);
                            priorDate = rs.getDate(2);
                        }
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL, stated_na = FALSE "
                            + "WHERE sheet_id = ? AND person_id = ? AND stated = TRUE")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.executeUpdate();
            }
            History.claimsOf(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count - 1, stated_total = ?, statement_date = ? "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, priorTotal);
                ps.setDate(2, priorDate);
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM statement WHERE sheet_id = ? AND person_id = ? AND seq >= ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setInt(3, count);
                ps.executeUpdate();
            }
            Map<String, Object> view = view(c, sheet, personId);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("STATEMENT_CANCELLED", sheet, user,
                    "name=" + name, "due-total=" + (dueTotal == null ? "n/a" : dueTotal)), c, sheet, user, before));
            return view;
        });
        ctx.json(result);
    }

    /**
     * A person's statements follow their claims to another person (a merge, or a transfer, the other
     * person possibly on another sheet): the receiving person's statement count becomes their own plus
     * the other's, the other's statements kept first and their own after, so their last statement stays
     * theirs (or, having none, becomes the other's). Call before the other person is dropped.
     */
    static void move(Connection c, String fromSheet, long fromId, String toSheet, long intoId) throws SQLException {
        int fromCount = 0;
        String fromTotal = null;
        Date fromDate = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT statement_count, stated_total, statement_date FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, fromId);
            ps.setString(2, fromSheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    fromCount = rs.getInt(1);
                    fromTotal = rs.getString(2);
                    fromDate = rs.getDate(3);
                }
            }
        }
        if (fromCount <= 0) {
            return;
        }
        // The receiving person's own statements move up past the other's.
        // (Through negative numbers, so no two rows share a seq on the way.)
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE statement SET seq = -(seq + ?) WHERE sheet_id = ? AND person_id = ? AND seq > 0")) {
            ps.setInt(1, fromCount);
            ps.setString(2, toSheet);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE statement SET seq = -seq WHERE sheet_id = ? AND person_id = ? AND seq < 0")) {
            ps.setString(1, toSheet);
            ps.setLong(2, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO statement (sheet_id, person_id, seq, due_total, statement_date, taken_on) "
                        + "SELECT ?, ?, seq, due_total, statement_date, taken_on FROM statement "
                        + "WHERE sheet_id = ? AND person_id = ? AND seq <= ? ORDER BY seq")) {
            ps.setString(1, toSheet);
            ps.setLong(2, intoId);
            ps.setString(3, fromSheet);
            ps.setLong(4, fromId);
            ps.setInt(5, fromCount);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET stated_total = CASE WHEN statement_count = 0 THEN ? ELSE stated_total END, "
                        + "statement_date = CASE WHEN statement_count = 0 THEN ? ELSE statement_date END, "
                        + "statement_count = statement_count + ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, fromTotal);
            ps.setDate(2, fromDate);
            ps.setInt(3, fromCount);
            ps.setLong(4, intoId);
            ps.setString(5, toSheet);
            ps.executeUpdate();
        }
    }

    /** The as-of date in the request body ({@code asof}); null when blank or absent. Refused (400) when not a date. */
    private static LocalDate asOf(Context ctx) {
        if (ctx.body().isBlank()) {
            return null;
        }
        Object raw = ctx.bodyAsClass(Map.class).get("asof");
        String text = raw == null ? "" : raw.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("the as-of date must be a date (yyyy-mm-dd), or blank for now");
        }
    }

    /** The person and their claims (newest first), as a statement's answer carries them. */
    private static Map<String, Object> view(Connection c, String sheet, long personId) throws SQLException {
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
        return Map.of("person", person, "claims", logged);
    }

    /** Whether the grade has a rate in force on the date: the sheet's own, else its ancestors'. */
    private static boolean hasRate(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        return Rates.on(c, sheet, grade, date) != null;
    }
}
