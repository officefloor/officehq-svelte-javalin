package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The as-of view: a signed-in user's screen may show the sheet as it stood at the end of a date.
 * The screen sends the date in the {@value #HEADER} header with every request while it is set.
 * <ul>
 * <li>A read made through {@link #view(Handler)} is answered by the app's own code on a copy of the
 * sheet as it stood then, with the date standing in for the sheet's today: the last {@link Snapshot}
 * taken at the end of a today on or before it (an empty sheet when there is none), or the sheet as it
 * is now when the date is on or after the sheet's today. The copy lives in a schema of its own for
 * the one request ({@link Database#within}) and is dropped once the request is answered.</li>
 * <li>A change made through {@link #guard(Handler)} is refused before it reads or writes anything.</li>
 * </ul>
 */
public final class AsOf {

    static final String HEADER = "X-As-Of";
    /** The preview date a screen shows its figures at: a read's figures as if it were the sheet's today. */
    static final String PREVIEW_HEADER = "X-Preview";
    static final String REFUSAL = "The sheet is shown as of a date: clear the as-of date to change anything.";

    private static final AtomicLong NEXT = new AtomicLong();

    /** H2 takes its schema lock for each DDL statement: copies are made and dropped one at a time. */
    private static final Object DDL = new Object();

    private AsOf() {
    }

    /** The as-of date the screen sent, or null when it shows the sheet as it is now. */
    static LocalDate requested(Context ctx) {
        String raw = ctx.header(HEADER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the as-of date as YYYY-MM-DD.");
        }
    }

    /**
     * The preview date the screen sent (null when none, and while it shows the sheet as of a date):
     * its figures are worked out as if the sheet's today were that date, over the sheet's current
     * records. A change ignores it: it always uses the sheet's real today.
     */
    static LocalDate preview(Context ctx) {
        if (requested(ctx) != null) {
            return null;
        }
        String raw = ctx.header(PREVIEW_HEADER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the preview date as YYYY-MM-DD.");
        }
    }

    /**
     * The sheet's figures over its current records, worked out as if its today were {@code date}, on
     * a copy made for the call and dropped after it: nothing a change of today does happens.
     */
    static Rollup.Snapshot previewSnapshot(String sheet, LocalDate date) throws SQLException {
        String schema;
        synchronized (DDL) {
            schema = copy(sheet, date, true);
        }
        Rollup.Snapshot[] out = new Rollup.Snapshot[1];
        try {
            Database.within(schema, () -> out[0] = Rollup.snapshot(sheet));
        } catch (SQLException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            drop(schema);
        }
        return out[0];
    }

    /** Wraps a change: refused while the screen shows the sheet as of a date. */
    public static Handler guard(Handler handler) {
        return ctx -> {
            if (requested(ctx) != null) {
                throw new BadRequestResponse(REFUSAL);
            }
            handler.handle(ctx);
        };
    }

    /** Wraps a read of the sheet named by the {@code id} path parameter: answered as of the date sent. */
    public static Handler view(Handler handler) {
        return ctx -> {
            LocalDate date = requested(ctx);
            if (date == null) {
                handler.handle(ctx);
                return;
            }
            String sheet = ctx.pathParam("id").trim();
            String schema = build(sheet, date);
            try {
                Database.within(schema, () -> handler.handle(ctx));
            } finally {
                drop(schema);
            }
        };
    }

    /**
     * The sheet's figures as it stood at the end of {@code date}, with the date as its today, worked
     * out on a copy made for the call and dropped after it. Call it reading the app's own schema.
     */
    static Rollup.Snapshot snapshot(String sheet, LocalDate date) throws SQLException {
        String schema = build(sheet, date);
        Rollup.Snapshot[] out = new Rollup.Snapshot[1];
        try {
            Database.within(schema, () -> out[0] = Rollup.snapshot(sheet));
        } catch (SQLException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            drop(schema);
        }
        return out[0];
    }

    /** Work read from a copy of the sheet as of a date ({@link #at}). */
    @FunctionalInterface
    interface Reading<T> {
        T read(Connection c) throws SQLException;
    }

    /**
     * Reads the sheet as it stood at the end of {@code date}, with the date as its today, by the app's
     * own code on a copy made for the call and dropped after it. Call it reading the app's own schema.
     */
    static <T> T at(String sheet, LocalDate date, Reading<T> work) throws SQLException {
        String schema = build(sheet, date);
        Object[] out = new Object[1];
        try {
            Database.within(schema, () -> {
                try (Connection c = Database.dataSource().getConnection()) {
                    out[0] = work.read(c);
                }
            });
        } catch (SQLException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            drop(schema);
        }
        @SuppressWarnings("unchecked")
        T result = (T) out[0];
        return result;
    }

    /** Copies the sheet as it stood at the end of {@code date} into a new schema; returns its name. */
    private static String build(String sheet, LocalDate date) throws SQLException {
        synchronized (DDL) {
            return copy(sheet, date, false);
        }
    }

    /** {@code current}: the sheet's records as they are now, whatever the date (a preview). */
    private static String copy(String sheet, LocalDate date, boolean current) throws SQLException {
        String schema = "ASOF_" + NEXT.incrementAndGet();
        String literal = "'" + sheet.replace("'", "''") + "'";
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        today = rs.getDate(1).toLocalDate();
                    }
                }
            }
            // Where the sheet as of the date is: now, a snapshot, or nowhere (an empty sheet).
            String source = current || (today != null && !date.isBefore(today)) ? "PUBLIC" : Snapshot.asOf(c, sheet, date);
            try (Statement st = c.createStatement()) {
                st.execute("CREATE SCHEMA " + schema);
                for (String[] t : Snapshot.tables(c)) {
                    String name = t[0];
                    String from = source == null ? "PUBLIC" : source;
                    String filter;
                    if (source == null) {
                        filter = "FALSE";
                    } else if (!source.equals("PUBLIC")) {
                        filter = "TRUE"; // a snapshot holds the sheet's rows only
                    } else {
                        filter = switch (t[1]) {
                            case "SHEET_ID" -> "sheet_id = " + literal;
                            case "SHEET" -> "id = " + literal;
                            case "PERSON_ID" -> "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = " + literal + ")";
                            case "PERIOD_ID" -> "period_id IN (SELECT id FROM PUBLIC.period WHERE sheet_id = " + literal + ")";
                            default -> "FALSE";
                        };
                    }
                    st.execute("CREATE TABLE " + schema + "." + name + " AS SELECT * FROM " + from + "." + name
                            + " WHERE " + filter);
                }
            }
            if (source == null) {
                insertFreshSheet(c, schema, sheet);
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + schema + ".sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
        } catch (SQLException | RuntimeException e) {
            dropNow(schema);
            throw e;
        }
        return schema;
    }

    /** A sheet row as a sheet starts out (every column at its default), in the copy. */
    private static void insertFreshSheet(Connection c, String schema, String sheet) throws SQLException {
        String probe = "\u0001asof-" + UUID.randomUUID();
        Object[] values;
        String[] columns;
        c.setAutoCommit(false);
        try {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO PUBLIC.sheet (id) VALUES (?)")) {
                ps.setString(1, probe);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM PUBLIC.sheet WHERE id = ?")) {
                ps.setString(1, probe);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    ResultSetMetaData md = rs.getMetaData();
                    columns = new String[md.getColumnCount()];
                    values = new Object[columns.length];
                    for (int i = 0; i < columns.length; i++) {
                        columns[i] = md.getColumnName(i + 1);
                        values[i] = rs.getObject(i + 1);
                    }
                }
            }
        } finally {
            c.rollback();
            c.setAutoCommit(true);
        }
        StringBuilder sql = new StringBuilder("INSERT INTO " + schema + ".sheet (");
        StringBuilder marks = new StringBuilder();
        for (int i = 0; i < columns.length; i++) {
            sql.append(i == 0 ? "" : ", ").append('"').append(columns[i]).append('"');
            marks.append(i == 0 ? "?" : ", ?");
        }
        sql.append(") VALUES (").append(marks).append(')');
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            for (int i = 0; i < columns.length; i++) {
                ps.setObject(i + 1, columns[i].equalsIgnoreCase("ID") ? sheet : values[i]);
            }
            ps.executeUpdate();
        }
    }

    private static void drop(String schema) {
        synchronized (DDL) {
            dropNow(schema);
        }
    }

    private static void dropNow(String schema) {
        try (Connection c = Database.dataSource().getConnection(); Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        } catch (SQLException e) {
            // the copy is only ever read by the request it was made for
        }
    }
}
