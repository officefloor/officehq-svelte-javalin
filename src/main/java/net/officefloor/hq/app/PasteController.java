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
import java.util.List;
import java.util.Objects;

/**
 * The paste box: lines of name,amount,date,note (the note may hold commas; a blank date takes the
 * sheet's today; the note may be absent) each add a DRAFT claim, in order, for the person of that
 * name (on the sheet, matched as the person form matches names: trimmed, without regard to case).
 * Every line is checked first with exactly the claim form's rules; when any line fails nothing is
 * stored and nothing is audited. Blank lines are skipped; a paste with no lines is refused. A note
 * (trimmed) ending in " #<reference>" gives the claim that reference, which is not part of the note;
 * a reference already used on the sheet, or given twice in the paste (without regard to case),
 * refuses the whole paste.
 *
 * <p>Pasted claims arrive OPEN: each line's claim is added (CLAIM_ADDED) and then opened by the
 * signed-in user exactly as the open button would (unnumbered until settled, CLAIM_OPENED, then the
 * ROLLUP/TOTALS lines). A line naming a person, date and note that match one of their claims as it
 * stood before the paste (never one an earlier line added; VOID and DELETED claims never match)
 * updates that claim instead: the newest such DRAFT is edited to the line's amount (CLAIM_EDITED
 * when it changes) and opened; a line whose matches include no DRAFT refuses the paste. Any refusal
 * refuses the whole paste: nothing is stored and nothing is audited. added is how many lines went
 * through.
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

    /** POST /api/sheets/{id}/claims/paste {text} -> {added, claims} (claims, as they are now, in paste order). */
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
                // Each line's matches among the person's claims as they stood before the paste.
                List<Long> targets = new ArrayList<>();
                java.util.Set<Long> taken = new java.util.HashSet<>();
                for (Line l : lines) {
                    targets.add(matchedDraft(c, sheet, l, taken));
                }
                List<ClaimController.Claim> claims = Audit.allOrNothing(() -> {
                    List<ClaimController.Claim> done = new ArrayList<>();
                    c.setAutoCommit(false);
                    try {
                        for (int i = 0; i < lines.size(); i++) {
                            Line l = lines.get(i);
                            Long target = targets.get(i);
                            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                            long id;
                            if (target == null) {
                                LocalDate dueBy = SettingController.dueBy(c, sheet, l.personId(), l.claim().date());
                                id = insertClaim(c, sheet, l.personId(), l.claim(), dueBy);
                                ClaimController.log(c, sheet, user, id);
                                boolean late = PeriodController.markLateEntry(c, sheet, id);
                                Audit.record(ClaimController.claimLine("CLAIM_ADDED", sheet, user, l.person(), l.claim(), null)
                                        + ClaimController.refField(l.claim()));
                                if (late) {
                                    Audit.record(ClaimController.claimLine("LATE_ENTRY", sheet, user, l.person(), l.claim(), null));
                                }
                            } else {
                                id = target;
                                editDraft(c, sheet, user, l, id);
                            }
                            ClaimController.openWithoutRollup(c, sheet, user, id);
                            Rollup.record(c, sheet, user, before);
                            done.add(ClaimController.find(c, sheet, id));
                        }
                        c.commit();
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                    return done;
                });
                ctx.status(201).json(new Pasted(claims.size(), claims));
            }
        }
    }

    /**
     * The DRAFT a line updates: the newest of its person's claims with the line's date and note (as
     * they stood before the paste, not VOID or DELETED) that is a DRAFT no earlier line took; null
     * when the line matches no claim (it adds one). Matches with no such DRAFT refuse the paste (409).
     */
    private static Long matchedDraft(Connection c, String sheet, Line l, java.util.Set<Long> taken)
            throws SQLException {
        boolean matched = false;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, status FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_date = ?"
                        + " AND COALESCE(note, '') = ? AND status NOT IN ('VOID', 'DELETED') ORDER BY list_order DESC")) {
            ps.setString(1, sheet);
            ps.setLong(2, l.personId());
            ps.setDate(3, Date.valueOf(l.claim().date()));
            ps.setString(4, l.claim().note() == null ? "" : l.claim().note());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    matched = true;
                    long id = rs.getLong(1);
                    if ("DRAFT".equals(rs.getString(2)) && taken.add(id)) {
                        return id;
                    }
                }
            }
        }
        if (matched) {
            throw new ConflictResponse("the line for " + l.person() + " on " + l.claim().date()
                    + " matches a claim that is not a draft");
        }
        return null;
    }

    /**
     * Edits a matched DRAFT to the line's amount (and reference, when the line gives one) by the claim
     * editor's rules, writing CLAIM_EDITED when it changes.
     */
    private static void editDraft(Connection c, String sheet, String user, Line l, long id) throws SQLException {
        ClaimController.Claim was = ClaimController.find(c, sheet, id);
        if (was.lockedBy() != null && !was.lockedBy().equals(user)) {
            throw new ConflictResponse("the claim is being edited by " + was.lockedBy());
        }
        BigDecimal amount = l.claim().amount();
        String ref = l.claim().ref() != null ? l.claim().ref() : was.ref();
        if (l.claim().ref() != null) {
            ClaimController.refuseIfRefUsed(c, sheet, ref, id);
        }
        BigDecimal linesTotal = ClaimController.linesTotal(c, sheet, id);
        if (linesTotal != null && linesTotal.compareTo(amount) != 0) {
            throw new ConflictResponse("the claim has lines: its amount is their total, "
                    + ClaimController.money(linesTotal));
        }
        boolean changed = new BigDecimal(was.amount()).compareTo(amount) != 0 || !Objects.equals(ref, was.ref());
        if (!changed) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, ref = ?, ref_key = ?, locked_by = NULL, edited_by = ? "
                        + "WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
            ps.setBigDecimal(1, amount);
            ps.setString(2, ref);
            ps.setString(3, ClaimController.refKey(ref));
            ps.setString(4, user);
            ps.setLong(5, id);
            ps.setString(6, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("the claim is no longer a draft");
            }
        }
        Audit.record(ClaimController.claimLine("CLAIM_EDITED", sheet, user, l.person(),
                new ClaimController.Valid(amount, LocalDate.parse(was.date()), was.note(), was.corrects()),
                was.number()));
    }

    /** The id of the sheet's person with this name or alias, compared as the store compares names; null if none. */
    private static Long personNamed(Connection c, String sheet, String name) throws SQLException {
        return PersonController.namedOrAliased(c, sheet, name);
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
