package net.officefloor.hq.app;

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
 * A person's holds ({@code person_hold}): each from a from-date to an optional to-date, both
 * inclusive. A person may have several over time. The OPEN (and PENDING) claims of a person dated
 * within one of their holds count in no live total, unless a statement binds them.
 */
final class Holds {

    private Holds() {
    }

    /** A hold as the screen gets it: dates YYYY-MM-DD, {@code to} null when it has no end. */
    public record Hold(String from, String to) {

        /** Whether {@code date} falls within the hold. */
        boolean covers(LocalDate date) {
            return !date.isBefore(LocalDate.parse(from)) && (to == null || !date.isAfter(LocalDate.parse(to)));
        }
    }

    /** The person's holds, by from-date. */
    static List<Hold> of(Connection c, long personId) throws SQLException {
        List<Hold> holds = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_hold WHERE person_id = ? ORDER BY from_date, id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    holds.add(holdOf(rs, 1));
                }
            }
        }
        return holds;
    }

    /** The holds of everyone on the sheet, by person, each by from-date. */
    static Map<Long, List<Hold>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Hold>> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.person_id, h.from_date, h.to_date FROM person_hold h JOIN person p ON p.id = h.person_id "
                        + "WHERE p.sheet_id = ? ORDER BY h.from_date, h.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(holdOf(rs, 2));
                }
            }
        }
        return by;
    }

    /** Records a hold for the person. */
    static void add(Connection c, long personId, LocalDate from, LocalDate to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_hold (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setDate(3, to == null ? null : Date.valueOf(to));
            ps.executeUpdate();
        }
    }

    /** Whether any of the holds covers {@code date}. */
    static boolean covers(List<Hold> holds, LocalDate date) {
        if (holds == null) {
            return false;
        }
        for (Hold h : holds) {
            if (h.covers(date)) {
                return true;
            }
        }
        return false;
    }

    private static Hold holdOf(ResultSet rs, int col) throws SQLException {
        Date to = rs.getDate(col + 1);
        return new Hold(rs.getDate(col).toLocalDate().toString(), to == null ? null : to.toLocalDate().toString());
    }
}
