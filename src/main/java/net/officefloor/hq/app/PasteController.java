package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The paste box: lines of {@code name,amount,date,note} each give a claim, in order, for the person
 * of that name on the sheet (compared as names are compared). The date may be blank (the sheet's
 * entry date while set, else its today) and the note may hold commas or be absent. Blank lines are
 * skipped. Every line is checked with the claim form's rules (a paste names no correction, so a
 * negative amount is refused) and the whole paste is one change: when any line is refused (404 for
 * an unknown name) nothing is stored and nothing is written to the audit file.
 *
 * <p>A line whose person, date and note match one of that person's claims as they stood before the
 * paste (never a VOID or DELETED one, nor one another line of the paste added) updates that claim:
 * the newest matching DRAFT is edited to the line's amount (CLAIM_EDITED when it changes) and
 * opened. A line whose matches include no DRAFT refuses the paste (409). Any other line adds a
 * claim (CLAIM_ADDED) and opens it. Each claim is opened by the signed-in user exactly as its open
 * button would, in paste order (CLAIM_OPENED with its number and the rollup lines); any refusal the
 * open button would give refuses the whole paste. Answers how many lines went through.
 *
 * <p>A note (its surrounding spaces removed) ending in {@code " #<reference>"} gives the claim that
 * external reference, which is not part of its note. A reference already used on the sheet (by any
 * claim but the one the line updates), or by an earlier line of the paste, comparing without regard
 * to case, refuses the whole paste (409).
 */
public final class PasteController {

    private PasteController() {
    }

    record Result(int added, List<ClaimController.Claim> claims) {
    }

    /** POST /api/sheets/{id}/paste-claims {text} — add (or update) and open a claim per pasted line. */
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
            List<Long> matched = new ArrayList<>(); // the DRAFT each line updates; null: it adds one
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
                // Nothing is written until every line is checked, so this sees the claims as before the paste.
                Long match = match(c, sheet, person.id(), f);
                ClaimController.refuseUnlessCorrects(c, sheet, person.id(), f, match);
                ClaimController.refuseIfRefUsed(c, sheet, f.ref(), match);
                if (f.ref() != null && !refs.add(f.ref().toLowerCase(java.util.Locale.ROOT))) {
                    throw new io.javalin.http.ConflictResponse("reference " + f.ref() + " is given twice in the paste");
                }
                people.add(person);
                fields.add(f);
                matched.add(match);
            }
            List<String> audit = new ArrayList<>();
            List<ClaimController.Claim> claims = new ArrayList<>();
            for (int i = 0; i < fields.size(); i++) {
                PersonController.Person person = people.get(i);
                ClaimController.Fields f = fields.get(i);
                Long match = matched.get(i);
                Rollup.Snapshot before = Rollup.before(c, sheet);
                long claimId;
                if (match == null) {
                    // insert refuses a date inside a closed period or after the person's retirement.
                    ClaimController.Claim added = ClaimController.insert(c, sheet, user, person.id(), f);
                    audit.addAll(Rollup.withLines(ClaimController.addedLines(f, added, sheet, user, person.name()), c, sheet, user, before));
                    claimId = added.id();
                } else {
                    claimId = match;
                    ClaimController.Fields edit = stored(c, sheet, claimId, f);
                    if (edit != null) {
                        ClaimController.Edited edited = ClaimController.editOn(c, sheet, user, claimId, edit, false);
                        audit.addAll(Rollup.withLines(edited.line(), c, sheet, user, before));
                    }
                }
                Map.Entry<ClaimController.Claim, List<String>> opened = ClaimController.openOn(c, sheet, user, claimId);
                claims.add(opened.getKey());
                audit.addAll(opened.getValue());
            }
            Audit.recordAndCommit(c, audit);
            return new Result(claims.size(), claims);
        });
        ctx.status(201).json(result);
    }

    /**
     * The claim a line updates: the newest DRAFT of the person with the line's date and note, among
     * their claims that are neither VOID nor DELETED; null when none of those match. Refused (409)
     * when some match but none is a DRAFT.
     */
    private static Long match(Connection c, String sheet, long personId, ClaimController.Fields f) throws SQLException {
        boolean any = false;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, status FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_date = ? "
                        + "AND COALESCE(note, '') = ? AND status NOT IN ('VOID', 'DELETED') ORDER BY list_order DESC, id DESC")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(f.date()));
            ps.setString(4, f.note() == null ? "" : f.note());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    any = true;
                    if ("DRAFT".equals(rs.getString(2))) {
                        return rs.getLong(1);
                    }
                }
            }
        }
        if (any) {
            throw new io.javalin.http.ConflictResponse("a line matches a claim that is no longer a DRAFT");
        }
        return null;
    }

    /**
     * The fields a matched DRAFT is edited to: as stored, with the line's amount (and its reference
     * when it gives one); null when that changes nothing.
     */
    private static ClaimController.Fields stored(Connection c, String sheet, long claimId, ClaimController.Fields line)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount, claim_date, note, corrects, ref, tags FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("no such claim on this sheet");
                }
                BigDecimal amount = rs.getBigDecimal(1);
                String ref = line.ref() != null ? line.ref() : rs.getString(5);
                boolean same = amount.compareTo(line.amount()) == 0 && java.util.Objects.equals(ref, rs.getString(5));
                if (same) {
                    return null;
                }
                return new ClaimController.Fields(line.amount(), rs.getDate(2).toLocalDate(), rs.getString(3),
                        rs.getString(4), ref, rs.getString(6));
            }
        }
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
