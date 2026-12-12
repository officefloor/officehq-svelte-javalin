package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The as-of view: a signed-in user's screen showing a sheet as it stood at the end of a past date.
 * The screen sends its as-of date (yyyy-mm-dd) on every request in the {@value #HEADER} header; other
 * users' screens send none and are unaffected. While it is set, every change is refused (409) and
 * nothing is written, and every read is served from the sheet as restored by
 * {@link SheetHistory#view} on a connection that is rolled back once the reply is made.
 */
public final class AsOfController {

    public static final String HEADER = "X-As-Of";

    /**
     * The preview date (yyyy-mm-dd) a screen sends on every request while one is set: its reads are
     * worked out as if the sheet's today were that date, over the sheet's current records (served on
     * a connection where only the sheet's today is moved, rolled back once the reply is made — so
     * none of what a change of today does happens). Changes are unaffected: they use the real today.
     */
    public static final String PREVIEW_HEADER = "X-Preview";

    private static final String LOCK = "asof-lock";

    /** One view of a sheet restored at a time, so views never wait on each other's rows. */
    private static final ConcurrentHashMap<String, ReentrantLock> SHEETS = new ConcurrentHashMap<>();

    private AsOfController() {
    }

    /** The lock held while the sheet is restored to a past date on a connection, then rolled back. */
    static ReentrantLock lock(String sheet) {
        return SHEETS.computeIfAbsent(sheet, k -> new ReentrantLock());
    }

    /** The request's as-of date, or null when its screen shows the sheet as it stands. */
    static LocalDate asOf(Context ctx) {
        String raw = ctx.header(HEADER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The as-of date must be yyyy-mm-dd");
        }
    }

    /** The request's preview date, or null when its screen shows the sheet for its real today. */
    static LocalDate preview(Context ctx) {
        String raw = ctx.header(PREVIEW_HEADER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The preview date must be yyyy-mm-dd");
        }
    }

    /**
     * Before every sheet request: with an as-of date, a change is refused (loading the sheet is not a
     * change), and a read is served from the sheet as it stood then.
     */
    public static void before(Context ctx) throws SQLException {
        LocalDate asOf = asOf(ctx);
        LocalDate preview = preview(ctx);
        if (asOf == null && preview == null) {
            return;
        }
        if (asOf != null && "POST".equals(ctx.method().name())) {
            if (ctx.path().endsWith("/load")) {
                return;
            }
            throw new ConflictResponse("Nothing can be changed while the sheet is shown as of a date");
        }
        if (!"GET".equals(ctx.method().name())) {
            return;
        }
        String sheet = ctx.pathParam("id").trim();
        ReentrantLock lock = lock(sheet);
        lock.lock();
        Connection c = null;
        try {
            c = Database.pooled();
            c.setAutoCommit(false);
            boolean consolidated = ctx.path().endsWith("/descendants/totals");
            if (asOf != null) {
                SheetHistory.view(c, sheet, asOf);
                // The rates the sheet takes from its parent (and source) sheets are theirs as of the same date.
                for (String ancestor : RateController.rateSheets(c, sheet)) {
                    SheetHistory.view(c, ancestor, asOf);
                }
                // The consolidated figures take the sheet's descendants as of the same date too.
                if (consolidated) {
                    for (String descendant : SheetController.descendants(c, sheet)) {
                        SheetHistory.view(c, descendant, asOf);
                    }
                }
            }
            if (preview != null) {
                // Only the today moves: nothing a change of today does (snapshots, scores,
                // auto-closing) is run, and the move is rolled back after the reply.
                previewToday(c, sheet, preview);
                if (consolidated) {
                    for (String descendant : SheetController.descendants(c, sheet)) {
                        previewToday(c, descendant, preview);
                    }
                }
            }
            Database.beginView(c);
            ctx.attribute(LOCK, lock);
        } catch (SQLException | RuntimeException e) {
            if (c != null) {
                c.rollback();
                c.close();
            }
            lock.unlock();
            throw e;
        }
    }

    private static void previewToday(Connection c, String sheet, LocalDate date) throws SQLException {
        try (java.sql.PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
            ps.setDate(1, java.sql.Date.valueOf(date));
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
    }

    /** After every request: a view served is rolled back, leaving the store as it was. */
    public static void after(Context ctx) throws SQLException {
        Connection c = Database.endView();
        ReentrantLock lock = ctx.attribute(LOCK);
        try {
            if (c != null) {
                try {
                    c.rollback();
                } finally {
                    c.close();
                }
            }
        } finally {
            if (lock != null && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Runs {@code work} on the sheet as the as-of view restores it at the end of {@code date} (its
     * rates' sheets as of the same date too), on a connection of its own that is rolled back
     * afterwards, so nothing restored is kept. Call it outside any transaction on the sheet.
     */
    static <T> T at(String sheet, LocalDate date, Database.Work<T> work) throws SQLException {
        ReentrantLock lock = lock(sheet);
        lock.lock();
        try (Connection c = Database.pooled()) {
            c.setAutoCommit(false);
            try {
                SheetHistory.view(c, sheet, date);
                for (String ancestor : RateController.rateSheets(c, sheet)) {
                    SheetHistory.view(c, ancestor, date);
                }
                return work.run(c);
            } finally {
                c.rollback();
            }
        } finally {
            lock.unlock();
        }
    }
}
