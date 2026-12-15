package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/** Sign-in (a name, no password) and loading a sheet by id. */
public final class SessionController {

    private SessionController() {
    }

    record SignIn(String name) {
    }

    record LoadSheet(String id, String user) {
    }

    /** POST /api/signin {name} -> {name}. */
    public static void signIn(Context ctx) {
        String name = trimmed(ctx.bodyAsClass(SignIn.class).name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        ctx.json(Map.of("name", name));
    }

    /** POST /api/sheets/load {id, user} -> {id, today, archived}; a sheet never loaded before starts empty. */
    public static void loadSheet(Context ctx) throws SQLException {
        LoadSheet body = ctx.bodyAsClass(LoadSheet.class);
        String id = trimmed(body.id());
        String user = trimmed(body.user());
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sheet (id, created_by) "
                                + "SELECT ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setString(3, id);
            ps.executeUpdate();
        }
        java.time.LocalDate asof = AsOfView.of(ctx);
        if (asof != null) {
            // A screen viewing the sheet as of a date sees that date as its today.
            ctx.json(AsOfView.sheet(id, asof));
            return;
        }
        ctx.json(Map.of("id", id, "today", SheetController.today(id).toString(), "archived", SheetController.archived(id)));
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
