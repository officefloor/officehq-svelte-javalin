package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * A sheet's past: a copy of all its rows as they stood at the end of each today (see
 * {@code V41__sheet_snapshot.sql}), so that a figure can be worked out as of an earlier date by the
 * same code that works it out live, run on a connection whose schema is the copy. Call inside
 * {@code synchronized (Audit.class)}.
 */
final class SheetHistory {

    private SheetHistory() {
    }

    /** The sheet's tables, each with the condition (on the unaliased table) for the sheet's rows. */
    private static final String[][] TABLES = {
            {"sheet", "id = ?"},
            {"person", "sheet_id = ?"},
            {"person_grade", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_hold", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_patron", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_watch", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"claim", "sheet_id = ?"},
            {"claim_log", "sheet_id = ?"},
            {"claim_sequence", "sheet_id = ?"},
            {"rate", "sheet_id = ?"},
            {"statement", "sheet_id = ?"},
            {"period", "sheet_id = ?"},
            {"period_person_total", "period_id IN (SELECT id FROM PUBLIC.period WHERE sheet_id = ?)"},
            {"sheet_role", "sheet_id = ?"},
            {"sheet_setting", "sheet_id = ?"},
            {"sheet_setting_dated", "sheet_id = ?"},
            {"sheet_delegation", "sheet_id = ?"},
    };

    /**
     * Keeps the sheet as it stands now as its state at the end of asOf (the today it is leaving),
     * dropping the copies this one supersedes.
     */
    static void keep(Connection c, String sheet, LocalDate asOf) throws SQLException {
        List<String> superseded = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT schema_name FROM sheet_snapshot WHERE sheet_id = ? AND as_of >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    superseded.add(rs.getString(1));
                }
            }
        }
        try (Statement st = c.createStatement()) {
            for (String schema : superseded) {
                st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM sheet_snapshot WHERE sheet_id = ? AND as_of >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(asOf));
            ps.executeUpdate();
        }
        long id;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet_snapshot (sheet_id, as_of) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(asOf));
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                id = rs.getLong(1);
            }
        }
        String schema = "SNAP_" + id;
        String literal = "'" + sheet.replace("'", "''") + "'";
        try (Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA " + schema);
            for (String[] t : TABLES) {
                st.execute("CREATE TABLE " + schema + "." + t[0] + " AS SELECT * FROM PUBLIC." + t[0]
                        + " WHERE " + t[1].replace("?", literal));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet_snapshot SET schema_name = ? WHERE id = ?")) {
            ps.setString(1, schema);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }

    /**
     * The schema holding the sheet as it stood at the end of date (the latest-taken copy as of a date
     * on or before it), its today set to date; null when the sheet has no such copy.
     */
    static String asOf(Connection c, String sheet, LocalDate date) throws SQLException {
        String schema = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT schema_name FROM sheet_snapshot WHERE sheet_id = ? AND as_of <= ? "
                        + "AND schema_name IS NOT NULL ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    schema = rs.getString(1);
                }
            }
        }
        if (schema != null) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + schema + ".sheet SET today = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.executeUpdate();
            }
        }
        return schema;
    }
}
