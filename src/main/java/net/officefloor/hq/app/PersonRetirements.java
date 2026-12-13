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
 * A person's past retirements: each runs from the date they were retired from to the day they were
 * unretired. A claim dated after the from and before the to of one is refused, as a claim after a
 * retirement is.
 */
public final class PersonRetirements {

    private PersonRetirements() {
    }

    /** A past retirement as the screen shows it: dates as YYYY-MM-DD. */
    public record Retirement(String from, String to) {

        /** Whether the date is strictly after the from and strictly before the to. */
        boolean within(LocalDate date) {
            return date.isAfter(LocalDate.parse(from)) && date.isBefore(LocalDate.parse(to));
        }
    }

    /** Every person's past retirements on the sheet, by person id, in the order they ended. */
    static Map<Long, List<Retirement>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Retirement>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, retired_from, retired_to FROM person_retirement WHERE sheet_id = ?"
                        + " ORDER BY person_id, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(retirement(rs));
                }
            }
        }
        return out;
    }

    /** One person's past retirements, in the order they ended. */
    static List<Retirement> of(Connection c, String sheet, long personId) throws SQLException {
        List<Retirement> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, retired_from, retired_to FROM person_retirement WHERE sheet_id = ?"
                        + " AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(retirement(rs));
                }
            }
        }
        return out;
    }

    /** Record a past retirement, from the date retired from to the day unretired. */
    static void add(Connection c, String sheet, long personId, LocalDate from, LocalDate to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_retirement (sheet_id, person_id, retired_from, retired_to) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(from));
            ps.setDate(4, Date.valueOf(to));
            ps.executeUpdate();
        }
    }

    /** The past retirement a date falls within; null: none. */
    static Retirement covering(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        for (Retirement r : of(c, sheet, personId)) {
            if (r.within(date)) {
                return r;
            }
        }
        return null;
    }

    private static Retirement retirement(ResultSet rs) throws SQLException {
        return new Retirement(rs.getDate(2).toLocalDate().toString(), rs.getDate(3).toLocalDate().toString());
    }
}
