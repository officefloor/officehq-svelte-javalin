package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A sheet as it stood at the end of a past date. When a sheet's today moves on from a date, every
 * row the sheet holds, and every row of its ancestor sheets (whose rates it falls back on), is
 * copied into a schema of its own, with the same tables and ids (see the
 * as_of_snapshot migration). Reading a copy runs the app's own figure code against it, with the
 * asked date standing in for the sheet's today, so every figure is as it stood then.
 */
public final class AsOf {

    /** Tables never copied: the migration history and the copies' own register. */
    private static final Set<String> SKIPPED = Set.of("FLYWAY_SCHEMA_HISTORY", "AS_OF_SNAPSHOT");

    private AsOf() {
    }

    /** What a reading of a copy needs: a connection whose tables are the copy's, today on the date. */
    @FunctionalInterface
    public interface Reading<T> {
        T read(Connection c) throws SQLException;
    }

    /**
     * Copies the sheet as the store holds it now as its state at the end of {@code day} (its today
     * now, which it is about to move on from), replacing an earlier copy from the same date. DDL
     * commits on its own, so this runs on a connection of its own, before the today change.
     */
    public static void take(String sheet, LocalDate day) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(true);
            String schema;
            try (Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery("SELECT NEXT VALUE FOR as_of_snapshot_seq")) {
                rs.next();
                schema = "ASOF_" + rs.getLong(1);
            }
            // The sheet's own rows, and its ancestor sheets' (whose rates it falls back on), as they stand now.
            List<String> keys = new ArrayList<>();
            keys.add(literal(sheet));
            for (String ancestor : RateController.rateSources(c, sheet)) {
                keys.add(literal(ancestor));
            }
            String key = String.join(", ", keys);
            try (Statement st = c.createStatement()) {
                st.execute("CREATE SCHEMA " + schema);
                for (String[] table : tables(c)) {
                    String name = table[0];
                    String where;
                    if (name.equals("SHEET")) {
                        where = "id IN (" + key + ")";
                    } else if (table[1] != null) {
                        where = "sheet_id IN (" + key + ")";
                    } else if (name.equals("PERIOD_PERSON_TOTAL") || name.equals("PERIOD_POOL_CUT")) {
                        where = "period_id IN (SELECT id FROM PUBLIC.period WHERE sheet_id IN (" + key + "))";
                    } else {
                        where = "1 = 0";
                    }
                    st.execute("CREATE TABLE " + schema + ".\"" + name + "\" AS SELECT * FROM PUBLIC.\""
                            + name + "\" WHERE " + where);
                }
            }
            List<String> replaced = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT schema_name FROM as_of_snapshot WHERE sheet_id = ? AND snapshot_day = ?")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(day));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        replaced.add(rs.getString(1));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO as_of_snapshot (sheet_id, snapshot_day, schema_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(day));
                ps.setString(3, schema);
                ps.executeUpdate();
            }
            for (String old : replaced) {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM as_of_snapshot WHERE schema_name = ?")) {
                    ps.setString(1, old);
                    ps.executeUpdate();
                }
                try (Statement st = c.createStatement()) {
                    st.execute("DROP SCHEMA IF EXISTS " + old + " CASCADE");
                }
            }
        }
    }

    /**
     * Reads the sheet as it stood at the end of {@code day} (a date before its today): the latest
     * copy taken from that date or before it, with {@code day} as the sheet's today. Null when no
     * copy is that old (the sheet held nothing then). Nothing read is written: the reading's
     * transaction is rolled back.
     */
    public static <T> T read(String sheet, LocalDate day, Reading<T> reading) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            String schema = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT schema_name FROM as_of_snapshot WHERE sheet_id = ? AND snapshot_day <= ? "
                            + "ORDER BY snapshot_day DESC, id DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(day));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        schema = rs.getString(1);
                    }
                }
            }
            if (schema == null) {
                return null;
            }
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.execute("SET SCHEMA " + schema);
            }
            try {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, java.sql.Date.valueOf(day));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                return reading.read(c);
            } finally {
                c.rollback();
                try (Statement st = c.createStatement()) {
                    st.execute("SET SCHEMA PUBLIC");
                }
                c.setAutoCommit(true);
            }
        }
    }

    /** A reading of a sheet, by the id its rows carry on the connection given. */
    @FunctionalInterface
    public interface SheetReading<T> {
        T read(Connection c, String sheetId) throws SQLException;
    }

    /**
     * Reads the sheet as it stood at the end of {@code day}, with {@code day} as its today: from the
     * store as it is now when its today is on or before that date (every change so far counts), from
     * the latest copy taken from that date or before it otherwise, and as an empty sheet when no copy
     * is that old. Nothing read is written.
     */
    public static <T> T view(String sheet, LocalDate day, SheetReading<T> reading) throws SQLException {
        LocalDate today;
        try (Connection c = Database.dataSource().getConnection()) {
            today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
        }
        if (today.isAfter(day)) {
            T copy = read(sheet, day, c -> reading.read(c, sheet));
            if (copy != null) {
                return copy;
            }
            // The sheet held nothing then: a fresh sheet, never written, stands in for it.
            return rolledBack(java.util.UUID.randomUUID().toString(), day, true, reading);
        }
        return rolledBack(sheet, day, false, reading);
    }

    /**
     * Runs the reading on the store as it is now, in a transaction that is rolled back, with the
     * sheet's today set to {@code day}; {@code fresh}: the sheet is first created, holding nothing.
     */
    private static <T> T rolledBack(String sheet, LocalDate day, boolean fresh, SheetReading<T> reading)
            throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(fresh
                        ? "INSERT INTO sheet (today, id, created_by) VALUES (?, ?, 'as-of')"
                        : "UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, java.sql.Date.valueOf(day));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                return reading.read(c, sheet);
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

    /** The app's tables: each one's name and, when it has one, its sheet_id column. */
    private static List<String[]> tables(Connection c) throws SQLException {
        List<String[]> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT t.TABLE_NAME, (SELECT MAX(col.COLUMN_NAME) FROM INFORMATION_SCHEMA.COLUMNS col "
                        + "WHERE col.TABLE_SCHEMA = t.TABLE_SCHEMA AND col.TABLE_NAME = t.TABLE_NAME "
                        + "AND UPPER(col.COLUMN_NAME) = 'SHEET_ID') "
                        + "FROM INFORMATION_SCHEMA.TABLES t WHERE t.TABLE_SCHEMA = 'PUBLIC' AND t.TABLE_TYPE = 'BASE TABLE'");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                if (!SKIPPED.contains(rs.getString(1).toUpperCase(Locale.ROOT))) {
                    out.add(new String[] {rs.getString(1), rs.getString(2)});
                }
            }
        }
        return out;
    }

    private static String literal(String text) {
        return "'" + text.replace("'", "''") + "'";
    }
}
