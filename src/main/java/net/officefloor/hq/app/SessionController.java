package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.util.Map;

/** Sign-in by name only (no password). The client keeps the name and sends it as X-User. */
public final class SessionController {

    public static final String USER_HEADER = "X-User";

    private SessionController() {
    }

    record SignIn(String name) {
    }

    /** POST /api/signin {name} -> {name} */
    public static void signIn(Context ctx) {
        SignIn body = ctx.bodyAsClass(SignIn.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("name is required");
        }
        ctx.json(Map.of("name", name));
    }

    /** The signed-in user of a request; refused when none is given. */
    static String user(Context ctx) {
        String user = ctx.header(USER_HEADER);
        if (user == null || user.isBlank()) {
            throw new BadRequestResponse("not signed in");
        }
        return user.trim();
    }
}
