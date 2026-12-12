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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet as it stood on an earlier date. Every insert, update and delete of a row in the tables
 * the sheet's figures are worked from is recorded (by {@link HistoryTrigger}) as that row's next
 * version, stamped with the sheet's today when the change was made. The sheet as of a date is each
 * row's last version made while the sheet's today was on or before it: every change made then
 * counts, every later change does not.
 *
 * <p>{@link #restore} rewrites the sheet to that state in the caller's transaction, so the figures
 * can be worked out by the usual code; the caller takes a savepoint first and rolls back to it after.
 */
final class History {

    /** The tables restored, parents first; they are emptied children first. */
    private static final List<String> TABLES = List.of("person", "setting_value", "rate", "period", "claim",
            "statement", "person_patron", "person_watch", "person_grade", "person_terms", "person_hold", "person_retirement", "period_person_total",
            "claim_log", "holiday", "void_reason", "claim_comment", "person_alias", "claim_template", "pool", "pool_member", "plan", "plan_claim", "plan_pause", "plan_change",
            "crew", "crew_member", "period_opening", "sheet_role", "sheet_delegation", "grade_retired",
            "policy_version");

    /** Each table's key columns, where it is not its id. */
    private static final Map<String, List<String>> KEYS = Map.of(
            "rate", List.of("SHEET_ID", "GRADE", "FROM_DATE"),
            "sheet_role", List.of("SHEET_ID", "USER_NAME"),
            "setting_value", List.of("SHEET_ID", "SETTING_KEY", "FROM_DATE"),
            "person_grade", List.of("PERSON_ID", "FROM_DATE"),
            "person_terms", List.of("PERSON_ID", "FROM_DATE"),
            "period_person_total", List.of("PERIOD_ID", "PERSON_ID"));

    /** How a table without a sheet id reaches its sheet: its column naming the parent, and the parent. */
    private static final Map<String, String[]> PARENTS = Map.of(
            "person_grade", new String[] {"PERSON_ID", "person"},
            "person_terms", new String[] {"PERSON_ID", "person"},
            "person_hold", new String[] {"PERSON_ID", "person"},
            "person_retirement", new String[] {"PERSON_ID", "person"},
            "period_person_total", new String[] {"PERIOD_ID", "period"},
            "claim_log", new String[] {"CLAIM_ID", "claim"},
            "claim_comment", new String[] {"CLAIM_ID", "claim"},
            "plan_claim", new String[] {"PLAN_ID", "plan"},
            "plan_pause", new String[] {"PLAN_ID", "plan"},
            "plan_change", new String[] {"PLAN_ID", "plan"});

    /** Set while a restore rewrites the sheet, so its own writes are not recorded as changes. */
    private static final ThreadLocal<Boolean> RESTORING = ThreadLocal.withInitial(() -> false);

    private History() {
    }

    /** A followed table: its name (lower case), its columns in order, which are generated, and its key's positions. */
    record Table(String name, List<String> columns, List<Boolean> generated, int[] key) {

        int column(String column) {
            return columns.indexOf(column);
        }
    }

    /** Reads a followed table's columns. */
    static Table table(Connection c, String tableName) throws SQLException {
        List<String> columns = new ArrayList<>();
        List<Boolean> generated = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COLUMN_NAME, IS_GENERATED FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION")) {
            ps.setString(1, tableName.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    columns.add(rs.getString(1));
                    generated.add("ALWAYS".equalsIgnoreCase(rs.getString(2)));
                }
            }
        }
        String name = tableName.toLowerCase();
        List<String> keyColumns = KEYS.getOrDefault(name, List.of("ID"));
        int[] key = new int[keyColumns.size()];
        for (int i = 0; i < key.length; i++) {
            key[i] = columns.indexOf(keyColumns.get(i));
        }
        return new Table(name, List.copyOf(columns), List.copyOf(generated), key);
    }

    /** Records a change of a row of {@code table}: its values before (null: inserted) and after (null: deleted). */
    static void record(Connection c, Table table, Object[] oldRow, Object[] newRow) throws SQLException {
        if (RESTORING.get()) {
            return;
        }
        Object[] row = newRow != null ? newRow : oldRow;
        String sheet;
        LocalDate madeOn;
        if (table.name().equals("sheet")) {
            // the sheet's own row: a change of its today is made while the old today held
            sheet = String.valueOf(row[table.column("ID")]);
            Object today = (oldRow != null ? oldRow : newRow)[table.column("TODAY")];
            madeOn = toLocalDate(today);
        } else {
            sheet = sheetOf(c, table, row);
            if (sheet == null) {
                return;
            }
            madeOn = SheetController.today(c, sheet);
        }
        if (oldRow != null && newRow != null && !keyOf(table, oldRow).equals(keyOf(table, newRow))) {
            insert(c, sheet, table, keyOf(table, oldRow), madeOn, null);
        }
        insert(c, sheet, table, keyOf(table, row), madeOn, newRow == null ? null : image(table, newRow));
    }

    private static void insert(Connection c, String sheet, Table table, String key, LocalDate madeOn,
            byte[] image) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO row_history "
                + "(sheet_id, tbl, row_key, made_on, deleted, image) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, table.name());
            ps.setString(3, key);
            ps.setDate(4, Date.valueOf(madeOn));
            ps.setBoolean(5, image == null);
            ps.setBytes(6, image);
            ps.executeUpdate();
        }
    }

    private static String sheetOf(Connection c, Table table, Object[] row) throws SQLException {
        int sheetColumn = table.column("SHEET_ID");
        if (sheetColumn >= 0) {
            return row[sheetColumn] == null ? null : row[sheetColumn].toString();
        }
        String[] parent = PARENTS.get(table.name());
        if (parent == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id FROM " + parent[1] + " WHERE id = ?")) {
            ps.setObject(1, row[table.column(parent[0])]);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static String keyOf(Table table, Object[] row) {
        StringBuilder key = new StringBuilder();
        for (int i : table.key()) {
            key.append(row[i] == null ? "" : row[i].toString()).append('|');
        }
        return key.toString();
    }

    private static byte[] image(Table table, Object[] row) {
        LinkedHashMap<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < row.length && i < table.columns().size(); i++) {
            if (!table.generated().get(i)) {
                values.put(table.columns().get(i), row[i]);
            }
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(values);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> values(byte[] image) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(image))) {
            return (Map<String, Object>) in.readObject();
        } catch (IOException | ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate d) {
            return d;
        }
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        return LocalDate.parse(value.toString().substring(0, 10));
    }

    /**
     * Rewrites the sheet, in the caller's transaction, to how it stood at the end of {@code asOf}:
     * each followed row's last version made while the sheet's today was on or before it, with
     * {@code asOf} as the sheet's today. The caller rolls back to a savepoint taken before.
     */
    static void restore(Connection c, String sheet, LocalDate asOf) throws SQLException {
        // each row's last version then, by table, by key (null: deleted by then)
        Map<String, LinkedHashMap<String, byte[]>> then = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT tbl, row_key, deleted, image FROM row_history "
                + "WHERE sheet_id = ? AND made_on <= ? ORDER BY seq")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LinkedHashMap<String, byte[]> rows = then.computeIfAbsent(rs.getString(1), k -> new LinkedHashMap<>());
                    String key = rs.getString(2);
                    rows.remove(key); // keep each row where its last version puts it
                    rows.put(key, rs.getBoolean(3) ? null : rs.getBytes(4));
                }
            }
        }
        byte[] sheetImage = then.getOrDefault("sheet", new LinkedHashMap<>()).values().stream()
                .reduce((a, b) -> b).orElse(null);
        if (sheetImage == null) {
            // no change to the sheet's own row was made by then: it stood as it was first recorded
            try (PreparedStatement ps = c.prepareStatement("SELECT image FROM row_history "
                    + "WHERE sheet_id = ? AND tbl = 'sheet' AND NOT deleted ORDER BY seq LIMIT 1")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    sheetImage = rs.next() ? rs.getBytes(1) : null;
                }
            }
        }
        RESTORING.set(true);
        try {
            for (String sql : List.of(
                    "DELETE FROM sheet_delegation WHERE sheet_id = ?",
                    "DELETE FROM grade_retired WHERE sheet_id = ?",
                    "DELETE FROM sheet_role WHERE sheet_id = ?",
                    "DELETE FROM period_opening WHERE sheet_id = ?",
                    "DELETE FROM plan_claim WHERE plan_id IN (SELECT id FROM plan WHERE sheet_id = ?)",
                    "DELETE FROM plan_pause WHERE plan_id IN (SELECT id FROM plan WHERE sheet_id = ?)",
                    "DELETE FROM plan_change WHERE plan_id IN (SELECT id FROM plan WHERE sheet_id = ?)",
                    "DELETE FROM plan WHERE sheet_id = ?",
                    "DELETE FROM claim_comment WHERE claim_id IN (SELECT id FROM claim WHERE sheet_id = ?)",
                    "DELETE FROM claim_log WHERE claim_id IN (SELECT id FROM claim WHERE sheet_id = ?)",
                    "DELETE FROM period_person_total WHERE period_id IN (SELECT id FROM period WHERE sheet_id = ?)",
                    "DELETE FROM person_hold WHERE person_id IN (SELECT id FROM person WHERE sheet_id = ?)",
                    "DELETE FROM person_retirement WHERE person_id IN (SELECT id FROM person WHERE sheet_id = ?)",
                    "DELETE FROM person_grade WHERE person_id IN (SELECT id FROM person WHERE sheet_id = ?)",
                    "DELETE FROM person_terms WHERE person_id IN (SELECT id FROM person WHERE sheet_id = ?)",
                    "DELETE FROM crew_member WHERE sheet_id = ?",
                    "DELETE FROM crew WHERE sheet_id = ?",
                    "DELETE FROM pool_member WHERE sheet_id = ?",
                    "DELETE FROM pool WHERE sheet_id = ?",
                    "DELETE FROM claim_template WHERE sheet_id = ?",
                    "DELETE FROM void_reason WHERE sheet_id = ?",
                    "DELETE FROM holiday WHERE sheet_id = ?",
                    "DELETE FROM person_alias WHERE sheet_id = ?",
                    "DELETE FROM person_watch WHERE sheet_id = ?",
                    "DELETE FROM person_patron WHERE sheet_id = ?",
                    "DELETE FROM statement WHERE sheet_id = ?",
                    "DELETE FROM claim WHERE sheet_id = ?",
                    "DELETE FROM period WHERE sheet_id = ?",
                    "DELETE FROM rate WHERE sheet_id = ?",
                    "DELETE FROM setting_value WHERE sheet_id = ?",
                    "DELETE FROM policy_version WHERE sheet_id = ?",
                    "DELETE FROM person WHERE sheet_id = ?")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, sheet);
                    ps.executeUpdate();
                }
            }
            for (String name : TABLES) {
                Table table = table(c, name);
                for (byte[] image : then.getOrDefault(name, new LinkedHashMap<>()).values()) {
                    if (image != null) {
                        insertRow(c, table, values(image));
                    }
                }
            }
            if (sheetImage != null) {
                Map<String, Object> values = values(sheetImage);
                Table table = table(c, "sheet");
                List<String> set = new ArrayList<>();
                List<Object> args = new ArrayList<>();
                for (Map.Entry<String, Object> e : values.entrySet()) {
                    int i = table.column(e.getKey());
                    // the parent sheet is not dated: the sheet keeps the one it names now
                    if (i >= 0 && !table.generated().get(i) && !e.getKey().equals("ID")
                            && !e.getKey().equals("PARENT") && !e.getKey().equals("CLONED_FROM")) {
                        set.add(e.getKey() + " = ?");
                        args.add(e.getValue());
                    }
                }
                if (!set.isEmpty()) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE sheet SET " + String.join(", ", set) + " WHERE id = ?")) {
                        int n = 1;
                        for (Object arg : args) {
                            ps.setObject(n++, arg);
                        }
                        ps.setString(n, sheet);
                        ps.executeUpdate();
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(asOf));
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
        } finally {
            RESTORING.set(false);
        }
    }

    private static void insertRow(Connection c, Table table, Map<String, Object> values) throws SQLException {
        List<String> columns = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            int i = table.column(e.getKey());
            if (i >= 0 && !table.generated().get(i)) {
                columns.add(e.getKey());
                args.add(e.getValue());
            }
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + table.name() + " ("
                + String.join(", ", columns) + ") VALUES (" + "?, ".repeat(columns.size() - 1) + "?)")) {
            int n = 1;
            for (Object arg : args) {
                ps.setObject(n++, arg);
            }
            ps.executeUpdate();
        }
    }
}
