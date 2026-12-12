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
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/**
 * What a sheet stored as of the end of a past date. Each time the sheet's today moves, the rows that
 * decide its figures are kept as they stood (the end of the old today): a change made while the
 * sheet's today was on or before a date is in what was kept for that date, a later change is not.
 * {@link #restore} puts a kept state back in place of the live rows, for the caller to compute from
 * and then roll back.
 */
public final class SheetHistory {

    /** Tables kept whole: their rows are replaced by the kept ones. */
    private static final List<String> REPLACED = List.of("person_grade", "person_terms", "person_hold", "rate", "setting_dated",
            "grade_terms", "statement", "person_patron", "person_watch", "sheet_role", "sheet_delegation",
            "sheet_permission", "person_alias", "person_retirement", "period_opening", "person_flag", "claim_share",
            "policy_version");

    /** Columns never put back: keys, and what decides no figure (and must stay unique). */
    private static final Set<String> SHEET_KEEP = Set.of("ID", "CREATED_AT", "ARCHIVED", "TODAY", "PARENT_ID");
    private static final Set<String> PERSON_KEEP = Set.of("ID", "SHEET_ID", "NAME", "NAME_KEY");
    private static final Set<String> ROW_KEEP = Set.of("ID");
    /** Columns the database computes itself: never written back. */
    private static final Set<String> GENERATED = Set.of("NAME_KEY", "ALIAS_KEY", "LIVE_NAME_KEY");

    private SheetHistory() {
    }

    /** The state as of a past date: the ids of the people and claims the sheet had then. */
    public record Past(Set<Long> people, Set<Long> claims) {
    }

    /**
     * Keeps what the sheet stores now as the end of {@code was}, as its today moves to {@code now}.
     * Nothing is kept when the today does not move.
     */
    static void record(Connection c, String sheet, LocalDate was, LocalDate now) throws SQLException {
        if (was.equals(now)) {
            return;
        }
        HashMap<String, ArrayList<LinkedHashMap<String, Object>>> data = new HashMap<>();
        data.put("sheet", rows(c, "SELECT * FROM sheet WHERE id = ?", sheet));
        data.put("person", rows(c, "SELECT * FROM person WHERE sheet_id = ?", sheet));
        for (String table : REPLACED) {
            data.put(table, rows(c, "SELECT * FROM " + table + " WHERE sheet_id = ?", sheet));
        }
        data.put("claim", rows(c, "SELECT * FROM claim WHERE sheet_id = ?", sheet));
        data.put("claim_log", rows(c, "SELECT * FROM claim_log WHERE sheet_id = ?", sheet));
        data.put("period", rows(c, "SELECT * FROM period WHERE sheet_id = ?", sheet));
        data.put("period_person_due", rows(c, "SELECT d.* FROM period_person_due d JOIN period p ON p.id = d.period_id"
                + " WHERE p.sheet_id = ?", sheet));
        data.put("pool_member", rows(c, "SELECT m.* FROM pool_member m JOIN pool o ON o.id = m.pool_id"
                + " WHERE o.sheet_id = ?", sheet));
        data.put("crew", rows(c, "SELECT * FROM crew WHERE sheet_id = ?", sheet));
        data.put("crew_member", rows(c, "SELECT m.* FROM crew_member m JOIN crew w ON w.id = m.crew_id"
                + " WHERE w.sheet_id = ?", sheet));
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet_snapshot (sheet_id, was_today, new_today, data) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(was));
            ps.setDate(3, Date.valueOf(now));
            ps.setBytes(4, serialize(data));
            ps.executeUpdate();
        }
    }

    /**
     * Puts the sheet's rows back as they stood at the end of {@code date}, with {@code date} as its
     * today, on {@code c} (the caller rolls them back once it has computed from them). Null, and
     * nothing changed, when the sheet kept nothing for that date (it stored nothing then).
     */
    static Past restore(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<String, List<Map<String, Object>>> data = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT data FROM sheet_snapshot"
                + " WHERE sheet_id = ? AND was_today <= ? AND new_today > ? ORDER BY id DESC FETCH FIRST 1 ROW ONLY")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    data = deserialize(rs.getBytes(1));
                }
            }
        }
        if (data == null) {
            return null;
        }
        return apply(c, sheet, date, data);
    }

    /**
     * Puts the sheet back as it stood at the end of {@code date} for an as-of view, on {@code c} (the
     * caller rolls it back once it has read from it): from {@code date} on the sheet's today, the
     * sheet as stored with {@code date} for its today; before its first today, an empty sheet; else
     * what was kept for that date, without the people added since.
     */
    static void view(Connection c, String sheet, LocalDate date) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        if (!date.isBefore(today)) {
            exec(c, "UPDATE sheet SET today = ? WHERE id = ?", Date.valueOf(date), sheet);
            return;
        }
        // The today the sheet had at the end of {@code date} (null: before its first today).
        LocalDate thenToday = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT was_today FROM sheet_snapshot"
                + " WHERE sheet_id = ? AND was_today <= ? AND new_today > ? ORDER BY id DESC FETCH FIRST 1 ROW ONLY")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    thenToday = rs.getDate(1).toLocalDate();
                }
            }
        }
        Past then = restore(c, sheet, date);
        if (then == null) {
            then = apply(c, sheet, date, empty(c, sheet));
            thenToday = null;
        }
        // A snapshot of a day is written as the sheet's today leaves it: after the end of that day,
        // so a snapshot of the today the sheet had then (or a later one) was written after it.
        if (thenToday == null) {
            exec(c, "DELETE FROM person_snapshot WHERE sheet_id = ?", sheet);
        } else {
            exec(c, "DELETE FROM person_snapshot WHERE sheet_id = ? AND snap_day >= ?", sheet,
                    Date.valueOf(thenToday));
        }
        // People added since go, with what hangs off them (all put back as kept, above).
        exec(c, "DELETE FROM claim_lock WHERE sheet_id = ?", sheet);
        List<Long> gone = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (!then.people().contains(rs.getLong(1))) {
                        gone.add(rs.getLong(1));
                    }
                }
            }
        }
        // A person going may have been merged into another going: the link goes first.
        for (Long id : gone) {
            exec(c, "UPDATE person SET merged_into = NULL WHERE id = ?", id);
        }
        for (Long id : gone) {
            exec(c, "DELETE FROM person_alias WHERE person_id = ?", id);
            exec(c, "DELETE FROM pool_member WHERE person_id = ?", id);
            CrewController.leave(c, id);
            exec(c, "DELETE FROM person_snapshot WHERE person_id = ?", id);
            exec(c, "DELETE FROM person WHERE id = ?", id);
        }
    }

    /** A sheet that stored nothing: no rows, and a new sheet's own settings. */
    private static Map<String, List<Map<String, Object>>> empty(Connection c, String sheet) throws SQLException {
        String temp = "~asof-" + java.util.UUID.randomUUID();
        exec(c, "INSERT INTO sheet (id) VALUES (?)", temp);
        Map<String, List<Map<String, Object>>> data = new HashMap<>();
        ArrayList<LinkedHashMap<String, Object>> fresh = rows(c, "SELECT * FROM sheet WHERE id = ?", temp);
        exec(c, "DELETE FROM sheet WHERE id = ?", temp);
        for (LinkedHashMap<String, Object> row : fresh) {
            row.put("ID", sheet);
        }
        data.put("sheet", new ArrayList<>(fresh));
        for (String table : List.of("person", "claim", "claim_log", "period", "period_person_due", "pool_member",
                "crew", "crew_member")) {
            data.put(table, List.of());
        }
        for (String table : REPLACED) {
            data.put(table, List.of());
        }
        return data;
    }

    private static Past apply(Connection c, String sheet, LocalDate date, Map<String, List<Map<String, Object>>> data)
            throws SQLException {
        Set<Long> claimIds = ids(data.get("claim"));
        Set<Long> periodIds = ids(data.get("period"));

        // What hangs off claims and periods goes first, then claims and periods made since.
        exec(c, "DELETE FROM claim_log WHERE sheet_id = ?", sheet);
        exec(c, "DELETE FROM claim_lock WHERE sheet_id = ?", sheet);
        // A comment written while the sheet's today was after the date was not there yet.
        exec(c, "DELETE FROM claim_comment WHERE sheet_id = ? AND comment_date > ?", sheet, Date.valueOf(date));
        exec(c, "DELETE FROM claim_line WHERE sheet_id = ? AND line_date > ?", sheet, Date.valueOf(date));
        exec(c, "DELETE FROM period_person_due WHERE period_id IN (SELECT id FROM period WHERE sheet_id = ?)", sheet);
        deleteOthers(c, "claim", sheet, claimIds);
        deleteOthers(c, "period", sheet, periodIds);

        for (Map<String, Object> row : data.get("sheet")) {
            update(c, "sheet", row, SHEET_KEEP);
        }
        exec(c, "UPDATE sheet SET today = ? WHERE id = ?", Date.valueOf(date), sheet);
        for (Map<String, Object> row : data.get("person")) {
            update(c, "person", row, PERSON_KEEP);
        }
        for (String table : REPLACED) {
            if (!data.containsKey(table)) {
                continue; // kept before the table was
            }
            exec(c, "DELETE FROM " + table + " WHERE sheet_id = ?", sheet);
            for (Map<String, Object> row : data.getOrDefault(table, List.of())) {
                insert(c, table, row);
            }
        }
        for (Map<String, Object> row : data.get("claim")) {
            if (update(c, "claim", row, ROW_KEEP) == 0) {
                insert(c, "claim", row);
            }
        }
        for (Map<String, Object> row : data.get("claim_log")) {
            insert(c, "claim_log", row);
        }
        for (Map<String, Object> row : data.get("period")) {
            if (update(c, "period", row, ROW_KEEP) == 0) {
                insert(c, "period", row);
            }
        }
        for (Map<String, Object> row : data.get("period_person_due")) {
            insert(c, "period_person_due", row);
        }
        // The pools' members as they were (kept since pools were; a pool added since has none).
        if (data.containsKey("pool_member")) {
            exec(c, "DELETE FROM pool_member WHERE pool_id IN (SELECT id FROM pool WHERE sheet_id = ?)", sheet);
            for (Map<String, Object> row : data.get("pool_member")) {
                insert(c, "pool_member", row);
            }
        }
        // The crews and their members as they were (kept since a merge could move them): a crew added
        // since goes, a kept one has its lead and members back, in the order they were added.
        if (data.containsKey("crew") && data.containsKey("crew_member")) {
            exec(c, "DELETE FROM crew_member WHERE crew_id IN (SELECT id FROM crew WHERE sheet_id = ?)", sheet);
            deleteOthers(c, "crew", sheet, ids(data.get("crew")));
            for (Map<String, Object> row : data.get("crew")) {
                if (update(c, "crew", row, ROW_KEEP) == 0) {
                    insert(c, "crew", row);
                }
            }
            for (Map<String, Object> row : data.get("crew_member")) {
                insert(c, "crew_member", row);
            }
        }
        return new Past(ids(data.get("person")), claimIds);
    }

    private static ArrayList<LinkedHashMap<String, Object>> rows(Connection c, String sql, String sheet)
            throws SQLException {
        ArrayList<LinkedHashMap<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    LinkedHashMap<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        row.put(md.getColumnLabel(i).toUpperCase(), rs.getObject(i));
                    }
                    out.add(row);
                }
            }
        }
        return out;
    }

    private static Set<Long> ids(List<Map<String, Object>> rows) {
        Set<Long> out = new HashSet<>();
        for (Map<String, Object> row : rows) {
            out.add(((Number) row.get("ID")).longValue());
        }
        return out;
    }

    private static void deleteOthers(Connection c, String table, String sheet, Set<Long> keep) throws SQLException {
        List<Long> gone = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM " + table + " WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (!keep.contains(rs.getLong(1))) {
                        gone.add(rs.getLong(1));
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + table + " WHERE id = ?")) {
            for (Long id : gone) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
        }
    }

    private static int update(Connection c, String table, Map<String, Object> row, Set<String> keep)
            throws SQLException {
        StringJoiner set = new StringJoiner(", ");
        List<Object> values = new ArrayList<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (!keep.contains(e.getKey()) && !GENERATED.contains(e.getKey())) {
                set.add("\"" + e.getKey() + "\" = ?");
                values.add(e.getValue());
            }
        }
        if (values.isEmpty()) {
            return 1;
        }
        values.add(row.get("ID"));
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + table + " SET " + set + " WHERE id = ?")) {
            for (int i = 0; i < values.size(); i++) {
                ps.setObject(i + 1, values.get(i));
            }
            return ps.executeUpdate();
        }
    }

    private static void insert(Connection c, String table, Map<String, Object> row) throws SQLException {
        StringJoiner cols = new StringJoiner(", ");
        StringJoiner marks = new StringJoiner(", ");
        List<Object> values = new ArrayList<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (GENERATED.contains(e.getKey())) {
                continue;
            }
            cols.add("\"" + e.getKey() + "\"");
            marks.add("?");
            values.add(e.getValue());
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO " + table + " (" + cols + ") VALUES (" + marks + ")")) {
            for (int i = 0; i < values.size(); i++) {
                ps.setObject(i + 1, values.get(i));
            }
            ps.executeUpdate();
        }
    }

    private static void exec(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private static byte[] serialize(Object data) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(data);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Could not keep the sheet's state", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Map<String, Object>>> deserialize(byte[] data) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            return (Map<String, List<Map<String, Object>>>) in.readObject();
        } catch (IOException | ClassNotFoundException e) {
            throw new IllegalStateException("Could not read the sheet's kept state", e);
        }
    }
}
