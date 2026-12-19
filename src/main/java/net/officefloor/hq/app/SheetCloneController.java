package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cloning a sheet: a steward copies the whole sheet to another id that was never used.
 */
public final class SheetCloneController {

    private SheetCloneController() {
    }

    /** The request body of a clone: the id of the sheet to clone to. */
    public record CloneBody(String to) {
    }

    /**
     * POST /api/sheets/{id}/clone — a steward clones the sheet to another id, which must never have
     * been used. The clone gets this sheet's today, settings, roles, rates, holidays, void reasons,
     * templates and tags; its people (in list order) with their grades, terms, contacts, aliases,
     * holds, retirements and patrons; its pools and their members; its crews and their members; its periods (all open, with no
     * closed-period figures); and its claims with their status, frozen figures, dates, notes, tags,
     * logs and comments. Statements are not copied (nor the figures a statement bound). Each claim
     * that had a number takes the clone's next number, in the order the claims were opened (by the
     * sheet's today when each was opened, then by the order they were added to the clone). Refused,
     * writing nothing: by anyone but a steward (403); no id (400); an id already used, this sheet's
     * own included (409). Registered untracked: it holds both sheets' rollup locks (in id order) and
     * writes SHEET_CLONE_MADE on this sheet, then SHEET_CLONED on the clone followed by the clone's
     * rollup lines for every person and its totals, once it commits.
     */
    public static void cloneSheet(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        CloneBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(CloneBody.class);
        String to = body == null || body.to() == null ? "" : body.to().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("type the id of the sheet to clone to");
        }
        if (to.equals(sheet)) {
            throw new ConflictResponse("a sheet cannot be cloned onto itself");
        }
        Object first = Rollup.lock(sheet.compareTo(to) < 0 ? sheet : to);
        Object second = Rollup.lock(sheet.compareTo(to) < 0 ? to : sheet);
        synchronized (first) {
            synchronized (second) {
                List<String> lines = new ArrayList<>();
                try (Connection c = Database.dataSource().getConnection()) {
                    SheetController.today(c, sheet); // 404 for a sheet never loaded
                    if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                        throw new ForbiddenResponse("only a steward may clone the sheet");
                    }
                    c.setAutoCommit(false);
                    try {
                        if (exists(c, to)) {
                            throw new ConflictResponse("the sheet " + to + " is already in use");
                        }
                        copy(c, sheet, to, user);
                        lines.add("SHEET_CLONE_MADE sheet=" + sheet + " by=" + user + " to=" + to);
                        lines.add("SHEET_CLONED sheet=" + to + " by=" + user + " from=" + sheet);
                        // Every person and the totals count as moved: the clone starts from nothing.
                        Rollup.Snapshot none = new Rollup.Snapshot(Map.of(), null, null, null, null);
                        lines.addAll(Rollup.lines(to, user, none, Rollup.snapshot(c, to)));
                        c.commit();
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
                lines.forEach(Audit::record);
                ctx.json(Map.of("from", sheet, "to", to));
            }
        }
    }

    private static boolean exists(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Writes the clone of the sheet, in the connection's transaction. */
    private static void copy(Connection c, String from, String to, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet (id, created_by, today, policy_date, period_numbering_from, grace_days, "
                        + "entry_date, settle_batch, pot, fiscal_start_month, alert_threshold, escalate_after, review_sla, pending_sla, max_open, score_mid, score_high, score_log, cloned_from) "
                        + "SELECT ?, ?, today, policy_date, period_numbering_from, grace_days, entry_date, "
                        + "settle_batch, pot, fiscal_start_month, alert_threshold, escalate_after, review_sla, pending_sla, max_open, score_mid, score_high, score_log, ? FROM sheet WHERE id = ?")) {
            ps.setString(1, to);
            ps.setString(2, user);
            ps.setString(3, from);
            ps.setString(4, from);
            try {
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) { // made by someone else at the same moment
                    throw new ConflictResponse("the sheet " + to + " is already in use");
                }
                throw e;
            }
        }
        // The sheet's own lists, as they are.
        for (String sql : List.of(
                "INSERT INTO sheet_setting (sheet_id, setting_key, from_date, setting_value) "
                        + "SELECT ?, setting_key, from_date, setting_value FROM sheet_setting WHERE sheet_id = ?",
                "INSERT INTO policy_version (sheet_id, version_no, setting_key, from_date, setting_value) "
                        + "SELECT ?, version_no, setting_key, from_date, setting_value FROM policy_version WHERE sheet_id = ?",
                "INSERT INTO sheet_permission (sheet_id, action, roles) "
                        + "SELECT ?, action, roles FROM sheet_permission WHERE sheet_id = ?",
                "INSERT INTO sheet_role (sheet_id, user_name, role) "
                        + "SELECT ?, user_name, role FROM sheet_role WHERE sheet_id = ?",
                "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, after_added) "
                        + "SELECT ?, grade, pct, from_date, to_date, version, after_added FROM rate WHERE sheet_id = ?",
                "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, after_added) "
                        + "SELECT ?, grade, from_date, version, pct, to_date, after_added FROM rate_version WHERE sheet_id = ?",
                "INSERT INTO sheet_grade (sheet_id, grade, seq) "
                        + "SELECT ?, grade, seq FROM sheet_grade WHERE sheet_id = ?",
                "INSERT INTO retired_grade (sheet_id, grade) "
                        + "SELECT ?, grade FROM retired_grade WHERE sheet_id = ?",
                "INSERT INTO holiday (sheet_id, holiday_date) "
                        + "SELECT ?, holiday_date FROM holiday WHERE sheet_id = ?",
                "INSERT INTO void_reason (sheet_id, reason, seq) "
                        + "SELECT ?, reason, seq FROM void_reason WHERE sheet_id = ?",
                "INSERT INTO claim_template (sheet_id, name, amount, note, seq) "
                        + "SELECT ?, name, amount, note, seq FROM claim_template WHERE sheet_id = ?",
                "INSERT INTO sheet_tag (sheet_id, tag) SELECT ?, tag FROM sheet_tag WHERE sheet_id = ?",
                "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) "
                        + "SELECT ?, name, from_date, to_date, claim_cap FROM period WHERE sheet_id = ? ORDER BY id")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, to);
                ps.setString(2, from);
                ps.executeUpdate();
            }
        }

        // People, in list order, so they keep it on the clone.
        Map<Long, Long> people = new LinkedHashMap<>();
        for (long id : ids(c, "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_order, id", from)) {
            people.put(id, insert(c,
                    "INSERT INTO person (sheet_id, name, grade, version, retired_from, held, terms, contact, origin_sheet, tags) "
                            + "SELECT ?, name, grade, version, retired_from, held, terms, contact, origin_sheet, tags "
                            + "FROM person WHERE sheet_id = ? AND id = ?", to, from, id));
        }
        for (Map.Entry<Long, Long> p : people.entrySet()) {
            for (String sql : List.of(
                    "INSERT INTO person_grade (sheet_id, person_id, grade, from_date) "
                            + "SELECT ?, ?, grade, from_date FROM person_grade WHERE sheet_id = ? AND person_id = ? ORDER BY id",
                    "INSERT INTO person_terms (sheet_id, person_id, from_date, terms) "
                            + "SELECT ?, ?, from_date, terms FROM person_terms WHERE sheet_id = ? AND person_id = ? ORDER BY id",
                    "INSERT INTO person_alias (sheet_id, person_id, alias) "
                            + "SELECT ?, ?, alias FROM person_alias WHERE sheet_id = ? AND person_id = ? ORDER BY id",
                    "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) "
                            + "SELECT ?, ?, from_date, to_date FROM person_hold WHERE sheet_id = ? AND person_id = ? ORDER BY id",
                    "INSERT INTO person_retirement (sheet_id, person_id, from_date, to_date) "
                            + "SELECT ?, ?, from_date, to_date FROM person_retirement WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, to);
                    ps.setLong(2, p.getValue());
                    ps.setString(3, from);
                    ps.setLong(4, p.getKey());
                    ps.executeUpdate();
                }
            }
        }
        // Patron links, in the order they were made.
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY seq");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
            ps.setString(1, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Long person = people.get(rs.getLong(1));
                    Long patron = people.get(rs.getLong(2));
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

        // Pools, then their members (people or other pools).
        Map<Long, Long> pools = new HashMap<>();
        for (long id : ids(c, "SELECT id FROM pool WHERE sheet_id = ? ORDER BY id", from)) {
            pools.put(id, insert(c, "INSERT INTO pool (sheet_id, name) SELECT ?, name FROM pool WHERE sheet_id = ? AND id = ?",
                    to, from, id));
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
                    Long personId = rs.getObject(2, Long.class);
                    Long memberPool = rs.getObject(3, Long.class);
                    ins.setString(1, to);
                    ins.setLong(2, pools.get(rs.getLong(1)));
                    ins.setObject(3, personId == null ? null : people.get(personId));
                    ins.setObject(4, memberPool == null ? null : pools.get(memberPool));
                    ins.setBigDecimal(5, rs.getBigDecimal(4));
                    ins.setDate(6, rs.getDate(5));
                    ins.setDate(7, rs.getDate(6));
                    ins.executeUpdate();
                }
            }
        }

        // Crews (with their leads), then their members.
        Map<Long, Long> crews = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name, lead_id FROM crew WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement("INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)",
                        java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ins.setString(1, to);
                    ins.setString(2, rs.getString(2));
                    Long lead = rs.getObject(3, Long.class);
                    if (lead == null) {
                        ins.setNull(3, java.sql.Types.BIGINT);
                    } else {
                        ins.setLong(3, people.get(lead));
                    }
                    ins.executeUpdate();
                    try (ResultSet keys = ins.getGeneratedKeys()) {
                        keys.next();
                        crews.put(rs.getLong(1), keys.getLong(1));
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT crew_id, person_id FROM crew_member WHERE sheet_id = ? ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO crew_member (sheet_id, crew_id, person_id) VALUES (?, ?, ?)")) {
            ps.setString(1, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ins.setString(1, to);
                    ins.setLong(2, crews.get(rs.getLong(1)));
                    ins.setLong(3, people.get(rs.getLong(2)));
                    ins.executeUpdate();
                }
            }
        }

        // Claims, person by person in list order, each person's in the order they are listed (oldest
        // first), with their logs, comments and lines. Figures a statement bound are not carried.
        Map<Long, Long> claims = new LinkedHashMap<>();
        for (Map.Entry<Long, Long> p : people.entrySet()) {
            List<Long> claimIds = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_order, id")) {
                ps.setString(1, from);
                ps.setLong(2, p.getKey());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        claimIds.add(rs.getLong(1));
                    }
                }
            }
            for (long claimId : claimIds) {
                long newId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, settled_due, opened_by, "
                                + "due_by, due_by_set, deferred_until, proofs, photo_proofs, late_entry, reminded_on, escalated, review_on, pending_on, waived, held, ext_ref, tags, void_reason, "
                                + "edited_by, settle_batch, terms, added_seq, review_assignee) "
                                + "SELECT ?, ?, amount, claim_date, note, status, settled_due, opened_by, "
                                + "due_by, due_by_set, deferred_until, proofs, photo_proofs, late_entry, reminded_on, escalated, review_on, pending_on, waived, held, ext_ref, tags, void_reason, "
                                + "edited_by, settle_batch, terms, added_seq, review_assignee FROM claim WHERE id = ? AND sheet_id = ?",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, to);
                    ps.setLong(2, p.getValue());
                    ps.setLong(3, claimId);
                    ps.setString(4, from);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        newId = keys.getLong(1);
                    }
                }
                claims.put(claimId, newId);
                for (String sql : List.of(
                        "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) "
                                + "SELECT ?, ?, status, by_user, log_date, due FROM claim_log "
                                + "WHERE sheet_id = ? AND claim_id = ? ORDER BY id",
                        "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text) "
                                + "SELECT ?, ?, by_user, comment_date, text FROM claim_comment "
                                + "WHERE sheet_id = ? AND claim_id = ? ORDER BY id",
                        "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit_amount) "
                                + "SELECT ?, ?, label, qty, unit_amount FROM claim_line "
                                + "WHERE sheet_id = ? AND claim_id = ? ORDER BY id")) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setString(1, to);
                        ps.setLong(2, newId);
                        ps.setString(3, from);
                        ps.setLong(4, claimId);
                        ps.executeUpdate();
                    }
                }
            }
        }

        // Each claim that had a number takes the clone's next, in the order the claims were opened
        // (by the sheet's today when each was opened, then by the order they were added).
        Map<Long, String> oldNumbers = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, claim_number FROM claim WHERE sheet_id = ? AND claim_number IS NOT NULL")) {
            ps.setString(1, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    oldNumbers.put(claims.get(rs.getLong(1)), rs.getString(2));
                }
            }
        }
        Map<String, String> numbers = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.id, k.due_by FROM claim k WHERE k.sheet_id = ? ORDER BY "
                        + "COALESCE((SELECT MIN(l.log_date) FROM claim_log l WHERE l.sheet_id = k.sheet_id "
                        + "AND l.claim_id = k.id AND l.status = 'OPEN'), k.claim_date), k.id");
                PreparedStatement up = c.prepareStatement(
                        "UPDATE claim SET claim_number = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, to);
            List<Object[]> order = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    order.add(new Object[] {rs.getLong(1), rs.getDate(2).toLocalDate()});
                }
            }
            for (Object[] row : order) {
                long made = (Long) row[0];
                String old = oldNumbers.get(made);
                if (old == null) {
                    continue;
                }
                String number = ClaimController.nextNumber(c, to, (java.time.LocalDate) row[1]);
                numbers.put(old, number);
                up.setString(1, number);
                up.setLong(2, made);
                up.setString(3, to);
                up.executeUpdate();
            }
        }
        // A correction, or a claim split from another, names its claim by its number on the clone.
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, corrects, split_from FROM claim WHERE sheet_id = ? "
                        + "AND (corrects IS NOT NULL OR split_from IS NOT NULL)")) {
            ps.setString(1, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try (PreparedStatement up = c.prepareStatement(
                            "UPDATE claim SET corrects = ?, split_from = ? WHERE id = ? AND sheet_id = ?")) {
                        up.setString(1, rs.getString(2) == null ? null : numbers.get(rs.getString(2)));
                        up.setString(2, rs.getString(3) == null ? null : numbers.get(rs.getString(3)));
                        up.setLong(3, claims.get(rs.getLong(1)));
                        up.setString(4, to);
                        up.executeUpdate();
                    }
                }
            }
        }
    }

    private static List<Long> ids(Connection c, String sql, String sheet) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    /** Runs an INSERT ... SELECT of one row (to sheet, from sheet, row id) and answers the new row's id. */
    private static long insert(Connection c, String sql, String to, String from, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, to);
            ps.setString(2, from);
            ps.setLong(3, id);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }
}
