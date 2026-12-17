package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The paste box: lines of {@code name,amount,date,note} for the named person (matched as names are,
 * trimmed and without regard to case, by their name or an alias). The date may be blank (the
 * sheet's entry date while set, else its today); the note may be absent and may hold commas
 * (everything after the third comma). Every line is checked first with the claim form's rules;
 * blank lines are skipped. A note ending in {@code " #<reference>"} gives the claim that external
 * reference (not part of the note); a reference already used on the sheet, or by an earlier line of
 * the paste, refuses the paste.
 *
 * <p>A line whose person, date and note match one of that person's claims as they stood before the
 * paste (void and deleted claims never match; the paste's own lines never match each other) updates
 * the newest matching DRAFT to the line's amount (CLAIM_EDITED when it changes); a line whose
 * matches hold no DRAFT is an error. Any other line adds a claim (CLAIM_ADDED). Each claim is then
 * opened by the signed-in user exactly as the open button would, in paste order, each line followed
 * by the figures it moved. Any refusal, of a line or of an opening, refuses the whole paste, which
 * then changes and writes nothing.
 */
public final class PasteController {

    private PasteController() {
    }

    /** One checked line: the person it is for, its claim, and the DRAFT it updates (null to add one). */
    private record Line(int lineNo, long personId, String person, ClaimController.Valid claim, boolean lateEntry,
            Long draftId) {
    }

    /** POST /api/sheets/{id}/claims/paste — body {@code {"text": ...}}; answers {@code {"added": n}}. */
    public static void paste(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        PasteRequest body = ctx.bodyAsClass(PasteRequest.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<Line> lines = new ArrayList<>();
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                String[] raw = text.split("\\r?\\n", -1);
                java.util.Set<String> refs = new java.util.HashSet<>();
                for (int i = 0; i < raw.length; i++) {
                    if (raw[i].isBlank()) {
                        continue;
                    }
                    try {
                        Line l = check(c, sheet, raw[i], i + 1);
                        String key = ClaimController.refKey(l.claim().ref());
                        if (key != null && !refs.add(key)) {
                            throw new BadRequestResponse("The reference " + l.claim().ref() + " is given twice in the paste.");
                        }
                        lines.add(l);
                    } catch (HttpResponseException e) {
                        throw new BadRequestResponse("Line " + (i + 1) + ": " + e.getMessage());
                    }
                }
            }
            if (lines.isEmpty()) {
                throw new BadRequestResponse("Paste at least one line of name,amount,date,note.");
            }
            // A trial run of every line, rolled back and unaudited: any refusal refuses the paste.
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                Line at = null;
                try {
                    for (Line l : lines) {
                        at = l;
                        Audit.muted(() -> {
                            apply(c, sheet, user, l);
                            return null;
                        });
                    }
                } catch (HttpResponseException e) {
                    throw new BadRequestResponse("Line " + at.lineNo() + ": " + e.getMessage());
                } catch (SQLException | RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                } finally {
                    c.rollback();
                    c.setAutoCommit(true);
                }
            }
            // Each line for real: its own change, followed by the figures it moved.
            for (Line l : lines) {
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                try (Connection c = Database.dataSource().getConnection()) {
                    c.setAutoCommit(false);
                    try {
                        apply(c, sheet, user, l);
                        c.commit();
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
                Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
            }
        }
        ctx.status(201).json(Map.of("added", lines.size()));
    }

    /** Adds the line's claim, or edits its DRAFT, then opens it; audits as it goes. */
    private static void apply(Connection c, String sheet, String user, Line l) throws SQLException {
        long claimId;
        if (l.draftId() == null) {
            claimId = insert(c, sheet, user, l);
            ClaimController.addedAudit(sheet, user, l.person(), l.claim());
            if (l.lateEntry()) {
                ClaimController.audit("LATE_ENTRY", sheet, user, l.person(), l.claim(), null);
            }
        } else {
            claimId = l.draftId();
            edit(c, sheet, user, l);
        }
        ClaimController.open(c, sheet, claimId, user);
    }

    /** Edits the matched DRAFT to the line's amount (CLAIM_EDITED when it changes), as its edit would. */
    private static void edit(Connection c, String sheet, String user, Line l) throws SQLException {
        long claimId = l.draftId();
        BigDecimal amount = l.claim().amount();
        String corrects;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, locked_by, amount, due_by, corrects FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !"DRAFT".equals(rs.getString(1))) {
                    throw new ConflictResponse("The matching draft claim can no longer be edited.");
                }
                ClaimController.refuseIfLockedByOther(rs.getString(2), user);
                PeriodController.refuseIfClosed(c, sheet, rs.getDate(4).toLocalDate());
                if (rs.getBigDecimal(3).compareTo(amount) == 0) {
                    return;
                }
                corrects = rs.getString(5);
            }
        }
        BigDecimal lined = ClaimController.linesTotal(c, claimId);
        if (lined != null && lined.compareTo(amount) != 0) {
            throw new BadRequestResponse("The claim's amount is its lines added up (" + ClaimController.money(lined)
                    + "); add a line to change it.");
        }
        if ((amount.signum() < 0) != (corrects != null)) {
            throw new BadRequestResponse("A negative amount is a correction: enter it on the claim form.");
        }
        if (corrects != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT amount FROM claim WHERE sheet_id = ? AND number = ? AND status = 'SETTLED'")) {
                ps.setString(1, sheet);
                ps.setString(2, corrects);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        ClaimController.refuseIfOverCorrection(c, sheet, corrects, rs.getBigDecimal(1), amount, claimId);
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ?")) {
            ps.setBigDecimal(1, amount);
            ps.setString(2, user);
            ps.setLong(3, claimId);
            ps.executeUpdate();
        }
        ClaimController.audit("CLAIM_EDITED", sheet, user, l.person(),
                new ClaimController.Valid(amount, l.claim().date(), l.claim().note(), corrects), null);
    }

    /** The newest DRAFT of the person with the date and note; refused when matches hold none. */
    private static Long match(Connection c, String sheet, long personId, ClaimController.Valid v) throws SQLException {
        boolean any = false;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, status, note FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_date = ?"
                        + " AND status NOT IN ('VOID', 'DELETED') ORDER BY listed DESC")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(v.date()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String note = rs.getString(3) == null ? "" : rs.getString(3).trim();
                    if (!note.equals(v.note() == null ? "" : v.note())) {
                        continue;
                    }
                    if ("DRAFT".equals(rs.getString(2))) {
                        return rs.getLong(1);
                    }
                    any = true;
                }
            }
        }
        if (any) {
            throw new BadRequestResponse("It matches a claim that is no longer a draft.");
        }
        return null;
    }

    private static Line check(Connection c, String sheet, String raw, int lineNo) throws SQLException {
        String[] parts = raw.split(",", 4);
        if (parts.length < 2) {
            throw new BadRequestResponse("Enter the line as name,amount,date,note.");
        }
        String name = parts[0].trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter a name.");
        }
        String date = parts.length > 2 ? parts[2] : "";
        String note = parts.length > 3 ? parts[3].trim() : "";
        String ref = null;
        int hash = note.lastIndexOf(" #");
        if (hash >= 0 && !note.substring(hash + 2).isBlank()) {
            ref = note.substring(hash + 2);
            note = note.substring(0, hash);
        }
        ClaimController.Valid v = ClaimController.valid(c, sheet,
                new ClaimController.ClaimRequest(parts[1], date, note, null, ref));
        long personId;
        String person;
        Object[] match = PersonController.findByNameOrAlias(c, sheet, name);
        if (match == null) {
            throw new BadRequestResponse("No one named " + name + " is on the sheet.");
        }
        personId = (Long) match[0];
        person = (String) match[1];
        PersonController.refuseIfRetired(c, sheet, personId, v.date());
        Long draftId = match(c, sheet, personId, v);
        ClaimController.refuseIfRefUsed(c, sheet, v.ref(), draftId);
        // The claim's period is the one containing the due-by it would be fixed with.
        java.time.LocalDate dueBy = ClaimController.dueByFor(c, sheet, personId, v.date());
        PeriodController.refuseIfClosed(c, sheet, dueBy);
        return new Line(lineNo, personId, person, v, PeriodController.softClosed(c, sheet, dueBy), draftId);
    }

    private static long insert(Connection c, String sheet, String user, Line l) throws SQLException {
        ClaimController.Valid v = l.claim();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, ref, ref_key, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, l.personId());
            ps.setBigDecimal(3, v.amount());
            ps.setDate(4, Date.valueOf(v.date()));
            ps.setString(5, v.note());
            ps.setDate(6, Date.valueOf(ClaimController.dueByFor(c, sheet, l.personId(), v.date())));
            ps.setBoolean(7, l.lateEntry());
            ps.setString(8, v.ref());
            ps.setString(9, ClaimController.refKey(v.ref()));
            ps.setInt(10, ClaimController.termsFor(c, sheet, l.personId(), v.date()));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                ClaimController.logStatus(c, sheet, id, user);
                return id;
            }
        }
    }

    public record PasteRequest(String text) {
    }
}
