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
        return new Entry(status, user, today.toLocalDate().toString(), StatementController.shown(due));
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
