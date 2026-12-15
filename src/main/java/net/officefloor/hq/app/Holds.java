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
 * is no to-date). A hold takes nothing out of any total: it only keeps a person from a pool's cut while it is
 * in force. From the day the sheet's today reaches a person's retirement date, their open claims count in no
 * live due figure (unless a statement binds them), as if held over every date (see {@link #live}).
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

    /** A hold over every date: what a person's retirement is from the day the sheet's today reaches it. */
    private static final Hold ALWAYS = new Hold(LocalDate.MIN, null);

    /** Holds over every date: what a retired person's open claims count by in live totals. */
    static final Holds ALL = new Holds(List.of(ALWAYS));

    /** What applies to live totals in place of these holds: a hold takes nothing out of a total, so none, but a
     *  hold over every date when the person is retired from {@code retiredFrom} and the sheet's {@code today} is
     *  on or after it. */
    Holds live(LocalDate retiredFrom, LocalDate today) {
        if (retiredFrom == null || today == null || today.isBefore(retiredFrom)) {
            return NONE;
        }
        return ALL;
    }

    /** One person's holds as they apply to live totals (see {@link #live}). */
    static Holds liveOf(Connection c, long personId) throws SQLException {
        Holds holds = of(c, personId);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.retired_from, s.today FROM person p JOIN sheet s ON s.id = p.sheet_id WHERE p.id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return holds.live(date(rs.getDate(1)), date(rs.getDate(2)));
                }
            }
        }
        return holds;
    }

    /** Everyone's holds on the sheet as they apply to live totals (see {@link #live}), by person id (a
     *  person with none is absent). */
    static Map<Long, Holds> liveOfSheet(Connection c, String sheet) throws SQLException {
        // A person's own holds take nothing out of a live total: only a retirement in force does.
        Map<Long, Holds> holds = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, p.retired_from, s.today FROM person p JOIN sheet s ON s.id = p.sheet_id"
                        + " WHERE p.sheet_id = ? AND p.retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Holds live = NONE.live(date(rs.getDate(2)), date(rs.getDate(3)));
                    if (live.any()) {
                        holds.put(rs.getLong(1), live);
                    }
                }
            }
        }
        return holds;
    }

    private static LocalDate date(Date d) {
        return d == null ? null : d.toLocalDate();
    }

    /** Record a new hold for the person. */
    static void add(Connection c, long personId, LocalDate from, LocalDate to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_hold (person_id, from_date, to_date, made_on) VALUES (?, ?, ?,"
                        + " (SELECT s.today FROM person p JOIN sheet s ON s.id = p.sheet_id WHERE p.id = ?))")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setDate(3, to == null ? null : Date.valueOf(to));
            ps.setLong(4, personId);
            ps.executeUpdate();
        }
    }

    private static Hold hold(ResultSet rs) throws SQLException {
        Date to = rs.getDate(2);
        return new Hold(rs.getDate(1).toLocalDate(), to == null ? null : to.toLocalDate());
    }
}
