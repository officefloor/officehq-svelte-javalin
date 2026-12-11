package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The audit viewer: shows the sheet's lines of the audit file, as the file holds them. */
public final class AuditController {

    private AuditController() {
    }

    /**
     * GET /api/sheets/{id}/audit?name= — the sheet's audit lines, newest first; with a name, only the
     * lines about that person, followed by those of each of the sheet's descendants (at any depth),
     * sheets by id, each sheet's lines newest first. When that person was transferred here, the lines about them from the
     * sheet they came from follow, newest first, as that sheet's lines are held.
     */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        String name = ctx.queryParam("name");
        List<String> lines = new ArrayList<>(Audit.read(sheet, name));
        boolean named = name != null && !name.isBlank();
        if (named) {
            try (Connection c = Database.dataSource().getConnection()) {
                for (String child : Parents.descendants(c, sheet)) {
                    lines.addAll(Audit.read(child, name));
                }
            }
        }
        String origin = named ? originOf(sheet, name.strip()) : null;
        if (origin != null) {
            lines.addAll(Audit.read(origin, name));
        }
        ctx.json(lines);
    }

    /** The sheet the person of this name on the sheet came from; null when they were not transferred in. */
    private static String originOf(String sheet, String name) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT origin FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND origin IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }
}
