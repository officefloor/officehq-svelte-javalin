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
 * The paste box: lines of name,amount,date,note (the note may hold commas; a blank date takes the
 * sheet's today; the note may be absent) each add a DRAFT claim, in order, for the person of that
 * name (on the sheet, matched as the person form matches names: trimmed, without regard to case).
 * Every line is checked first with exactly the claim form's rules; when any line fails nothing is
 * stored and nothing is audited. Blank lines are skipped; a paste with no lines is refused. A note
 * (trimmed) ending in " #<reference>" gives the claim that reference, which is not part of the note;
 * a reference already used on the sheet, or given twice in the paste (without regard to case),
 * refuses the whole paste.
 */
public final class PasteController {

    private PasteController() {
    }

    record PasteInput(String text) {
    }

    record Pasted(int added, List<ClaimController.Claim> claims) {
    }

    private record Line(long personId, String person, ClaimController.Valid claim) {
    }

    /** POST /api/sheets/{id}/claims/paste {text} -> {added, claims} (claims in the order added). */
    public static void paste(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PasteInput in = ctx.bodyAsClass(PasteInput.class);
        String text = in == null || in.text() == null ? "" : in.text();
        List<String[]> rows = new ArrayList<>();
        int n = 0;
        for (String raw : text.split("\\r?\\n|\\r")) {
            n++;
            if (raw.isBlank()) {
                continue;
            }
            String[] f = raw.split(",", 4);
            if (f.length < 2) {
                throw new BadRequestResponse("line " + n + " must be name,amount,date,note");
            }
            rows.add(f);
        }
        if (rows.isEmpty()) {
            throw new BadRequestResponse("paste at least one line of name,amount,date,note");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                List<Line> lines = new ArrayList<>();
                java.util.Set<String> refs = new java.util.HashSet<>();
                for (String[] f : rows) {
                    String name = f[0].trim();
                    if (name.isEmpty()) {
                        throw new BadRequestResponse("each line needs a name");
                    }
                    String note = f.length > 3 ? f[3].trim() : "";
                    String ref = null;
                    int hash = note.lastIndexOf(" #");
                    if (hash >= 0 && !note.substring(hash + 2).isBlank()) {
                        ref = note.substring(hash + 2);
                        note = note.substring(0, hash);
                    }
                    ClaimController.Valid claim = ClaimController.valid(new ClaimController.ClaimInput(
                            f[1], f.length > 2 ? f[2] : "", note, null, ref), sheet);
                    ClaimController.refuseIfRefUsed(c, sheet, claim.ref(), null);
                    if (claim.ref() != null && !refs.add(ClaimController.refKey(claim.ref()))) {
                        throw new ConflictResponse("the reference " + claim.ref() + " is given twice in the paste");
                    }
                    Long personId = personNamed(c, sheet, name);
                    if (personId == null) {
                        throw new BadRequestResponse("no person named " + name + " on the sheet");
                    }
                    PeriodController.refuseIfClosed(c, sheet,
                            SettingController.dueBy(c, sheet, personId, claim.date()));
                    PersonController.refuseIfRetired(c, sheet, personId, claim.date());
                    lines.add(new Line(personId, PersonController.find(c, sheet, personId).name(), claim));
                }
                List<Long> ids = new ArrayList<>();
                List<Boolean> late = new ArrayList<>();
                List<Rollup.Snapshot> snapshots = new ArrayList<>();
                c.setAutoCommit(false);
                try {
                    for (Line l : lines) {
                        snapshots.add(Rollup.snapshot(c, sheet));
                        LocalDate dueBy = SettingController.dueBy(c, sheet, l.personId(), l.claim().date());
                        long id = insertClaim(c, sheet, l.personId(), l.claim(), dueBy);
                        ClaimController.log(c, sheet, user, id);
                        late.add(PeriodController.markLateEntry(c, sheet, id));
                        ids.add(id);
                    }
                    snapshots.add(Rollup.snapshot(c, sheet));
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                List<ClaimController.Claim> claims = new ArrayList<>();
                for (int i = 0; i < lines.size(); i++) {
                    Line l = lines.get(i);
                    Audit.record(ClaimController.claimLine("CLAIM_ADDED", sheet, user, l.person(), l.claim(), null)
                            + ClaimController.refField(l.claim()));
                    if (late.get(i)) {
                        Audit.record(ClaimController.claimLine("LATE_ENTRY", sheet, user, l.person(), l.claim(), null));
                    }
                    Rollup.record(sheet, user, snapshots.get(i), snapshots.get(i + 1));
                    claims.add(ClaimController.find(c, sheet, ids.get(i)));
                }
                ctx.status(201).json(new Pasted(claims.size(), claims));
            }
        }
    }

    /** The id of the sheet's person with this name, compared as the store compares names; null if none. */
    private static Long personNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static long insertClaim(Connection c, String sheet, long personId, ClaimController.Valid claim,
            LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, ref, ref_key, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, claim.amount());
            ps.setDate(4, Date.valueOf(claim.date()));
            ps.setString(5, claim.note());
            ps.setDate(6, Date.valueOf(dueBy));
            ps.setString(7, claim.ref());
            ps.setString(8, ClaimController.refKey(claim.ref()));
            ps.setInt(9, SettingController.termsOf(c, sheet, personId, claim.date()));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
