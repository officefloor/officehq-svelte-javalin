package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A person's statements. Taking one records the person's due-total at that moment and binds every
 * claim of theirs that counts (SETTLED, or OPEN or PENDING unless their retirement date is reached,
 * and not deferred past today unless bound already) to the figure it shows then, late charge and floor included: from then
 * on the claim shows and totals that figure, whatever later rate or grade changes or the sheet's
 * today would make it, until the
 * person's next statement. A claim of theirs that does not count at a statement is left unbound.
 */
public final class StatementController {

    private static final Set<String> COUNTING = Set.of("OPEN", "PENDING", "SETTLED");

    private StatementController() {
    }

    /** The reply to a statement: the person as stored now, and their claims, newest first. */
    public record Taken(PersonController.Person person, List<ClaimController.Claim> claims) {
    }

    /** A statement's request: {@code asOf} (yyyy-mm-dd) takes it as of the end of that date; blank: now. */
    public record StatementInput(String asOf) {
    }

    /** What a statement binds: each counted claim's figure by id, how many counted, and the due-total. */
    private record Figures(Map<Long, BigDecimal> bind, int counted, BigDecimal dueTotal) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement — takes the person's statement, now or as of
     * a date on or before the sheet's today (refused, 409, after it, or for a person the sheet did
     * not have then). As of a date, the claims that counted at the end of that date are bound to their
     * figures as they stood then, with that date for the sheet's today; every other claim of theirs is
     * unbound.
     */
    public static void take(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        StatementInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(StatementInput.class);
        String rawAsOf = body == null || body.asOf() == null ? "" : body.asOf().trim();
        LocalDate asOf;
        try {
            asOf = rawAsOf.isEmpty() ? null : LocalDate.parse(rawAsOf);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The as-of date must be yyyy-mm-dd");
        }
        Taken taken = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            // Locks the person (404 when there is none), so their statements are taken one at a time.
            PersonController.Person person = PersonController.person(c, sheet, personId);
            if (asOf != null && asOf.isAfter(today)) {
                throw new ConflictResponse("A statement cannot be taken as of a date after the sheet's today");
            }
            LocalDate on = asOf == null ? today : asOf;
            Figures figures;
            if (on.equals(today)) {
                figures = figures(c, sheet, personId);
            } else {
                // The sheet as it stood at the end of that date, computed from and then rolled back.
                Savepoint past = c.setSavepoint();
                try {
                    SheetHistory.Past then = SheetHistory.restore(c, sheet, on);
                    if (then == null || !then.people().contains(personId)) {
                        throw new ConflictResponse("The person was not on the sheet as of that date");
                    }
                    figures = figures(c, sheet, personId);
                } finally {
                    c.rollback(past);
                }
            }

            try (PreparedStatement unbind = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE id = ? AND sheet_id = ?");
                    PreparedStatement bind = c.prepareStatement(
                            "UPDATE claim SET stated = TRUE, stated_due = ? WHERE id = ? AND sheet_id = ?")) {
                for (ClaimController.Claim claim : claims(c, sheet, personId)) {
                    if (figures.bind().containsKey(claim.id())) {
                        bind.setBigDecimal(1, figures.bind().get(claim.id()));
                        bind.setLong(2, claim.id());
                        bind.setString(3, sheet);
                        bind.addBatch();
                    } else {
                        unbind.setLong(1, claim.id());
                        unbind.setString(2, sheet);
                        unbind.addBatch();
                    }
                }
                unbind.executeBatch();
                bind.executeBatch();
            }
            BigDecimal dueTotal = figures.dueTotal();
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (sheet_id, person_id, due_total, claims, taken_on) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, dueTotal);
                ps.setInt(4, figures.counted());
                ps.setDate(5, Date.valueOf(on));
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of("name=" + person.name(),
                    "due-total=" + (dueTotal == null ? "n/a" : dueTotal.toPlainString()),
                    "claims=" + figures.counted()));
            if (asOf != null) {
                fields.add("asof=" + asOf);
            }
            Audit.change("STATEMENT", sheet, by, fields.toArray(String[]::new));
            before.audit(c, by);
            return new Taken(PersonController.person(c, sheet, personId),
                    ClaimController.withLogs(c, sheet, claims(c, sheet, personId)));
        });
        ctx.json(taken);
    }

    /**
     * What a statement of the person would bind on the sheet as {@code c} reads it, with the sheet's
     * today as it stores it.
     */
    private static Figures figures(Connection c, String sheet, long personId) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        PersonController.Person person = PersonController.person(c, sheet, personId);
        RateController.Chain rates = RateController.chain(c, sheet);
        BigDecimal todayRate = rates.on(person.grade(), today);
        // The grade's rate ran out by today (its to-date): a claim's due at a rate it had before
        // is a figure of its own.
        boolean ended = rates.ended(person.grade(), today);
        ClaimController.Late late = ClaimController.Late.of(c, sheet);

        BigDecimal total = BigDecimal.ZERO.setScale(2);
        boolean kept = false; // a counted claim keeps a figure of its own
        int counted = 0;
        LocalDate latestCounted = null; // the date of the person's latest claim that counts
        Map<Long, BigDecimal> bind = new HashMap<>();
        // Shared claims count as the rollup counts them: the parts its holders take of a claim of
        // the person's are not theirs, and the parts they hold of other people's claims are.
        Rollup.SharedParts shared = Rollup.sharedParts(c, sheet);
        for (ClaimController.Claim claim : claims(c, sheet, personId)) {
            // OPEN and PENDING claims of a person whose retirement date is
            // reached (and not already bound), count in no total, so a statement leaves them unbound.
            // A claim deferred past today counts in no total either, unless a statement still binds it
            // (its deferral takes effect once the binding ends).
            if (!COUNTING.contains(claim.status()) || ClaimController.deferred(claim.deferredUntil(), claim.stated(), today)
                    || (ClaimController.isOpen(claim.status())
                    && !ClaimController.bound(claim.status(), claim.stated())
                    && ((person.retiredFrom() != null && !LocalDate.parse(person.retiredFrom()).isAfter(today))))) {
                continue;
            }
            counted++;
            LocalDate claimDate = LocalDate.parse(claim.date());
            if (latestCounted == null || claimDate.isAfter(latestCounted)) {
                latestCounted = claimDate;
            }
            BigDecimal figure;
            if (claim.settledDue() != null) {
                figure = new BigDecimal(claim.settledDue());
                kept = true;
            } else if (ClaimController.bound(claim.status(), claim.stated())) {
                // A bound claim keeps the figure it was bound to, n/a included (as the rollup shows it).
                figure = claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
                kept |= figure != null;
            } else {
                String grade = person.gradeOn(LocalDate.parse(claim.date()));
                figure = ClaimController.liveDue(new BigDecimal(claim.amount()),
                        rates.on(grade, LocalDate.parse(claim.date()), claim.id()),
                        late.mode(ClaimController.roundingDate(c, sheet, personId, LocalDate.parse(claim.date()),
                                claim.corrects())));
                // A due at another grade (the one in force on the claim's date) is a figure of its own.
                kept |= figure != null && (ended || !grade.equals(person.grade()));
            }
            // The statement binds the figure as shown, late charge and floor included (a settled
            // claim's are frozen into its figure already; a bound claim's into the figure bound).
            BigDecimal shown = claim.settledDue() != null || ClaimController.bound(claim.status(), claim.stated()) ? figure
                    : late.withCharge(figure, new BigDecimal(claim.amount()), claim.status(),
                            LocalDate.parse(claim.date()), LocalDate.parse(claim.dueBy()), personId, claim.id());
            if (shown != null) {
                total = total.add(shown.subtract(shared.given().getOrDefault(claim.id(), BigDecimal.ZERO)));
            }
            bind.put(claim.id(), shown);
        }
        BigDecimal received = shared.received().get(personId);
        if (received != null) {
            total = total.add(received);
            kept = true;
        }
        // n/a when the grade has no rate today, unless a counted claim keeps a figure.
        // Held to the sheet's cap less the person's cut total (an n/a is not capped).
        BigDecimal dueTotal = todayRate == null && !kept ? null : SettingController.capped(total,
                SettingController.capLessCut(
                SettingController.cap(c, sheet, latestCounted == null ? today : latestCounted), PoolController.cutsByPerson(c, sheet).get(personId)));
        return new Figures(bind, counted, dueTotal);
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

    /**
     * Gives the person {@code intoId} on the sheet {@code to} copies of the statements of the person
     * {@code fromId} on the sheet {@code from}, so they count with their own. Statements are ordered
     * by id, the last being the person's last: the copies go first and the person's own statements
     * are put back after them, so their last stays theirs (having none, the other's last becomes
     * theirs). The caller removes the other's statements.
     */
    static void carry(Connection c, String from, long fromId, String to, long intoId) throws SQLException {
        List<Long> own = new java.util.ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM statement WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, to);
            ps.setLong(2, intoId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    own.add(rs.getLong(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO statement (sheet_id, person_id, due_total, claims, taken_on)"
                        + " SELECT ?, ?, due_total, claims, taken_on FROM statement"
                        + " WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, to);
            ps.setLong(2, intoId);
            ps.setString(3, from);
            ps.setLong(4, fromId);
            ps.executeUpdate();
        }
        for (long id : own) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (sheet_id, person_id, due_total, claims, taken_on)"
                            + " SELECT sheet_id, person_id, due_total, claims, taken_on FROM statement WHERE id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
        }
    }
}
