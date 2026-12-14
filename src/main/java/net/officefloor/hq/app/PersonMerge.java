package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Merging a person into another on the same sheet; only a steward may. The merged person's claims
 * move to the other (numbers and dates kept, listed after the other's claims in the order they were
 * added, each keeping any figure a statement bound); their name and aliases become the other's
 * aliases; their patrons are added to the other's (not the other themselves, no repeats); anyone
 * naming them as patron names the other instead (no repeats); their pool memberships move to the
 * other (shares added where the other is already a member), and their figures for closed periods
 * add to the other's. Their statements join the other's ({@link #combineStatements}). Their holds,
 * watchers, grades and contact are dropped, and the person leaves the sheet. The merge is recorded
 * so that it can be undone ({@link MergeUndo}).
 */
public final class PersonMerge {

    private PersonMerge() {
    }

    /** The merge form: the id of the person to merge into. */
    public record MergeForm(Long intoId) {
    }

    /**
     * Merge the person into another: refused (403) for anyone but a steward, (422) for the person
     * themselves or when either is retired, (404) for someone not on the sheet. Answers with the
     * sheet's people as stored now.
     */
    public static void merge(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        MergeForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(MergeForm.class);
        if (form == null || form.intoId() == null) {
            throw new BadRequestResponse("Choose the person to merge into");
        }
        long intoId = form.intoId();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can merge people");
            }
            PersonController.Person from = PersonController.person(c, sheet, id);
            PersonController.Person into = PersonController.person(c, sheet, intoId);
            if (from == null || into == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (id == intoId) {
                throw new HttpResponseException(422, "A person cannot be merged into themselves");
            }
            if (from.retired() || into.retired()) {
                throw new HttpResponseException(422, "A retired person cannot be merged");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            List<Long> movedClaims = claimsOf(c, sheet, id);
            String kept = MergeUndo.keep(c, sheet, id);
            moveClaims(c, sheet, id, intoId);
            movePatrons(c, sheet, id, intoId);
            movePools(c, sheet, id, intoId);
            Crews.merge(c, sheet, id, intoId);
            movePeriodTotals(c, sheet, id, intoId);
            execute(c, "UPDATE opening_balance SET person_id = ? WHERE sheet_id = ? AND person_id = ?", intoId, sheet, id);
            combineStatements(c, sheet, id, sheet, intoId);
            List<String> aliases = new ArrayList<>(PersonAliases.of(c, sheet, id));
            for (String table : List.of("person_alias", "person_hold", "person_watch",
                    "person_grade", "person_terms", "grade_history", "retire_history", "person_retirement", "person_snapshot")) {
                execute(c, "DELETE FROM " + table + " WHERE sheet_id = ? AND person_id = ?", sheet, id);
            }
            execute(c, "DELETE FROM person WHERE sheet_id = ? AND id = ?", sheet, id);
            aliases.add(0, from.name());
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                for (String alias : aliases) {
                    ps.setString(1, sheet);
                    ps.setLong(2, intoId);
                    ps.setString(3, alias);
                    ps.executeUpdate();
                }
            }
            MergeUndo.record(c, sheet, id, intoId, user, movedClaims, aliases, kept);
            Audit.change("PERSON_MERGED", sheet, user, "from=" + from.name(), "into=" + into.name());
            Rollup.audit(c, sheet, user, before);
            ctx.json(PersonController.person(c, sheet, intoId));
        });
    }

    /**
     * The merged person's statements join the receiving person's: the count becomes their own plus
     * the other's, and the receiving person's last statement stays theirs (or, having none, becomes
     * the other's). The other's statements are numbered first, so the receiving person's own
     * statements stay the latest and cancelling goes back through them, then through the other's.
     */
    static void combineStatements(Connection c, String fromSheet, long fromId, String toSheet, long intoId)
            throws SQLException {
        int fromCount = statementCount(c, fromSheet, fromId);
        int intoCount = statementCount(c, toSheet, intoId);
        // the receiving person's own statements move up past the other's (highest first, keys stay unique)
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT seq FROM statement WHERE person_id = ? ORDER BY seq DESC")) {
            ps.setLong(1, intoId);
            List<Integer> seqs = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    seqs.add(rs.getInt(1));
                }
            }
            for (int seq : seqs) {
                execute(c, "UPDATE statement SET seq = ? WHERE person_id = ? AND seq = ?", seq + fromCount, intoId, seq);
            }
        }
        execute(c, "UPDATE statement SET person_id = ?, sheet_id = ? WHERE person_id = ? AND sheet_id = ?",
                intoId, toSheet, fromId, fromSheet);
        if (intoCount == 0) {
            execute(c, "UPDATE person t SET statement_count = ?,"
                    + " stated_total = (SELECT f.stated_total FROM person f WHERE f.sheet_id = ? AND f.id = ?),"
                    + " statement_date = (SELECT f.statement_date FROM person f WHERE f.sheet_id = ? AND f.id = ?)"
                    + " WHERE t.sheet_id = ? AND t.id = ?",
                    fromCount, fromSheet, fromId, fromSheet, fromId, toSheet, intoId);
        } else {
            execute(c, "UPDATE person SET statement_count = ? WHERE sheet_id = ? AND id = ?",
                    intoCount + fromCount, toSheet, intoId);
        }
    }

    private static int statementCount(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT statement_count FROM person WHERE sheet_id = ? AND id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** The claims, in the order they were listed (oldest first), become the other's newest; each keeps its binding. */
    private static void moveClaims(Connection c, String sheet, long id, long intoId) throws SQLException {
        List<Long> claims = claimsOf(c, sheet, id);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?,"
                        + " list_seq = NEXT VALUE FOR claim_list_seq WHERE id = ? AND sheet_id = ?")) {
            for (long claim : claims) {
                ps.setLong(1, intoId);
                ps.setLong(2, claim);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
        }
    }

    /** The person's claims, in the order they were listed (oldest first). */
    private static List<Long> claimsOf(Connection c, String sheet, long id) throws SQLException {
        List<Long> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_seq")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(rs.getLong(1));
                }
            }
        }
        return claims;
    }

    private static void movePatrons(Connection c, String sheet, long id, long intoId) throws SQLException {
        // the merged person's patrons join the other's: not the other themselves, none twice
        execute(c, "INSERT INTO person_patron (sheet_id, person_id, patron_id)"
                + " SELECT sheet_id, ?, patron_id FROM person_patron p WHERE sheet_id = ? AND person_id = ?"
                + " AND patron_id <> ? AND NOT EXISTS (SELECT 1 FROM person_patron q"
                + " WHERE q.person_id = ? AND q.patron_id = p.patron_id) ORDER BY p.named_seq", intoId, sheet, id, intoId, intoId);
        execute(c, "DELETE FROM person_patron WHERE sheet_id = ? AND person_id = ?", sheet, id);
        // anyone naming the merged person names the other instead: not the other themselves, none twice
        execute(c, "INSERT INTO person_patron (sheet_id, person_id, patron_id)"
                + " SELECT sheet_id, person_id, ? FROM person_patron p WHERE sheet_id = ? AND patron_id = ?"
                + " AND person_id <> ? AND NOT EXISTS (SELECT 1 FROM person_patron q"
                + " WHERE q.person_id = p.person_id AND q.patron_id = ?) ORDER BY p.named_seq", intoId, sheet, id, intoId, intoId);
        execute(c, "DELETE FROM person_patron WHERE sheet_id = ? AND patron_id = ?", sheet, id);
    }

    private static void movePools(Connection c, String sheet, long id, long intoId) throws SQLException {
        execute(c, "UPDATE pool_member m SET share = share + (SELECT f.share FROM pool_member f"
                + " WHERE f.sheet_id = m.sheet_id AND f.pool_name = m.pool_name AND f.person_id = ?)"
                + " WHERE m.sheet_id = ? AND m.person_id = ? AND EXISTS (SELECT 1 FROM pool_member f"
                + " WHERE f.sheet_id = m.sheet_id AND f.pool_name = m.pool_name AND f.person_id = ?)",
                id, sheet, intoId, id);
        execute(c, "UPDATE pool_member m SET person_id = ? WHERE m.sheet_id = ? AND m.person_id = ?"
                + " AND NOT EXISTS (SELECT 1 FROM pool_member o WHERE o.sheet_id = m.sheet_id"
                + " AND o.pool_name = m.pool_name AND o.person_id = ?)", intoId, sheet, id, intoId);
        execute(c, "DELETE FROM pool_member WHERE sheet_id = ? AND person_id = ?", sheet, id);
    }

    /** A closed period's figure for the merged person adds to the other's, so its total stays. */
    private static void movePeriodTotals(Connection c, String sheet, long id, long intoId) throws SQLException {
        String ofSheet = " AND period_id IN (SELECT id FROM period WHERE sheet_id = ?)";
        execute(c, "UPDATE period_person_total t SET total = total + (SELECT f.total FROM period_person_total f"
                + " WHERE f.period_id = t.period_id AND f.person_id = ?), carried = COALESCE(carried, 0)"
                + " + COALESCE((SELECT f.carried FROM period_person_total f"
                + " WHERE f.period_id = t.period_id AND f.person_id = ?), 0) WHERE person_id = ? AND EXISTS"
                + " (SELECT 1 FROM period_person_total f WHERE f.period_id = t.period_id AND f.person_id = ?)"
                + ofSheet, id, id, intoId, id, sheet);
        execute(c, "UPDATE period_person_total t SET person_id = ? WHERE person_id = ? AND NOT EXISTS"
                + " (SELECT 1 FROM period_person_total o WHERE o.period_id = t.period_id AND o.person_id = ?)"
                + ofSheet, intoId, id, intoId, sheet);
        execute(c, "DELETE FROM period_person_total WHERE person_id = ?" + ofSheet, id, sheet);
    }

    static void execute(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }
}
