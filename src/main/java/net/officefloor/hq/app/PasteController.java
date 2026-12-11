package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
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
 * The paste box: lines of {@code name,amount,date,note} (the note may hold commas, may be absent, and
 * may end in {@code " #<reference>"}, the claim's external reference, which is not part of the note;
 * a blank date is the sheet's entry date while set, else its today) each add a DRAFT claim, in order, for the person of that name
 * (matched as the person form matches names: without surrounding spaces, regardless of case). Every
 * line is checked first with the claim form's rules; if any fails nothing is stored and no audit
 * record is written. A reference already on the sheet, or given twice in the paste (without regard
 * to case), refuses the whole paste.
 */
public final class PasteController {

    private static final int MAX_LINES = 1000;

    private PasteController() {
    }

    /** Body of POST /api/sheets/{id}/paste-claims. */
    public record PasteRequest(String text) {
    }

    /** A paste done: the claims it added, in the order of the lines. */
    public record Pasted(int added, List<ClaimController.Claim> claims) {
    }

    private record Line(String name, ClaimController.Valid claim) {
    }

    /** A checked line: the person it is for (by id, and their name as stored) and the claim's date. */
    private record Target(long personId, String name, LocalDate date) {
    }

    /** POST /api/sheets/{id}/paste-claims — add a draft claim for every pasted line, or none. */
    public static void paste(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        PasteRequest body = ctx.bodyAsClass(PasteRequest.class);
        List<Line> lines = parse(body == null ? null : body.text());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                Rollup.Snapshot before = Rollup.take(c, sheet);
                LocalDate entry = SheetController.entryDefault(c, sheet); // refuses an unknown sheet
                // Check every line before adding any.
                List<Target> targets = new ArrayList<>();
                java.util.Set<String> refs = new java.util.HashSet<>();
                for (Line line : lines) {
                    String ref = line.claim().ref();
                    if (ref != null && !refs.add(ref.toLowerCase(java.util.Locale.ROOT))) {
                        throw new ConflictResponse("The reference " + ref + " is given twice in the paste");
                    }
                    ClaimController.refuseIfRefUsed(c, sheet, ref, null);
                    Object[] found = find(c, sheet, line.name());
                    if (found == null) {
                        throw new ConflictResponse("No one named " + line.name() + " is on the sheet");
                    }
                    long personId = (Long) found[0];
                    LocalDate date = line.claim().date() != null ? line.claim().date() : entry;
                    PeriodController.refuseIfClosed(c, sheet, ClaimController.dueBy(c, sheet, personId, date));
                    PersonController.refuseIfRetired(c, sheet, personId, date);
                    ClaimController.refuseIfNotCorrecting(c, sheet, personId, line.claim());
                    targets.add(new Target(personId, (String) found[1], date));
                }
                List<String> audit = new ArrayList<>();
                List<Long> claimIds = new ArrayList<>();
                List<LocalDate> dueBys = new ArrayList<>();
                List<Boolean> lates = new ArrayList<>();
                for (int i = 0; i < lines.size(); i++) {
                    ClaimController.Valid claim = lines.get(i).claim();
                    long personId = targets.get(i).personId();
                    LocalDate date = targets.get(i).date();
                    int terms = ClaimController.terms(c, sheet, personId, date);
                    LocalDate dueBy = HolidayController.businessDaysAfter(c, sheet, date, terms);
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, ref, terms) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, sheet);
                        ps.setLong(2, personId);
                        ps.setBigDecimal(3, claim.amount());
                        ps.setDate(4, Date.valueOf(date));
                        ps.setString(5, claim.note());
                        ps.setString(6, claim.corrects());
                        ps.setDate(7, Date.valueOf(dueBy));
                        ps.setString(8, claim.ref());
                        ps.setInt(9, terms);
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            claimIds.add(keys.getLong(1));
                        }
                    }
                    dueBys.add(dueBy);
                    ClaimLog.append(c, sheet, claimIds.get(i), user);
                    audit.add(ClaimController.addedEntry(sheet, user, targets.get(i).name(), claim.amount(),
                            date, claim.ref()));
                    boolean late = ClaimController.markLate(c, sheet, claimIds.get(i), dueBy);
                    lates.add(late);
                    if (late) {
                        audit.add(ClaimController.auditEntry("LATE_ENTRY", sheet, user, targets.get(i).name(),
                                claim.amount(), date, null));
                    }
                }
                audit.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                Audit.commitAndRecord(c, audit);
                List<ClaimController.Claim> added = new ArrayList<>();
                for (int i = 0; i < lines.size(); i++) {
                    ClaimController.Valid claim = lines.get(i).claim();
                    long id = claimIds.get(i);
                    added.add(new ClaimController.Claim(id, targets.get(i).personId(), claim.amount().toPlainString(),
                            targets.get(i).date().toString(), claim.note(), "DRAFT", null, null, null, false, null,
                            claim.corrects(), dueBys.get(i).toString(), ClaimLog.of(c, id), null, 0, null).late(lates.get(i)).withRef(claim.ref()));
                }
                ctx.status(201).json(new Pasted(added.size(), added));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The pasted lines, each checked with the claim form's rules; blank lines are skipped. */
    private static List<Line> parse(String text) {
        if (text == null || text.isBlank()) {
            throw new BadRequestResponse("Paste at least one line of name,amount,date,note");
        }
        List<Line> lines = new ArrayList<>();
        int number = 0;
        for (String raw : text.split("\\r?\\n")) {
            number++;
            if (raw.isBlank()) {
                continue;
            }
            String[] f = raw.split(",", 4);
            if (f.length < 2) {
                throw new BadRequestResponse("Line " + number + " needs at least a name and an amount");
            }
            String name = f[0].trim();
            if (name.isEmpty()) {
                throw new BadRequestResponse("Line " + number + " has no name");
            }
            String date = f.length > 2 ? f[2] : null;
            String note = f.length > 3 ? f[3].strip() : "";
            String ref = null;
            int hash = note.lastIndexOf(" #");
            if (hash >= 0 && !note.substring(hash + 2).isBlank()) {
                ref = note.substring(hash + 2);
                note = note.substring(0, hash);
            }
            ClaimController.Valid claim;
            try {
                claim = ClaimController.valid(new ClaimController.ClaimRequest(f[1], date, note, null, ref, null));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("Line " + number + ": " + e.getMessage());
            }
            lines.add(new Line(name, claim));
            if (lines.size() > MAX_LINES) {
                throw new BadRequestResponse("At most " + MAX_LINES + " lines can be pasted at once");
            }
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,amount,date,note");
        }
        return lines;
    }

    /** The id and name of the person on the sheet with this name or alias (regardless of case); null when none. */
    private static Object[] find(Connection c, String sheet, String name) throws SQLException {
        Long id = PersonController.findByNameOrAlias(c, sheet, name);
        if (id == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? AND id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Object[] {rs.getLong(1), rs.getString(2)} : null;
            }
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
