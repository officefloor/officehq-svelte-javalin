package net.officefloor.hq.app;

import io.javalin.http.Context;
import io.javalin.http.UnauthorizedResponse;

/** The signed-in user: a name with no password, sent by the client in the X-User header. */
public final class Session {

    private Session() {
    }

    public static String user(Context ctx) {
        String user = ctx.header("X-User");
        if (user == null || user.isBlank()) {
            throw new UnauthorizedResponse("sign in first");
        }
        return user.trim();
    }
}
