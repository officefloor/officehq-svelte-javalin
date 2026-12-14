package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Transferring a person to another sheet by id; only a steward may. The person arrives on the other
 * sheet with every grade they were given (and its from-date), their terms, contact and aliases, and
 * their claims with their status, dates, notes, tags, frozen figures, logs and comments. Each claim
 * that had a number receives the next number of the other sheet, in the order the claims were opened
 * (by the sheet's today each was opened on, then by the order they were added). Figures a statement
 * bound are kept, as are the person's statements (count, last statement and history); references and
 * settle batches are not carried.
 * Their patron links (both ways), pool memberships, crews (a crew they lead is dropped), holds, watches and closed-period figures are
 * dropped, and the person leaves this sheet entirely. The person keeps this sheet's id as the sheet
 * they came from, and the name they had on it.
 *
 * <p>When the other sheet already has a person whose name or alias equals (as names are compared) the
 * arriving person's name or an alias, the arriving person is merged into them as {@link PersonMerge}
 * does: their claims (renumbered as above, bound figures kept) are listed after the other's in the
 * order they were added, their statements join the other's (the count is the sum; the other's last
 * statement stays theirs, or, having none, becomes the arriving person's), their name and aliases join
 * the other's aliases, and their grades and contact are dropped. The other sheet records the transfer, then the merge.
 */
public final class PersonTransfer {

    private PersonTransfer() {
    }

    /** The transfer form: the id of the sheet to transfer to. */
    public record TransferForm(String to) {
    }

    /**
     * Transfer the person: refused (400) for no sheet id, (403) for anyone but a steward, (422) for
     * this sheet's own id, a retired person (or a retired person to merge into) or an archived other
     * sheet, (409) when their contact is already on the other sheet and they are not merged, (404) for
     * someone not on the sheet.
     * Answers with this sheet's people as stored now.
     */
    public static void transfer(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        TransferForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(TransferForm.class);
        String to = form == null || form.to() == null ? "" : form.to().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("Enter the id of the sheet to transfer to");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can transfer people");
            }
            PersonController.Person person = PersonController.person(c, sheet, id);
            if (person == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            move(c, sheet, user, person, to);
            ctx.json(Map.of("transferred", id, "to", to));
        });
    }

    /**
     * Undo the transfer that brought the person to this sheet: they are transferred back to the sheet
     * they came from, by the transfer's rules, and this sheet records the undo. Refused (403) for anyone
     * but a steward, (422) for a person who did not arrive by transfer or arrived before the sheet's
     * today, (404) for someone not on the sheet.
     */
    public static void undo(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can undo a transfer");
            }
            PersonController.Person person = PersonController.person(c, sheet, id);
            if (person == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            String from;
            Date arrived;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT origin_sheet, arrived_on FROM person WHERE sheet_id = ? AND id = ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    from = rs.getString(1);
                    arrived = rs.getDate(2);
                }
            }
            if (from == null || arrived == null) {
                throw new HttpResponseException(422, "This person did not arrive by transfer");
            }
            if (!arrived.toLocalDate().equals(SheetController.today(c, sheet))) {
                throw new HttpResponseException(422, "A transfer can only be undone on the day it arrived");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            move(c, sheet, user, person, from);
            Audit.change("PERSON_TRANSFER_UNDONE", sheet, user, "name=" + person.name(), "to=" + from);
            Rollup.audit(c, sheet, user, before);
            ctx.json(Map.of("transferred", id, "to", from));
        });
    }

    /** Transfer the person to the other sheet by the transfer's rules (all but the steward check). */
    private static void move(Connection c, String sheet, String user, PersonController.Person person, String to)
            throws SQLException {
            long id = person.id();
            if (to.equals(sheet)) {
                throw new HttpResponseException(422, "A person cannot be transferred to their own sheet");
            }
            if (person.retired()) {
                throw new HttpResponseException(422, "A retired person cannot be transferred");
            }
            SheetController.ensure(c, to, user);
            if (SheetController.isArchived(c, to)) {
                throw new HttpResponseException(422, "The other sheet is archived");
            }
            List<String> names = new ArrayList<>();
            names.add(person.name());
            names.addAll(person.aliases());
            // a person already there with the name or an alias takes the arriving person in, as a merge does
            Long intoId = null;
            for (String name : names) {
                intoId = personIdByName(c, to, name);
                if (intoId == null) {
                    intoId = PersonAliases.personIdByAlias(c, to, name);
                }
                if (intoId != null) {
                    break;
                }
            }
            PersonController.Person into = intoId == null ? null : PersonController.person(c, to, intoId);
            if (into != null && into.retired()) {
                throw new HttpResponseException(422, "A retired person cannot be merged");
            }
            if (into == null && person.contact() != null && contactInUse(c, to, person.contact())) {
                throw new ConflictResponse("That contact is already in use on the other sheet");
            }

            Rollup.Snapshot beforeHere = Rollup.snapshot(c, sheet);
            Rollup.Snapshot beforeThere = Rollup.snapshot(c, to);

            // dropped: what links the person to this sheet's other people and lists
            execute(c, "DELETE FROM person_patron WHERE sheet_id = ? AND (person_id = ? OR patron_id = ?)", sheet, id, id);
            for (String table : List.of("pool_member", "person_watch", "person_hold", "retire_history", "person_retirement")) {
                execute(c, "DELETE FROM " + table + " WHERE sheet_id = ? AND person_id = ?", sheet, id);
            }
            Crews.leave(c, sheet, id);
            execute(c, "DELETE FROM opening_balance WHERE sheet_id = ? AND person_id = ?", sheet, id);
            execute(c, "DELETE FROM period_person_total WHERE person_id = ?"
                    + " AND period_id IN (SELECT id FROM period WHERE sheet_id = ?)", id, sheet);

            if (into == null) {
                // carried: the person (with their tags), their grades and aliases
                ClaimController.useTags(c, to, person.tags());
                // the person goes to the end of the receiving sheet's list
                execute(c, "UPDATE person SET sheet_id = ?, version = version + 1, origin_sheet = ?, origin_name = name,"
                        + " arrived_on = ?,"
                        + " list_pos = (SELECT COALESCE(MAX(q.list_pos), 0) + 1 FROM person q WHERE q.sheet_id = ?)"
                        + " WHERE sheet_id = ? AND id = ?", to, sheet, Date.valueOf(SheetController.today(c, to)), to, sheet, id);
                for (String table : List.of("person_grade", "person_terms", "grade_history", "person_alias", "statement", "person_snapshot")) {
                    execute(c, "UPDATE " + table + " SET sheet_id = ? WHERE sheet_id = ? AND person_id = ?", to, sheet, id);
                }
                moveClaims(c, sheet, to, id);
            } else {
                // merged: the claims follow the other's (in the order they were added), the name and
                // aliases join the other's aliases, and the person leaves this sheet entirely
                moveClaims(c, sheet, to, id);
                List<Long> claims = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_seq")) {
                    ps.setString(1, to);
                    ps.setLong(2, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            claims.add(rs.getLong(1));
                        }
                    }
                }
                for (long claim : claims) {
                    execute(c, "UPDATE claim SET person_id = ?, list_seq = NEXT VALUE FOR claim_list_seq"
                            + " WHERE sheet_id = ? AND id = ?", into.id(), to, claim);
                }
                PersonMerge.combineStatements(c, sheet, id, to, into.id());
                for (String table : List.of("person_alias", "person_grade", "person_terms", "grade_history", "person_snapshot")) {
                    execute(c, "DELETE FROM " + table + " WHERE sheet_id = ? AND person_id = ?", sheet, id);
                }
                execute(c, "DELETE FROM person WHERE sheet_id = ? AND id = ?", sheet, id);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                    for (String alias : names) {
                        ps.setString(1, to);
                        ps.setLong(2, into.id());
                        ps.setString(3, alias);
                        ps.executeUpdate();
                    }
                }
            }

            Audit.change("PERSON_TRANSFERRED", sheet, user, "name=" + person.name(), "to=" + to);
            Rollup.audit(c, sheet, user, beforeHere);
            Audit.change("PERSON_TRANSFERRED", to, user, "name=" + person.name(), "from=" + sheet);
            if (into != null) {
                Audit.change("PERSON_MERGED", to, user, "from=" + person.name(), "into=" + into.name());
            }
            Rollup.audit(c, to, user, beforeThere);
            // the other sheet is kept as it stands now, as this one is after the request
            AsOf.keep(c, to);
    }

    /** A claim of the person: its id, the number it had and the sheet's today it was opened on. */
    private record Moved(long id, String number, LocalDate openedOn, String corrects, String splitFrom,
            String tags) {
    }

    private static void moveClaims(Connection c, String sheet, String to, long id) throws SQLException {
        List<Moved> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.number, (SELECT MIN(l.on_date) FROM claim_log l WHERE l.claim_id = cl.id"
                        + " AND l.status = 'OPEN'), cl.claim_date, cl.corrects, cl.split_from, cl.tags"
                        + " FROM claim cl WHERE cl.sheet_id = ? AND cl.person_id = ? ORDER BY cl.id")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date opened = rs.getDate(3) != null ? rs.getDate(3) : rs.getDate(4);
                    claims.add(new Moved(rs.getLong(1), rs.getString(2), opened.toLocalDate(),
                            rs.getString(5), rs.getString(6), rs.getString(7)));
                }
            }
        }
        // a claim's number and reference belong to this sheet; its statement binding goes with it
        execute(c, "UPDATE claim SET sheet_id = ?, number = NULL, ref = NULL, ref_key = NULL,"
                + " settle_batch = NULL WHERE sheet_id = ? AND person_id = ?", to, sheet, id);
        Set<String> tags = new LinkedHashSet<>();
        for (Moved claim : claims) {
            execute(c, "UPDATE claim_log SET sheet_id = ? WHERE sheet_id = ? AND claim_id = ?", to, sheet, claim.id());
            execute(c, "UPDATE claim_comment SET sheet_id = ? WHERE sheet_id = ? AND claim_id = ?", to, sheet, claim.id());
            execute(c, "UPDATE claim_line SET sheet_id = ? WHERE sheet_id = ? AND claim_id = ?", to, sheet, claim.id());
            execute(c, "UPDATE claim_bind SET sheet_id = ? WHERE sheet_id = ? AND claim_id = ?", to, sheet, claim.id());
            if (claim.tags() != null) {
                tags.addAll(ClaimController.readTags(claim.tags()));
            }
        }
        // numbered claims take the other sheet's next numbers in the order they were opened
        List<Moved> numbered = new ArrayList<>(claims.stream().filter(m -> m.number() != null).toList());
        numbered.sort((a, b) -> a.openedOn().equals(b.openedOn()) ? Long.compare(a.id(), b.id())
                : a.openedOn().compareTo(b.openedOn()));
        Map<String, String> renumbered = new HashMap<>();
        for (Moved claim : numbered) {
            LocalDate dueBy;
            try (PreparedStatement ps = c.prepareStatement("SELECT due_by FROM claim WHERE id = ?")) {
                ps.setLong(1, claim.id());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    dueBy = rs.getDate(1).toLocalDate();
                }
            }
            String number = ClaimController.nextNumber(c, to, dueBy);
            renumbered.put(claim.number(), number);
            execute(c, "UPDATE claim SET number = ? WHERE id = ?", number, claim.id());
        }
        // a correction or split naming a claim that came along names its new number
        for (Moved claim : claims) {
            if (claim.corrects() != null && renumbered.containsKey(claim.corrects())) {
                execute(c, "UPDATE claim SET corrects = ? WHERE id = ?", renumbered.get(claim.corrects()), claim.id());
            }
            if (claim.splitFrom() != null && renumbered.containsKey(claim.splitFrom())) {
                execute(c, "UPDATE claim SET split_from = ? WHERE id = ?", renumbered.get(claim.splitFrom()), claim.id());
            }
        }
        ClaimController.useTags(c, to, new ArrayList<>(tags));
    }

    /** The id of the person on the sheet with this name (compared as names are), or null. */
    private static Long personIdByName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static boolean contactInUse(Connection c, String sheet, String contact) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void execute(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }
}
