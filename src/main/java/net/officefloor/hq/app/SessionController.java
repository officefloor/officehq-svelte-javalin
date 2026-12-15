package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

/** Sign-in (a name, no password) and loading a sheet by id. */
public final class SessionController {

    private SessionController() {
    }

    record SignIn(String name) {
    }

    record LoadSheet(String id, String user) {
    }

    record SetLocale(String user, String locale) {
    }

    record SetColumns(String user, java.util.List<String> hidden) {
    }

    /** The people-list columns a user may switch off. */
    static final java.util.List<String> COLUMNS = java.util.List.of("claimed", "due-total", "statement-count",
            "stated-total", "statement-date", "overdue-count", "overdue-total", "patrons", "backing", "excess", "hold",
            "retired", "terms", "contact", "aliases");

    /** The locales a user may choose; the first is the default. */
    static final java.util.List<String> LOCALES = java.util.List.of("en", "de");

    /** POST /api/signin {name} -> {name, locale}. */
    public static void signIn(Context ctx) throws SQLException {
        String name = trimmed(ctx.bodyAsClass(SignIn.class).name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        ctx.json(Map.of("name", name, "locale", localeOf(name), "hiddenColumns", hiddenColumnsOf(name)));
    }

    /** POST /api/users/locale {user, locale} -> {user, locale}; kept per user, no audit line. */
    public static void setLocale(Context ctx) throws SQLException {
        SetLocale body = ctx.bodyAsClass(SetLocale.class);
        String user = trimmed(body.user());
        String locale = trimmed(body.locale());
        if (user.isEmpty()) {
            throw new BadRequestResponse("A signed-in user is required");
        }
        if (!LOCALES.contains(locale)) {
            throw new BadRequestResponse("The locale must be one of " + String.join(", ", LOCALES));
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("MERGE INTO user_locale (name, locale) KEY (name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, locale);
            ps.executeUpdate();
        }
        ctx.json(Map.of("user", user, "locale", locale));
    }

    /** POST /api/users/columns {user, hidden} -> {user, hidden}; kept per user, no audit line. */
    public static void setColumns(Context ctx) throws SQLException {
        SetColumns body = ctx.bodyAsClass(SetColumns.class);
        String user = trimmed(body.user());
        if (user.isEmpty()) {
            throw new BadRequestResponse("A signed-in user is required");
        }
        java.util.List<String> hidden = body.hidden() == null ? java.util.List.of() : body.hidden();
        for (String col : hidden) {
            if (!COLUMNS.contains(col)) {
                throw new BadRequestResponse("Unknown column: " + col);
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM user_hidden_column WHERE name = ?")) {
                    ps.setString(1, user);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO user_hidden_column (name, col) VALUES (?, ?)")) {
                    for (String col : new java.util.LinkedHashSet<>(hidden)) {
                        ps.setString(1, user);
                        ps.setString(2, col);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("user", user, "hidden", hiddenColumnsOf(user)));
    }

    static java.util.List<String> hiddenColumnsOf(String user) throws SQLException {
        java.util.List<String> out = new java.util.ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT col FROM user_hidden_column WHERE name = ?")) {
            ps.setString(1, user);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        out.sort(java.util.Comparator.comparingInt(COLUMNS::indexOf));
        return out;
    }

    static String localeOf(String user) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT locale FROM user_locale WHERE name = ?")) {
            ps.setString(1, user);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : LOCALES.get(0);
            }
        }
    }

    /** POST /api/sheets/load {id, user} -> {id, today, archived}; a sheet never loaded before starts empty. */
    public static void loadSheet(Context ctx) throws SQLException {
        LoadSheet body = ctx.bodyAsClass(LoadSheet.class);
        String id = trimmed(body.id());
        String user = trimmed(body.user());
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sheet (id, created_by) "
                                + "SELECT ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setString(3, id);
            ps.executeUpdate();
        }
        java.time.LocalDate asof = AsOfView.of(ctx);
        if (asof != null) {
            // A screen viewing the sheet as of a date sees that date as its today.
            ctx.json(AsOfView.sheet(id, asof));
            return;
        }
        ctx.json(Map.of("id", id, "today", SheetController.today(id).toString(), "archived", SheetController.archived(id)));
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
