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
 * A person's dated grades: the first grade they were given ({@code person.grade}) applies from the
 * beginning of time; each grade recorded later applies from its from-date. On a date, the grade in
 * force is the one whose from-date is the latest on or before it.
 */
record Grades(String first, List<Dated> dated) {

    /** A grade recorded from a date. */
    record Dated(LocalDate from, String grade) {
    }

    /** A grade as the screen gets it: {@code from} is null for the first grade (from the beginning of time). */
    record Shown(String grade, String from) {
    }

    /** The grade in force on {@code date}. */
    String on(LocalDate date) {
        String grade = first;
        if (date == null) {
            return grade;
        }
        for (Dated d : dated) {
            if (!d.from().isAfter(date)) {
                grade = d.grade();
            }
        }
        return grade;
    }

    List<Shown> shown() {
        List<Shown> list = new ArrayList<>();
        list.add(new Shown(first, null));
        for (Dated d : dated) {
            list.add(new Shown(d.grade(), d.from().toString()));
        }
        return list;
    }

    /** The person's grades; null when there is no such person on the sheet. */
    static Grades of(Connection c, long personId, String sheet) throws SQLException {
        String first;
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                first = rs.getString(1);
            }
        }
        List<Dated> dated = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, grade FROM person_grade WHERE person_id = ? ORDER BY from_date")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dated.add(new Dated(rs.getDate(1).toLocalDate(), rs.getString(2)));
                }
            }
        }
        return new Grades(first, dated);
    }

    /** Every person's grades on the sheet, by person id. */
    static Map<Long, Grades> ofSheet(Connection c, String sheet) throws SQLException {
        Map<Long, Grades> all = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, grade FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    all.put(rs.getLong(1), new Grades(rs.getString(2), new ArrayList<>()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.person_id, g.from_date, g.grade FROM person_grade g JOIN person p ON p.id = g.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY g.person_id, g.from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Grades g = all.get(rs.getLong(1));
                    if (g != null) {
                        g.dated().add(new Dated(rs.getDate(2).toLocalDate(), rs.getString(3)));
                    }
                }
            }
        }
        return all;
    }

    /** Record {@code grade} for the person from {@code from}, replacing a grade already recorded from that date. */
    static void record(Connection c, long personId, LocalDate from, String grade) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO person_grade (person_id, from_date, grade) KEY (person_id, from_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setString(3, grade);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO grade_log (person_id, from_date, grade, made_on) VALUES (?, ?, ?,"
                        + " (SELECT s.today FROM person p JOIN sheet s ON s.id = p.sheet_id WHERE p.id = ?))")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setString(3, grade);
            ps.setLong(4, personId);
            ps.executeUpdate();
        }
    }

    /**
     * Every grade record of the person on {@code from} becomes {@code into}: their first grade, and each dated
     * grade (re-recorded, so the change is logged as made on the sheet's today).
     */
    static void regrade(Connection c, long personId, String sheet, String from, String into) throws SQLException {
        Grades g = of(c, personId, sheet);
        if (g == null) {
            return;
        }
        if (from.equals(g.first())) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE person SET grade = ? WHERE id = ?")) {
                ps.setString(1, into);
                ps.setLong(2, personId);
                ps.executeUpdate();
            }
        }
        for (Dated d : g.dated()) {
            if (from.equals(d.grade())) {
                record(c, personId, d.from(), into);
            }
        }
    }
}
