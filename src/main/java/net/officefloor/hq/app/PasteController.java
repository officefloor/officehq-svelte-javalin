package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The paste box: lines of {@code name,amount,date,note} each add a DRAFT claim, in order, for the
 * named person (matched as names are, trimmed and without regard to case). The date may be blank
 * (the sheet's entry date while set, else its today); the note may be absent and may hold commas (everything after the third
 * comma). Every line is checked first with the claim form's rules; one failing line refuses the
 * whole paste, which then adds and writes nothing. Blank lines are skipped. A note ending in
 * {@code " #<reference>"} gives the claim that external reference (not part of the note); a
 * reference already used on the sheet, or by an earlier line of the paste, refuses the paste.
 */
public final class PasteController {

    private PasteController() {
    }

    /** One checked line: the person it is for and its claim. */
    private record Line(long personId, String person, ClaimController.Valid claim, boolean lateEntry) {
    }

    /** POST /api/sheets/{id}/claims/paste — body {@code {"text": ...}}; answers {@code {"added": n}}. */
    public static void paste(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        PasteRequest body = ctx.bodyAsClass(PasteRequest.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<Line> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String[] raw = text.split("\\r?\\n", -1);
                java.util.Set<String> refs = new java.util.HashSet<>();
                for (int i = 0; i < raw.length; i++) {
                    if (raw[i].isBlank()) {
                        continue;
                    }
                    try {
                        Line l = check(c, sheet, raw[i]);
                        String key = ClaimController.refKey(l.claim().ref());
                        if (key != null && !refs.add(key)) {
                            throw new BadRequestResponse("The reference " + l.claim().ref() + " is given twice in the paste.");
                        }
                        lines.add(l);
                    } catch (HttpResponseException e) {
                        throw new BadRequestResponse("Line " + (i + 1) + ": " + e.getMessage());
                    }
                }
                if (lines.isEmpty()) {
                    throw new BadRequestResponse("Paste at least one line of name,amount,date,note.");
                }
                for (Line l : lines) {
                    insert(c, sheet, user, l);
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
        for (Line l : lines) {
            ClaimController.addedAudit(sheet, user, l.person(), l.claim());
            if (l.lateEntry()) {
                ClaimController.audit("LATE_ENTRY", sheet, user, l.person(), l.claim(), null);
            }
        }
        ctx.status(201).json(Map.of("added", lines.size()));
    }

    private static Line check(Connection c, String sheet, String raw) throws SQLException {
        String[] parts = raw.split(",", 4);
        if (parts.length < 2) {
            throw new BadRequestResponse("Enter the line as name,amount,date,note.");
        }
        String name = parts[0].trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter a name.");
        }
        String date = parts.length > 2 ? parts[2] : "";
        String note = parts.length > 3 ? parts[3].trim() : "";
        String ref = null;
        int hash = note.lastIndexOf(" #");
        if (hash >= 0 && !note.substring(hash + 2).isBlank()) {
            ref = note.substring(hash + 2);
            note = note.substring(0, hash);
        }
        ClaimController.Valid v = ClaimController.valid(c, sheet,
                new ClaimController.ClaimRequest(parts[1], date, note, null, ref));
        ClaimController.refuseIfRefUsed(c, sheet, v.ref(), null);
        long personId;
        String person;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("No one named " + name + " is on the sheet.");
                }
                personId = rs.getLong(1);
                person = rs.getString(2);
            }
        }
        PersonController.refuseIfRetired(c, sheet, personId, v.date());
        // The claim's period is the one containing the due-by it would be fixed with.
        java.time.LocalDate dueBy = ClaimController.dueByFor(c, sheet, personId, v.date());
        PeriodController.refuseIfClosed(c, sheet, dueBy);
        return new Line(personId, person, v, PeriodController.softClosed(c, sheet, dueBy));
    }

    private static void insert(Connection c, String sheet, String user, Line l) throws SQLException {
        ClaimController.Valid v = l.claim();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, ref, ref_key, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, l.personId());
            ps.setBigDecimal(3, v.amount());
            ps.setDate(4, Date.valueOf(v.date()));
            ps.setString(5, v.note());
            ps.setDate(6, Date.valueOf(ClaimController.dueByFor(c, sheet, l.personId(), v.date())));
            ps.setBoolean(7, l.lateEntry());
            ps.setString(8, v.ref());
            ps.setString(9, ClaimController.refKey(v.ref()));
            ps.setInt(10, ClaimController.termsFor(c, sheet, l.personId(), v.date()));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                ClaimController.logStatus(c, sheet, keys.getLong(1), user);
            }
        }
    }

    public record PasteRequest(String text) {
    }
}
