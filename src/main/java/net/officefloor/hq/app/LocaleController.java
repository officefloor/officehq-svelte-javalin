package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

/** Each user's locale: how figures are shown to them (en unless chosen). Not audited. */
public final class LocaleController {

    public static final String DEFAULT = "en";
    private static final Set<String> LOCALES = Set.of("en", "de");

    private LocaleController() {
    }

    public record LocaleInput(String locale) {
    }

    /** The user's saved locale, or en. */
    public static String of(String user) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_locale WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : DEFAULT;
            }
        }
    }

    /** GET /api/locale — the signed-in user's locale. */
    public static void get(Context ctx) throws SQLException {
        ctx.json(Map.of("locale", of(SessionController.user(ctx))));
    }

    /** POST /api/locale — saves the signed-in user's locale. */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        LocaleInput body = ctx.bodyAsClass(LocaleInput.class);
        String locale = body == null || body.locale() == null ? "" : body.locale().trim();
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("Unknown locale");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO user_locale (user_name, locale) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, locale);
            ps.executeUpdate();
        }
        ctx.json(Map.of("locale", locale));
    }
}
