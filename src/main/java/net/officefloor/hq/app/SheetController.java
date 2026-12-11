package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;

/**
 * Sheets: a sheet is chosen by its id. Loading an id that was never used starts an empty sheet;
 * loading it again re-reads what the store holds for it.
 */
public final class SheetController {

    /** The signed-in user's name, sent by the SPA on every request. */
    public static final String USER_HEADER = "X-User";

    private SheetController() {
    }

    /** The sheet as the screen shows it. */
    public record Sheet(String id) {
    }

    /** POST /api/sheets/{id}/load — load (creating when new) the sheet with this id. */
    public static void load(Context ctx) throws SQLException {
        String user = user(ctx);
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO sheet (id, created_by) "
                             + "SELECT ?, ? WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setString(3, id);
            ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException alreadyStarted) {
            // Another user started the same sheet at the same moment: it exists now, as wanted.
        }
        ctx.json(new Sheet(id));
    }

    /** The signed-in user's name; a request without one is refused. */
    static String user(Context ctx) {
        String user = ctx.header(USER_HEADER);
        if (user == null || user.isBlank()) {
            throw new BadRequestResponse("Sign in first");
        }
        return user.trim();
    }
}
