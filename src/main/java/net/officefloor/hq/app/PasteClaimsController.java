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
 * The paste box: lines of {@code name,amount,date,note}, each adding a DRAFT claim for the named
 * person (matched as names are compared, by their name or an alias). The date may be blank for the sheet's entry date while set, else its today, the note
 * may be absent and may hold commas. Every line is checked first with the claim form's rules; if
 * any fails nothing is added and nothing is written. Otherwise each claim is added, in order, and
 * written as CLAIM_ADDED.
 */
public final class PasteClaimsController {

    private PasteClaimsController() {
    }

    /** The end of a pasted note giving a reference: a space, a hash, the reference. */
    private static final java.util.regex.Pattern REF = java.util.regex.Pattern.compile(" #([^#]*)$");

    /** One checked line, ready to insert. */
    private record Line(long personId, String person, BigDecimal amount, LocalDate date, String note, String ref) {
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
                if (m.find()) {
                    ref = ClaimController.ref(new ClaimController.ClaimRequest(null, null, null, null, m.group(1)));
                    if (ref != null) {
                        note = note.substring(0, m.start()).strip();
                        if (!refs.add(ClaimController.refKey(ref))) {
                            throw new ConflictResponse("the reference " + ref + " is given twice in the paste");
                        }
                        ClaimController.refuseIfRefUsed(c, sheet, ref, null);
                    }
                }
                lines.add(new Line(personId, names.get(key), amount, date, note, ref));
            }
            List<Rollup.Snapshot> before = new ArrayList<>();
            List<String> entries = new ArrayList<>();
            for (Line line : lines) {
                LocalDate dueBy = SettingsController.dueBy(c, sheet, line.personId(), line.date());
                boolean late = PeriodController.softClosedOn(c, sheet, dueBy);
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
                        ClaimController.writeLog(c, sheet, user, keys.getLong(1));
                    }
                }
                entries.add(Audit.line("CLAIM_ADDED", sheet, user, ClaimController.withRef(new String[] {"person", line.person(),
                        "amount", line.amount().toPlainString(), "date", line.date().toString()}, line.ref())));
                if (late) {
                    before.add(Rollup.take(c, sheet));
                    entries.add(Audit.line("LATE_ENTRY", sheet, user, "person", line.person(),
                            "amount", line.amount().toPlainString(), "date", line.date().toString()));
                }
            }
            List<PersonController.Person> people = new ArrayList<>();
            for (long personId : lines.stream().map(Line::personId).distinct().toList()) {
                people.add(PersonController.find(c, sheet, personId));
            }
            Audit.commitSteps(c, sheet, user, before, entries);
            ctx.json(new Pasted(lines.size(), people));
        }
    }

    /** Body of a paste: the pasted lines. */
    public record PasteRequest(String text) {
    }

    /** The result of a paste: how many claims were added, and each person they went to as stored. */
    public record Pasted(int added, List<PersonController.Person> people) {
    }
}
