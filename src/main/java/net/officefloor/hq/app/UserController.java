package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

/**
 * The signed-in user's own preferences, kept per user across every sheet. The locale decides only
 * how figures are shown on that user's screen ('en' unless chosen); it writes no audit line.
 */
public final class UserController {

    static final String DEFAULT_LOCALE = "en";
    private static final Set<String> LOCALES = Set.of("en", "de");

    private UserController() {
    }

    /** GET /api/user/locale: the signed-in user's locale, as {"locale"}. */
    public static void locale(Context ctx) throws SQLException {
        String user = Session.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(new Locale(localeOf(c, user)));
        }
    }

    /** POST /api/user/locale with body {"locale": "en"|"de"}: saves the user's locale. */
    public static void setLocale(Context ctx) throws SQLException {
        String user = Session.user(ctx);
        Locale req = ctx.bodyAsClass(Locale.class);
        String locale = req == null || req.locale() == null ? "" : req.locale().trim();
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("choose a locale: en or de");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO user_locale (user_name, locale) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, locale);
            ps.executeUpdate();
        }
        ctx.json(new Locale(locale));
    }

    static String localeOf(Connection c, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_locale WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : DEFAULT_LOCALE;
            }
        }
    }

    /** A user's locale. */
    public record Locale(String locale) {
    }
}
