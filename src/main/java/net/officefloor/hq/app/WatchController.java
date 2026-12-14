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
 * claim is settled, approved or re-settled, one NOTIFY line per watching user is audited, in the
 * order they started watching, right after the claim's own line.
 */
public final class WatchController {

    private WatchController() {
    }

    record WatchInput(Boolean watched) {
    }

    /** GET /api/sheets/{id}/watches -> [personId] the signed-in user watches on the sheet. */
    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        List<Long> ids = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT w.person_id FROM person_watch w JOIN person p ON p.id = w.person_id "
                                + "WHERE p.sheet_id = ? AND w.user_name = ? ORDER BY w.person_id")) {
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

    record Watch(long personId, boolean watched) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/watch {watched} -> {personId, watched}. Starts or
     * stops the signed-in user watching the person (PERSON_WATCHED / PERSON_UNWATCHED); asking for
     * the state already held changes and writes nothing.
     */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        WatchInput in = ctx.bodyAsClass(WatchInput.class);
        if (in == null || in.watched() == null) {
            throw new BadRequestResponse("watched is required");
        }
        boolean on = in.watched();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such person");
                        }
                        name = rs.getString(1);
                    }
                }
                boolean was = watching(c, personId, user);
                if (was != on) {
                    try (PreparedStatement ps = c.prepareStatement(on
                            ? "INSERT INTO person_watch (person_id, user_name) VALUES (?, ?)"
                            : "DELETE FROM person_watch WHERE person_id = ? AND user_name = ?")) {
                        ps.setLong(1, personId);
                        ps.setString(2, user);
                        ps.executeUpdate();
                    }
                    Audit.record((on ? "PERSON_WATCHED" : "PERSON_UNWATCHED") + " sheet=" + sheet
                            + " by=" + user + " name=" + name);
                }
            }
        }
        ctx.json(new Watch(personId, on));
    }

    private static boolean watching(Connection c, long personId, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_watch WHERE person_id = ? AND user_name = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Audits one NOTIFY line per user watching the person, in the order they started watching. */
    static void notifyWatchers(Connection c, String sheet, String user, long personId, String person,
            String number) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Audit.record("NOTIFY sheet=" + sheet + " by=" + user + " user=" + rs.getString(1)
                            + " person=" + person + " number=" + number);
                }
            }
        }
    }
}
