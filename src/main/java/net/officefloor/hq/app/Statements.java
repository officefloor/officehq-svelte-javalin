package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Statements carried from one person to another by a merge or a transfer. The receiving person's
 * statement count becomes their own plus the other's; their last statement stays theirs, or, having
 * none, becomes the other's last.
 */
final class Statements {

    private Statements() {
    }

    /**
     * Gives the receiving person (on {@code targetSheet}) a copy of each of the other person's
     * statements, in the order taken, ahead of their own: the receiver's own statements are taken
     * again after them (same figures and dates) so their latest stays their last. The other person's
     * own statements are left for the caller to remove.
     */
    static void carry(Connection c, long fromId, String targetSheet, long intoId) throws SQLException {
        long ownLast;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(MAX(id), 0) FROM statement WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                ownLast = rs.getLong(1);
            }
        }
        copy(c, fromId, targetSheet, intoId, Long.MAX_VALUE);
        if (ownLast > 0) {
            // the receiver's own statements follow the carried ones, so their last stays theirs
            copy(c, intoId, targetSheet, intoId, ownLast);
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM statement WHERE person_id = ? AND id <= ?")) {
                ps.setLong(1, intoId);
                ps.setLong(2, ownLast);
                ps.executeUpdate();
            }
        }
    }

    /** Copies the person's statements up to {@code upTo} (by id) to the receiver, in the order taken. */
    private static void copy(Connection c, long fromId, String targetSheet, long intoId, long upTo)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO statement (sheet_id, person_id, due_total, claims, taken_on, taken_by) "
                        + "SELECT ?, ?, due_total, claims, taken_on, taken_by FROM statement "
                        + "WHERE person_id = ? AND id <= ? ORDER BY id")) {
            ps.setString(1, targetSheet);
            ps.setLong(2, intoId);
            ps.setLong(3, fromId);
            ps.setLong(4, upTo);
            ps.executeUpdate();
        }
    }
}
