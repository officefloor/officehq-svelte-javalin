package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Transferring a person to another sheet. The person arrives on the other sheet as a new person
 * with every grade they were given (and its from-date), their terms, contact and aliases, and their
 * claims (status, dates, note, tags, frozen figures, logs and comments kept); they leave this sheet
 * entirely.
 */
public final class TransferController {

    private TransferController() {
    }

    /** The body of a transfer: the id of the sheet the person goes to. */
    public record TransferInput(String to) {
    }

    /** What a transfer did: the person's id on the other sheet. */
    public record Transferred(String sheet, long personId) {
    }

    /** A claim of the person being transferred, as read for numbering. */
    private record Moving(long id, String label, LocalDate dueBy, LocalDate openedOn, String tags,
            String corrects, String splitFrom) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer — a steward transfers the person to the sheet
     * {@code to} (started empty when that id was never used). Each claim that had a number takes the
     * next number of the other sheet, in the order the claims were opened (by the sheet's today when
     * each was opened, then by the order they were added); a figure a statement bound is lost, the
     * statement count starts at 0, and references are not carried. Patron links, pool memberships,
     * holds and watches are dropped. Refused (409) for anyone but a steward, a retired person, this
     * sheet's own id, an archived other sheet, or a name, alias or contact already on the other sheet;
     * 400 when no sheet id is given; 404 when the person is not on the sheet. A refusal writes nothing.
     */
    public static void transfer(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        TransferInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(TransferInput.class);
        String to = body == null || body.to() == null ? "" : body.to().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("Type the id of the sheet to transfer to");
        }
        if (to.length() > 200) {
            throw new BadRequestResponse("The sheet id is too long");
        }
        if (to.equals(sheet)) {
            throw new ConflictResponse("A person cannot be transferred to their own sheet");
        }
        Transferred done = Audit.held(() -> Database.transaction(c -> {
            // The other sheet starts empty when its id was never used, as loading it would.
            exec(c, "MERGE INTO sheet (id) KEY (id) VALUES (?)", to);
            // Both sheets are locked, always in the same order, so two transfers never wait on each other.
            Rollup.Snapshot here;
            Rollup.Snapshot there;
            if (sheet.compareTo(to) < 0) {
                here = Rollup.before(c, sheet);
                there = Rollup.before(c, to);
            } else {
                there = Rollup.before(c, to);
                here = Rollup.before(c, sheet);
            }
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can transfer a person");
            }
            if (SheetController.archived(c, to)) {
                throw new ConflictResponse("The other sheet is archived");
            }
            PersonController.Person person = PersonController.person(c, sheet, personId);
            if (person.retiredFrom() != null) {
                throw new ConflictResponse("A retired person cannot be transferred");
            }
            PersonController.requireUniqueName(c, to, person.name(), null, personId);
            for (String alias : person.aliases()) {
                PersonController.requireUniqueName(c, to, alias, null, personId);
            }
            PersonController.requireUniqueContact(c, to, person.contact(), null);

            long newId = arrive(c, sheet, to, person);
            leave(c, sheet, to, personId);

            Audit.change("PERSON_TRANSFERRED", sheet, by, "name=" + person.name(), "to=" + to);
            here.audit(c, by);
            Audit.change("PERSON_TRANSFERRED", to, by, "name=" + person.name(), "from=" + sheet);
            there.audit(c, by);
            return new Transferred(to, newId);
        }));
        ctx.json(done);
    }

    /** Adds the person, with their grades, aliases and claims, to the sheet {@code to}: their id there. */
    private static long arrive(Connection c, String sheet, String to, PersonController.Person person)
            throws SQLException {
        long newId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, terms_days, contact, transferred_from) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, to);
            ps.setString(2, person.name());
            ps.setObject(3, person.terms(), java.sql.Types.INTEGER);
            ps.setString(4, person.contact());
            ps.setString(5, sheet);
            ps.executeUpdate();
            newId = generated(ps);
        }
        exec(c, "INSERT INTO person_grade (sheet_id, person_id, grade, from_date)"
                + " SELECT ?, ?, grade, from_date FROM person_grade WHERE sheet_id = ? AND person_id = ?",
                to, newId, sheet, person.id());
        exec(c, "INSERT INTO person_alias (sheet_id, person_id, alias)"
                + " SELECT ?, ?, alias FROM person_alias WHERE sheet_id = ? AND person_id = ? ORDER BY id",
                to, newId, sheet, person.id());

        // The claims, in the order they are listed (oldest first), so they keep that order there.
        List<Moving> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.claim_label, cl.due_by, cl.tags, cl.corrects, cl.split_from,"
                        + " COALESCE((SELECT MIN(l.log_date) FROM claim_log l WHERE l.claim_id = cl.id AND l.status = 'OPEN'),"
                        + " cl.claim_date)"
                        + " FROM claim cl WHERE cl.sheet_id = ? AND cl.person_id = ? ORDER BY cl.listed")) {
            ps.setString(1, sheet);
            ps.setLong(2, person.id());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(new Moving(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                            rs.getDate(7).toLocalDate(), rs.getString(4), rs.getString(5), rs.getString(6)));
                }
            }
        }
        // Numbered claims take the other sheet's next numbers in the order they were opened.
        List<Moving> numbered = new ArrayList<>(claims.stream().filter(m -> m.label() != null).toList());
        numbered.sort(Comparator.comparing(Moving::openedOn).thenComparingLong(Moving::id));
        Map<Long, ClaimController.Numbered> numbers = new HashMap<>();
        Map<String, String> labels = new HashMap<>();
        for (Moving m : numbered) {
            ClaimController.Numbered n = ClaimController.takeNumber(c, to, m.dueBy());
            numbers.put(m.id(), n);
            labels.put(m.label(), n.label());
        }
        for (Moving m : claims) {
            ClaimController.Numbered n = numbers.get(m.id());
            long claimId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, claim_date, note, claim_number, opened_by, settled_due,"
                            + " stated, stated_due, corrects, claim_label, status, amount, listed, due_by, deferred_until,"
                            + " proofs, split_from, late_entry, reminded_on, ref, tags, void_reason, edited_by,"
                            + " settle_batch, terms_days)"
                            + " SELECT ?, ?, claim_date, note, ?, opened_by, settled_due,"
                            + " FALSE, NULL, ?, ?, status, amount, ?, due_by, deferred_until,"
                            + " proofs, ?, late_entry, reminded_on, NULL, tags, void_reason, edited_by,"
                            + " NULL, terms_days FROM claim WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, newId);
                ps.setObject(3, n == null ? null : n.sheetNumber(), java.sql.Types.INTEGER);
                ps.setString(4, m.corrects() == null ? null : labels.getOrDefault(m.corrects(), m.corrects()));
                ps.setString(5, n == null ? null : n.label());
                ps.setLong(6, ClaimController.nextListed(c, to));
                ps.setString(7, m.splitFrom() == null ? null : labels.getOrDefault(m.splitFrom(), m.splitFrom()));
                ps.setLong(8, m.id());
                ps.executeUpdate();
                claimId = generated(ps);
            }
            exec(c, "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due)"
                    + " SELECT ?, ?, status, by_user, log_date, due FROM claim_log WHERE claim_id = ? ORDER BY id",
                    to, claimId, m.id());
            exec(c, "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text)"
                    + " SELECT ?, ?, by_user, comment_date, text FROM claim_comment WHERE claim_id = ? ORDER BY id",
                    to, claimId, m.id());
            ClaimController.useTags(c, to, m.tags());
        }
        return newId;
    }

    /**
     * Takes the person off the sheet: their claims (with their logs, comments and locks), aliases,
     * patron links either way, pool memberships, holds, watches and statements go; the person is kept,
     * marked as transferred, for what the sheet kept as of past dates.
     */
    private static void leave(Connection c, String sheet, String to, long personId) throws SQLException {
        String mine = "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ?";
        exec(c, "DELETE FROM claim_lock WHERE claim_id IN (" + mine + ")", sheet, personId);
        exec(c, "DELETE FROM claim_comment WHERE claim_id IN (" + mine + ")", sheet, personId);
        exec(c, "DELETE FROM claim_log WHERE claim_id IN (" + mine + ")", sheet, personId);
        exec(c, "DELETE FROM claim WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        exec(c, "DELETE FROM person_alias WHERE person_id = ?", personId);
        exec(c, "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?", personId, personId);
        exec(c, "DELETE FROM pool_member WHERE person_id = ?", personId);
        exec(c, "DELETE FROM person_hold WHERE person_id = ?", personId);
        exec(c, "DELETE FROM person_retirement WHERE person_id = ?", personId);
        exec(c, "DELETE FROM person_watch WHERE person_id = ?", personId);
        exec(c, "DELETE FROM statement WHERE person_id = ?", personId);
        exec(c, "UPDATE person SET contact = NULL, transferred_to = ?, version = version + 1 WHERE id = ?", to,
                personId);
    }

    private static long generated(PreparedStatement ps) throws SQLException {
        try (ResultSet keys = ps.getGeneratedKeys()) {
            keys.next();
            return keys.getLong(1);
        }
    }

    private static void exec(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }
}
