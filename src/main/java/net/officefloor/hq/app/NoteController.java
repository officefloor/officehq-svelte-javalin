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
 * The sheet's notes: a text, who added it and the sheet's today when it was added. Under an as-of date
 * the list holds the notes added while the sheet's today was on or before that date (the history replay
 * of {@link History} keeps exactly those).
 */
public final class NoteController {

    private NoteController() {
    }

    /** The request body of a note. */
    public record NoteBody(String text) {
    }

    /** A note as the screen shows it. */
    public record Note(long id, String date, String user, String text) {
    }

    /** GET /api/sheets/{id}/notes — the sheet's notes, newest first. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(notes(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/notes — add a note (trimmed). Refused, writing nothing: a blank text (400). */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        NoteBody body = ctx.bodyAsClass(NoteBody.class);
        String text = body == null || body.text() == null ? "" : body.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("type a note");
        }
        if (text.length() > 2000) {
            throw new BadRequestResponse("the note is too long");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sheet_note (sheet_id, added_on, added_by, text) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(today));
                    ps.setString(3, user);
                    ps.setString(4, text);
                    ps.executeUpdate();
                }
                Audit.record("NOTE_ADDED sheet=" + sheet + " by=" + user + " text=" + text);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(notes(c, sheet));
        }
    }

    private static List<Note> notes(Connection c, String sheet) throws SQLException {
        List<Note> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, added_on, added_by, text FROM sheet_note WHERE sheet_id = ? ORDER BY id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Note(rs.getLong(1), rs.getDate(2).toLocalDate().toString(), rs.getString(3),
                            rs.getString(4)));
                }
            }
        }
        return out;
    }
}
