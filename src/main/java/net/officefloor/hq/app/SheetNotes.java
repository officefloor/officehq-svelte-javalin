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
 * The sheet's notes: a text added by a user, kept with the sheet's today when it was added. Listed
 * newest first; under an as-of date only the notes added while the sheet's today was on or before it.
 */
public final class SheetNotes {

    private SheetNotes() {
    }

    public record NoteForm(String text) {
    }

    public record Note(String addedOn, String user, String text) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(of(c, sheet));
        }
    }

    /** Add a note (trimmed); a blank one is refused (400). */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        NoteForm form = ctx.bodyAsClass(NoteForm.class);
        String text = form == null || form.text() == null ? "" : form.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("A note cannot be blank");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_note (sheet_id, added_on, added_by, text) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(today));
                ps.setString(3, user);
                ps.setString(4, text);
                ps.executeUpdate();
            }
            Audit.change("NOTE_ADDED", sheet, user, "text=" + text);
            ctx.json(of(c, sheet));
        });
    }

    /** The sheet's notes, newest first; as of a date, those added on or before it. */
    static List<Note> of(Connection c, String sheet) throws SQLException {
        LocalDate asOf = AsOf.date();
        List<Note> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT added_on, added_by, text FROM sheet_note WHERE sheet_id = ?"
                        + (asOf == null ? "" : " AND added_on <= ?") + " ORDER BY seq DESC")) {
            ps.setString(1, sheet);
            if (asOf != null) {
                ps.setDate(2, Date.valueOf(asOf));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Note(rs.getDate(1).toLocalDate().toString(), rs.getString(2), rs.getString(3)));
                }
            }
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
