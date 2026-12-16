package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Which columns of the people list the signed-in user's screen shows, kept per user and per sheet.
 * Every column is shown until the user switches it off. It changes only that user's screen: no
 * figure, total or audit line depends on it.
 */
public final class ColumnController {

    static final Set<String> COLUMNS = Set.of("claimed", "due-total", "excess", "statement-count", "stated-total",
            "statement-date", "overdue-count", "overdue-total", "patrons", "backing", "hold", "retired", "terms",
            "contact", "aliases");

    private ColumnController() {
    }

    /** GET /api/user/columns/{sheet}: the columns this user has switched off, as {"hidden"}. */
    public static void columns(Context ctx) throws SQLException {
        String user = Session.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(new Columns(hidden(c, user, ctx.pathParam("sheet"))));
        }
    }

    /** POST /api/user/columns/{sheet} with body {"column", "shown"}: switches one column on or off. */
    public static void setColumn(Context ctx) throws SQLException {
        String user = Session.user(ctx);
        String sheet = ctx.pathParam("sheet");
        Choice req = ctx.bodyAsClass(Choice.class);
        String column = req == null || req.column() == null ? "" : req.column().trim();
        if (!COLUMNS.contains(column)) {
            throw new BadRequestResponse("no such column");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            String sql = req.shown()
                    ? "DELETE FROM user_column_hidden WHERE user_name = ? AND sheet_id = ? AND col = ?"
                    : "MERGE INTO user_column_hidden (user_name, sheet_id, col) KEY (user_name, sheet_id, col) VALUES (?, ?, ?)";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, user);
                ps.setString(2, sheet);
                ps.setString(3, column);
                ps.executeUpdate();
            }
            ctx.json(new Columns(hidden(c, user, sheet)));
        }
    }

    static List<String> hidden(Connection c, String user, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT col FROM user_column_hidden WHERE user_name = ? AND sheet_id = ? ORDER BY col")) {
            ps.setString(1, user);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                List<String> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
                return out;
            }
        }
    }

    /** The columns a user has switched off. */
    public record Columns(List<String> hidden) {
    }

    /** One column switched on or off. */
    public record Choice(String column, boolean shown) {
    }
}
