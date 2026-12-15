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
 * A person's holds: each runs from its from-date to its to-date (both inclusive; open-ended when there
 * is no to-date). A person's OPEN claims dated within one of their holds count in no live total, unless
 * a statement binds them.
 */
public record Holds(List<Hold> list) {

    /** One hold; {@code to} is null when it is open-ended. */
    public record Hold(LocalDate from, LocalDate to) {
        boolean covers(LocalDate date) {
            return !date.isBefore(from) && (to == null || !date.isAfter(to));
        }
    }

    /** A hold as the screen shows it: dates as YYYY-MM-DD, {@code to} null when open-ended. */
    public record Shown(String from, String to) {
    }

    static final Holds NONE = new Holds(List.of());

    /** Whether the person has any hold. */
    public boolean any() {
        return !list.isEmpty();
    }

    /** Whether a claim dated {@code date} falls within one of the holds. */
    public boolean covers(LocalDate date) {
        for (Hold h : list) {
            if (h.covers(date)) {
                return true;
            }
        }
        return false;
    }

    /** The holds as the screen shows them, in the order they were added. */
    public List<Shown> shown() {
        return list.stream().map(h -> new Shown(h.from().toString(), h.to() == null ? null : h.to().toString())).toList();
    }

    /** The holds of one person. */
    static Holds of(Connection c, long personId) throws SQLException {
        List<Hold> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_hold WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(hold(rs));
                }
            }
        }
        return new Holds(list);
    }

    /** The holds of everyone on the sheet, by person id (a person with none is absent). */
    static Map<Long, Holds> ofSheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Hold>> byPerson = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.person_id, h.from_date, h.to_date FROM person_hold h JOIN person p ON p.id = h.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY h.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date to = rs.getDate(3);
                    byPerson.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Hold(rs.getDate(2).toLocalDate(), to == null ? null : to.toLocalDate()));
                }
            }
        }
        Map<Long, Holds> holds = new HashMap<>();
        byPerson.forEach((id, l) -> holds.put(id, new Holds(l)));
        return holds;
    }

    /** Record a new hold for the person. */
    static void add(Connection c, long personId, LocalDate from, LocalDate to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_hold (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setDate(3, to == null ? null : Date.valueOf(to));
            ps.executeUpdate();
        }
    }

    private static Hold hold(ResultSet rs) throws SQLException {
        Date to = rs.getDate(2);
        return new Hold(rs.getDate(1).toLocalDate(), to == null ? null : to.toLocalDate());
    }
}
