package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's notes: a text added by a user, dated with the sheet's today when added. Listed newest
 * first; under an as-of date, only the notes added while the sheet's today was on or before it.
 */
public final class NoteController {

    private NoteController() {
    }

    public record NoteInput(String text) {
    }

    public record Note(long id, String date, String user, String text) {
    }

    /** GET /api/sheets/{id}/notes — the sheet's notes, newest first (as of the screen's date, if any). */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        LocalDate asOf = AsOfController.asOf(ctx);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, added_on, added_by, text FROM sheet_note WHERE sheet_id = ?"
                                + (asOf == null ? "" : " AND added_on <= ?") + " ORDER BY id DESC")) {
            ps.setString(1, sheet);
            if (asOf != null) {
                ps.setDate(2, Date.valueOf(asOf));
            }
            List<Note> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Note(rs.getLong(1), rs.getDate(2).toLocalDate().toString(), rs.getString(3), rs.getString(4)));
                }
            }
            ctx.json(out);
        }
    }

    /** POST /api/sheets/{id}/notes — adds a note; refused (400) when blank. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        NoteInput body = ctx.bodyAsClass(NoteInput.class);
        String text = body == null || body.text() == null ? "" : body.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("A note needs a text");
        }
        Note note = Database.transaction(c -> {
            // Locks the sheet's row (404 when there is none).
            Rollup.before(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_note (sheet_id, text, added_by, added_on) VALUES (?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, text);
                ps.setString(3, by);
                ps.setDate(4, Date.valueOf(today));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.change("NOTE_ADDED", sheet, by, "text=" + text);
            return new Note(id, today.toString(), by, text);
        });
        ctx.status(201).json(note);
    }
}
