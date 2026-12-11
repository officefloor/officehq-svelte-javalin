package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Watching people: each signed-in user may watch any person on a sheet. When a watched person's
 * claim is settled, approved or re-settled, each watcher gets a NOTIFY record, in the order they
 * started watching.
 */
public final class WatchController {

    private WatchController() {
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/watch: start (true) or stop (false) watching. */
    public record WatchRequest(Boolean on) {
    }

    /** One person's watched state for the signed-in user. */
    public record Watch(long personId, boolean watched) {
    }

    /** GET /api/sheets/{id}/watches — the ids of the people the signed-in user watches. */
    public static void list(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<Long> ids = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT person_id FROM person_watch WHERE sheet_id = ? AND user_name = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        ctx.json(ids);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/watch — start or stop watching the person as the
     * signed-in user. Asking for the state already held changes nothing and writes nothing.
     */
    public static void set(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        WatchRequest body = ctx.bodyAsClass(WatchRequest.class);
        if (body == null || body.on() == null) {
            throw new BadRequestResponse("Say whether to watch or not");
        }
        boolean on = body.on();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such person");
                    }
                    name = rs.getString(1);
                }
            }
            boolean watching;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM person_watch WHERE person_id = ? AND user_name = ?")) {
                ps.setLong(1, id);
                ps.setString(2, user);
                try (ResultSet rs = ps.executeQuery()) {
                    watching = rs.next();
                }
            }
            if (watching == on) {
                c.rollback();
                ctx.json(new Watch(id, on));
                return;
            }
            String sql = on
                    ? "INSERT INTO person_watch (sheet_id, person_id, user_name) VALUES (?, ?, ?)"
                    : "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ? AND user_name = ?";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setString(3, user);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry(on ? "PERSON_WATCHED" : "PERSON_UNWATCHED", sheet, user,
                    "name=" + name));
            ctx.json(new Watch(id, on));
        }
    }

    /**
     * The NOTIFY records for a change to the person's claim numbered {@code number}: one per user
     * watching the person, in the order they started watching. Read inside the change's transaction.
     */
    static List<String> notifyLines(Connection c, String sheet, String user, long personId, String personName,
                                    String number) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.add(Audit.entry("NOTIFY", sheet, user, "user=" + rs.getString(1),
                            "person=" + personName, "number=" + number));
                }
            }
        }
        return lines;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
