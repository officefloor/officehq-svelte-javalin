package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/** Sheets: loading an id that was never used starts an empty sheet. */
public final class SheetController {

    private SheetController() {
    }

    /** POST /api/sheets/{id}/load — opens the sheet, creating it empty when new. */
    public static void load(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("MERGE INTO sheet (id) KEY (id) VALUES (?)")) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
        ctx.json(Map.of("id", id));
    }
}
