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
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Merging one person into another on the same sheet, by a steward. The merged person's claims move
 * to the other (numbers and dates kept, listed after the other's claims in the order they were
 * added, each keeping any figure a statement bound); their statements are added to the other's
 * (the other's last statement stays theirs, or, having none, becomes the merged person's last);
 * their name and aliases become the other's
 * aliases; their patrons are added to the other's (never the other themselves, no repeats), and
 * whoever named them as patron names the other instead (no repeats); their pool memberships move
 * to the other (shares added where the other is already a member, at most 100.00); their figures in
 * closed periods are added to the other's. Their holds, grades, watchers and contact are
 * dropped, and the person is removed. Anyone but a steward, the person themselves, or either of them
 * retired, is refused and nothing changes.
 */
public final class MergeController {

    private MergeController() {
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/merge: the person to merge into. */
    public record MergeRequest(Long into) {
    }

    private record Who(long id, String name, boolean retired) {
    }

    /** POST /api/sheets/{id}/people/{personId}/merge — merge the person into another. */
    public static void merge(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        long fromId = ctx.pathParamAsClass("personId", Long.class).get();
        MergeRequest body = ctx.bodyAsClass(MergeRequest.class);
        if (body == null || body.into() == null) {
            throw new BadRequestResponse("Choose the person to merge into");
        }
        long intoId = body.into();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can merge people");
                }
                Rollup.Snapshot before = Rollup.take(c, sheet);
                Who from = lock(c, sheet, fromId);
                Who into = lock(c, sheet, intoId);
                if (from == null || into == null) {
                    throw new NotFoundResponse("No such person");
                }
                if (fromId == intoId) {
                    throw new ConflictResponse("A person cannot be merged into themselves");
                }
                if (from.retired() || into.retired()) {
                    throw new ConflictResponse("A retired person cannot be merged");
                }
                long mergeId = recordMerge(c, sheet, user, fromId, intoId);
                moveClaims(c, sheet, mergeId, fromId, intoId);
                Statements.carry(c, fromId, sheet, intoId);
                moveAliases(c, sheet, mergeId, from, intoId);
                movePatrons(c, sheet, fromId, intoId);
                movePools(c, fromId, intoId);
                CrewController.movePerson(c, fromId, intoId);
                movePeriodTotals(c, fromId, intoId);
                try (PreparedStatement ps = c.prepareStatement("UPDATE period_opening SET person_id = ? WHERE person_id = ?")) {
                    ps.setLong(1, intoId);
                    ps.setLong(2, fromId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE plan SET person_id = ? WHERE person_id = ?")) {
                    ps.setLong(1, intoId);
                    ps.setLong(2, fromId);
                    ps.executeUpdate();
                }
                for (String sql : List.of(
                        "DELETE FROM statement WHERE person_id = ?",
                        "DELETE FROM person_hold WHERE person_id = ?",
                        "DELETE FROM person_retirement WHERE person_id = ?",
                        "DELETE FROM person_watch WHERE person_id = ?",
                        "DELETE FROM person_grade WHERE person_id = ?",
                        "DELETE FROM person_terms WHERE person_id = ?",
                        "DELETE FROM person WHERE id = ?")) {
                    update(c, sql, fromId);
                }
                List<String> lines = new ArrayList<>();
                lines.add(Audit.entry("PERSON_MERGED", sheet, user, "from=" + from.name(), "into=" + into.name()));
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
     * Records the merge, with the merged person as they stand now and their dated grades and terms,
     * so it can be undone; returns its id.
     */
    private static long recordMerge(Connection c, String sheet, String user, long fromId, long intoId)
            throws SQLException {
        long mergeId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge (sheet_id, into_id, from_id, merged_on, merged_by, name, grade, terms, "
                        + "approver, contact, origin, tags, arrived_on, flag_reason, flag_until) "
                        + "SELECT sheet_id, ?, id, ?, ?, name, grade, terms, approver, contact, origin, tags, "
                        + "arrived_on, flag_reason, flag_until FROM person WHERE id = ?",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, intoId);
            ps.setObject(2, SheetController.today(c, sheet));
            ps.setString(3, user);
            ps.setLong(4, fromId);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                mergeId = keys.getLong(1);
            }
        }
        for (String sql : List.of(
                "INSERT INTO person_merge_grade (merge_id, from_date, grade) "
                        + "SELECT ?, from_date, grade FROM person_grade WHERE person_id = ?",
                "INSERT INTO person_merge_terms (merge_id, from_date, terms) "
                        + "SELECT ?, from_date, terms FROM person_terms WHERE person_id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, mergeId);
                ps.setLong(2, fromId);
                ps.executeUpdate();
            }
        }
        return mergeId;
    }

    private record Merge(long id, long fromId, LocalDate mergedOn, String mergedBy, boolean undone, String name,
            String grade, Integer terms, String approver, String contact, String origin, String tags,
            java.sql.Date arrivedOn, String flagReason, java.sql.Date flagUntil, Long nameAliasId) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge-undo — undo the last merge into the person, on the
     * sheet-today it was made and by whoever made it. The merged person is back (same id) at the end of
     * the list, with the claims that came from them (as they are now) and their own aliases, which
     * leave the other's; the alias their name became is dropped. Patron and pool changes stay.
     */
    public static void undo(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        long intoId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                LocalDate today = SheetController.today(c, sheet);
                Who into = lock(c, sheet, intoId);
                if (into == null) {
                    throw new NotFoundResponse("No such person");
                }
                Merge m = lastMerge(c, sheet, intoId);
                if (m == null || m.undone()) {
                    throw new ConflictResponse("This person has no merge to undo");
                }
                if (!m.mergedBy().equals(user)) {
                    throw new ForbiddenResponse("Only whoever made the merge can undo it");
                }
                if (!m.mergedOn().equals(today)) {
                    throw new ConflictResponse("A merge can only be undone on the day it was made");
                }
                Rollup.Snapshot before = Rollup.take(c, sheet);
                if (m.nameAliasId() != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM person_alias WHERE id = ? AND person_id = ?")) {
                        ps.setLong(1, m.nameAliasId());
                        ps.setLong(2, intoId);
                        ps.executeUpdate();
                    }
                }
                PersonController.refuseNameInUse(c, sheet, m.name(), null);
                String contact = m.contact();
                if (contact != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, contact);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                contact = null;
                            }
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person (id, sheet_id, name, grade, terms, approver, contact, origin, tags, "
                                + "arrived_on, flag_reason, flag_until, list_pos) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                                + "(SELECT COALESCE(MAX(e.list_pos), 0) + 1 FROM person e WHERE e.sheet_id = ?))")) {
                    ps.setLong(1, m.fromId());
                    ps.setString(2, sheet);
                    ps.setString(3, m.name());
                    ps.setString(4, m.grade());
                    ps.setObject(5, m.terms(), java.sql.Types.INTEGER);
                    ps.setString(6, m.approver());
                    ps.setString(7, contact);
                    ps.setString(8, m.origin());
                    ps.setString(9, m.tags());
                    ps.setDate(10, m.arrivedOn());
                    ps.setString(11, m.flagReason());
                    ps.setDate(12, m.flagUntil());
                    ps.setString(13, sheet);
                    PersonController.insertOrUpdate(ps);
                }
                for (String sql : List.of(
                        "INSERT INTO person_grade (person_id, from_date, grade) "
                                + "SELECT ?, from_date, grade FROM person_merge_grade WHERE merge_id = ? ORDER BY from_date",
                        "INSERT INTO person_terms (person_id, from_date, terms) "
                                + "SELECT ?, from_date, terms FROM person_merge_terms WHERE merge_id = ? ORDER BY from_date",
                        "UPDATE claim SET person_id = ? WHERE person_id = " + intoId
                                + " AND id IN (SELECT claim_id FROM person_merge_claim WHERE merge_id = ?)",
                        "UPDATE person_alias SET person_id = ? WHERE person_id = " + intoId
                                + " AND id IN (SELECT alias_id FROM person_merge_alias WHERE merge_id = ?)")) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setLong(1, m.fromId());
                        ps.setLong(2, m.id());
                        ps.executeUpdate();
                    }
                }
                update(c, "UPDATE person_merge SET undone = TRUE WHERE id = ?", m.id());
                List<String> lines = new ArrayList<>();
                lines.add(Audit.entry("PERSON_MERGE_UNDONE", sheet, user, "name=" + m.name(), "from=" + into.name()));
                lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                Audit.commitAndRecord(c, lines);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.status(204);
    }

    /** The last merge into the person on the sheet; null when there has been none. */
    private static Merge lastMerge(Connection c, String sheet, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, from_id, merged_on, merged_by, undone, name, grade, terms, approver, contact, origin, "
                        + "tags, arrived_on, flag_reason, flag_until, name_alias_id FROM person_merge "
                        + "WHERE sheet_id = ? AND into_id = ? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new Merge(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                        rs.getBoolean(5), rs.getString(6), rs.getString(7), (Integer) rs.getObject(8, Integer.class),
                        rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getDate(13),
                        rs.getString(14), rs.getDate(15), rs.getObject(16, Long.class));
            }
        }
    }

    /** The person on the sheet, locked until the transaction ends; null when there is none. */
    private static Who lock(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Who(rs.getLong(1), rs.getString(2), rs.getDate(3) != null) : null;
            }
        }
    }

    /**
     * Moves the claims, listed after the other's claims in the order they were added (as if each
     * were added to the other now, so the newest of them is listed first), each keeping any figure
     * a statement bound.
     */
    private static void moveClaims(Connection c, String sheet, long mergeId, long fromId, long intoId)
            throws SQLException {
        List<Long> moved = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY id FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    moved.add(rs.getLong(1));
                }
            }
        }
        if (moved.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, "
                        + "list_seq = NEXT VALUE FOR claim_list_seq WHERE id = ?")) {
            for (long id : moved) {
                ps.setLong(1, intoId);
                ps.setLong(2, id);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge_claim (merge_id, claim_id) VALUES (?, ?)")) {
            for (long id : moved) {
                ps.setLong(1, mergeId);
                ps.setLong(2, id);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** The merged name and aliases become the other's aliases. */
    private static void moveAliases(Connection c, String sheet, long mergeId, Who from, long intoId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge_alias (merge_id, alias_id) SELECT ?, id FROM person_alias WHERE person_id = ?")) {
            ps.setLong(1, mergeId);
            ps.setLong(2, from.id());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE person_alias SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, from.id());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setString(3, from.name());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                update(c, "UPDATE person_merge SET name_alias_id = " + keys.getLong(1) + " WHERE id = ?", mergeId);
            }
        }
    }

    /**
     * The merged person's patrons are added to the other's, and whoever named the merged person
     * names the other instead; never the other themselves, and no repeats.
     */
    private static void movePatrons(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        // the merged person's own patrons, in the order they were named
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_patron (sheet_id, person_id, patron_id) "
                        + "SELECT sheet_id, ?, patron_id FROM person_patron pp WHERE pp.person_id = ? "
                        + "AND pp.patron_id <> ? AND NOT EXISTS (SELECT 1 FROM person_patron o "
                        + "WHERE o.person_id = ? AND o.patron_id = pp.patron_id) ORDER BY pp.id")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.setLong(4, intoId);
            ps.executeUpdate();
        }
        // whoever named the merged person names the other, unless that is themselves or a repeat
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_patron pp SET patron_id = ? WHERE pp.patron_id = ? AND pp.person_id <> ? "
                        + "AND NOT EXISTS (SELECT 1 FROM person_patron o WHERE o.person_id = pp.person_id "
                        + "AND o.patron_id = ?)")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.setLong(4, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?")) {
            ps.setLong(1, fromId);
            ps.setLong(2, fromId);
            ps.executeUpdate();
        }
    }

    /** Pool memberships move to the other; where the other is already a member the shares are added. */
    private static void movePools(Connection c, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE pool_member o SET share = LEAST(10000, o.share + (SELECT m.share FROM pool_member m "
                        + "WHERE m.pool_id = o.pool_id AND m.person_id = ?)) WHERE o.person_id = ? AND EXISTS "
                        + "(SELECT 1 FROM pool_member m WHERE m.pool_id = o.pool_id AND m.person_id = ?)")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            ps.setLong(3, fromId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM pool_member m WHERE m.person_id = ? AND EXISTS "
                        + "(SELECT 1 FROM pool_member o WHERE o.pool_id = m.pool_id AND o.person_id = ?)")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE pool_member SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.executeUpdate();
        }
    }

    /** The merged person's fixed figures in closed periods are added to the other's. */
    private static void movePeriodTotals(Connection c, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_total o SET total = o.total + (SELECT m.total FROM period_person_total m "
                        + "WHERE m.period_id = o.period_id AND m.person_id = ?), carried = CASE WHEN o.carried IS NULL "
                        + "THEN NULL ELSE o.carried + COALESCE((SELECT m.carried FROM period_person_total m "
                        + "WHERE m.period_id = o.period_id AND m.person_id = ?), 0) END WHERE o.person_id = ? AND EXISTS "
                        + "(SELECT 1 FROM period_person_total m WHERE m.period_id = o.period_id AND m.person_id = ?)")) {
            ps.setLong(1, fromId);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.setLong(4, fromId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM period_person_total m WHERE m.person_id = ? AND EXISTS "
                        + "(SELECT 1 FROM period_person_total o WHERE o.period_id = m.period_id AND o.person_id = ?)")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_total SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.executeUpdate();
        }
    }

    private static void update(Connection c, String sql, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }
}
