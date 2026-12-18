package net.officefloor.hq.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.h2.api.Trigger;

/**
 * Records every change to a sheet's rows in {@code undo_log}, with the sheet's today when it was made,
 * so the sheet can be shown as it stood at the end of an earlier date ({@link AsOfView}). Installed on
 * each of the sheet's tables (V50); it runs within the change's own transaction, so a refused change,
 * rolled back, leaves no record. Creating a sheet (loading a new id) is not a change and is not recorded.
 */
public final class UndoTrigger implements Trigger {

    /** Set while a sheet is being rewound: the rewind's own changes, rolled back, are not recorded. */
    static final ThreadLocal<Boolean> REWINDING = ThreadLocal.withInitial(() -> false);

    /** A table's columns, in order, and which of them can be written and which identify a row. */
    record Table(String name, List<String> columns, List<Integer> writable, List<Integer> key, List<Integer> identity) {

        int index(String column) {
            return columns.indexOf(column);
        }
    }

    private static final Map<String, Table> TABLES = new ConcurrentHashMap<>();

    private String table;

    @Override
    public void init(Connection conn, String schemaName, String triggerName, String tableName, boolean before, int type)
            throws SQLException {
        this.table = tableName;
        // A trigger is (re-)created after its table changes shape (a migration adding a column), so its
        // columns are read afresh: kept from an earlier shape, the columns added since would not be undone.
        TABLES.remove(tableName);
        table(conn, tableName);
    }

    @Override
    public void fire(Connection conn, Object[] oldRow, Object[] newRow) throws SQLException {
        if (REWINDING.get()) {
            return;
        }
        Table t = table(conn, table);
        String op = oldRow == null ? "I" : newRow == null ? "D" : "U";
        if (t.name().equals("SHEET") && !op.equals("U")) {
            return;
        }
        Object[] row = newRow != null ? newRow : oldRow;
        String sheet = sheetOf(conn, t, row);
        if (sheet == null) {
            return;
        }
        Date madeOn;
        try (PreparedStatement ps = conn.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                madeOn = rs.getDate(1);
            }
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO undo_log (sheet_id, made_on, table_name, op, old_row, new_row) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, madeOn);
            ps.setString(3, t.name());
            ps.setString(4, op);
            ps.setBytes(5, oldRow == null ? null : write(oldRow));
            ps.setBytes(6, newRow == null ? null : write(newRow));
            ps.executeUpdate();
        }
    }

    /** The sheet a row belongs to: its sheet id, or that of the person or period it belongs to. */
    private static String sheetOf(Connection conn, Table t, Object[] row) throws SQLException {
        if (t.name().equals("SHEET")) {
            return (String) row[t.index("ID")];
        }
        int sheet = t.index("SHEET_ID");
        if (sheet >= 0) {
            return (String) row[sheet];
        }
        int person = t.index("PERSON_ID");
        int period = t.index("PERIOD_ID");
        String sql = person >= 0 ? "SELECT sheet_id FROM person WHERE id = ?"
                : period >= 0 ? "SELECT sheet_id FROM period WHERE id = ?" : null;
        if (sql == null) {
            return null;
        }
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, row[person >= 0 ? person : period]);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The table's columns, read once from the schema. */
    static Table table(Connection conn, String name) throws SQLException {
        Table known = TABLES.get(name);
        if (known != null) {
            return known;
        }
        List<String> columns = new ArrayList<>();
        List<Integer> writable = new ArrayList<>();
        List<Integer> identity = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT column_name, is_generated, is_identity FROM information_schema.columns "
                        + "WHERE table_schema = 'PUBLIC' AND table_name = ? ORDER BY ordinal_position")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int i = columns.size();
                    columns.add(rs.getString(1));
                    if (!"ALWAYS".equalsIgnoreCase(rs.getString(2))) {
                        writable.add(i);
                    }
                    if ("YES".equalsIgnoreCase(rs.getString(3))) {
                        identity.add(i);
                    }
                }
            }
        }
        List<Integer> key = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT k.column_name FROM information_schema.table_constraints tc "
                        + "JOIN information_schema.key_column_usage k ON k.constraint_schema = tc.constraint_schema "
                        + "AND k.constraint_name = tc.constraint_name WHERE tc.table_schema = 'PUBLIC' "
                        + "AND tc.table_name = ? AND tc.constraint_type = 'PRIMARY KEY' ORDER BY k.ordinal_position")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    key.add(columns.indexOf(rs.getString(1)));
                }
            }
        }
        Table t = new Table(name, List.copyOf(columns), List.copyOf(writable), List.copyOf(key), List.copyOf(identity));
        TABLES.put(name, t);
        return t;
    }

    static byte[] write(Object[] row) throws SQLException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(row);
        } catch (IOException e) {
            throw new SQLException("a row could not be recorded", e);
        }
        return bytes.toByteArray();
    }

    static Object[] read(byte[] bytes) throws SQLException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return (Object[]) in.readObject();
        } catch (IOException | ClassNotFoundException e) {
            throw new SQLException("a recorded row could not be read", e);
        }
    }
}
