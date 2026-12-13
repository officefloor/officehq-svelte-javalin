package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

/** Sign-in by name (no password). The client then sends the name as the X-User header. */
public final class SessionController {

    /** The locales a user may choose; figures are shown per the locale, entries are unchanged. */
    static final Set<String> LOCALES = Set.of("en", "de");

    private SessionController() {
    }

    public record SignIn(String name) {
    }

    public record LocaleForm(String locale) {
    }

    public static void signIn(Context ctx) throws SQLException {
        SignIn body = ctx.bodyAsClass(SignIn.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(Map.of("name", name, "locale", localeOf(c, name)));
        }
    }

    /** The signed-in user's locale. */
    public static void locale(Context ctx) throws SQLException {
        String user = user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(Map.of("locale", localeOf(c, user)));
        }
    }

    /** Save the signed-in user's locale; one not offered is refused (400). Not audited. */
    public static void setLocale(Context ctx) throws SQLException {
        String user = user(ctx);
        LocaleForm form = ctx.bodyAsClass(LocaleForm.class);
        String locale = form == null || form.locale() == null ? "" : form.locale().trim();
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("Choose a locale: en or de");
        }
        Database.inTransaction(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO user_locale (user_name, locale) KEY (user_name) VALUES (?, ?)")) {
                ps.setString(1, user);
                ps.setString(2, locale);
                ps.executeUpdate();
            }
        });
        ctx.json(Map.of("locale", locale));
    }

    /** A user's saved locale, 'en' when none is saved. */
    static String localeOf(Connection c, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_locale WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "en";
            }
        }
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
