package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Who watches a person: per user, in the order they started watching. */
final class Watches {

    private Watches() {
    }

    /** The users watching the person, in the order they started watching. */
    static List<String> of(Connection c, long personId) throws SQLException {
        List<String> users = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    users.add(rs.getString(1));
                }
            }
        }
        return users;
    }

    /** The ids of the people on the sheet the user watches. */
    static Set<Long> byUser(Connection c, String sheet, String user) throws SQLException {
        Set<Long> ids = new HashSet<>();
        if (user == null || user.isBlank()) {
            return ids;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT w.person_id FROM person_watch w JOIN person p ON p.id = w.person_id"
                        + " WHERE p.sheet_id = ? AND w.user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user.trim());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /** Whether the user watches the person. */
    static boolean watches(Connection c, long personId, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_watch WHERE person_id = ? AND user_name = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Start (true) or stop (false) the user watching the person. */
    static void set(Connection c, long personId, String user, boolean on) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(on
                ? "INSERT INTO person_watch (person_id, user_name) VALUES (?, ?)"
                : "DELETE FROM person_watch WHERE person_id = ? AND user_name = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, user);
            ps.executeUpdate();
        }
    }

    /** One NOTIFY line per user watching the person, in the order they started watching; written
     *  after the claim's own line and before the rollup lines. */
    static void notify(Connection c, String sheet, String by, long personId, String personName, String number)
            throws SQLException {
        for (String watcher : of(c, personId)) {
            Audit.record("NOTIFY sheet=" + sheet + " by=" + by + " user=" + watcher + " person=" + personName
                    + " number=" + number);
        }
    }
}
