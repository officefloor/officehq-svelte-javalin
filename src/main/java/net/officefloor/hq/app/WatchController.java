package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Users watching people, per user: when a watched person's claim is settled, approved or re-settled,
 * one NOTIFY line is audited per watching user, in the order they started watching.
 */
public final class WatchController {

    private WatchController() {
    }

    /** The body of a watch: whether the signed-in user is to watch (true) or stop watching (false). */
    public record WatchInput(Boolean on) {
    }

    /** GET /api/sheets/{id}/watches — the ids of the people the signed-in user watches on the sheet. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(watched(c, sheet, by));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/watch — the signed-in user starts or stops watching the
     * person (PERSON_WATCHED / PERSON_UNWATCHED). Watching a person already watched, or stopping
     * when not watching, changes nothing and writes nothing. Replies with the ids the user watches.
     */
    public static void watch(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        WatchInput body = ctx.bodyAsClass(WatchInput.class);
        boolean on = body == null || body.on() == null || body.on();
        List<Long> ids = Database.transaction(c -> {
            PersonController.Person person = PersonController.person(c, sheet, personId);
            if (on) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_watch (sheet_id, person_id, user_name) SELECT ?, ?, ? FROM DUAL"
                                + " WHERE NOT EXISTS (SELECT 1 FROM person_watch WHERE person_id = ? AND user_name = ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, by);
                    ps.setLong(4, personId);
                    ps.setString(5, by);
                    if (ps.executeUpdate() > 0) {
                        Audit.change("PERSON_WATCHED", sheet, by, "name=" + person.name());
                    }
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ? AND user_name = ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, by);
                    if (ps.executeUpdate() > 0) {
                        Audit.change("PERSON_UNWATCHED", sheet, by, "name=" + person.name());
                    }
                }
            }
            return watched(c, sheet, by);
        });
        ctx.json(ids);
    }

    /** The ids of the people {@code user} watches on the sheet, in the order they started watching. */
    static List<Long> watched(Connection c, String sheet, String user) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id FROM person_watch WHERE sheet_id = ? AND user_name = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /**
     * Audits one {@code NOTIFY user=<watcher> person=<name> number=<number>} line per user watching
     * the person, in the order they started watching.
     */
    static void notify(Connection c, String sheet, String by, long personId, String person, String number)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Audit.change("NOTIFY", sheet, by, "user=" + rs.getString(1), "person=" + person,
                            "number=" + number);
                }
            }
        }
    }
}
