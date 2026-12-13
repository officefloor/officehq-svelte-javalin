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
 * A person's holds: each runs from its from-date to its to-date (both inclusive; null: open ended).
 * A person may have several. While a claim's date is within one, the claim — when OPEN or PENDING
 * and not bound by a statement — counts in no live total.
 */
public final class PersonHolds {

    private PersonHolds() {
    }

    /** A hold as the screen shows it: dates as YYYY-MM-DD, {@code to} null when open ended. */
    public record Hold(long id, String from, String to) {

        /** Whether the date is within the hold. */
        boolean covers(LocalDate date) {
            return !date.isBefore(LocalDate.parse(from)) && (to == null || !date.isAfter(LocalDate.parse(to)));
        }
    }

    /** Whether any of the holds covers the date. */
    static boolean covers(List<Hold> holds, String date) {
        if (holds.isEmpty()) {
            return false;
        }
        LocalDate d = LocalDate.parse(date);
        for (Hold h : holds) {
            if (h.covers(d)) {
                return true;
            }
        }
        return false;
    }

    /** Every person's holds on the sheet, by person id, in the order they were made. */
    static Map<Long, List<Hold>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Hold>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, id, from_date, to_date FROM person_hold WHERE sheet_id = ? ORDER BY person_id, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(hold(rs));
                }
            }
        }
        return out;
    }

    /** One person's holds, in the order they were made. */
    static List<Hold> of(Connection c, String sheet, long personId) throws SQLException {
        List<Hold> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, id, from_date, to_date FROM person_hold WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(hold(rs));
                }
            }
        }
        return out;
    }

    /** Record a hold for the person. */
    static void record(Connection c, String sheet, long personId, LocalDate from, LocalDate to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date, made_on) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(from));
            ps.setDate(4, to == null ? null : Date.valueOf(to));
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.executeUpdate();
        }
    }

    private static Hold hold(ResultSet rs) throws SQLException {
        Date to = rs.getDate(4);
        return new Hold(rs.getLong(2), rs.getDate(3).toLocalDate().toString(),
                to == null ? null : to.toLocalDate().toString());
    }
}
