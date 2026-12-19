package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

/**
 * The signed-in user's own preferences, kept per user across every sheet. Today: the locale the
 * screen shows the user's figures in ({@code en} unless chosen). Saving it writes no audit line.
 */
public final class UserController {

    private UserController() {
    }

    /** The locales a user may choose. */
    static final Set<String> LOCALES = Set.of("en", "de");

    /** The locale a user has until they choose one. */
    static final String DEFAULT_LOCALE = "en";

    /** The request body of a locale. */
    public record LocaleBody(String locale) {
    }

    /** GET /api/user/locale — the signed-in user's locale. */
    public static void locale(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(Map.of("locale", localeOf(c, user)));
        }
    }

    /** POST /api/user/locale — save the signed-in user's locale. Refused (400) for an unknown one. */
    public static void setLocale(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        LocaleBody body = ctx.bodyAsClass(LocaleBody.class);
        String locale = body == null || body.locale() == null ? "" : body.locale().trim();
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("the locale must be one of " + LOCALES);
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("MERGE INTO user_pref (user_name, locale) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, locale);
            ps.executeUpdate();
        }
        ctx.json(Map.of("locale", locale));
    }

    static String localeOf(Connection c, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_pref WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : DEFAULT_LOCALE;
            }
        }
    }
}
