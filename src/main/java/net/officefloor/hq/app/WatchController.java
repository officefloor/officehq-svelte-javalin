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
 * Watching a person: each user may watch any person on a sheet. When a watched person's claim is
 * settled, approved or re-settled, one NOTIFY line is written per watching user, in the order
 * they started watching, after the claim's own line.
 */
public final class WatchController {

    private WatchController() {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/watch with body {"watch": true|false}: the signed-in
     * user starts or stops watching the person. Asking for the state already held changes nothing
     * and writes nothing. Returns {"personId", "watched"}.
     */
    public static void watch(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        WatchRequest req = ctx.bodyAsClass(WatchRequest.class);
        if (req == null || req.watch() == null) {
            throw new BadRequestResponse("say whether to watch the person");
        }
        boolean on = req.watch();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            String name = lockName(c, sheet, personId);
            boolean was = watching(c, sheet, personId, user);
            if (was == on) {
                c.rollback();
            } else {
                String sql = on
                        ? "INSERT INTO person_watch (sheet_id, person_id, user_name) VALUES (?, ?, ?)"
                        : "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ? AND user_name = ?";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, user);
                    ps.executeUpdate();
                }
                Audit.commit(c, Audit.line(on ? "PERSON_WATCHED" : "PERSON_UNWATCHED", sheet, user, "name", name));
            }
            ctx.json(new Watched(personId, on));
        }
    }

    /** The ids of the people on the sheet the user watches. */
    static List<Long> watchedBy(Connection c, String sheet, String user) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id FROM person_watch WHERE sheet_id = ? AND user_name = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    /**
     * The NOTIFY lines for a change to the person's claim numbered {@code number}: one per user
     * watching the person, in the order they started watching.
     */
    static List<String> notifyLines(Connection c, String sheet, String user, long personId, String personName,
            String number) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(Audit.line("NOTIFY", sheet, user, "user", rs.getString(1), "person", personName,
                            "number", number == null ? "n/a" : number));
                }
            }
        }
        return out;
    }

    private static boolean watching(Connection c, String sheet, long personId, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_watch WHERE sheet_id = ? AND person_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Locks a person's row and returns their name; a 404 (writing nothing) when not on the sheet. */
    private static String lockName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    c.rollback();
                    throw new NotFoundResponse("no such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** Body of a watch change: whether to watch the person. */
    public record WatchRequest(Boolean watch) {
    }

    /** Whether the signed-in user now watches the person. */
    public record Watched(long personId, boolean watched) {
    }
}
