package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HandlerType;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The sheet as it stood at the end of a day (the as-of view of one user's screen).
 *
 * <p>After every change to a sheet, every row the sheet owns is copied into the {@code SNAP}
 * schema under the sheet's today the change was made on, replacing the copy taken earlier on that
 * same today; a new sheet's first row is kept as its starting copy. A read sent with the
 * {@code X-As-Of} header is served from a scratch schema filled from the last copy taken on or
 * before that date, with the as-of date as the sheet's today, so every read handler works out its
 * figures exactly as it does for the live tables. While the header is sent every change is
 * refused (409). The audit file is never touched by it.
 */
final class AsOf {

    private AsOf() {
    }

    /** The request header carrying the screen's as-of date. */
    static final String HEADER = "X-As-Of";

    /** The day a new sheet's starting copy is kept under: before every as-of date. */
    private static final LocalDate START = LocalDate.of(1, 1, 1);

    /** The scratch schema made for the read on this thread. */
    private static final ThreadLocal<String> VIEW = new ThreadLocal<>();

    /** The as-of date of the read on this thread. */
    private static final ThreadLocal<LocalDate> DATE = new ThreadLocal<>();

    private static final AtomicLong NEXT = new AtomicLong();

    /** Each of the app's tables, in order, with the condition picking the rows a sheet owns. */
    private static final Map<String, String> TABLES = new LinkedHashMap<>();

    /** Each table's columns in order, as a select list. */
    private static final Map<String, String> COLUMNS = new LinkedHashMap<>();

    // ---- set-up --------------------------------------------------------------------------------

    /** Make the copy tables, one per table of the app (run once, after the migrations). */
    static void init() throws SQLException {
        try (Connection c = Database.dataSource().getConnection(); Statement st = c.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES"
                    + " WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME")) {
                while (rs.next()) {
                    if (!rs.getString(1).equalsIgnoreCase("flyway_schema_history")) {
                        tables.add(rs.getString(1));
                    }
                }
            }
            for (String t : tables) {
                List<String> cols = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS"
                        + " WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION")) {
                    ps.setString(1, t);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            cols.add(rs.getString(1));
                        }
                    }
                }
                String owned = owned(t, cols);
                if (owned == null) {
                    continue;
                }
                TABLES.put(t, owned);
                COLUMNS.put(t, String.join(", ", cols.stream().map(AsOf::quote).toList()));
            }
            st.execute("CREATE SCHEMA IF NOT EXISTS SNAP");
            st.execute("CREATE TABLE IF NOT EXISTS SNAP.SNAP_DAY (SNAP_SHEET VARCHAR(200) NOT NULL,"
                    + " SNAP_DAY DATE NOT NULL, PRIMARY KEY (SNAP_SHEET, SNAP_DAY))");
            for (String t : TABLES.keySet()) {
                st.execute("CREATE TABLE IF NOT EXISTS SNAP." + quote(t) + " AS SELECT CAST(NULL AS VARCHAR(200))"
                        + " AS SNAP_SHEET, CAST(NULL AS DATE) AS SNAP_DAY, x.* FROM PUBLIC." + quote(t)
                        + " x WITH NO DATA");
                st.execute("CREATE INDEX IF NOT EXISTS " + quote("SNAP_" + t + "_KEY") + " ON SNAP." + quote(t)
                        + " (SNAP_SHEET, SNAP_DAY)");
            }
        }
    }

    /** The condition on {@code x} picking a sheet's rows (one parameter: the sheet id); null: none. */
    private static String owned(String table, List<String> cols) {
        if (table.equals("SHEET")) {
            return "x.ID = ?";
        }
        if (cols.contains("SHEET_ID")) {
            return "x.SHEET_ID = ?";
        }
        if (cols.contains("PERSON_ID")) {
            return "x.PERSON_ID IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)";
        }
        if (cols.contains("PERIOD_ID")) {
            return "x.PERIOD_ID IN (SELECT id FROM PUBLIC.period WHERE sheet_id = ?)";
        }
        if (cols.contains("CLAIM_ID")) {
            return "x.CLAIM_ID IN (SELECT id FROM PUBLIC.claim WHERE sheet_id = ?)";
        }
        return null;
    }

    private static String quote(String name) {
        return '"' + name + '"';
    }

    // ---- keeping the copies ---------------------------------------------------------------------

    /** Keep a new sheet's starting copy (its first row), read in the running connection. */
    static void started(Connection c, String sheet) throws SQLException {
        copy(c, sheet, START);
    }

    /** After a change: keep the sheet as it stands now under its today. */
    static void afterChange(Context ctx) throws SQLException {
        if (isRead(ctx) || asOfOf(ctx) != null) {
            return;
        }
        String sheet = sheetOf(ctx);
        if (sheet == null) {
            return;
        }
        Database.inTransaction(c -> {
            LocalDate today;
            try (PreparedStatement ps = c.prepareStatement("SELECT today FROM PUBLIC.sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || rs.getDate(1) == null) {
                        return;
                    }
                    today = rs.getDate(1).toLocalDate();
                }
            }
            copy(c, sheet, today);
        });
    }

    /** Keep another sheet a change touched as it stands now under its today, in the running connection. */
    static void keep(Connection c, String sheet) throws SQLException {
        copy(c, sheet, SheetController.today(c, sheet));
    }

    private static final Object COPYING = new Object();

    private static void copy(Connection c, String sheet, LocalDate day) throws SQLException {
        synchronized (COPYING) {
            copyNow(c, sheet, day);
        }
    }

    private static void copyNow(Connection c, String sheet, LocalDate day) throws SQLException {
        Date d = Date.valueOf(day);
        for (Map.Entry<String, String> t : TABLES.entrySet()) {
            String table = quote(t.getKey());
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM SNAP." + table + " WHERE SNAP_SHEET = ? AND SNAP_DAY = ?")) {
                ps.setString(1, sheet);
                ps.setDate(2, d);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO SNAP." + table + " SELECT CAST(? AS VARCHAR(200)),"
                    + " CAST(? AS DATE), x.* FROM PUBLIC." + table + " x WHERE " + t.getValue())) {
                ps.setString(1, sheet);
                ps.setDate(2, d);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO SNAP.SNAP_DAY (SNAP_SHEET, SNAP_DAY) KEY (SNAP_SHEET, SNAP_DAY) VALUES (?, ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, d);
            ps.executeUpdate();
        }
        taken(sheet);
    }

    // ---- reading as of a date -------------------------------------------------------------------

    /** The scratch schema the read on this thread is served from; null: the live tables. */
    static String view() {
        return VIEW.get();
    }

    /** The as-of date the read on this thread is served as of; null: the live tables. */
    static LocalDate date() {
        return VIEW.get() == null ? null : DATE.get();
    }

    /**
     * Before every request on a sheet: a change sent with an as-of date is refused; a read sent with
     * one is served from a scratch schema holding the sheet as it stood at the end of that date.
     */
    static void before(Context ctx) throws SQLException {
        drop();
        LocalDate asOf = asOfOf(ctx);
        if (asOf == null) {
            return;
        }
        if (!isRead(ctx)) {
            if (ctx.path().endsWith("/bulk-open") || ctx.path().endsWith("/bulk-settle") || ctx.path().endsWith("/bulk-reassign")) {
                return; // counted as all refused by the bulk action itself
            }
            throw new HttpResponseException(HttpStatus.CONFLICT.getCode(), "The sheet is shown as of a date");
        }
        String sheet = sheetOf(ctx);
        if (sheet == null) {
            return;
        }
        String user = SessionController.user(ctx);
        Database.inTransaction(c -> SheetController.ensure(c, sheet, user));
        VIEW.set(viewFor(sheet, asOf));
        DATE.set(asOf);
    }

    /** After every request on a sheet: the read goes back to the live tables. */
    static void after(Context ctx) {
        drop();
    }

    /** Serve the rest of this read from the live tables (a read that spans other sheets). */
    static void live() {
        drop();
    }

    /** A read made on this thread. */
    @FunctionalInterface
    interface Read<T> {
        T run() throws SQLException;
    }

    /**
     * Run a read against another sheet as it stood at the end of a date (that date as its today),
     * then serve this thread from the live tables again.
     */
    static <T> T readAsOf(String sheet, LocalDate asOf, Read<T> read) throws SQLException {
        VIEW.set(viewFor(sheet, asOf));
        DATE.set(asOf);
        try {
            return read.run();
        } finally {
            drop();
        }
    }

    private static void drop() {
        VIEW.remove();
        DATE.remove();
    }

    /** How many scratch schemas are kept for reuse; the oldest is let go past it. */
    private static final int KEPT = 16;

    /** The scratch schemas kept, by sheet, copy and as-of date, oldest first. */
    private static final LinkedHashMap<String, String> VIEWS = new LinkedHashMap<>();

    /** Each sheet's count of copies taken: a scratch schema built from an older one is stale. */
    private static final Map<String, Long> VERSIONS = new java.util.HashMap<>();

    /**
     * The scratch schema holding a sheet as it stood at the end of a date, built from the last copy
     * taken on or before it (or reused while no copy has been taken since). Schema changes are made
     * one at a time.
     */
    private static synchronized String viewFor(String sheet, LocalDate asOf) throws SQLException {
        String key = sheet + "|" + asOf + "|" + version(sheet);
        String kept = VIEWS.get(key);
        if (kept != null) {
            return kept;
        }
        String schema = "ASOF_" + NEXT.incrementAndGet();
        try (Connection c = Database.dataSource().getConnection(); Statement st = c.createStatement()) {
            while (VIEWS.size() >= KEPT) {
                String oldest = VIEWS.keySet().iterator().next();
                st.execute("DROP SCHEMA IF EXISTS " + VIEWS.remove(oldest) + " CASCADE");
            }
            LocalDate day = START;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT MAX(SNAP_DAY) FROM SNAP.SNAP_DAY WHERE SNAP_SHEET = ? AND SNAP_DAY <= ?")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(asOf));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getDate(1) != null) {
                        day = rs.getDate(1).toLocalDate();
                    }
                }
            }
            st.execute("CREATE SCHEMA " + schema);
            for (String t : TABLES.keySet()) {
                String table = quote(t);
                st.execute("CREATE TABLE " + schema + "." + table + " AS SELECT * FROM SNAP." + table
                        + " WHERE FALSE");
                st.execute("ALTER TABLE " + schema + "." + table + " DROP COLUMN SNAP_SHEET");
                st.execute("ALTER TABLE " + schema + "." + table + " DROP COLUMN SNAP_DAY");
                String cols = COLUMNS.get(t);
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + schema + "." + table + " (" + cols
                        + ") SELECT " + cols + " FROM SNAP." + table + " WHERE SNAP_SHEET = ? AND SNAP_DAY = ?")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(day));
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE " + schema + ".\"SHEET\" SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(asOf));
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
        }
        VIEWS.put(key, schema);
        return schema;
    }

    private static void taken(String sheet) {
        synchronized (VERSIONS) {
            VERSIONS.merge(sheet, 1L, Long::sum);
        }
    }

    private static long version(String sheet) {
        synchronized (VERSIONS) {
            return VERSIONS.getOrDefault(sheet, 0L);
        }
    }

    /** The as-of date a request was sent with; null: none (400 when it is not a date). */
    static LocalDate asOfOf(Context ctx) {
        String text = ctx.header(HEADER);
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
    }

    private static boolean isRead(Context ctx) {
        return ctx.method() == HandlerType.GET || ctx.method() == HandlerType.HEAD
                || ctx.method() == HandlerType.OPTIONS;
    }

    /** The sheet id of a /api/sheets/{id}... path; null when there is none. */
    private static String sheetOf(Context ctx) {
        String[] parts = ctx.path().split("/");
        if (parts.length < 4) {
            return null;
        }
        String sheet = URLDecoder.decode(parts[3], StandardCharsets.UTF_8).trim();
        return sheet.isEmpty() ? null : sheet;
    }
}
