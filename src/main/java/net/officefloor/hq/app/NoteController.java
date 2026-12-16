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
 * The sheet's notes: free text, each kept with the sheet's today when it was added and the user who
 * added it. A blank note is refused.
 */
public final class NoteController {

    private NoteController() {
    }

    /**
     * POST /api/sheets/{id}/notes with body {"text"}: adds the trimmed text as a note dated the
     * sheet's today; refused (400) when blank. Writes NOTE_ADDED text=. Returns the notes, newest
     * first.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        NoteRequest req = ctx.bodyAsClass(NoteRequest.class);
        String text = req == null || req.text() == null ? "" : req.text().strip();
        if (text.isEmpty()) {
            throw new BadRequestResponse("a note cannot be blank");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_note (sheet_id, added_on, added_by, text) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(today));
                ps.setString(3, user);
                ps.setString(4, text);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("NOTE_ADDED", sheet, user, "text", text));
            ctx.json(bySheet(c, sheet, null));
        }
    }

    /**
     * The sheet's notes, newest first; with {@code asOf}, only those added while the sheet's today
     * was on or before that date.
     */
    public static List<Note> bySheet(Connection c, String sheet, LocalDate asOf) throws SQLException {
        List<Note> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, added_on, added_by, text FROM sheet_note WHERE sheet_id = ?"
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

    /** A note: its id, the sheet's today when added, who added it and its text. */
    public record Note(long id, String date, String user, String text) {
    }

    /** Body of a note add. */
    public record NoteRequest(String text) {
    }
}
