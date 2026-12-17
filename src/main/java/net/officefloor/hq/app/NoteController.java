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
import java.util.List;

/**
 * The sheet's notes: a text, added by a user on the sheet's today then, listed newest first. Under an
 * as-of date the list holds the notes added while the sheet's today was on or before that date.
 */
public final class NoteController {

    private NoteController() {
    }

    /** POST /api/sheets/{id}/notes — body {@code {"text"}}; a blank text is refused. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        NoteRequest body = ctx.bodyAsClass(NoteRequest.class);
        String text = body == null || body.text() == null ? "" : body.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("Enter the note's text.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet does not exist
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_note (sheet_id, note_text, added_on, by_user) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, text);
                ps.setDate(3, Date.valueOf(today));
                ps.setString(4, by);
                ps.executeUpdate();
            }
            Audit.change("NOTE_ADDED", sheet, by, "text=" + text);
            ctx.json(list(c, sheet, null));
        }
    }

    /**
     * GET /api/sheets/{id}/notes — newest first. Read from the store as it is now, not a snapshot: under
     * an as-of date, the notes added while the sheet's today was on or before it.
     */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        LocalDate asOf = AsOf.requested(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            ctx.json(list(c, sheet, asOf));
        }
    }

    static List<Note> list(Connection c, String sheet, LocalDate asOf) throws SQLException {
        List<Note> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, added_on, by_user, note_text FROM sheet_note WHERE sheet_id = ?"
                        + (asOf == null ? "" : " AND added_on <= ?") + " ORDER BY id DESC")) {
            ps.setString(1, sheet);
            if (asOf != null) {
                ps.setDate(2, Date.valueOf(asOf));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Note(rs.getLong(1), rs.getDate(2).toLocalDate().toString(), rs.getString(3), rs.getString(4)));
                }
            }
        }
        return out;
    }

    public record Note(long id, String day, String by, String text) {
    }

    public record NoteRequest(String text) {
    }
}
