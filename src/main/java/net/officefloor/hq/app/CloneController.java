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

/** Cloning a sheet to another, never used, id. */
public final class CloneController {

    private CloneController() {
    }

    /**
     * POST /api/sheets/{id}/clone {toSheet} — a steward clones the sheet to another id that was never
     * used. The clone gets this sheet's today, settings, roles, rates, holidays, void reasons,
     * templates, people (grades, terms, contacts, aliases, holds, retirements, patrons), pools, periods
     * (all open) and claims (status, frozen figures, dates, notes, tags, logs and comments). A claim that
     * had a number takes the clone's next one, in the order the claims were opened (the sheet's today
     * when each was opened, then the order they were added to the clone). Statements are not copied, so
     * no figure is bound by one. Anyone else (403), a blank id or this sheet's own (400), or an id
     * already used (409) is refused. Writes SHEET_CLONE_MADE here, and SHEET_CLONED with the clone's
     * rollup for every person and its totals on the clone.
     */
    public static void cloneSheet(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        String to = text(ctx.bodyAsClass(Map.class).get("toSheet"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Audit.hold();
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can clone the sheet", Map.of("reason", "NOT_STEWARD"));
                }
                if (to.isEmpty()) {
                    throw new BadRequestResponse("Type the id of the sheet to clone to");
                }
                if (to.length() > 200) {
                    throw new BadRequestResponse("The sheet id is too long");
                }
                if (to.equals(sheet)) {
                    throw new ConflictResponse("A sheet cannot be cloned to itself", Map.of("reason", "SHEET_USED"));
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                    ps.setString(1, to);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("That sheet is already used", Map.of("reason", "SHEET_USED"));
                        }
                    }
                }
                copy(c, sheet, to, user);
                Audit.change("SHEET_CLONE_MADE", sheet, user, "to=" + to);
                Audit.change("SHEET_CLONED", to, user, "from=" + sheet);
                Rollup.auditAll(c, to, user);
                c.commit();
                Audit.release();
            } catch (SQLException e) {
                Audit.discard();
                c.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictResponse("That sheet is already used", Map.of("reason", "SHEET_USED"));
                }
                throw e;
            } catch (RuntimeException e) {
                Audit.discard();
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("id", sheet, "toSheet", to));
    }

    private static void copy(Connection c, String from, String to, String user) throws SQLException {
        // The sheet itself, with its today and the settings kept on it; its numbering starts afresh.
        update(c, "INSERT INTO sheet (id, created_by, today, policy_date, period_numbering_from, grace_days, escalate_after, review_sla, pending_sla, max_open, entry_date, "
                + "pot, alert_threshold, proof_kinds, default_grade, parent_id, last_settle_batch, cloned_from) "
                + "SELECT ?, ?, today, policy_date, period_numbering_from, grace_days, escalate_after, review_sla, pending_sla, max_open, entry_date, pot, alert_threshold, proof_kinds, default_grade, parent_id, "
                + "last_settle_batch, id FROM sheet WHERE id = ?", to, user, from);
        update(c, "INSERT INTO setting_value (sheet_id, setting_key, from_date, setting) "
                + "SELECT ?, setting_key, from_date, setting FROM setting_value WHERE sheet_id = ?", to, from);
        update(c, "INSERT INTO policy_version (sheet_id, version, setting_key, from_date, setting) "
                + "SELECT ?, version, setting_key, from_date, setting FROM policy_version WHERE sheet_id = ?", to, from);
        update(c, "INSERT INTO sheet_permission (sheet_id, action, roles) "
                + "SELECT ?, action, roles FROM sheet_permission WHERE sheet_id = ?", to, from);
        update(c, "INSERT INTO sheet_role (sheet_id, user_name, role) "
                + "SELECT ?, user_name, role FROM sheet_role WHERE sheet_id = ?", to, from);
        update(c, "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, after_claim) "
                + "SELECT ?, grade, pct, from_date, to_date, version, after_claim FROM rate WHERE sheet_id = ? ORDER BY id", to, from);
        update(c, "INSERT INTO rate_version (rate_id, version, pct, to_date, after_claim, sheet_id) "
                + "SELECT n.id, v.version, v.pct, v.to_date, v.after_claim, n.sheet_id FROM rate_version v JOIN rate o ON o.id = v.rate_id "
                + "JOIN rate n ON n.sheet_id = ? AND n.grade = o.grade AND n.from_date IS NOT DISTINCT FROM o.from_date "
                + "WHERE o.sheet_id = ? ORDER BY v.id", to, from);
        update(c, "INSERT INTO holiday (sheet_id, holiday_date) "
                + "SELECT ?, holiday_date FROM holiday WHERE sheet_id = ? ORDER BY id", to, from);
        update(c, "INSERT INTO void_reason (sheet_id, reason) "
                + "SELECT ?, reason FROM void_reason WHERE sheet_id = ? ORDER BY id", to, from);
        update(c, "INSERT INTO claim_template (sheet_id, name, amount, note) "
                + "SELECT ?, name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY id", to, from);
        update(c, "INSERT INTO claim_tag_used (sheet_id, tag) SELECT ?, tag FROM claim_tag_used WHERE sheet_id = ?", to, from);
        update(c, "INSERT INTO grade_added (sheet_id, grade) SELECT ?, grade FROM grade_added WHERE sheet_id = ? ORDER BY id", to, from);
        update(c, "INSERT INTO grade_retired (sheet_id, grade) SELECT ?, grade FROM grade_retired WHERE sheet_id = ?", to, from);

        // People, in list order, with what is kept for each of them.
        List<Long> people = ids(c, "SELECT id FROM person WHERE sheet_id = ? ORDER BY " + PersonController.LIST_ORDER, from);
        Map<Long, Long> personIds = new LinkedHashMap<>();
        for (long id : people) {
            personIds.put(id, insert(c, "INSERT INTO person (sheet_id, name, terms, contact, retired_from, list_pos, transferred_from, tags, transferred_on) "
                    + "SELECT ?, name, terms, contact, retired_from, list_pos, transferred_from, tags, transferred_on FROM person WHERE id = ?", to, id));
        }
        for (Map.Entry<Long, Long> p : personIds.entrySet()) {
            long was = p.getKey();
            long now = p.getValue();
            update(c, "INSERT INTO person_grade (sheet_id, person_id, from_date, grade) "
                    + "SELECT ?, ?, from_date, grade FROM person_grade WHERE person_id = ? ORDER BY id", to, now, was);
            update(c, "INSERT INTO person_terms (sheet_id, person_id, from_date, terms) "
                    + "SELECT ?, ?, from_date, terms FROM person_terms WHERE person_id = ? ORDER BY id", to, now, was);
            update(c, "INSERT INTO person_alias (sheet_id, person_id, alias) "
                    + "SELECT ?, ?, alias FROM person_alias WHERE person_id = ? ORDER BY id", to, now, was);
            update(c, "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) "
                    + "SELECT ?, ?, from_date, to_date FROM person_hold WHERE person_id = ? ORDER BY id", to, now, was);
            update(c, "INSERT INTO person_retirement (sheet_id, person_id, from_date, to_date) "
                    + "SELECT ?, ?, from_date, to_date FROM person_retirement WHERE person_id = ? ORDER BY id", to, now, was);
        }
        // Patrons, in the order they were named.
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY seq");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
            ps.setString(1, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Long person = personIds.get(rs.getLong(1));
                    Long patron = personIds.get(rs.getLong(2));
                    if (person == null || patron == null) {
                        continue;
                    }
                    ins.setString(1, to);
                    ins.setLong(2, person);
                    ins.setLong(3, patron);
                    ins.executeUpdate();
                }
            }
        }

        // Pools and their members (people or other pools).
        Map<Long, Long> poolIds = new HashMap<>();
        for (long id : ids(c, "SELECT id FROM pool WHERE sheet_id = ? ORDER BY id", from)) {
            poolIds.put(id, insert(c, "INSERT INTO pool (sheet_id, name) SELECT ?, name FROM pool WHERE id = ?", to, id));
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool_id, person_id, member_pool_id, share, from_date, to_date FROM pool_member "
                        + "WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Long pool = poolIds.get(rs.getLong(1));
                    long person = rs.getLong(2);
                    Long newPerson = rs.wasNull() ? null : personIds.get(person);
                    long member = rs.getLong(3);
                    Long newMember = rs.wasNull() ? null : poolIds.get(member);
                    if (pool == null || (newPerson == null && newMember == null)) {
                        continue;
                    }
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

        // Crews, their leads and members.
        try (PreparedStatement ps = c.prepareStatement("SELECT id, lead_id FROM crew WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, from);
            List<long[]> crews = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    // A crew without a lead is kept as -1, cloned without one.
                    crews.add(new long[] {rs.getLong(1), rs.getObject(2) == null ? -1 : rs.getLong(2)});
                }
            }
            for (long[] crew : crews) {
                Long lead = crew[1] == -1 ? null : personIds.get(crew[1]);
                if (lead == null && crew[1] != -1) {
                    continue;
                }
                long newCrew = insert(c, "INSERT INTO crew (sheet_id, name, lead_id) SELECT ?, name, " + lead + " FROM crew WHERE id = ?", to, crew[0]);
                try (PreparedStatement mp = c.prepareStatement("SELECT person_id FROM crew_member WHERE crew_id = ? ORDER BY id");
                        PreparedStatement ins = c.prepareStatement(
                                "INSERT INTO crew_member (sheet_id, crew_id, person_id) VALUES (?, ?, ?)")) {
                    mp.setLong(1, crew[0]);
                    try (ResultSet rs = mp.executeQuery()) {
                        while (rs.next()) {
                            Long person = personIds.get(rs.getLong(1));
                            if (person == null) {
                                continue;
                            }
                            ins.setString(1, to);
                            ins.setLong(2, newCrew);
                            ins.setLong(3, person);
                            ins.executeUpdate();
                        }
                    }
                }
            }
        }

        // Periods, every one open.
        update(c, "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) "
                + "SELECT ?, name, from_date, to_date, claim_cap FROM period WHERE sheet_id = ? ORDER BY id", to, from);

        // Claims: person by person in list order, each person's in the order they are listed (oldest first).
        record Copied(long was, long now, boolean numbered, LocalDate openedOn, LocalDate dueBy, String number) {
        }
        List<Copied> claims = new ArrayList<>();
        for (Map.Entry<Long, Long> p : personIds.entrySet()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.id, cl.number, "
                            + "(SELECT l.on_date FROM claim_log l WHERE l.claim_id = cl.id AND l.sheet_id = cl.sheet_id "
                            + "AND l.status = 'OPEN' ORDER BY l.id LIMIT 1), "
                            + "(SELECT l.on_date FROM claim_log l WHERE l.claim_id = cl.id AND l.sheet_id = cl.sheet_id "
                            + "ORDER BY l.id LIMIT 1), cl.claim_date, cl.due_by "
                            + "FROM claim cl WHERE cl.person_id = ? AND cl.sheet_id = ? ORDER BY cl.list_seq")) {
                ps.setLong(1, p.getKey());
                ps.setString(2, from);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long was = rs.getLong(1);
                        String number = rs.getString(2);
                        Date opened = rs.getDate(3);
                        if (opened == null) {
                            opened = rs.getDate(4) != null ? rs.getDate(4) : rs.getDate(5);
                        }
                        long now = insert(c, "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, "
                                + "opened_by, due_by, due, deferred_until, proofs, late_entry, reminded_on, tags, void_reason, "
                                + "edited_by, terms, corrects, split_from, ext_ref, settle_batch, escalated, waived, proof_photos, held, due_by_set) "
                                + "SELECT ?, ?, amount, claim_date, note, status, opened_by, due_by, due, deferred_until, "
                                + "proofs, late_entry, reminded_on, tags, void_reason, edited_by, terms, corrects, split_from, "
                                + "ext_ref, settle_batch, escalated, waived, proof_photos, held, due_by_set FROM claim WHERE id = ?", to, p.getValue(), was);
                        claims.add(new Copied(was, now, number != null, opened.toLocalDate(),
                                rs.getDate(6).toLocalDate(), number));
                    }
                }
            }
        }
        // Numbers: the clone's own, in the order the claims were opened.
        List<Copied> numbered = new ArrayList<>(claims.stream().filter(Copied::numbered).toList());
        numbered.sort(Comparator.comparing(Copied::openedOn).thenComparingLong(Copied::now));
        Map<String, String> renumbered = new HashMap<>();
        for (Copied m : numbered) {
            String number = ClaimController.nextNumber(c, to, m.dueBy());
            renumbered.put(m.number(), number);
            update(c, "UPDATE claim SET number = ? WHERE id = ?", number, m.now());
        }
        // A correction or split names a claim by number: its new number.
        for (String column : List.of("corrects", "split_from")) {
            for (Copied m : claims) {
                String named;
                try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM claim WHERE id = ?")) {
                    ps.setLong(1, m.now());
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        named = rs.getString(1);
                    }
                }
                if (named != null) {
                    update(c, "UPDATE claim SET " + column + " = ? WHERE id = ?", renumbered.get(named), m.now());
                }
            }
        }
        // A forward-only rate names the last claim before it was saved: in the clone, the last copy of a
        // claim at or before it (0 when none was), so the copies of the claims already there keep the rates
        // they used. Copies are made person by person, so this holds exactly when ids keep their order.
        for (String table : List.of("rate", "rate_version")) {
            Map<Long, Long> marks = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, after_claim FROM " + table + " WHERE sheet_id = ? AND after_claim IS NOT NULL")) {
                ps.setString(1, to);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        marks.put(rs.getLong(1), rs.getLong(2));
                    }
                }
            }
            for (Map.Entry<Long, Long> mark : marks.entrySet()) {
                long now = 0;
                for (Copied m : claims) {
                    if (m.was() <= mark.getValue()) {
                        now = Math.max(now, m.now());
                    }
                }
                update(c, "UPDATE " + table + " SET after_claim = ? WHERE id = ?", now, mark.getKey());
            }
        }
        // Logs, comments and lines go with the claims.
        for (Copied m : claims) {
            update(c, "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, on_date, due) "
                    + "SELECT ?, ?, status, by_user, on_date, due FROM claim_log WHERE claim_id = ? AND sheet_id = ? ORDER BY id",
                    to, m.now(), m.was(), from);
            update(c, "INSERT INTO claim_comment (sheet_id, claim_id, by_user, on_date, text) "
                    + "SELECT ?, ?, by_user, on_date, text FROM claim_comment WHERE claim_id = ? AND sheet_id = ? ORDER BY id",
                    to, m.now(), m.was(), from);
            update(c, "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) "
                    + "SELECT ?, ?, label, qty, unit FROM claim_line WHERE claim_id = ? AND sheet_id = ? ORDER BY id",
                    to, m.now(), m.was(), from);
        }
    }

    private static void bind(PreparedStatement ps, Object... args) throws SQLException {
        for (int i = 0; i < args.length; i++) {
            ps.setObject(i + 1, args[i]);
        }
    }

    private static void update(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            ps.executeUpdate();
        }
    }

    private static long insert(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bind(ps, args);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static List<Long> ids(Connection c, String sql, String sheet) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
