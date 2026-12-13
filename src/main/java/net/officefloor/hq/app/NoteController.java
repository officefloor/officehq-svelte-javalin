package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The notes of a sheet: texts, each stamped with the user who added it and the sheet's today when it
 * was added. Listed newest first; as of a date, the notes added while the sheet's today was on or
 * before that date.
 */
public final class NoteController {

    private NoteController() {
    }

    /** GET /api/sheets/{id}/notes — the sheet's notes, newest first: [{id, date, user, text}]. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        LocalDate asOf = AsOf.requested(ctx);
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, added_on, user_name, note_text FROM sheet_note WHERE sheet_id = ? "
                                + "AND (? IS NULL OR added_on <= ?) ORDER BY id DESC")) {
            ps.setString(1, sheet);
            ps.setDate(2, asOf == null ? null : Date.valueOf(asOf));
            ps.setDate(3, asOf == null ? null : Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(row(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getString(3), rs.getString(4)));
                }
            }
        }
        ctx.json(list);
    }

    /** POST /api/sheets/{id}/notes {text} — adds a note; a blank one is refused. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String text = text(ctx.bodyAsClass(Map.class).get("text"));
        if (text.isEmpty()) {
            throw new BadRequestResponse("A note is required");
        }
        if (text.length() > 2000) {
            throw new BadRequestResponse("The note is too long");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("Load the sheet first");
                    }
                }
            }
            LocalDate today = SheetController.today(c, sheet);
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_note (sheet_id, added_on, user_name, note_text) VALUES (?, ?, ?, ?)",
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(today));
                ps.setString(3, user);
                ps.setString(4, text);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            Audit.change("NOTE_ADDED", sheet, user, "text=" + text);
            c.commit();
            ctx.json(row(id, today, user, text));
        }
    }

    private static Map<String, Object> row(long id, LocalDate date, String user, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("date", date.toString());
        m.put("user", user);
        m.put("text", text);
        return m;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
