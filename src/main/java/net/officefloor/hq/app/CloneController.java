package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Cloning a sheet to another id, one never used. The clone gets the sheet's today, settings, roles,
 * rates, holidays, void reasons, templates and tags; its people (grades, terms, contacts, aliases,
 * holds, retirements, patrons); its pools; its crews; its periods, every one open; and its claims (status,
 * frozen settled figures, dates, notes, tags, logs, comments and lines). Each claim that had a number is
 * numbered afresh by the clone's own numbering, in the order the claims were opened (the sheet's
 * today when each was first opened, then the order they were added to the clone: people in list
 * order, each person's claims in list order). Statements, the figures they bound, period closes and
 * watches are not copied, nor are editor locks.
 */
public final class CloneController {

    private CloneController() {
    }

    /** Body of a clone: the id of the sheet to make. */
    public record CloneRequest(String toSheet) {
    }

    /** The answer: the id of the clone made. */
    public record Cloned(String clonedTo) {
    }

    /** One claim as copied: the copy's id, its date, its old number and the day it was first opened. */
    private record Copied(long id, LocalDate date, String number, LocalDate openedOn) {
    }

    /**
     * POST /api/sheets/{id}/clone with body {"toSheet"}: a steward clones the sheet to the other id.
     * Refused (403) for anyone but a steward, (409) when the other id has been used (this sheet's
     * own included), (400) when it is blank. Writes SHEET_CLONE_MADE to= on this sheet, and on the
     * clone SHEET_CLONED from= followed by the ROLLUP line of every person and the TOTALS line.
     */
    public static void cloneSheet(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        CloneRequest req = ctx.bodyAsClass(CloneRequest.class);
        if (req == null || req.toSheet() == null || req.toSheet().isBlank()) {
            throw new BadRequestResponse("type the id of the sheet to clone to");
        }
        String to = req.toSheet().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Lock this sheet's row so the copy is of one moment.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                SheetController.today(c, sheet); // 404 when the sheet was never loaded
                if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can clone the sheet");
                }
                if (exists(c, to)) {
                    throw new ConflictResponse("the other sheet has been used already");
                }
                copy(c, sheet, to, user);
                Rollup.Snapshot after = Rollup.take(c, to);
                List<String> lines = new ArrayList<>();
                lines.add(Audit.line("SHEET_CLONE_MADE", sheet, user, "to", to));
                lines.add(Audit.line("SHEET_CLONED", to, user, "from", sheet));
                for (Rollup.Figures f : after.people().values()) {
                    lines.add(Audit.line("ROLLUP", to, user, "person", f.name(), "claimed", f.claimed(),
                            "due-total", f.dueTotal(), "overdue-total", f.overdueTotal()));
                }
                lines.add(Audit.line("TOTALS", to, user, "claimed-total", after.claimedTotal(),
                        "due-total", after.dueTotal(), "overdue-total", after.overdueTotal()));
                Audit.commit(c, lines);
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            } catch (SQLException e) {
                c.rollback();
                // The other id taken meanwhile.
                if (exists(c, to)) {
                    throw new ConflictResponse("the other sheet has been used already");
                }
                throw e;
            }
        }
        ctx.json(new Cloned(to));
    }

    private static boolean exists(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Writes the clone of {@code from} as {@code to}, inside the connection's transaction. */
    private static void copy(Connection c, String from, String to, String user) throws SQLException {
        // The sheet and what is kept on it directly.
        execute(c, "INSERT INTO sheet (id, created_by, today, period_numbering_from, policy_date, grace_days, "
                + "entry_date, pot, parent_id, last_batch, fiscal_start_month, alert_threshold, escalate_after, review_sla, pending_sla, proof_kinds, default_grade, score_mid, score_high, score_log, max_open, cloned_from) SELECT ?, ?, today, period_numbering_from, policy_date, "
                + "grace_days, entry_date, pot, parent_id, last_batch, fiscal_start_month, alert_threshold, escalate_after, review_sla, pending_sla, proof_kinds, default_grade, score_mid, score_high, score_log, max_open, ? FROM sheet WHERE id = ?", to, user, from, from);
        execute(c, "INSERT INTO setting_value (sheet_id, setting_key, from_date, setting) "
                + "SELECT ?, setting_key, from_date, setting FROM setting_value WHERE sheet_id = ?", to, from);
        execute(c, "INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting) "
                + "SELECT ?, version, setting_key, from_date, setting FROM policy_version WHERE sheet_id = ?", to, from);
        execute(c, "INSERT INTO pot_value (sheet_id, set_on, pot) "
                + "SELECT ?, set_on, pot FROM pot_value WHERE sheet_id = ? ORDER BY id", to, from);
        execute(c, "INSERT INTO sheet_permission (sheet_id, action, roles) "
                + "SELECT ?, action, roles FROM sheet_permission WHERE sheet_id = ?", to, from);
        execute(c, "INSERT INTO sheet_role (sheet_id, user_name, role) "
                + "SELECT ?, user_name, role FROM sheet_role WHERE sheet_id = ?", to, from);
        execute(c, "INSERT INTO sheet_delegation (sheet_id, user_name, delegator, from_date, to_date) "
                + "SELECT ?, user_name, delegator, from_date, to_date FROM sheet_delegation WHERE sheet_id = ? ORDER BY id",
                to, from);
        execute(c, "INSERT INTO grade_added (sheet_id, grade) SELECT ?, grade FROM grade_added WHERE sheet_id = ? ORDER BY id", to, from);
        execute(c, "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, forward_after) "
                + "SELECT ?, grade, pct, from_date, to_date, version, forward_after FROM rate WHERE sheet_id = ?", to, from);
        execute(c, "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, forward_after) "
                + "SELECT ?, grade, from_date, version, pct, to_date, forward_after FROM rate_version WHERE sheet_id = ?", to, from);
        execute(c, "INSERT INTO holiday (sheet_id, holiday_date) "
                + "SELECT ?, holiday_date FROM holiday WHERE sheet_id = ?", to, from);
        execute(c, "INSERT INTO void_reason (sheet_id, reason) "
                + "SELECT ?, reason FROM void_reason WHERE sheet_id = ? ORDER BY id", to, from);
        execute(c, "INSERT INTO claim_template (sheet_id, name, amount, note) "
                + "SELECT ?, name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY id", to, from);
        execute(c, "INSERT INTO sheet_tag (sheet_id, tag) SELECT ?, tag FROM sheet_tag WHERE sheet_id = ?", to, from);

        // Periods, every one open.
        Map<Long, Long> periods = new HashMap<>();
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT id, name, from_date, to_date, claim_cap FROM period WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) VALUES (?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    ins.setString(1, to);
                    ins.setString(2, rs.getString(2));
                    ins.setDate(3, rs.getDate(3));
                    ins.setDate(4, rs.getDate(4));
                    ins.setObject(5, rs.getObject(5), java.sql.Types.INTEGER);
                    periods.put(rs.getLong(1), insert(ins));
                }
            }
        }

        // People, in list order; no statements.
        Map<Long, Long> people = new HashMap<>();
        List<Long> order = new ArrayList<>();
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT id, name, terms, contact, origin_sheet, position, retired_from, tags FROM person "
                        + "WHERE sheet_id = ? ORDER BY position, id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO person (sheet_id, name, terms, contact, origin_sheet, position, retired_from, tags) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    ins.setString(1, to);
                    ins.setString(2, rs.getString(2));
                    ins.setObject(3, rs.getObject(3), java.sql.Types.INTEGER);
                    ins.setString(4, rs.getString(4));
                    ins.setString(5, rs.getString(5));
                    ins.setLong(6, rs.getLong(6));
                    ins.setDate(7, rs.getDate(7));
                    ins.setString(8, rs.getString(8));
                    long old = rs.getLong(1);
                    people.put(old, insert(ins));
                    order.add(old);
                }
            }
        }
        copyByPerson(c, from, to, people,
                "SELECT person_id, grade, from_date FROM person_grade WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO person_grade (sheet_id, person_id, grade, from_date) VALUES (?, ?, ?, ?)");
        copyByPerson(c, from, to, people,
                "SELECT person_id, from_date, terms FROM person_terms WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO person_terms (sheet_id, person_id, from_date, terms) VALUES (?, ?, ?, ?)");
        copyByPerson(c, from, to, people,
                "SELECT person_id, alias FROM person_alias WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)");
        copyByPerson(c, from, to, people,
                "SELECT person_id, from_date, to_date FROM person_hold WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)");
        copyByPerson(c, from, to, people,
                "SELECT person_id, from_date, to_date FROM person_retirement WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO person_retirement (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)");
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    ins.setString(1, to);
                    ins.setLong(2, people.get(rs.getLong(1)));
                    ins.setLong(3, people.get(rs.getLong(2)));
                    ins.executeUpdate();
                }
            }
        }

        // Pools, then their members (a member may be another pool).
        Map<Long, Long> pools = new HashMap<>();
        try (PreparedStatement sel = c.prepareStatement("SELECT id, name, added_on FROM pool WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement("INSERT INTO pool (sheet_id, name, added_on) VALUES (?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    ins.setString(1, to);
                    ins.setString(2, rs.getString(2));
                    ins.setDate(3, rs.getDate(3));
                    pools.put(rs.getLong(1), insert(ins));
                }
            }
        }
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT pool_id, person_id, member_pool_id, share, from_date, to_date, added_on FROM pool_member "
                        + "WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date, added_on) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    Long person = rs.getObject(2, Long.class);
                    Long memberPool = rs.getObject(3, Long.class);
                    ins.setString(1, to);
                    ins.setLong(2, pools.get(rs.getLong(1)));
                    ins.setObject(3, person == null ? null : people.get(person), java.sql.Types.BIGINT);
                    ins.setObject(4, memberPool == null ? null : pools.get(memberPool), java.sql.Types.BIGINT);
                    ins.setBigDecimal(5, rs.getBigDecimal(4));
                    ins.setDate(6, rs.getDate(5));
                    ins.setDate(7, rs.getDate(6));
                    ins.setDate(8, rs.getDate(7));
                    ins.executeUpdate();
                }
            }
        }

        // Crews, then their members.
        Map<Long, Long> crews = new HashMap<>();
        try (PreparedStatement sel = c.prepareStatement("SELECT id, name, lead_id, added_on FROM crew WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement("INSERT INTO crew (sheet_id, name, lead_id, added_on) VALUES (?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    ins.setString(1, to);
                    ins.setString(2, rs.getString(2));
                    Long lead = (Long) rs.getObject(3);
                    ins.setObject(3, lead == null ? null : people.get(lead));
                    ins.setDate(4, rs.getDate(4));
                    crews.put(rs.getLong(1), insert(ins));
                }
            }
        }
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT crew_id, person_id, added_on FROM crew_member WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO crew_member (sheet_id, crew_id, person_id, added_on) VALUES (?, ?, ?, ?)")) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    ins.setString(1, to);
                    ins.setLong(2, crews.get(rs.getLong(1)));
                    ins.setLong(3, people.get(rs.getLong(2)));
                    ins.setDate(4, rs.getDate(3));
                    ins.executeUpdate();
                }
            }
        }

        // Claims: person by person in list order, each person's in list order, so they keep it.
        Map<Long, Long> claims = new HashMap<>();
        List<Copied> copied = new ArrayList<>();
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT cl.id, cl.amount, cl.claim_date, cl.note, cl.status, cl.claim_number, cl.settled_due, "
                        + "cl.opened_by, cl.corrects, cl.due_by, cl.deferred_until, cl.proofs, cl.split_from, "
                        + "cl.late_entry, cl.reminded_on, cl.ref, cl.tags, cl.void_reason, cl.edited_by, cl.batch, cl.terms, "
                        + "(SELECT l.log_date FROM claim_log l WHERE l.sheet_id = cl.sheet_id AND l.claim_id = cl.id "
                        + "AND l.status = 'OPEN' ORDER BY l.id LIMIT 1), cl.added_seq, cl.waived, cl.photo_proofs, cl.held "
                        + "FROM claim cl WHERE cl.sheet_id = ? AND cl.person_id = ? ORDER BY cl.listed, cl.id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, settled_due, "
                                + "opened_by, corrects, due_by, deferred_until, proofs, split_from, late_entry, reminded_on, "
                                + "ref, tags, void_reason, edited_by, batch, terms, added_seq, waived, photo_proofs, held) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            for (long person : order) {
                sel.setString(1, from);
                sel.setLong(2, person);
                try (ResultSet rs = sel.executeQuery()) {
                    while (rs.next()) {
                        long newPerson = people.get(person);
                        ins.setString(1, to);
                        ins.setLong(2, newPerson);
                        ins.setBigDecimal(3, rs.getBigDecimal(2));
                        ins.setDate(4, rs.getDate(3));
                        ins.setString(5, rs.getString(4));
                        ins.setString(6, rs.getString(5));
                        ins.setBigDecimal(7, rs.getBigDecimal(7));
                        ins.setString(8, rs.getString(8));
                        ins.setString(9, rs.getString(9)); // renumbered below
                        ins.setDate(10, rs.getDate(10));
                        ins.setDate(11, rs.getDate(11));
                        ins.setInt(12, rs.getInt(12));
                        ins.setString(13, rs.getString(13)); // renumbered below
                        ins.setBoolean(14, rs.getBoolean(14));
                        ins.setDate(15, rs.getDate(15));
                        ins.setString(16, rs.getString(16));
                        ins.setString(17, rs.getString(17));
                        ins.setString(18, rs.getString(18));
                        ins.setString(19, rs.getString(19));
                        ins.setObject(20, rs.getObject(20), java.sql.Types.INTEGER);
                        ins.setObject(21, rs.getObject(21), java.sql.Types.INTEGER);
                        ins.setLong(22, rs.getLong(23)); // keeps its place among forward-only rates
                        ins.setBoolean(23, rs.getBoolean(24));
                        ins.setInt(24, rs.getInt(25));
                        ins.setBoolean(25, rs.getBoolean(26));
                        long old = rs.getLong(1);
                        long made = insert(ins);
                        claims.put(old, made);
                        Date opened = rs.getDate(22);
                        LocalDate date = rs.getDate(3).toLocalDate();
                        copied.add(new Copied(made, date, rs.getString(6),
                                opened != null ? opened.toLocalDate() : date));
                    }
                }
            }
        }

        // Numbers afresh, by the clone's own numbering, in the order the claims were opened.
        List<Copied> numbered = new ArrayList<>();
        for (Copied cl : copied) {
            if (cl.number() != null) {
                numbered.add(cl);
            }
        }
        numbered.sort(Comparator.comparing(Copied::openedOn)); // stable: then the order added
        Map<String, String> renumbered = new HashMap<>();
        try (PreparedStatement up = c.prepareStatement("UPDATE claim SET claim_number = ? WHERE id = ?")) {
            for (Copied cl : numbered) {
                String n = ClaimController.nextNumber(c, to, cl.date());
                renumbered.put(cl.number(), n);
                up.setString(1, n);
                up.setLong(2, cl.id());
                up.executeUpdate();
            }
        }
        // A correction or a split names the number of another claim: its new number.
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT id, corrects, split_from FROM claim WHERE sheet_id = ? "
                        + "AND (corrects IS NOT NULL OR split_from IS NOT NULL)");
                PreparedStatement up = c.prepareStatement("UPDATE claim SET corrects = ?, split_from = ? WHERE id = ?")) {
            sel.setString(1, to);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    String corrects = rs.getString(2);
                    String split = rs.getString(3);
                    up.setString(1, corrects == null ? null : renumbered.getOrDefault(corrects, corrects));
                    up.setString(2, split == null ? null : renumbered.getOrDefault(split, split));
                    up.setLong(3, rs.getLong(1));
                    up.addBatch();
                }
            }
            up.executeBatch();
        }

        // Each claim's log and comments, in their order.
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT claim_id, status, by_user, log_date, due FROM claim_log WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    Long claim = claims.get(rs.getLong(1));
                    if (claim == null) {
                        continue;
                    }
                    ins.setString(1, to);
                    ins.setLong(2, claim);
                    ins.setString(3, rs.getString(2));
                    ins.setString(4, rs.getString(3));
                    ins.setDate(5, rs.getDate(4));
                    ins.setBigDecimal(6, rs.getBigDecimal(5));
                    ins.executeUpdate();
                }
            }
        }
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT claim_id, by_user, comment_date, text FROM claim_comment WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text) VALUES (?, ?, ?, ?, ?)")) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    Long claim = claims.get(rs.getLong(1));
                    if (claim == null) {
                        continue;
                    }
                    ins.setString(1, to);
                    ins.setLong(2, claim);
                    ins.setString(3, rs.getString(2));
                    ins.setDate(4, rs.getDate(3));
                    ins.setString(5, rs.getString(4));
                    ins.executeUpdate();
                }
            }
        }
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT claim_id, label, qty, unit FROM claim_line WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) VALUES (?, ?, ?, ?, ?)")) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    Long claim = claims.get(rs.getLong(1));
                    if (claim == null) {
                        continue;
                    }
                    ins.setString(1, to);
                    ins.setLong(2, claim);
                    ins.setString(3, rs.getString(2));
                    ins.setInt(4, rs.getInt(3));
                    ins.setBigDecimal(5, rs.getBigDecimal(4));
                    ins.executeUpdate();
                }
            }
        }
    }

    /**
     * Copies rows that belong to a person: the select's first column is the person's id, the rest
     * are copied as they are after the clone's sheet id and the person's new id.
     */
    private static void copyByPerson(Connection c, String from, String to, Map<Long, Long> people,
            String select, String insert) throws SQLException {
        try (PreparedStatement sel = c.prepareStatement(select);
                PreparedStatement ins = c.prepareStatement(insert)) {
            sel.setString(1, from);
            try (ResultSet rs = sel.executeQuery()) {
                int columns = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    Long person = people.get(rs.getLong(1));
                    if (person == null) {
                        continue;
                    }
                    ins.setString(1, to);
                    ins.setLong(2, person);
                    for (int i = 2; i <= columns; i++) {
                        ins.setObject(i + 1, rs.getObject(i));
                    }
                    ins.executeUpdate();
                }
            }
        }
    }

    private static long insert(PreparedStatement ins) throws SQLException {
        ins.executeUpdate();
        try (ResultSet keys = ins.getGeneratedKeys()) {
            keys.next();
            return keys.getLong(1);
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
