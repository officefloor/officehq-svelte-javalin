package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The as-of view: a signed-in user's screen showing a sheet as it stood at the end of a past date.
 * The as-of date belongs to the screen, which sends it on every request in the {@value #HEADER}
 * header; other users are unaffected.
 *
 * <p>{@link #record} keeps the history it reads (table {@code row_history}): called inside a change's
 * transaction (by {@link History#record}, and after every change by {@link #recordAfter}), it writes
 * a record, stamped with the sheet's today, of every row of the sheet, in every table that belongs to
 * it, that moved since its last record (a record with no data when the row was removed). The sheet
 * as of a date is the last record of each row made on or before that date.
 *
 * <p>A read served as of a date ({@link #read}) rebuilds that sheet as of the date in a second
 * in-memory database of the same schema ({@link Database#asOfCopy}), with the same ids and with the
 * as-of date as the sheet's today, and runs the ordinary read against it: every figure is worked out
 * exactly as it is for the live sheet. A change sent as of a date is refused ({@link #refuse}); the
 * audit file is never written by a read.
 */
final class AsOf {

    private AsOf() {
    }

    /** The request header carrying the screen's as-of date (yyyy-MM-dd); absent or blank for none. */
    static final String HEADER = "X-AsOf";

    /**
     * The request header carrying the screen's preview date (yyyy-MM-dd); absent or blank for none.
     * A read sent with one is served from the sheet's current records with the preview date as its
     * today (see {@link #read}); a change sent with one goes through as ever, on the sheet's real
     * today. An as-of date, when the screen has one too, wins.
     */
    static final String PREVIEW_HEADER = "X-Preview";

    /** Tables that are not the sheet's own rows: the migrations' log and the histories themselves. */
    private static final Set<String> NOT_SHEET_ROWS =
            Set.of("FLYWAY_SCHEMA_HISTORY", "ROW_HISTORY", "CLAIM_HISTORY", "PERSON_HISTORY", "SHEET_HISTORY");

    /** A table that belongs to a sheet: its stored columns, its key columns and how its rows find the sheet. */
    private record Table(String name, List<String> columns, List<Integer> key, String where) {
    }

    private static volatile List<Table> tables;

    // ---- the request ----

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    /** The as-of date the request was sent with; null when none. */
    static LocalDate requested(Context ctx) {
        String value = ctx.header(HEADER);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim(), ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The as-of date must be a date as yyyy-mm-dd");
        }
    }

    /** The preview date the request was sent with; null when none, or when it has an as-of date. */
    static LocalDate previewed(Context ctx) {
        String value = ctx.header(PREVIEW_HEADER);
        if (value == null || value.isBlank() || requested(ctx) != null) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim(), ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The preview date must be a date as yyyy-mm-dd");
        }
    }

    /** POSTs that change nothing: loading a sheet. */
    private static final Set<String> PASSES = Set.of("load");

    /** Refuses (409, reason AS_OF) every change sent while the screen shows the sheet as of a date. */
    static void refuse(Context ctx) {
        if (!"POST".equalsIgnoreCase(ctx.method().name()) || requested(ctx) == null) {
            return;
        }
        String rest = ctx.path().substring("/api/sheets/".length());
        rest = rest.indexOf('/') < 0 ? "" : rest.substring(rest.indexOf('/') + 1);
        if (PASSES.contains(rest)) {
            return;
        }
        throw new ConflictResponse("The sheet is shown as of a date: nothing can be changed",
                Map.of("reason", "AS_OF"));
    }

    /** Wraps a read: sent with an as-of date, it is served from the sheet as it stood then; sent with
     *  a preview date, from the sheet's current records with that date as its today. */
    static Handler read(Handler handler) {
        return ctx -> {
            LocalDate date = requested(ctx);
            LocalDate preview = previewed(ctx);
            if (date == null && preview == null) {
                handler.handle(ctx);
                return;
            }
            String sheet = ctx.pathParam("id").trim();
            synchronized (LOCK) {
                if (date != null) {
                    rebuild(sheet, date);
                } else {
                    rebuildPreview(sheet, preview);
                }
                Database.readAsOf(true);
                try {
                    handler.handle(ctx);
                } finally {
                    Database.readAsOf(false);
                }
            }
        };
    }

    /** Something read from the sheet as it stood at the end of the date. */
    interface Read<T> {
        T read(Connection c) throws SQLException;
    }

    /** Reads from the sheet as it stood at the end of the date. */
    static <T> T read(String sheet, LocalDate date, Read<T> read) throws SQLException {
        synchronized (LOCK) {
            rebuild(sheet, date);
            try (Connection c = Database.asOfCopy().getConnection()) {
                return read.read(c);
            }
        }
    }

    /** After every change: records, stamped with the sheet's today, whatever it moved. */
    static void recordAfter(Context ctx) {
        if (!"POST".equalsIgnoreCase(ctx.method().name())) {
            return;
        }
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            return;
        }
        try (Connection c = Database.store().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        return;
                    }
                }
            }
            History.record(c, sheet);
            c.commit();
        } catch (SQLException e) {
            throw new IllegalStateException("Could not record the sheet's history", e);
        }
    }

    /** Reads from the sheet as it stands now, with the preview date as its today. */
    static <T> T preview(String sheet, LocalDate date, Read<T> read) throws SQLException {
        synchronized (LOCK) {
            rebuildPreview(sheet, date);
            try (Connection c = Database.asOfCopy().getConnection()) {
                return read.read(c);
            }
        }
    }

    /** Reads `sheet` as the request's screen shows it: as of its as-of date, as of now with its
     *  preview date for today, or (with neither) from the live connection {@code live}. */
    static <T> T view(Context ctx, Connection live, String sheet, Read<T> read) throws SQLException {
        LocalDate asOf = requested(ctx);
        if (asOf != null) {
            return read(sheet, asOf, read);
        }
        LocalDate preview = previewed(ctx);
        return preview == null ? read.read(live) : preview(sheet, preview, read);
    }

    /** Reads `sheet` as of now with the request's preview date for its today, or (with none) from
     *  the live connection {@code live}; an as-of date is not looked at. */
    static <T> T previewing(Context ctx, Connection live, String sheet, Read<T> read) throws SQLException {
        LocalDate preview = previewed(ctx);
        return preview == null ? read.read(live) : preview(sheet, preview, read);
    }

    // ---- the history ----

    /** Records, stamped with {@code today}, every row of the sheet that moved since its last record. */
    static void record(Connection c, String sheet, LocalDate today) throws SQLException {
        Map<String, String> last = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.tbl, h.row_key, h.data FROM row_history h WHERE h.id IN "
                        + "(SELECT MAX(l.id) FROM row_history l WHERE l.sheet_id = ? GROUP BY l.tbl, l.row_key)")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    last.put(rs.getString(1) + "\n" + rs.getString(2), rs.getString(3));
                }
            }
        }
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO row_history (sheet_id, tbl, row_key, made_on, data) VALUES (?, ?, ?, ?, ?)")) {
            boolean any = false;
            for (Table t : tables(c)) {
                try (PreparedStatement ps = c.prepareStatement(select(t))) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            List<String> values = new ArrayList<>();
                            for (int i = 1; i <= t.columns().size(); i++) {
                                values.add(rs.getString(i));
                            }
                            String data = encode(values);
                            String key = key(t, values, data);
                            String was = last.remove(t.name() + "\n" + key);
                            if (Objects.equals(was, data)) {
                                continue;
                            }
                            add(insert, sheet, t.name(), key, today, data);
                            any = true;
                        }
                    }
                }
            }
            // Rows recorded before and gone now were removed.
            for (Map.Entry<String, String> e : last.entrySet()) {
                if (e.getValue() == null) {
                    continue;
                }
                int split = e.getKey().indexOf('\n');
                add(insert, sheet, e.getKey().substring(0, split), e.getKey().substring(split + 1), today, null);
                any = true;
            }
            if (any) {
                insert.executeBatch();
            }
        }
    }

    private static void add(PreparedStatement insert, String sheet, String table, String key, LocalDate today,
            String data) throws SQLException {
        insert.setString(1, sheet);
        insert.setString(2, table);
        insert.setString(3, key);
        insert.setDate(4, Date.valueOf(today));
        insert.setString(5, data);
        insert.addBatch();
    }

    private static String key(Table t, List<String> values, String data) {
        if (t.key().isEmpty()) {
            return data;
        }
        List<String> key = new ArrayList<>();
        for (int i : t.key()) {
            key.add(values.get(i));
        }
        return encode(key);
    }

    private static String select(Table t) {
        StringBuilder s = new StringBuilder("SELECT ");
        for (int i = 0; i < t.columns().size(); i++) {
            s.append(i == 0 ? "" : ", ").append('"').append(t.columns().get(i)).append('"');
        }
        return s.append(" FROM \"").append(t.name()).append("\" WHERE ").append(t.where()).toString();
    }

    // ---- the copy ----

    private static final Object LOCK = new Object();

    /** The sheet, date and last history record the copy holds now; null when it holds nothing yet. */
    private static String loaded;

    /** Makes the copy hold the sheet as it stood at the end of the date (and nothing else). */
    private static void rebuild(String sheet, LocalDate date) throws SQLException {
        List<Table> all;
        Map<String, List<List<String>>> rows = new LinkedHashMap<>();
        String key;
        try (Connection store = Database.store().getConnection()) {
            all = tables(store);
            long last;
            try (PreparedStatement ps = store.prepareStatement(
                    "SELECT COALESCE(MAX(id), 0) FROM row_history WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    last = rs.getLong(1);
                }
            }
            key = sheet + "\n" + date + "\n" + last;
            if (key.equals(loaded)) {
                return;
            }
            try (PreparedStatement ps = store.prepareStatement(
                    "SELECT h.tbl, h.data FROM row_history h WHERE h.id IN "
                            + "(SELECT MAX(l.id) FROM row_history l WHERE l.sheet_id = ? AND l.made_on <= ? "
                            + "GROUP BY l.tbl, l.row_key) AND h.data IS NOT NULL ORDER BY h.id")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rows.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(decode(rs.getString(2)));
                    }
                }
            }
        }
        loaded = null;
        fill(all, rows, sheet, date);
        loaded = key;
    }

    /** Makes the copy hold the sheet's current records (and nothing else), with {@code date} as its
     *  today. Read from the store itself, so it is never behind what the store holds. */
    private static void rebuildPreview(String sheet, LocalDate date) throws SQLException {
        List<Table> all;
        Map<String, List<List<String>>> rows = new LinkedHashMap<>();
        try (Connection store = Database.store().getConnection()) {
            all = tables(store);
            for (Table t : all) {
                try (PreparedStatement ps = store.prepareStatement(select(t))) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            List<String> values = new ArrayList<>();
                            for (int i = 1; i <= t.columns().size(); i++) {
                                values.add(rs.getString(i));
                            }
                            rows.computeIfAbsent(t.name(), k -> new ArrayList<>()).add(values);
                        }
                    }
                }
            }
        }
        loaded = null;
        fill(all, rows, sheet, date);
    }

    /** Replaces what the copy holds by {@code rows} of the sheet, with {@code date} as its today. */
    private static void fill(List<Table> all, Map<String, List<List<String>>> rows, String sheet, LocalDate date)
            throws SQLException {
        try (Connection copy = Database.asOfCopy().getConnection()) {
            try (Statement st = copy.createStatement()) {
                st.execute("SET REFERENTIAL_INTEGRITY FALSE");
            }
            try {
                copy.setAutoCommit(false);
                try (Statement st = copy.createStatement()) {
                    for (Table t : all) {
                        st.executeUpdate("DELETE FROM \"" + t.name() + "\"");
                    }
                }
                for (Table t : all) {
                    List<List<String>> list = rows.get(t.name());
                    if (list == null) {
                        continue;
                    }
                    try (PreparedStatement ps = copy.prepareStatement(insert(t))) {
                        for (List<String> values : list) {
                            for (int i = 0; i < values.size(); i++) {
                                ps.setString(i + 1, values.get(i));
                            }
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
                // A sheet not loaded yet by that date stands empty; the as-of date is its today.
                try (PreparedStatement ps = copy.prepareStatement(
                        "MERGE INTO sheet (id, created_by) KEY (id) "
                                + "SELECT ?, '' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = copy.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(date));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                copy.commit();
            } catch (SQLException e) {
                copy.rollback();
                throw e;
            } finally {
                copy.setAutoCommit(true);
                try (Statement st = copy.createStatement()) {
                    st.execute("SET REFERENTIAL_INTEGRITY TRUE");
                }
            }
        }
    }

    private static String insert(Table t) {
        StringBuilder s = new StringBuilder("INSERT INTO \"").append(t.name()).append("\" (");
        StringBuilder v = new StringBuilder();
        for (int i = 0; i < t.columns().size(); i++) {
            s.append(i == 0 ? "" : ", ").append('"').append(t.columns().get(i)).append('"');
            v.append(i == 0 ? "?" : ", ?");
        }
        return s.append(") OVERRIDING SYSTEM VALUE VALUES (").append(v).append(')').toString();
    }

    // ---- the schema ----

    /** The tables that belong to a sheet, read once from the schema. */
    private static List<Table> tables(Connection c) throws SQLException {
        List<Table> found = tables;
        if (found != null) {
            return found;
        }
        Map<String, List<String>> columns = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.table_name, c.column_name FROM information_schema.columns c "
                        + "JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name "
                        + "WHERE c.table_schema = 'PUBLIC' AND t.table_type = 'BASE TABLE' AND c.is_generated = 'NEVER' "
                        + "ORDER BY c.table_name, c.ordinal_position")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    columns.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        Map<String, List<String>> keys = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.table_name, k.column_name FROM information_schema.table_constraints tc "
                        + "JOIN information_schema.key_column_usage k ON k.constraint_schema = tc.constraint_schema "
                        + "AND k.constraint_name = tc.constraint_name "
                        + "WHERE tc.table_schema = 'PUBLIC' AND tc.constraint_type = 'PRIMARY KEY' "
                        + "ORDER BY k.table_name, k.ordinal_position")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    keys.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        // Parents first, so a table a later one finds its sheet through is listed before it.
        List<Table> list = new ArrayList<>();
        List<Table> children = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : columns.entrySet()) {
            String name = e.getKey();
            List<String> cols = e.getValue();
            if (NOT_SHEET_ROWS.contains(name)) {
                continue;
            }
            String where;
            if (name.equals("SHEET")) {
                where = "\"ID\" = ?";
            } else if (cols.contains("SHEET_ID")) {
                where = "\"SHEET_ID\" = ?";
            } else if (cols.contains("PERSON_ID")) {
                where = "\"PERSON_ID\" IN (SELECT id FROM person WHERE sheet_id = ?)";
            } else if (cols.contains("CLAIM_ID")) {
                where = "\"CLAIM_ID\" IN (SELECT id FROM claim WHERE sheet_id = ?)";
            } else if (cols.contains("PERIOD_ID")) {
                where = "\"PERIOD_ID\" IN (SELECT id FROM period WHERE sheet_id = ?)";
            } else {
                continue;
            }
            List<Integer> key = new ArrayList<>();
            for (String k : keys.getOrDefault(name, List.of())) {
                key.add(cols.indexOf(k));
            }
            Table t = new Table(name, cols, key, where);
            (name.equals("SHEET") || cols.contains("SHEET_ID") ? list : children).add(t);
        }
        list.addAll(children);
        tables = List.copyOf(list);
        return tables;
    }

    // ---- text ----

    /** Values as one text: each as its length, a colon and itself, or a dash for none. */
    private static String encode(List<String> values) {
        StringBuilder s = new StringBuilder();
        for (String v : values) {
            if (v == null) {
                s.append('-');
            } else {
                s.append(v.length()).append(':').append(v);
            }
        }
        return s.toString();
    }

    private static List<String> decode(String text) {
        List<String> values = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            if (text.charAt(i) == '-') {
                values.add(null);
                i++;
                continue;
            }
            int colon = text.indexOf(':', i);
            int length = Integer.parseInt(text.substring(i, colon));
            values.add(text.substring(colon + 1, colon + 1 + length));
            i = colon + 1 + length;
        }
        return values;
    }
}
