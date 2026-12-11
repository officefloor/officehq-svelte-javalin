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

/**
 * Each user's choice of which columns of the people list their screen shows. It is the user's own,
 * not a sheet's, so it is saved per user (never audited) and changing it is not a change to any
 * sheet. Every column is shown unless the user has switched it off.
 */
public final class UserColumnsController {

    private UserColumnsController() {
    }

    /** The people-list columns a user may switch off, in the order the chooser lists them. */
    static final List<String> COLUMNS = List.of("claimed", "due-total", "excess", "statement-count",
            "stated-total", "statement-date", "overdue-count", "overdue-total", "patrons", "backing", "hold",
            "retired", "terms", "contact", "aliases");

    /** The signed-in user's hidden columns. */
    public record UserColumns(List<String> hidden) {
    }

    /** GET /api/user/columns — the columns the signed-in user has switched off, none unless saved. */
    public static void get(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT hidden FROM user_columns WHERE user_name = ?")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                ctx.json(new UserColumns(rs.next() ? split(rs.getString(1)) : List.of()));
            }
        }
    }

    /** POST /api/user/columns — save the columns the signed-in user switches off; an unknown one is refused. */
    public static void save(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        UserColumns body = ctx.body().isBlank() ? null : ctx.bodyAsClass(UserColumns.class);
        List<String> wanted = body == null || body.hidden() == null ? List.of() : body.hidden();
        List<String> hidden = new ArrayList<>();
        for (String column : COLUMNS) {
            if (wanted.contains(column)) {
                hidden.add(column);
            }
        }
        for (String column : wanted) {
            if (!COLUMNS.contains(column)) {
                throw new BadRequestResponse("Choose columns of " + COLUMNS);
            }
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO user_columns (user_name, hidden) KEY (user_name) VALUES (?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, String.join(",", hidden));
            ps.executeUpdate();
        }
        ctx.json(new UserColumns(hidden));
    }

    private static List<String> split(String hidden) {
        return hidden == null || hidden.isBlank() ? List.of() : Arrays.asList(hidden.split(","));
    }
}
