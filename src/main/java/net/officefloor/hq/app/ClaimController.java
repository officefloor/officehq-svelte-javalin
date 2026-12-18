package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Claims a person on a sheet has made. A claim has an amount (required; a number with up to two
 * decimals; below 0.00 only for a correction, see below), a date (the sheet's today when none is given) and a note (may be
 * empty). Claims are listed newest first (a moved claim counts as its new person's newest). Amounts travel as strings with two decimals.
 *
 * <p>A claim has a status: it starts as DRAFT, can be opened (OPEN) and then settled (SETTLED);
 * a DRAFT, OPEN or PENDING claim can be voided (VOID); a DRAFT claim can be deleted (DELETED, CLAIM_DELETED: it
 * counts nowhere and cannot be edited, opened or voided) and, on the sheet-today it was deleted, restored to DRAFT
 * (CLAIM_RESTORED; a later day is refused, 422); a steward may also void a SETTLED claim within 7 days of its
 * settlement (its status log's SETTLED date) by the sheet's today — anyone else is refused (403), a later day (422) —
 * its frozen figure leaves every total, it keeps its number and CLAIM_VOIDED ends {@code reversed=<frozen>}. VOID is final. A status change that is
 * not allowed is refused (409) and writes nothing.
 *
 * <p>Only a DRAFT claim can be edited; editing any other is refused (409) and writes nothing. To
 * change an open claim, void it and add a new one.
 *
 * <p>Settling or approving a claim gives it the sheet's next number in its fiscal year ({@code FY2026-1}, {@code FY2026-2}, ...;
 * no gaps, never reused; numbers given before as 1, 2, ... stay), or, while
 * period numbering is on, the next in its period ({@code P1-1}, ...; {@code X-1}, ... for a claim in
 * no period; see {@link #nextNumber}); an OPEN, PENDING or REVIEW claim has none (claims numbered before keep theirs) and a voided claim keeps the one it had. Audit lines about a numbered claim end with {@code number=<n>}.
 *
 * <p>Settling a claim freezes its due: its amount at the rate of the grade its person had on the
 * claim's date, in force on that date (the rate whose from-date is the latest on or before it) at that moment,
 * rounded to cents by the sheet's rounding policy ({@link Rounding}), is stored and later rate changes do not alter it. A claim settled while
 * its grade has no rate in force on its date has no frozen due (shown n/a, and live from then on). The CLAIM_SETTLED line
 * ends with {@code due=<due>} ({@code due=n/a} when there was no rate).
 *
 * <p>Rounding: a claim dated before the sheet's policy date (its today when none is set) rounds half
 * up; one dated on or after it, half to even. That decides every rounding of its live figures (the
 * rate step and the late charge). A correction rounds by the date of the claim it corrects.
 *
 * <p>Due-by: fixed when a claim is created, the terms-th business day after its date (counting from the
 * day after, skipping Saturdays, Sundays and the sheet's holidays then; {@link HolidayController#dueBy}),
 * the terms being those in force on the day it was created (the sheet's today then, kept as its
 * created_on): its person's own on that day, else those of the grade they had that day (the sheet's
 * terms on that day when the grade has none of its own); later changes to the terms, the holidays or the claim's date
 * leave it as it is.
 *
 * <p>Late charge: an OPEN claim past its due-by gains the sheet's
 * late percent in force on each 30-day boundary (due-by plus 30, 60 ... days) of its figure (its bound figure,
 * else its live due) plus the charges of the boundaries before it (compounding) for every full 30 days it is overdue, each rounded like a due, summed and added on top ({@link Late}). A statement binds the due as shown, charge
 * and floor included: while bound, the charge no longer follows the sheet's today. Settling freezes the figure with its charge.
 *
 * <p>Opening a claim records who opened it ({@code openedBy}); voiding clears it. Four eyes: the
 * user who opened a claim cannot settle it — that is refused (403) and writes nothing. Nor can the
 * user who last edited it ({@code edited_by}, set by the claim form or the row's amount entry)
 * settle or approve it.
 *
 * <p>Clerk limit: a user whose role on the sheet is clerk (the default) can settle a claim only
 * when the due it would freeze is at or below the sheet's clerk limit (none set: no limit; a due
 * of n/a is within any limit); above it the claim goes to PENDING instead (CLAIM_PENDING) and
 * nothing is frozen. A steward settles anything. A steward other than its opener approves a PENDING
 * claim (SETTLED, its live figure frozen with its late charge; CLAIM_APPROVED ending {@code due=<due>}),
 * or any steward rejects it with a reason (back to OPEN, bound again by the last statement if that
 * included it; CLAIM_REJECTED ending {@code reason=<reason>}); otherwise refused (403). A PENDING
 * claim counts as open in every total (late charge, overdue, hold) but is not bound by a statement:
 * it shows and totals its live figure.
 *
 * <p>Review threshold: a claim whose due (as the note threshold judges it) is above the sheet's review
 * threshold in force on its date goes to REVIEW when opened instead of OPEN (CLAIM_REVIEW, no number yet),
 * recording who opened it. A steward's review makes it OPEN (CLAIM_REVIEWED, then CLAIM_OPENED with its
 * number); anyone else is refused (403). A REVIEW claim counts in no total, cannot be edited, settled or
 * split, and can be voided. Bulk open counts a claim that went to REVIEW as opened.
 *
 * <p>Proofs: a claim has a proofs count, raised by one at a time ({@link #addProof}). A claim whose due
 * is above the sheet's proof threshold in force on its date cannot be settled or approved while its
 * proofs count is 0 — refused (422) before the clerk limit is considered, so it never goes to PENDING.
 *
 * <p>Corrections: a claim with a negative amount is a correction. It must name ({@code corrects}),
 * by number, a SETTLED claim of the same person that it corrects; otherwise it is refused (422) and
 * writes nothing. Nor may it exceed what remains of that claim: its amount less the corrections
 * already made against it, VOID and DELETED ones left out (refused 422). A claim of 0.00 or more
 * names none. A correction's due is its amount at the rate,
 * rounded like any claim, with no floor and no late charge. It is numbered, opened and settled like
 * any claim and counts in every total.
 *
 * <p>Re-settling: a steward re-settles a SETTLED claim ({@code resettle}), freezing it again at the
 * figure it would have today as an open claim bound by no statement (today's rates, grades, floor and
 * late charge). Anyone else is refused (403), any other status (409), a claim in a closed period
 * (423). Its status log gains a SETTLED line; CLAIM_RESETTLED ends {@code old=<previous> new=<new>}.
 *
 * <p>Reassigning: a steward can move a DRAFT, OPEN or PENDING claim to another person ({@link #reassign}).
 *
 * <p>Re-dating: a steward can move an OPEN or PENDING claim to another date ({@link #redate}).
 *
 * <p>Waiving: a steward waives an OPEN or PENDING claim's late charge ({@link #waive}); from then on
 * it bears none, whatever its overdue state.
 *
 * <p>Holding: an OPEN or PENDING claim can be held and released ({@link #hold}); a hold is shown only:
 * the claim still counts in every total.
 *
 * <p>Deferring: an OPEN claim can be deferred to a date after the sheet's today ({@link #defer}).
 * Until the sheet's today reaches that date it counts in no total, is not overdue, cannot be settled
 * (409) and is left unbound by a statement; from that day on it is an OPEN claim like any other.
 *
 * <p>A claim belongs to the period containing its due-by (as fixed when it was created; an edit, a
 * re-date or a move to another person leaves it as it is), not its date. A claim whose due-by is
 * inside a closed period (for one about to be added, its date plus the terms it would get) cannot be
 * added, edited, opened, settled or voided — that is refused (423) and writes nothing. A split is
 * judged by the original claim alone.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final Pattern SIGNED_AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");

    private ClaimController() {
    }

    record Claim(long id, long personId, String amount, String date, String note, String status, String number, // "7", "P2-1" or "X-3"; null for a draft
            String due, // the due frozen when it was settled; null when none was frozen
            String openedBy, // the user who opened it; null for a draft or a voided claim
            boolean stated, // bound to a figure by its person's last statement
            String statedDue, // the figure it was bound to; null when unbound or it had none; "n/a" when bound to none (its rate had ended)
            String corrects, // the number of the claim it corrects; null for an ordinary claim
            long listOrder, // its place in the list: the highest is listed first
            String dueBy, // the date it is due by, fixed when it was created
            List<String> log, // its status log, oldest first: "<STATUS> by <user> on <date> due=<due>"
            String deferredUntil, // the date it is deferred until (it counts from that day on); null when never deferred
            int proofs, // how many proofs it has
            String splitFrom, // the number of the claim it was split off; null for any other claim
            String lockedBy, // the user whose open editor locks it; null when unlocked
            boolean lateEntry, // added while its period was soft-closed
            String reminded, // the last sheet-today a reminder was written; null when never reminded
            String ref, // its external reference; null when it has none
            String tags, // its tags, sorted and comma separated ("a,b"); null when it has none
            String voidReason, // the reason it was voided with, from the sheet's list; null when none
            List<String> comments, // its comments, oldest first: "<user> on <date>: <text>"
            Integer batch, // the number of the bulk settle batch that settled it; null when none
            List<String> lines, // its lines, in the order they were added: "<label> <qty> x <unit>"
            long added, // the number it took when it was added (V86): a forward-only rate saved with a greater one does not apply to it
            boolean reviewLate, // REVIEW, and its review day plus the sheet's review SLA is before the sheet's today
            boolean waived, // its late charge was waived by a steward: it bears none
            int photoProofs, // how many of its proofs are photos (the rest are receipts)
            boolean held, // held on its own ({@link #hold}): it still counts in every total
            List<Share> shares, // the other people holding a share of it, in the order they were added ({@link #share})
            String reviewUser, // the user a steward assigned its review to ({@link #assignReview}); null when none
            boolean pendingLate) { // PENDING, and its pending day plus the sheet's pending SLA is before the sheet's today

        /** A claim whose log is not loaded yet ({@link #withLog}). */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, long listOrder,
                String dueBy) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects,
                    listOrder, dueBy, List.of(), null, 0, null, null, false, null, null, null, null, List.of(), null, List.of(), 0, false, false, 0, false, List.of(), null, false);
        }

        Claim withLog(List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, String tags, String voidReason, List<String> comments,
                Integer batch, List<String> lines, long added, boolean reviewLate, boolean waived, int photoProofs, boolean held,
                List<Share> shares, String reviewUser, boolean pendingLate) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue,
                    corrects, listOrder, dueBy, List.copyOf(log), deferredUntil, proofs, splitFrom, lockedBy, lateEntry,
                    reminded, ref, tags, voidReason, List.copyOf(comments), batch, List.copyOf(lines), added, reviewLate, waived, photoProofs, held,
                    List.copyOf(shares), reviewUser, pendingLate);
        }
    }

    /**
     * Add a line to a claim's status log: the status it now has, who changed it, the sheet's today
     * and its due as computed now (after the change).
     */
    private static void log(Connection c, String sheet, long claimId, String status, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, on_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(6, Rollup.claimDue(c, sheet, claimId));
            ps.executeUpdate();
        }
        History.claim(c, sheet, claimId);
    }

    /** The claims with their status logs (and the dates they are deferred until, and their proofs counts) loaded. */
    static List<Claim> withLogs(Connection c, String sheet, List<Claim> claims) throws SQLException {
        Map<Long, String> deferred = new java.util.HashMap<>();
        Map<Long, Integer> proofs = new java.util.HashMap<>();
        Map<Long, String> splitFrom = new java.util.HashMap<>();
        Map<Long, String> lockedBy = new java.util.HashMap<>();
        java.util.Set<Long> late = new java.util.HashSet<>();
        Map<Long, String> reminded = new java.util.HashMap<>();
        Map<Long, String> refs = new java.util.HashMap<>();
        Map<Long, String> tags = new java.util.HashMap<>();
        Map<Long, String> voidReasons = new java.util.HashMap<>();
        Map<Long, Integer> batches = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, deferred_until, proofs, split_from, locked_by, late_entry, reminded_on, ref, tags, void_reason, batch FROM claim WHERE sheet_id = ? "
                        + "AND (deferred_until IS NOT NULL OR proofs <> 0 OR split_from IS NOT NULL OR locked_by IS NOT NULL OR late_entry "
                        + "OR reminded_on IS NOT NULL OR ref IS NOT NULL OR tags IS NOT NULL OR void_reason IS NOT NULL OR batch IS NOT NULL)")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getDate(2) != null) {
                        deferred.put(rs.getLong(1), rs.getDate(2).toLocalDate().toString());
                    }
                    proofs.put(rs.getLong(1), rs.getInt(3));
                    if (rs.getString(4) != null) {
                        splitFrom.put(rs.getLong(1), rs.getString(4));
                    }
                    if (rs.getString(5) != null) {
                        lockedBy.put(rs.getLong(1), rs.getString(5));
                    }
                    if (rs.getBoolean(6)) {
                        late.add(rs.getLong(1));
                    }
                    if (rs.getDate(7) != null) {
                        reminded.put(rs.getLong(1), rs.getDate(7).toLocalDate().toString());
                    }
                    if (rs.getString(8) != null) {
                        refs.put(rs.getLong(1), rs.getString(8));
                    }
                    if (rs.getString(9) != null) {
                        tags.put(rs.getLong(1), rs.getString(9));
                    }
                    if (rs.getString(10) != null) {
                        voidReasons.put(rs.getLong(1), rs.getString(10));
                    }
                    if (rs.getObject(11) != null) {
                        batches.put(rs.getLong(1), rs.getInt(11));
                    }
                }
            }
        }
        Map<Long, List<String>> logs = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, on_date, due FROM claim_log WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    logs.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " by "
                            + rs.getString(3) + " on " + rs.getDate(4).toLocalDate() + " due=" + rs.getString(5));
                }
            }
        }
        Map<Long, List<String>> comments = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, by_user, on_date, text FROM claim_comment WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    comments.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " on "
                            + rs.getDate(3).toLocalDate() + ": " + rs.getString(4));
                }
            }
        }
        Map<Long, Long> added = new java.util.HashMap<>();
        java.util.Set<Long> waived = new java.util.HashSet<>();
        java.util.Set<Long> held = new java.util.HashSet<>();
        Map<Long, Integer> photos = new java.util.HashMap<>();
        Map<Long, String> reviewUsers = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, added_seq, waived, proof_photos, held, review_user FROM claim WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    added.put(rs.getLong(1), rs.getLong(2));
                    if (rs.getBoolean(3)) {
                        waived.add(rs.getLong(1));
                    }
                    photos.put(rs.getLong(1), rs.getInt(4));
                    if (rs.getBoolean(5)) {
                        held.add(rs.getLong(1));
                    }
                    if (rs.getString(6) != null) {
                        reviewUsers.put(rs.getLong(1), rs.getString(6));
                    }
                }
            }
        }
        Map<Long, List<String>> lines = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, label, qty, unit FROM claim_line WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " "
                            + rs.getInt(3) + " x " + rs.getBigDecimal(4).setScale(2).toPlainString());
                }
            }
        }
        Map<Long, List<Share>> shares = shares(c, sheet);
        // Review-late: a REVIEW claim whose review day plus the sheet's review SLA is before its today.
        java.util.Set<Long> reviewLate = new java.util.HashSet<>();
        Integer sla = SettingsController.reviewSla(c, sheet);
        if (sla != null) {
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, review_on FROM claim WHERE sheet_id = ? AND status = 'REVIEW' AND review_on IS NOT NULL")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getDate(2).toLocalDate().plusDays(sla).isBefore(today)) {
                            reviewLate.add(rs.getLong(1));
                        }
                    }
                }
            }
        }
        // Pending-late: a PENDING claim whose pending day plus the sheet's pending SLA is before its today.
        java.util.Set<Long> pendingLate = new java.util.HashSet<>();
        Integer pendingSla = SettingsController.pendingSla(c, sheet);
        if (pendingSla != null) {
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, pending_on FROM claim WHERE sheet_id = ? AND status = 'PENDING' AND pending_on IS NOT NULL")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getDate(2).toLocalDate().plusDays(pendingSla).isBefore(today)) {
                            pendingLate.add(rs.getLong(1));
                        }
                    }
                }
            }
        }
        List<Claim> loaded = new ArrayList<>();
        for (Claim claim : claims) {
            loaded.add(claim.withLog(logs.getOrDefault(claim.id(), List.of()), deferred.get(claim.id()),
                    proofs.getOrDefault(claim.id(), 0), splitFrom.get(claim.id()), lockedBy.get(claim.id()),
                    late.contains(claim.id()), reminded.get(claim.id()), refs.get(claim.id()), tags.get(claim.id()), voidReasons.get(claim.id()),
                    comments.getOrDefault(claim.id(), List.of()), batches.get(claim.id()),
                    lines.getOrDefault(claim.id(), List.of()), added.getOrDefault(claim.id(), claim.added()),
                    reviewLate.contains(claim.id()) && "REVIEW".equals(claim.status()), waived.contains(claim.id()),
                    photos.getOrDefault(claim.id(), 0), held.contains(claim.id()),
                    shares.getOrDefault(claim.id(), List.of()), reviewUsers.get(claim.id()),
                    pendingLate.contains(claim.id()) && "PENDING".equals(claim.status())));
        }
        return loaded;
    }

    /** A person's share of a claim: the holder, by id and name, and their percent (two decimals). */
    record Share(long personId, String name, String share) {
    }

    /** Every claim's shares on the sheet, by claim id, each claim's in the order they were added. */
    static Map<Long, List<Share>> shares(Connection c, String sheet) throws SQLException {
        Map<Long, List<Share>> shares = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.claim_id, s.person_id, p.name, s.share FROM claim_share s JOIN person p ON p.id = s.person_id "
                        + "WHERE s.sheet_id = ? ORDER BY s.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    shares.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Share(rs.getLong(2), rs.getString(3), rs.getBigDecimal(4).setScale(2).toPlainString()));
                }
            }
        }
        return shares;
    }

    /**
     * A holder's part of a claim's figure: the figure times their share divided by 100, rounded half to
     * even to whole cents.
     */
    static BigDecimal part(BigDecimal figure, BigDecimal share) {
        return figure.multiply(share).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_EVEN);
    }

    /**
     * A holder's part of an unsettled shared claim: the claim's amount times their share divided by 100,
     * times the rate of the holder's own grade in force on the claim's date divided by 100, rounded like
     * the claim ({@code mode}); null when their grade has no rate (the part is then 0.00).
     */
    static BigDecimal holderPart(BigDecimal amount, BigDecimal share, BigDecimal pct, RoundingMode mode) {
        return pct == null ? null : amount.multiply(share).multiply(pct).movePointLeft(4).setScale(2, mode);
    }

    /** The claim with its status log loaded. */
    static Claim withLog(Connection c, String sheet, Claim claim) throws SQLException {
        return withLogs(c, sheet, List.of(claim)).get(0);
    }

    /** GET /api/sheets/{id}/claims — every claim on the sheet, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Claim> claims = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + COLUMNS + " FROM claim WHERE sheet_id = ? ORDER BY list_order DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(claim(rs));
                }
            }
            ctx.json(withLogs(c, sheet, claims));
        }
    }

    static final String COLUMNS =
            "id, person_id, amount, claim_date, note, status, number, settled_due, opened_by, stated, stated_due, corrects, list_order, due_by, stated_na";

    /** A claim from a row selected with {@link #COLUMNS}. */
    static Claim claim(ResultSet rs) throws SQLException {
        return new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                rs.getBoolean(10), rs.getBoolean(15) ? NA : money(rs.getBigDecimal(11)), rs.getString(12), rs.getLong(13),
                rs.getDate(14).toLocalDate().toString());
    }

    /** POST /api/sheets/{id}/people/{personId}/claims {amount, date, note} — add a claim. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Claim claim = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Fields f = fields(ctx, SettingsController.entryDefault(c, sheet));
            String person = personName(c, sheet, personId);
            refuseUnlessCorrects(c, sheet, personId, f);
            refuseIfRefUsed(c, sheet, f.ref(), null);
            Claim added = insert(c, sheet, user, personId, f);
            Audit.recordAndCommit(c, Rollup.withLines(addedLines(f, added, sheet, user, person), c, sheet, user, before));
            return added;
        });
        ctx.status(201).json(claim);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/claims/from-template {template} — add a DRAFT claim with
     * the named template's amount and note as they are now, dated as a claim with no date, by every
     * rule of the claim form (CLAIM_ADDED as the form writes it); 404 when there is no such template.
     */
    public static void fromTemplate(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        Object rawName = body.get("template");
        String name = rawName == null ? "" : rawName.toString().strip();
        Claim claim = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Fields f = fields(TemplateController.claimBody(c, sheet, name), SettingsController.entryDefault(c, sheet));
            String person = personName(c, sheet, personId);
            refuseUnlessCorrects(c, sheet, personId, f);
            refuseIfRefUsed(c, sheet, f.ref(), null);
            Claim added = insert(c, sheet, user, personId, f);
            Audit.recordAndCommit(c, Rollup.withLines(addedLines(f, added, sheet, user, person), c, sheet, user, before));
            return added;
        });
        ctx.status(201).json(claim);
    }

    /**
     * Add a DRAFT claim for a person on the sheet; refused (423) when its date is inside a closed
     * period, or (422) when it is dated after the person's retirement date. The caller records the
     * CLAIM_ADDED line ({@link Fields#audit}) and commits.
     */
    static Claim insert(Connection c, String sheet, String user, long personId, Fields f) throws SQLException {
        long id;
        // A claim belongs to the period of the due-by it would be fixed with.
        LocalDate created = SheetController.today(c, sheet);
        LocalDate dueBy = HolidayController.dueBy(c, sheet, f.date(),
                SettingsController.termsOn(c, sheet, personId, created));
        PeriodController.refuseIfClosed(c, sheet, dueBy);
        boolean lateEntry = PeriodController.inSoftClosed(c, sheet, dueBy);
        PersonController.refuseIfRetired(c, sheet, personId, f.date());
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, late_entry, ref, tags, created_on) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, f.amount());
            ps.setDate(4, Date.valueOf(f.date()));
            ps.setString(5, f.note());
            ps.setObject(6, f.corrects());
            ps.setDate(7, Date.valueOf(dueBy));
            ps.setBoolean(8, lateEntry);
            ps.setString(9, f.ref());
            ps.setString(10, f.tags());
            ps.setDate(11, Date.valueOf(created));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
        }
        log(c, sheet, id, "DRAFT", user);
        remember(c, sheet, f.tags());
        return withLog(c, sheet, f.toClaim(id, personId, "DRAFT", null, null, null, false, null, listOrder(c, id), dueBy.toString()));
    }

    /** The lines a claim's adding writes: CLAIM_ADDED, then LATE_ENTRY naming it when it is a late entry. */
    static List<String> addedLines(Fields f, Claim added, String sheet, String user, String person) {
        List<String> lines = new ArrayList<>();
        String line = f.audit("CLAIM_ADDED", sheet, user, person);
        if (f.ref() != null) {
            line += " ref=" + f.ref();
        }
        if (f.tags() != null) {
            line += " tags=" + f.tags();
        }
        lines.add(line);
        if (added.lateEntry()) {
            lines.add(f.audit("LATE_ENTRY", sheet, user, person));
        }
        return lines;
    }

    /** POST /api/sheets/{id}/claims/{claimId} {amount, date, note} — edit a claim. */
    public static void update(Context ctx) throws SQLException {
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        ctx.json(edit(ctx, (c, sheet, claimId) -> fields(body, SheetController.today(c, sheet)), true));
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/amount {amount} — change a draft's amount in its row:
     * the claim form's edit with the claim's date, note and corrects kept as they are stored.
     */
    public static void updateAmount(Context ctx) throws SQLException {
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        ctx.json(edit(ctx, (c, sheet, claimId) -> withAmount(c, sheet, claimId, body.get("amount")), false));
    }

    /**
     * The fields of the claim's editor with its date, note, corrects, reference and tags kept as they
     * are stored and {@code amount} as its amount, checked by the claim form's rules.
     */
    static Fields withAmount(Connection c, String sheet, long claimId, Object amount) throws SQLException {
        Map<String, Object> stored = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_date, note, corrects, ref, tags FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim on this sheet");
                }
                stored.put("date", rs.getDate(1).toLocalDate().toString());
                stored.put("note", rs.getString(2));
                stored.put("corrects", rs.getString(3));
                stored.put("ref", rs.getString(4));
                stored.put("tags", rs.getString(5));
            }
        }
        stored.put("amount", amount);
        return fields(stored, SheetController.today(c, sheet));
    }

    /** The fields an edit saves, read in the edit's transaction. */
    @FunctionalInterface
    private interface EditFields {
        Fields read(Connection c, String sheet, long claimId) throws SQLException;
    }

    /**
     * Edit a DRAFT claim by the claim form's rules, writing CLAIM_EDITED; {@code releaseLock} when
     * the edit is the saving of the claim's editor.
     */
    private static Claim edit(Context ctx, EditFields fieldsOf, boolean releaseLock) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        return Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Fields f = fieldsOf.read(c, sheet, claimId);
            Edited e = editOn(c, sheet, user, claimId, f, releaseLock);
            Audit.recordAndCommit(c, Rollup.withLines(e.line(), c, sheet, user, before));
            return e.claim();
        });
    }

    /** A DRAFT's edit made but not yet committed: the claim as it now is, and its CLAIM_EDITED line. */
    record Edited(Claim claim, String line) {
    }

    /**
     * Edit a DRAFT claim on {@code c} by the claim form's rules without committing it; a refusal
     * throws. The caller writes the CLAIM_EDITED line (with the rollup lines) and commits.
     */
    static Edited editOn(Connection c, String sheet, String user, long claimId, Fields f, boolean releaseLock)
            throws SQLException {
        {
            long personId;
            String person;
            String status;
            String number;
            String due;
            String openedBy;
            boolean stated;
            String statedDue;
            String dueBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, p.name, c.status, c.number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.claim_date, c.due_by FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    personId = rs.getLong(1);
                    person = rs.getString(2);
                    status = rs.getString(3);
                    number = rs.getString(4);
                    due = money(rs.getBigDecimal(5));
                    openedBy = rs.getString(6);
                    stated = rs.getBoolean(7);
                    statedDue = money(rs.getBigDecimal(8));
                    dueBy = rs.getDate(10).toLocalDate().toString();
                }
            }
            // Its period is that of its due-by, which an edit leaves as it is.
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(dueBy));
            // No claim of a retired person dated after their retirement may be edited (nor moved there).
            PersonController.refuseIfRetired(c, sheet, personId, f.date());
            if (!"DRAFT".equals(status)) {
                throw new ConflictResponse("only a DRAFT claim can be edited; void it and add a new one");
            }
            refuseIfLockedByOther(c, sheet, claimId, user);
            // A claim with lines has their total as its amount: another amount is refused.
            BigDecimal lined = linesTotal(c, sheet, claimId);
            if (lined != null && lined.compareTo(f.amount()) != 0) {
                throw new HttpResponseException(422, "a claim with lines has their total as its amount");
            }
            refuseUnlessCorrects(c, sheet, personId, f, claimId);
            refuseIfRefUsed(c, sheet, f.ref(), claimId);
            // Saving the editor releases its lock.
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ref = ?, tags = ?, edited_by = ?"
                            + (releaseLock ? ", locked_by = NULL" : "") + " WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, f.amount());
                ps.setDate(2, Date.valueOf(f.date()));
                ps.setString(3, f.note());
                ps.setObject(4, f.corrects());
                ps.setString(5, f.ref());
                ps.setString(6, f.tags());
                ps.setString(7, user);
                ps.setLong(8, claimId);
                ps.setString(9, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            History.claim(c, sheet, claimId);
            remember(c, sheet, f.tags());
            return new Edited(withLog(c, sheet, f.toClaim(claimId, personId, status, number, due, openedBy, stated, statedDue, listOrder(c, claimId), dueBy)),
                    withNumber(f.audit("CLAIM_EDITED", sheet, user, person), number));
        }
    }

    /**
     * Open a claim on {@code c} exactly as its open button does, without committing it; a refusal
     * throws. Answers the claim as it now is and its audit lines (CLAIM_OPENED and the rollup lines).
     */
    static Map.Entry<Claim, List<String>> openOn(Connection c, String sheet, String user, long claimId) throws SQLException {
        StatusChange change = applyStatus(c, sheet, user, claimId, Transition.OPEN, null, null);
        return Map.entry(change.claim(), change.lines());
    }

    private static final Pattern QTY = Pattern.compile("\\d{1,9}");

    /** The total of the claim's lines (their quantities times their unit amounts), or null when it has none. */
    private static BigDecimal linesTotal(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*), SUM(qty * unit) FROM claim_line WHERE claim_id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 0 ? null : rs.getBigDecimal(2).setScale(2, RoundingMode.UNNECESSARY);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lines {label, qty, unit} — add a line to a DRAFT claim: a
     * label (not blank), a quantity (a whole number, at least 1) and a unit amount (a number with up to
     * two decimals); otherwise refused (400). The claim's amount becomes its lines' quantities times
     * their unit amounts added up. Adding a line counts as editing the claim (it becomes its last
     * editor). Refused, writing nothing, when the claim is not a DRAFT (409), is in a closed period
     * (423) or is locked by another user (409). Writes CLAIM_LINE_ADDED naming the claim with its new
     * amount and ending {@code label=<label> qty=<qty> unit=<unit>}, then the rollup lines.
     */
    public static void addLine(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        String label = body.get("label") == null ? "" : body.get("label").toString().strip();
        String rawQty = body.get("qty") == null ? "" : body.get("qty").toString().strip();
        String rawUnit = body.get("unit") == null ? "" : body.get("unit").toString().strip();
        if (label.isEmpty()) {
            throw new BadRequestResponse("a line needs a label");
        }
        if (label.length() > 200) {
            throw new BadRequestResponse("a line's label is too long");
        }
        if (!QTY.matcher(rawQty).matches() || Integer.parseInt(rawQty) < 1) {
            throw new BadRequestResponse("a line's quantity must be a whole number, at least 1");
        }
        if (!AMOUNT.matcher(rawUnit).matches()) {
            throw new BadRequestResponse("a line's unit amount must be a number with up to two decimals");
        }
        int qty = Integer.parseInt(rawQty);
        BigDecimal unit = new BigDecimal(rawUnit).setScale(2);
        Claim lined = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            if (!"DRAFT".equals(current.status())) {
                throw new ConflictResponse("only a DRAFT claim can have lines added");
            }
            refuseIfLockedByOther(c, sheet, claimId, user);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setString(3, label);
                ps.setInt(4, qty);
                ps.setBigDecimal(5, unit);
                ps.executeUpdate();
            }
            BigDecimal amount = linesTotal(c, sheet, claimId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, amount);
                ps.setString(2, user);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            History.claim(c, sheet, claimId);
            String line = withNumber(Audit.change("CLAIM_LINE_ADDED", sheet, user,
                    "person=" + person, "amount=" + amount.toPlainString(), "date=" + current.date()), current.number())
                    + " label=" + label + " qty=" + qty + " unit=" + unit.toPlainString();
            Claim changed = load(c, sheet, claimId);
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return changed;
        });
        ctx.json(lined);
    }

    /** The user whose open editor locks the claim, or null when it is unlocked; 404 when there is no such claim. */
    private static String lockedBy(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT locked_by FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim on this sheet");
                }
                return rs.getString(1);
            }
        }
    }

    /** Refuse (409) a change to a claim whose editor another user has open. */
    private static void refuseIfLockedByOther(Connection c, String sheet, long claimId, String user) throws SQLException {
        String holder = lockedBy(c, sheet, claimId);
        if (holder != null && !holder.equals(user)) {
            throw new ConflictResponse("the claim is being edited by " + holder);
        }
    }

    /** The claim as it is stored now, with its log loaded. */
    private static Claim load(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim on this sheet");
                }
                return withLog(c, sheet, claim(rs));
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lock — open the claim's editor: lock it for every other
     * user until the editor is saved or cancelled, or the sheet's today changes. Refused, taking no
     * lock, when the claim is not a DRAFT (409), is dated inside a closed period (423) or is locked by
     * another user (409). Opening another of the person's claims releases the user's lock on the
     * one before. Writes no audit line.
     */
    public static void lock(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Claim claim = Database.transaction(c -> {
            Claim current = load(c, sheet, claimId);
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            if (!"DRAFT".equals(current.status())) {
                throw new ConflictResponse("only a DRAFT claim can be edited; void it and add a new one");
            }
            refuseIfLockedByOther(c, sheet, claimId, user);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND person_id = ? AND locked_by = ? AND id <> ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, current.personId());
                ps.setString(3, user);
                ps.setLong(4, claimId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = ? WHERE id = ? AND sheet_id = ? AND (locked_by IS NULL OR locked_by = ?)")) {
                ps.setString(1, user);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, user);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim was locked meanwhile");
                }
            }
            c.commit();
            return load(c, sheet, claimId);
        });
        ctx.json(claim);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/unlock — cancel the claim's editor: release the user's
     * lock on it (a lock held by someone else is left as it is). Writes no audit line.
     */
    public static void unlock(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Claim claim = Database.transaction(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.setString(3, user);
                ps.executeUpdate();
            }
            c.commit();
            return load(c, sheet, claimId);
        });
        ctx.json(claim);
    }

    /** A status change: the statuses it may start from, the status it leads to and its audit event. */
    private enum Transition {
        OPEN(List.of("DRAFT"), "OPEN", "CLAIM_OPENED"),
        SETTLE(List.of("OPEN"), "SETTLED", "CLAIM_SETTLED"), // or PENDING (CLAIM_PENDING) above the clerk limit
        APPROVE(List.of("PENDING"), "SETTLED", "CLAIM_APPROVED"),
        REJECT(List.of("PENDING"), "OPEN", "CLAIM_REJECTED"),
        REVIEW(List.of("REVIEW"), "OPEN", "CLAIM_REVIEWED"), // a steward clears a claim held for review: CLAIM_REVIEWED then CLAIM_OPENED
        RESETTLE(List.of("SETTLED"), "SETTLED", "CLAIM_RESETTLED"), // a steward re-freezes a settled claim
        VOID(List.of("DRAFT", "OPEN", "PENDING", "REVIEW", "SETTLED"), "VOID", "CLAIM_VOIDED"), // SETTLED: a steward, within 7 days of settling
        DELETE(List.of("DRAFT"), "DELETED", "CLAIM_DELETED"), // a deleted claim counts nowhere
        RESTORE(List.of("DELETED"), "DRAFT", "CLAIM_RESTORED"); // only on the sheet-today it was deleted

        final List<String> from;
        final String to;
        final String event;

        Transition(List<String> from, String to, String event) {
            this.from = from;
            this.to = to;
            this.event = event;
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/{action} — open, settle, approve, reject, void or re-settle a claim.
     * Rejecting takes {reason} (required).
     */
    public static void changeStatus(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Transition t;
        try {
            t = Transition.valueOf(ctx.pathParam("action").toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new NotFoundResponse("no such claim action");
        }
        String reason = null;
        if (t == Transition.REJECT) {
            Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("reason");
            reason = raw == null ? "" : raw.toString().strip();
            if (reason.isEmpty()) {
                throw new BadRequestResponse("a rejection needs a reason");
            }
            if (reason.length() > 2000) {
                throw new BadRequestResponse("reason is too long");
            }
        }
        if (t == Transition.VOID) {
            Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("reason");
            reason = raw == null ? "" : raw.toString().strip();
        }
        // Settling as of a date: the date typed beside the settle button; blank settles as of today.
        LocalDate on = null;
        if (t == Transition.SETTLE && !ctx.body().isBlank()) {
            Object raw = ctx.bodyAsClass(Map.class).get("on");
            String typed = raw == null ? "" : raw.toString().strip();
            if (!typed.isEmpty()) {
                try {
                    on = LocalDate.parse(typed);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("the settle date must be a date (yyyy-mm-dd)");
                }
            }
        }
        if (on != null) {
            LocalDate asOf = on;
            String why = reason;
            ctx.json(Database.transaction(c -> {
                String due = dueAsOf(c, sheet, claimId, asOf);
                StatusChange change = applyStatus(c, sheet, user, claimId, t, why, null, false, new SettleOn(asOf, due));
                Audit.recordAndCommit(c, change.lines());
                return change.claim();
            }));
            return;
        }
        ctx.json(changeStatus(sheet, user, claimId, t, reason));
    }

    /** A settle as of a date: the date, and the claim's due as it stood at the end of it ("n/a" when none). */
    private record SettleOn(LocalDate on, String due) {
    }

    /**
     * The claim's due as it stood at the end of a date on or before the sheet's today, as the as-of view
     * works it out ({@link AsOfView#rewind}), the sheet rewound on {@code c} and rolled back at once.
     * Refused (422) for a date after the sheet's today, or a claim not on the sheet at the end of it.
     */
    private static String dueAsOf(Connection c, String sheet, long claimId, LocalDate on) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim on this sheet");
                }
            }
        }
        if (on.isAfter(SheetController.today(c, sheet))) {
            throw new HttpResponseException(422, "a claim cannot be settled as of a date after the sheet's today");
        }
        Savepoint rewound = c.setSavepoint();
        try {
            AsOfView.rewind(c, sheet, on);
            for (String ancestor : Rates.chain(c, sheet)) {
                AsOfView.rewind(c, ancestor, on);
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new HttpResponseException(422, "the claim did not exist at the end of the settle date");
                    }
                }
            }
            return Rollup.claimDue(c, sheet, claimId);
        } finally {
            c.rollback(rewound);
        }
    }

    record BulkResult(int opened, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/bulk-open {ids} — open the chosen claims together. Each that can be
     * opened is opened, numbered in list order (people in list order, newest claim first within a
     * person), each in its own change with its own audit lines; each that cannot is left as it is.
     * Answers how many were opened and refused, and the claims as they now are.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        BulkOutcome o = bulk(ctx, Transition.OPEN);
        ctx.json(new BulkResult(o.changed().size(), o.refused(), o.changed()));
    }

    record BulkVoidResult(int voided, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/bulk-void {ids, reason} — void the chosen claims together, in list order
     * (people in list order, newest claim first within a person), each by exactly the rules of
     * voiding one claim (with the reason, when given), in its own change with its own CLAIM_VOIDED
     * and rollup lines. Each that cannot be voided is left as it is. Answers how many were voided
     * and refused, and the claims as they now are.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Object raw = ctx.bodyAsClass(Map.class).get("reason");
        String reason = raw == null ? "" : raw.toString().strip();
        BulkOutcome o = bulkEach(ctx, claimId -> changeStatus(sheet, user, claimId, Transition.VOID, reason));
        ctx.json(new BulkVoidResult(o.changed().size(), o.refused(), o.changed()));
    }

    record BulkSettleResult(int settled, int refused, List<Claim> claims, int lastBatch) {
    }

    /**
     * POST /api/sheets/{id}/bulk-settle {ids} — settle the chosen claims together, all or nothing,
     * in list order (people in list order, newest claim first within a person), each by exactly the
     * rules of settling one claim, with its own audit lines, then a BATCH_SETTLED line. A claim that
     * goes to PENDING counts as settled; if any cannot be settled, none is and all count as refused.
     * Answers how many were settled and refused, and the claims as they now are.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        // The batch is numbered by the first claim it settles: a bulk settle that settles none is no batch.
        BulkOutcome o = bulkSettleAll(ctx, sheet, user);
        int lastBatch;
        try (Connection c = Database.dataSource().getConnection()) {
            lastBatch = lastBatch(c, sheet);
        }
        ctx.json(new BulkSettleResult(o.changed().size(), o.refused(), o.changed(), lastBatch));
    }

    /**
     * Settle the chosen claims all or nothing, in one change: when any of them would be refused
     * (going to PENDING is no refusal), none is settled, every one counts as refused and nothing is
     * written. Otherwise each is settled in list order with its own lines, followed by one
     * BATCH_SETTLED line with the batch's number, its count and the total of the figures frozen.
     */
    private static BulkOutcome bulkSettleAll(Context ctx, String sheet, String user) throws SQLException {
        Chosen chosen = chosen(ctx, sheet);
        int all = chosen.ids().size();
        boolean viewer;
        try (Connection c = Database.dataSource().getConnection()) {
            viewer = SettingsController.isViewer(c, sheet, user) || SheetController.archived(c, sheet);
        }
        if (viewer || chosen.ordered().size() < all) {
            return new BulkOutcome(all, List.of());
        }
        if (all == 0) {
            return new BulkOutcome(0, List.of());
        }
        return Database.transaction(c -> {
            int[] batch = {0};
            List<Claim> changed = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (long claimId : chosen.ordered()) {
                StatusChange change;
                try {
                    change = applyStatus(c, sheet, user, claimId, Transition.SETTLE, null, batch);
                } catch (HttpResponseException e) {
                    return new BulkOutcome(all, List.of()); // rolled back: nothing changes
                }
                changed.add(change.claim());
                lines.addAll(change.lines());
                if (change.settled() != null) {
                    total = total.add(change.settled());
                }
            }
            lines.add(Audit.change("BATCH_SETTLED", sheet, user, "batch=" + batch[0],
                    "count=" + changed.size(), "total=" + total.setScale(2).toPlainString()));
            Audit.recordAndCommit(c, lines);
            return new BulkOutcome(0, changed);
        });
    }

    /** The number of the sheet's last settle batch; 0 when there has been none. */
    static int lastBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT last_batch FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** GET /api/sheets/{id}/settle-batch — the number of the sheet's last settle batch (0: none). */
    public static void settleBatch(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(Map.of("lastBatch", lastBatch(c, sheet)));
        }
    }

    private record BulkOutcome(int refused, List<Claim> changed) {
    }

    /** Apply {@code t} to each chosen claim ({ids} in the body) in list order; any not on the sheet or refused counts as refused. */
    private static BulkOutcome bulk(Context ctx, Transition t) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        return bulkEach(ctx, claimId -> changeStatus(sheet, user, claimId, t, null));
    }

    @FunctionalInterface
    private interface ClaimChange {
        Claim apply(long claimId) throws SQLException;
    }

    /** Apply {@code change} to each chosen claim ({ids} in the body) in list order; any not on the sheet or refused counts as refused. */
    private record Chosen(java.util.Set<Long> ids, List<Long> ordered) {
    }

    /** The chosen claims ({ids} in the body), and those of them on the sheet in list order. */
    private static Chosen chosen(Context ctx, String sheet) throws SQLException {
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        if (!(body.get("ids") instanceof List<?> raw)) {
            throw new BadRequestResponse("ids must be a list of claim ids");
        }
        java.util.Set<Long> chosen = new java.util.HashSet<>();
        for (Object o : raw) {
            try {
                chosen.add(Long.valueOf(String.valueOf(o).trim()));
            } catch (NumberFormatException e) {
                throw new BadRequestResponse("ids must be a list of claim ids");
            }
        }
        // The chosen claims of this sheet in list order; any not on it is refused.
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT c.id FROM claim c JOIN person p ON p.id = c.person_id "
                             + "WHERE c.sheet_id = ? ORDER BY p.list_position, p.id, c.list_order DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (chosen.contains(rs.getLong(1))) {
                        ordered.add(rs.getLong(1));
                    }
                }
            }
        }
        return new Chosen(chosen, ordered);
    }

    private static BulkOutcome bulkEach(Context ctx, ClaimChange change) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Chosen picked = chosen(ctx, sheet);
        java.util.Set<Long> chosen = picked.ids();
        List<Long> ordered = picked.ordered();
        int refused = chosen.size() - ordered.size();
        List<Claim> changed = new ArrayList<>();
        // A viewer's bulk action, or one on an archived sheet, goes through with nothing done:
        // every chosen claim is refused.
        boolean viewer;
        try (Connection c = Database.dataSource().getConnection()) {
            viewer = SettingsController.isViewer(c, sheet, user) || SheetController.archived(c, sheet);
        }
        if (viewer) {
            return new BulkOutcome(chosen.size(), changed);
        }
        for (long claimId : ordered) {
            try {
                changed.add(change.apply(claimId));
            } catch (HttpResponseException e) {
                refused++;
            }
        }
        return new BulkOutcome(refused, changed);
    }

    /** Change one claim's status in its own transaction; a refusal throws and writes nothing. */
    private static Claim changeStatus(String sheet, String user, long claimId, Transition t, String reason)
            throws SQLException {
        return changeStatus(sheet, user, claimId, t, reason, null);
    }

    /**
     * Change one claim's status; {@code batch} is the bulk settle's batch number holder (0 until its
     * first claim is settled, which numbers it), null for a change of one claim alone.
     */
    private static Claim changeStatus(String sheet, String user, long claimId, Transition t, String reason, int[] batch)
            throws SQLException {
        return Database.transaction(c -> {
            StatusChange change = applyStatus(c, sheet, user, claimId, t, reason, batch);
            Audit.recordAndCommit(c, change.lines());
            return change.claim();
        });
    }

    /** A claim's status change made but not yet committed: the claim as it now is, and its audit lines. */
    private record StatusChange(Claim claim, List<String> lines, BigDecimal settled) {
    }

    /**
     * Make one claim's status change on {@code c} without committing it; a refusal throws. The
     * caller writes the lines and commits. {@code settled} is the frozen figure when it went to
     * SETTLED (null otherwise, or when n/a).
     */
    private static StatusChange applyStatus(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, int[] batch) throws SQLException {
        return applyStatus(c, sheet, user, claimId, t, reason, batch, false);
    }

    /**
     * As {@link #applyStatus(Connection, String, String, long, Transition, String, int[])};
     * {@code judgedElsewhere} skips the four-eyes rules and the proof rule, for a part-settle's new
     * claim, whose original was judged by them instead.
     */
    private static StatusChange applyStatus(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, int[] batch, boolean judgedElsewhere) throws SQLException {
        return applyStatus(c, sheet, user, claimId, t, reason, batch, judgedElsewhere, null);
    }

    /**
     * As {@link #applyStatus(Connection, String, String, long, Transition, String, int[], boolean)};
     * {@code settleOn}, for a settle as of a date, gives the figure it freezes (the claim's due as it
     * stood then) and the date its CLAIM_SETTLED line ends with ({@code on=<date>}); null otherwise.
     */
    private static StatusChange applyStatus(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, int[] batch, boolean judgedElsewhere, SettleOn settleOn) throws SQLException {
        {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Claim current;
            String person;
            BigDecimal pct;
            LocalDate roundOn;
            String editedBy;
            boolean waived;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.number, c.settled_due, " + RATE + ", c.opened_by, c.stated, c.stated_due, c.corrects, " + ROUND_ON + ", c.list_order, c.due_by, c.stated_na, c.edited_by, c.waived "
                            + "FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = new Claim(claimId, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(10),
                            rs.getBoolean(11), rs.getBoolean(17) ? NA : money(rs.getBigDecimal(12)), rs.getString(13), rs.getLong(15),
                            rs.getDate(16).toLocalDate().toString());
                    person = rs.getString(6);
                    pct = rs.getBigDecimal(9);
                    roundOn = rs.getDate(14).toLocalDate();
                    editedBy = rs.getString(18);
                    waived = rs.getBoolean(19);
                }
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            if (!t.from.contains(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be changed to " + t.to);
            }
            // The permission matrix: the roles that may open, settle or void.
            if (t == Transition.OPEN || t == Transition.SETTLE || t == Transition.VOID) {
                SettingsController.refuseUnlessAllowed(c, sheet, user, t.name().toLowerCase(java.util.Locale.ROOT));
            }
            // A flagged person: while the flag is in force only a steward may open their claims.
            if (t == Transition.OPEN) {
                PersonController.refuseIfFlagged(c, sheet, user, current.personId());
            }
            boolean steward = SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user));
            if (t == Transition.REVIEW && !steward) {
                throw new ForbiddenResponse("only a steward can review a claim");
            }
            // A period's cap: the person may have at most so many OPEN or PENDING claims in it.
            // The sheet's maximum: the person may have at most so many OPEN or PENDING claims.
            if (t == Transition.OPEN) {
                SettingsController.refuseIfMaxOpen(c, sheet, current.personId());
            }
            if (t == Transition.OPEN || t == Transition.REVIEW) {
                PeriodController.refuseIfCapped(c, sheet, current.personId(), LocalDate.parse(current.dueBy()));
            }
            // Note threshold: a claim whose due is above the threshold in force on its date cannot be opened with an empty note.
            if (t == Transition.OPEN && (current.note() == null || current.note().isBlank())) {
                LocalDate date = LocalDate.parse(current.date());
                BigDecimal threshold = SettingsController.noteThresholds(c, sheet).moneyOn(date);
                if (threshold != null && !boundNa(current)) {
                    RoundingMode noteMode = Rounding.of(c, sheet).mode(roundOn);
                    BigDecimal liveDue = boundFigure(current) != null ? boundFigure(current) // bound as shown, charge and floor included
                            : Late.of(c, sheet).live(current.status(), waived, PersonController.gradeOn(c, current.personId(), date), date, LocalDate.parse(current.dueBy()),
                            new BigDecimal(current.amount()), due(new BigDecimal(current.amount()), pct, noteMode),
                            SettingsController.floors(c, sheet).moneyOn(date), noteMode);
                    if (liveDue != null && liveDue.compareTo(threshold) > 0) {
                        throw new HttpResponseException(422, "a claim with a due above the note threshold needs a note to be opened");
                    }
                }
            }
            // A deferred claim cannot be settled until the sheet's today reaches the date it is deferred until.
            if (t == Transition.SETTLE && isDeferred(c, sheet, claimId)) {
                throw new ConflictResponse("a deferred claim cannot be settled before the date it is deferred until");
            }
            // Four eyes: whoever opened a claim cannot also settle or approve it.
            if (t == Transition.SETTLE && !judgedElsewhere && user.equals(current.openedBy())) {
                throw new ForbiddenResponse("the user who opened a claim cannot settle it");
            }
            if (t == Transition.SETTLE && !judgedElsewhere && user.equals(editedBy)) {
                throw new ForbiddenResponse("the user who last edited a claim cannot settle it");
            }
            if ((t == Transition.APPROVE || t == Transition.REJECT) && !steward
                    && !PersonController.isApprover(c, sheet, user, current.personId())) {
                throw new ForbiddenResponse("only a steward can approve or reject a pending claim");
            }
            if (t == Transition.RESETTLE && !steward) {
                throw new ForbiddenResponse("only a steward can re-settle a claim");
            }
            // Voiding a settled claim: only a steward, and only within 7 days of its settlement
            // (the date of its last SETTLED status log line) by the sheet's today.
            boolean voidsSettled = t == Transition.VOID && "SETTLED".equals(current.status());
            // While the sheet has void reasons, a void needs one of them; with none, it takes none.
            String voidReason = null;
            if (t == Transition.VOID) {
                List<String> reasons = VoidReasonController.reasons(c, sheet);
                if (!reasons.isEmpty()) {
                    if (reason == null || !reasons.contains(reason)) {
                        throw new HttpResponseException(422, "a void needs a reason from the sheet's list");
                    }
                    voidReason = reason;
                }
            }
            if (voidsSettled && !steward) {
                throw new ForbiddenResponse("only a steward can void a settled claim");
            }
            if (voidsSettled) {
                LocalDate settledOn = lastSettledOn(c, sheet, claimId);
                LocalDate today = SheetController.today(c, sheet);
                if (settledOn == null || today.isAfter(settledOn.plusDays(VOID_SETTLED_DAYS))) {
                    throw new HttpResponseException(422, "a settled claim can be voided only within "
                            + VOID_SETTLED_DAYS + " days of its settlement");
                }
            }
            // Restoring: only on the sheet-today the claim was deleted (its last DELETED log line's date).
            if (t == Transition.RESTORE) {
                LocalDate deletedOn = lastLoggedOn(c, sheet, claimId, "DELETED");
                if (deletedOn == null || !deletedOn.equals(SheetController.today(c, sheet))) {
                    throw new HttpResponseException(422, "a deleted claim can be restored only on the day it was deleted");
                }
            }
            if (t == Transition.APPROVE && user.equals(current.openedBy())) {
                throw new ForbiddenResponse("the user who opened a claim cannot approve it");
            }
            if (t == Transition.APPROVE && user.equals(editedBy)) {
                throw new ForbiddenResponse("the user who last edited a claim cannot approve it");
            }
            // Review threshold: a claim whose due is above the threshold in force on its date goes to
            // REVIEW when opened, unnumbered, for a steward to review (which opens it).
            boolean toReview = false;
            if (t == Transition.OPEN) {
                LocalDate date = LocalDate.parse(current.date());
                BigDecimal threshold = SettingsController.reviewThresholds(c, sheet).moneyOn(date);
                if (threshold != null && !boundNa(current)) {
                    RoundingMode reviewMode = Rounding.of(c, sheet).mode(roundOn);
                    BigDecimal liveDue = boundFigure(current) != null ? boundFigure(current) // bound as shown, charge and floor included
                            : Late.of(c, sheet).live(current.status(), waived, PersonController.gradeOn(c, current.personId(), date), date, LocalDate.parse(current.dueBy()),
                            new BigDecimal(current.amount()), due(new BigDecimal(current.amount()), pct, reviewMode),
                            SettingsController.floors(c, sheet).moneyOn(date), reviewMode);
                    toReview = liveDue != null && liveDue.compareTo(threshold) > 0;
                }
            }
            // A claim is numbered when it is settled or approved (below); a void keeps the number it had (never reused).
            String number = current.number();
            String openedBy = t == Transition.OPEN ? user : current.openedBy(); // voiding keeps who opened it
            // Settling freezes the due at the rate the person's grade has now for the claim's date; nothing else changes it.
            // A claim bound by a statement freezes the figure it was bound to, the one it shows.
            // The late charge it has run up by today is frozen in with it.
            // Approving freezes a PENDING claim's figure: its bound one when a statement binds it.
            RoundingMode mode = Rounding.of(c, sheet).mode(roundOn);
            boolean freezes = t == Transition.SETTLE || t == Transition.APPROVE;
            // Re-settling freezes the figure the claim would have today as an open claim bound by
            // no statement: today's rates, grades, floor and late charge.
            BigDecimal frozen = settleOn != null
                    ? (NA.equals(settleOn.due()) ? null : new BigDecimal(settleOn.due())) // as it stood at the end of the date
                    : t == Transition.RESETTLE
                    ? Late.of(c, sheet).live("OPEN", waived, PersonController.gradeOn(c, current.personId(), LocalDate.parse(current.date())), LocalDate.parse(current.date()), LocalDate.parse(current.dueBy()),
                            new BigDecimal(current.amount()), due(new BigDecimal(current.amount()), pct, mode),
                            SettingsController.floors(c, sheet).moneyOn(LocalDate.parse(current.date())), mode)
                    : !freezes
                    ? (current.due() == null ? null : new BigDecimal(current.due()))
                    : boundNa(current) ? null // bound to n/a: nothing to freeze, nor a late charge to add to
                    : boundFigure(current) != null ? boundFigure(current) // bound as shown, charge and floor included
                    : Late.of(c, sheet).live(current.status(), waived, PersonController.gradeOn(c, current.personId(), LocalDate.parse(current.date())), LocalDate.parse(current.date()), LocalDate.parse(current.dueBy()),
                            new BigDecimal(current.amount()), due(new BigDecimal(current.amount()), pct, mode),
                            SettingsController.floors(c, sheet).moneyOn(LocalDate.parse(current.date())), mode);
            // Proof threshold: a claim whose due is above the threshold in force on its date (its person's grade's, else the sheet's) cannot be
            // settled or approved without a proof; this comes before the clerk limit (never PENDING).
            if (freezes && frozen != null && !judgedElsewhere) {
                BigDecimal threshold = SettingsController.proofThresholdOn(c, sheet, current.personId(), LocalDate.parse(current.date()));
                if (threshold != null && frozen.compareTo(threshold) > 0 && proofs(c, sheet, claimId) == 0) {
                    throw new HttpResponseException(422, "a claim with a due above the proof threshold needs a proof first");
                }
                // Proof kinds: while set, such a claim needs at least one proof of each listed kind.
                if (threshold != null && frozen.compareTo(threshold) > 0) {
                    int[] counts = proofCounts(c, sheet, claimId);
                    for (String kind : SettingsController.proofKinds(c, sheet)) {
                        if (counts[PROOF_KINDS.indexOf(kind)] == 0) {
                            throw new HttpResponseException(422, "a claim with a due above the proof threshold needs a " + kind + " proof first");
                        }
                    }
                }
            }
            // Clerk limit: a clerk's settle of a claim whose due is above it (no due is within any)
            // sends it to PENDING, for a steward to approve or reject; nothing is frozen yet.
            String to = toReview ? "REVIEW" : t.to;
            String event = toReview ? "CLAIM_REVIEW" : t.event;
            if (t == Transition.SETTLE && frozen != null && !steward) {
                BigDecimal limit = SettingsController.clerkLimit(c, sheet, current.personId(), LocalDate.parse(current.date()));
                if (limit != null && frozen.compareTo(limit) > 0) {
                    to = "PENDING";
                    event = "CLAIM_PENDING";
                    frozen = null;
                }
            }
            // Settling or approving gives an unnumbered claim the next number in its sequence.
            if ("SETTLED".equals(to) && number == null) {
                number = nextNumber(c, sheet, LocalDate.parse(current.dueBy()));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET status = ?, number = ?, settled_due = ?, opened_by = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setString(1, to);
                ps.setObject(2, number);
                ps.setBigDecimal(3, frozen);
                ps.setString(4, openedBy);
                ps.setLong(5, claimId);
                ps.setString(6, sheet);
                ps.setString(7, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            // Pending SLA: a claim going to PENDING records the sheet's today as its pending day.
            if ("PENDING".equals(to)) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET pending_on = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setDate(1, Date.valueOf(SheetController.today(c, sheet)));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            // Review SLA: a claim going to REVIEW records the sheet's today as its review day.
            if ("REVIEW".equals(to)) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET review_on = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setDate(1, Date.valueOf(SheetController.today(c, sheet)));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            // Reviewing writes CLAIM_REVIEWED (no number yet), then CLAIM_OPENED with the number it now has.
            String reviewed = t == Transition.REVIEW
                    ? Audit.change(event, sheet, user, "person=" + person, "amount=" + current.amount(), "date=" + current.date())
                    : null;
            String line = withNumber(Audit.change(t == Transition.REVIEW ? "CLAIM_OPENED" : event, sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), number);
            if (freezes && "SETTLED".equals(to)) {
                line += " due=" + (frozen == null ? "n/a" : frozen.toPlainString());
                if (settleOn != null) {
                    line += " on=" + settleOn.on();
                }
            }
            if (t == Transition.RESETTLE) {
                line += " old=" + (current.due() == null ? NA : current.due()) + " new=" + (frozen == null ? NA : frozen.toPlainString());
            }
            if (voidsSettled) {
                line += " reversed=" + (current.due() == null ? NA : current.due());
            }
            if (t == Transition.REJECT) {
                line += " reason=" + reason;
            }
            if (voidReason != null) {
                line += " reason=" + voidReason;
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET void_reason = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, voidReason);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            // Settling: a bulk settle marks the claim with its batch, numbering the batch at its first
            // claim; a claim settled one at a time is in no batch.
            if (t == Transition.SETTLE) {
                Integer inBatch = null;
                if (batch != null) {
                    if (batch[0] == 0) {
                        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET last_batch = last_batch + 1 WHERE id = ?")) {
                            ps.setString(1, sheet);
                            ps.executeUpdate();
                        }
                        batch[0] = lastBatch(c, sheet);
                    }
                    inBatch = batch[0];
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET batch = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setObject(1, inBatch);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            log(c, sheet, claimId, to, user);
            Claim changed = withLog(c, sheet, new Claim(claimId, current.personId(), current.amount(), current.date(), current.note(), to, number,
                    money(frozen), openedBy, current.stated(), current.statedDue(), current.corrects(), current.listOrder(), current.dueBy()));
            List<String> lines = new ArrayList<>();
            if (reviewed != null) {
                lines.add(reviewed);
            }
            lines.add(line);
            // Settled, approved or re-settled: each user watching the person is notified, in watch order.
            if ("SETTLED".equals(to)) {
                lines.addAll(WatchController.notifyLines(c, sheet, user, current.personId(), person, number));
            }
            lines.addAll(Rollup.lines(c, sheet, user, before));
            return new StatusChange(changed, lines, "SETTLED".equals(to) ? frozen : null);
        }
    }

    /** How many days after its settlement a steward may still void a settled claim. */
    private static final int VOID_SETTLED_DAYS = 7;

    /** The date of a claim's last SETTLED status log line; null when it has none. */
    private static LocalDate lastSettledOn(Connection c, String sheet, long claimId) throws SQLException {
        return lastLoggedOn(c, sheet, claimId, "SETTLED");
    }

    /** The date of a claim's last status log line with {@code status}; null when it has none. */
    private static LocalDate lastLoggedOn(Connection c, String sheet, long claimId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT on_date FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = ? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The kinds a proof may have; the first is the default. */
    static final List<String> PROOF_KINDS = List.of("receipt", "photo");

    /** The claim's proofs count of each kind, in the order of {@link #PROOF_KINDS}. */
    private static int[] proofCounts(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proofs, proof_photos FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new int[] {rs.getInt(1) - rs.getInt(2), rs.getInt(2)} : new int[] {0, 0};
            }
        }
    }

    /** The claim's proofs count. */
    private static int proofs(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proofs FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/proof — raise a claim's proofs count by one. Refused when
     * the claim is SETTLED or VOID (409) or dated inside a closed period (423). Writes
     * CLAIM_PROOF_ADDED ending {@code proofs=<count>}, then {@code kind=<kind>} when a kind was chosen.
     * The body's {@code kind} is receipt or photo (receipt when blank); any other is refused (400).
     */
    public static void addProof(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Object rawKind = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("kind");
        String chosen = rawKind == null ? "" : rawKind.toString().trim();
        if (!chosen.isEmpty() && !PROOF_KINDS.contains(chosen)) {
            throw new BadRequestResponse("a proof's kind must be receipt or photo");
        }
        Claim proved = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            if ("SETTLED".equals(current.status()) || "VOID".equals(current.status()) || "DELETED".equals(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot gain a proof");
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            int count;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET proofs = proofs + 1" + ("photo".equals(chosen) ? ", proof_photos = proof_photos + 1" : "")
                            + " WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            count = proofs(c, sheet, claimId);
            String line = withNumber(Audit.change("CLAIM_PROOF_ADDED", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number())
                    + " proofs=" + count + (chosen.isEmpty() ? "" : " kind=" + chosen);
            Claim changed = withLog(c, sheet, current);
            Audit.recordAndCommit(c, line);
            return changed;
        });
        ctx.json(proved);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/comment — add a comment ({@code text}) to a claim, kept with
     * the user who wrote it and the sheet's today. A blank comment is refused (400). Any claim, in any
     * status, can be commented. Writes COMMENT_ADDED, naming the claim like every claim line and ending
     * {@code text=<text>}.
     */
    public static void addComment(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object raw = body.get("text");
        String text = raw == null ? "" : raw.toString().strip();
        if (text.isEmpty()) {
            throw new BadRequestResponse("a comment cannot be empty");
        }
        if (text.length() > 2000) {
            throw new BadRequestResponse("a comment is too long");
        }
        Claim commented = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_comment (sheet_id, claim_id, by_user, on_date, text) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setString(3, user);
                ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
                ps.setString(5, text);
                ps.executeUpdate();
            }
            String line = withNumber(Audit.change("COMMENT_ADDED", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number())
                    + " text=" + text;
            Claim changed = withLog(c, sheet, current);
            Audit.recordAndCommit(c, line);
            return changed;
        });
        ctx.json(commented);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/remind — remind an OPEN or PENDING claim: its reminded
     * date becomes the sheet's today. Refused when the claim is in any other status, or was already
     * reminded on the sheet's today (409). Writes REMIND, naming the claim like every claim line; when the
     * sheet has an escalation gap and the previous reminder was at least that many days before the sheet's
     * today, the claim is escalated (once ever) and ESCALATE, naming it, follows the REMIND line.
     */
    public static void remind(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Claim reminded = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            Claim current;
            String person;
            LocalDate remindedOn;
            boolean escalated;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name, c.reminded_on, c.escalated_on FROM claim c "
                            + "JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                    remindedOn = rs.getDate(17) == null ? null : rs.getDate(17).toLocalDate();
                    escalated = rs.getDate(18) != null;
                }
            }
            if (!"OPEN".equals(current.status()) && !"PENDING".equals(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be reminded");
            }
            LocalDate today = SheetController.today(c, sheet);
            if (today.equals(remindedOn)) {
                throw new ConflictResponse("the claim was already reminded today");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET reminded_on = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            List<String> lines = new ArrayList<>();
            lines.add(withNumber(Audit.change("REMIND", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number()));
            Integer gap = SettingsController.escalateAfter(c, sheet);
            if (gap != null && !escalated && remindedOn != null && !remindedOn.plusDays(gap).isAfter(today)) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET escalated_on = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                lines.add(withNumber(Audit.change("ESCALATE", sheet, user,
                        "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number()));
            }
            Claim changed = withLog(c, sheet, current);
            Audit.recordAndCommit(c, lines);
            return changed;
        });
        ctx.json(reminded);
    }

    /** Whether the claim is deferred now: deferred to a date after the sheet's today and not bound by a statement. */
    private static boolean isDeferred(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + PersonController.deferred("c") + " FROM claim c WHERE c.id = ? AND c.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/defer {until} — defer an OPEN claim to a date after the
     * sheet's today. Until the sheet's today reaches that date the claim counts in no total, is not
     * overdue, cannot be settled and is left unbound by a statement; from that day on it is an OPEN
     * claim like any other. A claim a statement binds keeps counting (and can be settled) while bound:
     * the deferral takes effect only once the binding ends ({@link PersonController#deferred}). Refused when the date is not a date after today (422), the claim is not
     * OPEN (409) or it is dated inside a closed period (423). Writes CLAIM_DEFERRED ending
     * {@code until=<date>}, and the rollup lines.
     */
    public static void defer(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("until");
        LocalDate until;
        try {
            until = LocalDate.parse(raw == null ? "" : raw.toString().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("until must be a date (yyyy-mm-dd)");
        }
        Claim deferred = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            if (!"OPEN".equals(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be deferred");
            }
            if (!until.isAfter(SheetController.today(c, sheet))) {
                throw new HttpResponseException(422, "a claim can only be deferred to a date after the sheet's today");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET deferred_until = ? WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                ps.setDate(1, Date.valueOf(until));
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            History.claim(c, sheet, claimId);
            String line = withNumber(Audit.change("CLAIM_DEFERRED", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number())
                    + " until=" + until;
            Claim changed = withLog(c, sheet, current);
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return changed;
        });
        ctx.json(deferred);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/hold — hold an OPEN or PENDING claim, or release it when held.
     * A held claim still counts in every total. Refused for any other status (409). Writes CLAIM_HELD or
     * CLAIM_RELEASED naming the claim, and the rollup lines.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Claim toggled = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Claim current;
            String person;
            boolean held;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name, c.held FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                    held = rs.getBoolean(17);
                }
            }
            if (!isOpen(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be " + (held ? "released" : "held"));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET held = ? WHERE id = ? AND sheet_id = ? AND status = ? AND held = ?")) {
                ps.setBoolean(1, !held);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, current.status());
                ps.setBoolean(5, held);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            String line = withNumber(Audit.change(held ? "CLAIM_RELEASED" : "CLAIM_HELD", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number());
            Claim changed = withLog(c, sheet, current);
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return changed;
        });
        ctx.json(toggled);
    }

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/share {personId, share} — share a claim with another person
     * on the sheet at a percent (up to two decimals, more than 0.00). Each holder's due-total counts their
     * part: the claim's amount times their share divided by 100, times the rate of the holder's own grade
     * in force on the claim's date divided by 100, rounded like the claim (0.00 when their grade has no
     * rate) ({@link #holderPart}); a SETTLED claim keeps its parts as frozen, its frozen due times the
     * share divided by 100, rounded half to even ({@link #part}). The claim's own person's counts the
     * claim's due less those parts ({@link Rollup}). Refused when the share is not a percent above 0.00 (400), the claim is
     * SETTLED, VOID or DELETED (409), or the person is the claim's own, already holds a share of it, or
     * the shares would total more than 100.00 (422). Writes CLAIM_SHARED naming the claim and ending
     * {@code with=<person> share=<share>}, and the rollup lines.
     */
    public static void share(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        long withId;
        try {
            withId = Long.parseLong(String.valueOf(body.get("personId")).trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("personId must name a person on the sheet");
        }
        String rawShare = body.get("share") == null ? "" : String.valueOf(body.get("share")).trim();
        if (!SHARE.matcher(rawShare).matches()) {
            throw new BadRequestResponse("share must be a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(rawShare).setScale(2);
        if (share.signum() <= 0) {
            throw new BadRequestResponse("share must be more than 0.00");
        }
        Claim shared = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            if (List.of("SETTLED", "VOID", "DELETED").contains(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be shared");
            }
            String with = personName(c, sheet, withId);
            if (current.personId() == withId) {
                throw new HttpResponseException(422, "a claim cannot be shared with its own person");
            }
            BigDecimal total = share;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, share FROM claim_share WHERE claim_id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getLong(1) == withId) {
                            throw new HttpResponseException(422, "the person already holds a share of the claim");
                        }
                        total = total.add(rs.getBigDecimal(2));
                    }
                }
            }
            if (total.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new HttpResponseException(422, "the shares would total more than 100.00");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_share (sheet_id, claim_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setLong(3, withId);
                ps.setBigDecimal(4, share);
                ps.executeUpdate();
            }
            String line = withNumber(Audit.change("CLAIM_SHARED", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number())
                    + " with=" + with + " share=" + share.toPlainString();
            Claim changed = withLog(c, sheet, current);
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return changed;
        });
        ctx.json(shared);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/waive — a steward waives an OPEN or PENDING claim's late
     * charge: from then on it bears none, whatever its overdue state (it may still be overdue). Refused
     * when the user is no steward (403), the claim is not OPEN or PENDING or is already waived (409), or
     * its due-by is inside a closed period (423). Writes CLAIM_WAIVED naming the claim, and the rollup lines.
     */
    public static void waive(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Claim waived = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward can waive a claim's late charge");
            }
            Claim current;
            String person;
            boolean already;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name, c.waived FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                    already = rs.getBoolean(17);
                }
            }
            if (!isOpen(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim's late charge cannot be waived");
            }
            if (already) {
                throw new ConflictResponse("the claim's late charge is already waived");
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET waived = TRUE WHERE id = ? AND sheet_id = ? AND status = ? AND NOT waived")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.setString(3, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            History.claim(c, sheet, claimId);
            String line = withNumber(Audit.change("CLAIM_WAIVED", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number());
            Claim changed = withLog(c, sheet, current);
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return changed;
        });
        ctx.json(waived);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/review-assign {user} — a steward assigns a REVIEW claim's
     * review to a user (replacing any earlier assignment); the claim keeps it once reviewed. Refused when
     * the user is blank (400), the signed-in user is no steward (403) or the claim is not REVIEW (409).
     * Writes REVIEW_ASSIGNED naming the claim and ending user=<user>.
     */
    public static void assignReview(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String assignee = body.get("user") == null ? "" : body.get("user").toString().trim();
        if (assignee.isEmpty() || assignee.length() > 200) {
            throw new BadRequestResponse("a user name is required");
        }
        Claim assigned = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward can assign a claim's review");
            }
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            if (!"REVIEW".equals(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim's review cannot be assigned");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET review_user = ? WHERE id = ? AND sheet_id = ? AND status = 'REVIEW'")) {
                ps.setString(1, assignee);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            String line = withNumber(Audit.change("REVIEW_ASSIGNED", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number())
                    + " user=" + assignee;
            Claim changed = withLog(c, sheet, current);
            Audit.recordAndCommit(c, line);
            return changed;
        });
        ctx.json(assigned);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/reassign {personId} — a steward moves a DRAFT, OPEN or
     * PENDING claim to another person on the sheet. It keeps its date, takes the next number in its
     * sequence when it has one (see {@link #nextNumber}; the old one is never reused), loses any figure a
     * statement bound it to (live again until its new person's next statement) and is listed as its
     * new person's newest claim. Refused when the user is no steward (403), the claim is SETTLED or
     * VOID or already the person's (409), it is a correction or dated after the new person retired
     * (422), or its date is inside a closed period (423). Writes CLAIM_REASSIGNED ending
     * {@code from=<old name> to=<new name>}, and the rollup lines.
     */
    public static void reassign(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Object rawPerson = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("personId");
        long toId;
        try {
            toId = Long.parseLong(String.valueOf(rawPerson).trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("personId must name a person on the sheet");
        }
        ctx.json(move(sheet, user, claimId, toId, false));
    }

    record BulkReassignResult(int reassigned, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/bulk-reassign {ids, personId} — move the chosen claims to one person
     * together, in list order (people in list order, newest claim first within a person), each by
     * the rules of moving one claim ({@link #reassign}), in its own change with its own
     * CLAIM_REASSIGNED and rollup lines. A chosen claim already the person's goes through as a
     * move (it is listed as their newest). Each that cannot be moved is left as it is. Answers how
     * many were moved and refused, and the claims as they now are.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        long toId;
        try {
            toId = Long.parseLong(String.valueOf(body.get("personId")).trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("personId must name a person on the sheet");
        }
        BulkOutcome o = bulkEach(ctx, claimId -> move(sheet, user, claimId, toId, true));
        ctx.json(new BulkReassignResult(o.changed().size(), o.refused(), o.changed()));
    }

    /**
     * Move one claim to person {@code toId} in its own transaction; a refusal throws and writes
     * nothing. {@code allowSame} lets a claim already the person's go through as a move.
     */
    private static Claim move(String sheet, String user, long claimId, long toId, boolean allowSame) throws SQLException {
        return Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            SettingsController.refuseUnlessAllowed(c, sheet, user, "reassign");
            Claim current;
            String from;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    from = rs.getString(16);
                }
            }
            String to = personName(c, sheet, toId);
            if (!List.of("DRAFT", "OPEN", "PENDING").contains(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be moved");
            }
            if (current.personId() == toId && !allowSame) {
                throw new ConflictResponse("the claim is already this person's");
            }
            if (current.corrects() != null) {
                throw new HttpResponseException(422, "a correction stays with the person whose claim it corrects");
            }
            LocalDate date = LocalDate.parse(current.date());
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            PersonController.refuseIfRetired(c, sheet, toId, date);
            long listOrder;
            try (PreparedStatement ps = c.prepareStatement("SELECT NEXT VALUE FOR claim_list_seq");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                listOrder = rs.getLong(1);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET person_id = ?, stated = FALSE, stated_due = NULL, stated_na = FALSE, list_order = ? "
                            + "WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setLong(1, toId);
                ps.setLong(2, listOrder);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                ps.setString(5, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            // A numbered claim takes the next number in its sequence; its old one is never reused.
            String number = current.number() == null ? null : nextNumber(c, sheet, LocalDate.parse(current.dueBy()));
            if (number != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET number = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, number);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            History.claim(c, sheet, claimId);
            String line = withNumber(Audit.change("CLAIM_REASSIGNED", sheet, user,
                    "person=" + to, "amount=" + current.amount(), "date=" + current.date()), number)
                    + " from=" + from + " to=" + to;
            Claim reassigned = withLog(c, sheet, new Claim(claimId, toId, current.amount(), current.date(), current.note(), current.status(),
                    number, current.due(), current.openedBy(), false, null, current.corrects(), listOrder, current.dueBy()));
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return reassigned;
        });
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/redate {date} — a steward re-dates an OPEN or PENDING
     * claim. Its due-by stays as it was fixed and a figure a statement bound it to stays bound; its
     * period (that of its due-by) and its number stay as they were. Refused when the date is not
     * a date (400), the user is no steward (403), the claim is not OPEN or PENDING (409), the date is
     * after its person retired (422), or the claim's due-by is inside a closed period (423).
     * Writes CLAIM_REDATED naming the claim with its new date and number and ending
     * {@code old=<old date> new=<new date>}, and the rollup lines.
     */
    public static void redate(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("date");
        LocalDate date;
        try {
            date = LocalDate.parse(raw == null ? "" : raw.toString().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("date must be a date (yyyy-mm-dd)");
        }
        ctx.json(redateOne(sheet, user, claimId, date));
    }

    record BulkRedateResult(int redated, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/bulk-redate {ids, date} — re-date the chosen claims together, in list
     * order (people in list order, newest claim first within a person), each by the rules of
     * re-dating one claim ({@link #redate}), in its own change with its own CLAIM_REDATED and rollup
     * lines. Each that cannot be re-dated is left as it is. Refused (400) when the date is not a
     * date. Answers how many were re-dated and refused, and the claims as they now are.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Object raw = ctx.bodyAsClass(Map.class).get("date");
        LocalDate date;
        try {
            date = LocalDate.parse(raw == null ? "" : raw.toString().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("date must be a date (yyyy-mm-dd)");
        }
        BulkOutcome o = bulkEach(ctx, claimId -> redateOne(sheet, user, claimId, date));
        ctx.json(new BulkRedateResult(o.changed().size(), o.refused(), o.changed()));
    }

    /** Re-date one claim in its own transaction; a refusal throws and writes nothing. */
    private static Claim redateOne(String sheet, String user, long claimId, LocalDate date) throws SQLException {
        return Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward can re-date a claim");
            }
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            if (!isOpen(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be re-dated");
            }
            LocalDate old = LocalDate.parse(current.date());
            // Its period is that of its due-by, which a re-date leaves as it is, so its number stays.
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            PersonController.refuseIfRetired(c, sheet, current.personId(), date);
            String number = current.number();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET claim_date = ?, number = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, number);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                ps.setString(5, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            History.claim(c, sheet, claimId);
            String line = withNumber(Audit.change("CLAIM_REDATED", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + date), number)
                    + " old=" + old + " new=" + date;
            Claim changed = withLog(c, sheet, new Claim(claimId, current.personId(), current.amount(), date.toString(),
                    current.note(), current.status(), number, current.due(), current.openedBy(), current.stated(),
                    current.statedDue(), current.corrects(), current.listOrder(), current.dueBy()));
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return changed;
        });
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/due-by {date} — a steward sets a DRAFT, OPEN or PENDING
     * claim's due-by directly. It stays as set: a holiday added later does not re-fix it
     * ({@code due_by_set}). Overdue, the late charge, grace and the claim's period follow it, as they
     * follow any due-by. Refused when the date is not a date (400), the user is no steward (403), the
     * claim is any other status (409), or its due-by or the new one is inside a closed period (423).
     * Writes CLAIM_DUE_BY_SET naming the claim and ending {@code old=<old due-by> new=<new>}, and the
     * rollup lines.
     */
    public static void setDueBy(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("date");
        LocalDate date;
        try {
            date = LocalDate.parse(raw == null ? "" : raw.toString().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("date must be a date (yyyy-mm-dd)");
        }
        Claim set = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward can set a claim's due-by");
            }
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            if (!List.of("DRAFT", "OPEN", "PENDING").contains(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim's due-by cannot be set");
            }
            LocalDate old = LocalDate.parse(current.dueBy());
            PeriodController.refuseIfClosed(c, sheet, old);
            PeriodController.refuseIfClosed(c, sheet, date);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            History.claim(c, sheet, claimId);
            String line = withNumber(Audit.change("CLAIM_DUE_BY_SET", sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()), current.number())
                    + " old=" + old + " new=" + date;
            Claim changed = withLog(c, sheet, new Claim(claimId, current.personId(), current.amount(), current.date(),
                    current.note(), current.status(), current.number(), current.due(), current.openedBy(), current.stated(),
                    current.statedDue(), current.corrects(), current.listOrder(), date.toString()));
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return changed;
        });
        ctx.json(set);
    }

    record SplitResult(Claim original, Claim created) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/split {amount} — split an amount (more than 0.00 and
     * less than the claim's) off an OPEN claim. The claim keeps the rest of its amount and loses any
     * figure a statement bound it to; a new OPEN claim with the split-off amount, the same date and
     * note, the next number, opened by the user, its due-by fixed now from the terms in force on the
     * sheet's today (its created_on) and its split-from the original's number, is listed as its person's newest. Refused when
     * the amount is not a number with up to two decimals (400) or not within those bounds (422), the
     * claim is not OPEN or is deferred (409), the user's role may not open a claim (403), or the
     * claim is dated inside a closed period (423). Writes CLAIM_SPLIT naming the original with its
     * remaining amount and ending {@code into=<new number>}, then CLAIM_OPENED for the new claim,
     * then the rollup lines.
     */
    public static void split(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("amount");
        BigDecimal part = amount(raw);
        SplitResult result = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            SplitChange change = applySplit(c, sheet, user, claimId, part);
            List<String> lines = new ArrayList<>(change.lines());
            lines.addAll(Rollup.lines(c, sheet, user, before));
            Audit.recordAndCommit(c, lines);
            return change.result();
        });
        ctx.json(result);
    }

    /** A split made but not committed: the two claims and its audit lines (the rollup lines not included). */
    private record SplitChange(SplitResult result, List<String> lines) {
    }

    /** Split {@code part} off an OPEN claim on {@code c} without committing it; a refusal throws. */
    private static SplitChange applySplit(Connection c, String sheet, String user, long claimId, BigDecimal part)
            throws SQLException {
        {
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS.replaceAll("(^|, )", "$1c.") + ", p.name FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = claim(rs);
                    person = rs.getString(16);
                }
            }
            LocalDate date = LocalDate.parse(current.date());
            // A split is judged by the original claim alone.
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            if (!"OPEN".equals(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be split");
            }
            if (isDeferred(c, sheet, claimId)) {
                throw new ConflictResponse("a deferred claim cannot be split");
            }
            // The new claim is the user's to open.
            SettingsController.refuseUnlessAllowed(c, sheet, user, "open");
            BigDecimal whole = new BigDecimal(current.amount());
            if (part.signum() <= 0 || part.compareTo(whole) >= 0) {
                throw new HttpResponseException(422, "the amount split off must be more than 0.00 and less than the claim's");
            }
            BigDecimal rest = whole.subtract(part).setScale(2);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL, stated_na = FALSE "
                            + "WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                ps.setBigDecimal(1, rest);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            History.claim(c, sheet, claimId);
            LocalDate createdOn = SheetController.today(c, sheet);
            LocalDate dueBy = HolidayController.dueBy(c, sheet, date,
                    SettingsController.termsOn(c, sheet, current.personId(), createdOn));
            String number = null; // numbered when it is settled
            long newId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, status, number, opened_by, split_from, late_entry, tags, created_on) "
                            + "VALUES (?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, (SELECT tags FROM claim WHERE id = ?), ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, current.personId());
                ps.setBigDecimal(3, part);
                ps.setDate(4, Date.valueOf(date));
                ps.setString(5, current.note());
                ps.setDate(6, Date.valueOf(dueBy));
                ps.setString(7, number);
                ps.setString(8, user);
                ps.setString(9, current.number());
                // A late entry when its own due-by is inside a soft-closed period.
                ps.setBoolean(10, PeriodController.inSoftClosed(c, sheet, dueBy));
                // It carries the original's tags.
                ps.setLong(11, claimId);
                ps.setDate(12, Date.valueOf(createdOn));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    newId = keys.getLong(1);
                }
            }
            log(c, sheet, newId, "OPEN", user);
            Claim original = withLog(c, sheet, new Claim(claimId, current.personId(), rest.toPlainString(), current.date(),
                    current.note(), current.status(), current.number(), current.due(), current.openedBy(), false, null,
                    current.corrects(), current.listOrder(), current.dueBy()));
            Claim created = withLog(c, sheet, new Claim(newId, current.personId(), part.toPlainString(), current.date(),
                    current.note(), "OPEN", number, null, user, false, null, null, listOrder(c, newId), dueBy.toString()));
            List<String> lines = new ArrayList<>();
            lines.add(withNumber(Audit.change("CLAIM_SPLIT", sheet, user,
                    "person=" + person, "amount=" + rest.toPlainString(), "date=" + current.date()), current.number())
                    + " into=" + (number == null ? "" : number));
            lines.add(withNumber(Audit.change("CLAIM_OPENED", sheet, user,
                    "person=" + person, "amount=" + part.toPlainString(), "date=" + current.date()), number));
            return new SplitChange(new SplitResult(original, created), lines);
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle-part {amount} — part-settle an OPEN claim: the
     * amount is split off exactly as {@link #split} does, and the new claim is settled at once by the
     * user exactly as a settle does (to PENDING when the clerk limit says so). The four-eyes rules and
     * the proof rule are judged on the original claim, as a settle of it would judge them; a refused
     * split or settle refuses the whole and writes nothing. Writes the split's lines and its rollup
     * lines, then the settle's. Answers the original as it now is and the new claim, settled.
     */
    public static void settlePart(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Object raw = ctx.body().isBlank() ? null : ctx.bodyAsClass(Map.class).get("amount");
        BigDecimal part = amount(raw);
        SplitResult result = Database.transaction(c -> {
            // The original is judged as a settle of it would be (four eyes, proof); a trial undone at once.
            Savepoint trial = c.setSavepoint();
            try {
                applyStatus(c, sheet, user, claimId, Transition.SETTLE, null, null);
            } finally {
                c.rollback(trial);
            }
            Rollup.Snapshot before = Rollup.before(c, sheet);
            SplitChange split = applySplit(c, sheet, user, claimId, part);
            List<String> lines = new ArrayList<>(split.lines());
            lines.addAll(Rollup.lines(c, sheet, user, before));
            StatusChange settle = applyStatus(c, sheet, user, split.result().created().id(), Transition.SETTLE, null,
                    null, true);
            lines.addAll(settle.lines());
            Audit.recordAndCommit(c, lines);
            return new SplitResult(split.result().original(), settle.claim());
        });
        ctx.json(result);
    }

    /** A claim's place in the list. */
    private static long listOrder(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT list_order FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /**
     * Take the next number for a claim dated {@code date}. The sheet row is locked until the
     * transaction ends, so claims opened at the same moment get consecutive numbers; a refused
     * change rolls it back. While period numbering is on (its from-date set, and the sheet's today
     * on or after it) the number is the next in the claim's period, {@code <period>-<n>}, or
     * {@code X-<n>} for a claim in no period; otherwise it is the next sheet-wide number within the
     * fiscal year (by the sheet's fiscal start month) that {@code date} falls in, {@code FY<yyyy>-<n>},
     * counting from 1 each fiscal year and shared by every sheet of the tree (see {@link #treeOf}):
     * one after the last given for that year anywhere in the tree. Numbers given before stay.
     */
    static String nextNumber(Connection c, String sheet, LocalDate date) throws SQLException {
        LocalDate from;
        LocalDate today;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT period_numbering_from, today FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such sheet");
                }
                java.sql.Date d = rs.getDate(1);
                from = d == null ? null : d.toLocalDate();
                today = rs.getDate(2).toLocalDate();
            }
        }
        if (from != null && !today.isBefore(from)) {
            String key = "X";
            String prefix = "X";
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(date));
                ps.setDate(3, java.sql.Date.valueOf(date));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        key = Long.toString(rs.getLong(1));
                        prefix = rs.getString(2);
                    }
                }
            }
            int n = 0;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last_number FROM claim_sequence WHERE sheet_id = ? AND seq_key = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, key);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        n = rs.getInt(1);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_sequence (sheet_id, seq_key, last_number) KEY (sheet_id, seq_key) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, key);
                ps.setInt(3, n + 1);
                ps.executeUpdate();
            }
            return prefix + "-" + (n + 1);
        }
        // Sheet-wide numbering restarts each fiscal year: FY<yyyy>-<n>, the fiscal year being the one
        // (by this sheet's fiscal start month) that the claim's date falls in. The sheets of a tree
        // share each year's sequence: the next number follows the last one given for that year
        // anywhere in the tree. Every sheet of the tree is locked, in id order.
        int startMonth = SettingsController.fiscalStartMonth(c, sheet);
        String fy = "FY" + (date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1);
        int n = 0;
        List<String> tree = treeOf(c, sheet);
        for (String s : tree) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, s);
                ps.executeQuery().close();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last_number FROM claim_sequence WHERE sheet_id = ? AND seq_key = ?")) {
                ps.setString(1, s);
                ps.setString(2, fy);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        n = Math.max(n, rs.getInt(1));
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_sequence (sheet_id, seq_key, last_number) KEY (sheet_id, seq_key) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, fy);
            ps.setInt(3, n + 1);
            ps.executeUpdate();
        }
        return fy + "-" + (n + 1);
    }

    /** Every sheet of the tree the sheet is in (its root and all the root's descendants), in id order. */
    static List<String> treeOf(Connection c, String sheet) throws SQLException {
        List<String> up = Rates.ancestors(c, sheet, 1000);
        String root = up.isEmpty() ? sheet : up.get(up.size() - 1);
        java.util.TreeSet<String> seen = new java.util.TreeSet<>();
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>();
        seen.add(root);
        todo.add(root);
        while (!todo.isEmpty()) {
            String at = todo.poll();
            try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id FROM sheet_parent WHERE parent_id = ?")) {
                ps.setString(1, at);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (seen.add(child)) {
                            todo.add(child);
                        }
                    }
                }
            }
        }
        seen.add(sheet);
        return new ArrayList<>(seen);
    }

    /**
     * The figure a claim's last statement bound it to; null when unbound or bound to none.
     */
    private static BigDecimal boundFigure(Claim claim) {
        return claim.stated() && claim.statedDue() != null && !boundNa(claim)
                ? new BigDecimal(claim.statedDue()) : null;
    }

    /** The figure a claim bound to none shows. */
    static final String NA = "n/a";

    /** Whether a statement bound the claim to n/a (its rate had ended), and it still shows that. */
    private static boolean boundNa(Claim claim) {
        return claim.stated() && NA.equals(claim.statedDue());
    }

    /** Whether a claim of this status is open: OPEN, or PENDING a steward's approval. */
    static boolean isOpen(String status) {
        return "OPEN".equals(status) || "PENDING".equals(status);
    }

    /** The due on an amount at a percent, rounded to cents in the given mode; null without a rate. */
    static BigDecimal due(BigDecimal amount, BigDecimal pct, RoundingMode mode) {
        return pct == null ? null : amount.multiply(pct).movePointLeft(2).setScale(2, mode);
    }

    /**
     * SQL for the rate a claim (aliased {@code c}) goes by: its person's grade on its date in force on
     * that date, the sheet's own else its ancestors' ({@link Rates}), leaving out forward-only rates saved
     * after the claim was added (V86); NULL when none is.
     */
    static final String RATE = "RATE_FOR(c.sheet_id, " + PersonController.gradeOn("c.person_id", "c.claim_date") + ", c.claim_date, c.added_seq)";

    /**
     * SQL for the date a claim (aliased {@code c}) rounds by: the date of the claim it corrects for a
     * correction, otherwise its own date.
     */
    static final String ROUND_ON = "COALESCE((SELECT k.claim_date FROM claim k WHERE k.sheet_id = c.sheet_id "
            + "AND k.person_id = c.person_id AND k.number = c.corrects), c.claim_date)";

    /**
     * The sheet's rounding policy: a claim rounding by a date before the policy date (the sheet's
     * today when none is set) rounds half up; on or after it, half to even.
     */
    record Rounding(LocalDate policyDate, SettingsController.Dated modes) {

        static Rounding of(Connection c, String sheet) throws SQLException {
            LocalDate set = SettingsController.policyDate(c, sheet);
            return new Rounding(set != null ? set : SheetController.today(c, sheet), SettingsController.dated(c, sheet, "rounding"));
        }

        /**
         * The rounding mode in force on the date ({@code rounding}: half-up or half-even, dated like the
         * floor) decides; with none in force on it, the policy date does.
         */
        RoundingMode mode(LocalDate roundOn) {
            String set = modes == null ? null : modes.on(roundOn);
            if ("half-up".equals(set)) {
                return RoundingMode.HALF_UP;
            }
            if ("half-even".equals(set)) {
                return RoundingMode.HALF_EVEN;
            }
            return roundOn.isBefore(policyDate) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN;
        }
    }

    /**
     * What the sheet charges on an overdue claim: its late percents (by from-date), its today, and each
     * grade's grace days (by grade, each by from-date).
     */
    record Late(SettingsController.Dated pcts, LocalDate today, Map<String, SettingsController.Dated> graces) {

        static Late of(Connection c, String sheet) throws SQLException {
            return new Late(SettingsController.latePcts(c, sheet), SheetController.today(c, sheet), SettingsController.graces(c, sheet));
        }

        /**
         * The date a claim is overdue after: its due-by plus the grace days of its person's grade on its
         * date ({@code grade}, null for none) in force on that date; the due-by itself when there is none.
         * The 30-day boundaries of the late charge are counted from it too.
         */
        LocalDate graced(String grade, LocalDate date, LocalDate dueBy) {
            SettingsController.Dated grace = grade == null ? null : graces.get(grade.trim());
            String days = grace == null ? null : grace.on(date);
            return days == null ? dueBy : dueBy.plusDays(Integer.parseInt(days));
        }

        /** Whether an open claim (OPEN or PENDING) is past its due-by plus its grace on the sheet's today. */
        boolean overdue(String status, String grade, LocalDate date, LocalDate dueBy) {
            return isOpen(status) && graced(grade, date, dueBy).isBefore(today);
        }

        /**
         * A counting claim's figure with its late charge on top: an OPEN claim whose due-by is before
         * today gains, for every full 30 days it is overdue, the late percent in force on that boundary date
         * (the due-by plus 30, 60, 90 ... days) of its figure plus the charges of the boundaries before it,
         * each rounded like the claim, added up. Null stays null.
         */
        BigDecimal withCharge(String status, LocalDate date, LocalDate dueBy, BigDecimal figure, RoundingMode mode) {
            // A correction's figure (below zero) gains no late charge.
            if (figure == null || !isOpen(status) || figure.signum() < 0) {
                return figure;
            }
            long periods = java.time.temporal.ChronoUnit.DAYS.between(dueBy, today) / 30;
            if (periods <= 0) {
                return figure;
            }
            // Each full 30 days overdue charges the percent in force on its boundary date of the figure plus
            // the earlier boundaries' charges (compounding), rounded on its own.
            BigDecimal charge = BigDecimal.ZERO.setScale(2);
            for (long n = 1; n <= periods; n++) {
                BigDecimal pct = pcts.moneyOn(dueBy.plusDays(30 * n));
                if (pct != null && pct.signum() != 0) {
                    charge = charge.add(due(figure.add(charge), pct, mode));
                }
            }
            return figure.add(charge);
        }

        /**
         * A non-settled claim's due: its figure (the rate figure, or the one a statement bound) raised to at
         * least the floor (the sheet's in force on its date), applied first, with the late charge worked out
         * on that floored figure on top.
         * A correction (a negative amount) has neither floor nor charge, a waived claim no charge. Null stays null.
         */
        BigDecimal live(String status, boolean waived, String grade, LocalDate date, LocalDate dueBy, BigDecimal amount, BigDecimal figure, BigDecimal floor, RoundingMode mode) {
            if (figure == null || amount.signum() < 0) {
                return figure;
            }
            // The floor applies first; the late charge is worked out on the floored figure.
            BigDecimal floored = floor == null ? figure : figure.max(floor.setScale(2));
            // A waived claim bears no late charge, whatever its overdue state.
            return waived ? floored : withCharge(status, date, graced(grade, date, dueBy), floored, mode);
        }
    }

    /** An amount with two decimals; null stays null. */
    static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }

    /** An audit line, ending with {@code number=<n>} when the claim has a number. */
    private static String withNumber(String line, String number) {
        return number == null ? line : line + " number=" + number;
    }

    /** The name of a person on the sheet; refused when there is no such person. */
    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person on this sheet");
                }
                return rs.getString(1);
            }
        }
    }

    record Fields(BigDecimal amount, LocalDate date, String note, String corrects, // corrects: null when none named
            String ref, // ref: the external reference, trimmed; null when none was given
            String tags) { // tags: normalised ({@link ClaimController#tags}); null when none were given
        Fields(BigDecimal amount, LocalDate date, String note) {
            this(amount, date, note, null, null, null);
        }

        /** These fields with the external reference {@code ref} (blank: none). */
        Fields withRef(String ref) {
            return new Fields(amount, date, note, corrects, ClaimController.ref(ref), tags);
        }

        Claim toClaim(long id, long personId, String status, String number, String due, String openedBy,
                boolean stated, String statedDue, long listOrder, String dueBy) {
            return new Claim(id, personId, amount.toPlainString(), date.toString(), note, status, number, due, openedBy,
                    stated, statedDue, corrects, listOrder, dueBy, List.of(), null, 0, null, null, false, null, ref, tags, null, List.of(), null, List.of(), 0, false, false, 0, false, List.of(), null, false);
        }

        /** The audit record of this claim's change: who it is for, its amount and its date. */
        String audit(String event, String sheet, String user, String person) {
            return Audit.change(event, sheet, user,
                    "person=" + person, "amount=" + amount.toPlainString(), "date=" + date);
        }
    }

    /**
     * Refuse (422) a correction that does not name a SETTLED claim of the same person by number, and
     * a claim of 0.00 or more that names one.
     */
    static void refuseUnlessCorrects(Connection c, String sheet, long personId, Fields f) throws SQLException {
        refuseUnlessCorrects(c, sheet, personId, f, null);
    }

    /**
     * As {@link #refuseUnlessCorrects(Connection, String, long, Fields)}, and refuse (422) a correction
     * larger than what remains of the claim it corrects: its amount less the corrections already made
     * against it (VOID and DELETED ones left out, as is {@code excluding}, the claim being changed).
     */
    static void refuseUnlessCorrects(Connection c, String sheet, long personId, Fields f, Long excluding)
            throws SQLException {
        if (f.amount().signum() >= 0) {
            if (f.corrects() != null) {
                throw new HttpResponseException(422, "only a claim with a negative amount corrects another");
            }
            return;
        }
        if (f.corrects() == null) {
            throw new HttpResponseException(422, "a negative amount must name the settled claim it corrects");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND person_id = ? AND number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, f.corrects());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new HttpResponseException(422, "claim " + f.corrects() + " is not a settled claim of this person");
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT t.amount + COALESCE((SELECT SUM(k.amount) FROM claim k WHERE k.sheet_id = t.sheet_id "
                        + "AND k.person_id = t.person_id AND k.corrects = t.number AND k.status NOT IN ('VOID', 'DELETED') "
                        + "AND k.id <> ?), 0) FROM claim t WHERE t.sheet_id = ? AND t.person_id = ? AND t.number = ? "
                        + "AND t.status = 'SETTLED'")) {
            ps.setLong(1, excluding == null ? -1L : excluding);
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.setString(4, f.corrects());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    BigDecimal remains = rs.getBigDecimal(1);
                    if (f.amount().negate().compareTo(remains) > 0) {
                        throw new HttpResponseException(422, "a correction may not exceed what remains of claim "
                                + f.corrects() + " (" + money(remains.max(BigDecimal.ZERO)) + ")");
                    }
                }
            }
        }
    }

    private static Fields fields(Context ctx, LocalDate today) {
        return fields(ctx.bodyAsClass(Map.class), today);
    }

    /** A claim form's fields {amount, date, note, corrects}, checked by the claim form's rules. */
    static Fields fields(Map<?, ?> body, LocalDate today) {
        BigDecimal amount = signedAmount(body.get("amount"));
        Object rawCorrects = body.get("corrects");
        String correctsText = rawCorrects == null ? "" : rawCorrects.toString().trim();
        String corrects = null;
        if (!correctsText.isEmpty()) {
            if (correctsText.length() > 220) {
                throw new BadRequestResponse("corrects must be a claim number");
            }
            corrects = correctsText;
        }
        Object rawDate = body.get("date");
        String dateText = rawDate == null ? "" : rawDate.toString().trim();
        LocalDate date;
        if (dateText.isEmpty()) {
            date = today;
        } else {
            try {
                date = LocalDate.parse(dateText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("date must be a date (yyyy-mm-dd)");
            }
        }
        Object rawNote = body.get("note");
        String note = rawNote == null ? "" : rawNote.toString().strip();
        if (note.length() > 2000) {
            throw new BadRequestResponse("note is too long");
        }
        return new Fields(amount, date, note, corrects, ref(body.get("ref")), tags(body.get("tags")));
    }

    /**
     * A claim's tags from comma separated text: each trimmed and lower-cased, blanks and repeats
     * dropped, sorted and joined with commas ("a,b"); null when there are none.
     */
    static String tags(Object raw) {
        String text = raw == null ? "" : raw.toString();
        java.util.TreeSet<String> tags = new java.util.TreeSet<>();
        for (String part : text.split(",")) {
            String tag = part.strip().toLowerCase(java.util.Locale.ROOT);
            if (tag.isEmpty()) {
                continue;
            }
            if (tag.length() > 220) {
                throw new BadRequestResponse("a tag is too long");
            }
            tags.add(tag);
        }
        if (tags.isEmpty()) {
            return null;
        }
        String joined = String.join(",", tags);
        if (joined.length() > 2000) {
            throw new BadRequestResponse("too many tags");
        }
        return joined;
    }

    /** Keep each of {@code tags} (normalised; null: none) on the sheet's list of every tag ever used. */
    static void remember(Connection c, String sheet, String tags) throws SQLException {
        if (tags == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("MERGE INTO sheet_tag (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
            for (String tag : tags.split(",")) {
                ps.setString(1, sheet);
                ps.setString(2, tag);
                ps.executeUpdate();
            }
        }
    }

    /** GET /api/sheets/{id}/tags — every tag ever used on the sheet's claims, sorted. */
    public static void tags(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<String> out = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement("SELECT tag FROM sheet_tag WHERE sheet_id = ? ORDER BY tag")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        ctx.json(out);
    }

    /** An external reference with its surrounding spaces removed; null when blank. */
    static String ref(Object raw) {
        String ref = raw == null ? "" : raw.toString().strip();
        if (ref.isEmpty()) {
            return null;
        }
        if (ref.length() > 220) {
            throw new BadRequestResponse("reference is too long");
        }
        return ref;
    }

    /**
     * Refuse (409) an external reference already used by a claim on the sheet (other than {@code except}),
     * comparing without regard to case. No reference is never refused.
     */
    static void refuseIfRefUsed(Connection c, String sheet, String ref, Long except) throws SQLException {
        if (ref == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND LOWER(ref) = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, ref);
            ps.setLong(3, except == null ? -1 : except);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("reference " + ref + " is already used on this sheet");
                }
            }
        }
    }

    /** A claim's amount: a number of 0.00 or more with up to two decimals; refused otherwise. */
    static BigDecimal amount(Object raw) {
        String amountText = raw == null ? "" : raw.toString().trim();
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("amount must be a number of 0.00 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        if (amount.precision() > 14) {
            throw new BadRequestResponse("amount is too large");
        }
        return amount;
    }

    /** A claim form's amount: a number (below zero for a correction) with up to two decimals; refused otherwise. */
    private static BigDecimal signedAmount(Object raw) {
        String amountText = raw == null ? "" : raw.toString().trim();
        if (!SIGNED_AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("amount must be a number with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        if (amount.precision() > 14) {
            throw new BadRequestResponse("amount is too large");
        }
        return amount;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
