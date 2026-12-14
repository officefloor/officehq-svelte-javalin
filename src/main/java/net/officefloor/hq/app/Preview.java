package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HandlerType;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * The preview date of one user's screen: while it is set, every read from that screen works out its
 * figures as if the sheet's today were that date, over the sheet's current records. A change is
 * never previewed: it uses the sheet's real today, and the preview stores, snapshots and audits
 * nothing.
 */
final class Preview {

    private Preview() {
    }

    /** The request header carrying the screen's preview date. */
    static final String HEADER = "X-Preview";

    /** The preview date of the read on this thread; null: none. */
    private static final ThreadLocal<LocalDate> DATE = new ThreadLocal<>();

    /** The preview date the read on this thread is worked out as of; null when there is none. */
    static LocalDate date() {
        return DATE.get();
    }

    /** Before every request on a sheet: a read sent with a preview date is worked out as of it. */
    static void before(Context ctx) {
        DATE.remove();
        if (ctx.method() != HandlerType.GET) {
            return;
        }
        String text = ctx.header(HEADER);
        if (text == null || text.isBlank()) {
            return;
        }
        try {
            DATE.set(LocalDate.parse(text.trim()));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
    }

    /** After every request on a sheet: back to the sheet's real today. */
    static void after(Context ctx) {
        DATE.remove();
    }
}
