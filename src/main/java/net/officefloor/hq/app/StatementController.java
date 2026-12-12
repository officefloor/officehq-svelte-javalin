package net.officefloor.hq.app;

import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A person's statements. Taking one records the person's due-total at that moment and binds every
 * claim of theirs that counts (SETTLED, or OPEN or PENDING unless dated within one of their holds,
 * and not deferred past today) to the figure it has then: from then on the claim
 * shows and totals that figure, whatever later rate or grade changes would make it, until the
 * person's next statement. A claim of theirs that does not count at a statement is left unbound.
 */
public final class StatementController {

    private static final Set<String> COUNTING = Set.of("OPEN", "PENDING", "SETTLED");

    private StatementController() {
    }

    /** The reply to a statement: the person as stored now, and their claims, newest first. */
    public record Taken(PersonController.Person person, List<ClaimController.Claim> claims) {
    }

    /** POST /api/sheets/{id}/people/{personId}/statement — takes the person's statement. */
    public static void take(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        Taken taken = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            // Locks the person (404 when there is none), so their statements are taken one at a time.
            PersonController.Person person = PersonController.person(c, sheet, personId);
            BigDecimal todayRate = rateOn(c, sheet, person.grade(), today);
            // The grade's rate ran out by today (its to-date): a claim's due at a rate it had before
            // is a figure of its own.
            boolean ended = todayRate == null && hasRateFrom(c, sheet, person.grade(), today);
            ClaimController.Late late = ClaimController.Late.of(c, sheet);

            BigDecimal total = BigDecimal.ZERO.setScale(2);
            boolean kept = false; // a counted claim keeps a figure of its own
            int counted = 0;
            List<long[]> unbind = new ArrayList<>();
            List<Object[]> bind = new ArrayList<>();
            for (ClaimController.Claim claim : claims(c, sheet, personId)) {
                // OPEN and PENDING claims dated within a hold, or of a person whose retirement date is
                // reached (and not already bound), count in no total, so a statement leaves them unbound.
                // A claim deferred past today counts in no total either, bound before or not.
                if (!COUNTING.contains(claim.status()) || ClaimController.deferred(claim.deferredUntil(), today)
                        || (ClaimController.isOpen(claim.status())
                        && !ClaimController.bound(claim.status(), claim.stated())
                        && (person.heldOn(LocalDate.parse(claim.date()))
                                || (person.retiredFrom() != null && !LocalDate.parse(person.retiredFrom()).isAfter(today))))) {
                    unbind.add(new long[] {claim.id()});
                    continue;
                }
                counted++;
                BigDecimal figure;
                if (claim.settledDue() != null) {
                    figure = new BigDecimal(claim.settledDue());
                    kept = true;
                } else if (ClaimController.bound(claim.status(), claim.stated()) && claim.statedDue() != null) {
                    figure = new BigDecimal(claim.statedDue());
                    kept = true;
                } else {
                    String grade = person.gradeOn(LocalDate.parse(claim.date()));
                    figure = ClaimController.liveDue(new BigDecimal(claim.amount()),
                            rateOn(c, sheet, grade, LocalDate.parse(claim.date())),
                            late.mode(ClaimController.roundingDate(c, sheet, personId, LocalDate.parse(claim.date()),
                                    claim.corrects())));
                    // A due at another grade (the one in force on the claim's date) is a figure of its own.
                    kept |= figure != null && (ended || !grade.equals(person.grade()));
                }
                // The statement binds the rate figure (under any late charge and the floor); its due-total counts the charge and floor
                // the claim has today (a settled claim's is frozen into its figure already).
                BigDecimal shown = claim.settledDue() != null ? figure
                        : late.withCharge(figure, new BigDecimal(claim.amount()), claim.status(),
                                LocalDate.parse(claim.date()), LocalDate.parse(claim.dueBy()));
                if (shown != null) {
                    total = total.add(shown);
                }
                bind.add(new Object[] {claim.id(), figure});
            }
            // n/a when the grade has no rate today, unless a counted claim keeps a figure.
            // Held to the sheet's cap (an n/a is not capped).
            BigDecimal dueTotal = todayRate == null && !kept ? null : SettingController.capped(total, SettingController.cap(c, sheet));

            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE id = ? AND sheet_id = ?")) {
                for (long[] id : unbind) {
                    ps.setLong(1, id[0]);
                    ps.setString(2, sheet);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = TRUE, stated_due = ? WHERE id = ? AND sheet_id = ?")) {
                for (Object[] b : bind) {
                    ps.setBigDecimal(1, (BigDecimal) b[1]);
                    ps.setLong(2, (Long) b[0]);
                    ps.setString(3, sheet);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (sheet_id, person_id, due_total, claims, taken_on) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, dueTotal);
                ps.setInt(4, counted);
                ps.setDate(5, Date.valueOf(today));
                ps.executeUpdate();
            }
            Audit.change("STATEMENT", sheet, by, "name=" + person.name(),
                    "due-total=" + (dueTotal == null ? "n/a" : dueTotal.toPlainString()), "claims=" + counted);
            before.audit(c, by);
            return new Taken(PersonController.person(c, sheet, personId),
                    ClaimController.withLogs(c, sheet, claims(c, sheet, personId)));
        });
        ctx.json(taken);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement/cancel — a steward cancels the person's last
     * statement: the claims it bound become live again (a figure an earlier statement bound is not
     * restored), and the person shows the statement before it, if any. Refused (403) for anyone not a
     * steward, (409) when the person has no statement.
     */
    public static void cancel(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        Taken cancelled = Database.transaction(c -> {
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only a steward can cancel a statement");
            }
            Rollup.Snapshot before = Rollup.before(c, sheet);
            // Locks the person (404 when there is none), so their statements change one at a time.
            PersonController.Person person = PersonController.person(c, sheet, personId);
            long statementId;
            BigDecimal dueTotal;
            try (PreparedStatement ps = c.prepareStatement("SELECT id, due_total FROM statement"
                    + " WHERE sheet_id = ? AND person_id = ? ORDER BY id DESC FETCH FIRST 1 ROW ONLY")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new ConflictResponse("The person has no statement to cancel");
                    }
                    statementId = rs.getLong(1);
                    dueTotal = rs.getBigDecimal(2);
                }
            }
            // Every claim still bound was bound by the last statement: it becomes live again.
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET stated = FALSE, stated_due = NULL"
                    + " WHERE sheet_id = ? AND person_id = ? AND stated = TRUE")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE id = ?")) {
                ps.setLong(1, statementId);
                ps.executeUpdate();
            }
            Audit.change("STATEMENT_CANCELLED", sheet, by, "name=" + person.name(),
                    "due-total=" + (dueTotal == null ? "n/a" : dueTotal.toPlainString()));
            before.audit(c, by);
            return new Taken(PersonController.person(c, sheet, personId),
                    ClaimController.withLogs(c, sheet, claims(c, sheet, personId)));
        });
        ctx.json(cancelled);
    }

    /** The person's claims, newest first. */
    private static List<ClaimController.Claim> claims(Connection c, String sheet, long personId)
            throws SQLException {
        List<ClaimController.Claim> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + ClaimController.COLUMNS
                + " FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY listed DESC FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(ClaimController.row(rs));
                }
            }
        }
        return out;
    }

    /** Whether the grade has a rate whose from-date is on or before {@code date} (or none), ended or not. */
    private static boolean hasRateFrom(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM rate WHERE sheet_id = ? AND grade = ? AND (from_date IS NULL OR from_date <= ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * The sheet's rate for the grade in force on {@code date} (the latest from-date on or before it,
     * unless its to-date is before {@code date}); null when there is none.
     */
    private static BigDecimal rateOn(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pct, to_date FROM rate WHERE sheet_id = ? AND grade = ? AND (from_date IS NULL OR from_date <= ?)"
                        + " ORDER BY from_date DESC NULLS LAST FETCH FIRST 1 ROW ONLY")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                // A rate applies through its to-date: after it the grade has no rate.
                Date to = rs.getDate(2);
                return to != null && to.toLocalDate().isBefore(date) ? null : rs.getBigDecimal(1);
            }
        }
    }
}
