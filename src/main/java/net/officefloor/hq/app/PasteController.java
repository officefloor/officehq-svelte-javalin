package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The paste box: lines of {@code name,amount,date,note} each add a DRAFT claim, in order, for the
 * person of that name on the sheet (compared as names are compared). The date may be blank (the
 * sheet's entry date while set, else its today) and the note may hold commas or be absent. Blank lines are skipped. Every line is
 * checked with the claim form's rules (a paste names no correction, so a negative amount is
 * refused) and the whole paste is one change: when any line is refused (404 for an unknown name)
 * nothing is stored and nothing is written to the audit file. Otherwise each claim is written as
 * CLAIM_ADDED, with its rollup lines, in order.
 *
 * <p>A note (its surrounding spaces removed) ending in {@code " #<reference>"} gives the claim that
 * external reference, which is not part of its note. A reference already used on the sheet, or by an
 * earlier line of the paste, comparing without regard to case, refuses the whole paste (409).
 */
public final class PasteController {

    private PasteController() {
    }

    record Result(int added, List<ClaimController.Claim> claims) {
    }

    /** POST /api/sheets/{id}/paste-claims {text} — add a draft claim per pasted line. */
    public static void paste(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        Object rawText = ctx.bodyAsClass(Map.class).get("text");
        List<String[]> lines = lines(rawText == null ? "" : rawText.toString());
        Result result = Database.transaction(c -> {
            LocalDate defaultDate = SettingsController.entryDefault(c, sheet);
            List<PersonController.Person> people = new ArrayList<>();
            List<ClaimController.Fields> fields = new ArrayList<>();
            java.util.Set<String> refs = new java.util.HashSet<>();
            for (String[] line : lines) {
                PersonController.Person person = PersonController.findByName(c, sheet, PersonController.name(line[0]));
                if (person == null) {
                    throw new HttpResponseException(404, "no one on this sheet is named " + line[0].strip());
                }
                Map<String, Object> body = new HashMap<>();
                body.put("amount", line[1]);
                body.put("date", line[2]);
                String note = line[3].strip();
                String ref = null;
                int hash = note.lastIndexOf(" #");
                if (hash >= 0 && !note.substring(hash + 2).isBlank()) {
                    ref = note.substring(hash + 2);
                    note = note.substring(0, hash);
                }
                body.put("note", note);
                body.put("ref", ref);
                ClaimController.Fields f = ClaimController.fields(body, defaultDate);
                ClaimController.refuseUnlessCorrects(c, sheet, person.id(), f);
                ClaimController.refuseIfRefUsed(c, sheet, f.ref(), null);
                if (f.ref() != null && !refs.add(f.ref().toLowerCase(java.util.Locale.ROOT))) {
                    throw new io.javalin.http.ConflictResponse("reference " + f.ref() + " is given twice in the paste");
                }
                people.add(person);
                fields.add(f);
            }
            List<String> audit = new ArrayList<>();
            List<ClaimController.Claim> claims = new ArrayList<>();
            Rollup.Snapshot before = Rollup.before(c, sheet);
            for (int i = 0; i < fields.size(); i++) {
                PersonController.Person person = people.get(i);
                ClaimController.Fields f = fields.get(i);
                // insert refuses a date inside a closed period or after the person's retirement.
                ClaimController.Claim added = ClaimController.insert(c, sheet, user, person.id(), f);
                claims.add(added);
                audit.addAll(Rollup.withLines(ClaimController.addedLines(f, added, sheet, user, person.name()), c, sheet, user, before));
                before = Rollup.now(c, sheet);
            }
            Audit.recordAndCommit(c, audit);
            return new Result(claims.size(), claims);
        });
        ctx.status(201).json(result);
    }

    /** The pasted lines, each split into name, amount, date and note; refused when there are none or one is short. */
    private static List<String[]> lines(String text) {
        List<String[]> lines = new ArrayList<>();
        for (String line : text.split("\\r?\\n|\\r")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",", 4);
            if (parts.length < 3) {
                throw new BadRequestResponse("each line must be name,amount,date,note");
            }
            lines.add(new String[] {parts[0], parts[1], parts[2], parts.length > 3 ? parts[3] : ""});
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        return lines;
    }
}
