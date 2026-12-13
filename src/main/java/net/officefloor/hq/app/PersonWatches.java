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
 * Users watching people, per user: a watcher is notified (a NOTIFY audit line) when a claim of a
 * person they watch is settled, approved or re-settled.
 */
public final class PersonWatches {

    private PersonWatches() {
    }

    /** The watch toggle's input: whether the signed-in user is to watch the person. */
    public record WatchForm(Boolean watched) {
    }

    /** The ids of the people on the sheet the signed-in user watches. */
    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(watchedBy(c, sheet, user));
        }
    }

    /**
     * Start or stop watching the person as the signed-in user; answers with the ids the user watches
     * now. Setting the state the user is already in changes nothing and writes no record.
     */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        WatchForm form = ctx.bodyAsClass(WatchForm.class);
        if (form == null || form.watched() == null) {
            throw new BadRequestResponse("Say whether to watch the person");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            String name = nameOf(c, sheet, id);
            if (name == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            boolean now = watchedBy(c, sheet, user).contains(id);
            if (form.watched() && !now) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_watch (sheet_id, person_id, user_name) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, id);
                    ps.setString(3, user);
                    ps.executeUpdate();
                }
                Audit.change("PERSON_WATCHED", sheet, user, "name=" + name);
            } else if (!form.watched() && now) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ? AND user_name = ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, id);
                    ps.setString(3, user);
                    ps.executeUpdate();
                }
                Audit.change("PERSON_UNWATCHED", sheet, user, "name=" + name);
            }
            ctx.json(watchedBy(c, sheet, user));
        });
    }

    /** One NOTIFY line per user watching the person, in the order they started watching. */
    static void notify(Connection c, String sheet, String user, long personId, String person, String number)
            throws SQLException {
        for (String watcher : watchersOf(c, sheet, personId)) {
            List<String> fields = new ArrayList<>(List.of("user=" + watcher, "person=" + person));
            if (number != null) {
                fields.add("number=" + number);
            }
            Audit.change("NOTIFY", sheet, user, fields.toArray(String[]::new));
        }
    }

    private static List<String> watchersOf(Connection c, String sheet, long personId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    private static List<Long> watchedBy(Connection c, String sheet, String user) throws SQLException {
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

    private static String nameOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
