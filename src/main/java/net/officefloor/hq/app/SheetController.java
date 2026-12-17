package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/**
 * Sheets: a sheet is chosen by id. Loading an id that was never used starts an empty sheet.
 * The signed-in user is sent in the {@code X-User} header.
 */
public final class SheetController {

    private SheetController() {
    }

    /** POST /api/sheets/{id}/load — load (creating on first use) the sheet with this id. */
    public static void load(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = user(ctx);
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "MERGE INTO sheet (id, created_by) KEY (id) "
                             + "SELECT ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setString(3, id);
            ps.executeUpdate();
        }
        ctx.json(Map.of("id", id));
    }

    /** The signed-in user's name, from the X-User header; refused when missing. */
    static String user(Context ctx) {
        String user = ctx.header("X-User");
        if (user == null || user.isBlank()) {
            throw new BadRequestResponse("sign in first");
        }
        return user.trim();
    }
}
