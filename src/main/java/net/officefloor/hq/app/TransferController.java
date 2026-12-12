package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Transferring a person to another sheet, by a steward of this sheet. The person arrives on the other
 * sheet with their grades (each with its from-date), terms, contact and aliases, and their claims with
 * their status, dates, notes, tags, frozen figures and logs. Each numbered claim takes the other
 * sheet's next number, in the order the claims were opened (by the sheet's today when each was
 * opened, then in the order they were added); any figure a statement bound is kept, their statements
 * go with them, and a claim's reference is not carried. The person leaves this sheet
 * entirely: their patron links, pool memberships, holds, watches and closed-period
 * figures are dropped. A sheet never loaded is started empty, as loading it would. Anyone but a
 * steward, a retired person, this sheet's own id, an archived sheet, or (unless merged, below) a name, alias or contact already on the other sheet is refused and nothing
 * changes. A name or alias already used on any sheet of the other sheet's tree is refused too.
 * Where the person's name or an alias is (regardless of case) the name or an alias of one person on
 * the other sheet, they are merged into that person instead, as a merge does: their claims are
 * listed after that person's (numbered as above, any bound figure kept), their statements are added
 * to that person's (whose last statement stays theirs, or, having none, becomes the transferred
 * person's last), their name and aliases
 * become that person's aliases, and their grades, contact and the rest are dropped; that person
 * retired, or more than one such person, is refused.
 * The person keeps, on the other sheet, the id of the sheet they came from (their origin).
 */
public final class TransferController {

    private TransferController() {
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/transfer: the id of the sheet to transfer to. */
    public record TransferRequest(String to) {
    }

    private record Who(long id, String name, String grade, boolean retired, Integer terms, String contact,
            String origin, LocalDate arrivedOn) {
    }

    /** A claim moving: its id here, the day it was opened (null: never), its due-by, and whether it had a number. */
    private record Moving(long id, LocalDate opened, LocalDate dueBy, boolean numbered, List<String> tags) {
    }

    /** POST /api/sheets/{id}/people/{personId}/transfer — transfer the person to another sheet. */
    public static void transfer(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        TransferRequest body = ctx.bodyAsClass(TransferRequest.class);
        if (body == null || body.to() == null || body.to().isBlank()) {
            throw new BadRequestResponse("Type the id of the sheet to transfer to");
        }
        String target = body.to().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Audit.commitAndRecord(c, move(c, sheet, target, personId, user, false));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.status(204);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer-undo — a steward of this sheet transfers a
     * person who arrived here by a transfer back to the sheet they came from, on the same sheet's
     * today they arrived, by the transfer's rules and lines; this sheet then records
     * PERSON_TRANSFER_UNDONE (and its figures as they moved over the whole undo).
     */
    public static void undo(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String origin;
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT origin, name FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person");
                        }
                        origin = rs.getString(1);
                        name = rs.getString(2);
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can undo a transfer");
                }
                if (origin == null) {
                    throw new ConflictResponse("This person did not arrive by a transfer");
                }
                Rollup.Snapshot before = Rollup.take(c, sheet);
                List<String> lines = move(c, sheet, origin, personId, user, true);
                lines.add(Audit.entry("PERSON_TRANSFER_UNDONE", sheet, user, "name=" + name, "to=" + origin));
                lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                Audit.commitAndRecord(c, lines);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.status(204);
    }

    /**
     * Transfers the person from {@code sheet} to {@code target} within the connection's transaction
     * and returns the audit lines to record; refuses (throws) when the transfer may not be made. When
     * {@code undo}, the person must have come from {@code target} on this sheet's today.
     */
    private static List<String> move(Connection c, String sheet, String target, long personId, String user,
            boolean undo) throws SQLException {
        // a sheet never loaded is started empty, as loading it would (undone if the transfer is refused)
        if (!target.equals(sheet) && Parents.exists(c, sheet)) {
            SheetController.start(c, target, user);
        }
        // both sheets locked, always in the same order, so two transfers never wait on each other
        if (sheet.compareTo(target) <= 0) {
            Rollup.lockSheet(c, sheet);
            if (!target.equals(sheet)) {
                Rollup.lockSheet(c, target);
            }
        } else {
            Rollup.lockSheet(c, target);
            Rollup.lockSheet(c, sheet);
        }
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("Only a steward can transfer people");
        }
        Who who = lock(c, sheet, personId);
        if (who == null) {
            throw new NotFoundResponse("No such person");
        }
        if (undo && (!target.equals(who.origin()) || who.arrivedOn() == null
                || !who.arrivedOn().equals(SheetController.today(c, sheet)))) {
            throw new ConflictResponse("A transfer can only be undone on the day the person arrived");
        }
        if (target.equals(sheet)) {
            throw new ConflictResponse("A person cannot be transferred to their own sheet");
        }
        if (who.retired()) {
            throw new ConflictResponse("A retired person cannot be transferred");
        }
        if (SheetController.isArchived(c, target)) {
            throw new ConflictResponse("The other sheet is archived: it can not be changed");
        }
        List<String> aliases = PersonController.aliasesOf(c, personId);
        Into into = mergeTarget(c, target, who.name(), aliases);
        if (into == null) {
            PersonController.refuseNameInUse(c, target, who.name(), personId);
            for (String alias : aliases) {
                PersonController.refuseNameInUse(c, target, alias, personId);
            }
            PersonController.refuseContactInUse(c, target, who.contact(), null);
        } else {
            if (into.retired()) {
                throw new ConflictResponse("A retired person cannot be merged");
            }
            // the other sheet's tree is checked as for any name (the merged contact is dropped)
            for (String name : names(who.name(), aliases)) {
                if (PersonController.usedInTree(c, target, name)) {
                    throw new ConflictResponse("That name is already in use on a sheet of the other sheet's tree");
                }
            }
        }

        Rollup.Snapshot sheetBefore = Rollup.take(c, sheet);
        Rollup.Snapshot targetBefore = Rollup.take(c, target);

        if (into == null) {
            long newId = copyPerson(c, sheet, target, who, aliases);
            copyClaims(c, sheet, target, personId, newId);
            Statements.carry(c, personId, target, newId);
        } else {
            copyClaims(c, sheet, target, personId, into.id());
            Statements.carry(c, personId, target, into.id());
            mergeAliases(c, target, into.id(), names(who.name(), aliases));
        }
        remove(c, personId);

        List<String> lines = new ArrayList<>();
        lines.add(Audit.entry("PERSON_TRANSFERRED", sheet, user, "name=" + who.name(), "to=" + target));
        lines.addAll(Rollup.lines(sheetBefore, Rollup.take(c, sheet), sheet, user));
        lines.add(Audit.entry("PERSON_TRANSFERRED", target, user, "name=" + who.name(), "from=" + sheet));
        if (into != null) {
            lines.add(Audit.entry("PERSON_MERGED", target, user, "from=" + who.name(), "into=" + into.name()));
        }
        lines.addAll(Rollup.lines(targetBefore, Rollup.take(c, target), target, user));
        return lines;
    }

    /** The person on the other sheet a transferred person merges into. */
    private record Into(long id, String name, boolean retired) {
    }

    /** The name and the aliases, in that order. */
    private static List<String> names(String name, List<String> aliases) {
        List<String> all = new ArrayList<>();
        all.add(name);
        all.addAll(aliases);
        return all;
    }

    /**
     * The one person on the other sheet whose name or alias is (regardless of case) the arriving
     * person's name or one of their aliases, locked until the transaction ends; null when there is
     * none. More than one such person is refused.
     */
    private static Into mergeTarget(Connection c, String target, String name, List<String> aliases)
            throws SQLException {
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>();
        for (String n : names(name, aliases)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?) "
                            + "UNION SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
                ps.setString(1, target);
                ps.setString(2, n.strip());
                ps.setString(3, target);
                ps.setString(4, n.strip());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                    }
                }
            }
        }
        if (ids.isEmpty()) {
            return null;
        }
        if (ids.size() > 1) {
            throw new ConflictResponse("The person's name and aliases match more than one person on the other sheet");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, ids.iterator().next());
            ps.setString(2, target);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new Into(rs.getLong(1), rs.getString(2), rs.getDate(3) != null);
            }
        }
    }

    /**
     * The arriving name and aliases become aliases of the person merged into, as a merge does;
     * one written exactly as their name or an alias they already have is not repeated.
     */
    private static void mergeAliases(Connection c, String target, long intoId, List<String> names)
            throws SQLException {
        java.util.Set<String> have = new java.util.HashSet<>(PersonController.aliasesOf(c, intoId));
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ?")) {
            ps.setLong(1, intoId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    have.add(rs.getString(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
            for (String n : names) {
                if (have.add(n)) {
                    ps.setString(1, target);
                    ps.setLong(2, intoId);
                    ps.setString(3, n);
                    PersonController.insertOrUpdate(ps);
                }
            }
        }
    }

    /** The person on the sheet, locked until the transaction ends; null when there is none. */
    private static Who lock(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, retired_from, terms, contact, origin, arrived_on FROM person "
                        + "WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new Who(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getDate(4) != null,
                                rs.getObject(5, Integer.class), rs.getString(6), rs.getString(7),
                                rs.getDate(8) == null ? null : rs.getDate(8).toLocalDate())
                        : null;
            }
        }
    }

    /** Adds the person to the other sheet with their grades, terms, contact and aliases; returns their new id. */
    private static long copyPerson(Connection c, String from, String target, Who who, List<String> aliases) throws SQLException {
        long newId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, grade, terms, contact, origin, arrived_on, list_pos) VALUES (?, ?, ?, ?, ?, ?, ?, "
                    + "(SELECT COALESCE(MAX(e.list_pos), 0) + 1 FROM person e WHERE e.sheet_id = ?))",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, target);
            ps.setString(2, who.name());
            ps.setString(3, who.grade());
            ps.setObject(4, who.terms());
            ps.setString(5, who.contact());
            ps.setString(6, from);
            ps.setDate(7, Date.valueOf(SheetController.today(c, target)));
            ps.setString(8, target);
            PersonController.insertOrUpdate(ps);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (person_id, from_date, grade) "
                        + "SELECT ?, from_date, grade FROM person_grade WHERE person_id = ? ORDER BY from_date")) {
            ps.setLong(1, newId);
            ps.setLong(2, who.id());
            ps.executeUpdate();
        }
        // a grade the person was given that the other sheet does not have is added to it
        java.util.LinkedHashSet<String> given = new java.util.LinkedHashSet<>();
        given.add(who.grade());
        given.addAll(Grades.history(c, newId, who.grade()).stream().map(Grades.GradeFrom::grade).toList());
        for (String g : given) {
            if (!Grades.exists(c, target, g)) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO grade_added (sheet_id, grade) VALUES (?, ?)")) {
                    ps.setString(1, target);
                    ps.setString(2, g);
                    ps.executeUpdate();
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_terms (person_id, from_date, terms) "
                        + "SELECT ?, from_date, terms FROM person_terms WHERE person_id = ? ORDER BY from_date")) {
            ps.setLong(1, newId);
            ps.setLong(2, who.id());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
            for (String alias : aliases) {
                ps.setString(1, target);
                ps.setLong(2, newId);
                ps.setString(3, alias);
                PersonController.insertOrUpdate(ps);
            }
        }
        return newId;
    }

    /**
     * Copies the person's claims to the other sheet, in the order they were added (so they list as
     * they did), with their logs; then numbers the numbered ones in the order they were opened.
     */
    private static void copyClaims(Connection c, String sheet, String target, long fromId, long intoId)
            throws SQLException {
        List<Moving> moving = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.CLAIM_COLUMNS + ", (SELECT MIN(l.on_date) FROM claim_log l "
                        + "WHERE l.claim_id = claim.id AND l.status = 'OPEN') FROM claim "
                        + "WHERE sheet_id = ? AND person_id = ? ORDER BY list_seq FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            try (ResultSet rs = ps.executeQuery()) {
                int openedColumn = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    ClaimController.Claim claim = ClaimController.claimOf(rs);
                    Date opened = rs.getDate(openedColumn);
                    moving.add(new Moving(claim.id(), opened == null ? null : opened.toLocalDate(),
                            LocalDate.parse(claim.dueBy()), claim.number() != null, claim.tags()));
                }
            }
        }
        List<long[]> copies = new ArrayList<>(); // {old id, new id}
        for (Moving m : moving) {
            long newId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, number, settled_due, "
                            + "opened_by, stated, stated_due, corrects, due_by, deferred_until, proofs, split_from, "
                            + "locked_by, late_entry, reminded, escalated, ref, tags, void_reason, edited_by, batch, terms, lines, proof_photos, due_by_set) "
                            + "SELECT ?, ?, amount, claim_date, note, status, NULL, settled_due, opened_by, stated, stated_due, "
                            + "corrects, due_by, deferred_until, proofs, split_from, locked_by, late_entry, reminded, escalated, "
                            + "NULL, tags, void_reason, edited_by, NULL, terms, lines, proof_photos, due_by_set FROM claim WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, target);
                ps.setLong(2, intoId);
                ps.setLong(3, m.id());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    newId = keys.getLong(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_log (claim_id, status, by_user, on_date, due) "
                            + "SELECT ?, status, by_user, on_date, due FROM claim_log WHERE claim_id = ? ORDER BY id")) {
                ps.setLong(1, newId);
                ps.setLong(2, m.id());
                ps.executeUpdate();
            }
            ClaimController.recordTags(c, target, m.tags());
            copies.add(new long[] {m.id(), newId});
        }
        // numbered claims take the other sheet's next numbers, in the order they were opened
        List<Integer> numbered = new ArrayList<>();
        for (int i = 0; i < moving.size(); i++) {
            if (moving.get(i).numbered()) {
                numbered.add(i);
            }
        }
        numbered.sort(Comparator
                .comparing((Integer i) -> moving.get(i).opened(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(i -> moving.get(i).id()));
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET number = ? WHERE id = ?")) {
            for (int i : numbered) {
                ps.setString(1, ClaimController.nextNumber(c, target, moving.get(i).dueBy()));
                ps.setLong(2, copies.get(i)[1]);
                ps.executeUpdate();
            }
        }
    }

    /** Removes the person and everything of theirs from this sheet. */
    private static void remove(Connection c, long personId) throws SQLException {
        for (String sql : List.of(
                "DELETE FROM plan_claim WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan_pause WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan_change WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)",
                "DELETE FROM plan WHERE person_id = ?",
                "DELETE FROM claim_comment WHERE claim_id IN (SELECT id FROM claim WHERE person_id = ?)",
                "DELETE FROM claim_log WHERE claim_id IN (SELECT id FROM claim WHERE person_id = ?)",
                "DELETE FROM claim WHERE person_id = ?",
                "DELETE FROM statement WHERE person_id = ?",
                "DELETE FROM person_hold WHERE person_id = ?",
                "DELETE FROM person_retirement WHERE person_id = ?",
                "DELETE FROM person_watch WHERE person_id = ?",
                "DELETE FROM person_grade WHERE person_id = ?",
                "DELETE FROM person_terms WHERE person_id = ?",
                "DELETE FROM person_alias WHERE person_id = ?",
                "DELETE FROM pool_member WHERE person_id = ?",
                "DELETE FROM crew_member WHERE person_id = ?",
                "UPDATE crew SET lead_id = NULL WHERE lead_id = ?",
                "DELETE FROM period_person_total WHERE person_id = ?",
                "DELETE FROM period_opening WHERE person_id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, personId);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?")) {
            ps.setLong(1, personId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            ps.executeUpdate();
        }
    }
}
