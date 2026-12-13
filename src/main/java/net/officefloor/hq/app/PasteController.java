package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The paste box: lines of {@code name,amount,date,note} each make a claim, in order, for the named
 * person on the sheet, opened by the signed-in user as the open button would; a line matching one of
 * the person's DRAFTs (same date and note) updates its amount and opens it instead. The note may hold commas, the date may be blank (the sheet's entry date while set, else its today) and
 * the note may be absent.
 */
public final class PasteController {

    private PasteController() {
    }

    private record Line(long personId, String personName, ClaimController.Fields fields, String ref) {
    }

    /**
     * POST /api/sheets/{id}/paste {text} — one change: every line is checked by the claim form's rules
     * before anything is written, so one bad line (or one claim that cannot be opened) refuses the
     * whole paste. Answers {added}: how many lines went through.
     */
    public static void paste(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String pasted = body.get("text") == null ? "" : body.get("text").toString();
        List<String> raw = new ArrayList<>();
        for (String l : pasted.split("\\r?\\n|\\r")) {
            if (!l.isBlank()) {
                raw.add(l);
            }
        }
        if (raw.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                List<Line> lines = new ArrayList<>();
                java.util.Set<String> refs = new java.util.HashSet<>();
                int n = 0;
                for (String l : raw) {
                    n++;
                    Line line = check(c, sheet, l, n);
                    if (line.ref() != null && !refs.add(line.ref().toLowerCase(java.util.Locale.ROOT))) {
                        throw new BadRequestResponse("Line " + n + ": the reference " + line.ref() + " is given twice");
                    }
                    lines.add(line);
                }
                // Each line is matched against the claims as they stood before the paste: a person's
                // claim (not void or deleted) with the line's date and note. The newest such DRAFT not
                // taken by an earlier line is updated; matches with no DRAFT refuse the paste.
                List<Long> targets = new ArrayList<>();
                java.util.Set<Long> taken = new java.util.HashSet<>();
                n = 0;
                for (Line l : lines) {
                    n++;
                    Long target = null;
                    boolean matched = false;
                    try (java.sql.PreparedStatement ps = c.prepareStatement(
                            "SELECT id, status FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_date = ? "
                                    + "AND COALESCE(note, '') = ? AND status NOT IN ('VOID', 'DELETED') "
                                    + "ORDER BY list_seq DESC, id DESC")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, l.personId());
                        ps.setDate(3, java.sql.Date.valueOf(l.fields().date()));
                        ps.setString(4, l.fields().note() == null ? "" : l.fields().note());
                        try (java.sql.ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                matched = true;
                                long id = rs.getLong(1);
                                if (target == null && "DRAFT".equals(rs.getString(2)) && !taken.contains(id)) {
                                    target = id;
                                }
                            }
                        }
                    }
                    if (matched && target == null) {
                        throw new ConflictResponse("Line " + n + ": " + l.personName()
                                + " has no DRAFT claim with that date and note to update");
                    }
                    try {
                        ClaimController.refuseUsedRef(c, sheet, l.ref(), target);
                    } catch (BadRequestResponse e) {
                        throw new BadRequestResponse("Line " + n + ": " + e.getMessage());
                    }
                    if (target != null) {
                        taken.add(target);
                    }
                    targets.add(target);
                }
                // Then, in paste order, each claim is added (or its DRAFT edited) and opened by the
                // signed-in user as the open button would; any refusal refuses the whole paste.
                Audit.hold();
                n = 0;
                for (int i = 0; i < lines.size(); i++) {
                    Line l = lines.get(i);
                    Long target = targets.get(i);
                    n++;
                    long claimId;
                    if (target == null) {
                        Map<String, Object> claim = ClaimController.insert(c, sheet, user, l.personId(),
                                l.personName(), l.fields(), l.ref());
                        claimId = ((Number) claim.get("id")).longValue();
                    } else {
                        ClaimController.editAmount(c, sheet, user, target, l.fields().amount(), l.ref());
                        claimId = target;
                    }
                    try {
                        ClaimController.open(c, sheet, user, claimId);
                    } catch (io.javalin.http.HttpResponseException e) {
                        throw withLine(e, n);
                    }
                }
                c.commit();
                Audit.release();
                ctx.json(Map.of("added", lines.size()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                Audit.discard();
                throw e;
            }
        }
    }

    private static Line check(Connection c, String sheet, String line, int n) throws SQLException {
        String[] parts = line.split(",", 4);
        if (parts.length < 2) {
            throw new BadRequestResponse("Line " + n + ": give name,amount,date,note");
        }
        String name = parts[0].trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Line " + n + ": a name is required");
        }
        Map<String, Object> person = PersonController.findByName(c, sheet, name);
        if (person == null) {
            throw new BadRequestResponse("Line " + n + ": " + name + " is not on the sheet");
        }
        Map<String, Object> input = new HashMap<>();
        input.put("amount", parts[1]);
        input.put("date", parts.length > 2 ? parts[2] : "");
        // The note may end with " #<reference>": that part is the claim's external reference.
        String note = parts.length > 3 ? parts[3].trim() : "";
        String ref = null;
        int hash = note.lastIndexOf(" #");
        if (hash >= 0) {
            ref = ClaimController.ref(Map.of("ref", note.substring(hash + 2)));
            if (ref != null) {
                note = note.substring(0, hash);
            }
        }
        input.put("note", note);
        ClaimController.Fields f = ClaimController.fields(input, c, sheet);
        long personId = ((Number) person.get("id")).longValue();
        PeriodController.refuseIfClosed(c, sheet, ClaimController.dueByFor(c, sheet, personId, f.date()));
        PersonController.refuseIfRetired(c, sheet, personId, f.date());
        ClaimController.refuseBadCorrection(c, sheet, personId, f);
        return new Line(personId, (String) person.get("name"), f, ref);
    }

    /** The open button's refusal, told for the line it came from (its status and details kept). */
    private static io.javalin.http.HttpResponseException withLine(io.javalin.http.HttpResponseException e, int n) {
        return new io.javalin.http.HttpResponseException(e.getStatus(), "Line " + n + ": " + e.getMessage(),
                e.getDetails());
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
