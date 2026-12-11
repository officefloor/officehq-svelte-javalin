package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;

/**
 * A person's dated own terms. {@code person.terms} are their terms from the beginning of time (null
 * for none); each row of {@code person_terms} is their terms from its from-date until the next one
 * (null for none of their own then). The terms in force on a date are those with the latest
 * from-date on or before it, else the first. With none in force, the grade's or the sheet's apply.
 */
final class PersonTerms {

    private PersonTerms() {
    }

    /**
     * SQL for the person's own terms in force for the person aliased {@code p} on {@code dateExpr}
     * (an SQL expression, such as {@code ?}); null when they have none then.
     */
    static String onSql(String p, String dateExpr) {
        String latest = "FROM person_terms t WHERE t.person_id = " + p + ".id AND t.from_date <= " + dateExpr;
        return "CASE WHEN EXISTS (SELECT 1 " + latest + ") THEN (SELECT t.terms " + latest
                + " ORDER BY t.from_date DESC FETCH FIRST 1 ROW ONLY) ELSE " + p + ".terms END";
    }

    /** SQL for the person's own terms in force for the person aliased {@code p} on their sheet's today. */
    static String todaySql(String p) {
        return onSql(p, "(SELECT s.today FROM sheet s WHERE s.id = " + p + ".sheet_id)");
    }

    /** The person's own terms from the beginning of time; null for none. */
    static Integer first(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getObject(1, Integer.class) : null;
            }
        }
    }

    /** Whether the person has terms recorded from {@code from}, and they are {@code terms}. */
    static boolean recorded(Connection c, long personId, LocalDate from, Integer terms) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms FROM person_terms WHERE person_id = ? AND from_date = ?")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && java.util.Objects.equals(rs.getObject(1, Integer.class), terms);
            }
        }
    }

    /** Records the person's terms (null for none) from a date, replacing those recorded from that date. */
    static void record(Connection c, long personId, LocalDate from, Integer terms) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO person_terms (person_id, from_date, terms) KEY (person_id, from_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setObject(3, terms, java.sql.Types.INTEGER);
            ps.executeUpdate();
        }
    }
}
