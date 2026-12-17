package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A person's transfer to another sheet. Only a steward of this sheet may transfer (403); a retired
 * person, this sheet's own id, an archived other sheet, a contact of the person used on the other
 * sheet, and a name or alias used on another sheet of the other sheet's tree are refused (409).
 * When the person's name or an alias is (as names are compared) a name or alias of a person already
 * on the other sheet, the arriving person is merged into them there exactly as a merge does (claims
 * listed after theirs keeping their statement-bound figures, aliases joined, statement counts added; their contact is dropped, so it
 * is not checked); names matching more than one person there, or a retired one, are refused (409). The person arrives on the other sheet (made empty
 * when it was never used) with every grade they were given, their terms, contact and aliases, and
 * their claims with status, dates, notes, tags, frozen figures, logs and comments. Each claim that
 * had a number takes the other sheet's next number, in the order the claims were opened (the
 * sheet's today when each was opened, then the order they were added); a correction or split names
 * the new number of the claim it names. Statement-bound figures are kept, as are the person's
 * statements; references, settle batches and editor locks are not carried. The person leaves this
 * sheet entirely: patron links (either way), pool memberships, watches, holds and closed
 * periods' figures are dropped. Each sheet records {@code PERSON_TRANSFERRED} (the other sheet then
 * {@code PERSON_MERGED} when merged) followed by its rollup lines. The person shows the sheet they came from as their origin.
 */
public final class TransferController {

    private TransferController() {
    }

    public record TransferRequest(String toSheet) {
    }

    /** The person's name, and the name of the person on the other sheet they were merged into (null: none). */
    private record Moved(String name, String mergedInto) {
    }

    /** POST /api/sheets/{id}/people/{personId}/transfer — body {@code {"toSheet": "..."}}. */
    public static void transfer(Context ctx) throws Exception {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String user = Audit.user(ctx);
        TransferRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(TransferRequest.class);
        String target = body == null || body.toSheet() == null ? "" : body.toSheet().trim();
        if (target.isEmpty()) {
            throw new BadRequestResponse("Enter the sheet to transfer to.");
        }
        if (target.equals(sheet)) {
            throw new ConflictResponse("A person cannot be transferred to their own sheet.");
        }
        lockBoth(sheet, target, () -> {
            run(ctx, sheet, target, personId, user);
        });
    }

    private interface Locked {
        void run() throws Exception;
    }

    /** Runs with both sheets' locks, always taken in the same order. */
    private static void lockBoth(String sheet, String target, Locked body) throws Exception {
        String first = sheet.compareTo(target) < 0 ? sheet : target;
        String second = first.equals(sheet) ? target : sheet;
        synchronized (Rollup.lock(first)) {
            synchronized (Rollup.lock(second)) {
                body.run();
            }
        }
    }

    /** The transfer itself, run with both sheets' locks held: moves the person and records each sheet's lines. */
    private static String run(Context ctx, String sheet, String target, long personId, String user) throws Exception {
                Rollup.Snapshot sourceBefore = Rollup.snapshot(sheet);
                Rollup.Snapshot targetBefore = Rollup.snapshot(target);
                Moved moved = move(sheet, target, personId, user);
                String name = moved.name();
                Audit.change("PERSON_TRANSFERRED", sheet, user, "name=" + name, "to=" + target);
                Rollup.record(ctx, sheet, sourceBefore, Rollup.snapshot(sheet));
                Audit.change("PERSON_TRANSFERRED", target, user, "name=" + name, "from=" + sheet);
                if (moved.mergedInto() != null) {
                    Audit.change("PERSON_MERGED", target, user, "from=" + name, "into=" + moved.mergedInto());
                }
                Rollup.record(ctx, target, targetBefore, Rollup.snapshot(target));
                ctx.json(Map.of("name", name, "toSheet", target));
                return name;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer-undo — undoes the transfer that brought the
     * person to this sheet: only a steward of this sheet (403), and only on the sheet's today they
     * arrived, for a person who arrived by transfer (409). The person is transferred back to the
     * sheet they came from exactly as a transfer does, then this sheet records
     * {@code PERSON_TRANSFER_UNDONE} followed by its rollup lines.
     */
    public static void undo(Context ctx) throws Exception {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String user = Audit.user(ctx);
        String target = arrival(sheet, personId, user);
        lockBoth(sheet, target, () -> {
            if (!target.equals(arrival(sheet, personId, user))) {
                throw new ConflictResponse("The person's transfer changed meanwhile; re-load the sheet.");
            }
            Rollup.Snapshot before = Rollup.snapshot(sheet);
            String name = run(ctx, sheet, target, personId, user);
            Audit.change("PERSON_TRANSFER_UNDONE", sheet, user, "name=" + name, "to=" + target);
            Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
        });
    }

    /** The sheet the person came from, refusing anyone but a steward, a later day and a person who did not arrive by transfer. */
    private static String arrival(String sheet, long personId, String user) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ForbiddenResponse("Only a steward can undo a transfer.");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT origin_sheet, arrived_on FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person");
                    }
                    String origin = rs.getString(1);
                    java.sql.Date arrived = rs.getDate(2);
                    if (origin == null || arrived == null) {
                        throw new ConflictResponse("This person did not arrive by transfer.");
                    }
                    if (!arrived.toLocalDate().equals(SheetController.today(c, sheet))) {
                        throw new ConflictResponse("A transfer can only be undone on the day the person arrived.");
                    }
                    return origin;
                }
            }
        }
    }

    /** Moves the person and everything they carry in one transaction, merging them where their name is taken. */
    private static Moved move(String sheet, String target, long personId, String user) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can transfer a person.");
                }
                String name;
                String contact;
                boolean retired;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, contact, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person");
                        }
                        name = rs.getString(1);
                        contact = rs.getString(2);
                        retired = rs.getDate(3) != null;
                    }
                }
                if (retired) {
                    throw new ConflictResponse("A retired person cannot be transferred.");
                }
                try (PreparedStatement ps = c.prepareStatement("MERGE INTO sheet (id) KEY (id) VALUES (?)")) {
                    ps.setString(1, target);
                    ps.executeUpdate();
                }
                if (Archive.is(c, target)) {
                    throw new ConflictResponse("The other sheet is archived: nothing on it can be changed.");
                }
                Long intoId = refuseTaken(c, sheet, target, personId, name, contact);

                // Claims and what they carry.
                renumber(c, target, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET sheet_id = ?, ref = NULL, ref_key = NULL,"
                                + " batch = NULL, locked_by = NULL WHERE person_id = ?")) {
                    ps.setString(1, target);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
                for (String table : List.of("claim_log", "claim_comment", "claim_line")) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE " + table + " SET sheet_id = ?"
                            + " WHERE claim_id IN (SELECT id FROM claim WHERE person_id = ?)")) {
                        ps.setString(1, target);
                        ps.setLong(2, personId);
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT tags FROM claim WHERE person_id = ? AND tags IS NOT NULL"
                                + " UNION ALL SELECT tags FROM person WHERE id = ? AND tags IS NOT NULL")) {
                    ps.setLong(1, personId);
                    ps.setLong(2, personId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ClaimController.recordTags(c, target, rs.getString(1));
                        }
                    }
                }
                // Aliases go with the person.
                try (PreparedStatement ps = c.prepareStatement("UPDATE person_alias SET sheet_id = ? WHERE person_id = ?")) {
                    ps.setString(1, target);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
                // Dropped: everything tying them to this sheet.
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
                // A crew they lead stays, with its members, and no lead; their memberships go with
                // the others below.
                try (PreparedStatement ps = c.prepareStatement("UPDATE crew SET lead_id = NULL WHERE lead_id = ?")) {
                    ps.setLong(1, personId);
                    ps.executeUpdate();
                }
                for (String table : List.of("pool_member", "crew_member", "person_watch", "person_hold", "person_retirement",
                        "period_person_total", "period_opening", "person_snapshot_line")) {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + table + " WHERE person_id = ?")) {
                        ps.setLong(1, personId);
                        ps.executeUpdate();
                    }
                }
                String mergedInto = null;
                if (intoId != null) {
                    // Merged straight from this sheet: their row never lands on the other sheet,
                    // where their name is the other person's.
                    mergedInto = PersonController.mergeRows(c, sheet, target, personId, intoId)[1];
                } else {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET sheet_id = ?, origin_sheet = ?, arrived_on = ?, version = version + 1 WHERE id = ?")) {
                        ps.setString(1, target);
                        ps.setString(2, sheet);
                        ps.setDate(3, java.sql.Date.valueOf(SheetController.today(c, target)));
                        ps.setLong(4, personId);
                        ps.executeUpdate();
                    }
                }
                c.commit();
                return new Moved(name, mergedInto);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * Returns the person on the other sheet whose name or alias is the person's name or an alias
     * (null: none), refusing when that is more than one person; refuses when a name is used on
     * another sheet of the other sheet's tree, or, when not merging, their contact is used there.
     */
    private static Long refuseTaken(Connection c, String sheet, String target, long personId, String name, String contact)
            throws SQLException {
        List<String> names = new ArrayList<>(List.of(name));
        try (PreparedStatement ps = c.prepareStatement("SELECT alias FROM person_alias WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        Long intoId = null;
        for (String n : names) {
            Object[] found = PersonController.findByNameOrAlias(c, target, n);
            if (found != null) {
                long id = (Long) found[0];
                if (intoId != null && intoId != id) {
                    throw new ConflictResponse("The person's names match more than one person on the other sheet.");
                }
                intoId = id;
            }
        }
        java.util.Set<String> treeKeys = PersonController.treeKeys(target, personId);
        for (String n : names) {
            if (treeKeys.contains(PersonController.key(n))) {
                throw new ConflictResponse("The name " + n + " is already in use on a sheet of the other sheet's tree.");
            }
        }
        if (contact != null && intoId == null) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?")) {
                ps.setString(1, target);
                ps.setString(2, contact);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("That contact is already in use on the other sheet.");
                    }
                }
            }
        }
        return intoId;
    }

    /**
     * Gives each of the person's numbered claims the other sheet's next number, in the order they
     * were opened (the sheet's today when each was opened, then the order they were added); a
     * correction's or split's named number follows the claim it names (cleared when that claim is
     * not among them).
     */
    private static void renumber(Connection c, String target, long personId) throws SQLException {
        record Numbered(long id, String number, java.sql.Date dueBy) {
        }
        List<Numbered> numbered = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.number, cl.due_by, (SELECT MIN(l.log_date) FROM claim_log l"
                        + " WHERE l.claim_id = cl.id AND l.status = 'OPEN') AS opened"
                        + " FROM claim cl WHERE cl.person_id = ? AND cl.number IS NOT NULL"
                        + " ORDER BY opened NULLS LAST, cl.id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    numbered.add(new Numbered(rs.getLong(1), rs.getString(2), rs.getDate(3)));
                }
            }
        }
        // The claims go to the other sheet before they are numbered there, so a number the other
        // sheet gives cannot clash with one this sheet holds.
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET number = NULL, sheet_id = ? WHERE person_id = ?")) {
            ps.setString(1, target);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        Map<String, String> renamed = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET number = ? WHERE id = ?")) {
            for (Numbered n : numbered) {
                String number = ClaimController.nextNumber(c, target, n.dueBy().toLocalDate());
                renamed.put(n.number(), number);
                ps.setString(1, number);
                ps.setLong(2, n.id());
                ps.executeUpdate();
            }
        }
        for (String column : List.of("corrects", "split_from")) {
            List<Object[]> named = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, " + column + " FROM claim WHERE person_id = ? AND " + column + " IS NOT NULL")) {
                ps.setLong(1, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        named.add(new Object[] {rs.getLong(1), rs.getString(2)});
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET " + column + " = ? WHERE id = ?")) {
                for (Object[] n : named) {
                    ps.setString(1, renamed.get((String) n[1]));
                    ps.setLong(2, (Long) n[0]);
                    ps.executeUpdate();
                }
            }
        }
    }
}
