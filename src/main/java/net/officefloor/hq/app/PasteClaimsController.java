package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The paste box: lines of {@code name,amount,date,note}, each giving an OPEN claim for the named
 * person (matched as names are compared, by their name or an alias). The date may be blank for the sheet's entry date while set, else its today, the note
 * may be absent and may hold commas. Every line is checked first with the claim form's rules; if
 * any fails nothing is added and nothing is written. Otherwise, in order, each line's claim is
 * added (CLAIM_ADDED) and opened exactly as the open button would (CLAIM_OPENED with its rollup
 * lines). A line naming a person, date and note matching one of their claims as they stood before
 * the paste (not VOID or DELETED) updates the newest such DRAFT instead: edited to the line's
 * amount (CLAIM_EDITED when it changes) and opened; a line whose matches hold no DRAFT is refused.
 * Any refusal refuses the whole paste, writing nothing.
 */
public final class PasteClaimsController {

    private PasteClaimsController() {
    }

    /** The end of a pasted note giving a reference: a space, a hash, the reference. */
    private static final java.util.regex.Pattern REF = java.util.regex.Pattern.compile(" #([^#]*)$");

    /** One checked line, ready to insert. */
    private record Line(long personId, String person, BigDecimal amount, LocalDate date, String note, String ref,
            Long draftId) {
    }

    /** POST /api/sheets/{id}/claims/paste with body {"text"}: returns {added, people}. */
    public static void paste(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        PasteRequest req = ctx.bodyAsClass(PasteRequest.class);
        String text = req == null || req.text() == null ? "" : req.text();
        List<String[]> raw = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",", 4);
            if (parts.length < 2) {
                throw new BadRequestResponse("each line needs a name and an amount");
            }
            raw.add(parts);
        }
        if (raw.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate defaultDate = SettingsController.claimDefaultDate(c, sheet); // 404 when the sheet was never loaded; the entry date while set
            Map<String, Long> ids = new LinkedHashMap<>();
            Map<String, String> names = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY position, id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String key = PersonController.nameKey(rs.getString(2));
                        ids.putIfAbsent(key, rs.getLong(1));
                        names.putIfAbsent(key, rs.getString(2));
                    }
                }
            }
            // A line may name a person by an alias as well (aliases never equal a name).
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT a.alias, p.id, p.name FROM person_alias a JOIN person p ON p.id = a.person_id "
                            + "WHERE a.sheet_id = ? ORDER BY a.id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String key = PersonController.nameKey(rs.getString(1));
                        ids.putIfAbsent(key, rs.getLong(2));
                        names.putIfAbsent(key, rs.getString(3));
                    }
                }
            }
            // Check every line before writing anything.
            List<Line> lines = new ArrayList<>();
            java.util.Set<String> refs = new java.util.HashSet<>();
            for (String[] parts : raw) {
                String key = PersonController.nameKey(parts[0]);
                if (key.isEmpty() || !ids.containsKey(key)) {
                    throw new BadRequestResponse("no one named " + parts[0].strip() + " is on the sheet");
                }
                long personId = ids.get(key);
                ClaimController.ClaimRequest claim = new ClaimController.ClaimRequest(
                        parts[1], parts.length > 2 ? parts[2] : null, parts.length > 3 ? parts[3] : null, null);
                BigDecimal amount = ClaimController.signedAmount(claim);
                ClaimController.corrects(claim, amount); // a negative amount must name what it corrects
                LocalDate date = claim.date() == null || claim.date().isBlank()
                        ? defaultDate : SheetController.parseDate(claim.date());
                ClaimController.refuseIfClosed(c, sheet, SettingsController.dueBy(c, sheet, personId, date));
                PersonController.refuseIfRetired(c, sheet, personId, date);
                String note = claim.note() == null ? "" : claim.note().strip();
                // A note ending in " #<reference>" gives the claim's reference; that part is not the note.
                String ref = null;
                java.util.regex.Matcher m = REF.matcher(note);
                Long draftId = null;
                if (m.find()) {
                    ref = ClaimController.ref(new ClaimController.ClaimRequest(null, null, null, null, m.group(1)));
                    if (ref != null) {
                        note = note.substring(0, m.start()).strip();
                        if (!refs.add(ClaimController.refKey(ref))) {
                            throw new ConflictResponse("the reference " + ref + " is given twice in the paste");
                        }
                    }
                }
                // A claim of theirs (as it stood before the paste) with the same date and note: the
                // newest such DRAFT is updated; matches holding no DRAFT refuse the paste.
                List<String[]> matches = matches(c, sheet, personId, date, note);
                if (!matches.isEmpty()) {
                    String[] draft = matches.stream().filter(x -> x[1].equals("DRAFT")).findFirst().orElse(null);
                    if (draft == null) {
                        throw new ConflictResponse("the line for " + names.get(key) + " on " + date
                                + " matches a claim that is no longer a draft");
                    }
                    draftId = Long.parseLong(draft[0]);
                }
                if (ref != null) {
                    ClaimController.refuseIfRefUsed(c, sheet, ref, draftId);
                }
                lines.add(new Line(personId, names.get(key), amount, date, note, ref, draftId));
            }
            List<Rollup.Snapshot> before = new ArrayList<>();
            List<String> entries = new ArrayList<>();
            for (Line line : lines) {
                if (line.draftId() != null) {
                    update(c, sheet, user, line, before, entries);
                    open(c, sheet, user, line.draftId(), before, entries);
                    continue;
                }
                LocalDate dueBy = SettingsController.dueBy(c, sheet, line.personId(), line.date());
                boolean late = PeriodController.softClosedOn(c, sheet, dueBy);
                long claimId;
                before.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, ref, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, line.personId());
                    ps.setBigDecimal(3, line.amount());
                    ps.setDate(4, Date.valueOf(line.date()));
                    ps.setString(5, line.note());
                    ps.setDate(6, Date.valueOf(dueBy));
                    ps.setBoolean(7, late);
                    ps.setString(8, line.ref());
                    ps.setInt(9, SettingsController.termsFor(c, sheet, line.personId(), line.date()));
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        claimId = keys.getLong(1);
                        ClaimController.writeLog(c, sheet, user, claimId);
                    }
                }
                entries.add(Audit.line("CLAIM_ADDED", sheet, user, ClaimController.withRef(new String[] {"person", line.person(),
                        "amount", line.amount().toPlainString(), "date", line.date().toString()}, line.ref())));
                if (late) {
                    before.add(Rollup.take(c, sheet));
                    entries.add(Audit.line("LATE_ENTRY", sheet, user, "person", line.person(),
                            "amount", line.amount().toPlainString(), "date", line.date().toString()));
                }
                open(c, sheet, user, claimId, before, entries);
            }
            List<PersonController.Person> people = new ArrayList<>();
            for (long personId : lines.stream().map(Line::personId).distinct().toList()) {
                people.add(PersonController.find(c, sheet, personId));
            }
            Audit.commitSteps(c, sheet, user, before, entries);
            ctx.json(new Pasted(lines.size(), people));
        }
    }

    /**
     * The person's claims with the date and note, as the store holds them now (before the paste
     * writes), VOID and DELETED left out, newest first: each as {id, status}.
     */
    private static List<String[]> matches(Connection c, String sheet, long personId, LocalDate date, String note)
            throws SQLException {
        List<String[]> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, status FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_date = ? "
                        + "AND COALESCE(note, '') = ? AND status NOT IN ('VOID', 'DELETED') ORDER BY listed DESC, id DESC")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(date));
            ps.setString(4, note);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new String[] {Long.toString(rs.getLong(1)), rs.getString(2)});
                }
            }
        }
        return out;
    }

    /**
     * Edits a matched DRAFT to the line's amount (and its reference, when the line gives one) by the
     * edit's rules, writing CLAIM_EDITED when the amount changes.
     */
    private static void update(Connection c, String sheet, String user, Line line, List<Rollup.Snapshot> before,
            List<String> entries) throws SQLException {
        long claimId = line.draftId();
        ClaimController.Claim claim = ClaimController.find(c, sheet, claimId);
        if (!claim.status().equals("DRAFT")) {
            throw new ConflictResponse("a " + claim.status() + " claim cannot be edited");
        }
        String lockedBy;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                lockedBy = rs.getString(1);
            }
        }
        ClaimController.refuseIfLockedByOther(c, lockedBy, user);
        ClaimController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
        boolean changed = new BigDecimal(claim.amount()).compareTo(line.amount()) != 0;
        if (changed && LineController.hasLines(c, sheet, claimId)) {
            throw new ConflictResponse("a claim with lines has their total as its amount");
        }
        if (!changed && (line.ref() == null || line.ref().equals(claim.ref()))) {
            return;
        }
        Rollup.Snapshot snapshot = Rollup.take(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, ref = COALESCE(?, ref), edited_by = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBigDecimal(1, line.amount());
            ps.setString(2, line.ref());
            ps.setString(3, user);
            ps.setLong(4, claimId);
            ps.setString(5, sheet);
            ps.executeUpdate();
        }
        if (changed) {
            before.add(snapshot);
            entries.add(Audit.line("CLAIM_EDITED", sheet, user, "person", line.person(),
                    "amount", line.amount().toPlainString(), "date", claim.date()));
        }
    }

    /** Opens the claim as the open button would, adding its step (CLAIM_OPENED, then its figures). */
    private static void open(Connection c, String sheet, String user, long claimId, List<Rollup.Snapshot> before,
            List<String> entries) throws SQLException {
        ClaimController.StatusChange change = ClaimController.openOn(c, sheet, user, claimId);
        for (int i = 0; i < change.entries().size(); i++) {
            before.add(i == 0 ? change.before() : Rollup.take(c, sheet));
            entries.add(change.entries().get(i));
        }
    }

    /** Body of a paste: the pasted lines. */
    public record PasteRequest(String text) {
    }

    /** The result of a paste: how many lines went through (each added or updated, and opened), and each person they went to as stored. */
    public record Pasted(int added, List<PersonController.Person> people) {
    }
}
