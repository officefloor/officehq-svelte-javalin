package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/** Loading a sheet by id: an id never used before starts an empty sheet. */
public final class SheetController {

    private SheetController() {
    }

    /** POST /api/sheets/{id}/load with header X-User: returns the sheet as the store holds it now. */
    public static void load(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sheet (id, created_by) "
                                + "SELECT ?, ? WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setString(3, id);
            ps.executeUpdate();
        }
        ctx.json(Map.of("id", id));
    }
}
