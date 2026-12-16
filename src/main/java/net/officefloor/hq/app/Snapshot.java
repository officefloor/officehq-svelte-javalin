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
 * A sheet as it stood at the end of one of its todays: when the sheet's today moves to another date,
 * every row of the sheet is copied into a schema of its own ({@code SNAP_<id>}) with the same tables
 * as the app's, recorded in {@code sheet_snapshot} with the today it was taken at the end of. A
 * figure as of a date is then worked out by the app's own code on a connection whose schema is the
 * snapshot's ({@link #open}): it holds every change made while the sheet's today was on or before
 * that date, and none made later.
 */
final class Snapshot {

    private static final String SCHEMA = "PUBLIC";

    private Snapshot() {
    }

    /** Copies the sheet's rows as they are now, as the state at the end of its today {@code today}. */
    static void take(String sheet, LocalDate today) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_snapshot (sheet_id, today) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(today));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            String schema = "SNAP_" + id;
            String literal = "'" + sheet.replace("'", "''") + "'";
            try (Statement st = c.createStatement()) {
                st.execute("CREATE SCHEMA " + schema);
                for (String[] t : tables(c)) {
                    String name = t[0];
                    String filter = switch (t[1]) {
                        case "SHEET_ID" -> "sheet_id = " + literal;
                        case "SHEET" -> "id = " + literal;
                        case "PERSON_ID" -> "person_id IN (SELECT id FROM " + SCHEMA + ".person WHERE sheet_id = " + literal + ")";
                        case "PERIOD_ID" -> "period_id IN (SELECT id FROM " + SCHEMA + ".period WHERE sheet_id = " + literal + ")";
                        default -> "FALSE";
                    };
                    st.execute("CREATE TABLE " + schema + "." + name + " AS SELECT * FROM " + SCHEMA + "." + name
                            + " WHERE " + filter);
                }
            }
        }
    }

    /** The app's tables, each with how its rows belong to a sheet. */
    private static List<String[]> tables(Connection c) throws SQLException {
        List<String[]> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT t.TABLE_NAME,"
                        + " (SELECT LISTAGG(k.COLUMN_NAME, ',') FROM INFORMATION_SCHEMA.COLUMNS k"
                        + "   WHERE k.TABLE_SCHEMA = t.TABLE_SCHEMA AND k.TABLE_NAME = t.TABLE_NAME)"
                        + " FROM INFORMATION_SCHEMA.TABLES t WHERE t.TABLE_SCHEMA = ? AND t.TABLE_TYPE = 'BASE TABLE'")) {
            ps.setString(1, SCHEMA);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (name.equalsIgnoreCase("flyway_schema_history") || name.equalsIgnoreCase("sheet_snapshot")) {
                        continue;
                    }
                    List<String> cols = List.of(rs.getString(2).split(","));
                    String how = name.equalsIgnoreCase("sheet") ? "SHEET"
                            : cols.contains("SHEET_ID") ? "SHEET_ID"
                            : cols.contains("PERSON_ID") ? "PERSON_ID"
                            : cols.contains("PERIOD_ID") ? "PERIOD_ID" : "NONE";
                    out.add(new String[] {name, how});
                }
            }
        }
        return out;
    }

    /**
     * The schema of the sheet as it stood at the end of {@code date}: the last snapshot taken at the
     * end of a today on or before it; null when there is none.
     */
    static String asOf(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM sheet_snapshot WHERE sheet_id = ? AND today <= ? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? "SNAP_" + rs.getLong(1) : null;
            }
        }
    }

    /**
     * A connection reading the snapshot's schema, with the date standing in for the sheet's today.
     * Nothing done on it is kept: closing it rolls it back and puts the schema back.
     */
    static Connection open(String schema, String sheet, LocalDate today) throws SQLException {
        Connection c = Database.dataSource().getConnection();
        try {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.execute("SET SCHEMA " + schema);
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
        } catch (SQLException | RuntimeException e) {
            close(c);
            throw e;
        }
        return c;
    }

    /** Gives back a connection from {@link #open}, dropping what was done on it. */
    static void close(Connection c) throws SQLException {
        try {
            c.rollback();
            try (Statement st = c.createStatement()) {
                st.execute("SET SCHEMA " + SCHEMA);
            }
            c.setAutoCommit(true);
        } finally {
            c.close();
        }
    }
}
