package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

/** Sign-in by name only (no password). The client keeps the name and sends it as X-User. */
public final class SessionController {

    public static final String USER_HEADER = "X-User";

    private SessionController() {
    }

    record SignIn(String name) {
    }

    /** The locales a user may choose; a user who never chose one has {@link #DEFAULT_LOCALE}. */
    static final Set<String> LOCALES = Set.of("en", "de");

    static final String DEFAULT_LOCALE = "en";

    record LocaleInput(String locale) {
    }

    /** POST /api/signin {name} -> {name, locale} */
    public static void signIn(Context ctx) throws SQLException {
        SignIn body = ctx.bodyAsClass(SignIn.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("name is required");
        }
        ctx.json(Map.of("name", name, "locale", locale(name)));
    }

    /** GET /api/user/locale -> {locale} of the signed-in user. */
    public static void getLocale(Context ctx) throws SQLException {
        ctx.json(Map.of("locale", locale(user(ctx))));
    }

    /**
     * PUT /api/user/locale {locale} -> {locale}. Saves the signed-in user's locale (no audit line:
     * it changes only how that user's screen shows figures).
     */
    public static void setLocale(Context ctx) throws SQLException {
        String user = user(ctx);
        LocaleInput in = ctx.bodyAsClass(LocaleInput.class);
        String locale = in == null || in.locale() == null ? "" : in.locale().trim();
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("locale must be one of en, de");
        }
        // Kept outside any sheet, so always against the live schema (never an as-of view).
        try (Connection c = Database.live().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO user_locale (user_name, locale) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, locale);
            ps.executeUpdate();
        }
        ctx.json(Map.of("locale", locale));
    }

    private static String locale(String user) throws SQLException {
        try (Connection c = Database.live().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_locale WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : DEFAULT_LOCALE;
            }
        }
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
