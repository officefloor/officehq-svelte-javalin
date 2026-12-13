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

/** The columns of the people list a user's screen shows: every one unless switched off, kept per
 *  user name. Choosing them changes no figure and has no audit line. */
public final class ColumnsController {

    static final Set<String> COLUMNS = Set.of("claimed", "due-total", "statement-count", "stated-total",
            "statement-date", "overdue-count", "overdue-total", "patrons", "backing", "hold", "retired",
            "terms", "contact", "aliases", "excess");

    private ColumnsController() {
    }

    /** POST /api/columns {column, shown} — switches one column of the signed-in user's (X-User) screen
     *  on or off; answers the columns now switched off. */
    public static void save(Context ctx) throws SQLException {
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String column = text(body.get("column"));
        Object shown = body.get("shown");
        if (user.isEmpty()) {
            throw new BadRequestResponse("A signed-in user is required");
        }
        if (!COLUMNS.contains(column)) {
            throw new BadRequestResponse("The column must be one of " + COLUMNS);
        }
        if (!(shown instanceof Boolean)) {
            throw new BadRequestResponse("shown must be true or false");
        }
        String sql = (Boolean) shown
                ? "DELETE FROM user_hidden_column WHERE user_name = ? AND column_key = ?"
                : "MERGE INTO user_hidden_column (user_name, column_key) KEY (user_name, column_key) VALUES (?, ?)";
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, user);
            ps.setString(2, column);
            ps.executeUpdate();
        }
        ctx.json(Map.of("user", user, "hidden", of(user)));
    }

    /** The columns a user name has switched off, in name order. */
    static List<String> of(String user) throws SQLException {
        List<String> hidden = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT column_key FROM user_hidden_column WHERE user_name = ? ORDER BY column_key")) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    hidden.add(rs.getString(1));
                }
            }
        }
        return hidden;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
