package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The signed-in user's own preferences, kept per user across every sheet. Today: the locale the
 * screen shows the user's figures in ({@code en} unless chosen), and the people-list columns the
 * user's screen leaves out (none unless chosen). Saving either writes no audit line.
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

    /** The people-list columns a user may switch off. */
    static final List<String> COLUMNS = List.of("claimed", "due-total", "statement-count", "stated-total",
            "statement-date", "overdue-count", "overdue-total", "patrons", "backing", "excess", "hold", "retired",
            "terms", "contact", "aliases");

    /** The request body of the columns switched off. */
    public record ColumnsBody(List<String> hidden) {
    }

    /** GET /api/user/columns — the people-list columns the signed-in user has switched off. */
    public static void columns(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT hidden FROM user_columns WHERE user_name = ?")) {
            ps.setString(1, user);
            List<String> hidden = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Arrays.stream(rs.getString(1).split(",")).filter(COLUMNS::contains).forEach(hidden::add);
                }
            }
            ctx.json(Map.of("hidden", hidden));
        }
    }

    /** POST /api/user/columns — save the columns switched off. Refused (400) for an unknown column. */
    public static void setColumns(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        ColumnsBody body = ctx.bodyAsClass(ColumnsBody.class);
        List<String> hidden = new ArrayList<>();
        for (String col : body == null || body.hidden() == null ? List.<String>of() : body.hidden()) {
            if (!COLUMNS.contains(col)) {
                throw new BadRequestResponse("the columns must be among " + COLUMNS);
            }
            if (!hidden.contains(col)) {
                hidden.add(col);
            }
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("MERGE INTO user_columns (user_name, hidden) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, String.join(",", hidden));
            ps.executeUpdate();
        }
        ctx.json(Map.of("hidden", hidden));
    }
}
