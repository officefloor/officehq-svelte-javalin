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
 * The sheet's notes: texts added by its users, each kept with the sheet's today when it was added
 * and the user who added it. Listed newest first; shown as of a date ({@link AsOfView}), only the
 * notes added while the sheet's today was on or before that date. A blank note is refused.
 */
public final class NoteController {

    private NoteController() {
    }

    record NoteInput(String text) {
    }

    record Note(long id, String date, String user, String text) {
    }

    /** GET /api/sheets/{id}/notes -> [{id, date, user, text}] newest first. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        LocalDate asOf = AsOfView.date(ctx);
        List<Note> list = new ArrayList<>();
        try (Connection c = Database.live().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, added_on, added_by, text FROM sheet_note WHERE sheet_id = ?"
                                + (asOf == null ? "" : " AND added_on <= ?") + " ORDER BY id DESC")) {
            ps.setString(1, sheet);
            if (asOf != null) {
                ps.setDate(2, Date.valueOf(asOf));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Note(rs.getLong(1), rs.getDate(2).toLocalDate().toString(), rs.getString(3),
                            rs.getString(4)));
                }
            }
        }
        ctx.json(list);
    }

    /** POST /api/sheets/{id}/notes {text} -> {id, date, user, text}; a blank note is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        NoteInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(NoteInput.class);
        String text = normalise(in == null ? null : in.text());
        if (text.isEmpty()) {
            throw new BadRequestResponse("a note must not be blank");
        }
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        long id;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sheet_note (sheet_id, added_on, added_by, text) VALUES (?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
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
                Audit.record("NOTE_ADDED sheet=" + sheet + " by=" + user + " text=" + text);
            }
        }
        ctx.json(new Note(id, today.toString(), user, text));
    }

    /** A note as kept: trimmed, inner runs of white space made one space; "" for none. */
    static String normalise(String text) {
        return text == null ? "" : text.trim().replaceAll("\\s+", " ");
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
