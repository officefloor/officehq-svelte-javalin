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
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * A person's dated grades. The first grade a person was given ({@code person.grade}) applies from
 * the beginning of time; each row of {@code person_grade} is a grade in force from its from-date
 * until the next one. The grade in force on a date is the one with the latest from-date on or
 * before it, else the first grade.
 */
final class Grades {

    private Grades() {
    }

    /** A grade from a from-date, as the screen gets it; {@code from} is null for the first grade. */
    public record GradeFrom(String from, String grade) {
    }

    /**
     * SQL for the grade in force for the person aliased {@code p} on {@code dateExpr} (an SQL
     * expression, such as {@code ?}).
     */
    static String onSql(String p, String dateExpr) {
        return "COALESCE((SELECT g.grade FROM person_grade g WHERE g.person_id = " + p + ".id AND g.from_date <= "
                + dateExpr + " ORDER BY g.from_date DESC FETCH FIRST 1 ROW ONLY), " + p + ".grade)";
    }

    /** SQL for the grade in force for the person aliased {@code p} on their sheet's today. */
    static String todaySql(String p) {
        return onSql(p, "(SELECT s.today FROM sheet s WHERE s.id = " + p + ".sheet_id)");
    }

    /** Every dated grade of the people on the sheet, by person, by from-date. */
    static Map<Long, NavigableMap<LocalDate, String>> dated(Connection c, String sheet) throws SQLException {
        Map<Long, NavigableMap<LocalDate, String>> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.person_id, g.from_date, g.grade FROM person_grade g JOIN person p ON p.id = g.person_id "
                        + "WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.computeIfAbsent(rs.getLong(1), k -> new TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getString(3));
                }
            }
        }
        return by;
    }

    /** The grade in force on {@code date}, given the first grade and the dated ones (may be null). */
    static String on(String first, NavigableMap<LocalDate, String> dated, LocalDate date) {
        if (dated == null) {
            return first;
        }
        Map.Entry<LocalDate, String> e = dated.floorEntry(date);
        return e == null ? first : e.getValue();
    }

    /** The person's grades as the screen gets them: the first grade, then the dated ones in order. */
    static List<GradeFrom> history(String first, NavigableMap<LocalDate, String> dated) {
        List<GradeFrom> list = new ArrayList<>();
        list.add(new GradeFrom(null, first));
        if (dated != null) {
            dated.forEach((from, grade) -> list.add(new GradeFrom(from.toString(), grade)));
        }
        return list;
    }

    /** The person's grades as the screen gets them. */
    static List<GradeFrom> history(Connection c, long personId, String first) throws SQLException {
        NavigableMap<LocalDate, String> dated = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, grade FROM person_grade WHERE person_id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dated.put(rs.getDate(1).toLocalDate(), rs.getString(2));
                }
            }
        }
        return history(first, dated);
    }

    /** Records the person's grade from a date, replacing the one recorded from that date. */
    static void record(Connection c, long personId, LocalDate from, String grade) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO person_grade (person_id, from_date, grade) KEY (person_id, from_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setString(3, grade);
            ps.executeUpdate();
        }
    }

    /** The grades every sheet has. */
    static final List<String> BUILT_IN = List.of("A", "B", "C");

    /** Whether the text has the form of a grade: one to three capital letters. */
    static boolean isCode(String grade) {
        return grade != null && grade.matches("[A-Z]{1,3}");
    }

    /** The sheet's grades, in order: A, B and C, then each grade added to it, in the order added. */
    static List<String> all(Connection c, String sheet) throws SQLException {
        List<String> list = new ArrayList<>(BUILT_IN);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade FROM grade_added WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(rs.getString(1));
                }
            }
        }
        return list;
    }

    /** Whether the grade is one of the sheet's grades. */
    static boolean exists(Connection c, String sheet, String grade) throws SQLException {
        if (grade == null) {
            return false;
        }
        if (BUILT_IN.contains(grade)) {
            return true;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM grade_added WHERE sheet_id = ? AND grade = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Refuses a grade that is not one of the sheet's grades (a 400). */
    static void refuseUnknown(Connection c, String sheet, String grade) throws SQLException {
        if (!exists(c, sheet, grade)) {
            throw new io.javalin.http.BadRequestResponse("The grade " + grade + " is not a grade of the sheet");
        }
    }

    /** The sheet's retired grades. */
    static java.util.Set<String> retired(Connection c, String sheet) throws SQLException {
        java.util.Set<String> set = new java.util.TreeSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM grade_retired WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    set.add(rs.getString(1));
                }
            }
        }
        return set;
    }

    /** Whether the grade is retired on the sheet. */
    static boolean isRetired(Connection c, String sheet, String grade) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM grade_retired WHERE sheet_id = ? AND grade = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Refuses a choice of a retired grade (a 409, so the caller's transaction must be rolled back). */
    static void refuseRetired(Connection c, String sheet, String grade) throws SQLException {
        if (grade != null) {
            refuseUnknown(c, sheet, grade);
        }
        if (grade != null && isRetired(c, sheet, grade)) {
            throw new io.javalin.http.ConflictResponse("The grade " + grade + " is retired");
        }
    }
}
