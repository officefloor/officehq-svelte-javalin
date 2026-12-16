package net.officefloor.hq.app;

import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.Handler;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * The viewer role: a viewer sees every screen and figure and can change nothing. A change made
 * through {@link #guard(Handler)} is refused (403) for a viewer before it reads or writes anything.
 */
public final class Viewer {

    private Viewer() {
    }

    /** Wraps a handler of a change to the sheet named by the {@code id} path parameter. */
    public static Handler guard(Handler handler) {
        return ctx -> {
            if (is(ctx)) {
                throw new ForbiddenResponse("A viewer can change nothing on this sheet.");
            }
            handler.handle(ctx);
        };
    }

    /** Whether the signed-in user is a viewer of the sheet named by the {@code id} path parameter. */
    static boolean is(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            return SettingsController.VIEWER.equals(SettingsController.roleOf(c, sheet, Audit.user(ctx)));
        }
    }
}
