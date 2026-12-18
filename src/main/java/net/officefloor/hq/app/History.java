package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;

/**
 * Records each change that moves a figure with the sheet's today when it was made (its made_on), so the
 * sheet can be read back as it stood at the end of an earlier date ({@link AsOf}). Each recorder is called
 * within the change's own transaction, after the change is written.
 */
final class History {

    private History() {
    }

    private static Date madeOn(Connection c, String sheet) throws SQLException {
        return Date.valueOf(SheetController.today(c, sheet));
    }

    /** The claim as it stands now. */
    static void claim(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_history (claim_id, sheet_id, person_id, amount, claim_date, due_by, status, settled_due, "
                        + "stated, stated_due, stated_na, deferred_until, waived, made_on) SELECT id, sheet_id, person_id, amount, "
                        + "claim_date, due_by, status, settled_due, stated, stated_due, stated_na, deferred_until, waived, ? "
                        + "FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setDate(1, madeOn(c, sheet));
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
    }

    /** Every claim of the person as it stands now. */
    static void claimsOf(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_history (claim_id, sheet_id, person_id, amount, claim_date, due_by, status, settled_due, "
                        + "stated, stated_due, stated_na, deferred_until, waived, made_on) SELECT id, sheet_id, person_id, amount, "
                        + "claim_date, due_by, status, settled_due, stated, stated_due, stated_na, deferred_until, waived, ? "
                        + "FROM claim WHERE person_id = ? AND sheet_id = ? ORDER BY id")) {
            ps.setDate(1, madeOn(c, sheet));
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
    }

    /** A rate set for a grade from a date (null: from the start). */
    static void rate(Connection c, String sheet, String grade, Date from, java.math.BigDecimal pct, Date to, Long after)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate_history (sheet_id, grade, from_date, pct, to_date, made_on, forward_seq) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setObject(7, after);
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, from);
            ps.setBigDecimal(4, pct);
            ps.setDate(5, to);
            ps.setDate(6, madeOn(c, sheet));
            ps.executeUpdate();
        }
    }

    /** The newest version of a grade's rate from a date (null: from the start) withdrawn ({@code pct} the one withdrawn). */
    static void rateWithdrawn(Connection c, String sheet, String grade, Date from, java.math.BigDecimal pct) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate_history (sheet_id, grade, from_date, pct, made_on, withdrawn) VALUES (?, ?, ?, ?, ?, TRUE)")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, from);
            ps.setBigDecimal(4, pct);
            ps.setDate(5, madeOn(c, sheet));
            ps.executeUpdate();
        }
    }

    /** A dated setting's value from a date (value null for blank); the policy date under key policy-date. */
    static void setting(Connection c, String sheet, String key, LocalDate from, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO setting_history (sheet_id, setting_key, from_date, setting, made_on) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, Date.valueOf(from));
            ps.setString(4, value);
            ps.setDate(5, madeOn(c, sheet));
            ps.executeUpdate();
        }
    }

    /** A grade recorded for a person from a date (null: from the start). */
    static void grade(Connection c, String sheet, long personId, Date from, String grade) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade_history (person_id, from_date, grade, made_on) VALUES (?, ?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, from);
            ps.setString(3, grade);
            ps.setDate(4, madeOn(c, sheet));
            ps.executeUpdate();
        }
    }

    /** A retirement date given to a person. */
    static void retire(Connection c, String sheet, long personId, LocalDate from) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_retire_history (person_id, retired_from, made_on) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, from == null ? null : Date.valueOf(from));
            ps.setDate(3, madeOn(c, sheet));
            ps.executeUpdate();
        }
    }
}
