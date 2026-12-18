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
 * The signed-in user's locale on a sheet: how the screen shows figures to them ({@code en}, the
 * default, or {@code de}). It is the user's own choice, not a change to the sheet: it writes no audit
 * line and is not refused on an archived sheet, to a viewer, or from an as-of view.
 */
public final class LocaleController {

    static final String DEFAULT = "en";
    static final Set<String> LOCALES = Set.of("en", "de");

    private LocaleController() {
    }

    /** GET /api/sheets/{id}/locale — {locale} the signed-in user has chosen ("en" unless chosen). */
    public static void get(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        String locale = DEFAULT;
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT locale FROM user_locale WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    locale = rs.getString(1);
                }
            }
        }
        ctx.json(Map.of("locale", locale));
    }

    /** POST /api/sheets/{id}/locale {locale} — save the signed-in user's locale; answers {locale}. */
    public static void set(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Object raw = ctx.bodyAsClass(Map.class).get("locale");
        String locale = raw == null ? "" : raw.toString().trim();
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("the locale must be one of " + LOCALES);
        }
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "MERGE INTO user_locale (sheet_id, user_name, locale) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            ps.setString(3, locale);
            ps.executeUpdate();
        }
        ctx.json(Map.of("locale", locale));
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
