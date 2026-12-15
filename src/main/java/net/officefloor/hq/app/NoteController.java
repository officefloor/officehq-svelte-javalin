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
import java.util.Map;

/**
 * The sheet's notes: a text, with who added it and the sheet's today when it was added. Under an as-of
 * date the list holds the notes added while the sheet's today was on or before that date.
 */
public final class NoteController {

    private NoteController() {
    }

    record AddNote(String sheet, String user, String text) {
    }

    record Note(long id, String addedOn, String user, String text) {
    }

    /** GET /api/sheets/{sheet}/notes -> [{id, addedOn, user, text}], newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        LocalDate asof = AsOfView.of(ctx);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT id, added_on, added_by, text FROM sheet_note WHERE sheet_id = ?"
                        + (asof == null ? "" : " AND added_on <= ?") + " ORDER BY id DESC")) {
            ps.setString(1, sheet);
            if (asof != null) {
                ps.setDate(2, Date.valueOf(asof));
            }
            List<Note> list = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Note(rs.getLong(1), rs.getDate(2).toLocalDate().toString(), rs.getString(3), rs.getString(4)));
                }
            }
            ctx.json(list);
        }
    }

    /** POST /api/notes {sheet, user, text} -> the note; a blank text is refused (400). */
    public static void add(Context ctx) throws SQLException {
        AddNote body = ctx.bodyAsClass(AddNote.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String text = trimmed(body.text());
        if (text.isEmpty()) {
            throw new BadRequestResponse("A note cannot be blank");
        }
        SheetController.today(sheet); // the sheet must exist
        Note note;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // locks the sheet's row
                LocalDate today;
                try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        today = rs.getDate(1).toLocalDate();
                    }
                }
                long id;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sheet_note (sheet_id, added_by, added_on, text) VALUES (?, ?, ?, ?)",
                        java.sql.Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setString(2, user);
                    ps.setDate(3, Date.valueOf(today));
                    ps.setString(4, text);
                    ps.executeUpdate();
                    try (ResultSet rs = ps.getGeneratedKeys()) {
                        rs.next();
                        id = rs.getLong(1);
                    }
                }
                Audit.record("NOTE_ADDED sheet=" + sheet + " by=" + user + " text=" + text);
                c.commit();
                note = new Note(id, today.toString(), user, text);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(note);
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
