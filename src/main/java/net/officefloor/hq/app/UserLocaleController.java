package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

/**
 * Each user's locale: how figures are shown on that user's screen. It is the user's own, not a
 * sheet's, so it is saved per user (never audited) and changing it is not a change to any sheet.
 */
public final class UserLocaleController {

    private UserLocaleController() {
    }

    static final String DEFAULT = "en";
    static final Set<String> LOCALES = Set.of("en", "de");

    /** The signed-in user's locale. */
    public record UserLocale(String locale) {
    }

    /** GET /api/user/locale — the signed-in user's locale, en unless one is saved. */
    public static void get(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_locale WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                ctx.json(new UserLocale(rs.next() ? rs.getString(1) : DEFAULT));
            }
        }
    }

    /** POST /api/user/locale — save the signed-in user's locale; one not offered is refused. */
    public static void save(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        UserLocale body = ctx.body().isBlank() ? null : ctx.bodyAsClass(UserLocale.class);
        String locale = body == null || body.locale() == null ? "" : body.locale().trim();
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("Choose a locale of " + LOCALES);
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO user_locale (user_name, locale) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, locale);
            ps.executeUpdate();
        }
        ctx.json(new UserLocale(locale));
    }
}
