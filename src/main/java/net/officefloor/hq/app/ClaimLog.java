package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A claim's status log: one entry per status it has had, oldest first, each with the user who made the
 * change, the sheet's today when it was made and the claim's due as it was computed at that moment.
 */
final class ClaimLog {

    private ClaimLog() {
    }

    /** A status the claim had: by whom, on which day (YYYY-MM-DD), and its due then (two decimals, or n/a). */
    record Entry(String status, String by, String date, String due) {
    }

    /**
     * Log that claim {@code claimId} now has {@code status}, set by {@code user}; called after the claim's
     * row is written, within the change's transaction.
     */
    static Entry write(Connection c, String sheet, long claimId, String status, String user) throws SQLException {
        BigDecimal due = Rollup.claimDue(c, sheet, claimId);
        Date today;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                today = rs.getDate(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            ps.setString(4, user);
            ps.setDate(5, today);
            ps.setBigDecimal(6, due);
            ps.executeUpdate();
        }
        version(c, sheet, claimId);
        return new Entry(status, user, today.toLocalDate().toString(), StatementController.shown(due));
    }

    private static final String VERSION = "INSERT INTO claim_version (claim_id, person_id, amount, claim_date, due_by, deferred_until,"
            + " stated, stated_due, made_on) SELECT c.id, c.person_id, c.amount, c.claim_date, c.due_by, c.deferred_until,"
            + " c.stated, c.stated_due, s.today FROM claim c JOIN sheet s ON s.id = c.sheet_id WHERE c.sheet_id = ? AND ";

    /**
     * Keep the claim's person, amount, date, due-by, deferral and statement binding as they are now, made on the
     * sheet's today; called within a change's transaction after it writes any of them (see {@link AsOf}).
     */
    static void version(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(VERSION + "c.id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.executeUpdate();
        }
    }

    /** {@link #version} for every claim of a person. */
    static void versionPerson(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(VERSION + "c.person_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
    }

    /** The log of one claim, oldest first. */
    static List<Entry> of(Connection c, String sheet, long claimId) throws SQLException {
        return query(c, sheet, claimId).getOrDefault(claimId, List.of());
    }

    /** The logs of every claim on the sheet, by claim id, each oldest first. */
    static Map<Long, List<Entry>> ofSheet(Connection c, String sheet) throws SQLException {
        return query(c, sheet, null);
    }

    private static Map<Long, List<Entry>> query(Connection c, String sheet, Long claimId) throws SQLException {
        Map<Long, List<Entry>> logs = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, log_date, due FROM claim_log WHERE sheet_id = ?"
                        + (claimId == null ? "" : " AND claim_id = ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (claimId != null) {
                ps.setLong(2, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    logs.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Entry(rs.getString(2),
                            rs.getString(3), rs.getDate(4).toLocalDate().toString(), StatementController.shown(rs.getBigDecimal(5))));
                }
            }
        }
        return logs;
    }
}
