package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.util.Map;

/** Sign-in by name (no password). The client then sends the name as the X-User header. */
public final class SessionController {

    private SessionController() {
    }

    public record SignIn(String name) {
    }

    public static void signIn(Context ctx) {
        SignIn body = ctx.bodyAsClass(SignIn.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        ctx.json(Map.of("name", name));
    }

    /** The signed-in user of a request, or 400 when there is none. */
    public static String user(Context ctx) {
        String user = ctx.header("X-User");
        if (user == null || user.isBlank()) {
            throw new BadRequestResponse("Not signed in");
        }
        return user.trim();
    }
}
