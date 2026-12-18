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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cloning a sheet to another id. A steward only (403); the other sheet must never have been used
 * (409), which also refuses this sheet's own id.
 *
 * <p>The clone gets this sheet's today, settings (dated and undated, the permission matrix and the
 * parent), roles, rates, holidays, void reasons, templates, tags, people (grades, terms, contacts,
 * aliases, holds, retirements, patrons, in their list order), pools and their members, periods (all
 * open: closed and soft-closed periods are open on the clone) and claims (status, frozen figures,
 * dates, notes, comments, logs). Each claim that had a number receives a new one by the clone's own
 * numbering, in the order the claims were opened: the sheet's today when each was first opened,
 * then the order they were added to the clone (people in list order, each person's claims oldest
 * first); a correction or split claim names its claim by the new number. Statements are not copied
 * (no claim is bound, every statement count starts at 0), nor are references, settle batches,
 * watches, delegations and closed-period totals.
 *
 * <p>The clone records this sheet as its source: a grade with no rate in force on the clone nor on
 * its parents goes by this sheet's (see {@link Rates#chain}).
 *
 * <p>This sheet writes SHEET_CLONE_MADE {@code to=<id>}; the clone SHEET_CLONED
 * {@code from=<id>}, followed by a ROLLUP line for every person and its TOTALS line.
 */
public final class CloneController {

    private CloneController() {
    }

    /** A claim being copied: its id on this sheet, its number there and the day it was first opened. */
    private record Copying(long id, String number, LocalDate openedOn, int order) {
    }

    /** POST /api/sheets/{id}/clone {toSheet} — clone the sheet to another, never used, id. */
    public static void cloneSheet(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        String to = toSheet(ctx);
        Database.transaction(c -> {
            Rollup.before(c, sheet); // locks this sheet while it is copied
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may clone the sheet");
            }
            if (SheetController.exists(c, to)) {
                throw new ConflictResponse("the sheet " + to + " has already been used");
            }
            copySheet(c, sheet, to, user);
            copySheetTables(c, sheet, to);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO sheet_source (sheet_id, source_id) VALUES (?, ?)")) {
                ps.setString(1, to);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Map<Long, Long> people = copyPeople(c, sheet, to);
            Map<Long, Long> periods = copyPeriods(c, sheet, to);
            copyPools(c, sheet, to, people);
            CrewController.copy(c, sheet, to, people);
            copyClaims(c, sheet, to, people);

            List<String> lines = new ArrayList<>();
            lines.add(Audit.change("SHEET_CLONE_MADE", sheet, user, "to=" + to));
            lines.addAll(Rollup.withLines(Audit.change("SHEET_CLONED", to, user, "from=" + sheet), c, to, user,
                    new Rollup.Snapshot(Map.of(), null, null, null, 0)));
            Audit.recordAndCommit(c, lines);
            return periods;
        });
        ctx.json(Map.of("from", sheet, "to", to));
    }

    /** The clone's sheet row: this sheet's today and its undated settings; nothing numbered yet. */
    private static void copySheet(Connection c, String sheet, String to, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet (id, created_by, today, policy_date, period_numbering_from, grace_days, entry_date, pot, fiscal_start_month, alert_threshold, escalate_after, review_sla, proof_kinds, default_grade, score_mid, score_high, score_log, max_open, pending_sla) "
                        + "SELECT ?, ?, today, policy_date, period_numbering_from, grace_days, entry_date, pot, fiscal_start_month, alert_threshold, escalate_after, review_sla, proof_kinds, default_grade, score_mid, score_high, score_log, max_open, pending_sla "
                        + "FROM sheet WHERE id = ?")) {
            ps.setString(1, to);
            ps.setString(2, user);
            ps.setString(3, sheet);
            try {
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictResponse("the sheet " + to + " has already been used");
                }
                throw e;
            }
        }
    }

    /** The tables kept per sheet alone: settings, roles, rates, holidays, void reasons, templates, tags. */
    private static void copySheetTables(Connection c, String sheet, String to) throws SQLException {
        for (String sql : List.of(
                "INSERT INTO setting_value (sheet_id, setting_key, from_date, setting) "
                        + "SELECT ?, setting_key, from_date, setting FROM setting_value WHERE sheet_id = ?",
                "INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting) "
                        + "SELECT ?, version, setting_key, from_date, setting FROM policy_version WHERE sheet_id = ? ORDER BY version",
                "INSERT INTO setting_history (sheet_id, setting_key, from_date, setting, made_on) "
                        + "SELECT ?, setting_key, from_date, setting, made_on FROM setting_history WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO sheet_permission (sheet_id, action, roles) "
                        + "SELECT ?, action, roles FROM sheet_permission WHERE sheet_id = ?",
                "INSERT INTO sheet_parent (sheet_id, parent_id) SELECT ?, parent_id FROM sheet_parent WHERE sheet_id = ?",
                "INSERT INTO sheet_role (sheet_id, user_name, role) SELECT ?, user_name, role FROM sheet_role WHERE sheet_id = ?",
                "INSERT INTO rate (sheet_id, grade, from_date, pct, to_date, version, forward_seq) "
                        + "SELECT ?, grade, from_date, pct, to_date, version, forward_seq FROM rate WHERE sheet_id = ?",
                "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, forward_seq) "
                        + "SELECT ?, grade, from_date, version, pct, to_date, forward_seq FROM rate_version WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO rate_history (sheet_id, grade, from_date, pct, to_date, made_on, forward_seq, withdrawn) "
                        + "SELECT ?, grade, from_date, pct, to_date, made_on, forward_seq, withdrawn FROM rate_history WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO sheet_holiday (sheet_id, holiday) SELECT ?, holiday FROM sheet_holiday WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO sheet_void_reason (sheet_id, reason) "
                        + "SELECT ?, reason FROM sheet_void_reason WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO claim_template (sheet_id, name, amount, note) "
                        + "SELECT ?, name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY id",
                "INSERT INTO sheet_tag (sheet_id, tag) SELECT ?, tag FROM sheet_tag WHERE sheet_id = ? ORDER BY id")) {
            run(c, sql, to, sheet);
        }
    }

    /** Every person, in list order, with their grades, holds, retirements, aliases and patrons. */
    private static Map<Long, Long> copyPeople(Connection c, String sheet, String to) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        Map<Long, Long> map = new LinkedHashMap<>();
        for (long id : ids) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade, terms, contact, tags, added_on, origin_sheet, retired_from, "
                            + "list_position) SELECT ?, name, grade, terms, contact, tags, added_on, origin_sheet, retired_from, "
                            + "list_position FROM person WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, id);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    map.put(id, keys.getLong(1));
                }
            }
        }
        for (Map.Entry<Long, Long> e : map.entrySet()) {
            long was = e.getKey();
            long now = e.getValue();
            for (String sql : List.of(
                    "INSERT INTO person_grade (person_id, from_date, grade) "
                            + "SELECT ?, from_date, grade FROM person_grade WHERE person_id = ? ORDER BY from_key",
                    "INSERT INTO person_terms (person_id, from_date, terms) "
                            + "SELECT ?, from_date, terms FROM person_terms WHERE person_id = ? ORDER BY from_date",
                    "INSERT INTO person_grade_history (person_id, from_date, grade, made_on) "
                            + "SELECT ?, from_date, grade, made_on FROM person_grade_history WHERE person_id = ? ORDER BY id",
                    "INSERT INTO person_hold (person_id, from_date, to_date, made_on) "
                            + "SELECT ?, from_date, to_date, made_on FROM person_hold WHERE person_id = ? ORDER BY id",
                    "INSERT INTO person_retire_history (person_id, retired_from, made_on) "
                            + "SELECT ?, retired_from, made_on FROM person_retire_history WHERE person_id = ? ORDER BY id",
                    "INSERT INTO person_retirement (person_id, from_date, to_date) "
                            + "SELECT ?, from_date, to_date FROM person_retirement WHERE person_id = ? ORDER BY id")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setLong(1, now);
                    ps.setLong(2, was);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) "
                            + "SELECT ?, ?, alias FROM person_alias WHERE person_id = ? ORDER BY id")) {
                ps.setString(1, to);
                ps.setLong(2, now);
                ps.setLong(3, was);
                ps.executeUpdate();
            }
        }
        // Patrons in the order they were named.
        List<long[]> patrons = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY named_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    patrons.add(new long[] {rs.getLong(1), rs.getLong(2)});
                }
            }
        }
        for (long[] p : patrons) {
            Long person = map.get(p[0]);
            Long patron = map.get(p[1]);
            if (person == null || patron == null) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, to);
                ps.setLong(2, person);
                ps.setLong(3, patron);
                ps.executeUpdate();
            }
        }
        return map;
    }

    /** Every period, open on the clone. */
    private static Map<Long, Long> copyPeriods(Connection c, String sheet, String to) throws SQLException {
        Map<Long, Long> map = new HashMap<>();
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM period WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        for (long id : ids) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date, open_cap) "
                            + "SELECT ?, name, from_date, to_date, open_cap FROM period WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, id);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    map.put(id, keys.getLong(1));
                }
            }
        }
        return map;
    }

    /** Every pool, then its members (people or other pools), with their shares and dates. */
    private static void copyPools(Connection c, String sheet, String to, Map<Long, Long> people) throws SQLException {
        Map<Long, Long> pools = new HashMap<>();
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        for (long id : ids) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool (sheet_id, name) SELECT ?, name FROM pool WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, id);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    pools.put(id, keys.getLong(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool_id, person_id, member_pool_id, share, from_date, to_date FROM pool_member "
                        + "WHERE sheet_id = ? ORDER BY id")) {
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
                    try (PreparedStatement ins = c.prepareStatement(
                            "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                        ins.setString(1, to);
                        ins.setLong(2, pool);
                        ins.setObject(3, newPerson);
                        ins.setObject(4, newMember);
                        ins.setBigDecimal(5, rs.getBigDecimal(4));
                        ins.setDate(6, rs.getDate(5));
                        ins.setDate(7, rs.getDate(6));
                        ins.executeUpdate();
                    }
                }
            }
        }
    }

    private static final String CLAIM_COPIED = "claim_date, note, opened_by, settled_due, amount, status, due_by, "
            + "deferred_until, proofs, proof_photos, late_entry, reminded_on, tags, void_reason, edited_by, added_seq, review_on, waived, held, created_on, review_user, pending_on, due_by_set"; // a copy keeps the rates its claim went by (V86)

    /** Every claim, person by person in list order, each person's oldest first; numbered afresh. */
    private static void copyClaims(Connection c, String sheet, String to, Map<Long, Long> people) throws SQLException {
        List<Copying> claims = new ArrayList<>();
        Map<Long, Long> personOf = new HashMap<>();
        for (long person : people.keySet()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT k.id, k.number, (SELECT MIN(l.on_date) FROM claim_log l WHERE l.claim_id = k.id "
                            + "AND l.status = 'OPEN'), (SELECT MIN(l.on_date) FROM claim_log l WHERE l.claim_id = k.id) "
                            + "FROM claim k WHERE k.sheet_id = ? AND k.person_id = ? ORDER BY k.list_order, k.id")) {
                ps.setString(1, sheet);
                ps.setLong(2, person);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Date opened = rs.getDate(3) != null ? rs.getDate(3) : rs.getDate(4);
                        claims.add(new Copying(rs.getLong(1), rs.getString(2),
                                opened == null ? null : opened.toLocalDate(), claims.size()));
                        personOf.put(rs.getLong(1), person);
                    }
                }
            }
        }
        // The clone's numbers, in the order the claims were opened, then the order they were added.
        List<Copying> numbered = new ArrayList<>();
        for (Copying k : claims) {
            if (k.number() != null) {
                numbered.add(k);
            }
        }
        numbered.sort(Comparator.comparing(Copying::openedOn, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingInt(Copying::order));
        Map<String, String> numbers = new HashMap<>();
        Map<Long, String> numberOf = new HashMap<>();
        for (Copying k : numbered) {
            String n = ClaimController.nextNumber(c, to, claimDate(c, k.id()));
            numbers.put(k.number(), n);
            numberOf.put(k.id(), n);
        }
        for (Copying k : claims) {
            String corrects;
            String splitFrom;
            try (PreparedStatement ps = c.prepareStatement("SELECT corrects, split_from FROM claim WHERE id = ?")) {
                ps.setLong(1, k.id());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    corrects = rs.getString(1);
                    splitFrom = rs.getString(2);
                }
            }
            long copy;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, number, corrects, split_from, list_order, " + CLAIM_COPIED
                            + ") SELECT ?, ?, ?, ?, ?, NEXT VALUE FOR claim_list_seq, " + CLAIM_COPIED
                            + " FROM claim WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, people.get(personOf.get(k.id())));
                ps.setString(3, numberOf.get(k.id()));
                ps.setString(4, corrects == null ? null : numbers.getOrDefault(corrects, corrects));
                ps.setString(5, splitFrom == null ? null : numbers.getOrDefault(splitFrom, splitFrom));
                ps.setLong(6, k.id());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    copy = keys.getLong(1);
                }
            }
            for (String sql : List.of(
                    "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, on_date, due) "
                            + "SELECT ?, ?, status, by_user, on_date, due FROM claim_log WHERE claim_id = ? ORDER BY id",
                    "INSERT INTO claim_comment (sheet_id, claim_id, by_user, on_date, text) "
                            + "SELECT ?, ?, by_user, on_date, text FROM claim_comment WHERE claim_id = ? ORDER BY id",
                    "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) "
                            + "SELECT ?, ?, label, qty, unit FROM claim_line WHERE claim_id = ? ORDER BY id")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, to);
                    ps.setLong(2, copy);
                    ps.setLong(3, k.id());
                    ps.executeUpdate();
                }
            }
            History.claim(c, to, copy);
        }
    }

    private static LocalDate claimDate(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT claim_date FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    private static void run(Connection c, String sql, String to, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, to);
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
    }

    private static String toSheet(Context ctx) {
        Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("toSheet");
        String to = raw == null ? "" : raw.toString().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("name the sheet to clone to");
        }
        return to;
    }
}
