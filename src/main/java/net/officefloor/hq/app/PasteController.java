package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ConflictResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The paste box: lines of {@code name,amount,date,note} each make a claim, in order, for the
 * person of that name (matched as names are compared). The date may be blank (the sheet's entry date, or its
 * today when there is none);
 * the note may be absent and may hold commas. A note ending in {@code " #<reference>"} gives the claim
 * that reference (not part of the note), checked as the claim form checks it and refused when it
 * repeats one on the sheet or another line of the paste. Every line is checked first with the claim form's
 * rules; when any line fails, nothing is added and nothing is written to the audit file.
 * <p>
 * Pasted claims arrive OPEN: each line's claim is added and then opened by the signed-in user exactly
 * as the open button would, in paste order. A line whose person, date and note match one of that
 * person's claims as they stood before the paste (not VOID or DELETED) updates the newest matching
 * DRAFT instead — its amount set to the line's, then opened; a line whose matches hold no DRAFT is
 * refused. Any refusal refuses the whole paste.
 */
public final class PasteController {

    private PasteController() {
    }

    public record PasteInput(String text) {
    }

    /** The claims added, in the order of their lines. */
    public record Pasted(int added, List<ClaimController.Claim> claims) {
    }

    /** A checked line: its person, its input, and the DRAFT it updates (null: it adds a claim). */
    private record Line(long personId, ClaimController.ClaimInput input, Long draftId) {
    }

    /** POST /api/sheets/{id}/claims-paste — adds (or updates) and opens a claim per pasted line, or none. */
    public static void paste(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        PasteInput body = ctx.bodyAsClass(PasteInput.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<String[]> rows = new ArrayList<>();
        for (String raw : text.split("\\r?\\n")) {
            if (raw.isBlank()) {
                continue;
            }
            String[] parts = raw.split(",", 4);
            if (parts.length < 2) {
                throw new BadRequestResponse("Each line must be name,amount,date,note");
            }
            rows.add(parts);
        }
        if (rows.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,amount,date,note");
        }
        // The lines of a refused paste are dropped with its rolled-back transaction.
        Pasted pasted = Audit.held(() -> Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when the sheet does not exist; locks it for the whole paste
            // Check every line before anything is written: a refusal leaves no claim and no audit line.
            List<Line> lines = new ArrayList<>();
            Set<String> refs = new HashSet<>();
            for (String[] parts : rows) {
                String name = parts[0].trim();
                String note = parts.length > 3 ? parts[3].trim() : "";
                String ref = null;
                int hash = note.lastIndexOf(" #");
                if (hash >= 0 && ClaimController.ref(note.substring(hash + 2)) != null) {
                    ref = ClaimController.requireUniqueRef(c, sheet, note.substring(hash + 2), null);
                    if (!refs.add(ref.toLowerCase(Locale.ROOT))) {
                        throw new BadRequestResponse("The reference " + ref + " is given twice in the paste");
                    }
                    note = note.substring(0, hash).trim();
                }
                ClaimController.ClaimInput input = new ClaimController.ClaimInput(parts[1],
                        parts.length > 2 ? parts[2] : "", note, "", ref);
                PersonController.Person person = name.isEmpty() ? null : PersonController.byName(c, sheet, name);
                if (person == null) {
                    throw new BadRequestResponse("No person named " + name + " on the sheet");
                }
                ClaimController.Valid valid = ClaimController.check(c, sheet, input);
                PersonController.requireNotRetiredOn(c, sheet, person.id(), valid.date());
                Long draftId = draftMatch(c, sheet, person.id(), valid);
                if (draftId == null) {
                    ClaimController.requireOpenFor(c, sheet, person.id(), valid.date());
                }
                lines.add(new Line(person.id(), input, draftId));
            }
            List<ClaimController.Claim> claims = new ArrayList<>();
            for (Line line : lines) {
                long id = line.draftId() != null
                        ? ClaimController.editAmount(c, sheet, by, line.draftId(), line.input().amount()).id()
                        : ClaimController.insert(c, sheet, by, line.personId(), line.input()).id();
                claims.add(ClaimController.open(c, sheet, by, id));
            }
            return new Pasted(claims.size(), claims);
        }));
        ctx.status(201).json(pasted);
    }

    /**
     * The DRAFT a line updates: among the person's claims (not VOID or DELETED) with the line's date
     * and note, the newest DRAFT; null when none matches. Refused (409) when claims match but none is
     * a DRAFT. Read before anything is written, so no line matches another line's claim.
     */
    private static Long draftMatch(Connection c, String sheet, long personId, ClaimController.Valid valid)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, status FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_date = ?"
                        + " AND COALESCE(TRIM(note), '') = ? AND status NOT IN ('VOID', 'DELETED')"
                        + " ORDER BY listed DESC, id DESC")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(valid.date()));
            ps.setString(4, valid.note() == null ? "" : valid.note());
            boolean matched = false;
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    matched = true;
                    if ("DRAFT".equals(rs.getString(2))) {
                        return rs.getLong(1);
                    }
                }
            }
            if (matched) {
                throw new ConflictResponse("A pasted line matches a claim that is no longer a draft");
            }
            return null;
        }
    }
}
