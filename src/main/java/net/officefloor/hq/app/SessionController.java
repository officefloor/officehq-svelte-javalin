package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.UnauthorizedResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/** Sign-in (a name, no password) and loading a sheet by id. */
public final class SessionController {

    private static final String USER = "user";

    private SessionController() {
    }

    public record SignIn(String name) {
    }

    /** POST /api/signin — accepts any non-blank name. */
    public static void signIn(Context ctx) throws SQLException {
        SignIn body = ctx.bodyAsClass(SignIn.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        ctx.sessionAttribute(USER, name);
        ctx.json(Map.of("name", name, "locale", LocaleController.of(name), "hidden", ColumnsController.hidden(name)));
    }

    /** The signed-in user of this request's session; refuses (401) when nobody is signed in. */
    public static String user(Context ctx) {
        String user = ctx.sessionAttribute(USER);
        if (user == null || user.isBlank()) {
            throw new UnauthorizedResponse("Sign in first");
        }
        return user;
    }

    /** POST /api/sheets/{id}/load — loads a sheet, starting an empty one if the id is new. */
    public static void loadSheet(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("MERGE INTO sheet (id) KEY (id) VALUES (?)")) {
            ps.setString(1, id);
            ps.executeUpdate();
            ctx.json(Map.of("id", id, "today", SheetController.today(c, id).toString(),
                    "archived", SheetController.archived(c, id), "lastBatch", lastBatch(ctx, id)));
        }
    }

    /** The sheet's last settle batch: with an as-of date, as it stood at the end of that date. */
    private static int lastBatch(Context ctx, String id) throws SQLException {
        java.time.LocalDate asOf = AsOfController.asOf(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            if (asOf == null) {
                return ClaimController.lastBatch(c, id);
            }
            c.setAutoCommit(false);
            try {
                SheetHistory.view(c, id, asOf);
                return ClaimController.lastBatch(c, id);
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }
}
