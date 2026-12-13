package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A person's snapshot lines: one per SNAPSHOT written for them, oldest first, each as
 * {@code <the day being left> <due-total>} (due-total {@code n/a} when they had none).
 */
final class PersonSnapshots {

    private PersonSnapshots() {
    }

    /** Store one snapshot line for the person, for the day being left. */
    static void record(Connection c, String sheet, long person, LocalDate day, BigDecimal dueTotal)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_snapshot (sheet_id, person_id, left_day, due_total) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, person);
            ps.setDate(3, Date.valueOf(day));
            ps.setBigDecimal(4, dueTotal);
            ps.executeUpdate();
        }
    }

    /** Every person's snapshot lines on the sheet, oldest first. */
    static Map<Long, List<String>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, left_day, due_total FROM person_snapshot WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(line(rs));
                }
            }
        }
        return out;
    }

    /** One person's snapshot lines, oldest first. */
    static List<String> of(Connection c, String sheet, long person) throws SQLException {
        return bySheet(c, sheet).getOrDefault(person, List.of());
    }

    private static String line(ResultSet rs) throws SQLException {
        BigDecimal due = rs.getBigDecimal(3);
        return rs.getDate(2).toLocalDate() + " " + (due == null ? "n/a" : due.setScale(2).toPlainString());
    }
}
