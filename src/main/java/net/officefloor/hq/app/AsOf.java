package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * The as-of view: a signed-in user's screen may show a sheet as it stood at the end of a date. The
 * SPA then sends that date on every request ({@link #HEADER}); every read of the sheet is answered
 * from the sheet as {@link History#restore} rebuilds it for that date (with the date as the sheet's
 * today), its ancestors (see {@link Parents}) rebuilt for that date too, and every change is refused,
 * writing nothing.
 *
 * <p>A read handler obtains its connection with {@link #connection(Context, String)} in place of
 * {@code Database.dataSource().getConnection()}: without an as-of date it is that plain connection;
 * with one, the sheet is restored in a transaction that is rolled back when the connection is closed.
 */
final class AsOf {

    /** The as-of date (YYYY-MM-DD) the SPA sends on every request while one is set. */
    static final String HEADER = "X-As-Of";

    private AsOf() {
    }

    /**
     * The preview date (YYYY-MM-DD) the SPA sends on every request while its user has one set: every
     * read is answered over the sheet's current records as if the sheet's today were that date (its
     * {@code today} moved there in a transaction rolled back at close, so nothing that a change of
     * today does happens); every change still uses the sheet's real today.
     */
    static final String PREVIEW_HEADER = "X-Preview-Date";

    /** The preview date the request carries; null when none is set. */
    static LocalDate preview(Context ctx) {
        String text = ctx.header(PREVIEW_HEADER);
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A preview date is a date as YYYY-MM-DD");
        }
    }

    /** Moves the sheet's today to the preview date within the (rolled back) read transaction. */
    private static void previewOn(Connection c, String sheet, LocalDate preview) throws SQLException {
        try (java.sql.PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
            ps.setDate(1, java.sql.Date.valueOf(preview));
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
    }

    /** The as-of date the request carries; null when none is set. */
    static LocalDate of(Context ctx) {
        String text = ctx.header(HEADER);
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("An as-of date is a date as YYYY-MM-DD");
        }
    }

    /**
     * A connection to read the sheet through: the store as it is now, or, when the request carries
     * an as-of date, the sheet as it stood then. Close it (try-with-resources) as usual.
     */
    static Connection connection(Context ctx, String sheet) throws SQLException {
        LocalDate asOf = of(ctx);
        LocalDate preview = preview(ctx);
        if (asOf == null && preview == null) {
            return Database.dataSource().getConnection();
        }
        if (asOf != null) {
            Connection c = restored(sheet, asOf);
            if (preview != null) {
                try {
                    previewOn(c, sheet, preview);
                } catch (SQLException | RuntimeException e) {
                    c.close();
                    throw e;
                }
            }
            return c;
        }
        Connection c = Database.dataSource().getConnection();
        try {
            c.setAutoCommit(false);
            previewOn(c, sheet, preview);
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            c.setAutoCommit(true);
            c.close();
            throw e;
        }
        return view(c);
    }

    /**
     * A connection to read the sheet through as it stood at the end of {@code asOf} (with that date as
     * its today), as the as-of view shows it; nothing made through it is ever committed. Close it
     * (try-with-resources) as usual.
     */
    static Connection restored(String sheet, LocalDate asOf) throws SQLException {
        Connection c = Database.dataSource().getConnection();
        try {
            c.setAutoCommit(false);
            History.restore(c, sheet, asOf);
            // the rates a grade takes from the sheet's ancestors are theirs as they stood then too
            for (String ancestor : Parents.rateChain(c, sheet)) {
                History.restore(c, ancestor, asOf);
            }
            // a snapshot is taken as the sheet's today moves off its day onto another: one for the
            // as-of date or later, or one taken by a move onto a later day, had not been taken by the
            // end of it (the view is rolled back, so nothing is lost)
            try (java.sql.PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM person_snapshot WHERE sheet_id = ? AND (taken_for >= ? OR taken_on > ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(asOf));
                ps.setDate(3, java.sql.Date.valueOf(asOf));
                ps.executeUpdate();
            }
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            c.setAutoCommit(true);
            c.close();
            throw e;
        }
        return view(c);
    }

    /**
     * A connection to read the sheet's whole tree through (see {@link ConsolidatedController}): the
     * store as it is now, or, when the request carries an as-of date, every sheet of the tree (the
     * sheet, its descendants and their ancestors) as it stood at the end of that date, with that date
     * as each sheet's today. Close it (try-with-resources) as usual.
     */
    static Connection treeConnection(Context ctx, String sheet) throws SQLException {
        LocalDate asOf = of(ctx);
        LocalDate preview = preview(ctx);
        Connection c = Database.dataSource().getConnection();
        if (asOf == null && preview == null) {
            return c;
        }
        try {
            c.setAutoCommit(false);
            if (asOf == null) {
                previewOn(c, sheet, preview);
                return view(c);
            }
            java.util.Set<String> restored = new java.util.HashSet<>();
            java.util.List<String> sheets = new java.util.ArrayList<>();
            sheets.add(sheet);
            sheets.addAll(ConsolidatedController.descendantsOf(c, sheet));
            for (String at : sheets) {
                if (restored.add(at)) {
                    History.restore(c, at, asOf);
                }
                // the rates a grade takes from the sheet's ancestors are theirs as they stood then too
                for (String ancestor : Parents.rateChain(c, at)) {
                    if (restored.add(ancestor)) {
                        History.restore(c, ancestor, asOf);
                    }
                }
            }
            if (preview != null) {
                previewOn(c, sheet, preview);
            }
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            c.setAutoCommit(true);
            c.close();
            throw e;
        }
        return view(c);
    }

    /** The restored connection: nothing made through it is ever committed; closing it rolls back. */
    private static Connection view(Connection c) {
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "close":
                    try {
                        c.rollback();
                        c.setAutoCommit(true);
                    } finally {
                        c.close();
                    }
                    return null;
                case "commit":
                case "setAutoCommit":
                    return null; // the view stays one transaction, rolled back at close
                default:
                    try {
                        return method.invoke(c, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
            }
        };
        return (Connection) Proxy.newProxyInstance(AsOf.class.getClassLoader(), new Class<?>[] {Connection.class},
                handler);
    }

    /**
     * Before every change to a sheet: while an as-of date is set the screen shows the past, so every
     * form submission or action is refused, writing nothing. Loading a sheet is not a change; the
     * bulk status changes go through with every selected claim refused (see ClaimController).
     */
    static void refuseChange(Context ctx) {
        String method = ctx.method().name();
        if (method.equals("GET") || method.equals("HEAD") || method.equals("OPTIONS")) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.endsWith("/claims-open") || path.endsWith("/claims-settle")
                || path.endsWith("/people/grade") || path.endsWith("/people/retire") || path.endsWith("/people/hold") || path.endsWith("/rates/preview")
                || path.endsWith("/plans/generate")) {
            return;
        }
        if (of(ctx) != null) {
            throw new ConflictResponse("The sheet is shown as of a date: it can not be changed");
        }
    }
}
