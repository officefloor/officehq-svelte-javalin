package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.UnauthorizedResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/** Sheets: a sheet is loaded by id; an id never used before starts an empty sheet. */
public final class SheetController {

    /** The signed-in user's name, sent by the front end with every request. */
    static final String USER_HEADER = "X-User";

    private SheetController() {
    }

    /** The signed-in user of a request; refuses a request without one. */
    static String user(Context ctx) {
        String user = ctx.header(USER_HEADER);
        if (user == null || user.isBlank()) {
            throw new UnauthorizedResponse("sign in first");
        }
        return user.trim();
    }

    /** POST /api/sheets/{id}/load — load (and, the first time, start) the sheet. */
    public static void load(Context ctx) throws SQLException {
        String user = user(ctx);
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("a sheet id is required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO sheet (id, created_by) KEY (id) "
                                + "SELECT ?, ? WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setString(3, id);
            ps.executeUpdate();
        }
        ctx.json(Map.of("id", id));
    }
}
