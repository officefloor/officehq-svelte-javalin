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

/**
 * The column chooser: which columns of the people list each signed-in user's screen shows, kept
 * per user and sheet. Only that user's screen changes, so there is no audit line, and it may be
 * changed on any sheet (viewer, archived or shown as of a date alike).
 */
public final class ColumnController {

    /** The columns a user may switch off. */
    static final Set<String> COLUMNS = Set.of("claimed", "due-total", "statement-count", "stated-total",
            "statement-date", "overdue-count", "overdue-total", "patrons", "backing", "hold", "retired",
            "terms", "contact", "aliases", "excess");

    private ColumnController() {
    }

    record ColumnInput(String column, Boolean shown) {
    }

    /** GET /api/user/columns/{sheet} -> {hidden: [column]} of the signed-in user on the sheet. */
    public static void get(Context ctx) throws SQLException {
        ctx.json(Map.of("hidden", hidden(SessionController.user(ctx), ctx.pathParam("sheet").trim())));
    }

    /** PUT /api/user/columns/{sheet} {column, shown} -> {hidden: [column]}. */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = ctx.pathParam("sheet").trim();
        ColumnInput in = ctx.bodyAsClass(ColumnInput.class);
        if (in == null || in.column() == null || !COLUMNS.contains(in.column().trim()) || in.shown() == null) {
            throw new BadRequestResponse("column and shown are required");
        }
        String sql = in.shown()
                ? "DELETE FROM user_hidden_column WHERE sheet_id = ? AND user_name = ? AND column_key = ?"
                : "MERGE INTO user_hidden_column (sheet_id, user_name, column_key) KEY (sheet_id, user_name, column_key) VALUES (?, ?, ?)";
        // Kept outside the sheet's data, so always against the live schema (never an as-of view).
        try (Connection c = Database.live().getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            ps.setString(3, in.column().trim());
            ps.executeUpdate();
        }
        ctx.json(Map.of("hidden", hidden(user, sheet)));
    }

    private static List<String> hidden(String user, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = Database.live().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT column_key FROM user_hidden_column WHERE sheet_id = ? AND user_name = ? ORDER BY column_key")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }
}
