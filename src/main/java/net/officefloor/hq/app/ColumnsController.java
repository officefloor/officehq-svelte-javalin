package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Each user's choice of the people-list columns their screen shows (all unless switched off). Not audited. */
public final class ColumnsController {

    /** The people-list columns a user may switch off. */
    public static final Set<String> COLUMNS = Set.of("claimed", "due-total", "excess", "statement-count",
            "stated-total", "statement-date", "overdue-count", "overdue-total", "patrons", "backing", "hold",
            "retired", "terms", "contact", "aliases");

    private ColumnsController() {
    }

    public record ColumnInput(String column, Boolean shown) {
    }

    /** The columns the user has switched off, in name order. */
    public static List<String> hidden(String user) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT column_key FROM user_hidden_column WHERE user_name = ? ORDER BY column_key")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** GET /api/columns — the columns the signed-in user has switched off. */
    public static void get(Context ctx) throws SQLException {
        ctx.json(Map.of("hidden", hidden(SessionController.user(ctx))));
    }

    /** POST /api/columns — shows or hides one column for the signed-in user. */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        ColumnInput body = ctx.bodyAsClass(ColumnInput.class);
        String column = body == null || body.column() == null ? "" : body.column().trim();
        if (!COLUMNS.contains(column) || body.shown() == null) {
            throw new BadRequestResponse("Unknown column");
        }
        String sql = body.shown()
                ? "DELETE FROM user_hidden_column WHERE user_name = ? AND column_key = ?"
                : "MERGE INTO user_hidden_column (user_name, column_key) KEY (user_name, column_key) VALUES (?, ?)";
        try (Connection c = Database.dataSource().getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, user);
            ps.setString(2, column);
            ps.executeUpdate();
        }
        ctx.json(Map.of("hidden", hidden(user)));
    }
}
