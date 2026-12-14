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
 * A person's dated grades: each in force from its from-date (null: from the beginning of time, the
 * first grade the person was given) until the next one. Recording a grade for a from-date already
 * recorded replaces it; the others are kept.
 */
public final class PersonGrades {

    private PersonGrades() {
    }

    /** A grade as the screen shows it, with its from-date as YYYY-MM-DD (null: from the start). */
    public record GradeFrom(String grade, String from) {
    }

    /** Every person's grades on the sheet, by person id, earliest first (the null from-date first). */
    static Map<Long, List<GradeFrom>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<GradeFrom>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, grade, from_date FROM person_grade WHERE sheet_id = ?"
                        + " ORDER BY person_id, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new GradeFrom(rs.getString(2), from == null ? null : from.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** One person's grades, earliest first. */
    static List<GradeFrom> of(Connection c, String sheet, long personId) throws SQLException {
        List<GradeFrom> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, from_date FROM person_grade WHERE sheet_id = ? AND person_id = ?"
                        + " ORDER BY from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(2);
                    out.add(new GradeFrom(rs.getString(1), from == null ? null : from.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** The grade in force on a date: the one with the latest from-date on or before it, or null. */
    static String on(List<GradeFrom> grades, LocalDate date) {
        String found = null;
        for (GradeFrom g : grades) {
            if (g.from() == null || !LocalDate.parse(g.from()).isAfter(date)) {
                found = g.grade();
            }
        }
        return found;
    }

    /** Record the person's grade from a date (null: from the beginning of time), replacing one recorded for it. */
    static void record(Connection c, String sheet, long personId, String grade, LocalDate from) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_grade WHERE person_id = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setLong(1, personId);
            ps.setDate(2, from == null ? null : Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (sheet_id, person_id, grade, from_date) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, grade);
            ps.setDate(4, from == null ? null : Date.valueOf(from));
            ps.executeUpdate();
        }
        History.grade(c, sheet, personId, grade, from);
    }

    /** Re-record every grade of the person on one grade as another, keeping each from-date. */
    static void regrade(Connection c, String sheet, long personId, String from, String into) throws SQLException {
        for (GradeFrom g : of(c, sheet, personId)) {
            if (from.equals(g.grade())) {
                record(c, sheet, personId, into, g.from() == null ? null : LocalDate.parse(g.from()));
            }
        }
    }
}
