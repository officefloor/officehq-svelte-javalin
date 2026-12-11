package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's notes: free texts, each stamped with the sheet's today when it was added and the user
 * who added it. Listed newest first; an as-of view lists only those added while the sheet's today
 * was on or before its date.
 */
public final class NoteController {

    private NoteController() {
    }

    static final int TEXT_MAX = 1000;

    /** A note on the sheet. */
    public record Note(long id, String addedOn, String addedBy, String text) {
    }

    /** Body of POST /api/sheets/{id}/notes. */
    public record NoteRequest(String text) {
    }

    /** GET /api/sheets/{id}/notes — the sheet's notes, newest first. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        LocalDate asOf = AsOf.of(ctx);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, added_on, added_by, text FROM sheet_note WHERE sheet_id = ? "
                                + "AND (CAST(? AS DATE) IS NULL OR added_on <= CAST(? AS DATE)) ORDER BY id DESC")) {
            java.sql.Date d = asOf == null ? null : java.sql.Date.valueOf(asOf);
            ps.setString(1, sheet);
            ps.setDate(2, d);
            ps.setDate(3, d);
            List<Note> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Note(rs.getLong(1), rs.getDate(2).toLocalDate().toString(), rs.getString(3),
                            rs.getString(4)));
                }
            }
            ctx.json(out);
        }
    }

    /** POST /api/sheets/{id}/notes — add a note; a blank one is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        NoteRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(NoteRequest.class);
        String text = body == null || body.text() == null ? "" : body.text().strip().replaceAll("\\s+", " ");
        if (text.isEmpty()) {
            throw new BadRequestResponse("A note needs some text");
        }
        if (text.length() > TEXT_MAX) {
            throw new BadRequestResponse("A note is at most " + TEXT_MAX + " characters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_note (sheet_id, added_on, added_by, text) VALUES (?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(today));
                ps.setString(3, user);
                ps.setString(4, text);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.commitAndRecord(c, Audit.entry("NOTE_ADDED", sheet, user, "text=" + text));
            ctx.status(201).json(new Note(id, today.toString(), user, text));
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
