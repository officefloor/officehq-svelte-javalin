package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/** Sign-in and sheet loading. The signed-in user is sent by the client in the X-User header. */
public final class SheetController {

    private SheetController() {
    }

    /** POST /api/signin {name} — there is no password; the trimmed name is the user. */
    public static void signIn(Context ctx) {
        String name = text(ctx.bodyAsClass(Map.class).get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        ctx.json(Map.of("user", name));
    }

    /** POST /api/sheets/{id}/load — loads a sheet, starting an empty one if never used. */
    public static void load(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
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

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
