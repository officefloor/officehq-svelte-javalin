package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

/** The locale a user sees figures in: en unless chosen, kept per user name. Saving it has no audit line. */
public final class LocaleController {

    static final String DEFAULT = "en";
    static final Set<String> LOCALES = Set.of("en", "de");

    private LocaleController() {
    }

    /** POST /api/locale {locale} — saves the signed-in user's (X-User) locale. */
    public static void save(Context ctx) throws SQLException {
        String user = text(ctx.header("X-User"));
        String locale = text(ctx.bodyAsClass(Map.class).get("locale"));
        if (user.isEmpty()) {
            throw new BadRequestResponse("A signed-in user is required");
        }
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("The locale must be one of " + LOCALES);
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("MERGE INTO user_locale (user_name, locale) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, locale);
            ps.executeUpdate();
        }
        ctx.json(Map.of("user", user, "locale", locale));
    }

    /** The locale of a user name: the one saved, else en. */
    static String of(String user) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_locale WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : DEFAULT;
            }
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
