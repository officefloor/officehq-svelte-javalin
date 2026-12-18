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
 * The sheet's notes. A note is a text added by a user (NOTE_ADDED text=<text>), kept with the sheet's
 * today when it was added; a blank one is refused (400) and writes nothing. Notes are listed newest
 * first; under an as-of date only those added while the sheet's today was on or before it show.
 */
public final class NoteController {

    private static final int MAX_LENGTH = 2000;

    private NoteController() {
    }

    /** GET /api/sheets/{id}/notes — the sheet's notes, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(notes(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/notes {text} — add a note to the sheet. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        Object raw = body.get("text");
        String text = raw == null ? "" : raw.toString().strip();
        if (text.isEmpty()) {
            throw new BadRequestResponse("a note cannot be blank");
        }
        if (text.length() > MAX_LENGTH) {
            throw new BadRequestResponse("a note is at most " + MAX_LENGTH + " characters");
        }
        Map<String, Object> note = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            LocalDate today = SheetController.today(c, sheet);
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_note (sheet_id, added_on, added_by, text) VALUES (?, ?, ?, ?)",
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(today));
                ps.setString(3, user);
                ps.setString(4, text);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.recordAndCommit(c, Audit.change("NOTE_ADDED", sheet, user, "text=" + text));
            return view(id, today, user, text);
        });
        ctx.status(201).json(note);
    }

    /** The sheet's notes, newest first. */
    static List<Map<String, Object>> notes(Connection c, String sheet) throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, added_on, added_by, text FROM sheet_note WHERE sheet_id = ? ORDER BY id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(view(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getString(3), rs.getString(4)));
                }
            }
        }
        return out;
    }

    private static Map<String, Object> view(long id, LocalDate addedOn, String by, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("addedOn", addedOn.toString());
        m.put("by", by);
        m.put("text", text);
        return m;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
