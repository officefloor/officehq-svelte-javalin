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
 * A person's dated own terms. The person's terms column holds their terms from the beginning of
 * time (null: none); each record here holds the terms (null: none) in force from its from-date
 * until the next one. Recording terms for a from-date already recorded replaces them; the others
 * are kept. Where no own terms are in force, the grade's or the sheet's terms apply.
 */
public final class PersonTerms {

    private PersonTerms() {
    }

    /** Terms recorded from a date (null terms: none from that date). */
    record TermsFrom(LocalDate from, Integer terms) {
    }

    /** Every person's dated terms on the sheet, by person id, earliest first. */
    static Map<Long, List<TermsFrom>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<TermsFrom>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, terms FROM person_terms WHERE sheet_id = ? ORDER BY person_id, from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new TermsFrom(rs.getDate(2).toLocalDate(), rs.getObject(3, Integer.class)));
                }
            }
        }
        return out;
    }

    /** One person's dated terms, earliest first. */
    static List<TermsFrom> of(Connection c, String sheet, long personId) throws SQLException {
        List<TermsFrom> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, terms FROM person_terms WHERE sheet_id = ? AND person_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new TermsFrom(rs.getDate(1).toLocalDate(), rs.getObject(2, Integer.class)));
                }
            }
        }
        return out;
    }

    /**
     * The own terms in force on a date: those of the latest from-date on or before it, else the
     * terms from the beginning of time ({@code base}); null when none.
     */
    static Integer on(Integer base, List<TermsFrom> dated, LocalDate date) {
        Integer found = base;
        for (TermsFrom t : dated) {
            if (!t.from().isAfter(date)) {
                found = t.terms();
            }
        }
        return found;
    }

    /** Record the person's terms (null: none) from a date, replacing those recorded for it. */
    static void record(Connection c, String sheet, long personId, Integer terms, LocalDate from) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_terms WHERE person_id = ? AND from_date = ?")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_terms (sheet_id, person_id, from_date, terms) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(from));
            ps.setObject(4, terms);
            ps.executeUpdate();
        }
    }
}
