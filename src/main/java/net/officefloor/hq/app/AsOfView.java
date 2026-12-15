package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.Handler;
import io.javalin.http.HandlerType;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;

/**
 * A signed-in user's screen shown as of a date: the screen sends the date with every request as
 * {@value #HEADER}. A read is answered from the sheet as it stood at the end of that date
 * ({@link SheetHistory#view}), the date standing in for the sheet's today: every connection the
 * handler takes from {@link Database} sees that view. Every change is refused while it is set.
 */
public final class AsOfView {

    /** The request header carrying the screen's as-of date (absent: the sheet as it stands). */
    static final String HEADER = "X-As-Of";

    /**
     * The request header carrying the screen's preview date (absent: none): a read is answered over
     * the sheet's current records with that date standing in for its today ({@link SheetHistory#preview});
     * a change is not affected and uses the sheet's real today.
     */
    static final String PREVIEW_HEADER = "X-Preview";

    /** The schema the current request reads from, or null for the live sheet. */
    private static final ThreadLocal<String> SCHEMA = new ThreadLocal<>();
    /** The as-of date of the request being handled, or null for the live sheet. */
    private static final ThreadLocal<LocalDate> DATE = new ThreadLocal<>();

    private AsOfView() {
    }

    /** The view schema of the request being handled on this thread, or null. */
    static String schema() {
        return SCHEMA.get();
    }

    /** The as-of date of the request being handled on this thread, or null. */
    static LocalDate asOf() {
        return DATE.get();
    }

    /**
     * Sets (or, with null, clears) the as-of date of the work on this thread, for figures worked out
     * on a view taken outside {@link #run} (such as each descendant's, ConsolidatedController).
     */
    static void setAsOf(LocalDate date) {
        if (date == null) {
            DATE.remove();
        } else {
            DATE.set(date);
        }
    }

    /** Before every sheet endpoint: a change asked for while the screen is shown as of a date is refused. */
    public static void refuseChange(Context ctx) {
        if (ctx.method() == HandlerType.GET || ctx.method() == HandlerType.HEAD
                || ctx.method() == HandlerType.OPTIONS) {
            return;
        }
        if (date(ctx) != null) {
            throw new ForbiddenResponse("the sheet is shown as of a date: nothing can be changed");
        }
    }

    /** A read endpoint that answers from the sheet as of the request's as-of date, when it has one. */
    public static Handler wrap(Handler handler) {
        return ctx -> run(ctx, handler);
    }

    /**
     * Runs the handler on the sheet as of the request's as-of date; otherwise, on a read, over the
     * sheet's current records as if its today were the request's preview date; otherwise on the live sheet.
     */
    static void run(Context ctx, Handler handler) throws Exception {
        run(ctx, handler, true);
    }

    /** As {@link #run(Context, Handler)}, the preview date left out when previewing is false. */
    static void run(Context ctx, Handler handler, boolean previewing) throws Exception {
        LocalDate date = date(ctx);
        LocalDate preview = date == null && previewing && isRead(ctx) ? preview(ctx) : null;
        if (date == null && preview == null) {
            handler.handle(ctx);
            return;
        }
        String sheet = ctx.pathParam("id").trim();
        String schema;
        try (Connection c = Database.live().getConnection()) {
            synchronized (Audit.class) {
                schema = date != null ? SheetHistory.view(c, sheet, date) : SheetHistory.preview(c, sheet, preview);
            }
        }
        if (schema == null) {
            handler.handle(ctx); // no such sheet: the handler refuses it
            return;
        }
        SCHEMA.set(schema);
        if (date != null) {
            DATE.set(date);
        }
        try {
            handler.handle(ctx);
        } finally {
            SCHEMA.remove();
            DATE.remove();
            try (Connection c = Database.live().getConnection()) {
                synchronized (Audit.class) { // one schema change at a time: H2 locks its catalogue for each
                    SheetHistory.drop(c, schema);
                }
            }
        }
    }

    private static boolean isRead(Context ctx) {
        return ctx.method() == HandlerType.GET || ctx.method() == HandlerType.HEAD;
    }

    /** The request's preview date (null: none); refused (400) when not a date. */
    static LocalDate preview(Context ctx) {
        String text = ctx.header(PREVIEW_HEADER);
        if (text == null || text.isBlank()) {
            return null;
        }
        LocalDate date = SheetController.parseDate(text);
        if (date == null) {
            throw new BadRequestResponse("the preview date must be a date yyyy-mm-dd");
        }
        return date;
    }

    /** The request's as-of date (null: the sheet as it stands); refused (400) when not a date. */
    static LocalDate date(Context ctx) {
        String text = ctx.header(HEADER);
        if (text == null || text.isBlank()) {
            return null;
        }
        LocalDate date = SheetController.parseDate(text);
        if (date == null) {
            throw new BadRequestResponse("the as-of date must be a date yyyy-mm-dd");
        }
        return date;
    }
}
