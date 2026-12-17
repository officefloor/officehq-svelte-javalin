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

/**
 * Watching a person, per signed-in user. A user toggles their watch on a person's row
 * (PERSON_WATCHED / PERSON_UNWATCHED name=<name>). When a watched person's claim is settled,
 * approved or re-settled, one NOTIFY line per watching user is written, in the order they started
 * watching, after the claim's own line and before the rollup lines.
 */
public final class WatchController {

    private WatchController() {
    }

    /** GET /api/sheets/{id}/watches — the ids of the people the signed-in user watches. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        List<Long> ids = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT person_id FROM person_watch WHERE sheet_id = ? AND user_name = ? ORDER BY person_id")) {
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
     * POST /api/sheets/{id}/people/{personId}/watch — toggle the signed-in user's watch on the
     * person. Answers {personId, watched} as it now is.
     */
    public static void toggle(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        boolean watched = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            PersonController.Person person = PersonController.find(c, sheet, personId);
            boolean was;
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ? AND user_name = ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setString(3, user);
                was = ps.executeUpdate() > 0;
            }
            if (!was) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_watch (sheet_id, person_id, user_name) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, user);
                    ps.executeUpdate();
                }
            }
            Audit.recordAndCommit(c, Audit.change(was ? "PERSON_UNWATCHED" : "PERSON_WATCHED", sheet, user,
                    "name=" + person.name()));
            return !was;
        });
        ctx.json(Map.of("personId", personId, "watched", watched));
    }

    /** The NOTIFY lines for a change to one of the person's claims: one per watcher, in watch order. */
    static List<String> notifyLines(Connection c, String sheet, String user, long personId, String person,
            String number) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.add(Audit.change("NOTIFY", sheet, user, "user=" + rs.getString(1), "person=" + person,
                            "number=" + number));
                }
            }
        }
        return lines;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
