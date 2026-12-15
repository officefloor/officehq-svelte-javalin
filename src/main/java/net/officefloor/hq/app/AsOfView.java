package net.officefloor.hq.app;

import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The screen of one signed-in user shown as the sheet stood at the end of a past day (the as-of date).
 *
 * <p>After every change that goes through, every row the sheet holds is kept as a snapshot, with the
 * sheet's today then ({@code made_on}). The sheet as of a date is the last snapshot made on or before
 * it (none: the sheet as first loaded), with the date standing in for its today. A read that carries an
 * {@code asof} query parameter is answered by the usual handler from a scratch database holding that
 * snapshot (see {@link Database#scratch()}), so every figure on the screen is worked out the same way as
 * the live one; it writes no audit line. A change that carries the {@value #HEADER} header (the screen
 * of a user viewing a date) is refused, as it would change a past that is only being viewed.
 */
final class AsOfView {

    /** The header a screen viewing an as-of date sends with every request. */
    static final String HEADER = "X-As-Of";

    private AsOfView() {
    }

    /** A copy of a sheet's rows, table by table, made while its today was {@code madeOn}. */
    private record Snapshot(long id, LocalDate madeOn, Map<String, List<Object[]>> rows) {
    }

    /** A table of the store and how its rows are told to belong to a sheet. */
    private record Table(String name, List<String> columns, String owner) {
    }

    private static final Map<String, List<Snapshot>> SNAPSHOTS = new ConcurrentHashMap<>();
    private static final Map<String, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    /** What the scratch database holds for each sheet now: snapshot id and date. */
    private static final Map<String, String> LOADED = new ConcurrentHashMap<>();
    private static volatile List<Table> tables;
    private static long nextId = 1;

    /** The as-of date the request carries (query parameter or header); null when none. */
    static LocalDate of(Context ctx) {
        String v = ctx.queryParam("asof");
        if (v == null || v.isBlank()) {
            v = ctx.header(HEADER);
        }
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(v.trim());
        } catch (DateTimeParseException e) {
            throw new io.javalin.http.BadRequestResponse("The as-of date must be a date (YYYY-MM-DD)");
        }
    }

    /** Whether this thread answers a read of a preview (the sheet's current rows with another today). */
    private static final ThreadLocal<Boolean> PREVIEWING = ThreadLocal.withInitial(() -> false);

    /**
     * The preview date a read carries (the {@code preview} query parameter): the screen of a user previewing the
     * sheet's current records as if that date were its today; null when none (or while an as-of date is shown).
     */
    static LocalDate previewOf(Context ctx) {
        if (of(ctx) != null) {
            return null;
        }
        String v = ctx.queryParam("preview");
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(v.trim());
        } catch (DateTimeParseException e) {
            throw new io.javalin.http.BadRequestResponse("The preview date must be a date (YYYY-MM-DD)");
        }
    }

    /** Whether this thread's reads go to a preview of the sheet's current rows (not a past as-of view). */
    static boolean previewing() {
        return Database.usingScratch() && PREVIEWING.get();
    }

    /** Before every request: a change made from a screen viewing an as-of date is refused (409). */
    static void refuseChange(Context ctx) {
        if (!"POST".equals(ctx.method().name()) || ctx.header(HEADER) == null || ctx.header(HEADER).isBlank()) {
            return;
        }
        String path = ctx.path();
        if (path.equals("/api/signin") || path.equals("/api/sheets/load") || path.equals("/api/users/locale") || path.equals("/api/users/columns")) {
            return;
        }
        throw new ConflictResponse("Nothing can be changed while the sheet is shown as of a date");
    }

    /** Before every request: a read of a sheet as of a date is answered from the scratch database. */
    static void enter(Context ctx) throws SQLException {
        Database.useScratch(false);
        PREVIEWING.set(false);
        if (!"GET".equals(ctx.method().name())) {
            return;
        }
        LocalDate asof = of(ctx);
        LocalDate preview = asof == null ? previewOf(ctx) : null;
        String path = ctx.path();
        if ((asof == null && preview == null) || !path.startsWith("/api/sheets/")) {
            return;
        }
        String[] parts = path.split("/");
        if (parts.length < 4) {
            return;
        }
        String sheet = java.net.URLDecoder.decode(parts[3], java.nio.charset.StandardCharsets.UTF_8);
        ReentrantLock lock = LOCKS.computeIfAbsent(sheet, k -> new ReentrantLock());
        lock.lock();
        try {
            if (asof != null) {
                load(sheet, asof);
            } else {
                loadPreview(sheet, preview);
            }
        } catch (RuntimeException | SQLException e) {
            lock.unlock();
            throw e;
        }
        Database.useScratch(true);
        PREVIEWING.set(asof == null);
        Audit.mute(true);
    }

    /** After every request: back to the store itself. */
    static void leave(Context ctx) {
        Database.useScratch(false);
        PREVIEWING.set(false);
        Audit.mute(false);
        for (ReentrantLock lock : LOCKS.values()) {
            while (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /** The sheet's today and whether it is archived, as of {@code asof}. */
    static Map<String, Object> sheet(String sheet, LocalDate asof) throws SQLException {
        ReentrantLock lock = LOCKS.computeIfAbsent(sheet, k -> new ReentrantLock());
        lock.lock();
        try {
            load(sheet, asof);
            try (Connection c = Database.scratch().getConnection()) {
                return Map.of("id", sheet, "today", asof.toString(), "archived", SheetController.archived(c, sheet),
                        "asof", asof.toString());
            }
        } finally {
            lock.unlock();
        }
    }

    /** A read made on a connection to {@code sheet} as it stood at the end of {@code asof}. */
    @FunctionalInterface
    interface Read<T> {
        T on(Connection c) throws SQLException;
    }

    /**
     * Reads {@code sheet} as it stood at the end of {@code asof}, with that date as its today: the sheet is put into
     * the scratch database and {@code read} runs on it, with this thread's reads sent there (as for an as-of request).
     */
    static <T> T read(String sheet, LocalDate asof, Read<T> read) throws SQLException {
        ReentrantLock lock = LOCKS.computeIfAbsent(sheet, k -> new ReentrantLock());
        boolean scratch = Database.usingScratch();
        lock.lock();
        try {
            load(sheet, asof);
            Database.useScratch(true);
            try (Connection c = Database.scratch().getConnection()) {
                return read.on(c);
            }
        } finally {
            Database.useScratch(scratch);
            lock.unlock();
        }
    }

    /**
     * Reads {@code sheet}'s current rows with {@code preview} as its today: the sheet is put into the scratch database
     * and {@code read} runs on it, with this thread's reads sent there (as for a preview request).
     */
    static <T> T readPreview(String sheet, LocalDate preview, Read<T> read) throws SQLException {
        ReentrantLock lock = LOCKS.computeIfAbsent(sheet, k -> new ReentrantLock());
        boolean scratch = Database.usingScratch();
        boolean previewing = PREVIEWING.get();
        lock.lock();
        try {
            loadPreview(sheet, preview);
            Database.useScratch(true);
            PREVIEWING.set(true);
            try (Connection c = Database.scratch().getConnection()) {
                return read.on(c);
            }
        } finally {
            Database.useScratch(scratch);
            PREVIEWING.set(previewing);
            lock.unlock();
        }
    }

    /**
     * After every request: a change that went through on a sheet is kept as a snapshot of the sheet, made
     * on its today now.
     */
    static void record(Context ctx) throws SQLException {
        if (!"POST".equals(ctx.method().name()) || ctx.statusCode() < 200 || ctx.statusCode() >= 300) {
            return;
        }
        String path = ctx.path();
        if (path.equals("/api/signin") || path.equals("/api/sheets/load")) {
            return;
        }
        Map<?, ?> body;
        try {
            body = ctx.bodyAsClass(Map.class);
        } catch (RuntimeException e) {
            return;
        }
        if (body == null) {
            return;
        }
        Object sheet = body.get("sheet");
        if (sheet == null) {
            sheet = body.get("id");
        }
        if (sheet instanceof String s && !s.isBlank()) {
            snapshot(s.trim());
        }
    }

    static void snapshot(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today;
            try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return;
                    }
                    today = rs.getDate(1).toLocalDate();
                }
            }
            Map<String, List<Object[]>> rows = rows(c, sheet);
            synchronized (AsOfView.class) {
                List<Snapshot> list = SNAPSHOTS.computeIfAbsent(sheet, k -> new ArrayList<>());
                // Only the last change made on a day counts for that day.
                if (!list.isEmpty() && list.get(list.size() - 1).madeOn().equals(today)) {
                    list.remove(list.size() - 1);
                }
                list.add(new Snapshot(nextId++, today, rows));
            }
        }
    }

    /** Every row the store holds for the sheet now, table by table. */
    private static Map<String, List<Object[]>> rows(Connection c, String sheet) throws SQLException {
        Map<String, List<Object[]>> rows = new LinkedHashMap<>();
        {
            for (Table t : tables(c)) {
                List<Object[]> list = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT " + String.join(", ", t.columns()) + " FROM " + t.name() + " WHERE " + t.owner())) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            Object[] row = new Object[t.columns().size()];
                            for (int i = 0; i < row.length; i++) {
                                row[i] = rs.getObject(i + 1);
                            }
                            list.add(row);
                        }
                    }
                }
                rows.put(t.name(), list);
            }
        }
        return rows;
    }

    /**
     * Puts the sheet's current rows into the scratch database, with {@code preview} as its today. The store moves
     * with every change, so they are copied afresh for every read.
     */
    private static void loadPreview(String sheet, LocalDate preview) throws SQLException {
        Map<String, List<Object[]>> rows;
        try (Connection c = Database.store().getConnection()) {
            rows = rows(c, sheet);
        }
        LOADED.remove(sheet);
        fill(sheet, rows.getOrDefault("\"SHEET\"", List.of()).isEmpty() ? null : rows, preview);
    }

    /** Puts the sheet as of {@code asof} into the scratch database, unless it holds it already. */
    private static void load(String sheet, LocalDate asof) throws SQLException {
        Snapshot snap = null;
        synchronized (AsOfView.class) {
            for (Snapshot s : SNAPSHOTS.getOrDefault(sheet, List.of())) {
                if (!s.madeOn().isAfter(asof)) {
                    snap = s;
                }
            }
        }
        String key = (snap == null ? "none" : String.valueOf(snap.id())) + "@" + asof;
        if (key.equals(LOADED.get(sheet))) {
            return;
        }
        LOADED.remove(sheet);
        fill(sheet, snap == null ? null : snap.rows(), asof);
        LOADED.put(sheet, key);
    }

    /** Puts {@code rows} (null: the sheet as first loaded) into the scratch database as the sheet, with {@code today}. */
    private static void fill(String sheet, Map<String, List<Object[]>> snapRows, LocalDate asof) throws SQLException {
        String createdBy = "";
        try (Connection c = Database.store().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT created_by FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    createdBy = rs.getString(1);
                }
            }
        }
        try (Connection c = Database.scratch().getConnection()) {
            c.setAutoCommit(false);
            try {
                List<Table> all = tables(c);
                // Rows owned through another table first, while that table still tells them apart.
                for (int pass = 0; pass < 2; pass++) {
                    for (Table t : all) {
                        boolean direct = t.owner().startsWith("sheet_id") || t.owner().startsWith("id ");
                        if (direct == (pass == 1)) {
                            try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + t.name() + " WHERE " + t.owner())) {
                                ps.setString(1, sheet);
                                ps.executeUpdate();
                            }
                        }
                    }
                }
                if (snapRows == null) {
                    try (PreparedStatement ps = c.prepareStatement("INSERT INTO sheet (id, created_by) VALUES (?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, createdBy);
                        ps.executeUpdate();
                    }
                } else {
                    for (Table t : all) {
                        List<Object[]> rows = snapRows.getOrDefault(t.name(), List.of());
                        if (rows.isEmpty()) {
                            continue;
                        }
                        String marks = String.join(", ", java.util.Collections.nCopies(t.columns().size(), "?"));
                        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + t.name() + " ("
                                + String.join(", ", t.columns()) + ") VALUES (" + marks + ")")) {
                            for (Object[] row : rows) {
                                for (int i = 0; i < row.length; i++) {
                                    ps.setObject(i + 1, row[i]);
                                }
                                ps.addBatch();
                            }
                            ps.executeBatch();
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(asof));
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The store's tables, with their stored (not generated) columns and how a sheet's rows are found. */
    private static List<Table> tables(Connection c) throws SQLException {
        List<Table> known = tables;
        if (known != null) {
            return known;
        }
        Map<String, List<String>> columns = new LinkedHashMap<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT TABLE_NAME, COLUMN_NAME, GENERATION_EXPRESSION FROM INFORMATION_SCHEMA.COLUMNS"
                        + " WHERE TABLE_SCHEMA = 'PUBLIC' ORDER BY TABLE_NAME, ORDINAL_POSITION")) {
            while (rs.next()) {
                String table = rs.getString(1);
                List<String> list = columns.computeIfAbsent(table, k -> new ArrayList<>());
                if (rs.getString(3) == null) {
                    list.add(rs.getString(2));
                }
            }
        }
        List<Table> found = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : columns.entrySet()) {
            String name = e.getKey();
            List<String> cols = e.getValue();
            if (name.equalsIgnoreCase("flyway_schema_history")) {
                continue;
            }
            String owner;
            if (name.equalsIgnoreCase("SHEET")) {
                owner = "id = ?";
            } else if (has(cols, "SHEET_ID")) {
                owner = "sheet_id = ?";
            } else if (has(cols, "CLAIM_ID")) {
                owner = "claim_id IN (SELECT id FROM claim WHERE sheet_id = ?)";
            } else if (has(cols, "PERSON_ID")) {
                owner = "person_id IN (SELECT id FROM person WHERE sheet_id = ?)";
            } else if (has(cols, "PERIOD_ID")) {
                owner = "period_id IN (SELECT id FROM period WHERE sheet_id = ?)";
            } else {
                continue; // belongs to no sheet
            }
            found.add(new Table('"' + name + '"', cols.stream().map(col -> '"' + col + '"').toList(), owner));
        }
        tables = List.copyOf(found);
        return tables;
    }

    private static boolean has(List<String> columns, String name) {
        return columns.stream().anyMatch(c -> c.equalsIgnoreCase(name));
    }
}
