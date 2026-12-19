package net.officefloor.hq.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;

/**
 * The sheet's history, and the sheet as it stood at the end of a past date.
 *
 * Every change to a row of a sheet's tables is written to {@code row_history} by this trigger, with
 * the sheet's today when it was made. {@link #asOf} replays, in the order they were made, the changes
 * made while the sheet's today was on or before a date (a skipped update leaves its columns as they
 * were; the sheet's own row takes every change but its pot, which is as set by then) into the {@code ASOF} schema, a column-for-column
 * copy of the app's tables with no constraints, sets the sheet's today there to that date, and points
 * the connection at it: the app's ordinary queries then read the sheet as it stood then. The work is
 * rolled back when the view is closed, so nothing is ever kept in {@code ASOF}.
 */
public final class History implements org.h2.api.Trigger {

    /** The schema the sheet is replayed into. */
    static final String SCHEMA = "ASOF";

    private static final String SHEET = "SHEET";

    /** The sheet's pot column: replayed as it stood by the date, unlike the rest of the sheet's row. */
    private static final String POT = "POT";

    /** Each tracked table's columns, in order. */
    private static final Map<String, List<String>> COLUMNS = new ConcurrentHashMap<>();

    /** Each tracked table's key columns: its primary key, or all its columns when it has none. */
    private static final Map<String, List<String>> KEYS = new ConcurrentHashMap<>();

    /** Tracked tables, in the order they were created. */
    private static final List<String> TABLES = new ArrayList<>();

    private String table;

    /**
     * Installs the history trigger on every table of the app holding a sheet's rows, and creates the
     * {@code ASOF} copy of each. Run once at start, after the migrations.
     */
    static void install(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES "
                    + "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            tables.remove("ROW_HISTORY");
            tables.remove("flyway_schema_history");
            st.execute("CREATE SCHEMA IF NOT EXISTS " + SCHEMA);
            for (String t : tables) {
                List<String> cols = new ArrayList<>();
                try (ResultSet rs = c.getMetaData().getColumns(null, "PUBLIC", t, null)) {
                    while (rs.next()) {
                        cols.add(rs.getString("COLUMN_NAME"));
                    }
                }
                if (!t.equals(SHEET) && !cols.contains("SHEET_ID") && !cols.contains("PERIOD_ID")) {
                    continue; // not a sheet's rows
                }
                List<String> keys = new ArrayList<>();
                try (ResultSet rs = c.getMetaData().getPrimaryKeys(null, "PUBLIC", t)) {
                    Map<Integer, String> bySeq = new java.util.TreeMap<>();
                    while (rs.next()) {
                        bySeq.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME"));
                    }
                    keys.addAll(bySeq.values());
                }
                COLUMNS.put(t, List.copyOf(cols));
                KEYS.put(t, keys.isEmpty() ? List.copyOf(cols) : List.copyOf(keys));
                TABLES.add(t);
                st.execute("CREATE TABLE IF NOT EXISTS " + SCHEMA + ".\"" + t + "\" AS SELECT * FROM PUBLIC.\"" + t
                        + "\" WITH NO DATA");
                st.execute("CREATE TRIGGER IF NOT EXISTS PUBLIC.\"HISTORY_" + t + "\" AFTER INSERT, UPDATE, DELETE ON PUBLIC.\""
                        + t + "\" FOR EACH ROW CALL '" + History.class.getName() + "'");
            }
        }
    }

    @Override
    public void init(Connection conn, String schemaName, String triggerName, String tableName, boolean before,
            int type) {
        this.table = tableName;
    }

    @Override
    public void fire(Connection conn, Object[] oldRow, Object[] newRow) throws SQLException {
        List<String> cols = COLUMNS.get(table);
        if (cols == null) {
            return;
        }
        Object[] row = newRow != null ? newRow : oldRow;
        String sheet;
        LocalDate madeOn;
        if (table.equals(SHEET)) {
            Object[] at = oldRow != null ? oldRow : newRow;
            sheet = (String) at[cols.indexOf("ID")];
            madeOn = date(at[cols.indexOf("TODAY")]);
        } else {
            int s = cols.indexOf("SHEET_ID");
            if (s >= 0) {
                sheet = (String) row[s];
            } else {
                sheet = periodSheet(conn, row[cols.indexOf("PERIOD_ID")]);
                if (sheet == null) {
                    return;
                }
            }
            madeOn = today(conn, sheet);
        }
        char op = oldRow == null ? 'I' : newRow == null ? 'D' : 'U';
        LinkedHashMap<String, Object> data = null;
        if (op == 'I') {
            data = new LinkedHashMap<>();
            for (int i = 0; i < cols.size(); i++) {
                data.put(cols.get(i), newRow[i]);
            }
        } else if (op == 'U') {
            data = new LinkedHashMap<>();
            for (int i = 0; i < cols.size(); i++) {
                if (!Objects.equals(oldRow[i], newRow[i])) {
                    data.put(cols.get(i), newRow[i]);
                }
            }
            if (data.isEmpty()) {
                return;
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO PUBLIC.row_history "
                + "(sheet_id, table_name, op, made_on, row_key, row_data) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, table);
            ps.setString(3, String.valueOf(op));
            ps.setDate(4, Date.valueOf(madeOn));
            ps.setBytes(5, bytes(key(table, cols, op == 'I' ? newRow : oldRow)));
            ps.setBytes(6, data == null ? null : bytes(data));
            ps.executeUpdate();
        }
    }

    private static ArrayList<Object> key(String table, List<String> cols, Object[] row) {
        ArrayList<Object> key = new ArrayList<>();
        for (String k : KEYS.get(table)) {
            key.add(row[cols.indexOf(k)]);
        }
        return key;
    }

    private static ArrayList<Object> key(String table, Map<String, Object> row) {
        ArrayList<Object> key = new ArrayList<>();
        for (String k : KEYS.get(table)) {
            key.add(row.get(k));
        }
        return key;
    }

    private static String periodSheet(Connection conn, Object periodId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT sheet_id FROM PUBLIC.period WHERE id = ?")) {
            ps.setObject(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static LocalDate today(Connection conn, String sheet) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT today FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : LocalDate.now();
            }
        }
    }

    private static LocalDate date(Object v) {
        if (v instanceof LocalDate d) {
            return d;
        }
        return ((java.sql.Date) v).toLocalDate();
    }

    private static byte[] bytes(Serializable o) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(out)) {
            oos.writeObject(o);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static <T> T object(byte[] b) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(b))) {
            return (T) in.readObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A connection that sees the sheet as it stood at the end of a date: every change made while the
     * sheet's today was on or before it, and that date as the sheet's today. Read only; close it when done.
     */
    static AsOf asOf(String sheet, LocalDate date) throws SQLException {
        Connection c = Database.dataSource().getConnection();
        try {
            c.setAutoCommit(false);
            Map<String, LinkedHashMap<List<Object>, Map<String, Object>>> rows = new HashMap<>();
            // The sheet's pot as it stood then: its value in the last change to it made by then.
            Object pot = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT table_name, op, made_on, row_key, row_data "
                    + "FROM PUBLIC.row_history WHERE sheet_id = ? ORDER BY id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String table = rs.getString(1);
                        if (!KEYS.containsKey(table)) {
                            continue;
                        }
                        if (!table.equals(SHEET) && rs.getDate(3).toLocalDate().isAfter(date)) {
                            continue; // made later: it does not count
                        }
                        LinkedHashMap<List<Object>, Map<String, Object>> t = rows.computeIfAbsent(table,
                                k -> new LinkedHashMap<>());
                        List<Object> key = object(rs.getBytes(4));
                        if (table.equals(SHEET) && !rs.getDate(3).toLocalDate().isAfter(date)
                                && !rs.getString(2).equals("D")) {
                            Map<String, Object> changed = object(rs.getBytes(5));
                            if (changed.containsKey(POT)) {
                                pot = changed.get(POT);
                            }
                        }
                        switch (rs.getString(2)) {
                            case "I" -> t.put(key, new HashMap<>(History.<Map<String, Object>>object(rs.getBytes(5))));
                            case "U" -> {
                                Map<String, Object> row = t.remove(key);
                                if (row != null) { // an update of a row made later is skipped with it
                                    row.putAll(History.<Map<String, Object>>object(rs.getBytes(5)));
                                    t.put(key(table, row), row);
                                }
                            }
                            default -> t.remove(key);
                        }
                    }
                }
            }
            for (String table : TABLES) {
                LinkedHashMap<List<Object>, Map<String, Object>> t = rows.get(table);
                if (t == null || t.isEmpty()) {
                    continue;
                }
                List<String> cols = COLUMNS.get(table);
                String sql = "INSERT INTO " + SCHEMA + ".\"" + table + "\" (\"" + String.join("\", \"", cols)
                        + "\") VALUES (" + String.join(", ", java.util.Collections.nCopies(cols.size(), "?")) + ")";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    for (Map<String, Object> row : t.values()) {
                        for (int i = 0; i < cols.size(); i++) {
                            ps.setObject(i + 1, row.get(cols.get(i)));
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + SCHEMA + ".sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            // The sheet's row takes every change, but its pot is the one set by then.
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + SCHEMA + ".sheet SET pot = ? WHERE id = ?")) {
                ps.setObject(1, pot);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            // The sheet's row takes every change, but its last settle batch is the last one made by
            // then: the latest batch of a claim as it stood then (0 when none).
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + SCHEMA + ".sheet SET settle_batch = "
                    + "COALESCE((SELECT MAX(settle_batch) FROM " + SCHEMA + ".claim WHERE sheet_id = ?), 0) WHERE id = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            // The sheets whose rates its grades fall back on (its parents, then the sheet it was cloned
            // from and so on; see SettingsController.rateChain): each one's row as it stands now, and its
            // rates as they stood at the end of the date (replayed as the sheet's own rows are), so the
            // view reads their rates too.
            // The walk reads the view's own sheet rows, so the sheet's parent is the one it had then.
            List<String> chain = new ArrayList<>();
            String start = sheet;
            while (start != null && !chain.contains(start)) {
                chain.add(start);
                String at = start;
                for (int level = 0; level < SettingsController.PARENT_LEVELS; level++) {
                    String parent = column(c, at, "parent_id");
                    if (parent == null || parent.equals(start) || chain.contains(parent)) {
                        break;
                    }
                    chain.add(parent);
                    copySheet(c, parent, date);
                    at = parent;
                }
                start = column(c, start, "cloned_from");
                if (start != null && !chain.contains(start)) {
                    copySheet(c, start, date);
                }
            }
            try (Statement st = c.createStatement()) {
                st.execute("SET SCHEMA " + SCHEMA);
            }
            return new AsOf(c);
        } catch (RuntimeException | SQLException e) {
            close(c);
            throw e;
        }
    }

    /**
     * A connection that sees the sheet as it stands now (every row it holds, and the rates of the
     * sheets its grades fall back on, as they stand now) but with a date as the sheet's today: the
     * app's ordinary queries then read the sheet's current records as if its today were that date.
     * Read only; the copy is rolled back when it is closed, so nothing is ever kept in {@code ASOF}.
     */
    static AsOf preview(String sheet, LocalDate date) throws SQLException {
        Connection c = Database.dataSource().getConnection();
        try {
            c.setAutoCommit(false);
            for (String table : TABLES) {
                List<String> cols = COLUMNS.get(table);
                String where = table.equals(SHEET) ? "id = ?"
                        : cols.contains("SHEET_ID") ? "sheet_id = ?"
                        : "period_id IN (SELECT id FROM PUBLIC.period WHERE sheet_id = ?)";
                copyRows(c, table, where, sheet);
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + SCHEMA + ".sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            // The sheets whose rates its grades fall back on (see SettingsController.rateChain): each
            // one's row and its rates as they stand now.
            List<String> chain = new ArrayList<>();
            String start = sheet;
            while (start != null && !chain.contains(start)) {
                chain.add(start);
                String at = start;
                for (int level = 0; level < SettingsController.PARENT_LEVELS; level++) {
                    String parent = column(c, at, "parent_id");
                    if (parent == null || parent.equals(start) || chain.contains(parent)) {
                        break;
                    }
                    chain.add(parent);
                    copySheetNow(c, parent);
                    at = parent;
                }
                start = column(c, start, "cloned_from");
                if (start != null && !chain.contains(start)) {
                    copySheetNow(c, start);
                }
            }
            try (Statement st = c.createStatement()) {
                st.execute("SET SCHEMA " + SCHEMA);
            }
            return new AsOf(c);
        } catch (RuntimeException | SQLException e) {
            close(c);
            throw e;
        }
    }

    /** Copies the rows of a table matching a condition on the sheet, as they stand now, into the view. */
    private static void copyRows(Connection c, String table, String where, String sheet) throws SQLException {
        List<String> cols = COLUMNS.get(table);
        String list = "\"" + String.join("\", \"", cols) + "\"";
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + SCHEMA + ".\"" + table + "\" (" + list
                + ") SELECT " + list + " FROM PUBLIC.\"" + table + "\" WHERE " + where)) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }

    /** Copies another sheet's row and its rates, as they stand now, into the view. */
    private static void copySheetNow(Connection c, String other) throws SQLException {
        copyRows(c, SHEET, "id = ?", other);
        if (KEYS.containsKey("RATE")) {
            copyRows(c, "RATE", "sheet_id = ?", other);
        }
    }

    /** Replays into {@code ASOF} the sheet's rates as they stood at the end of the date. */
    /** A column of a sheet's row in the view; null when the sheet is not there. */
    private static String column(Connection c, String sheet, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + column + " FROM " + SCHEMA + ".sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Copies another sheet's row as it stands now into the view, with its rates as at the end of the date. */
    private static void copySheet(Connection c, String other, LocalDate date) throws SQLException {
        try (Statement st = c.createStatement()) {
            String id = "'" + other.replace("'", "''") + "'";
            st.execute("INSERT INTO " + SCHEMA + ".sheet SELECT * FROM PUBLIC.sheet WHERE id = " + id);
        }
        replayRates(c, other, date);
    }

    private static void replayRates(Connection c, String sheet, LocalDate date) throws SQLException {
        String table = "RATE";
        if (!KEYS.containsKey(table)) {
            return;
        }
        LinkedHashMap<List<Object>, Map<String, Object>> t = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT op, made_on, row_key, row_data "
                + "FROM PUBLIC.row_history WHERE sheet_id = ? AND table_name = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getDate(2).toLocalDate().isAfter(date)) {
                        continue;
                    }
                    List<Object> key = object(rs.getBytes(3));
                    switch (rs.getString(1)) {
                        case "I" -> t.put(key, new HashMap<>(History.<Map<String, Object>>object(rs.getBytes(4))));
                        case "U" -> {
                            Map<String, Object> row = t.remove(key);
                            if (row != null) {
                                row.putAll(History.<Map<String, Object>>object(rs.getBytes(4)));
                                t.put(key(table, row), row);
                            }
                        }
                        default -> t.remove(key);
                    }
                }
            }
        }
        if (t.isEmpty()) {
            return;
        }
        List<String> cols = COLUMNS.get(table);
        String sql = "INSERT INTO " + SCHEMA + ".\"" + table + "\" (\"" + String.join("\", \"", cols)
                + "\") VALUES (" + String.join(", ", java.util.Collections.nCopies(cols.size(), "?")) + ")";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (Map<String, Object> row : t.values()) {
                for (int i = 0; i < cols.size(); i++) {
                    ps.setObject(i + 1, row.get(cols.get(i)));
                }
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void close(Connection c) throws SQLException {
        try {
            c.rollback();
            try (Statement st = c.createStatement()) {
                st.execute("SET SCHEMA PUBLIC");
            }
            c.setAutoCommit(true);
        } finally {
            c.close();
        }
    }

    /**
     * The sheet as it stood at the end of a date, as a plain connection to read through: closing it
     * forgets the view (see {@link #asOf}).
     */
    static Connection view(String sheet, LocalDate date) throws SQLException {
        return proxy(asOf(sheet, date));
    }

    /** The sheet as it stands now with a date as its today (see {@link #preview}), as a plain connection to read through. */
    static Connection previewView(String sheet, LocalDate date) throws SQLException {
        return proxy(preview(sheet, date));
    }

    private static Connection proxy(AsOf then) {
        Connection c = then.connection();
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "close" -> {
                            then.close();
                            return null;
                        }
                        // The view is never kept: a read's own transaction handling is ignored.
                        case "commit", "rollback", "setAutoCommit", "releaseSavepoint" -> {
                            return null;
                        }
                        default -> {
                            try {
                                return method.invoke(c, args);
                            } catch (java.lang.reflect.InvocationTargetException e) {
                                throw e.getCause();
                            }
                        }
                    }
                });
    }

    /** The sheet as it stood at the end of a date, through {@link #connection()}; closing it forgets it. */
    static final class AsOf implements AutoCloseable {
        private final Connection connection;

        private AsOf(Connection connection) {
            this.connection = connection;
        }

        Connection connection() {
            return connection;
        }

        @Override
        public void close() throws SQLException {
            History.close(connection);
        }
    }
}
