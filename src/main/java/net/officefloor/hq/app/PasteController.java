package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The paste box: lines of {@code name,amount,date,note} each make a DRAFT claim, in order, for the
 * named person on the sheet. The note may hold commas, the date may be blank (the sheet's entry date while set, else its today) and
 * the note may be absent.
 */
public final class PasteController {

    private PasteController() {
    }

    private record Line(long personId, String personName, ClaimController.Fields fields, String ref) {
    }

    /**
     * POST /api/sheets/{id}/paste {text} — one change: every line is checked by the claim form's rules
     * before anything is written, so one bad line refuses the whole paste. Answers {added}.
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
                Rollup.Snapshot before = Rollup.before(c, sheet);
                for (Line l : lines) {
                    ClaimController.insert(c, sheet, user, l.personId(), l.personName(), l.fields(), l.ref());
                }
                Rollup.audit(c, sheet, user, before);
                c.commit();
                ctx.json(Map.of("added", lines.size()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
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
        try {
            ClaimController.refuseUsedRef(c, sheet, ref, null);
        } catch (BadRequestResponse e) {
            throw new BadRequestResponse("Line " + n + ": " + e.getMessage());
        }
        return new Line(personId, (String) person.get("name"), f, ref);
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
