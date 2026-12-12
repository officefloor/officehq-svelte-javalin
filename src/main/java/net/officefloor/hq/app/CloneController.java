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
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cloning a sheet to another id, by a steward of this sheet. The other sheet must never have been
 * used. The clone gets this sheet's today, settings, roles and permissions, rates, holidays, void
 * reasons, templates, people (grades, terms, contacts, aliases, holds, retirements, patrons), pools, crews
 * and periods (all open), and the claims with their status, frozen figures, dates, notes, tags and
 * logs. Numbered claims are numbered afresh by the clone's own numbering, in the order the
 * originals were opened (by the sheet's today when each was opened, then in the order they were
 * added on the clone). Statements, closed-period figures, comments, watches, delegations, editor
 * locks and the parent link are not copied; the clone keeps the id of the sheet it was cloned from, whose
 * rates (see {@link Parents#rateChain}) a grade with no rate of the clone's own or its parents' takes.
 */
public final class CloneController {

    private CloneController() {
    }

    /** Body of POST /api/sheets/{id}/clone: the id of the sheet to clone to. */
    public record CloneRequest(String to) {
    }

    /** What the screen shows once the clone is made: the id it was cloned to. */
    public record Cloned(String to) {
    }

    /** A claim copied: its new id, the day the original was opened (null: never), due-by and whether it had a number. */
    private record Copied(long newId, LocalDate opened, LocalDate dueBy, String oldNumber) {
    }

    /** POST /api/sheets/{id}/clone — clone this sheet to a never-used id. */
    public static void cloneSheet(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        CloneRequest body = ctx.bodyAsClass(CloneRequest.class);
        if (body == null || body.to() == null || body.to().isBlank()) {
            throw new BadRequestResponse("Type the id of the sheet to clone to");
        }
        String target = body.to().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can clone the sheet");
                }
                if (target.equals(sheet) || Parents.exists(c, target)) {
                    throw new ConflictResponse("The other sheet has been used already");
                }
                startClone(c, sheet, target, user);
                Rollup.lockSheet(c, target);
                copySheetData(c, sheet, target);
                Map<Long, Long> people = copyPeople(c, sheet, target);
                copyPools(c, sheet, target, people);
                CrewController.copy(c, sheet, target, people);
                copyClaims(c, sheet, target, people);

                List<String> lines = new ArrayList<>();
                lines.add(Audit.entry("SHEET_CLONE_MADE", sheet, user, "to=" + target));
                lines.add(Audit.entry("SHEET_CLONED", target, user, "from=" + sheet));
                Rollup.Snapshot empty = new Rollup.Snapshot(new LinkedHashMap<>(), null, null, null, null);
                lines.addAll(Rollup.lines(empty, Rollup.take(c, target), target, user));
                Audit.commitAndRecord(c, lines);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                if (e instanceof SQLIntegrityConstraintViolationException) {
                    throw new ConflictResponse("The other sheet has been used already");
                }
                throw e;
            }
        }
        ctx.json(new Cloned(target));
    }

    /** Creates the clone's sheet row with this sheet's today and undated settings. */
    private static void startClone(Connection c, String sheet, String target, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet (id, cloned_from, created_by, today, policy_date, period_numbering_from, grace_days, entry_date, pot, alert_threshold, fiscal_start_month, escalate_after, review_sla, proof_kinds, default_grade, score_mid, score_high, score_log, max_open, pending_sla) "
                        + "SELECT ?, id, ?, today, policy_date, period_numbering_from, grace_days, entry_date, pot, alert_threshold, fiscal_start_month, escalate_after, review_sla, proof_kinds, default_grade, score_mid, score_high, score_log, max_open, pending_sla "
                        + "FROM sheet WHERE id = ?")) {
            ps.setString(1, target);
            ps.setString(2, user);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
    }

    /** Copies the sheet-wide rows: settings, roles, permissions, rates, holidays, retired grades, void reasons, templates, periods, tags. */
    private static void copySheetData(Connection c, String sheet, String target) throws SQLException {
        for (String sql : List.of(
                "INSERT INTO setting_value (sheet_id, setting_key, from_date, setting_value) "
                        + "SELECT ?, setting_key, from_date, setting_value FROM setting_value WHERE sheet_id = ? "
                        + "ORDER BY setting_key, from_date",
                "INSERT INTO policy_version (sheet_id, setting_key, from_date, setting_value) "
                        + "SELECT ?, setting_key, from_date, setting_value FROM policy_version WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO sheet_role (sheet_id, user_name, role) "
                        + "SELECT ?, user_name, role FROM sheet_role WHERE sheet_id = ? ORDER BY user_name",
                "INSERT INTO sheet_permission (sheet_id, action, roles) "
                        + "SELECT ?, action, roles FROM sheet_permission WHERE sheet_id = ? ORDER BY action",
                "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, forward_after) "
                        + "SELECT ?, grade, pct, from_date, to_date, version, forward_after FROM rate WHERE sheet_id = ? ORDER BY grade, from_key",
                "INSERT INTO rate_version (sheet_id, grade, from_key, version, pct, from_date, to_date, forward_after) "
                        + "SELECT ?, grade, from_key, version, pct, from_date, to_date, forward_after FROM rate_version WHERE sheet_id = ? "
                        + "ORDER BY grade, from_key, version",
                "INSERT INTO holiday (sheet_id, holiday_date) "
                        + "SELECT ?, holiday_date FROM holiday WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO grade_added (sheet_id, grade) "
                        + "SELECT ?, grade FROM grade_added WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO grade_retired (sheet_id, grade) "
                        + "SELECT ?, grade FROM grade_retired WHERE sheet_id = ? ORDER BY grade",
                "INSERT INTO void_reason (sheet_id, reason) "
                        + "SELECT ?, reason FROM void_reason WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO claim_template (sheet_id, name, amount, note) "
                        + "SELECT ?, name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) "
                        + "SELECT ?, name, from_date, to_date, claim_cap FROM period WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO sheet_tag (sheet_id, tag) SELECT ?, tag FROM sheet_tag WHERE sheet_id = ? ORDER BY tag")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, target);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
        }
    }

    /** Copies the people, in list order, with everything of theirs; returns old id to new id. */
    private static Map<Long, Long> copyPeople(Connection c, String sheet, String target) throws SQLException {
        Map<Long, Long> ids = new LinkedHashMap<>();
        List<Long> old = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    old.add(rs.getLong(1));
                }
            }
        }
        for (long id : old) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade, retired_from, list_pos, contact, terms, origin, tags) "
                            + "SELECT ?, name, grade, retired_from, list_pos, contact, terms, origin, tags FROM person WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, target);
                ps.setLong(2, id);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ids.put(id, keys.getLong(1));
                }
            }
        }
        for (Map.Entry<Long, Long> e : ids.entrySet()) {
            for (String sql : List.of(
                    "INSERT INTO person_grade (person_id, from_date, grade) "
                            + "SELECT ?, from_date, grade FROM person_grade WHERE person_id = ? ORDER BY from_date",
                    "INSERT INTO person_terms (person_id, from_date, terms) "
                            + "SELECT ?, from_date, terms FROM person_terms WHERE person_id = ? ORDER BY from_date",
                    "INSERT INTO person_hold (person_id, from_date, to_date) "
                            + "SELECT ?, from_date, to_date FROM person_hold WHERE person_id = ? ORDER BY id",
                    "INSERT INTO person_retirement (person_id, from_date, to_date) "
                            + "SELECT ?, from_date, to_date FROM person_retirement WHERE person_id = ? ORDER BY id")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setLong(1, e.getValue());
                    ps.setLong(2, e.getKey());
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) "
                            + "SELECT ?, ?, alias FROM person_alias WHERE person_id = ? ORDER BY id")) {
                ps.setString(1, target);
                ps.setLong(2, e.getValue());
                ps.setLong(3, e.getKey());
                ps.executeUpdate();
            }
        }
        // patrons, in the order they were named
        try (PreparedStatement read = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY id");
             PreparedStatement write = c.prepareStatement(
                     "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
            read.setString(1, sheet);
            try (ResultSet rs = read.executeQuery()) {
                while (rs.next()) {
                    Long person = ids.get(rs.getLong(1));
                    Long patron = ids.get(rs.getLong(2));
                    if (person == null || patron == null) {
                        continue;
                    }
                    write.setString(1, target);
                    write.setLong(2, person);
                    write.setLong(3, patron);
                    write.executeUpdate();
                }
            }
        }
        return ids;
    }

    /** Copies the pools and their members (people or other pools), in the order they were added. */
    private static void copyPools(Connection c, String sheet, String target, Map<Long, Long> people) throws SQLException {
        Map<Long, Long> pools = new HashMap<>();
        List<long[]> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new long[] {rs.getLong(1)});
                }
            }
        }
        for (long[] row : rows) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool (sheet_id, name) SELECT ?, name FROM pool WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, target);
                ps.setLong(2, row[0]);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    pools.put(row[0], keys.getLong(1));
                }
            }
        }
        try (PreparedStatement read = c.prepareStatement(
                "SELECT pool_id, person_id, member_pool_id, share, from_date, to_date FROM pool_member "
                        + "WHERE sheet_id = ? ORDER BY id");
             PreparedStatement write = c.prepareStatement(
                     "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date) "
                             + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            read.setString(1, sheet);
            try (ResultSet rs = read.executeQuery()) {
                while (rs.next()) {
                    Long pool = pools.get(rs.getLong(1));
                    Long person = rs.getObject(2) == null ? null : people.get(rs.getLong(2));
                    Long member = rs.getObject(3) == null ? null : pools.get(rs.getLong(3));
                    if (pool == null || (person == null) == (member == null)) {
                        continue;
                    }
                    write.setString(1, target);
                    write.setLong(2, pool);
                    write.setObject(3, person);
                    write.setObject(4, member);
                    write.setInt(5, rs.getInt(4));
                    write.setDate(6, rs.getDate(5));
                    write.setDate(7, rs.getDate(6));
                    write.executeUpdate();
                }
            }
        }
    }

    /**
     * Copies the claims, person by person in list order and each person's in the order they are
     * listed, with their logs; then numbers the numbered ones afresh in the order they were opened.
     */
    private static void copyClaims(Connection c, String sheet, String target, Map<Long, Long> people)
            throws SQLException {
        List<Long> old = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.id FROM claim k JOIN person p ON p.id = k.person_id WHERE k.sheet_id = ? "
                        + "ORDER BY p.list_pos, p.id, k.list_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    old.add(rs.getLong(1));
                }
            }
        }
        List<Copied> copied = new ArrayList<>();
        for (long id : old) {
            long personId;
            LocalDate opened;
            LocalDate dueBy;
            String number;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, due_by, number, (SELECT MIN(l.on_date) FROM claim_log l "
                            + "WHERE l.claim_id = claim.id AND l.status = 'OPEN') FROM claim WHERE id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    personId = rs.getLong(1);
                    dueBy = rs.getDate(2).toLocalDate();
                    number = rs.getString(3);
                    Date o = rs.getDate(4);
                    opened = o == null ? null : o.toLocalDate();
                }
            }
            long newId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, number, settled_due, "
                            + "opened_by, stated, stated_due, corrects, due_by, deferred_until, proofs, split_from, "
                            + "locked_by, late_entry, reminded, escalated, ref, tags, void_reason, edited_by, batch, terms, lines, added_seq, waived, proof_photos, held, due_by_set) "
                            + "SELECT ?, ?, amount, claim_date, note, status, NULL, settled_due, opened_by, FALSE, NULL, "
                            + "corrects, due_by, deferred_until, proofs, split_from, NULL, late_entry, reminded, escalated, "
                            + "ref, tags, void_reason, edited_by, NULL, terms, lines, added_seq, waived, proof_photos, held, due_by_set FROM claim WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, target);
                ps.setLong(2, people.get(personId));
                ps.setLong(3, id);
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
                ps.setLong(2, id);
                ps.executeUpdate();
            }
            copied.add(new Copied(newId, opened, dueBy, number));
        }
        // numbered claims take the clone's numbers, in the order they were opened
        List<Copied> numbered = new ArrayList<>(copied.stream().filter(k -> k.oldNumber() != null).toList());
        numbered.sort(Comparator.comparing(Copied::opened, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(Copied::newId));
        Map<String, String> renumbered = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET number = ? WHERE id = ?")) {
            for (Copied k : numbered) {
                String next = ClaimController.nextNumber(c, target, k.dueBy());
                renumbered.put(k.oldNumber(), next);
                ps.setString(1, next);
                ps.setLong(2, k.newId());
                ps.executeUpdate();
            }
        }
        // a correction, or a claim split off another, names the other claim by its new number
        if (!renumbered.isEmpty()) {
            try (PreparedStatement read = c.prepareStatement(
                    "SELECT id, corrects, split_from FROM claim WHERE sheet_id = ? "
                            + "AND (corrects IS NOT NULL OR split_from IS NOT NULL)");
                 PreparedStatement write = c.prepareStatement(
                         "UPDATE claim SET corrects = ?, split_from = ? WHERE id = ?")) {
                read.setString(1, target);
                try (ResultSet rs = read.executeQuery()) {
                    while (rs.next()) {
                        String corrects = rs.getString(2);
                        String splitFrom = rs.getString(3);
                        write.setString(1, corrects == null ? null : renumbered.getOrDefault(corrects, corrects));
                        write.setString(2, splitFrom == null ? null : renumbered.getOrDefault(splitFrom, splitFrom));
                        write.setLong(3, rs.getLong(1));
                        write.executeUpdate();
                    }
                }
            }
        }
    }
}
