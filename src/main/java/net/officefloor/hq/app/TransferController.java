package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A steward's transfer of a person to another sheet, by its id. The person arrives on the other
 * sheet with every grade they were given (with its from-date), their terms, contact and aliases, and
 * their claims with their status, dates, notes, tags, frozen (settled) figures, logs and comments.
 * Each claim that had a number receives the other sheet's next number, in the order the claims were
 * opened (the sheet's today on each claim's first OPEN log line, then the order they were added);
 * a correction or split names its claim by the new number. Figures a statement bound are kept; the
 * statement count starts at 0 (when merged on arrival the statements join the receiving person's), and references, settle batches and editor locks are not carried. The
 * person leaves this sheet entirely: patron links (either way), pool memberships, watches, holds,
 * statements and closed-period figures are dropped; a crew they led keeps its members with no lead. The rows move in place (their ids are kept), and
 * the person records the sheet they came from (origin_sheet).
 */
public final class TransferController {

    private TransferController() {
    }

    record TransferInput(String to) {
    }

    /** A claim being carried: its id, its number on this sheet and its due-by. */
    private record Carried(long id, String number, java.sql.Date dueBy) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer {to} -> {}. Refused (409, writing nothing) for
     * anyone but a steward, a retired person, this sheet's own id, an archived sheet, a contact already
     * on the other sheet, or a name or alias its tree uses (see PersonController.tree). When the
     * person's name or an alias is already on the other sheet (as names are compared), the person is
     * merged on arrival into whoever holds it, exactly as PersonController.merge does (refused when
     * those names are held by more than one person there, or the holder is retired; the contact is
     * then not checked, being dropped with the merged person); (400) for a blank sheet id; a sheet id never loaded starts that sheet
     * (as loading it would) when the transfer goes through; (404) for a person
     * not on the sheet. Writes PERSON_TRANSFERRED name=<name> to=<sheet> and this sheet's rollup lines,
     * then on the other sheet PERSON_TRANSFERRED name=<name> from=<sheet>, PERSON_MERGED from=<name>
     * into=<name> when merged, and its rollup lines.
     */
    public static void transfer(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        TransferInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(TransferInput.class);
        String to = in == null || in.to() == null ? "" : in.to().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("enter the sheet id to transfer to");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can transfer a person");
                }
                PersonController.Person p = PersonController.find(c, sheet, personId);
                if (p == null) {
                    throw new NotFoundResponse("no such person");
                }
                if (p.retiredFrom() != null) {
                    throw new ConflictResponse("a retired person cannot be transferred");
                }
                if (to.equals(sheet)) {
                    throw new ConflictResponse("the person is already on this sheet");
                }
                // a sheet never loaded is started, as loading it would, when the transfer goes through
                boolean newSheet = !sheetExists(c, to);
                if (!newSheet && SheetController.isArchived(to)) {
                    throw new ConflictResponse("the other sheet is archived");
                }
                // a name or alias already on the other sheet: the person is merged into whoever holds it
                Long intoId = null;
                for (String n : java.util.stream.Stream.concat(java.util.stream.Stream.of(p.name()),
                        p.aliases().stream()).toList()) {
                    Long holder = PersonController.namedOrAliased(c, to, n);
                    if (holder == null) {
                        continue;
                    }
                    if (intoId != null && !intoId.equals(holder)) {
                        throw new ConflictResponse("the names of " + p.name()
                                + " are in use by more than one person on the other sheet");
                    }
                    intoId = holder;
                }
                PersonController.Person into = intoId == null ? null : PersonController.find(c, to, intoId);
                if (into != null && into.retiredFrom() != null) {
                    throw new ConflictResponse("a retired person cannot be merged");
                }
                // nor a name or alias the other sheet's tree uses (this sheet aside: the person leaves it)
                java.util.Set<String> treeKeys = PersonController.treeKeys(to, sheet);
                for (String n : java.util.stream.Stream.concat(java.util.stream.Stream.of(p.name()),
                        p.aliases().stream()).toList()) {
                    if (treeKeys.contains(PersonController.key(n))) {
                        throw new ConflictResponse("the name " + n + " is already in use on the other sheet's tree");
                    }
                }
                // a merged person's contact is dropped with them
                if (into == null && p.contact() != null && contactUsed(c, to, p.contact())) {
                    throw new ConflictResponse("the contact " + p.contact() + " is already in use on the other sheet");
                }

                Rollup.Snapshot beforeHere = Rollup.snapshot(c, sheet);
                Rollup.Snapshot beforeThere = Rollup.snapshot(c, to);
                c.setAutoCommit(false);
                try {
                    if (newSheet) {
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO sheet (id, created_by, today) VALUES (?, ?, ?)")) {
                            ps.setString(1, to);
                            ps.setString(2, user);
                            ps.setDate(3, java.sql.Date.valueOf(java.time.LocalDate.now()));
                            ps.executeUpdate();
                        }
                    }
                    move(c, sheet, to, personId, into == null);
                    if (into != null) {
                        PersonController.mergeRows(c, to, personId, into.id(), p.name());
                        update(c, "UPDATE person SET version = version + 1 WHERE id = ?", into.id());
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("PERSON_TRANSFERRED sheet=" + sheet + " by=" + user
                        + " name=" + p.name() + " to=" + to);
                Rollup.record(c, sheet, user, beforeHere);
                Audit.record("PERSON_TRANSFERRED sheet=" + to + " by=" + user
                        + " name=" + p.name() + " from=" + sheet);
                if (into != null) {
                    Audit.record("PERSON_MERGED sheet=" + to + " by=" + user
                            + " from=" + p.name() + " into=" + into.name());
                }
                Rollup.record(c, to, user, beforeThere);
            }
        }
        ctx.json(Map.of("transferred", personId, "to", to));
    }

    /** Moves the person, and what they carry, to the other sheet within the caller's transaction. */
    private static void move(Connection c, String sheet, String to, long personId, boolean movePerson)
            throws SQLException {
        // claims that had a number, in the order they were opened
        List<Carried> numbered = new ArrayList<>();
        List<String> tags = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.claim_number, cl.due_by, cl.tags, COALESCE("
                        + "(SELECT l.on_date FROM claim_log l WHERE l.claim_id = cl.id AND l.status = 'OPEN'"
                        + " ORDER BY l.id LIMIT 1),"
                        + "(SELECT l.on_date FROM claim_log l WHERE l.claim_id = cl.id ORDER BY l.id LIMIT 1),"
                        + " cl.claim_date) AS opened_on"
                        + " FROM claim cl WHERE cl.sheet_id = ? AND cl.person_id = ?"
                        + " ORDER BY opened_on, cl.id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(2) != null) {
                        numbered.add(new Carried(rs.getLong(1), rs.getString(2), rs.getDate(3)));
                    }
                    String t = rs.getString(4);
                    if (t != null && !t.isBlank()) {
                        for (String tag : Arrays.asList(t.split(","))) {
                            if (!tags.contains(tag)) {
                                tags.add(tag);
                            }
                        }
                    }
                }
            }
        }
        Map<String, String> renumbered = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET claim_number = ? WHERE id = ?")) {
            for (Carried cl : numbered) {
                String number = ClaimController.nextNumber(c, to, cl.dueBy().toLocalDate());
                renumbered.put(cl.number(), number);
                ps.setString(1, number);
                ps.setLong(2, cl.id());
                ps.executeUpdate();
            }
        }
        // a correction or split names its claim by the new number (none when it was not carried)
        for (String column : List.of("corrects", "split_from")) {
            List<Long> ids = new ArrayList<>();
            List<String> values = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id, " + column
                    + " FROM claim WHERE sheet_id = ? AND person_id = ? AND " + column + " IS NOT NULL")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                        values.add(renumbered.get(rs.getString(2)));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET " + column + " = ? WHERE id = ?")) {
                for (int i = 0; i < ids.size(); i++) {
                    ps.setString(1, values.get(i));
                    ps.setLong(2, ids.get(i));
                    ps.executeUpdate();
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET sheet_id = ?,"
                        + " ref = NULL, ref_key = NULL, settle_batch = NULL, locked_by = NULL"
                        + " WHERE sheet_id = ? AND person_id = ?")) {
            ps.setString(1, to);
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.executeUpdate();
        }
        for (String table : List.of("claim_log", "claim_comment", "claim_line")) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + table + " SET sheet_id = ?"
                    + " WHERE sheet_id = ? AND claim_id IN (SELECT id FROM claim WHERE person_id = ?)")) {
                ps.setString(1, to);
                ps.setString(2, sheet);
                ps.setLong(3, personId);
                ps.executeUpdate();
            }
        }
        if (movePerson) {
            // the person's own tags count on the other sheet as well
            try (PreparedStatement ps = c.prepareStatement("SELECT tags FROM person WHERE id = ?")) {
                ps.setLong(1, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        for (String tag : ClaimController.tagList(rs.getString(1))) {
                            if (!tags.contains(tag)) {
                                tags.add(tag);
                            }
                        }
                    }
                }
            }
        }
        ClaimController.keepTags(c, to, tags);
        // dropped: this sheet's links, memberships, watches, holds, statements and period figures
        update(c, "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?", personId, personId);
        update(c, "DELETE FROM pool_member WHERE person_id = ?", personId);
        update(c, "DELETE FROM crew_member WHERE person_id = ?", personId);
        // a crew they led keeps its members, with no lead
        update(c, "UPDATE crew SET lead_id = NULL WHERE lead_id = ?", personId);
        update(c, "DELETE FROM person_watch WHERE person_id = ?", personId);
        update(c, "DELETE FROM person_hold WHERE person_id = ?", personId);
        update(c, "DELETE FROM person_retirement WHERE person_id = ?", personId);
        update(c, "DELETE FROM person_snapshot WHERE person_id = ?", personId);
        if (movePerson) {
            update(c, "DELETE FROM statement WHERE person_id = ?", personId);
        } // merged on arrival: the statements go with the merge
        update(c, "DELETE FROM period_person_total WHERE person_id = ?", personId);
        update(c, "DELETE FROM opening_balance WHERE person_id = ?", personId); // periods are the sheet's
        try (PreparedStatement ps = c.prepareStatement("UPDATE person_alias SET sheet_id = ? WHERE person_id = ?")) {
            ps.setString(1, to);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        if (!movePerson) {
            return; // merged on arrival: the row goes with the merge
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET sheet_id = ?, origin_sheet = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, to);
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("no such person");
            }
        }
    }

    private static boolean sheetExists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean contactUsed(Connection c, String sheet, String contact) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void update(Connection c, String sql, long... ids) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < ids.length; i++) {
                ps.setLong(i + 1, ids[i]);
            }
            ps.executeUpdate();
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
