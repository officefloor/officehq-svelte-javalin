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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Transferring a person to another sheet. The person arrives on the other sheet as a new person
 * with every grade they were given (and its from-date), their terms, contact and aliases, and their
 * claims (status, dates, note, tags, frozen figures, logs and comments kept); they leave this sheet
 * entirely. When a person on the other sheet already has their name or an alias (as names are
 * compared), the arriving person is merged into that person instead, as a merge does.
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
     * each was opened, then by the order they were added); a figure a statement bound is kept, their
     * statements come with them (counted with those of whoever they merge into, whose last statement
     * stays last), and references are not carried. Patron links, pool memberships,
     * holds and watches are dropped. Refused (409) for anyone but a steward, a retired person, this
     * sheet's own id, an archived other sheet, or a contact already on the other sheet; a name or
     * alias already on the other sheet merges the person into whoever has it there (refused when
     * that is more than one person, or they are retired);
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
            return move(c, sheet, to, personId, by);
        }));
        ctx.json(done);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer-undo — on the sheet a transfer brought the
     * person to, a steward undoes it on the same sheet's today they arrived: the person is
     * transferred back to the sheet they came from by the transfer's rules and audit lines, then this
     * sheet writes PERSON_TRANSFER_UNDONE (and the figures that moved). Refused (409) for anyone but
     * a steward, a person who did not arrive by a transfer, or on any later day (and whatever a
     * transfer refuses); 404 when the person is not on the sheet. A refusal writes nothing.
     */
    public static void undo(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        Transferred done = Audit.held(() -> Database.transaction(c -> {
            String from;
            LocalDate on;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT transferred_from, transferred_on FROM person WHERE id = ? AND sheet_id = ?"
                            + " AND merged_into IS NULL AND transferred_to IS NULL")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new io.javalin.http.NotFoundResponse("No such person");
                    }
                    from = rs.getString(1);
                    java.sql.Date d = rs.getDate(2);
                    on = d == null ? null : d.toLocalDate();
                }
            }
            if (from == null || on == null) {
                throw new ConflictResponse("The person did not arrive by a transfer");
            }
            // Both sheets are locked in the transfer's order; this sheet's figures before the undo.
            Rollup.Snapshot here;
            if (sheet.compareTo(from) < 0) {
                here = Rollup.before(c, sheet);
                Rollup.before(c, from);
            } else {
                Rollup.before(c, from);
                here = Rollup.before(c, sheet);
            }
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can undo a transfer");
            }
            if (!on.equals(SheetController.today(c, sheet))) {
                throw new ConflictResponse("A transfer can only be undone on the day the person arrived");
            }
            PersonController.Person person = PersonController.person(c, sheet, personId);
            Transferred back = move(c, sheet, from, personId, by);
            Audit.change("PERSON_TRANSFER_UNDONE", sheet, by, "name=" + person.name(), "to=" + from);
            here.audit(c, by);
            return back;
        }));
        ctx.json(done);
    }

    /**
     * Transfers the person {@code personId} from the sheet to the sheet {@code to} (which exists), by
     * the transfer's rules, writing its audit lines: their id there.
     */
    private static Transferred move(Connection c, String sheet, String to, long personId, String by)
            throws SQLException {
        {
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
            PersonController.Person into = mergeTarget(c, to, person);
            long newId;
            if (into == null) {
                PersonController.requireUniqueName(c, to, person.name(), null, personId);
                for (String alias : person.aliases()) {
                    PersonController.requireUniqueName(c, to, alias, null, personId);
                }
                PersonController.requireUniqueContact(c, to, person.contact(), null);
                newId = arrive(c, sheet, to, person);
            } else {
                if (into.retiredFrom() != null) {
                    throw new ConflictResponse("A retired person cannot be merged");
                }
                // The joined names must still be unique across the other sheet's tree.
                Set<String> treeKeys = PersonController.treeKeys(c, to, personId);
                for (String name : names(person)) {
                    if (treeKeys.contains(key(name))) {
                        throw new ConflictResponse("That name is already in use");
                    }
                }
                newId = into.id();
                mergeInto(c, sheet, to, person, newId);
            }
            leave(c, sheet, to, personId);

            Audit.change("PERSON_TRANSFERRED", sheet, by, "name=" + person.name(), "to=" + to);
            here.audit(c, by);
            Audit.change("PERSON_TRANSFERRED", to, by, "name=" + person.name(), "from=" + sheet);
            if (into != null) {
                Audit.change("PERSON_MERGED", to, by, "from=" + person.name(), "into=" + into.name());
            }
            there.audit(c, by);
            return new Transferred(to, newId);
        }
    }

    /** The person's name and aliases. */
    private static List<String> names(PersonController.Person person) {
        List<String> out = new ArrayList<>();
        out.add(person.name());
        out.addAll(person.aliases());
        return out;
    }

    /** A name as names are compared: trimmed and lower-cased. */
    private static String key(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * The person on the sheet {@code to} whose name or an alias is, as names are compared, the
     * arriving person's name or one of their aliases; null when there is none. Refused (409) when
     * these name more than one person there.
     */
    private static PersonController.Person mergeTarget(Connection c, String to, PersonController.Person person)
            throws SQLException {
        Set<String> keys = new HashSet<>();
        for (String name : names(person)) {
            keys.add(key(name));
        }
        Set<Long> found = new LinkedHashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name_key FROM person WHERE sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL"
                        + " UNION ALL SELECT a.person_id, a.alias_key FROM person_alias a JOIN person p ON p.id = a.person_id"
                        + " WHERE a.sheet_id = ? AND p.merged_into IS NULL AND p.transferred_to IS NULL")) {
            ps.setString(1, to);
            ps.setString(2, to);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (keys.contains(rs.getString(2))) {
                        found.add(rs.getLong(1));
                    }
                }
            }
        }
        if (found.isEmpty()) {
            return null;
        }
        if (found.size() > 1) {
            throw new ConflictResponse("The person's names belong to more than one person on the other sheet");
        }
        return PersonController.person(c, to, found.iterator().next());
    }

    /**
     * Merges the arriving person into the person {@code intoId} on the sheet {@code to}, as a merge
     * does: their claims are listed after the other's (taking the other sheet's numbers, each keeping
     * any figure a statement bound), their statements join the other's, their aliases and name become the other's aliases; their grades,
     * terms and contact are not carried.
     */
    private static void mergeInto(Connection c, String sheet, String to, PersonController.Person person, long intoId)
            throws SQLException {
        exec(c, "INSERT INTO person_alias (sheet_id, person_id, alias)"
                + " SELECT ?, ?, alias FROM person_alias WHERE sheet_id = ? AND person_id = ? ORDER BY id",
                to, intoId, sheet, person.id());
        exec(c, "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)", to, intoId, person.name());
        moveClaims(c, sheet, to, person.id(), intoId);
        StatementController.carry(c, sheet, person.id(), to, intoId);
        exec(c, "UPDATE person SET version = version + 1 WHERE id = ?", intoId);
    }

    /** Adds the person, with their grades, aliases, claims and statements, to the sheet {@code to}: their id there. */
    private static long arrive(Connection c, String sheet, String to, PersonController.Person person)
            throws SQLException {
        long newId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, terms_days, contact, transferred_from, tags) VALUES (?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, to);
            ps.setString(2, person.name());
            ps.setObject(3, person.terms(), java.sql.Types.INTEGER);
            ps.setString(4, person.contact());
            ps.setString(5, sheet);
            ps.setString(6, person.tags());
            ps.executeUpdate();
            newId = generated(ps);
        }
        exec(c, "UPDATE person SET transferred_on = ? WHERE id = ?", java.sql.Date.valueOf(SheetController.today(c, to)),
                newId);
        ClaimController.useTags(c, to, person.tags());
        exec(c, "INSERT INTO person_grade (sheet_id, person_id, grade, from_date)"
                + " SELECT ?, ?, grade, from_date FROM person_grade WHERE sheet_id = ? AND person_id = ?",
                to, newId, sheet, person.id());
        // the person's own terms move whole: those from the beginning of time and every dated record
        exec(c, "UPDATE person SET terms_days = (SELECT o.terms_days FROM person o WHERE o.id = ?) WHERE id = ?",
                person.id(), newId);
        exec(c, "INSERT INTO person_terms (sheet_id, person_id, from_date, terms_days)"
                + " SELECT ?, ?, from_date, terms_days FROM person_terms WHERE sheet_id = ? AND person_id = ?",
                to, newId, sheet, person.id());
        exec(c, "INSERT INTO person_alias (sheet_id, person_id, alias)"
                + " SELECT ?, ?, alias FROM person_alias WHERE sheet_id = ? AND person_id = ? ORDER BY id",
                to, newId, sheet, person.id());
        moveClaims(c, sheet, to, person.id(), newId);
        StatementController.carry(c, sheet, person.id(), to, newId);
        return newId;
    }

    /**
     * Copies the claims of the person {@code fromId} on the sheet to the person {@code newId} on the
     * sheet {@code to}, listed after the claims there.
     */
    private static void moveClaims(Connection c, String sheet, String to, long fromId, long newId)
            throws SQLException {
        // The claims, in the order they are listed (oldest first), so they keep that order there.
        List<Moving> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.claim_label, cl.due_by, cl.tags, cl.corrects, cl.split_from,"
                        + " COALESCE((SELECT MIN(l.log_date) FROM claim_log l WHERE l.claim_id = cl.id AND l.status = 'OPEN'),"
                        + " cl.claim_date)"
                        + " FROM claim cl WHERE cl.sheet_id = ? AND cl.person_id = ? ORDER BY cl.listed")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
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
                            + " stated, stated_due, corrects, claim_label, status, amount, listed, due_by, due_by_set, deferred_until,"
                            + " proofs, proof_photos, split_from, late_entry, reminded_on, ref, tags, void_reason, edited_by,"
                            + " settle_batch, terms_days, escalated, waived)"
                            + " SELECT ?, ?, claim_date, note, ?, opened_by, settled_due,"
                            + " stated, stated_due, ?, ?, status, amount, ?, due_by, due_by_set, deferred_until,"
                            + " proofs, proof_photos, ?, late_entry, reminded_on, NULL, tags, void_reason, edited_by,"
                            + " NULL, terms_days, escalated, waived FROM claim WHERE id = ?",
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
            exec(c, "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit, line_date)"
                    + " SELECT ?, ?, label, qty, unit, line_date FROM claim_line WHERE claim_id = ? ORDER BY id",
                    to, claimId, m.id());
            ClaimController.useTags(c, to, m.tags());
        }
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
        exec(c, "DELETE FROM claim_line WHERE claim_id IN (" + mine + ")", sheet, personId);
        exec(c, "DELETE FROM claim_log WHERE claim_id IN (" + mine + ")", sheet, personId);
        exec(c, "DELETE FROM claim WHERE sheet_id = ? AND person_id = ?", sheet, personId);
        exec(c, "DELETE FROM person_alias WHERE person_id = ?", personId);
        exec(c, "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?", personId, personId);
        exec(c, "DELETE FROM pool_member WHERE person_id = ?", personId);
        CrewController.transferOut(c, personId);
        exec(c, "DELETE FROM person_hold WHERE person_id = ?", personId);
        exec(c, "DELETE FROM person_retirement WHERE person_id = ?", personId);
        exec(c, "DELETE FROM person_snapshot WHERE person_id = ?", personId);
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
