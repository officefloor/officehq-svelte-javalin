package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

/** Loading a sheet by id: an id never used before starts an empty sheet. */
public final class SheetController {

    private SheetController() {
    }

    public static void load(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        try (PreparedStatement ins = c.prepareStatement(
                                "MERGE INTO sheet (id, created_by) KEY (id) VALUES (?, ?)")) {
                            ins.setString(1, id);
                            ins.setString(2, user);
                            ins.executeUpdate();
                        }
                    }
                }
            }
        }
        ctx.json(Map.of("id", id));
    }
}
