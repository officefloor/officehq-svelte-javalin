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
            moveClaims(c, sheet, fromId, intoId);
            moveAliases(c, sheet, from, intoId);
            movePatrons(c, sheet, fromId, intoId);
            movePools(c, sheet, fromId, intoId);
            CrewController.move(c, sheet, fromId, intoId);
            movePeriodTotals(c, fromId, intoId);
            moveOpenings(c, fromId, intoId);
            PlanController.move(c, fromId, intoId);
            StatementController.move(c, sheet, fromId, sheet, intoId);
            drop(c, fromId);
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

    /** The merged person's name and aliases become the other's aliases. */
    private static void moveAliases(Connection c, String sheet, PersonController.Person from, long intoId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE person_alias SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, from.id());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setString(3, from.name());
            ps.executeUpdate();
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
