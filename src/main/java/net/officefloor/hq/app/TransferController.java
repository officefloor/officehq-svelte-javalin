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
                transfer(c, user, sheet, p, to);
            }
        }
        ctx.json(Map.of("transferred", personId, "to", to));
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer-undo -> {}. Undoes the transfer that brought
     * the person to this sheet: they are transferred back to the sheet they came from, by exactly the
     * transfer's rules and lines. Refused (409, writing nothing) for anyone but a steward, a person who
     * did not arrive by transfer, or any sheet-today but the one they arrived on; (404) for a person
     * not on the sheet. After the transfer's lines this sheet writes PERSON_TRANSFER_UNDONE
     * name=<name> to=<sheet> and its rollup lines (against the sheet as it stood before the undo).
     */
    public static void undo(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        java.time.LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        String to;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can undo a transfer");
                }
                PersonController.Person p = PersonController.find(c, sheet, personId);
                if (p == null) {
                    throw new NotFoundResponse("no such person");
                }
                java.time.LocalDate arrived = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT origin_on FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getDate(1) != null) {
                            arrived = rs.getDate(1).toLocalDate();
                        }
                    }
                }
                to = p.origin();
                if (to == null || to.isBlank() || arrived == null) {
                    throw new ConflictResponse("the person did not arrive by transfer");
                }
                if (!arrived.equals(today)) {
                    throw new ConflictResponse("a transfer can only be undone on the day the person arrived");
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                // back on the sheet they came from, the statements they left there are theirs again
                String back = to;
                List<Object[]> left = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, taken_on, due_total, taken_by, list_order FROM transfer_left_statement"
                                + " WHERE person_id = ? AND sheet_id = ? AND id NOT IN"
                                + " (SELECT id FROM statement) ORDER BY id")) {
                    ps.setLong(1, personId);
                    ps.setString(2, back);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            left.add(new Object[] {rs.getLong(1), rs.getDate(2), rs.getString(3),
                                    rs.getString(4), rs.getObject(5)});
                        }
                    }
                }
                transfer(c, user, sheet, p, to, () -> {
                    // merged on arrival there: the row is gone, and its statements with it
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, personId);
                        ps.setString(2, back);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                return;
                            }
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement("INSERT INTO statement"
                            + " (id, sheet_id, person_id, taken_on, due_total, taken_by, list_order)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                        for (Object[] r : left) {
                            ps.setLong(1, (Long) r[0]);
                            ps.setString(2, back);
                            ps.setLong(3, personId);
                            ps.setDate(4, (java.sql.Date) r[1]);
                            ps.setString(5, (String) r[2]);
                            ps.setString(6, (String) r[3]);
                            ps.setObject(7, r[4]);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                });
                Audit.record("PERSON_TRANSFER_UNDONE sheet=" + sheet + " by=" + user
                        + " name=" + p.name() + " to=" + to);
                Rollup.record(c, sheet, user, before);
            }
        }
        ctx.json(Map.of("transferred", personId, "to", to));
    }

    /**
     * The transfer itself, for a steward's person on this sheet (checked by the caller), under the
     * audit lock: the transfer's own refusals, the move and its lines.
     */
    private static void transfer(Connection c, String user, String sheet, PersonController.Person p, String to)
            throws SQLException {
        transfer(c, user, sheet, p, to, null);
    }

    /** Further work done in the transfer's own transaction, once the person has moved. */
    private interface Also {
        void run() throws SQLException;
    }

    private static void transfer(Connection c, String user, String sheet, PersonController.Person p, String to,
            Also also) throws SQLException {
        long personId = p.id();
        {
            {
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

                java.sql.Date arrivedOn = java.sql.Date.valueOf(
                        newSheet ? java.time.LocalDate.now() : SheetController.today(to));
                Rollup.Snapshot beforeHere = Rollup.snapshot(c, sheet);
                Rollup.Snapshot beforeThere = Rollup.snapshot(c, to);
                c.setAutoCommit(false);
                try {
                    if (newSheet) {
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO sheet (id, created_by, today) VALUES (?, ?, ?)")) {
                            ps.setString(1, to);
                            ps.setString(2, user);
                            ps.setDate(3, arrivedOn);
                            ps.executeUpdate();
                        }
                    }
                    move(c, sheet, to, personId, into == null, arrivedOn);
                    if (into != null) {
                        PersonController.mergeRows(c, to, personId, into.id(), p.name());
                        update(c, "UPDATE person SET version = version + 1 WHERE id = ?", into.id());
                    }
                    if (also != null) {
                        also.run();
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
    }

    /** Moves the person, and what they carry, to the other sheet within the caller's transaction. */
    private static void move(Connection c, String sheet, String to, long personId, boolean movePerson,
            java.sql.Date arrivedOn)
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
        // shares do not travel: the claim's holders, and the person's own shares, stay behind and go
        update(c, "DELETE FROM claim_share WHERE claim_id IN (SELECT id FROM claim WHERE person_id = ?)"
                + " OR person_id = ?", personId, personId);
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
            // kept aside (only this last transfer's) so an undo gives them back
            update(c, "DELETE FROM transfer_left_statement WHERE person_id = ?", personId);
            update(c, "INSERT INTO transfer_left_statement"
                    + " (id, sheet_id, person_id, taken_on, due_total, taken_by, list_order)"
                    + " SELECT id, sheet_id, person_id, taken_on, due_total, taken_by, list_order"
                    + " FROM statement WHERE person_id = ?", personId);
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
                "UPDATE person SET sheet_id = ?, origin_sheet = ?, origin_on = ?, version = version + 1"
                        + " WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, to);
            ps.setString(2, sheet);
            ps.setDate(3, arrivedOn);
            ps.setLong(4, personId);
            ps.setString(5, sheet);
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
