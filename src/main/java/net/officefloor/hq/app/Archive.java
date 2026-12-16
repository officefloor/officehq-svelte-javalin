package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.Handler;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * An archived sheet: a steward archives it, after which everything on it stays visible and every
 * change made through {@link #guard(Handler)} is refused before it reads or writes anything.
 */
public final class Archive {

    static final String REFUSAL = "This sheet is archived: nothing on it can be changed.";

    private Archive() {
    }

    /** Wraps a handler of a change to the sheet named by the {@code id} path parameter. */
    public static Handler guard(Handler handler) {
        return ctx -> {
            if (is(ctx)) {
                throw new BadRequestResponse(REFUSAL);
            }
            handler.handle(ctx);
        };
    }

    /** Whether the sheet named by the {@code id} path parameter is archived. */
    static boolean is(Context ctx) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return is(c, ctx.pathParam("id").trim());
        }
    }

    static boolean is(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** POST /api/sheets/{id}/archive — archives the sheet; only a steward. */
    public static void archive(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ForbiddenResponse("Only a steward can archive the sheet.");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE sheet SET archived = TRUE WHERE id = ? AND archived = FALSE")) {
                ps.setString(1, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new BadRequestResponse(REFUSAL);
                }
            }
            Audit.change("SHEET_ARCHIVED", sheet, user);
            ctx.json(SheetController.view(c, sheet));
        }
    }
}
