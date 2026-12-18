package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Merging a person into another. A steward only (403); merging a person into themselves, or when
 * either of them is retired, is refused (422). The merged person's claims move to the other, their
 * numbers and dates kept, listed after (newer than) the other's claims in the order they were added, each keeping
 * any figure a statement bound it to. The merged person's name and aliases become aliases of the
 * other; their patrons are added to the other's (not the other themselves, no repeats); anyone naming
 * the merged person as patron names the other instead (no repeats); their pool memberships move to the
 * other (the shares added, at most 100.00, where the other is already a member); a closed period's
 * fixed due-total of theirs is added to the other's. Their statements join the other's (the count
 * added; the other's last statement stays theirs, or, having none, becomes the merged person's). Their holds, watchers and contact are
 * dropped, and the merged person leaves the sheet. Writes PERSON_MERGED {@code from=<name> into=<name>}
 * and the rollup lines.
 */
public final class MergeController {

    private static final BigDecimal FULL_SHARE = new BigDecimal("100.00");

    private MergeController() {
    }

    /** POST /api/sheets/{id}/people/{personId}/merge {intoId} — merge the person into another. */
    public static void merge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        long fromId = ctx.pathParamAsClass("personId", Long.class).get();
        long intoId = intoId(ctx);
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may merge people");
            }
            PersonController.Person from = PersonController.find(c, sheet, fromId);
            PersonController.Person into = PersonController.find(c, sheet, intoId);
            if (from.id() == into.id()) {
                throw new HttpResponseException(422, "a person cannot be merged into themselves");
            }
            if (from.retired() || into.retired()) {
                throw new HttpResponseException(422, "a retired person cannot be merged");
            }
            Saved saved = save(c, sheet, fromId);
            moveClaims(c, sheet, fromId, intoId);
            long nameAliasId = moveAliases(c, sheet, from, intoId);
            movePatrons(c, sheet, fromId, intoId);
            movePools(c, sheet, fromId, intoId);
            CrewController.move(c, sheet, fromId, intoId);
            movePeriodTotals(c, fromId, intoId);
            moveOpenings(c, fromId, intoId);
            PlanController.move(c, fromId, intoId);
            StatementController.move(c, sheet, fromId, sheet, intoId);
            drop(c, fromId);
            keep(c, sheet, user, from, intoId, nameAliasId, saved);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("PERSON_MERGED", sheet, user,
                    "from=" + from.name(), "into=" + into.name()), c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("merged", fromId, "into", intoId));
    }

    /** The merged person's claims, in the order they were added, each listed as the other's newest in turn. */
    private static void moveClaims(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        List<Long> ids = longs(c, "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY id", sheet, fromId);
        if (ids.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, list_order = ? "
                        + "WHERE id = ? AND sheet_id = ?")) {
            for (int i = 0; i < ids.size(); i++) {
                ps.setLong(1, intoId);
                ps.setLong(2, nextListOrder(c));
                ps.setLong(3, ids.get(i));
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
        }
        for (long id : ids) {
            History.claim(c, sheet, id);
        }
    }

    private static long nextListOrder(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT NEXT VALUE FOR claim_list_seq");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /** The merged person's name and aliases become the other's aliases; the id of the alias their name became. */
    private static long moveAliases(Connection c, String sheet, PersonController.Person from, long intoId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE person_alias SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, from.id());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)", new String[] {"ID"})) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setString(3, from.name());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    /** The merged person's patrons join the other's; whoever names the merged person names the other. */
    private static void movePatrons(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        for (long patron : longs(c, "SELECT patron_id FROM person_patron WHERE sheet_id = ? AND person_id = ? ORDER BY named_seq",
                sheet, fromId)) {
            if (patron != intoId && !linked(c, intoId, patron)) {
                link(c, sheet, intoId, patron);
            }
        }
        for (long person : longs(c, "SELECT person_id FROM person_patron WHERE sheet_id = ? AND patron_id = ? ORDER BY person_id",
                sheet, fromId)) {
            if (person != intoId && person != fromId && !linked(c, person, intoId)) {
                link(c, sheet, person, intoId);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?")) {
            ps.setLong(1, fromId);
            ps.setLong(2, fromId);
            ps.executeUpdate();
        }
    }

    private static boolean linked(Connection c, long personId, long patronId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_patron WHERE person_id = ? AND patron_id = ?")) {
            ps.setLong(1, personId);
            ps.setLong(2, patronId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void link(Connection c, String sheet, long personId, long patronId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, patronId);
            ps.executeUpdate();
        }
    }

    /** The merged person's pool memberships move to the other, the shares added where both are members. */
    private static void movePools(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        record Member(long id, long poolId, BigDecimal share) {
        }
        List<Member> members = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, pool_id, share FROM pool_member WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    members.add(new Member(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3)));
                }
            }
        }
        for (Member m : members) {
            BigDecimal existing = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT share FROM pool_member WHERE pool_id = ? AND person_id = ?")) {
                ps.setLong(1, m.poolId());
                ps.setLong(2, intoId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        existing = rs.getBigDecimal(1);
                    }
                }
            }
            if (existing == null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE pool_member SET person_id = ? WHERE id = ?")) {
                    ps.setLong(1, intoId);
                    ps.setLong(2, m.id());
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE pool_member SET share = ? WHERE pool_id = ? AND person_id = ?")) {
                    ps.setBigDecimal(1, existing.add(m.share()).min(FULL_SHARE));
                    ps.setLong(2, m.poolId());
                    ps.setLong(3, intoId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM pool_member WHERE id = ?")) {
                    ps.setLong(1, m.id());
                    ps.executeUpdate();
                }
            }
        }
    }

    /** A closed period's fixed due-total and carried figure of the merged person are added to the other's. */
    private static void movePeriodTotals(Connection c, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_total t SET (total, carried) = (SELECT t.total + f.total, t.carried + f.carried "
                        + "FROM period_person_total f WHERE f.period_id = t.period_id AND f.person_id = ?) WHERE t.person_id = ? AND EXISTS "
                        + "(SELECT 1 FROM period_person_total f WHERE f.period_id = t.period_id AND f.person_id = ?)")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            ps.setLong(3, fromId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_total f SET person_id = ? WHERE f.person_id = ? AND NOT EXISTS "
                        + "(SELECT 1 FROM period_person_total t WHERE t.period_id = f.period_id AND t.person_id = ?)")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
    }

    /** The merged person's opening figures are added to the other's. */
    private static void moveOpenings(Connection c, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_opening t SET amount = t.amount + (SELECT f.amount FROM period_person_opening f "
                        + "WHERE f.period_id = t.period_id AND f.person_id = ?) WHERE t.person_id = ? AND EXISTS "
                        + "(SELECT 1 FROM period_person_opening f WHERE f.period_id = t.period_id AND f.person_id = ?)")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            ps.setLong(3, fromId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_opening f SET person_id = ? WHERE f.person_id = ? AND NOT EXISTS "
                        + "(SELECT 1 FROM period_person_opening t WHERE t.period_id = f.period_id AND t.person_id = ?)")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
    }

    /** Everything else of the merged person is dropped, and then the person. */
    private static void drop(Connection c, long fromId) throws SQLException {
        for (String sql : List.of(
                "DELETE FROM claim_share WHERE person_id = ?",
                "DELETE FROM period_person_total WHERE person_id = ?",
                "DELETE FROM period_person_opening WHERE person_id = ?",
                "DELETE FROM statement WHERE person_id = ?",
                "DELETE FROM person_hold WHERE person_id = ?",
                "DELETE FROM person_snapshot WHERE person_id = ?",
                "DELETE FROM person_watch WHERE person_id = ?",
                "DELETE FROM person_grade WHERE person_id = ?",
                "DELETE FROM person_terms WHERE person_id = ?",
                "DELETE FROM person_grade_history WHERE person_id = ?",
                "DELETE FROM person_retire_history WHERE person_id = ?",
                "DELETE FROM person_retirement WHERE person_id = ?",
                "DELETE FROM person WHERE id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, fromId);
                ps.executeUpdate();
            }
        }
    }

    /** The merged person's own rows, by the column that names them in each table, that an undo puts back. */
    private static final Map<String, String> RESTORED = new java.util.LinkedHashMap<>();
    static {
        RESTORED.put("PERSON", "ID");
        RESTORED.put("PERSON_GRADE", "PERSON_ID");
        RESTORED.put("PERSON_TERMS", "PERSON_ID");
        RESTORED.put("PERSON_GRADE_HISTORY", "PERSON_ID");
        RESTORED.put("PERSON_RETIREMENT", "PERSON_ID");
        RESTORED.put("PERSON_RETIRE_HISTORY", "PERSON_ID");
    }

    /** What an undo of the merge needs: the person's own rows, their claims with their list order, their aliases. */
    record Saved(Map<String, List<Object[]>> rows, List<long[]> claims, List<Long> aliases) implements java.io.Serializable {
    }

    private static Saved save(Connection c, String sheet, long fromId) throws SQLException {
        Map<String, List<Object[]>> rows = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> e : RESTORED.entrySet()) {
            UndoTrigger.Table t = UndoTrigger.table(c, e.getKey());
            List<Object[]> list = new ArrayList<>();
            String cols = String.join(", ", t.columns());
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + cols + " FROM " + t.name() + " WHERE " + e.getValue() + " = ?")) {
                ps.setLong(1, fromId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Object[] row = new Object[t.columns().size()];
                        for (int i = 0; i < row.length; i++) {
                            row[i] = rs.getObject(i + 1);
                        }
                        list.add(row);
                    }
                }
            }
            rows.put(t.name(), list);
        }
        List<long[]> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, list_order FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(new long[] {rs.getLong(1), rs.getLong(2)});
                }
            }
        }
        List<Long> aliases = longs(c, "SELECT id FROM person_alias WHERE sheet_id = ? AND person_id = ? ORDER BY id", sheet, fromId);
        return new Saved(rows, claims, aliases);
    }

    private static void keep(Connection c, String sheet, String user, PersonController.Person from, long intoId,
            long nameAliasId, Saved saved) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge (sheet_id, from_id, into_id, merged_by, merged_on, from_name, name_alias_id, rows_data) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, from.id());
            ps.setLong(3, intoId);
            ps.setString(4, user);
            ps.setDate(5, java.sql.Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(6, from.name());
            ps.setLong(7, nameAliasId);
            ps.setBytes(8, UndoTrigger.write(new Object[] {saved}));
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge-undo — the steward who made the last merge into the
     * person undoes it, on the same sheet-today: the merged person is back at the end of the list, with
     * the claims that came from them (as they are now, in their own list order) and their own aliases,
     * which leave the other's; the alias their name became goes. Patron, pool and every other change of
     * the merge stays. Writes PERSON_MERGE_UNDONE {@code name=<restored> from=<other>} and the rollup lines.
     * No merge into the person, or one already undone, is refused (422); another user's merge (403); one
     * made on an earlier sheet-today (409), as is a restored name now taken on the sheet.
     */
    public static void undo(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        long intoId = ctx.pathParamAsClass("personId", Long.class).get();
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may undo a merge");
            }
            PersonController.Person into = PersonController.find(c, sheet, intoId);
            long mergeId;
            long fromId;
            String mergedBy;
            java.time.LocalDate mergedOn;
            String fromName;
            long nameAliasId;
            Saved saved;
            boolean undone;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, from_id, merged_by, merged_on, from_name, name_alias_id, rows_data, undone FROM person_merge "
                            + "WHERE sheet_id = ? AND into_id = ? ORDER BY id DESC LIMIT 1 FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setLong(2, intoId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new HttpResponseException(422, "no merge into this person to undo");
                    }
                    mergeId = rs.getLong(1);
                    fromId = rs.getLong(2);
                    mergedBy = rs.getString(3);
                    mergedOn = rs.getDate(4).toLocalDate();
                    fromName = rs.getString(5);
                    nameAliasId = rs.getLong(6);
                    saved = (Saved) UndoTrigger.read(rs.getBytes(7))[0];
                    undone = rs.getBoolean(8);
                }
            }
            if (undone) {
                throw new HttpResponseException(422, "the last merge into this person is already undone");
            }
            if (!mergedBy.equals(user)) {
                throw new ForbiddenResponse("only the steward who made the merge may undo it");
            }
            if (!mergedOn.equals(SheetController.today(c, sheet))) {
                throw new HttpResponseException(409, "a merge can be undone only on the day it was made");
            }
            if (nameTaken(c, sheet, fromName)) {
                throw new HttpResponseException(409, "the merged person's name is now taken on the sheet");
            }
            restoreRows(c, sheet, saved);
            restoreClaims(c, sheet, fromId, intoId, saved);
            restoreAliases(c, sheet, fromId, intoId, nameAliasId, saved);
            try (PreparedStatement ps = c.prepareStatement("UPDATE person_merge SET undone = TRUE WHERE id = ?")) {
                ps.setLong(1, mergeId);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("PERSON_MERGE_UNDONE", sheet, user,
                    "name=" + fromName, "from=" + into.name()), c, sheet, user, before));
            return null;
        });
        ctx.json(Map.of("restored", "ok", "from", intoId));
    }

    /** Whether another person on the sheet now has the name (compared without regard to case). */
    private static boolean nameTaken(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * The merged person's own rows go back, the person at the end of the list. Their statements stayed
     * with the other, so they come back with none; a contact taken since is not given back.
     */
    private static void restoreRows(Connection c, String sheet, Saved saved) throws SQLException {
        for (Map.Entry<String, List<Object[]>> e : saved.rows().entrySet()) {
            UndoTrigger.Table t = UndoTrigger.table(c, e.getKey());
            for (Object[] row : e.getValue()) {
                Object[] r = row.clone();
                if (t.name().equals("PERSON")) {
                    set(t, r, "LIST_POSITION", nextPosition(c, sheet));
                    set(t, r, "STATEMENT_COUNT", 0);
                    set(t, r, "STATED_TOTAL", null);
                    set(t, r, "STATEMENT_DATE", null);
                    int contact = t.index("CONTACT");
                    if (contact >= 0 && r[contact] != null && contactTaken(c, sheet, (String) r[contact])) {
                        r[contact] = null;
                    }
                }
                List<Integer> cols = t.writable().stream().filter(i -> i < r.length).toList();
                String names = String.join(", ", cols.stream().map(i -> t.columns().get(i)).toList());
                String marks = String.join(", ", cols.stream().map(i -> "?").toList());
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO " + t.name() + " (" + names + ") VALUES (" + marks + ")")) {
                    int n = 1;
                    for (int i : cols) {
                        ps.setObject(n++, r[i]);
                    }
                    ps.executeUpdate();
                }
            }
        }
    }

    private static void set(UndoTrigger.Table t, Object[] row, String column, Object value) {
        int i = t.index(column);
        if (i >= 0 && i < row.length) {
            row[i] = value;
        }
    }

    private static long nextPosition(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(MAX(list_position), 0) + 1 FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static boolean contactTaken(Connection c, String sheet, String contact) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The claims that came from the merged person, still the other's, go back to them in their own list order. */
    private static void restoreClaims(Connection c, String sheet, long fromId, long intoId, Saved saved)
            throws SQLException {
        List<Long> moved = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, list_order = ? WHERE id = ? AND sheet_id = ? AND person_id = ?")) {
            for (long[] claim : saved.claims()) {
                ps.setLong(1, fromId);
                ps.setLong(2, claim[1]);
                ps.setLong(3, claim[0]);
                ps.setString(4, sheet);
                ps.setLong(5, intoId);
                if (ps.executeUpdate() > 0) {
                    moved.add(claim[0]);
                }
            }
        }
        for (long id : moved) {
            History.claim(c, sheet, id);
        }
    }

    /** The merged person's own aliases leave the other's and are theirs again; the alias their name became goes. */
    private static void restoreAliases(Connection c, String sheet, long fromId, long intoId, long nameAliasId,
            Saved saved) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_alias SET person_id = ? WHERE id = ? AND sheet_id = ? AND person_id = ?")) {
            for (long id : saved.aliases()) {
                ps.setLong(1, fromId);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setLong(4, intoId);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_alias WHERE id = ? AND sheet_id = ? AND person_id = ?")) {
            ps.setLong(1, nameAliasId);
            ps.setString(2, sheet);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
    }

    private static List<Long> longs(Connection c, String sql, String sheet, long id) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    private static long intoId(Context ctx) {
        Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("intoId");
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("intoId must name a person on the sheet");
        }
    }
}
