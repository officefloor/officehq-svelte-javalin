package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * The preview date: a signed-in user's screen may show the sheet's current records as if its today
 * were another date, sent by the screen in the {@code X-Preview} header on every request. Only reads
 * ({@link Database#read}) take it: the sheet's today is set to the date inside a transaction that is
 * then rolled back, so nothing a change of today does (snapshots, scores, auto-closing) happens. Every
 * change ignores it and goes by the sheet's real today. An as-of date, when also set, wins.
 */
final class PreviewView {

    static final String HEADER = "X-Preview";

    private PreviewView() {
    }

    /** The preview date the screen sent; null when none. Refused (400) when not a date. */
    static LocalDate date(Context ctx) {
        String raw = ctx.header(HEADER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the preview date must be a date (yyyy-mm-dd)");
        }
    }

    /** On this connection (in a transaction the caller rolls back), make the date the sheet's today. */
    static void apply(Connection c, String sheet, LocalDate date) throws SQLException {
        UndoTrigger.REWINDING.set(true);
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setString(2, sheet);
            ps.executeUpdate();
        } finally {
            UndoTrigger.REWINDING.set(false);
        }
    }
}
