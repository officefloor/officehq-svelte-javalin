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
 * The signed-in user's locale: how the screen shows them figures. It is the user's own, not a
 * sheet's, so it is kept per user and written to no audit record. A user who never chose one is
 * {@code en}.
 */
public final class LocaleController {

    static final Set<String> LOCALES = Set.of("en", "de");
    static final String DEFAULT = "en";

    private LocaleController() {
    }

    /** GET /api/me/locale — the acting user's locale. */
    public static void get(Context ctx) throws SQLException {
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(Map.of("locale", localeOf(c, user)));
        }
    }

    /** POST /api/me/locale — body {@code {"locale"}}: one of en, de. */
    public static void set(Context ctx) throws SQLException {
        String user = Audit.user(ctx);
        if (user.isEmpty()) {
            throw new BadRequestResponse("Sign in first.");
        }
        LocaleRequest body = ctx.bodyAsClass(LocaleRequest.class);
        String locale = body == null || body.locale() == null ? "" : body.locale().trim();
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("Choose a locale: en or de.");
        }
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement("MERGE INTO user_locale (user_name, locale) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, locale);
            ps.executeUpdate();
        }
        ctx.json(Map.of("locale", locale));
    }

    static String localeOf(Connection c, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_locale WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : DEFAULT;
            }
        }
    }

    public record LocaleRequest(String locale) {
    }
}
