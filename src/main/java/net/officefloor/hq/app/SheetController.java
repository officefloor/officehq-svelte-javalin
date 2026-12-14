package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.Map;

/** Loading a sheet by id: an id never used before starts an empty sheet. */
public final class SheetController {

    private SheetController() {
    }

    /** GET /api/sheets/{id} -> {id} (the sheet is created on first load). */
    public static void load(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = ctx.pathParam("id").trim();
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
        } catch (SQLIntegrityConstraintViolationException raced) {
            // Another user created the same sheet at the same moment: it exists, which is all we need.
        }
        ctx.json(Map.of("id", id));
    }
}
