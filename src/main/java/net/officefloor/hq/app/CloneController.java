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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cloning a sheet to another, never-used id. The clone gets the sheet's today, settings, roles,
 * rates, holidays, void reasons, templates, people (with their grades, terms, contacts, aliases,
 * holds, retirements and patrons), tags, pools, periods (all open) and claims (status, frozen
 * figures, dates, notes, logs and comments kept; numbers given afresh by the clone's own
 * numbering). Statements, watches, delegations, locks and kept history are not copied.
 */
public final class CloneController {

    private CloneController() {
    }

    /** The body of a clone: the id of the sheet to clone to. */
    public record CloneInput(String to) {
    }

    /** What a clone did: the id of the sheet made. */
    public record Cloned(String sheet, String to) {
    }

    /** A claim being cloned, as read for numbering. */
    private record Source(long id, long personId, String label, LocalDate dueBy, LocalDate openedOn, String tags,
            String corrects, String splitFrom) {
    }

    /**
     * POST /api/sheets/{id}/clone — a steward clones the sheet to the id {@code to}, which must never
     * have been used. Claims that had a number take the clone's numbers in the order they were opened
     * (by the sheet's today when each was opened, then by the order they were added: people in list
     * order, each one's claims oldest first). Refused (409) for anyone but a steward or an id already
     * used; 400 when no id is given. A refusal writes nothing.
     */
    public static void cloneSheet(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        CloneInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(CloneInput.class);
        String to = body == null || body.to() == null ? "" : body.to().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("Type the id of the sheet to clone to");
        }
        if (to.length() > 200) {
            throw new BadRequestResponse("The sheet id is too long");
        }
        Cloned done = Audit.held(() -> Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet; 404 when it does not exist
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can clone the sheet");
            }
            if (exists(c, to)) {
                throw new ConflictResponse("The other sheet is already in use");
            }
            copy(c, sheet, to);
            Audit.change("SHEET_CLONE_MADE", sheet, by, "to=" + to);
            Audit.change("SHEET_CLONED", to, by, "from=" + sheet);
            Rollup.current(c, to).auditAll(by);
            return new Cloned(sheet, to);
        }));
        ctx.json(done);
    }

    private static boolean exists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void copy(Connection c, String sheet, String to) throws SQLException {
        // The sheet itself: its today and the settings it keeps in its own row.
        exec(c, "INSERT INTO sheet (id, today, clerk_limit, floor_due, terms_days, late_pct, policy_date,"
                + " period_numbering_from, cap, grace_days, entry_date, pot, parent_id, settle_batch, fiscal_start_month, alert_threshold)"
                + " SELECT ?, today, clerk_limit, floor_due, terms_days, late_pct, policy_date,"
                + " period_numbering_from, cap, grace_days, entry_date, pot, parent_id, settle_batch, fiscal_start_month, alert_threshold"
                + " FROM sheet WHERE id = ?", to, sheet);
        exec(c, "INSERT INTO setting_dated (sheet_id, setting_key, from_date, setting_value)"
                + " SELECT ?, setting_key, from_date, setting_value FROM setting_dated WHERE sheet_id = ?", to, sheet);
        exec(c, "INSERT INTO grade_terms (sheet_id, grade, terms_days)"
                + " SELECT ?, grade, terms_days FROM grade_terms WHERE sheet_id = ?", to, sheet);
        exec(c, "INSERT INTO sheet_permission (sheet_id, action, roles)"
                + " SELECT ?, action, roles FROM sheet_permission WHERE sheet_id = ?", to, sheet);
        exec(c, "INSERT INTO sheet_role (sheet_id, user_name, role)"
                + " SELECT ?, user_name, role FROM sheet_role WHERE sheet_id = ?", to, sheet);
        exec(c, "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version)"
                + " SELECT ?, grade, pct, from_date, to_date, version FROM rate WHERE sheet_id = ?", to, sheet);
        exec(c, "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date)"
                + " SELECT ?, grade, from_date, version, pct, to_date FROM rate_version WHERE sheet_id = ?", to, sheet);
        exec(c, "INSERT INTO holiday (sheet_id, holiday_date)"
                + " SELECT ?, holiday_date FROM holiday WHERE sheet_id = ?", to, sheet);
        exec(c, "INSERT INTO void_reason (sheet_id, reason)"
                + " SELECT ?, reason FROM void_reason WHERE sheet_id = ? ORDER BY added", to, sheet);
        exec(c, "INSERT INTO claim_template (sheet_id, name, amount, note)"
                + " SELECT ?, name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY added", to, sheet);
        exec(c, "INSERT INTO sheet_tag (sheet_id, tag) SELECT ?, tag FROM sheet_tag WHERE sheet_id = ?", to, sheet);

        Map<Long, Long> people = copyPeople(c, sheet, to);
        copyPools(c, sheet, to, people);
        exec(c, "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap)"
                + " SELECT ?, name, from_date, to_date, claim_cap FROM period WHERE sheet_id = ? ORDER BY id", to, sheet);
        copyClaims(c, sheet, to, people);
    }

    /** The people on the sheet (merged and transferred ones are not), in list order: old id to new id. */
    private static Map<Long, Long> copyPeople(Connection c, String sheet, String to) throws SQLException {
        Map<Long, Long> ids = new LinkedHashMap<>();
        List<Long> old = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL"
                        + " ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    old.add(rs.getLong(1));
                }
            }
        }
        for (long id : old) {
            long newId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, retired_from, terms_days, contact, transferred_from, tags)"
                            + " SELECT ?, name, retired_from, terms_days, contact, transferred_from, tags FROM person WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, id);
                ps.executeUpdate();
                newId = generated(ps);
            }
            ids.put(id, newId);
            exec(c, "INSERT INTO person_grade (sheet_id, person_id, grade, from_date)"
                    + " SELECT ?, ?, grade, from_date FROM person_grade WHERE person_id = ?", to, newId, id);
            exec(c, "INSERT INTO person_alias (sheet_id, person_id, alias)"
                    + " SELECT ?, ?, alias FROM person_alias WHERE person_id = ? ORDER BY id", to, newId, id);
            exec(c, "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date)"
                    + " SELECT ?, ?, from_date, to_date FROM person_hold WHERE person_id = ? ORDER BY id", to, newId, id);
            exec(c, "INSERT INTO person_retirement (sheet_id, person_id, from_date, to_date)"
                    + " SELECT ?, ?, from_date, to_date FROM person_retirement WHERE person_id = ? ORDER BY id",
                    to, newId, id);
        }
        // Patrons, in the order they were named.
        List<long[]> patrons = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY named_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    patrons.add(new long[] { rs.getLong(1), rs.getLong(2) });
                }
            }
        }
        for (long[] p : patrons) {
            Long person = ids.get(p[0]);
            Long patron = ids.get(p[1]);
            if (person != null && patron != null) {
                exec(c, "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)", to, person, patron);
            }
        }
        return ids;
    }

    /** The pools, in the order added, and their members (people or pools). */
    private static void copyPools(Connection c, String sheet, String to, Map<Long, Long> people) throws SQLException {
        Map<Long, Long> pools = new HashMap<>();
        List<Long> old = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    old.add(rs.getLong(1));
                }
            }
        }
        for (long id : old) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool (sheet_id, name) SELECT ?, name FROM pool WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, id);
                ps.executeUpdate();
                pools.put(id, generated(ps));
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.person_id, m.member_pool_id, m.share, m.from_date, m.to_date"
                        + " FROM pool_member m JOIN pool p ON p.id = m.pool_id WHERE p.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Long pool = pools.get(rs.getLong(1));
                    long person = rs.getLong(2);
                    Long newPerson = rs.wasNull() ? null : people.get(person);
                    long member = rs.getLong(3);
                    Long newMember = rs.wasNull() ? null : pools.get(member);
                    if (pool == null || (newPerson == null) == (newMember == null)) {
                        continue;
                    }
                    exec(c, "INSERT INTO pool_member (pool_id, person_id, member_pool_id, share, from_date, to_date)"
                            + " VALUES (?, ?, ?, ?, ?, ?)", pool, newPerson, newMember, rs.getBigDecimal(4),
                            rs.getDate(5), rs.getDate(6));
                }
            }
        }
    }

    /** The claims of the people copied, with their logs and comments; numbered afresh. */
    private static void copyClaims(Connection c, String sheet, String to, Map<Long, Long> people) throws SQLException {
        List<Source> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.person_id, cl.claim_label, cl.due_by, cl.tags, cl.corrects, cl.split_from,"
                        + " COALESCE((SELECT MIN(l.log_date) FROM claim_log l WHERE l.claim_id = cl.id AND l.status = 'OPEN'),"
                        + " cl.claim_date)"
                        + " FROM claim cl WHERE cl.sheet_id = ? ORDER BY cl.listed, cl.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (people.containsKey(rs.getLong(2))) {
                        claims.add(new Source(rs.getLong(1), rs.getLong(2), rs.getString(3),
                                rs.getDate(4).toLocalDate(), rs.getDate(8).toLocalDate(), rs.getString(5),
                                rs.getString(6), rs.getString(7)));
                    }
                }
            }
        }
        // The order they were added: people in list order, each one's claims oldest first.
        List<Long> personOrder = new ArrayList<>(people.keySet());
        Map<Long, Integer> added = new HashMap<>();
        List<Source> byAdded = new ArrayList<>(claims);
        byAdded.sort(Comparator.comparingInt((Source s) -> personOrder.indexOf(s.personId())));
        for (int i = 0; i < byAdded.size(); i++) {
            added.put(byAdded.get(i).id(), i);
        }
        List<Source> numbered = new ArrayList<>(claims.stream().filter(s -> s.label() != null).toList());
        numbered.sort(Comparator.comparing(Source::openedOn).thenComparingInt(s -> added.get(s.id())));
        Map<Long, ClaimController.Numbered> numbers = new HashMap<>();
        Map<String, String> labels = new HashMap<>();
        for (Source s : numbered) {
            ClaimController.Numbered n = ClaimController.takeNumber(c, to, s.dueBy());
            numbers.put(s.id(), n);
            labels.put(s.label(), n.label());
        }
        for (Source s : claims) {
            ClaimController.Numbered n = numbers.get(s.id());
            long claimId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, claim_date, note, claim_number, opened_by, settled_due,"
                            + " stated, stated_due, corrects, claim_label, status, amount, listed, due_by, deferred_until,"
                            + " proofs, split_from, late_entry, reminded_on, ref, tags, void_reason, edited_by,"
                            + " settle_batch, terms_days)"
                            + " SELECT ?, ?, claim_date, note, ?, opened_by, settled_due,"
                            + " FALSE, NULL, ?, ?, status, amount, ?, due_by, deferred_until,"
                            + " proofs, ?, late_entry, reminded_on, ref, tags, void_reason, edited_by,"
                            + " settle_batch, terms_days FROM claim WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, people.get(s.personId()));
                ps.setObject(3, n == null ? null : n.sheetNumber(), java.sql.Types.INTEGER);
                ps.setString(4, s.corrects() == null ? null : labels.getOrDefault(s.corrects(), s.corrects()));
                ps.setString(5, n == null ? null : n.label());
                ps.setLong(6, ClaimController.nextListed(c, to));
                ps.setString(7, s.splitFrom() == null ? null : labels.getOrDefault(s.splitFrom(), s.splitFrom()));
                ps.setLong(8, s.id());
                ps.executeUpdate();
                claimId = generated(ps);
            }
            exec(c, "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due)"
                    + " SELECT ?, ?, status, by_user, log_date, due FROM claim_log WHERE claim_id = ? ORDER BY id",
                    to, claimId, s.id());
            exec(c, "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text)"
                    + " SELECT ?, ?, by_user, comment_date, text FROM claim_comment WHERE claim_id = ? ORDER BY id",
                    to, claimId, s.id());
            exec(c, "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit, line_date)"
                    + " SELECT ?, ?, label, qty, unit, line_date FROM claim_line WHERE claim_id = ? ORDER BY id",
                    to, claimId, s.id());
        }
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
