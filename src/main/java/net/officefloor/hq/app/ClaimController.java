package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's claims: each has an amount (required, a number with up to two decimals), a date (blank takes the sheet's today), a note (may be empty) and a status. Listed newest
 * first. A claim starts as DRAFT; it can be opened (OPEN) and then settled (SETTLED); a DRAFT,
 * OPEN or PENDING claim can be voided (VOID), and a steward may void a SETTLED claim within 7 days of
 * its settling, when it keeps its frozen figure. A clerk's settling of a claim whose due is above the
 * clerk limit puts it in PENDING instead: a steward other than its opener approves it (SETTLED) or
 * rejects it with a reason (back to OPEN). A PENDING claim is handled like an OPEN one, and a
 * statement binds it like any counting claim: while bound it shows and totals the bound figure. Only OPEN, PENDING and SETTLED
 * claims count toward the totals, and the OPEN and PENDING claims of a retired person, not bound by
 * a statement, count toward none. Holds take nothing out of the totals (only out of pool cuts).
 * <p>
 * A claim with a negative amount is a correction: it names, by number, a SETTLED claim of the same
 * person that it corrects, and is refused otherwise. Its due is its amount times the rate, rounded
 * by the date of the claim it corrects, with no floor and no late charge.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("-?(\\d+(\\.\\d{1,2})?|\\.\\d{1,2})");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,9}|\\S.{0,99}-\\d{1,9}");

    /** The status changes: the action, the statuses it may start from, where it goes, its audit event. */
    private enum Transition {
        OPEN("open", List.of("DRAFT"), "OPEN", "CLAIM_OPENED", "Only a draft claim can be opened."),
        SETTLE("settle", List.of("OPEN"), "SETTLED", "CLAIM_SETTLED", "Only an open claim can be settled."),
        APPROVE("approve", List.of("PENDING"), "SETTLED", "CLAIM_APPROVED", "Only a pending claim can be approved."),
        REJECT("reject", List.of("PENDING"), "OPEN", "CLAIM_REJECTED", "Only a pending claim can be rejected."),
        REVIEW("review", List.of("REVIEW"), "OPEN", "CLAIM_REVIEWED", "Only a claim in review can be reviewed."),
        VOID("void", List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "REVIEW"), "VOID", "CLAIM_VOIDED", "Only a draft, open, pending, settled or in-review claim can be voided."),
        DELETE("delete", List.of("DRAFT"), "DELETED", "CLAIM_DELETED", "Only a draft claim can be deleted."),
        RESTORE("restore", List.of("DELETED"), "DRAFT", "CLAIM_RESTORED", "Only a deleted claim can be restored.");

        final String action;
        final List<String> from;
        final String to;
        final String event;
        final String refusal;

        Transition(String action, List<String> from, String to, String event, String refusal) {
            this.action = action;
            this.from = from;
            this.to = to;
            this.event = event;
            this.refusal = refusal;
        }

        static Transition of(String action) {
            for (Transition t : values()) {
                if (t.action.equals(action)) {
                    return t;
                }
            }
            throw new NotFoundResponse("No such claim action");
        }
    }

    private ClaimController() {
    }

    /** POST /api/sheets/{id}/people/{personId}/claims — adds a claim to the person. */
    public static void create(Context ctx) throws SQLException {
        add(ctx, ctx.bodyAsClass(ClaimRequest.class));
    }

    /**
     * Adds a claim to the person from the request, by every rule of the claim form: a DRAFT, its
     * blank date taking the sheet's entry default. Also used by {@link TemplateController}.
     */
    static void add(Context ctx, ClaimRequest body) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            Valid v = valid(c, sheet, body);
            String person;
            try (PreparedStatement check = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                check.setLong(1, personId);
                check.setString(2, sheet);
                try (ResultSet rs = check.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person");
                    }
                    person = rs.getString(1);
                }
            }
            // The claim's period is the one containing the due-by it would be fixed with.
            LocalDate dueBy = dueByFor(c, sheet, personId, v.date());
            PeriodController.refuseIfClosed(c, sheet, dueBy);
            PersonController.refuseIfRetired(c, sheet, personId, v.date());
            refuseIfBadCorrection(c, sheet, personId, v, null);
            refuseIfRefUsed(c, sheet, v.ref(), null);
            boolean lateEntry = PeriodController.softClosed(c, sheet, dueBy);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, late_entry, ref, ref_key, tags, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, v.amount());
                ps.setDate(4, Date.valueOf(v.date()));
                ps.setString(5, v.note());
                ps.setString(6, v.corrects());
                ps.setDate(7, Date.valueOf(dueBy));
                ps.setBoolean(8, lateEntry);
                ps.setString(9, v.ref());
                ps.setString(10, refKey(v.ref()));
                ps.setString(11, v.tags());
                ps.setInt(12, termsFor(c, sheet, personId, v.date()));
                ps.executeUpdate();
                recordTags(c, sheet, v.tags());
                long claimId;
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    claimId = keys.getLong(1);
                }
                logStatus(c, sheet, claimId, Audit.user(ctx));
                addedAudit(sheet, Audit.user(ctx), person, v);
                if (lateEntry) {
                    audit("LATE_ENTRY", sheet, Audit.user(ctx), person, v, null);
                }
                ctx.status(201).json(new Claim(claimId, personId,
                        v.amount().toPlainString(), v.date().toString(), v.note(), "DRAFT", null, null, null,
                        false, null, v.corrects(), dueBy.toString(), logOf(c, claimId), null, false, 0, null, null, lateEntry, null, v.ref(), tagList(v.tags()), null, List.of(), null, addedOf(c, claimId)));
            }
        }
    }

    private static final String EDIT_REFUSAL =
            "Only a draft claim can be edited; void an open claim and add a new one instead.";

    /**
     * POST /api/sheets/{id}/claims/{claimId} — replaces the claim's amount, date and note. Only a
     * DRAFT can be edited; editing any other claim is refused (409) and writes nothing.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ClaimRequest body = ctx.bodyAsClass(ClaimRequest.class);
        try (Connection c = Database.dataSource().getConnection()) {
            Valid v = valid(c, sheet, body);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT due_by, status, person_id, locked_by FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    if (!"DRAFT".equals(rs.getString(2))) {
                        throw new ConflictResponse(EDIT_REFUSAL);
                    }
                    refuseIfLockedByOther(rs.getString(4), Audit.user(ctx));
                    PeriodController.refuseIfClosed(c, sheet, rs.getDate(1).toLocalDate());
                    PersonController.refuseIfRetired(c, sheet, rs.getLong(3), v.date());
                    refuseIfBadCorrection(c, sheet, rs.getLong(3), v, claimId);
                    refuseIfRefUsed(c, sheet, v.ref(), claimId);
                }
            }
            // A claim with lines has the amount they add up to: typing another is refused.
            BigDecimal lined = linesTotal(c, claimId);
            if (lined != null && lined.compareTo(v.amount()) != 0) {
                throw new BadRequestResponse("The claim's amount is its lines added up (" + money(lined)
                        + "); add a line to change it.");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ref = ?, ref_key = ?, tags = ?, locked_by = NULL, edited_by = ?"
                            + " WHERE id = ? AND sheet_id = ? AND status = 'DRAFT' AND (locked_by IS NULL OR locked_by = ?)")) {
                ps.setBigDecimal(1, v.amount());
                ps.setDate(2, Date.valueOf(v.date()));
                ps.setString(3, v.note());
                ps.setString(4, v.corrects());
                ps.setString(5, v.ref());
                ps.setString(6, refKey(v.ref()));
                ps.setString(7, v.tags());
                ps.setString(8, Audit.user(ctx));
                ps.setLong(9, claimId);
                ps.setString(10, sheet);
                ps.setString(11, Audit.user(ctx));
                if (ps.executeUpdate() == 0) {
                    // Opened, voided or locked by someone else since the check above.
                    throw new ConflictResponse(EDIT_REFUSAL);
                }
                recordTags(c, sheet, v.tags());
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, p.name, c.status, c.number, c.due, c.opened_by, c.stated, c.stated_due, c.due_by, c.deferred_until, c.proofs, c.split_from, c.late_entry, c.reminded, c.proof_photos FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ?")) {
                ps.setLong(1, claimId);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    String number = rs.getString(4);
                    audit("CLAIM_EDITED", sheet, Audit.user(ctx), rs.getString(2), v, number);
                    ctx.json(new Claim(claimId, rs.getLong(1),
                            v.amount().toPlainString(), v.date().toString(), v.note(), rs.getString(3), number,
                            money(rs.getBigDecimal(5)), rs.getString(6), rs.getBoolean(7), money(rs.getBigDecimal(8)),
                            v.corrects(), rs.getDate(9).toLocalDate().toString(), logOf(c, claimId),
                            rs.getDate(10) == null ? null : rs.getDate(10).toLocalDate().toString(), false, rs.getInt(11),
                            rs.getString(12), null, rs.getBoolean(13),
                            rs.getDate(14) == null ? null : rs.getDate(14).toLocalDate().toString(), v.ref(), tagList(v.tags()), null, commentsOf(c, claimId), null, linesOf(c, claimId), addedOf(c, claimId), false, rs.getInt(15)));
                }
            }
        }
    }

    /** A claim edited on {@code sheet} for {@code person}: what {@link #audit} records as CLAIM_EDITED. */
    record Edited(String sheet, String person, Valid claim, String number) {
    }

    /**
     * Gives each of the claims that is still a DRAFT the amount, as the claim form would edit it
     * (keeping its date, note, correction, reference and tags): a draft the form would refuse
     * (locked by another user's editor, in a closed period, of a retired person, with lines adding
     * up to another amount, or otherwise invalid) is left as it is. Answers the edits made, in the
     * order of {@code claimIds}, for the caller to audit once they are committed.
     */
    static List<Edited> editDraftAmounts(Connection c, String user, List<Long> claimIds, BigDecimal amount)
            throws SQLException {
        List<Edited> out = new ArrayList<>();
        for (long claimId : claimIds) {
            String sheet;
            long personId;
            String person;
            String number;
            Valid v;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.sheet_id, c.status, c.person_id, c.locked_by, c.due_by, c.claim_date, c.note, c.corrects, c.ref, c.tags, c.number, p.name"
                            + " FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ?")) {
                ps.setLong(1, claimId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || !"DRAFT".equals(rs.getString(2))) {
                        continue;
                    }
                    sheet = rs.getString(1);
                    personId = rs.getLong(3);
                    number = rs.getString(11);
                    person = rs.getString(12);
                    try {
                        refuseIfLockedByOther(rs.getString(4), user);
                        v = valid(c, sheet, new ClaimRequest(money(amount), rs.getDate(6).toLocalDate().toString(),
                                rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10)));
                        PeriodController.refuseIfClosed(c, sheet, rs.getDate(5).toLocalDate());
                        PersonController.refuseIfRetired(c, sheet, personId, v.date());
                        refuseIfBadCorrection(c, sheet, personId, v, claimId);
                    } catch (io.javalin.http.HttpResponseException e) {
                        continue; // the claim form would refuse this edit
                    }
                }
            }
            BigDecimal lined = linesTotal(c, claimId);
            if (lined != null && lined.compareTo(v.amount()) != 0) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND status = 'DRAFT'"
                            + " AND (locked_by IS NULL OR locked_by = ?)")) {
                ps.setBigDecimal(1, v.amount());
                ps.setString(2, user);
                ps.setLong(3, claimId);
                ps.setString(4, user);
                if (ps.executeUpdate() == 0) {
                    continue;
                }
            }
            out.add(new Edited(sheet, person, v, number));
        }
        return out;
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/edit — opens the claim's editor for the user, locking
     * the claim for everyone else until the editor is saved or cancelled, or the sheet's today
     * changes. A claim that cannot be edited (not a DRAFT, or in a closed period) is refused (409)
     * and takes no lock; so is a claim another user's editor has locked. Opening it again while
     * holding its lock is allowed. Writes nothing to the audit file.
     */
    public static void lock(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT due_by, status, locked_by FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    if (!"DRAFT".equals(rs.getString(2))) {
                        throw new ConflictResponse(EDIT_REFUSAL);
                    }
                    refuseIfLockedByOther(rs.getString(3), user);
                    PeriodController.refuseIfClosed(c, sheet, rs.getDate(1).toLocalDate());
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'"
                            + " AND (locked_by IS NULL OR locked_by = ?)")) {
                ps.setString(1, user);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, user);
                if (ps.executeUpdate() == 0) {
                    // Opened, voided or locked by someone else since the check above.
                    throw new ConflictResponse("The claim is being edited by someone else, or can no longer be edited.");
                }
            }
            ctx.json(claimById(c, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/cancel — closes the user's editor of the claim without
     * saving, giving up its lock. A claim locked by someone else, or by no one, is left as it is.
     */
    public static void unlock(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.setString(3, Audit.user(ctx));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                }
            }
            ctx.json(claimById(c, claimId));
        }
    }

    /** Refuses (409) a change to a claim whose editor another user has open. */
    static void refuseIfLockedByOther(String lockedBy, String user) {
        if (lockedBy != null && !lockedBy.equals(user)) {
            throw new ConflictResponse("The claim is being edited by " + lockedBy + ".");
        }
    }

    /** Gives up every claim lock on the sheet: its today has changed. */
    static void releaseLocks(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND locked_by IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/{action} — open, settle, void, delete or restore the claim.
     * A DRAFT claim can be deleted (DELETED: it counts nowhere and can only be restored); on the
     * sheet's today it was deleted it can be restored to DRAFT, on a later day that is refused. A change its
     * current status does not allow is refused (409) and writes nothing. Settling or approving gives
     * an unnumbered claim the next number in its sequence (an OPEN, PENDING or REVIEW claim has none);
     * a voided claim keeps its number (it is never given out again).
     */
    public static void changeStatus(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Transition t = Transition.of(ctx.pathParam("action"));
        String reason = null;
        if (t == Transition.VOID) {
            ActionRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ActionRequest.class);
            reason = body == null || body.reason() == null ? "" : body.reason().trim();
        } else if (t == Transition.REJECT) {
            ActionRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ActionRequest.class);
            reason = body == null || body.reason() == null ? "" : body.reason().trim();
            if (reason.isEmpty()) {
                throw new BadRequestResponse("Enter a reason for the rejection.");
            }
        }
        AsOfFigure asOf = null;
        if (t == Transition.SETTLE) {
            ActionRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ActionRequest.class);
            String raw = body == null || body.on() == null ? "" : body.on().trim();
            if (!raw.isEmpty()) {
                LocalDate on;
                try {
                    on = LocalDate.parse(raw);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("Enter the settle date as YYYY-MM-DD.");
                }
                asOf = settleFigureAsOf(sheet, claimId, on);
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Claim claim = changeStatus(c, sheet, claimId, t, Audit.user(ctx), reason, false, asOf);
                c.commit();
                ctx.json(claim);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/open — body {@code {"claimIds": [...]}}: opens each selected
     * claim that can be opened, in list order (people in the order they were added, each person's
     * claims newest first), numbering them in that order; each that cannot be opened (or is not on
     * the sheet) is left as it is. Each opening is its own change, followed by the figures it
     * moved. Answers how many were opened and how many refused.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        int[] counts = bulk(ctx, Transition.OPEN);
        ctx.json(Map.of("opened", counts[0], "refused", counts[1]));
    }

    /**
     * POST /api/sheets/{id}/claims/settle — body {@code {"claimIds": [...]}}: settles each selected
     * claim, in list order, by exactly the rules of settling one claim, by the signed-in user (one
     * that goes to PENDING counts as settled); each that cannot be settled (or is not on the sheet)
     * is left as it is. Each settling is its own change, followed by the figures it moved. Answers
     * how many were settled and how many refused.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        int[] counts = bulk(ctx, Transition.SETTLE);
        ctx.json(Map.of("settled", counts[0], "refused", counts[1]));
    }

    /**
     * POST /api/sheets/{id}/claims/void — body {@code {"claimIds": [...], "reason": "..."}}: voids
     * each selected claim, in list order, by exactly the rules of voiding one claim (with the reason
     * given, needed while the sheet has void reasons); each that cannot be voided (or is not on the
     * sheet) is left as it is. Each voiding is its own change, followed by the figures it moved.
     * Answers how many were voided and how many refused.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        BulkRequest body = ctx.bodyAsClass(BulkRequest.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        int[] counts = bulk(ctx, Transition.VOID, body, reason);
        ctx.json(Map.of("voided", counts[0], "refused", counts[1]));
    }

    private static int[] bulk(Context ctx, Transition t) throws SQLException {
        return bulk(ctx, t, ctx.bodyAsClass(BulkRequest.class), null);
    }

    /** Applies the transition to each selected claim in list order: {done, refused}. */
    private static int[] bulk(Context ctx, Transition t, BulkRequest body, String reason) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        java.util.Set<Long> selected = new java.util.HashSet<>(
                body == null || body.claimIds() == null ? List.of() : body.claimIds());
        int opened = 0;
        int refused = 0;
        Integer batch = null; // a bulk settle's batch number, taken by its first claim settled
        if (Viewer.is(ctx) || Archive.is(ctx)) {
            return new int[] {0, selected.size()}; // a viewer's, or an archived sheet's, bulk action does nothing
        }
        // Its own lock and snapshots (not Rollup.tracked), so each opening's figures follow it.
        synchronized (Rollup.lock(sheet)) {
            List<Long> ordered = new ArrayList<>();
            try (Connection c = Database.dataSource().getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "SELECT c.id FROM claim c JOIN person p ON p.id = c.person_id"
                                 + " WHERE c.sheet_id = ? ORDER BY COALESCE(p.list_pos, p.id), c.listed DESC")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (selected.remove(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            refused += selected.size(); // not claims of this sheet
            // A bulk settle is all-or-nothing: tried first as a whole, rolled back and unaudited;
            // if any claim (or a selected id not on the sheet) would be refused, none is settled.
            if (t == Transition.SETTLE) {
                int total = ordered.size() + refused;
                if (refused > 0 || !trySettleAll(sheet, ordered, user)) {
                    return new int[] {0, total};
                }
            }
            BigDecimal settledTotal = BigDecimal.ZERO.setScale(2);
            for (long claimId : ordered) {
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                try (Connection c = Database.dataSource().getConnection()) {
                    c.setAutoCommit(false);
                    try {
                        changeStatus(c, sheet, claimId, t, user, reason);
                        if (t == Transition.SETTLE) {
                            if (batch == null) {
                                batch = nextBatch(c, sheet);
                            }
                            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET batch = ? WHERE id = ?")) {
                                ps.setInt(1, batch);
                                ps.setLong(2, claimId);
                                ps.executeUpdate();
                            }
                            try (PreparedStatement ps = c.prepareStatement("SELECT status, due FROM claim WHERE id = ?")) {
                                ps.setLong(1, claimId);
                                try (ResultSet rs = ps.executeQuery()) {
                                    if (rs.next() && "SETTLED".equals(rs.getString(1)) && rs.getBigDecimal(2) != null) {
                                        settledTotal = settledTotal.add(rs.getBigDecimal(2));
                                    }
                                }
                            }
                        }
                        c.commit();
                        opened++;
                    } catch (io.javalin.http.HttpResponseException e) {
                        c.rollback();
                        refused++;
                        continue;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
                Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
            }
            if (t == Transition.SETTLE && batch != null) {
                Audit.change("BATCH_SETTLED", sheet, user, "batch=" + batch, "count=" + opened,
                        "total=" + money(settledTotal));
            }
        }
        return new int[] {opened, refused};
    }

    /**
     * Tries settling every claim, in order, in one transaction that is then rolled back, writing no
     * audit records: true when none would be refused (going to PENDING is not a refusal).
     */
    private static boolean trySettleAll(String sheet, List<Long> ordered, String user) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                return Audit.muted(() -> {
                    for (long claimId : ordered) {
                        changeStatus(c, sheet, claimId, Transition.SETTLE, user, null);
                    }
                    return true;
                });
            } catch (io.javalin.http.HttpResponseException e) {
                return false;
            } catch (SQLException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

    /** The sheet's next settle batch number: one past its last, or 1 with none. */
    private static int nextBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(MAX(batch), 0) + 1 FROM claim WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** {@code reason}: the void reason a bulk void gives (absent for the other bulk actions). */
    public record BulkRequest(List<Long> claimIds, String reason) {
    }

    /**
     * The body of a claim action: {@code reason} is the reason a rejection gives, or the void reason
     * chosen; {@code on} is the date a settle is made as of (blank: the sheet's today, as it is now).
     */
    public record ActionRequest(String reason, String on) {
    }

    /** Refuses when the sheet has a maximum of open claims and the person already has that many OPEN or PENDING. */
    private static void refuseIfAtMaxOpen(Connection c, String sheet, long personId) throws SQLException {
        Integer max = SettingsController.maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ? AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) >= max) {
                    throw new ConflictResponse("The person already has " + max + " open or pending claim"
                            + (max == 1 ? "" : "s") + ", the sheet's maximum.");
                }
            }
        }
    }

    /** Opens the DRAFT claim by every rule of its open button, as the user; refusals are thrown. */
    static Claim open(Connection c, String sheet, long claimId, String user) throws SQLException {
        return changeStatus(c, sheet, claimId, Transition.OPEN, user, null);
    }

    private static Claim changeStatus(Connection c, String sheet, long claimId, Transition t, String user,
            String reason) throws SQLException {
        return changeStatus(c, sheet, claimId, t, user, reason, false);
    }

    /**
     * {@code judgedElsewhere}: the four-eyes rules and the proof rule have been judged on another
     * claim (a part-settle's original), so they are not judged on this one.
     */
    private static Claim changeStatus(Connection c, String sheet, long claimId, Transition t, String user,
            String reason, boolean judgedElsewhere) throws SQLException {
        return changeStatus(c, sheet, claimId, t, user, reason, judgedElsewhere, null);
    }

    /** A settle as of a date: the date, and the claim's due as it stood at the end of it (null: n/a). */
    private record AsOfFigure(LocalDate on, BigDecimal due) {
    }

    /**
     * The figure a settle as of {@code on} freezes: the claim's due as the as-of view works it out at
     * the end of that day, with that date as the sheet's today. A date after the sheet's today, or a
     * claim not on the sheet then, is refused (409) before anything is written.
     */
    private static AsOfFigure settleFigureAsOf(String sheet, long claimId, LocalDate on) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            if (on.isAfter(today)) {
                throw new ConflictResponse("A claim cannot be settled as of a date after the sheet's today.");
            }
        }
        Object[] figure = AsOf.at(sheet, on, c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT status, claim_date, due_by, amount FROM claim WHERE id = ? AND sheet_id = ?"
                            + " AND status <> 'DELETED'")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    String status = rs.getString(1);
                    LocalDate claimDate = rs.getDate(2).toLocalDate();
                    LocalDate dueBy = rs.getDate(3).toLocalDate();
                    boolean correction = rs.getBigDecimal(4).signum() < 0;
                    return new Object[] { shown(c, sheet, claimId, correction, status, claimDate, dueBy) };
                }
            }
        });
        if (figure == null) {
            throw new ConflictResponse("The claim was not on the sheet on " + on + ".");
        }
        return new AsOfFigure(on, (BigDecimal) figure[0]);
    }

    /** {@code asOf}: a settle made as of a date, freezing the figure the claim had then (null: as of now). */
    private static Claim changeStatus(Connection c, String sheet, long claimId, Transition t, String user,
            String reason, boolean judgedElsewhere, AsOfFigure asOf) throws SQLException {
        // The claim's row is locked until commit, so two users changing the same claim at once
        // cannot both succeed.
        String status;
        String number;
        String openedBy;
        String editedBy;
        LocalDate claimDate;
        LocalDate dueBy;
        boolean correction;
        boolean deferred;
        int proofs;
        int proofPhotos;
        BigDecimal frozen;
        String note;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, number, opened_by, claim_date, amount, due_by, deferred_until, proofs, due, note, edited_by, proof_photos, stated FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                status = rs.getString(1);
                number = rs.getString(2);
                openedBy = rs.getString(3);
                claimDate = rs.getDate(4).toLocalDate();
                correction = rs.getBigDecimal(5).signum() < 0;
                dueBy = rs.getDate(6).toLocalDate();
                // A deferral takes effect only once no statement binds the claim.
                deferred = rs.getDate(7) != null && !rs.getBoolean(13)
                        && rs.getDate(7).toLocalDate().isAfter(SheetController.today(c, sheet));
                proofs = rs.getInt(8);
                frozen = rs.getBigDecimal(9);
                note = rs.getString(10);
                editedBy = rs.getString(11);
                proofPhotos = rs.getInt(12);
                PeriodController.refuseIfClosed(c, sheet, dueBy);
            }
        }
        // The permission matrix decides which roles may open, settle or void.
        if ((t == Transition.OPEN || t == Transition.SETTLE || t == Transition.VOID)
                && !SettingsController.allowed(c, sheet, user, t.action)) {
            throw new ConflictResponse("Your role may not " + t.action + " a claim on this sheet.");
        }
        if (!t.from.contains(status)) {
            throw new ConflictResponse(t.refusal);
        }
        // While its person's flag is in force, only a steward opens a claim.
        if (t == Transition.OPEN && PersonController.flagInForce(c, sheet, personIdOf(c, claimId)) != null
                && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ConflictResponse("This person is flagged: only a steward can open their claims.");
        }
        // Reviewing a claim in review (making it OPEN) is a steward's.
        if (t == Transition.REVIEW
                && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ConflictResponse("Only a steward can review a claim.");
        }
        // A SETTLED claim is voided only by a steward, within 7 days of its settling (the status
        // log's last SETTLED date) by the sheet's today; it keeps its frozen figure, which leaves every total.
        boolean voidsSettled = t == Transition.VOID && "SETTLED".equals(status);
        if (voidsSettled) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ConflictResponse("Only a steward can void a settled claim.");
            }
            LocalDate settledOn = lastSettled(c, claimId);
            LocalDate today = SheetController.today(c, sheet);
            if (settledOn == null || today == null || today.isBefore(settledOn)
                    || today.isAfter(settledOn.plusDays(7))) {
                throw new ConflictResponse("A settled claim can be voided only within 7 days of its settling.");
            }
        }
        // While the sheet has void reasons, a void needs one of them; with none, no reason is kept.
        String voidReason = null;
        if (t == Transition.VOID) {
            List<String> reasons = VoidReasonController.list(c, sheet);
            if (!reasons.isEmpty()) {
                if (reason == null || reason.isEmpty()) {
                    throw new ConflictResponse("Choose a reason for voiding the claim.");
                }
                if (!reasons.contains(reason)) {
                    throw new ConflictResponse(reason + " is not on the sheet's list of void reasons.");
                }
                voidReason = reason;
            }
        }
        // A deleted claim is restored only on the sheet's today it was deleted (its log's last DELETED line).
        if (t == Transition.RESTORE) {
            LocalDate deletedOn = lastLogged(c, claimId, "DELETED");
            LocalDate today = SheetController.today(c, sheet);
            if (deletedOn == null || today == null || !today.equals(deletedOn)) {
                throw new ConflictResponse("A deleted claim can be restored only on the day it was deleted.");
            }
        }
        if (t == Transition.SETTLE && "OPEN".equals(status) && deferred) {
            throw new ConflictResponse("A deferred claim cannot be settled until the sheet's today reaches its date.");
        }
        if (t == Transition.SETTLE && !judgedElsewhere) {
            refuseSettleByOwnEyes(openedBy, editedBy, user);
        }
        // Approving and rejecting are a steward's, or the person's approver's; the opener cannot
        // approve their own claim.
        if ((t == Transition.APPROVE || t == Transition.REJECT)
                && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))
                && !user.equals(PersonController.approverOf(c, sheet, personIdOf(c, claimId)))) {
            throw new ConflictResponse("Only a steward can " + t.action + " a pending claim.");
        }
        if (t == Transition.APPROVE && user.equals(openedBy)) {
            throw new ConflictResponse("The user who opened a claim cannot approve it.");
        }
        if (t == Transition.APPROVE && user.equals(editedBy)) {
            throw new ConflictResponse("The user who last edited a claim cannot approve it.");
        }
        // A claim whose live due is above the note threshold in force on its date cannot be
        // opened while its note is empty.
        if (t == Transition.OPEN && (note == null || note.trim().isEmpty())) {
            BigDecimal noteThreshold = SettingsController.noteThresholdOn(c, sheet, claimDate);
            if (noteThreshold != null) {
                BigDecimal live = shown(c, sheet, claimId, correction, status, claimDate, dueBy);
                if (live != null && live.compareTo(noteThreshold) > 0) {
                    throw new ConflictResponse("A claim due above the note threshold (" + money(noteThreshold)
                            + ") needs a note before it can be opened.");
                }
            }
        }
        // A period with a cap takes no more of a person's OPEN or PENDING claims than it allows.
        if (t == Transition.OPEN || t == Transition.REVIEW) {
            PeriodController.refuseIfCapped(c, sheet, personIdOf(c, claimId), dueBy);
        }
        // The sheet's maximum open claims: a person already at it cannot have another opened.
        if (t == Transition.OPEN) {
            refuseIfAtMaxOpen(c, sheet, personIdOf(c, claimId));
        }
        // A claim whose live due is above the review threshold in force on its date goes to
        // REVIEW when opened, with no number yet; a steward's review makes it OPEN.
        boolean toReview = false;
        if (t == Transition.OPEN) {
            BigDecimal reviewThreshold = SettingsController.reviewThresholdOn(c, sheet, claimDate);
            if (reviewThreshold != null) {
                BigDecimal live = shown(c, sheet, claimId, correction, status, claimDate, dueBy);
                toReview = live != null && live.compareTo(reviewThreshold) > 0;
            }
        }
        // A claim is numbered when it is settled or approved, not when it is opened.
        if (t == Transition.OPEN) {
            openedBy = user;
        }
        // Settling fixes the claim's due at the figure it has then: the due a statement bound it
        // to (its late charge and floor included), else the rate its person's grade has for the
        // claim's date (none when no rate applies) raised to the floor, with the late charge it has
        // then on that floored figure, frozen in with it.
        // Approving fixes it the same way, at the (live) figure it has at that moment.
        BigDecimal due = null;
        if (t == Transition.SETTLE || t == Transition.APPROVE) {
            // A correction has no late charge; a bound claim's due is the one its statement bound.
            due = t == Transition.SETTLE && asOf != null ? asOf.due()
                    : shown(c, sheet, claimId, correction, status, claimDate, dueBy);
            // A claim due above the proof threshold in force on its date needs a proof first;
            // checked before the clerk limit, so such a claim never goes to PENDING.
            if (!judgedElsewhere) {
                refuseIfUnproved(c, sheet, claimId, claimDate, due, proofs, proofPhotos,
                        t == Transition.SETTLE ? "settled." : "approved.");
            }
        }
        // A clerk settles only a claim whose due is at or below the clerk limit in force on the claim's
        // own date (its person's grade's limit when set, else the sheet's; a due of
        // n/a is within any limit); one above it goes to PENDING, for a steward to approve. A
        // steward settles any.
        String to = toReview ? "REVIEW" : t.to;
        String event = toReview ? "CLAIM_REVIEW" : t.event;
        if (t == Transition.SETTLE && due != null) {
            BigDecimal limit = SettingsController.clerkLimitOn(c, sheet,
                    PersonController.gradeOn(c, personIdOf(c, claimId), SheetController.today(c, sheet)), claimDate);
            if (limit != null && due.compareTo(limit) > 0
                    && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                to = "PENDING";
                event = "CLAIM_PENDING";
                due = null;
            }
        }
        if (voidsSettled) {
            due = frozen;
        }
        boolean settles = "SETTLED".equals(to);
        // Settling (or approving) gives an unnumbered claim the next number in its sequence;
        // a claim already numbered keeps its number.
        if (settles && number == null) {
            number = nextNumber(c, sheet, dueBy);
        }
        String audited = number;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET status = ?, number = ?, due = ?, opened_by = ?,"
                        + " void_reason = CASE WHEN ? THEN ? ELSE void_reason END WHERE id = ?")) {
            ps.setString(1, to);
            ps.setString(2, number);
            ps.setBigDecimal(3, due);
            ps.setString(4, openedBy);
            ps.setBoolean(5, t == Transition.VOID);
            ps.setString(6, voidReason);
            ps.setLong(7, claimId);
            ps.executeUpdate();
        }
        logStatus(c, sheet, claimId, user);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, p.name, c.amount, c.claim_date, c.note, c.status, c.number, c.due, c.opened_by,"
                        + " c.stated, c.stated_due, c.corrects, c.due_by FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                Valid v = new Valid(rs.getBigDecimal(3).setScale(2), rs.getDate(4).toLocalDate(), rs.getString(5),
                        rs.getString(12));
                if (settles) {
                    String shown = due == null ? "n/a" : money(due);
                    if (asOf != null && t == Transition.SETTLE) {
                        audit(event, sheet, user, rs.getString(2), v, audited, "due=" + shown, "on=" + asOf.on());
                    } else {
                        audit(event, sheet, user, rs.getString(2), v, audited, "due=" + shown);
                    }
                    PersonController.notifyWatchers(c, sheet, user, rs.getLong(1), rs.getString(2), audited);
                } else if (voidsSettled) {
                    List<String> extra = new ArrayList<>(List.of("reversed=" + (frozen == null ? "n/a" : money(frozen))));
                    if (voidReason != null) {
                        extra.add("reason=" + voidReason);
                    }
                    audit(event, sheet, user, rs.getString(2), v, audited, extra.toArray(String[]::new));
                } else if (t == Transition.VOID && voidReason != null) {
                    audit(event, sheet, user, rs.getString(2), v, audited, "reason=" + voidReason);
                } else if (t == Transition.REVIEW) {
                    audit(event, sheet, user, rs.getString(2), v, null);
                    audit("CLAIM_OPENED", sheet, user, rs.getString(2), v, number);
                } else if (t == Transition.REJECT) {
                    audit(event, sheet, user, rs.getString(2), v, audited, "reason=" + reason);
                } else {
                    audit(event, sheet, user, rs.getString(2), v, audited);
                }
                return claimById(c, claimId);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/resettle — a steward re-settles a SETTLED claim: its due
     * is fixed again at the figure it would have today as an OPEN claim bound by no statement (today's
     * rates, grades, floor and late charge; a correction has no late charge). Its status log gains a
     * SETTLED line. Anyone but a steward, a claim of any other status, or a claim in a closed period,
     * is refused (409) and writes nothing.
     */
    public static void resettle(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String status;
                String number;
                LocalDate claimDate;
                LocalDate dueBy;
                BigDecimal old;
                boolean correction;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status, number, claim_date, due_by, due, amount FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        status = rs.getString(1);
                        number = rs.getString(2);
                        claimDate = rs.getDate(3).toLocalDate();
                        dueBy = rs.getDate(4).toLocalDate();
                        old = rs.getBigDecimal(5);
                        correction = rs.getBigDecimal(6).signum() < 0;
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward can re-settle a claim.");
                }
                if (!"SETTLED".equals(status)) {
                    throw new ConflictResponse("Only a settled claim can be re-settled.");
                }
                PeriodController.refuseIfClosed(c, sheet, dueBy);
                // The old figure: the due its last settling fixed, else (no rate then) its live one now.
                if (old == null) {
                    old = currentDue(c, sheet, claimId);
                }
                BigDecimal live = currentDue(c, sheet, claimId);
                BigDecimal due = correction ? live : withLate(c, live, late(c, sheet), claimId, "OPEN", claimDate, dueBy);
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, due);
                    ps.setLong(2, claimId);
                    ps.executeUpdate();
                }
                logStatus(c, sheet, claimId, user);
                Claim out;
                String person;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ?")) {
                    ps.setLong(1, claimId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        out = claimOf(rs, logOf(c, claimId), commentsOf(c, claimId), linesOf(c, claimId));
                    }
                }
                person = nameOf(c, sheet, out.personId());
                c.commit();
                audit("CLAIM_RESETTLED", sheet, user, person,
                        new Valid(new BigDecimal(out.amount()), claimDate, out.note(), out.corrects()), number,
                        "old=" + (old == null ? "n/a" : money(old)), "new=" + (due == null ? "n/a" : money(due)));
                PersonController.notifyWatchers(c, sheet, user, out.personId(), person, number);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/proof — raises the claim's proofs count by one. A SETTLED
     * or VOID claim, or a claim in a closed period, is refused (409) and writes nothing.
     */
    public static void addProof(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        ProofRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ProofRequest.class);
        String kind = body == null || body.kind() == null ? "" : body.kind().trim();
        if (!kind.isEmpty() && !SettingsController.PROOF_KINDS.contains(kind)) {
            throw new BadRequestResponse("Choose the proof's kind: receipt or photo.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String status;
                String number;
                LocalDate claimDate;
                LocalDate dueBy;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status, number, claim_date, due_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        status = rs.getString(1);
                        number = rs.getString(2);
                        claimDate = rs.getDate(3).toLocalDate();
                        dueBy = rs.getDate(4).toLocalDate();
                    }
                }
                if ("SETTLED".equals(status) || "VOID".equals(status) || "DELETED".equals(status)) {
                    throw new ConflictResponse("A settled, voided or deleted claim cannot take a proof.");
                }
                PeriodController.refuseIfClosed(c, sheet, dueBy);
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET proofs = proofs + 1, proof_photos = proof_photos + ? WHERE id = ?")) {
                    ps.setInt(1, "photo".equals(kind) ? 1 : 0);
                    ps.setLong(2, claimId);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, out.personId());
                c.commit();
                // The kind goes at the end of the line, and only when one was chosen.
                String[] extra = kind.isEmpty() ? new String[] { "proofs=" + out.proofs() }
                        : new String[] { "proofs=" + out.proofs(), "kind=" + kind };
                audit("CLAIM_PROOF_ADDED", sheet, user, person,
                        new Valid(new BigDecimal(out.amount()), claimDate, out.note(), out.corrects()), number, extra);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/remind — writes a reminder for an OPEN or PENDING claim
     * and records the sheet's today as its reminded date. A claim in any other status, or one already
     * reminded on the sheet's today, is refused (409) and writes nothing.
     */
    public static void remind(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String status;
                String number;
                LocalDate claimDate;
                LocalDate reminded;
                boolean escalated;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status, number, claim_date, reminded, escalated FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        status = rs.getString(1);
                        number = rs.getString(2);
                        claimDate = rs.getDate(3).toLocalDate();
                        reminded = rs.getDate(4) == null ? null : rs.getDate(4).toLocalDate();
                        escalated = rs.getBoolean(5);
                    }
                }
                if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
                    throw new ConflictResponse("Only an open or pending claim can be reminded.");
                }
                LocalDate today = SheetController.today(c, sheet);
                if (today.equals(reminded)) {
                    throw new ConflictResponse("The claim has already been reminded today.");
                }
                // Escalates once per claim ever: the previous reminder at least the gap before today.
                Integer gap = SettingsController.escalateAfter(c, sheet);
                boolean escalate = !escalated && gap != null && reminded != null
                        && !reminded.plusDays(gap).isAfter(today);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET reminded = ?, escalated = escalated OR ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setBoolean(2, escalate);
                    ps.setLong(3, claimId);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, out.personId());
                c.commit();
                Valid valid = new Valid(new BigDecimal(out.amount()), claimDate, out.note(), out.corrects());
                audit("REMIND", sheet, user, person, valid, number);
                if (escalate) {
                    audit("ESCALATE", sheet, user, person, valid, number);
                }
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/waive — a steward waives an OPEN or PENDING claim's late
     * charge: from then on it bears none, whatever its overdue state. Anyone else is refused (403); a
     * claim in any other status, or one already waived, is refused (409). A refusal writes nothing.
     */
    public static void waive(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String status;
                String number;
                LocalDate claimDate;
                boolean waived;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status, number, claim_date, waived FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        status = rs.getString(1);
                        number = rs.getString(2);
                        claimDate = rs.getDate(3).toLocalDate();
                        waived = rs.getBoolean(4);
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can waive a claim's late charge.");
                }
                if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
                    throw new ConflictResponse("Only an open or pending claim's late charge can be waived.");
                }
                if (waived) {
                    throw new ConflictResponse("The claim's late charge is already waived.");
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET waived = TRUE WHERE id = ?")) {
                    ps.setLong(1, claimId);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, out.personId());
                c.commit();
                audit("CLAIM_WAIVED", sheet, user, person,
                        new Valid(new BigDecimal(out.amount()), claimDate, out.note(), out.corrects()), number);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The body of a review assignment: the user the claim is assigned to. */
    public record ReviewAssignRequest(String user) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/review-assign — body {@code {"user": name}}: a steward
     * assigns a REVIEW claim to a user. A blank user is refused (400); anyone but a steward is
     * refused (403); a claim in any other status is refused (409). A refusal writes nothing.
     */
    public static void assignReview(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        ReviewAssignRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReviewAssignRequest.class);
        String assignee = body == null || body.user() == null ? "" : body.user().trim();
        if (assignee.isEmpty()) {
            throw new BadRequestResponse("Enter the user to assign the review to.");
        }
        if (assignee.length() > 200) {
            throw new BadRequestResponse("A user's name is at most 200 characters.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String status;
                String number;
                LocalDate claimDate;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status, number, claim_date FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        status = rs.getString(1);
                        number = rs.getString(2);
                        claimDate = rs.getDate(3).toLocalDate();
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can assign a review.");
                }
                if (!"REVIEW".equals(status)) {
                    throw new ConflictResponse("Only a claim in review can be assigned.");
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET review_assignee = ? WHERE id = ?")) {
                    ps.setString(1, assignee);
                    ps.setLong(2, claimId);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, out.personId());
                c.commit();
                audit("REVIEW_ASSIGNED", sheet, user, person,
                        new Valid(new BigDecimal(out.amount()), claimDate, out.note(), out.corrects()), number,
                        "user=" + assignee);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private static final Pattern QTY = Pattern.compile("\\d{1,9}");
    private static final Pattern UNIT = Pattern.compile("\\d{1,15}(\\.\\d{1,2})?|\\.\\d{1,2}");

    /** The body of a claim line: its label, quantity and unit amount. */
    public record LineRequest(String label, String qty, String unit) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lines — body {@code {"label", "qty", "unit"}}: adds a line
     * to a DRAFT claim; the claim's amount becomes its lines' quantities times unit amounts added up.
     * Adding a line counts as editing the claim. An empty label, a quantity that is not a whole number
     * of at least 1, or a unit amount that is not a number with up to two decimals, is refused (400);
     * a claim that is not a DRAFT, in a closed period, or locked by another user's editor, is refused
     * (409). A refusal writes nothing.
     */
    public static void addLine(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        LineRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(LineRequest.class);
        String label = body == null || body.label() == null ? "" : body.label().trim();
        String rawQty = body == null || body.qty() == null ? "" : body.qty().trim();
        String rawUnit = body == null || body.unit() == null ? "" : body.unit().trim();
        if (label.isEmpty()) {
            throw new BadRequestResponse("Enter a label for the line.");
        }
        if (label.length() > 200) {
            throw new BadRequestResponse("A line's label is at most 200 characters.");
        }
        if (!QTY.matcher(rawQty).matches() || Integer.parseInt(rawQty) < 1) {
            throw new BadRequestResponse("Enter the quantity as a whole number of at least 1.");
        }
        if (!UNIT.matcher(rawUnit).matches()) {
            throw new BadRequestResponse("Enter the unit amount with up to two decimals.");
        }
        int qty = Integer.parseInt(rawQty);
        BigDecimal unit = new BigDecimal(rawUnit).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String number;
                LocalDate claimDate;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status, number, claim_date, due_by, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        if (!"DRAFT".equals(rs.getString(1))) {
                            throw new ConflictResponse("Only a draft claim can take a line.");
                        }
                        number = rs.getString(2);
                        claimDate = rs.getDate(3).toLocalDate();
                        refuseIfLockedByOther(rs.getString(5), user);
                        PeriodController.refuseIfClosed(c, sheet, rs.getDate(4).toLocalDate());
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setString(3, label);
                    ps.setInt(4, qty);
                    ps.setBigDecimal(5, unit);
                    ps.executeUpdate();
                }
                BigDecimal amount = linesTotal(c, claimId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, amount);
                    ps.setString(2, user);
                    ps.setLong(3, claimId);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, out.personId());
                c.commit();
                audit("CLAIM_LINE_ADDED", sheet, user, person,
                        new Valid(amount, claimDate, out.note(), out.corrects()), number,
                        "label=" + label, "qty=" + qty, "unit=" + money(unit));
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The body of a comment: its text. */
    public record CommentRequest(String text) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/comments — body {@code {"text": "..."}}: adds a comment to
     * the claim, kept with the user who wrote it and the sheet's today. An empty (or blank) text is
     * refused (400) and writes nothing. A comment moves no figure.
     */
    public static void addComment(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        CommentRequest body = ctx.bodyAsClass(CommentRequest.class);
        String text = body == null || body.text() == null ? "" : body.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("Enter a comment.");
        }
        if (text.length() > 2000) {
            throw new BadRequestResponse("A comment is at most 2000 characters.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String number;
                LocalDate claimDate;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT number, claim_date FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        number = rs.getString(1);
                        claimDate = rs.getDate(2).toLocalDate();
                    }
                }
                LocalDate today = SheetController.today(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setString(3, user);
                    ps.setDate(4, Date.valueOf(today));
                    ps.setString(5, text);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, out.personId());
                c.commit();
                audit("COMMENT_ADDED", sheet, user, person,
                        new Valid(new BigDecimal(out.amount()), claimDate, out.note(), out.corrects()), number,
                        "text=" + text);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/hold — toggles whether an OPEN or PENDING claim is held,
     * auditing CLAIM_HELD or CLAIM_RELEASED. A held claim leaves the live totals exactly as a held
     * person's claims do (a figure bound by a statement stays in). Any other status is refused (409)
     * and writes nothing.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String status;
                String number;
                LocalDate claimDate;
                boolean held;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status, number, claim_date, held FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        status = rs.getString(1);
                        number = rs.getString(2);
                        claimDate = rs.getDate(3).toLocalDate();
                        held = rs.getBoolean(4);
                    }
                }
                if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
                    throw new ConflictResponse("Only an open or pending claim can be held or released.");
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET held = ? WHERE id = ?")) {
                    ps.setBoolean(1, !held);
                    ps.setLong(2, claimId);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, out.personId());
                c.commit();
                audit(held ? "CLAIM_RELEASED" : "CLAIM_HELD", sheet, user, person,
                        new Valid(new BigDecimal(out.amount()), claimDate, out.note(), out.corrects()), number);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The body of a deferral: the date the claim is deferred until (YYYY-MM-DD). */
    public record DeferRequest(String until) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/defer — body {@code {"until": "YYYY-MM-DD"}}: defers an
     * OPEN claim until a date after the sheet's today. Until the sheet's today reaches that date the
     * claim counts in no total, is not overdue, cannot be settled and no statement binds it; from that
     * day on it is an OPEN claim like any other. A claim that is not OPEN, a date not after today, or a
     * claim in a closed period, is refused (409) and writes nothing.
     */
    public static void defer(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        DeferRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(DeferRequest.class);
        String raw = body == null || body.until() == null ? "" : body.until().trim();
        if (raw.isEmpty()) {
            throw new BadRequestResponse("Enter the date to defer the claim until.");
        }
        LocalDate until;
        try {
            until = LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the date to defer until as YYYY-MM-DD.");
        }
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String status;
                String number;
                LocalDate claimDate;
                LocalDate dueBy;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status, number, claim_date, due_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        status = rs.getString(1);
                        number = rs.getString(2);
                        claimDate = rs.getDate(3).toLocalDate();
                        dueBy = rs.getDate(4).toLocalDate();
                    }
                }
                if (!"OPEN".equals(status)) {
                    throw new ConflictResponse("Only an open claim can be deferred.");
                }
                if (!until.isAfter(SheetController.today(c, sheet))) {
                    throw new ConflictResponse("A claim can only be deferred to a date after the sheet's today.");
                }
                PeriodController.refuseIfClosed(c, sheet, dueBy);
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET deferred_until = ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(until));
                    ps.setLong(2, claimId);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, out.personId());
                c.commit();
                audit("CLAIM_DEFERRED", sheet, user, person,
                        new Valid(new BigDecimal(out.amount()), claimDate, out.note(), out.corrects()), number,
                        "until=" + until);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/split — body {@code {"amount": "n.nn"}}: splits an amount
     * (more than 0.00 and less than the claim's amount) off an OPEN claim. The claim keeps the rest of
     * its amount and loses any figure a statement bound it to; a new OPEN claim of the same person
     * with the split-off amount, the same date and note, no number (it is numbered when settled), opened by the signed-in
     * user, its due-by fixed now from the terms in force on the date, and naming the original's
     * number as split-from, is listed as the person's newest claim. A claim that is not OPEN, a
     * deferred claim, one in a closed period, or a user whose role may not open a claim, is refused
     * (409) and writes nothing. Answers {@code {"original": claim, "split": claim}}.
     */
    public static void split(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        BigDecimal part = splitAmount(ctx, "Enter the amount to split off.",
                "Enter the amount to split off with up to two decimals.");
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Split done = splitOff(c, sheet, claimId, part, user);
                c.commit();
                done.audit().run();
                ctx.json(Map.of("original", done.original(), "split", done.split()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The amount in a split's body, two decimals; a blank or malformed one is refused (400). */
    private static BigDecimal splitAmount(Context ctx, String blank, String malformed) {
        SplitRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitRequest.class);
        String raw = body == null || body.amount() == null ? "" : body.amount().trim();
        if (raw.isEmpty()) {
            throw new BadRequestResponse(blank);
        }
        if (!AMOUNT.matcher(raw).matches()) {
            throw new BadRequestResponse(malformed);
        }
        return new BigDecimal(raw).setScale(2);
    }

    /** A split made but not yet audited: the claim as it is kept, the new claim, and its audit records. */
    private record Split(Claim original, Claim split, long splitId, Runnable audit) {
    }

    /** Splits {@code part} off the claim by every rule of its split button; refusals are thrown. */
    private static Split splitOff(Connection c, String sheet, long claimId, BigDecimal part, String user)
            throws SQLException {
        Claim original;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                original = claimOf(rs, List.of());
            }
        }
        LocalDate claimDate = LocalDate.parse(original.date());
        BigDecimal amount = new BigDecimal(original.amount());
        if (!SettingsController.allowed(c, sheet, user, "open")) {
            throw new ConflictResponse("Your role may not open a claim on this sheet, so it may not split one.");
        }
        if (!"OPEN".equals(original.status())) {
            throw new ConflictResponse("Only an open claim can be split.");
        }
        if (original.deferred()) {
            throw new ConflictResponse("A deferred claim cannot be split.");
        }
        if (linesTotal(c, claimId) != null) {
            throw new ConflictResponse("A claim with lines cannot be split: its amount is its lines added up.");
        }
        // Judged by the original claim alone.
        PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(original.dueBy()));
        if (part.signum() <= 0 || part.compareTo(amount) >= 0) {
            throw new ConflictResponse("The amount split off must be more than 0.00 and less than the claim's amount.");
        }
        BigDecimal rest = amount.subtract(part).setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL WHERE id = ?")) {
            ps.setBigDecimal(1, rest);
            ps.setLong(2, claimId);
            ps.executeUpdate();
        }
        LocalDate dueBy = dueByFor(c, sheet, original.personId(), claimDate);
        String number = null; // numbered when it is settled
        long newId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, status, number,"
                        + " opened_by, split_from, late_entry, tags, terms) VALUES (?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, original.personId());
            ps.setBigDecimal(3, part);
            ps.setDate(4, Date.valueOf(claimDate));
            ps.setString(5, original.note());
            ps.setDate(6, Date.valueOf(dueBy));
            ps.setString(7, number);
            ps.setString(8, user);
            ps.setString(9, original.number());
            // Judged by the original claim alone: the piece is a late entry when it was.
            ps.setBoolean(10, original.lateEntry());
            // The piece carries the original's tags.
            ps.setString(11, tagText(original.tags()));
            ps.setInt(12, termsFor(c, sheet, original.personId(), claimDate));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
        }
        logStatus(c, sheet, newId, user);
        String person = nameOf(c, sheet, original.personId());
        Claim kept = claimById(c, claimId);
        Claim made = claimById(c, newId);
        return new Split(kept, made, newId, () -> {
            audit("CLAIM_SPLIT", sheet, user, person, new Valid(rest, claimDate, original.note(), null),
                    original.number(), "into=" + (number == null ? "" : number));
            audit("CLAIM_OPENED", sheet, user, person, new Valid(part, claimDate, original.note(), null), number);
        });
    }

    public record SplitRequest(String amount) {
    }

    /** Four eyes: whoever opened a claim, or last edited it, cannot also settle it. */
    private static void refuseSettleByOwnEyes(String openedBy, String editedBy, String user) {
        if (user.equals(openedBy)) {
            throw new ConflictResponse("The user who opened a claim cannot settle it.");
        }
        if (user.equals(editedBy)) {
            throw new ConflictResponse("The user who last edited a claim cannot settle it.");
        }
    }

    /**
     * The proof rule: a claim whose due is above the proof threshold in force on its date (that of
     * its person's grade on its date when one is set, else the sheet's) needs a proof, and while the
     * sheet has proof kinds, a proof of each listed kind; {@code done} ends the refusal.
     */
    private static void refuseIfUnproved(Connection c, String sheet, long claimId, LocalDate claimDate,
            BigDecimal due, int proofs, int proofPhotos, String done) throws SQLException {
        BigDecimal threshold = SettingsController.proofThresholdOn(c, sheet,
                PersonController.gradeOn(c, personIdOf(c, claimId), claimDate), claimDate);
        if (threshold == null || due == null || due.compareTo(threshold) <= 0) {
            return;
        }
        if (proofs == 0) {
            throw new ConflictResponse("A claim due above the proof threshold (" + money(threshold)
                    + ") needs a proof before it can be " + done);
        }
        for (String kind : SettingsController.proofKinds(c, sheet)) {
            int count = "photo".equals(kind) ? proofPhotos : proofs - proofPhotos;
            if (count == 0) {
                throw new ConflictResponse("A claim due above the proof threshold (" + money(threshold)
                        + ") needs a " + kind + " proof before it can be " + done);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle-part — body {@code {"amount": "n.nn"}}: splits the
     * amount off the OPEN claim exactly as its split button does, then settles the new claim at once
     * as the signed-in user exactly as its settle button does (PENDING when the clerk limit says so).
     * The four-eyes rules and the proof rule are judged on the original claim as it stood before the
     * split. A split or a settle that would be refused refuses the whole action (409) and writes
     * nothing. The split's records and figures come first, then the settle's. Answers
     * {@code {"original": claim, "split": claim}}.
     */
    public static void settlePart(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        BigDecimal part = splitAmount(ctx, "Enter the amount to settle.",
                "Enter the amount to settle with up to two decimals.");
        String user = Audit.user(ctx);
        // Its own lock and snapshots (not Rollup.tracked), so the split's figures fall between its
        // records and the settle's.
        synchronized (Rollup.lock(sheet)) {
            // Tried first as a whole, rolled back and unaudited: a refusal of either part is thrown.
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    Audit.muted(() -> {
                        settlePartIn(c, sheet, claimId, part, user);
                        return null;
                    });
                } catch (RuntimeException | SQLException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                } finally {
                    c.rollback();
                    c.setAutoCommit(true);
                }
            }
            Rollup.Snapshot before = Rollup.snapshot(sheet);
            Split done;
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    refuseSettleOnOriginal(c, sheet, claimId, user);
                    done = splitOff(c, sheet, claimId, part, user);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            }
            done.audit().run();
            Rollup.Snapshot split = Rollup.snapshot(sheet);
            Rollup.record(ctx, sheet, before, split);
            Claim settled;
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    settled = changeStatus(c, sheet, done.splitId(), Transition.SETTLE, user, null, true);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            }
            Rollup.record(ctx, sheet, split, Rollup.snapshot(sheet));
            ctx.json(Map.of("original", done.original(), "split", settled));
        }
    }

    /** The whole part-settle in the transaction, by every rule; refusals are thrown. */
    private static void settlePartIn(Connection c, String sheet, long claimId, BigDecimal part, String user)
            throws SQLException {
        refuseSettleOnOriginal(c, sheet, claimId, user);
        Split done = splitOff(c, sheet, claimId, part, user);
        changeStatus(c, sheet, done.splitId(), Transition.SETTLE, user, null, true);
    }

    /** The four-eyes rules and the proof rule of a settle, judged on the claim as it stands now. */
    private static void refuseSettleOnOriginal(Connection c, String sheet, long claimId, String user)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, opened_by, edited_by, claim_date, amount, due_by, proofs, proof_photos"
                        + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                String status = rs.getString(1);
                if (!"OPEN".equals(status)) {
                    return; // the split refuses it
                }
                refuseSettleByOwnEyes(rs.getString(2), rs.getString(3), user);
                LocalDate claimDate = rs.getDate(4).toLocalDate();
                boolean correction = rs.getBigDecimal(5).signum() < 0;
                LocalDate dueBy = rs.getDate(6).toLocalDate();
                BigDecimal due = shown(c, sheet, claimId, correction, status, claimDate, dueBy);
                refuseIfUnproved(c, sheet, claimId, claimDate, due, rs.getInt(7), rs.getInt(8), "settled.");
            }
        }
    }

    private static final List<String> MOVABLE = List.of("DRAFT", "OPEN", "PENDING");

    /** The body of a reassignment: the id of the person the claim moves to. */
    public record ReassignRequest(Long personId) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/reassign — body {@code {"personId": n}}: a user whose role may reassign (the permission matrix; by default a steward)
     * moves a DRAFT, OPEN or PENDING claim to another person on the sheet. A numbered claim takes the
     * next number in the sequence it would be numbered in (the sheet's, or its period's while period
     * numbering is in force) and its old number is never given out again; a draft stays unnumbered.
     * It keeps its date, loses any figure a statement bound it to (live again until its new person's next
     * statement) and is listed as its new person's newest claim. A settled or voided claim, a
     * correction past draft, a claim in a closed period, or a move to a person retired before its date, is
     * refused (409) and writes nothing.
     */
    public static void reassign(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ReassignRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReassignRequest.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose the person to move the claim to.");
        }
        long toId = body.personId();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Claim out = move(c, sheet, claimId, toId, user, false);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * Moves the claim to the person by the rules of {@link #reassign}, committing and writing its
     * CLAIM_REASSIGNED line; a refusal throws (an HttpResponseException) having written nothing.
     * {@code sameAllowed}: a move to the claim's own person goes through (re-listing it as their
     * newest), as a bulk move does.
     */
    private static Claim move(Connection c, String sheet, long claimId, long toId, String user, boolean sameAllowed)
            throws SQLException {
        if (!SettingsController.allowed(c, sheet, user, "reassign")) {
            throw new ConflictResponse("Your role may not move a claim to another person on this sheet.");
        }
        long fromId;
        String status;
        String number;
        LocalDate claimDate;
        BigDecimal amount;
        String note;
        String corrects;
        LocalDate dueBy;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, status, number, claim_date, amount, note, corrects, due_by FROM claim"
                        + " WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                fromId = rs.getLong(1);
                status = rs.getString(2);
                number = rs.getString(3);
                claimDate = rs.getDate(4).toLocalDate();
                amount = rs.getBigDecimal(5);
                note = rs.getString(6);
                corrects = rs.getString(7);
                dueBy = rs.getDate(8).toLocalDate();
            }
        }
        if (!MOVABLE.contains(status)) {
            throw new ConflictResponse("Only a draft, open or pending claim can be moved; a settled or voided claim cannot.");
        }
        if (toId == fromId && !sameAllowed) {
            throw new ConflictResponse("The claim is already this person's.");
        }
        if (corrects != null && !"DRAFT".equals(status)) {
            throw new ConflictResponse("A correction stays with the person of the claim it corrects.");
        }
        String from = nameOf(c, sheet, fromId);
        String to = nameOf(c, sheet, toId);
        PeriodController.refuseIfClosed(c, sheet, dueBy);
        PersonController.refuseIfRetired(c, sheet, toId, claimDate);
        if (number != null) {
            number = nextNumber(c, sheet, dueBy);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, number = ?, stated = FALSE, stated_due = NULL,"
                        + " listed = NEXT VALUE FOR claim_listed_seq WHERE id = ?")) {
            ps.setLong(1, toId);
            ps.setString(2, number);
            ps.setLong(3, claimId);
            ps.executeUpdate();
        }
        Claim out = claimById(c, claimId);
        c.commit();
        audit("CLAIM_REASSIGNED", sheet, user, to, new Valid(amount.setScale(2), claimDate, note, corrects),
                number, "from=" + from, "to=" + to);
        return out;
    }

    /** The body of a bulk move: the ticked claims and the person they move to. */
    public record BulkReassignRequest(List<Long> claimIds, Long personId) {
    }

    /**
     * POST /api/sheets/{id}/claims/reassign — body {@code {"claimIds": [...], "personId": n}}: moves
     * each selected claim, in list order, to the person by exactly the rules of moving one claim;
     * each that cannot be moved (or is not on the sheet) is left as it is. Each move is its own
     * change, followed by the figures it moved. Answers how many were moved and how many refused.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        BulkReassignRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkReassignRequest.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose the person to move the claims to.");
        }
        java.util.Set<Long> selected = new java.util.HashSet<>(
                body.claimIds() == null ? List.of() : body.claimIds());
        int moved = 0;
        int refused = 0;
        if (Viewer.is(ctx) || Archive.is(ctx)) {
            ctx.json(Map.of("reassigned", 0, "refused", selected.size()));
            return;
        }
        synchronized (Rollup.lock(sheet)) {
            List<Long> ordered = new ArrayList<>();
            try (Connection c = Database.dataSource().getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "SELECT c.id FROM claim c JOIN person p ON p.id = c.person_id"
                                 + " WHERE c.sheet_id = ? ORDER BY COALESCE(p.list_pos, p.id), c.listed DESC")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (selected.remove(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            refused += selected.size(); // not claims of this sheet
            for (long claimId : ordered) {
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                try (Connection c = Database.dataSource().getConnection()) {
                    c.setAutoCommit(false);
                    try {
                        move(c, sheet, claimId, body.personId(), user, true);
                        moved++;
                    } catch (io.javalin.http.HttpResponseException e) {
                        c.rollback();
                        refused++;
                        continue;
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
        ctx.json(Map.of("reassigned", moved, "refused", refused));
    }

    /** The body of a re-dating: the claim's new date (YYYY-MM-DD; blank takes the sheet's today). */
    public record RedateRequest(String date) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/redate — body {@code {"date": "YYYY-MM-DD"}}: a steward
     * gives an OPEN or PENDING claim a new date. Its due-by stays as it was fixed and a figure a
     * statement bound it to stays bound; so does its period (the one containing its due-by) and its
     * number. Anyone but a steward, a claim of any other status, a date after its person's
     * retirement, or a claim whose due-by is in a closed period, is refused (409) and writes nothing.
     */
    public static void redate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        RedateRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RedateRequest.class);
        String raw = body == null || body.date() == null ? "" : body.date().trim();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate date = redateDate(c, sheet, raw);
                ctx.json(redateOne(c, sheet, claimId, date, user));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The date a re-dating gives: the one entered (YYYY-MM-DD), or the sheet's today when blank. */
    private static LocalDate redateDate(Connection c, String sheet, String raw) throws SQLException {
        if (raw.isEmpty()) {
            return SheetController.today(c, sheet);
        }
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the new date as YYYY-MM-DD.");
        }
    }

    /**
     * Re-dates one claim by the rules of {@link #redate} on a connection not auto-committing:
     * commits and writes CLAIM_REDATED when it goes through; throws (writing nothing) when refused.
     */
    private static Claim redateOne(Connection c, String sheet, long claimId, LocalDate date, String user)
            throws SQLException {
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ConflictResponse("Only a steward can re-date a claim.");
        }
        long personId;
        String status;
        String number;
        LocalDate old;
        LocalDate dueBy;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, status, number, claim_date, due_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                personId = rs.getLong(1);
                status = rs.getString(2);
                number = rs.getString(3);
                old = rs.getDate(4).toLocalDate();
                dueBy = rs.getDate(5).toLocalDate();
            }
        }
        if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
            throw new ConflictResponse("Only an open or pending claim can be re-dated.");
        }
        PeriodController.refuseIfClosed(c, sheet, dueBy);
        PersonController.refuseIfRetired(c, sheet, personId, date);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET claim_date = ?, number = ? WHERE id = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setString(2, number);
            ps.setLong(3, claimId);
            ps.executeUpdate();
        }
        Claim out = claimById(c, claimId);
        String person = nameOf(c, sheet, personId);
        c.commit();
        audit("CLAIM_REDATED", sheet, user, person,
                new Valid(new BigDecimal(out.amount()), date, out.note(), out.corrects()), number,
                "old=" + old, "new=" + date);
        return out;
    }

    /** The body of setting a claim's due-by: the new due-by (YYYY-MM-DD; blank takes the sheet's today). */
    public record DueByRequest(String dueBy) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/due-by — body {@code {"dueBy": "YYYY-MM-DD"}}: a steward
     * sets the due-by of a DRAFT, OPEN or PENDING claim directly. It stays as set: a holiday added
     * later does not move it; overdue, the late charge, grace and the claim's period follow it.
     * Anyone but a steward, a claim of any other status, or a claim whose due-by now or as set is in
     * a closed period, is refused (409) and writes nothing. Writes CLAIM_DUE_BY_SET.
     */
    public static void setDueBy(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        DueByRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(DueByRequest.class);
        String raw = body == null || body.dueBy() == null ? "" : body.dueBy().trim();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward can set a claim's due-by.");
                }
                LocalDate dueBy;
                if (raw.isEmpty()) {
                    dueBy = SheetController.today(c, sheet);
                } else {
                    try {
                        dueBy = LocalDate.parse(raw);
                    } catch (DateTimeParseException e) {
                        throw new BadRequestResponse("Enter the due-by as YYYY-MM-DD.");
                    }
                }
                long personId;
                String status;
                String number;
                LocalDate old;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, status, number, due_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        personId = rs.getLong(1);
                        status = rs.getString(2);
                        number = rs.getString(3);
                        old = rs.getDate(4).toLocalDate();
                    }
                }
                if (!"DRAFT".equals(status) && !"OPEN".equals(status) && !"PENDING".equals(status)) {
                    throw new ConflictResponse("Only a draft, open or pending claim can have its due-by set.");
                }
                PeriodController.refuseIfClosed(c, sheet, old);
                PeriodController.refuseIfClosed(c, sheet, dueBy);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(dueBy));
                    ps.setLong(2, claimId);
                    ps.executeUpdate();
                }
                Claim out = claimById(c, claimId);
                String person = nameOf(c, sheet, personId);
                c.commit();
                audit("CLAIM_DUE_BY_SET", sheet, user, person,
                        new Valid(new BigDecimal(out.amount()), LocalDate.parse(out.date()), out.note(), out.corrects()),
                        number, "old=" + old, "new=" + dueBy);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The body of a bulk re-dating: the ticked claims and their new date (blank: the sheet's today). */
    public record BulkRedateRequest(List<Long> claimIds, String date) {
    }

    /**
     * POST /api/sheets/{id}/claims/redate — body {@code {"claimIds": [...], "date": "YYYY-MM-DD"}}:
     * re-dates each selected claim, in list order, by exactly the rules of re-dating one claim; each
     * that cannot be re-dated (or is not on the sheet) is left as it is. Each re-dating is its own
     * change, followed by the figures it moved. Answers how many were re-dated and how many refused.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        BulkRedateRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkRedateRequest.class);
        String raw = body == null || body.date() == null ? "" : body.date().trim();
        java.util.Set<Long> selected = new java.util.HashSet<>(
                body == null || body.claimIds() == null ? List.of() : body.claimIds());
        LocalDate date;
        try (Connection c = Database.dataSource().getConnection()) {
            date = redateDate(c, sheet, raw);
        }
        int redated = 0;
        int refused = 0;
        if (Viewer.is(ctx) || Archive.is(ctx)) {
            ctx.json(Map.of("redated", 0, "refused", selected.size()));
            return;
        }
        synchronized (Rollup.lock(sheet)) {
            List<Long> ordered = new ArrayList<>();
            try (Connection c = Database.dataSource().getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "SELECT c.id FROM claim c JOIN person p ON p.id = c.person_id"
                                 + " WHERE c.sheet_id = ? ORDER BY COALESCE(p.list_pos, p.id), c.listed DESC")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (selected.remove(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            refused += selected.size(); // not claims of this sheet
            for (long claimId : ordered) {
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                try (Connection c = Database.dataSource().getConnection()) {
                    c.setAutoCommit(false);
                    try {
                        redateOne(c, sheet, claimId, date, user);
                        redated++;
                    } catch (io.javalin.http.HttpResponseException e) {
                        c.rollback();
                        refused++;
                        continue;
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
        ctx.json(Map.of("redated", redated, "refused", refused));
    }

    private static String nameOf(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** The claim's figure now: its settled due, else its bound due when stated, else live (before late charge and floor). */
    static BigDecimal figureOf(Connection c, String sheet, Claim claim) throws SQLException {
        if (claim.due() != null) {
            return new BigDecimal(claim.due());
        }
        if (bound(claim)) {
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        return currentDue(c, sheet, claim.id());
    }

    /** Whether a statement binds the claim's figure: stated (OPEN, PENDING or SETTLED alike). */
    static boolean bound(Claim claim) {
        return claim.stated();
    }

    /** The id of the claim's person. */
    private static long personIdOf(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /**
     * The claim's due as shown now, ignoring a settled due: the due a statement bound it to when
     * stated (as shown then, its late charge and floor included), else live with its late charge
     * and floor (a correction has neither).
     */
    private static BigDecimal shown(Connection c, String sheet, long claimId, boolean correction, String status,
            LocalDate claimDate, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT stated, stated_due FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getBoolean(1)) {
                    return rs.getBigDecimal(2);
                }
            }
        }
        BigDecimal figure = currentDue(c, sheet, claimId);
        return correction ? figure : withLate(c, figure, late(c, sheet), claimId, status, claimDate, dueBy);
    }

    /**
     * The claim's due at the rate in force for its person's grade on the claim's date (the rate with
     * the latest from-date on or before it; an undated rate applies from the beginning of time; none
     * when that rate's to-date is before the claim's date; with none, a parent sheet's; a
     * forward-only rate only when the claim was added after it was saved, see
     * {@link RateController#pctFor}):
     * amount × rate ÷ 100, rounded to the cent by the policy date ({@link #rounding}; a correction
     * by the date of the claim it corrects); null when no rate applies. This is the rate figure
     * alone: the floor is applied first, then the late charge on it ({@link #withLate}).
     */
    static BigDecimal currentDue(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.amount, " + PersonController.gradeOnSql("c.claim_date") + ", c.claim_date,"
                        + " COALESCE((SELECT k.claim_date FROM claim k WHERE k.sheet_id = c.sheet_id AND k.person_id = c.person_id"
                        + " AND k.number = c.corrects LIMIT 1), c.claim_date), COALESCE(s.policy_date, s.today), c.added_seq"
                        + " FROM claim c JOIN sheet s ON s.id = c.sheet_id JOIN person p ON p.id = c.person_id"
                        + " WHERE c.id = ? AND c.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                String grade = rs.getString(2);
                BigDecimal pct = grade == null ? null
                        : RateController.pctFor(c, sheet, grade, rs.getDate(3).toLocalDate(), rs.getLong(6));
                if (pct == null) {
                    return null;
                }
                LocalDate roundingDate = rs.getDate(4).toLocalDate();
                String mode = SettingsController.valueOn(c, sheet, "rounding", roundingDate);
                BigDecimal due = rs.getBigDecimal(1).multiply(pct).movePointLeft(2)
                        .setScale(2, rounding(roundingDate, rs.getDate(5).toLocalDate(), mode == null ? null
                                : "half-up".equals(mode) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN));
                return due;
            }
        }
    }

    /**
     * How a claim dated {@code claimDate} rounds its live figures: by the rounding mode in force on
     * its date ({@code inForce}) when there is one; with none, half up when it is dated before the
     * policy date, half to even when on or after it.
     */
    static RoundingMode rounding(LocalDate claimDate, LocalDate policyDate, RoundingMode inForce) {
        if (inForce != null) {
            return inForce;
        }
        return claimDate.isBefore(policyDate) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN;
    }

    /**
     * What the late charge depends on: the sheet's today, the late percents recorded (each 30-day
     * boundary of an overdue claim takes the one in force on that date) and the policy date.
     */
    record Late(LocalDate today, java.util.Map<String, java.util.NavigableMap<LocalDate, String>> history,
            LocalDate policyDate, java.util.Map<Long, java.util.NavigableMap<LocalDate, String>> grades) {

        /** The person's grade in force on the date (their first grade before any recorded since). */
        String gradeOn(long personId, LocalDate date) {
            java.util.NavigableMap<LocalDate, String> g = grades.get(personId);
            java.util.Map.Entry<LocalDate, String> e = g == null ? null : g.floorEntry(date);
            return e == null ? null : e.getValue();
        }

        /**
         * The day the claim's lateness counts from: its due-by plus the grace in force on its date
         * for its person's grade on that date (no grace: the due-by itself).
         */
        LocalDate overdueFrom(long personId, LocalDate claimDate, LocalDate dueBy) {
            String grade = gradeOn(personId, claimDate);
            if (grade == null) {
                return dueBy;
            }
            String grace = SettingsController.valueOn(history, "grace-" + grade, claimDate);
            return grace == null ? dueBy : dueBy.plusDays(Integer.parseInt(grace));
        }

        /** Whether an OPEN or PENDING claim with this due-by is overdue on the sheet's today. */
        boolean overdue(long personId, LocalDate claimDate, LocalDate dueBy) {
            return today != null && overdueFrom(personId, claimDate, dueBy).isBefore(today);
        }

        /** The late percent in force on the date. */
        BigDecimal pctOn(LocalDate date) {
            return SettingsController.latePctOn(history, date);
        }

        /** The floor in force on the date. */
        BigDecimal floorOn(LocalDate date) {
            return SettingsController.floorOn(history, date);
        }
    }

    static Late late(Connection c, String sheet) throws SQLException {
        return new Late(SheetController.today(c, sheet),
                SettingsController.history(c, sheet), SettingsController.policyDate(c, sheet), grades(c, sheet));
    }

    /** Each person's grades on the sheet by from-date; their first grade is keyed from {@link LocalDate#MIN}. */
    private static java.util.Map<Long, java.util.NavigableMap<LocalDate, String>> grades(Connection c, String sheet)
            throws SQLException {
        java.util.Map<Long, java.util.NavigableMap<LocalDate, String>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, grade FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new java.util.TreeMap<>()).put(LocalDate.MIN, rs.getString(2));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.person_id, g.from_date, g.grade FROM person_grade g JOIN person p ON p.id = g.person_id WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new java.util.TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getString(3));
                }
            }
        }
        return out;
    }

    /** The person a claim belongs to. */
    private static long personOf(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                return rs.getLong(1);
            }
        }
    }

    /** As {@link #withLate(BigDecimal, Late, String, LocalDate, LocalDate)}, for the claim of that id (its grace counted). */
    private static BigDecimal withLate(Connection c, BigDecimal figure, Late late, long claimId, String status,
            LocalDate claimDate, LocalDate dueBy) throws SQLException {
        return withLate(figure, late, status, claimDate, late.overdueFrom(personOf(c, claimId), claimDate, dueBy),
                waived(c, claimId));
    }

    /** Whether the claim's late charge is waived. */
    private static boolean waived(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT waived FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * The due-by of a claim of the person dated {@code claimDate}, fixed when the claim is created:
     * the terms-th business day after its date (skipping Saturdays, Sundays and the holidays on the
     * sheet now), the terms being those in force on the day it is created (see {@link #termsFor}).
     */
    static LocalDate dueByFor(Connection c, String sheet, long personId, LocalDate claimDate) throws SQLException {
        return HolidayController.businessDaysAfter(c, sheet, claimDate, termsFor(c, sheet, personId, claimDate));
    }

    /**
     * The terms a claim of the person created now is fixed with: those in force on the sheet's today
     * (the day it is created), not on the claim's date. {@code claimDate} plays no part.
     */
    static int termsFor(Connection c, String sheet, long personId, LocalDate claimDate) throws SQLException {
        return termsCreatedOn(c, sheet, personId, SheetController.today(c, sheet));
    }

    /**
     * The terms a claim of the person created on {@code createdOn} is fixed with, each looked up on
     * that day: the person's own terms, else the terms of the grade they had, else the sheet's.
     */
    public static int termsCreatedOn(Connection c, String sheet, long personId, LocalDate createdOn) throws SQLException {
        Integer own = PersonController.termsOn(c, personId, createdOn);
        return own != null ? own
                : SettingsController.termsFor(c, sheet, PersonController.gradeOn(c, personId, createdOn), createdOn);
    }

    /**
     * The figure with its late charge on top: an OPEN or PENDING claim overdue ({@code dueBy} here
     * is the day lateness counts from: the due-by plus any grace, see {@link Late#overdueFrom}, before
     * today) gains, for each full 30 days it is overdue, the late percent in force on that boundary
     * date (its due-by plus 30, 60, 90 ... days) of the figure plus the charges of the boundaries
     * before it (compounding), each rounded to the cent by the policy
     * date ({@link #rounding}), the charges added up; a boundary whose percent is 0.00 adds nothing.
     * The floor is applied first: the figure is raised to the floor in force on the claim's date,
     * and the late charge is worked out on that floored figure. A SETTLED claim's figure is its frozen due, left as
     * it is. Null stays null. (A correction has neither; its callers pass it by.)
     */
    static BigDecimal withLate(BigDecimal figure, Late late, String status, LocalDate claimDate, LocalDate dueBy) {
        return withLate(figure, late, status, claimDate, dueBy, false);
    }

    /** As above; a claim whose late charge is waived bears none, though the floor still applies. */
    static BigDecimal withLate(BigDecimal figure, Late late, String status, LocalDate claimDate, LocalDate dueBy,
            boolean waived) {
        if (figure == null || "SETTLED".equals(status)) {
            return figure;
        }
        // The floor is applied first: the late charge is worked out on the floored figure.
        BigDecimal floor = late.floorOn(claimDate);
        BigDecimal floored = figure.compareTo(floor) < 0 ? floor : figure;
        return waived ? floored.setScale(2) : lateCharged(floored, late, status, claimDate, dueBy);
    }

    /** The figure plus its late charge alone (see {@link #withLate}), with no floor. */
    private static BigDecimal lateCharged(BigDecimal figure, Late late, String status, LocalDate claimDate, LocalDate dueBy) {
        if (!("OPEN".equals(status) || "PENDING".equals(status)) || late.today() == null) {
            return figure.setScale(2);
        }
        long days = java.time.temporal.ChronoUnit.DAYS.between(dueBy, late.today());
        long periods = days > 0 ? days / 30 : 0;
        RoundingMode mode = rounding(claimDate, late.policyDate(), SettingsController.roundingOn(late.history(), claimDate));
        BigDecimal total = figure.setScale(2);
        for (long k = 1; k <= periods; k++) {
            BigDecimal pct = late.pctOn(dueBy.plusDays(30 * k));
            if (pct.signum() == 0) {
                continue;
            }
            // Compounding: the percent is of the figure plus the charges of the boundaries before it.
            total = total.add(total.multiply(pct).movePointLeft(2).setScale(2, mode));
        }
        return total;
    }

    /**
     * As above; a correction has no late charge. A claim a statement binds (and no settling froze)
     * takes none on top: its bound figure is its due as shown when bound, late charge and floor
     * included, and no longer follows the sheet's today.
     */
    static BigDecimal withLate(BigDecimal figure, Late late, Claim claim) {
        if (bound(claim) && claim.due() == null) {
            return figure;
        }
        // A correction, and a voided claim that keeps the figure its settling froze, take no late charge or floor.
        if (claim.amount().startsWith("-") || ("VOID".equals(claim.status()) && claim.due() != null)) {
            return figure;
        }
        LocalDate date = LocalDate.parse(claim.date());
        // A SETTLED claim whose settling froze no figure (n/a then) is shown as the screen has it:
        // its figure now with the floor in force on its date.
        if ("SETTLED".equals(claim.status()) && claim.due() == null) {
            if (figure == null) {
                return null;
            }
            BigDecimal floor = late.floorOn(date);
            return figure.compareTo(floor) < 0 ? floor : figure;
        }
        return withLate(figure, late, claim.status(), date, late.overdueFrom(claim.personId(), date, LocalDate.parse(claim.dueBy())),
                claim.waived());
    }

    static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }

    /**
     * Takes the claim's number: within its period while period numbering is in force (see
     * {@link #nextPeriodNumber}), else the tree's next number in the fiscal year of its due-by
     * (see {@link #nextSheetNumber}). The sheet's row stays locked until the transaction ends,
     * so claims opened at the same moment get consecutive numbers; a rollback gives the number back.
     */
    static String nextNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        if (periodNumbering(c, sheet)) {
            return nextPeriodNumber(c, sheet, dueBy);
        }
        return nextSheetNumber(c, sheet, dueBy);
    }

    /** Whether period numbering is in force: its from-date is set and the sheet's today has reached it. */
    private static boolean periodNumbering(Connection c, String sheet) throws SQLException {
        LocalDate from = SettingsController.periodNumberingFrom(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        return from != null && today != null && !today.isBefore(from);
    }

    /** The name of the period the date falls in (the earliest-starting one), or {@code X} for none. */
    private static String periodPrefix(Connection c, String sheet, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ? ORDER BY from_date LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            ps.setDate(3, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "X";
            }
        }
    }

    /**
     * Takes the next number within the period the claim's due-by falls in ({@code <period name>-<n>},
     * from 1 in each period), or {@code X-<n>} for a claim in no period. The sheet's row is locked
     * first, as for the sheet-wide number.
     */
    private static String nextPeriodNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
        }
        String prefix = periodPrefix(c, sheet, dueBy);
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_number_seq (sheet_id, prefix, last_number) KEY (sheet_id, prefix)"
                        + " VALUES (?, ?, COALESCE((SELECT last_number FROM claim_number_seq WHERE sheet_id = ? AND prefix = ?), 0) + 1)")) {
            ps.setString(1, sheet);
            ps.setString(2, prefix);
            ps.setString(3, sheet);
            ps.setString(4, prefix);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT last_number FROM claim_number_seq WHERE sheet_id = ? AND prefix = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, prefix);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return prefix + "-" + rs.getInt(1);
            }
        }
    }

    /**
     * Takes the next number of the sheet's tree (the root reached through the parents and every
     * sheet below it) within the fiscal year the claim's due-by falls in (by the sheet's fiscal year
     * start month): {@code FY<yyyy>-<n>}, one more than the last number given in that fiscal year on
     * any sheet of the tree, from 1 in each fiscal year. Each sheet keeps the last number it gave in
     * each fiscal year; the tree's rows are locked first (in id order), so two claims opened at once
     * on sheets of one tree never take the same number.
     */
    private static String nextSheetNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        java.util.List<String> tree = new java.util.ArrayList<>(tree(c, sheet));
        java.util.Collections.sort(tree);
        boolean found = false;
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            for (String s : tree) {
                ps.setString(1, s);
                try (ResultSet rs = ps.executeQuery()) {
                    found |= rs.next() && s.equals(sheet);
                }
            }
        }
        if (!found) {
            throw new NotFoundResponse("No such sheet");
        }
        String fy = fiscalYear(SettingsController.fiscalStartMonth(c, sheet), dueBy);
        int last = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT last_number FROM claim_fy_seq WHERE sheet_id = ? AND fiscal_year = ?")) {
            for (String s : tree) {
                ps.setString(1, s);
                ps.setString(2, fy);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = Math.max(last, rs.getInt(1));
                    }
                }
            }
        }
        int next = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_fy_seq (sheet_id, fiscal_year, last_number) KEY (sheet_id, fiscal_year) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, fy);
            ps.setInt(3, next);
            ps.executeUpdate();
        }
        return fy + "-" + next;
    }

    /** The name of the fiscal year the day falls in: FY and the calendar year its first day falls in. */
    static String fiscalYear(int startMonth, LocalDate day) {
        int year = day.getMonthValue() >= startMonth ? day.getYear() : day.getYear() - 1;
        return "FY" + year;
    }

    /** The sheets of the sheet's tree: its root (the topmost parent) and every sheet below it. */
    private static java.util.Set<String> tree(Connection c, String sheet) throws SQLException {
        java.util.Set<String> up = new java.util.HashSet<>();
        String root = sheet;
        up.add(root);
        for (String p = SettingsController.parent(c, root); p != null && up.add(p); p = SettingsController.parent(c, p)) {
            root = p;
        }
        java.util.Set<String> tree = new java.util.LinkedHashSet<>();
        tree.add(root);
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(root);
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
            while (!queue.isEmpty()) {
                ps.setString(1, queue.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (tree.add(rs.getString(1))) {
                            queue.add(rs.getString(1));
                        }
                    }
                }
            }
        }
        tree.add(sheet);
        return tree;
    }

    /** The sheet's claims grouped by person, each list newest first. */
    /**
     * Whether the claim counts toward the totals: SETTLED, or OPEN or PENDING unless it is deferred,
     * or its person is retired and it is not bound by a statement. Holds do not take it out.
     */
    static boolean counts(Claim claim, List<PersonController.Hold> holds) {
        return countsAs(claim, claim.status(), holds);
    }

    /**
     * Whether the claim counts in a period ending on the day: by the status it had at the end of
     * that day as its log records it (none: added after, so it does not count), with its figure as
     * shown now, and left out when deferred or held as the live rules say.
     */
    static boolean countsAtEnd(Claim claim, LocalDate end, List<PersonController.Hold> holds) {
        String status = statusAt(claim, end);
        return status != null && countsAs(claim, status, holds);
    }

    private static final java.util.regex.Pattern LOG_LINE =
            java.util.regex.Pattern.compile("^(\\S+) by .* on (\\d{4}-\\d{2}-\\d{2}) due=\\S*$");

    /** The claim's status at the end of the day by its log (the last line dated on or before it); null with none. */
    static String statusAt(Claim claim, LocalDate day) {
        String status = null;
        for (String line : claim.log()) {
            java.util.regex.Matcher m = LOG_LINE.matcher(line);
            if (m.matches() && !LocalDate.parse(m.group(2)).isAfter(day)) {
                status = m.group(1);
            }
        }
        return status;
    }

    /**
     * Whether the claim counts toward claimed: as {@link #counts}, except that a hold (the person's
     * or the claim's) does not take it out; only its due leaves the totals while held. Retirement
     * still takes it out.
     */
    static boolean countsClaimed(Claim claim, List<PersonController.Hold> holds) {
        String status = claim.status();
        if (claim.deferred()) {
            return false;
        }
        if ("SETTLED".equals(status)) {
            return true;
        }
        if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
            return false;
        }
        return bound(claim) || holds.stream().noneMatch(h -> h == PersonController.RETIRED);
    }

    private static boolean countsAs(Claim claim, String status, List<PersonController.Hold> holds) {
        // A deferred claim counts in no total until the sheet's today reaches its date (a claim
        // settled while a statement bound it, too, once the binding ends).
        if (claim.deferred()) {
            return false;
        }
        if ("SETTLED".equals(status)) {
            return true;
        }
        if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
            return false;
        }
        // Retirement takes out only a claim that is still OPEN or PENDING now; one since settled or
        // voided counts as usual by its status then. A hold (the person's or the claim's) takes
        // nothing out of the totals: it only keeps a held person out of the pools' cuts.
        boolean liveNow = "OPEN".equals(claim.status()) || "PENDING".equals(claim.status());
        return bound(claim) || !liveNow || holds.stream().noneMatch(h -> h == PersonController.RETIRED);
    }

    static Map<Long, List<Claim>> claimsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> logs = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, log_date, due FROM claim_log WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    logs.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(logLine(rs, 2));
                }
            }
        }
        Map<Long, List<String>> comments = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, by_user, comment_date, text FROM claim_comment WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    comments.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(commentLine(rs, 2));
                }
            }
        }
        Map<Long, List<String>> lines = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, label, qty, unit FROM claim_line WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(lineText(rs, 2));
                }
            }
        }
        Map<Long, List<Claim>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE sheet_id = ? ORDER BY listed DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Claim claim = claimOf(rs, logs.getOrDefault(rs.getLong(1), List.of()),
                            comments.getOrDefault(rs.getLong(1), List.of()),
                            lines.getOrDefault(rs.getLong(1), List.of()));
                    out.computeIfAbsent(claim.personId(), k -> new ArrayList<>()).add(claim);
                }
            }
        }
        return out;
    }

    /**
     * The claim's columns, ending with its deferred-until date and whether it is deferred now:
     * deferred until a date after the sheet's today and not bound by a statement (a deferral takes
     * effect only once the binding ends; a claim settled while bound then leaves the totals too). Read from {@code claim} (not aliased).
     */
    private static final String CLAIM_COLUMNS =
            "id, person_id, amount, claim_date, note, status, number, due, opened_by, stated, stated_due, corrects, due_by,"
                    + " deferred_until, (claim.deferred_until IS NOT NULL AND NOT claim.stated"
                    + " AND claim.deferred_until > (SELECT s.today FROM sheet s WHERE s.id = claim.sheet_id)), proofs, split_from, locked_by, late_entry, reminded, ref, tags, void_reason, batch, added_seq, waived, proof_photos, held, review_assignee";

    /** The claim as it is stored now, with its status log. */
    private static Claim claimById(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return claimOf(rs, logOf(c, claimId), commentsOf(c, claimId), linesOf(c, claimId));
            }
        }
    }

    private static Claim claimOf(ResultSet rs, List<String> log) throws SQLException {
        return claimOf(rs, log, List.of());
    }

    private static Claim claimOf(ResultSet rs, List<String> log, List<String> comments) throws SQLException {
        return claimOf(rs, log, comments, List.of());
    }

    private static Claim claimOf(ResultSet rs, List<String> log, List<String> comments, List<String> lines)
            throws SQLException {
        return new Claim(rs.getLong(1), rs.getLong(2),
                rs.getBigDecimal(3).setScale(2).toPlainString(),
                rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                rs.getDate(13).toLocalDate().toString(), log,
                rs.getDate(14) == null ? null : rs.getDate(14).toLocalDate().toString(), rs.getBoolean(15),
                rs.getInt(16), rs.getString(17), rs.getString(18), rs.getBoolean(19),
                rs.getDate(20) == null ? null : rs.getDate(20).toLocalDate().toString(), rs.getString(21),
                tagList(rs.getString(22)), rs.getString(23), comments,
                (Integer) rs.getObject(24), lines, rs.getLong(25), rs.getBoolean(26), rs.getInt(27), rs.getBoolean(28), rs.getString(29));
    }

    /** The claim's place in the order claims are added (see {@link RateController#pctFor}). */
    private static long addedOf(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT added_seq FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /**
     * Writes the claim's status as it is now to its status log: by the user, on the sheet's today,
     * with the due as it is computed at this moment (its settled due, else its bound or live figure,
     * with any late charge it has now; n/a when no rate applies). Called once the change is made,
     * in the same transaction, so a refused change logs nothing.
     */
    static void logStatus(Connection c, String sheet, long claimId, String user) throws SQLException {
        Claim claim;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                claim = claimOf(rs, List.of());
            }
        }
        Late late = late(c, sheet);
        BigDecimal due = withLate(figureOf(c, sheet, claim), late, claim);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, claim.status());
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(late.today()));
            ps.setString(6, due == null ? "n/a" : money(due));
            ps.executeUpdate();
        }
    }

    /** The sheet's today on the claim's latest SETTLED status-log line; null with none. */
    private static LocalDate lastSettled(Connection c, long claimId) throws SQLException {
        return lastLogged(c, claimId, "SETTLED");
    }

    /** The sheet's today on the claim's latest status-log line with the status; null with none. */
    private static LocalDate lastLogged(Connection c, long claimId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT log_date FROM claim_log WHERE claim_id = ? AND status = ? ORDER BY id DESC LIMIT 1")) {
            ps.setLong(1, claimId);
            ps.setString(2, status);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The claim's status log, oldest first. */
    static List<String> logOf(Connection c, long claimId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, by_user, log_date, due FROM claim_log WHERE claim_id = ? ORDER BY id")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(logLine(rs, 1));
                }
            }
        }
        return out;
    }

    /** The claim's comments, oldest first, each {@code <user> on <date>: <text>}. */
    static List<String> commentsOf(Connection c, long claimId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT by_user, comment_date, text FROM claim_comment WHERE claim_id = ? ORDER BY id")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(commentLine(rs, 1));
                }
            }
        }
        return out;
    }

    /** {@code <user> on <date>: <text>}, from the comment columns starting at {@code from}. */
    private static String commentLine(ResultSet rs, int from) throws SQLException {
        return rs.getString(from) + " on " + rs.getDate(from + 1).toLocalDate() + ": " + rs.getString(from + 2);
    }

    /** The claim's lines, in the order they were added, each {@code <label> <qty> x <unit>}. */
    static List<String> linesOf(Connection c, long claimId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT label, qty, unit FROM claim_line WHERE claim_id = ? ORDER BY id")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(lineText(rs, 1));
                }
            }
        }
        return out;
    }

    /** {@code <label> <qty> x <unit>}, from the line columns starting at {@code from}. */
    private static String lineText(ResultSet rs, int from) throws SQLException {
        return rs.getString(from) + " " + rs.getInt(from + 1) + " x " + money(rs.getBigDecimal(from + 2));
    }

    /** The sum of the claim's lines (quantity times unit amount); null when it has none. */
    static BigDecimal linesTotal(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*), SUM(qty * unit) FROM claim_line WHERE claim_id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 0 ? null : rs.getBigDecimal(2).setScale(2, RoundingMode.UNNECESSARY);
            }
        }
    }

    /** {@code <STATUS> by <user> on <date> due=<due>}, from the log columns starting at {@code from}. */
    private static String logLine(ResultSet rs, int from) throws SQLException {
        return rs.getString(from) + " by " + rs.getString(from + 1) + " on "
                + rs.getDate(from + 2).toLocalDate() + " due=" + rs.getString(from + 3);
    }

    static Valid valid(Connection c, String sheet, ClaimRequest body) throws SQLException {
        String amount = body == null || body.amount() == null ? "" : body.amount().trim();
        String date = body == null || body.date() == null ? "" : body.date().trim();
        String note = body == null || body.note() == null ? "" : body.note().trim();
        String corrects = body == null || body.corrects() == null ? "" : body.corrects().trim();
        String ref = body == null || body.ref() == null ? "" : body.ref().trim();
        String tags = normalTags(body == null ? null : body.tags());
        if (amount.isEmpty()) {
            throw new BadRequestResponse("Enter an amount.");
        }
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("Enter an amount with up to two decimals.");
        }
        BigDecimal value = new BigDecimal(amount).setScale(2);
        if (!corrects.isEmpty() && !NUMBER.matcher(corrects).matches()) {
            throw new BadRequestResponse("Enter the number of the claim it corrects.");
        }
        String corrected = corrects.isEmpty() ? null : corrects;
        if (value.signum() < 0 && corrected == null) {
            throw new BadRequestResponse("A negative amount is a correction: enter the number of the settled claim it corrects.");
        }
        if (value.signum() >= 0 && corrected != null) {
            throw new BadRequestResponse("Only a correction (a negative amount) corrects a claim.");
        }
        LocalDate day;
        if (date.isEmpty()) {
            day = SettingsController.entryDefault(c, sheet);
        } else {
            try {
                day = LocalDate.parse(date);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Enter the date as YYYY-MM-DD.");
            }
        }
        if (ref.length() > 200) {
            throw new BadRequestResponse("Enter a reference of up to 200 characters.");
        }
        if (tags != null && tags.length() > 2000) {
            throw new BadRequestResponse("Enter tags of up to 2000 characters in all.");
        }
        return new Valid(value.signum() == 0 ? value.abs() : value, day, note, corrected, ref.isEmpty() ? null : ref, tags);
    }

    /** The reference's key, compared without regard to case; null for no reference. */
    static String refKey(String ref) {
        return ref == null ? null : ref.toLowerCase(java.util.Locale.ROOT);
    }

    /** Refuses a reference already used by another claim on the sheet (without regard to case). */
    static void refuseIfRefUsed(Connection c, String sheet, String ref, Long exceptClaimId) throws SQLException {
        if (ref == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND ref_key = ? AND (? IS NULL OR id <> ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, refKey(ref));
            ps.setObject(3, exceptClaimId);
            ps.setObject(4, exceptClaimId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new BadRequestResponse("The reference " + ref + " is already used on this sheet.");
                }
            }
        }
    }

    /**
     * CLAIM_ADDED, with {@code ref=<reference>} at its end when the claim has one, then
     * {@code tags=<comma separated, sorted>} when it has any.
     */
    static void addedAudit(String sheet, String user, String person, Valid v) {
        List<String> extra = new ArrayList<>();
        if (v.ref() != null) {
            extra.add("ref=" + v.ref());
        }
        if (v.tags() != null) {
            extra.add("tags=" + v.tags());
        }
        audit("CLAIM_ADDED", sheet, user, person, v, null, extra.toArray(String[]::new));
    }

    /**
     * Tags as typed (comma separated) made the stored form: each trimmed and lower-cased, blanks
     * and repeats dropped, sorted, joined by commas; null for none.
     */
    static String normalTags(String raw) {
        if (raw == null) {
            return null;
        }
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (String part : raw.split(",")) {
            String tag = part.trim().toLowerCase(java.util.Locale.ROOT);
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        return out.isEmpty() ? null : String.join(",", out);
    }

    /** The stored tags as a sorted list; empty for none. */
    static List<String> tagList(String stored) {
        return stored == null || stored.isEmpty() ? List.of() : List.of(stored.split(","));
    }

    /** The tags as stored; null for none. */
    static String tagText(List<String> tags) {
        return tags == null || tags.isEmpty() ? null : String.join(",", tags);
    }

    /** Records the tags as used on the sheet: each keeps its due-total from then on. */
    static void recordTags(Connection c, String sheet, String stored) throws SQLException {
        for (String tag : tagList(stored)) {
            try (PreparedStatement ps = c.prepareStatement("MERGE INTO sheet_tag (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, tag);
                ps.executeUpdate();
            }
        }
    }

    /** GET /api/sheets/{id}/tags — every tag ever used on the sheet, sorted. */
    public static void tags(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<String> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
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

    /** Refuses a correction that does not name a SETTLED claim of the same person, or exceeds what remains of it. */
    static void refuseIfBadCorrection(Connection c, String sheet, long personId, Valid v, Long exceptClaimId)
            throws SQLException {
        if (v.corrects() == null) {
            return;
        }
        BigDecimal target;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount FROM claim WHERE sheet_id = ? AND person_id = ? AND number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, v.corrects());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("A correction must name a settled claim of the same person.");
                }
                target = rs.getBigDecimal(1);
            }
        }
        refuseIfOverCorrection(c, sheet, v.corrects(), target, v.amount(), exceptClaimId);
    }

    /**
     * Refuses a correction larger than what remains of its target: the target's amount less the
     * corrections already made against it (VOID and DELETED ones left out, and the claim being
     * edited, {@code exceptClaimId}, too).
     */
    static void refuseIfOverCorrection(Connection c, String sheet, String corrects, BigDecimal target,
            BigDecimal amount, Long exceptClaimId) throws SQLException {
        BigDecimal made;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM claim WHERE sheet_id = ? AND corrects = ?"
                        + " AND status NOT IN ('VOID', 'DELETED') AND (? IS NULL OR id <> ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, corrects);
            ps.setObject(3, exceptClaimId);
            ps.setObject(4, exceptClaimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                made = rs.getBigDecimal(1);
            }
        }
        BigDecimal remaining = target.add(made);
        if (amount.negate().compareTo(remaining) > 0) {
            throw new BadRequestResponse("A correction may not exceed what remains of " + corrects + " ("
                    + money(remaining.max(BigDecimal.ZERO)) + ").");
        }
    }

    /** Records a claim change: amounts with two decimals, as the screen shows them; dates yyyy-mm-dd. */
    /** A claim that has a number carries it at the end of the line. */
    static void audit(String event, String sheet, String user, String person, Valid v, String number,
            String... extra) {
        List<String> fields = new ArrayList<>(List.of("person=" + person,
                "amount=" + v.amount().setScale(2).toPlainString(), "date=" + v.date()));
        if (number != null) {
            fields.add("number=" + number);
        }
        fields.addAll(List.of(extra));
        Audit.change(event, sheet, user, fields.toArray(String[]::new));
    }

    /** {@code corrects}: the number of the settled claim a correction corrects; null otherwise. */
    /** {@code ref}: the claim's external reference, trimmed; null for none. */
    /** {@code tags}: the claim's tags as stored (sorted, comma separated); null for none. */
    record Valid(BigDecimal amount, LocalDate date, String note, String corrects, String ref, String tags) {
        Valid(BigDecimal amount, LocalDate date, String note, String corrects) {
            this(amount, date, note, corrects, null, null);
        }
    }

    public record ClaimRequest(String amount, String date, String note, String corrects, String ref, String tags) {
        public ClaimRequest(String amount, String date, String note, String corrects) {
            this(amount, date, note, corrects, null, null);
        }

        public ClaimRequest(String amount, String date, String note, String corrects, String ref) {
            this(amount, date, note, corrects, ref, null);
        }
    }

    /** A proof's kind: receipt or photo; blank (or absent) is a receipt. */
    public record ProofRequest(String kind) {
    }

    public record Claim(long id, long personId, String amount, String date, String note, String status,
            String number, String due, String openedBy, boolean stated, String statedDue, String corrects,
            String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs, String splitFrom,
            String lockedBy, boolean lateEntry, String reminded, String ref, List<String> tags,
            String voidReason, List<String> comments, Integer batch, List<String> lines, long added, boolean waived,
            int proofPhotos, boolean held, String reviewAssignee) {
        /** A claim with no review assignee. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String due, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs, String splitFrom,
                String lockedBy, boolean lateEntry, String reminded, String ref, List<String> tags,
                String voidReason, List<String> comments, Integer batch, List<String> lines, long added, boolean waived,
                int proofPhotos, boolean held) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags,
                    voidReason, comments, batch, lines, added, waived, proofPhotos, held, null);
        }

        /** A claim that is not held. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String due, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs, String splitFrom,
                String lockedBy, boolean lateEntry, String reminded, String ref, List<String> tags,
                String voidReason, List<String> comments, Integer batch, List<String> lines, long added, boolean waived,
                int proofPhotos) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags,
                    voidReason, comments, batch, lines, added, waived, proofPhotos, false);
        }

        /** How many of the claim's proofs are receipts: all those that are not photos. */
        @com.fasterxml.jackson.annotation.JsonProperty("proofReceipts")
        public int proofReceipts() {
            return proofs - proofPhotos;
        }

        /** A claim with no photo proofs. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String due, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs, String splitFrom,
                String lockedBy, boolean lateEntry, String reminded, String ref, List<String> tags,
                String voidReason, List<String> comments, Integer batch, List<String> lines, long added, boolean waived) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags,
                    voidReason, comments, batch, lines, added, waived, 0);
        }

        /** A claim whose late charge is not waived. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String due, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs, String splitFrom,
                String lockedBy, boolean lateEntry, String reminded, String ref, List<String> tags,
                String voidReason, List<String> comments, Integer batch, List<String> lines, long added) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags,
                    voidReason, comments, batch, lines, added, false);
        }

        /** A claim with no lines. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String due, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs, String splitFrom,
                String lockedBy, boolean lateEntry, String reminded, String ref, List<String> tags,
                String voidReason, List<String> comments, Integer batch, long added) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags,
                    voidReason, comments, batch, List.of(), added);
        }
    }
}
