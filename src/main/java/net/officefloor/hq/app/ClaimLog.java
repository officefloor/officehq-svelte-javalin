package net.officefloor.hq.app;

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
 * A claim's status log: one line per status it has had, oldest first, as
 * {@code <STATUS> by <user> on <date> due=<due>}, where the date is the sheet's today when the
 * change was made and the due is the claim's due as it was computed then.
 */
final class ClaimLog {

    private ClaimLog() {
    }

    /**
     * Appends a line for the claim's current status, in the caller's transaction, after the change
     * is made (so the due is the claim's due as the change leaves it).
     */
    static void append(Connection c, String sheet, long claimId, String user) throws SQLException {
        ClaimController.Claim claim;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                claim = ClaimController.claimOf(rs);
            }
        }
        java.math.BigDecimal due = Rollup.dueOf(c, sheet, claim);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (claim_id, status, by_user, on_date, due) VALUES (?, ?, ?, ?, ?)")) {
            ps.setLong(1, claimId);
            ps.setString(2, claim.status());
            ps.setString(3, user);
            ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(5, due == null ? "n/a" : due.toPlainString());
            ps.executeUpdate();
        }
    }

    /** The log lines of every claim on the sheet, by claim id, oldest first. */
    static Map<Long, List<String>> ofSheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT l.claim_id, l.status, l.by_user, l.on_date, l.due FROM claim_log l "
                        + "JOIN claim k ON k.id = l.claim_id WHERE k.sheet_id = ? ORDER BY l.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(line(rs));
                }
            }
        }
        return by;
    }

    /** The claim's log lines, oldest first. */
    static List<String> of(Connection c, long claimId) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, on_date, due FROM claim_log WHERE claim_id = ? ORDER BY id")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.add(line(rs));
                }
            }
        }
        return lines;
    }

    /** The claims, each with its log. */
    static List<ClaimController.Claim> attach(Connection c, String sheet, List<ClaimController.Claim> claims)
            throws SQLException {
        Map<Long, List<String>> logs = ofSheet(c, sheet);
        List<ClaimController.Claim> with = new ArrayList<>(claims.size());
        for (ClaimController.Claim claim : claims) {
            with.add(claim.withLog(logs.getOrDefault(claim.id(), List.of())));
        }
        return with;
    }

    /** The date of the claim's latest log line with the given status, or null if it has none. */
    static java.time.LocalDate lastOn(Connection c, long claimId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT on_date FROM claim_log WHERE claim_id = ? AND status = ? ORDER BY id DESC LIMIT 1")) {
            ps.setLong(1, claimId);
            ps.setString(2, status);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    private static String line(ResultSet rs) throws SQLException {
        return rs.getString(2) + " by " + rs.getString(3) + " on " + rs.getDate(4).toLocalDate() + " due="
                + rs.getString(5);
    }
}
