package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A person's claims: adding one, editing its amount, date and note, and changing its status. */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final Pattern SIGNED_AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");
    private static final Pattern NUMBER = Pattern.compile("\\d+|\\S+-\\d+");

    private ClaimController() {
    }

    /** POST /api/sheets/{id}/people/{personId}/claims with body {"amount", "date", "note"}. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        add(ctx, sheet, user, personId, ctx.bodyAsClass(ClaimRequest.class));
    }

    /**
     * Adds a DRAFT claim for the person by every rule of the claim form, writing CLAIM_ADDED as the
     * form does, and answers with the claim as stored.
     */
    static void add(Context ctx, String sheet, String user, long personId, ClaimRequest req) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            ctx.json(add(c, sheet, user, personId, req, null));
        }
    }

    /** What a caller adding a claim writes with it, in its transaction, before it is committed. */
    @FunctionalInterface
    interface WithClaim {
        void write(Connection c, long claimId) throws SQLException;
    }

    /**
     * Adds a DRAFT claim on the connection (auto-commit off) by every rule of the claim form, runs
     * {@code with} (when given) on it, then commits and writes CLAIM_ADDED as the form does. A refusal
     * throws before anything is committed; the caller rolls back. Returns the claim as stored.
     */
    static Claim add(Connection c, String sheet, String user, long personId, ClaimRequest req, WithClaim with)
            throws SQLException {
        BigDecimal amount = signedAmount(req);
        String corrects = corrects(req, amount);
        {
            LocalDate date = date(c, sheet, req);
            String person = personName(c, sheet, personId);
            refuseUnlessCorrectable(c, sheet, personId, corrects, amount, null);
            String note = note(req);
            String ref = ref(req);
            String tags = tags(req);
            refuseIfRefUsed(c, sheet, ref, null);
            // A claim belongs to the period holding its due-by (its date plus the terms it gets).
            LocalDate dueBy = SettingsController.dueBy(c, sheet, personId, date);
            refuseIfClosed(c, sheet, dueBy);
            PersonController.refuseIfRetired(c, sheet, personId, date);
            boolean late = PeriodController.softClosedOn(c, sheet, dueBy);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, late_entry, ref, tags, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(date));
                ps.setString(5, note);
                ps.setObject(6, corrects);
                ps.setDate(7, Date.valueOf(dueBy));
                ps.setBoolean(8, late);
                ps.setString(9, ref);
                ps.setString(10, tags);
                ps.setInt(11, SettingsController.termsFor(c, sheet, personId, date));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    long id = keys.getLong(1);
                    writeLog(c, sheet, user, id);
                    recordTags(c, sheet, tags);
                    String[] fields = {"person", person, "amount", amount.toPlainString(), "date", date.toString()};
                    List<String> entries = new ArrayList<>();
                    entries.add(Audit.line("CLAIM_ADDED", sheet, user, withTags(withRef(fields, ref), tags)));
                    if (late) {
                        entries.add(Audit.line("LATE_ENTRY", sheet, user, fields));
                    }
                    if (with != null) {
                        with.write(c, id);
                    }
                    Audit.commit(c, sheet, user, before, entries);
                    return new Claim(id, personId, amount.toPlainString(), date.toString(), note, "DRAFT", null, null, null, false, null, corrects, dueBy.toString(), log(c, sheet, id), null, false, 0, null, late, null, ref, tags, null, find(c, sheet, id).added(), null, false, 0, false, null, null);
                }
            }
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId} with body {"amount", "date", "note"}: saves an edit of a DRAFT. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ClaimRequest req = ctx.bodyAsClass(ClaimRequest.class);
        BigDecimal amount = signedAmount(req);
        String corrects = corrects(req, amount);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate date = date(c, sheet, req);
            String note = note(req);
            String ref = ref(req);
            String tags = tags(req);
            long personId;
            String status;
            String number;
            String settledDue;
            String openedBy;
            boolean stated;
            String statedDue;
            String dueBy;
            int proofs;
            String lockedBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, status, claim_number, settled_due, opened_by, stated, stated_due, claim_date, due_by, proofs, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim");
                    }
                    personId = rs.getLong(1);
                    status = rs.getString(2);
                    number = rs.getString(3);
                    settledDue = money(rs.getBigDecimal(4));
                    openedBy = rs.getString(5);
                    stated = rs.getBoolean(6);
                    statedDue = money(rs.getBigDecimal(7));
                    refuseIfClosed(c, sheet, rs.getDate(9).toLocalDate());
                    dueBy = rs.getDate(9).toLocalDate().toString();
                    proofs = rs.getInt(10);
                    lockedBy = rs.getString(11);
                }
            }
            // Another user's open editor holds the claim.
            refuseIfLockedByOther(c, lockedBy, user);
            // Only a DRAFT may be edited: an OPEN claim is changed by voiding it and adding a new one.
            if (!status.equals("DRAFT")) {
                c.rollback();
                throw new ConflictResponse("a " + status + " claim cannot be edited");
            }
            // A claim with lines has their total as its amount: an edit may not type another.
            if (LineController.hasLines(c, sheet, claimId)
                    && new BigDecimal(find(c, sheet, claimId).amount()).compareTo(amount) != 0) {
                c.rollback();
                throw new ConflictResponse("a claim with lines has their total as its amount");
            }
            // Its due-by (and so its period) stays as fixed at creation, whatever the new date.
            PersonController.refuseIfRetired(c, sheet, personId, date);
            refuseUnlessCorrectable(c, sheet, personId, corrects, amount, claimId);
            refuseIfRefUsed(c, sheet, ref, claimId);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ref = ?, tags = ?, locked_by = NULL, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, amount);
                ps.setDate(2, Date.valueOf(date));
                ps.setString(3, note);
                ps.setObject(4, corrects);
                ps.setString(5, ref);
                ps.setString(6, tags);
                ps.setString(7, user);
                ps.setLong(8, claimId);
                ps.setString(9, sheet);
                ps.executeUpdate();
            }
            recordTags(c, sheet, tags);
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_EDITED", sheet, user, withNumber(number,
                    "person", personName(c, sheet, personId), "amount", amount.toPlainString(),
                    "date", date.toString())));
            ctx.json(new Claim(claimId, personId, amount.toPlainString(), date.toString(), note, status, number,
                    settledDue, openedBy, stated, statedDue, corrects, dueBy, log(c, sheet, claimId), null, false, proofs, null,
                    find(c, sheet, claimId).lateEntry(), find(c, sheet, claimId).reminded(), ref, tags, find(c, sheet, claimId).batch(), find(c, sheet, claimId).added(), find(c, sheet, claimId).reviewDay(), find(c, sheet, claimId).waived(), find(c, sheet, claimId).photos(), find(c, sheet, claimId).held(), find(c, sheet, claimId).reviewAssignee(), find(c, sheet, claimId).pendingDay()));
        }
    }

    /**
     * Edits a DRAFT's amount as the claim form would (keeping its date, note, reference and tags),
     * committed on its own and writing CLAIM_EDITED. Returns false, writing nothing, when the claim
     * is no longer a DRAFT, already has the amount, or the form would refuse the edit.
     */
    static boolean editAmount(String sheet, String user, long claimId, BigDecimal amount) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                long personId;
                String status;
                String number;
                BigDecimal current;
                LocalDate date;
                String corrects;
                String lockedBy;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, status, claim_number, amount, claim_date, due_by, corrects, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            return false;
                        }
                        personId = rs.getLong(1);
                        status = rs.getString(2);
                        number = rs.getString(3);
                        current = rs.getBigDecimal(4);
                        date = rs.getDate(5).toLocalDate();
                        if (!status.equals("DRAFT") || current.compareTo(amount) == 0) {
                            c.rollback();
                            return false;
                        }
                        refuseIfClosed(c, sheet, rs.getDate(6).toLocalDate());
                        corrects = rs.getString(7);
                        lockedBy = rs.getString(8);
                    }
                }
                refuseIfLockedByOther(c, lockedBy, user);
                if (LineController.hasLines(c, sheet, claimId)) {
                    c.rollback();
                    return false; // a claim with lines has their total as its amount
                }
                PersonController.refuseIfRetired(c, sheet, personId, date);
                if (corrects == null && amount.signum() < 0) {
                    c.rollback();
                    return false; // a negative amount needs a claim it corrects
                }
                refuseUnlessCorrectable(c, sheet, personId, corrects, amount, claimId);
                Rollup.Snapshot before = Rollup.take(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setBigDecimal(1, amount);
                    ps.setString(2, user);
                    ps.setLong(3, claimId);
                    ps.setString(4, sheet);
                    ps.executeUpdate();
                }
                Audit.commit(c, sheet, user, before, Audit.line("CLAIM_EDITED", sheet, user, withNumber(number,
                        "person", personName(c, sheet, personId), "amount", amount.toPlainString(),
                        "date", date.toString())));
                return true;
            } catch (HttpResponseException e) {
                c.rollback();
                return false;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lock: the edit button. Locks the claim for the signed-in
     * user's editor until it is saved or cancelled, or the sheet's today changes. Refused (423) while
     * another user's editor holds it, and (409) for a claim that cannot be edited: not a DRAFT, or
     * whose due-by is inside a closed period; a refused edit takes no lock.
     */
    public static void lock(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT status, due_by, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such claim");
                    }
                    String status = rs.getString(1);
                    if (!status.equals("DRAFT")) {
                        c.rollback();
                        throw new ConflictResponse("a " + status + " claim cannot be edited");
                    }
                    refuseIfClosed(c, sheet, rs.getDate(2).toLocalDate());
                    refuseIfLockedByOther(c, rs.getString(3), user);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, user);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            c.commit();
        }
        ctx.json(Map.of("id", claimId, "lockedBy", user));
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/unlock: the cancel button. Releases the signed-in
     * user's lock on the claim; a lock held by anyone else is left as it is.
     */
    public static void unlock(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            ps.setString(3, user);
            ps.executeUpdate();
        }
        ctx.json(Map.of("id", claimId));
    }

    /** Releases every lock on the sheet's claims (the sheet's today changed). */
    static void releaseLocks(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND locked_by IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }

    /** The ids of the sheet's claims locked by the user's open editor. */
    static List<Long> lockedBy(Connection c, String sheet, String user) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE sheet_id = ? AND locked_by = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /** Refuses (423) a claim whose lock is held by a user other than {@code user}. */
    static void refuseIfLockedByOther(Connection c, String lockedBy, String user) throws SQLException {
        if (lockedBy != null && !lockedBy.equals(user)) {
            c.rollback();
            throw new HttpResponseException(HttpStatus.LOCKED.getCode(), "the claim is being edited by " + lockedBy);
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId}/open: a DRAFT claim becomes OPEN. */
    public static void open(Context ctx) throws SQLException {
        changeStatus(ctx, "OPEN", "CLAIM_OPENED", "DRAFT");
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/review: a steward reviews a REVIEW claim, which becomes
     * OPEN and takes its number (CLAIM_REVIEWED, then CLAIM_OPENED). Refused (403) for anyone else.
     */
    public static void review(Context ctx) throws SQLException {
        changeStatus(ctx, "OPEN", "CLAIM_REVIEWED", "REVIEW");
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/delete: a DRAFT claim becomes DELETED (counted nowhere,
     * not edited, opened or voided). Refused (409) for any other status or a closed period.
     */
    public static void delete(Context ctx) throws SQLException {
        changeStatus(ctx, "DELETED", "CLAIM_DELETED", "DRAFT");
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/restore: a DELETED claim becomes a DRAFT again, only on
     * the sheet's today it was deleted (its log's latest DELETED date); refused (409) otherwise.
     */
    public static void restore(Context ctx) throws SQLException {
        changeStatus(ctx, "DRAFT", "CLAIM_RESTORED", "DELETED");
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle: an OPEN claim becomes SETTLED, or PENDING when
     * a clerk settles it while its due is above the clerk limit.
     */
    public static void settle(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        SettleRequest req = ctx.body().isBlank() ? null : ctx.bodyAsClass(SettleRequest.class);
        String onText = req == null || req.on() == null ? "" : req.on().strip();
        SettleAsOf asOf = null;
        if (!onText.isEmpty()) {
            LocalDate on;
            try {
                on = LocalDate.parse(onText);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("type the date to settle as of as yyyy-MM-dd");
            }
            asOf = settleAsOf(sheet, claimId, on);
        }
        ctx.json(changeStatusIn(sheet, user, claimId, "SETTLED", "CLAIM_SETTLED", null, null, false, asOf, "OPEN"));
    }

    /** Body of a settle: the date (yyyy-MM-dd) to settle as of; blank or absent settles as of today. */
    public record SettleRequest(String on) {
    }

    /** A settle as of a date: the date, and the claim's due as it stood at the end of it (null: n/a). */
    record SettleAsOf(LocalDate on, BigDecimal due) {
    }

    /**
     * The claim's due as it stood at the end of {@code on}, worked out as the as-of view does.
     * Refused (409) for a date after the sheet's today, or a claim the sheet did not hold then.
     */
    private static SettleAsOf settleAsOf(String sheet, long claimId, LocalDate on) throws SQLException {
        LocalDate today;
        try (Connection c = Database.dataSource().getConnection()) {
            today = SheetController.today(c, sheet);
        }
        if (on.isAfter(today)) {
            throw new ConflictResponse("a claim cannot be settled as of a date after the sheet's today");
        }
        BigDecimal[] due = new BigDecimal[1];
        boolean held = AsOf.view(sheet, on, (c, rows) -> {
            Claim then;
            try {
                then = find(c, rows, claimId);
            } catch (NotFoundResponse e) {
                return false;
            }
            due[0] = dueNow(c, rows, then);
            return true;
        });
        if (!held) {
            throw new ConflictResponse("the claim did not exist on " + on);
        }
        return new SettleAsOf(on, due[0]);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/approve: a steward other than its opener approves a
     * PENDING claim, which becomes SETTLED with its due frozen as it shows now.
     */
    public static void approve(Context ctx) throws SQLException {
        changeStatus(ctx, "SETTLED", "CLAIM_APPROVED", "PENDING");
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/reject with body {"reason"}: a steward rejects a
     * PENDING claim, which goes back to OPEN (bound again by its last statement if that included it).
     */
    public static void reject(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        RejectRequest req = ctx.bodyAsClass(RejectRequest.class);
        String reason = req == null || req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("a rejection needs a reason");
        }
        ctx.json(changeStatus(sheet, user, claimId, "OPEN", "CLAIM_REJECTED", reason, "PENDING"));
    }

    /** Body of a rejection: why the pending claim was rejected. */
    public record RejectRequest(String reason) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/void: a DRAFT, OPEN or PENDING claim becomes VOID; so
     * does a SETTLED one, by a steward within {@link #VOID_SETTLED_DAYS} days of its settlement (its
     * status log's latest SETTLED date) by the sheet's today. A voided settled claim keeps its
     * number and its frozen figure, which leaves every total; CLAIM_VOIDED then ends reversed=.
     */
    public static void voidClaim(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        VoidRequest req = ctx.body().isBlank() ? null : ctx.bodyAsClass(VoidRequest.class);
        String reason = req == null || req.reason() == null || req.reason().isBlank() ? null : req.reason().strip();
        // While the sheet has void reasons, a void needs one chosen from them.
        List<String> reasons;
        try (Connection c = Database.dataSource().getConnection()) {
            reasons = VoidReasonController.reasons(c, sheet);
        }
        if (reason == null && !reasons.isEmpty()) {
            throw new BadRequestResponse("a void needs a reason from the sheet's list");
        }
        if (reason != null && !reasons.contains(reason)) {
            throw new BadRequestResponse("not a void reason on the sheet's list: " + reason);
        }
        ctx.json(changeStatus(sheet, user, claimId, "VOID", "CLAIM_VOIDED", reason,
                "DRAFT", "OPEN", "PENDING", "REVIEW", "SETTLED"));
    }

    /** Body of a void: the reason chosen from the sheet's list (none while the list is empty). */
    public record VoidRequest(String reason) {
    }

    /**
     * Moves a claim to {@code to} when its status is one of {@code from}; a 409 (writing nothing)
     * otherwise. Returns the claim as it now is.
     */
    private static void changeStatus(Context ctx, String to, String event, String... from) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ctx.json(changeStatus(sheet, user, claimId, to, event, null, from));
    }

    /**
     * POST /api/sheets/{id}/claims/bulk-open with body {"ids": [...]}: opens each selected claim
     * that can be opened, in list order (people in the order they were added, each person's
     * newest claim first), each in its own change with its own number and audit lines; one that
     * cannot is refused and left as it is. Returns the counts and the claims opened.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        Bulk result = bulkChange(sheet, user, ctx.bodyAsClass(BulkRequest.class), "OPEN", "CLAIM_OPENED", "DRAFT");
        ctx.json(new BulkOpened(result.done().size(), result.refused(), result.done()));
    }

    /**
     * POST /api/sheets/{id}/claims/bulk-void with body {"ids": [...], "reason": "..."}: voids each
     * selected claim in list order exactly as the row's void does, each in its own change with its
     * own audit lines; one that cannot be voided is refused and left as it is. While the sheet has
     * void reasons a reason from its list is needed: without one (or with one not on the list)
     * every selected claim is refused and nothing is written. Returns the counts and the claims voided.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        BulkVoidRequest req = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkVoidRequest.class);
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>(req == null || req.ids() == null ? List.of() : req.ids());
        String reason = req == null || req.reason() == null || req.reason().isBlank() ? null : req.reason().strip();
        List<String> reasons;
        try (Connection c = Database.dataSource().getConnection()) {
            reasons = VoidReasonController.reasons(c, sheet);
        }
        if ((reason == null && !reasons.isEmpty()) || (reason != null && !reasons.contains(reason))) {
            ctx.json(new BulkVoided(0, ids.size(), List.of()));
            return;
        }
        List<Long> ordered = inListOrder(sheet, ids);
        int refused = ids.size() - ordered.size(); // ids not on the sheet
        List<Claim> done = new ArrayList<>();
        for (long id : ordered) {
            try {
                done.add(changeStatus(sheet, user, id, "VOID", "CLAIM_VOIDED", reason,
                        "DRAFT", "OPEN", "PENDING", "REVIEW", "SETTLED"));
            } catch (io.javalin.http.HttpResponseException e) {
                refused++;
            }
        }
        ctx.json(new BulkVoided(done.size(), refused, done));
    }

    /** Body of a bulk void: the selected claims and the reason chosen from the sheet's list. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record BulkVoidRequest(List<Long> ids, String reason) {
    }

    /** The result of a bulk void: how many were voided and refused, and the claims voided. */
    public record BulkVoided(int voided, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims/bulk-settle with body {"ids": [...]}: all or nothing. When any
     * selected claim cannot be settled by the signed-in user (any refusal settling it alone would
     * give; going to PENDING is not one), or is not on the sheet, none is settled, every one counts
     * as refused and nothing is written. Otherwise each is settled in list order by exactly the
     * rules of settling one claim, each in its own change with its own audit lines, as the sheet's
     * next batch; then one BATCH_SETTLED line gives the batch's number, its count and the frozen
     * figures of those SETTLED added up. Returns the counts and the claims settled.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        BulkRequest req = ctx.bodyAsClass(BulkRequest.class);
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>(req == null || req.ids() == null ? List.of() : req.ids());
        synchronized (BATCHES) {
            List<Long> ordered = inListOrder(sheet, ids);
            boolean refusedAny = ordered.size() < ids.size();
            for (int i = 0; i < ordered.size() && !refusedAny; i++) {
                try {
                    changeStatusIn(sheet, user, ordered.get(i), "SETTLED", "CLAIM_SETTLED", null, null, true, null, "OPEN");
                } catch (io.javalin.http.HttpResponseException e) {
                    refusedAny = true;
                }
            }
            if (refusedAny || ordered.isEmpty()) {
                int last = lastBatch(sheet);
                ctx.json(new BulkSettled(0, ids.size(), List.of(), last == 0 ? null : last));
                return;
            }
            int batch = lastBatch(sheet) + 1;
            Bulk result = bulkChange(sheet, user, req, batch, "SETTLED", "CLAIM_SETTLED", "OPEN");
            if (!result.done().isEmpty()) {
                try (Connection c = Database.dataSource().getConnection();
                        PreparedStatement ps = c.prepareStatement("UPDATE sheet SET last_batch = ? WHERE id = ?")) {
                    ps.setInt(1, batch);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                BigDecimal total = BigDecimal.ZERO;
                for (Claim done : result.done()) {
                    if ("SETTLED".equals(done.status()) && done.settledDue() != null) {
                        total = total.add(new BigDecimal(done.settledDue()));
                    }
                }
                Audit.record(Audit.line("BATCH_SETTLED", sheet, user, "batch", String.valueOf(batch),
                        "count", String.valueOf(result.done().size()), "total", money(total)));
            }
            int last = lastBatch(sheet);
            ctx.json(new BulkSettled(result.done().size(), result.refused(), result.done(), last == 0 ? null : last));
        }
    }

    /** Serialises the numbering of bulk settle batches. */
    private static final Object BATCHES = new Object();

    /** The number of the sheet's last bulk settle batch (0 when there has been none). */
    private static int lastBatch(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return lastBatch(c, sheet);
        }
    }

    /** The number of the sheet's last bulk settle batch (0 when there has been none). */
    static int lastBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT last_batch FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** The claims a bulk change went through for, and how many it refused. */
    private record Bulk(List<Claim> done, int refused) {
    }

    /**
     * Applies one status change to each selected claim in list order (people in the order they
     * were added, each person's newest claim first), each in its own change; a claim the change
     * refuses, or one not on the sheet, is counted as refused and left as it is.
     */
    private static Bulk bulkChange(String sheet, String user, BulkRequest req, String to, String event,
            String... from) throws SQLException {
        return bulkChange(sheet, user, req, null, to, event, from);
    }

    /** As {@link #bulkChange(String, String, BulkRequest, String, String, String...)}, marking each claim changed with {@code batch} when given. */
    private static Bulk bulkChange(String sheet, String user, BulkRequest req, Integer batch, String to, String event,
            String... from) throws SQLException {
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>(req == null || req.ids() == null ? List.of() : req.ids());
        List<Long> ordered = inListOrder(sheet, ids);
        int refused = ids.size() - ordered.size(); // ids not on the sheet
        List<Claim> done = new ArrayList<>();
        for (long id : ordered) {
            try {
                done.add(changeStatusIn(sheet, user, id, to, event, null, batch, false, null, from));
            } catch (io.javalin.http.HttpResponseException e) {
                refused++;
            }
        }
        return new Bulk(done, refused);
    }

    /** The given claim ids that are on the sheet, in list order (people as added, newest claim first). */
    private static List<Long> inListOrder(String sheet, java.util.Collection<Long> ids) throws SQLException {
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT c.id FROM claim c JOIN person p ON p.id = c.person_id WHERE c.sheet_id = ? ORDER BY p.position, p.id, c.listed DESC, c.id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (ids.contains(rs.getLong(1))) {
                        ordered.add(rs.getLong(1));
                    }
                }
            }
        }
        return ordered;
    }

    /** Body of a bulk action: the ids of the selected items. The guards read every bulk body as this, so other fields are ignored. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record BulkRequest(List<Long> ids) {
    }

    /** The result of a bulk open: how many were opened and refused, and the claims opened. */
    public record BulkOpened(int opened, int refused, List<Claim> claims) {
    }

    /** The result of a bulk settle: how many were settled (or sent to PENDING) and refused, and those claims. */
    public record BulkSettled(int settled, int refused, List<Claim> claims, Integer lastBatch) {
    }

    /**
     * Moves a claim to {@code to} when its status is one of {@code from}; {@code reason} (a
     * rejection's) ends the audit line when given.
     */
    private static Claim changeStatus(String sheet, String user, long claimId, String to, String event,
            String reason, String... from) throws SQLException {
        return changeStatusIn(sheet, user, claimId, to, event, reason, null, false, null, from);
    }

    /**
     * As {@link #changeStatus(String, String, long, String, String, String, String...)}; a bulk
     * settle passes its {@code batch} number, which the claim then shows. A claim rejected back to
     * OPEN loses its batch; any other change keeps it. With {@code checkOnly} the change is only
     * checked: a refusal is thrown as usual, otherwise nothing is written and null is returned.
     */
    private static Claim changeStatusIn(String sheet, String user, long claimId, String to, String event,
            String reason, Integer bulkBatch, boolean checkOnly, SettleAsOf asOf, String... from) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            StatusChange change = changeStatusOn(c, sheet, user, claimId, to, event, reason, bulkBatch, checkOnly, false, asOf, from);
            if (change == null) {
                return null;
            }
            Audit.commit(c, sheet, user, change.before(), change.entries());
            return change.claim();
        }
    }

    /**
     * A status change made on a connection but not yet committed: the snapshot taken before it
     * wrote, the audit records it writes (before its figures), and the claim as it now is.
     */
    record StatusChange(Rollup.Snapshot before, List<String> entries, Claim claim) {
    }

    /**
     * The sheet's maximum of open claims per person: a claim is not opened while its person already
     * has that many OPEN or PENDING claims (none when the setting is blank).
     */
    private static void refuseIfAtMaxOpen(Connection c, String sheet, long person) throws SQLException {
        Integer max = SettingsController.maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ? AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, person);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getLong(1) >= max) {
                    c.rollback();
                    throw new ConflictResponse("the person already has " + max + " open claims, the sheet's maximum");
                }
            }
        }
    }

    /**
     * Opens a DRAFT claim on the connection (auto-commit off) exactly as the open button does,
     * without committing: a refusal throws, and the caller rolls back.
     */
    static StatusChange openOn(Connection c, String sheet, String user, long claimId) throws SQLException {
        return changeStatusOn(c, sheet, user, claimId, "OPEN", "CLAIM_OPENED", null, null, false, false, null, "DRAFT");
    }

    /**
     * The body of {@link #changeStatusIn}, on the caller's connection and left uncommitted. With
     * {@code judgedOnOriginal} (a part-settle's new claim) the four-eyes rules and the proof rule are
     * skipped here: the caller has judged them on the claim it was split from.
     */
    private static StatusChange changeStatusOn(Connection c, String sheet, String user, long claimId, String to,
            String event, String reason, Integer bulkBatch, boolean checkOnly, boolean judgedOnOriginal,
            SettleAsOf asOf, String... from) throws SQLException {
        {
            Claim claim = find(c, sheet, claimId);
            refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            if (!List.of(from).contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot become " + to);
            }
            // The permission matrix: who may open, settle or void a claim (approving stays with stewards).
            String action = event.equals("CLAIM_OPENED") ? "open"
                    : event.equals("CLAIM_SETTLED") ? "settle"
                    : event.equals("CLAIM_VOIDED") ? "void" : null;
            if (action != null && !SettingsController.allowed(c, sheet, user, action)) {
                c.rollback();
                throw new ForbiddenResponse("your role may not " + action + " a claim");
            }
            // A deferred claim cannot be settled until the sheet's today reaches its date.
            if (to.equals("SETTLED") && claim.deferred()) {
                c.rollback();
                throw new ConflictResponse("a deferred claim cannot be settled before " + claim.deferredUntil());
            }
            if (to.equals("SETTLED") && !judgedOnOriginal) {
                refuseUnlessFourEyes(c, sheet, user, claim);
            }
            // A deleted claim is restored only on the sheet's today it was deleted.
            if (claim.status().equals("DELETED")) {
                LocalDate deletedOn = loggedOn(c, sheet, claimId, "DELETED");
                if (deletedOn == null || !deletedOn.equals(SheetController.today(c, sheet))) {
                    c.rollback();
                    throw new ConflictResponse("a deleted claim can be restored only on the day it was deleted");
                }
                // A restored correction may not exceed what remains of the claim it corrects.
                if (claim.corrects() != null) {
                    refuseUnlessCorrectable(c, sheet, claim.personId(), claim.corrects(),
                            new BigDecimal(claim.amount()), claim.id());
                }
            }
            boolean steward = SettingsController.role(c, sheet, user).equals("steward");
            // While its person carries a flag in force, only a steward opens their claim.
            if (to.equals("OPEN") && claim.status().equals("DRAFT") && !steward
                    && PersonController.flagged(c, sheet, claim.personId())) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can open a claim of a flagged person");
            }
            // Only a steward voids a SETTLED claim, and only within days of its settlement.
            boolean reversing = to.equals("VOID") && claim.status().equals("SETTLED");
            if (reversing && !steward) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can void a settled claim");
            }
            if (reversing) {
                LocalDate settledOn = settledOn(c, sheet, claimId);
                LocalDate today = SheetController.today(c, sheet);
                if (settledOn == null || today.isBefore(settledOn)
                        || today.isAfter(settledOn.plusDays(VOID_SETTLED_DAYS))) {
                    c.rollback();
                    throw new ConflictResponse("a settled claim can be voided only within "
                            + VOID_SETTLED_DAYS + " days of its settlement");
                }
            }
            // Only a steward, or the person's approver, approves or rejects a PENDING claim.
            if (claim.status().equals("PENDING") && !to.equals("VOID") && !steward
                    && !user.equals(PersonController.approver(c, sheet, claim.personId()))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can approve or reject a pending claim");
            }
            // Only a steward reviews a REVIEW claim.
            if (claim.status().equals("REVIEW") && !to.equals("VOID") && !steward) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can review a claim");
            }
            // A claim whose due is above the proof threshold in force on its date (its person's grade's
            // when that grade has one then, else the sheet's) is not settled or
            // approved while it has no proof, nor while the sheet's proof kinds are set and it lacks a
            // proof of one of them (a due of n/a is within any threshold).
            if (to.equals("SETTLED") && !judgedOnOriginal) {
                refuseUnlessProven(c, sheet, claim);
            }
            // A claim whose due is above the note threshold in force on its date is not opened while
            // its note is empty (a due of n/a is within any threshold).
            if (to.equals("OPEN") && claim.status().equals("DRAFT")
                    && (claim.note() == null || claim.note().isBlank())) {
                BigDecimal threshold = SettingsController.noteThreshold(c, sheet, LocalDate.parse(claim.date()));
                BigDecimal due = dueNow(c, sheet, claim);
                if (threshold != null && due != null && due.compareTo(threshold) > 0) {
                    c.rollback();
                    throw new ConflictResponse("a claim whose due is above the note threshold needs a note before it is opened");
                }
            }
            // A clerk settles only a claim whose due is at or below the clerk limit in force for it
            // (its person's grade's on the claim's date when one is set, else the sheet's; a due of
            // n/a is within any limit); one above it goes to PENDING for a steward to approve.
            if (to.equals("SETTLED") && claim.status().equals("OPEN") && !steward) {
                BigDecimal limit = SettingsController.clerkLimitFor(c, sheet, claim.personId(), LocalDate.parse(claim.date()));
                BigDecimal due = asOf != null ? asOf.due() : dueNow(c, sheet, claim);
                if (limit != null && due != null && due.compareTo(limit) > 0) {
                    to = "PENDING";
                    event = "CLAIM_PENDING";
                }
            }
            // A period's cap: a claim is not opened while its person already has that many OPEN or
            // PENDING claims in the period its due-by falls in. Lock the person's row so two opens
            // cannot both pass the count.
            if (to.equals("OPEN") && (claim.status().equals("DRAFT") || claim.status().equals("REVIEW"))) {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE id = ? FOR UPDATE")) {
                    ps.setLong(1, claim.personId());
                    ps.executeQuery().close();
                }
                PeriodController.refuseIfCapped(c, sheet, claim.personId(), LocalDate.parse(claim.dueBy()));
                refuseIfAtMaxOpen(c, sheet, claim.personId());
            }
            // A claim whose due is above the review threshold in force on its date goes to REVIEW
            // when opened, unnumbered, until a steward reviews it (a due of n/a is within any threshold).
            if (to.equals("OPEN") && claim.status().equals("DRAFT")) {
                BigDecimal threshold = SettingsController.reviewThreshold(c, sheet, LocalDate.parse(claim.date()));
                BigDecimal due = threshold == null ? null : dueNow(c, sheet, claim);
                if (threshold != null && due != null && due.compareTo(threshold) > 0) {
                    to = "REVIEW";
                    event = "CLAIM_REVIEW";
                }
            }
            if (checkOnly) {
                c.rollback();
                return null;
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Integer batch = bulkBatch != null ? bulkBatch : to.equals("OPEN") ? null : claim.batch();
            boolean reviewed = to.equals("OPEN") && claim.status().equals("REVIEW");
            boolean opening = to.equals("OPEN") && (claim.status().equals("DRAFT") || reviewed);
            // Who opened it: the user who pressed open (a reviewed claim keeps its opener).
            String openedBy = to.equals("REVIEW") || (opening && !reviewed) ? user : claim.openedBy();
            // A claim is numbered when it is settled (or approved): it then takes the next number in
            // its sequence by its due-by; every other change keeps what it has (never reused).
            String number = claim.number();
            boolean numbering = to.equals("SETTLED") && number == null;
            // Settling fixes the claim's due at its grade's rate in force on the claim's date; none
            // when no rate applies.
            // A claim bound by a statement is settled at its bound figure.
            // Its late charge on the sheet's today is frozen in with it.
            // Voiding a settled claim keeps its frozen figure (shown, but counted in no total).
            // Settled as of a date: frozen at its due as it stood at the end of that date.
            BigDecimal settledDue = to.equals("SETTLED") ? (asOf != null ? asOf.due() : dueNow(c, sheet, claim))
                    : reversing && claim.settledDue() != null ? new BigDecimal(claim.settledDue()) : null;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET status = ?, claim_number = ?, settled_due = ?, opened_by = ?, batch = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setString(1, to);
                ps.setObject(2, number);
                ps.setBigDecimal(3, settledDue);
                ps.setString(4, openedBy);
                ps.setObject(5, batch, java.sql.Types.INTEGER);
                ps.setLong(6, claimId);
                ps.setString(7, sheet);
                ps.setString(8, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            if (to.equals("VOID")) {
                // The reason a claim was voided with (null when none was needed).
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET void_reason = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, reason);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            if (numbering) {
                number = nextNumber(c, sheet, LocalDate.parse(claim.dueBy()));
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET claim_number = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, number);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            writeLog(c, sheet, user, claimId);
            List<String> log = log(c, sheet, claimId);
            String[] fields = withNumber(number,
                    "person", personName(c, sheet, claim.personId()), "amount", claim.amount(),
                    "date", claim.date());
            if (to.equals("SETTLED")) {
                // A SETTLED line ends with the due it was fixed at (n/a when the grade had no rate).
                fields = java.util.Arrays.copyOf(fields, fields.length + 2);
                fields[fields.length - 2] = "due";
                fields[fields.length - 1] = settledDue == null ? "n/a" : settledDue.toPlainString();
                if (asOf != null) {
                    // Settled as of a date: the line ends with that date.
                    fields = java.util.Arrays.copyOf(fields, fields.length + 2);
                    fields[fields.length - 2] = "on";
                    fields[fields.length - 1] = asOf.on().toString();
                }
            }
            if (reversing) {
                // A voided settled claim's line ends with the frozen figure it reversed.
                fields = java.util.Arrays.copyOf(fields, fields.length + 2);
                fields[fields.length - 2] = "reversed";
                fields[fields.length - 1] = settledDue == null ? "n/a" : money(settledDue);
            }
            if (reason != null) {
                fields = java.util.Arrays.copyOf(fields, fields.length + 2);
                fields[fields.length - 2] = "reason";
                fields[fields.length - 1] = reason;
            }
            List<String> entries = new ArrayList<>();
            if (reviewed) {
                // A reviewed claim's CLAIM_REVIEWED line (unnumbered), then its CLAIM_OPENED line.
                entries.add(Audit.line(event, sheet, user, "person", personName(c, sheet, claim.personId()),
                        "amount", claim.amount(), "date", claim.date()));
                entries.add(Audit.line("CLAIM_OPENED", sheet, user, fields));
            } else {
                entries.add(Audit.line(event, sheet, user, fields));
            }
            if (to.equals("SETTLED")) {
                entries.addAll(WatchController.notifyLines(c, sheet, user, claim.personId(),
                        personName(c, sheet, claim.personId()), number));
            }
            return new StatusChange(before, entries, new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(), to, number,
                    money(settledDue), openedBy, claim.stated(), claim.statedDue(), claim.corrects(), claim.dueBy(), log,
                    claim.deferredUntil(), claim.deferred() && isOpenStatus(to), claim.proofs(), claim.splitFrom(),
                    claim.lateEntry(), claim.reminded(), claim.ref(), claim.tags(), batch, claim.added(),
                    to.equals("REVIEW") ? SheetController.today(c, sheet).toString() : claim.reviewDay(), claim.waived(), claim.photos(), claim.held(), claim.reviewAssignee(),
                    to.equals("PENDING") ? SheetController.today(c, sheet).toString() : claim.pendingDay()));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/reassign with body {"personId"}: a steward moves a
     * DRAFT, OPEN or PENDING claim to another person on the sheet. It keeps its date; one already numbered takes the next number
     * in its sequence (a claim is otherwise numbered only when settled),
     * loses any statement binding (live again until its new person's next statement) and is listed
     * as the new person's newest claim. Refused (403) for a non-steward; refused (409) for a
     * settled or voided claim, the same person, a due-by inside a closed period, a date after the new
     * person's retirement, or a correction of a claim the new person does not have.
     */
    public static void reassign(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ReassignRequest req = ctx.bodyAsClass(ReassignRequest.class);
        if (req == null || req.personId() == null) {
            throw new BadRequestResponse("choose the person to move the claim to");
        }
        ctx.json(reassignOne(sheet, user, claimId, req.personId(), false));
    }

    /**
     * POST /api/sheets/{id}/claims/bulk-reassign with body {"ids": [...], "personId"}: moves each
     * selected claim in list order (people in the order they were added, each person's newest
     * claim first) to the chosen person by the rules of moving one claim, each in its own change
     * with its own CLAIM_REASSIGNED and rollup lines; one that cannot be moved is refused and left
     * as it is. A selected claim already the chosen person's is moved to the top of their list.
     * Returns the counts and the claims moved, in the order they were moved.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        BulkReassignRequest req = ctx.bodyAsClass(BulkReassignRequest.class);
        if (req == null || req.personId() == null) {
            throw new BadRequestResponse("choose the person to move the claims to");
        }
        List<Long> ids = req.ids() == null ? List.of() : req.ids();
        List<Long> ordered = inListOrder(sheet, ids);
        int refused = new java.util.LinkedHashSet<>(ids).size() - ordered.size();
        List<Claim> done = new ArrayList<>();
        for (long id : ordered) {
            try {
                done.add(reassignOne(sheet, user, id, req.personId(), true));
            } catch (io.javalin.http.HttpResponseException e) {
                refused++;
            }
        }
        ctx.json(new BulkReassigned(done.size(), refused, done));
    }

    /** Body of a bulk reassignment: the selected claims' ids and the person they move to. */
    public record BulkReassignRequest(List<Long> ids, Long personId) {
    }

    /** The result of a bulk reassignment: how many were moved and refused, and the claims moved. */
    public record BulkReassigned(int reassigned, int refused, List<Claim> claims) {
    }

    /**
     * Moves one claim to another person in its own change; {@code sameAllowed} lets a claim
     * already the person's be moved to the top of their list rather than refused.
     */
    private static Claim reassignOne(String sheet, String user, long claimId, long toId, boolean sameAllowed)
            throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!SettingsController.allowed(c, sheet, user, "reassign")) {
                c.rollback();
                throw new ForbiddenResponse("your role may not reassign a claim");
            }
            Claim claim = find(c, sheet, claimId);
            if (!List.of("DRAFT", "OPEN", "PENDING").contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot be reassigned");
            }
            if (claim.personId() == toId && !sameAllowed) {
                c.rollback();
                throw new ConflictResponse("the claim is already this person's");
            }
            String from = personName(c, sheet, claim.personId());
            String to = personName(c, sheet, toId);
            LocalDate date = LocalDate.parse(claim.date());
            refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            PersonController.refuseIfRetired(c, sheet, toId, date);
            // A correction moves with what it corrects unchanged: it still may not exceed what remains.
            refuseUnlessWithinRemaining(c, sheet, claim.corrects(), new BigDecimal(claim.amount()), claim.id());
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET person_id = ?, stated = FALSE, stated_due = NULL, listed = NEXT VALUE FOR claim_listed_seq "
                            + "WHERE id = ? AND sheet_id = ? AND person_id = ? AND status = ?")) {
                ps.setLong(1, toId);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setLong(4, claim.personId());
                ps.setString(5, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            // A numbered claim takes the next number in its sequence; its old one is never reused.
            String number = claim.number();
            if (number != null) {
                number = nextNumber(c, sheet, LocalDate.parse(claim.dueBy()));
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET claim_number = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, number);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            String[] fields = withNumber(number,
                    "person", to, "amount", claim.amount(), "date", claim.date());
            fields = java.util.Arrays.copyOf(fields, fields.length + 4);
            fields[fields.length - 4] = "from";
            fields[fields.length - 3] = from;
            fields[fields.length - 2] = "to";
            fields[fields.length - 1] = to;
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_REASSIGNED", sheet, user, fields));
            return new Claim(claim.id(), toId, claim.amount(), claim.date(), claim.note(), claim.status(),
                    number, claim.settledDue(), claim.openedBy(), false, null, claim.corrects(), claim.dueBy(),
                    claim.log(), claim.deferredUntil(), claim.deferred(), claim.proofs(), claim.splitFrom(),
                    claim.lateEntry(), claim.reminded(), claim.ref(), claim.tags(), claim.batch(), claim.added(), claim.reviewDay(), claim.waived(), claim.photos(), claim.held(), claim.reviewAssignee(), claim.pendingDay());
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/resettle: a steward re-freezes a SETTLED claim at the
     * figure it would have today as an open claim bound by no statement (today's rates, grades,
     * floor and late charge). Its status log gains a SETTLED line and CLAIM_RESETTLED is written,
     * ending old=&lt;previous figure&gt; new=&lt;new figure&gt;. Refused (403) for a non-steward;
     * refused (409) for a claim not SETTLED, or one whose due-by is inside a closed period.
     */
    public static void resettle(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!SettingsController.role(c, sheet, user).equals("steward")) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can re-settle a claim");
            }
            Claim claim = find(c, sheet, claimId);
            if (!claim.status().equals("SETTLED")) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot be re-settled");
            }
            refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            Rollup.Snapshot before = Rollup.take(c, sheet);
            BigDecimal old = dueNow(c, sheet, claim);
            // The figure it would have today as an open claim bound by no statement.
            Claim live = new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(), "OPEN",
                    claim.number(), null, claim.openedBy(), false, null, claim.corrects(), claim.dueBy(), claim.log(), null, false, claim.proofs(), claim.splitFrom(), claim.lateEntry(), claim.reminded(), claim.ref(), claim.tags(), null, claim.added(), claim.reviewDay(), claim.waived(), claim.photos(), claim.held(), claim.reviewAssignee(), claim.pendingDay());
            BigDecimal fresh = liveDue(c, sheet, live);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET settled_due = ? WHERE id = ? AND sheet_id = ? AND status = 'SETTLED'")) {
                ps.setBigDecimal(1, fresh);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            writeLog(c, sheet, user, claimId);
            String[] fields = withNumber(claim.number(),
                    "person", personName(c, sheet, claim.personId()), "amount", claim.amount(),
                    "date", claim.date());
            fields = java.util.Arrays.copyOf(fields, fields.length + 4);
            fields[fields.length - 4] = "old";
            fields[fields.length - 3] = old == null ? "n/a" : money(old);
            fields[fields.length - 2] = "new";
            fields[fields.length - 1] = fresh == null ? "n/a" : money(fresh);
            List<String> entries = new ArrayList<>();
            entries.add(Audit.line("CLAIM_RESETTLED", sheet, user, fields));
            entries.addAll(WatchController.notifyLines(c, sheet, user, claim.personId(),
                    personName(c, sheet, claim.personId()), claim.number()));
            Audit.commit(c, sheet, user, before, entries);
            ctx.json(find(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/redate with body {"date"}: a steward moves an OPEN or
     * PENDING claim to a new date. Its due-by stays as it was fixed and a statement binding stays;
     * so do its period (the one holding its due-by) and its number. CLAIM_REDATED ends
     * old=&lt;old date&gt; new=&lt;new date&gt;. Refused (403) for a non-steward; refused (409) for a
     * claim not OPEN or PENDING, a claim whose due-by is inside a closed period, or a new date after
     * the person's retirement.
     */
    public static void redate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        RedateRequest req = ctx.bodyAsClass(RedateRequest.class);
        LocalDate date = SheetController.parseDate(req == null ? null : req.date());
        ctx.json(redateOne(sheet, user, claimId, date));
    }

    /**
     * POST /api/sheets/{id}/claims/bulk-redate with body {"ids": [...], "date"}: re-dates each
     * selected claim in list order (people in the order they were added, each person's newest
     * claim first) by the rules of re-dating one claim, each in its own change with its own
     * CLAIM_REDATED line; one that cannot be re-dated is refused and left as it is. Refused (400)
     * for a blank or bad date. Returns the counts and the claims re-dated, in the order re-dated.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        BulkRedateRequest req = ctx.bodyAsClass(BulkRedateRequest.class);
        if (req == null || req.date() == null || req.date().isBlank()) {
            throw new BadRequestResponse("choose the date to re-date the claims to");
        }
        LocalDate date = SheetController.parseDate(req.date());
        List<Long> ids = req.ids() == null ? List.of() : req.ids();
        List<Long> ordered = inListOrder(sheet, ids);
        int refused = new java.util.LinkedHashSet<>(ids).size() - ordered.size();
        List<Claim> done = new ArrayList<>();
        for (long id : ordered) {
            try {
                done.add(redateOne(sheet, user, id, date));
            } catch (io.javalin.http.HttpResponseException e) {
                refused++;
            }
        }
        ctx.json(new BulkRedated(done.size(), refused, done));
    }

    /** Body of a bulk re-date: the selected claims' ids and their new date. */
    public record BulkRedateRequest(List<Long> ids, String date) {
    }

    /** The result of a bulk re-date: how many were re-dated and refused, and the claims re-dated. */
    public record BulkRedated(int redated, int refused, List<Claim> claims) {
    }

    /** Re-dates one claim in its own change, by the rules of the row's re-date. */
    private static Claim redateOne(String sheet, String user, long claimId, LocalDate date) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!SettingsController.role(c, sheet, user).equals("steward")) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can re-date a claim");
            }
            Claim claim = find(c, sheet, claimId);
            if (!List.of("OPEN", "PENDING").contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot be re-dated");
            }
            LocalDate old = LocalDate.parse(claim.date());
            // Its due-by, and so its period and number, stay as they were fixed.
            refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            PersonController.refuseIfRetired(c, sheet, claim.personId(), date);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            String number = claim.number();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET claim_date = ?, claim_number = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, number);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                ps.setString(5, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            String[] fields = withNumber(number,
                    "person", personName(c, sheet, claim.personId()), "amount", claim.amount(),
                    "date", date.toString());
            fields = java.util.Arrays.copyOf(fields, fields.length + 4);
            fields[fields.length - 4] = "old";
            fields[fields.length - 3] = old.toString();
            fields[fields.length - 2] = "new";
            fields[fields.length - 1] = date.toString();
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_REDATED", sheet, user, fields));
            return find(c, sheet, claimId);
        }
    }

    /** Body of a re-date: the claim's new date. */
    public record RedateRequest(String date) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/due-by with body {"date"}: a steward sets a DRAFT, OPEN
     * or PENDING claim's due-by directly. The claim then keeps no terms, so a holiday added later
     * does not move it (see {@link HolidayController#refixDueBys}); its overdue, late charge, grace
     * and period follow the set date. CLAIM_DUE_BY_SET names the claim and ends old=&lt;old
     * due-by&gt; new=&lt;new due-by&gt;. Refused (400) for a blank or bad date; (403) for a
     * non-steward; (409) for any other status, or an old or new due-by inside a closed period.
     */
    public static void setDueBy(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        RedateRequest req = ctx.bodyAsClass(RedateRequest.class);
        if (req == null || req.date() == null || req.date().isBlank()) {
            throw new BadRequestResponse("choose the claim's new due-by");
        }
        LocalDate dueBy = SheetController.parseDate(req.date());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!SettingsController.role(c, sheet, user).equals("steward")) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can set a claim's due-by");
            }
            Claim claim = find(c, sheet, claimId);
            if (!List.of("DRAFT", "OPEN", "PENDING").contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim's due-by cannot be set");
            }
            LocalDate old = LocalDate.parse(claim.dueBy());
            refuseIfClosed(c, sheet, old);
            refuseIfClosed(c, sheet, dueBy);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET due_by = ?, terms = NULL WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setDate(1, Date.valueOf(dueBy));
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            String[] fields = withNumber(claim.number(),
                    "person", personName(c, sheet, claim.personId()), "amount", claim.amount(),
                    "date", claim.date());
            fields = java.util.Arrays.copyOf(fields, fields.length + 4);
            fields[fields.length - 4] = "old";
            fields[fields.length - 3] = old.toString();
            fields[fields.length - 2] = "new";
            fields[fields.length - 1] = dueBy.toString();
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_DUE_BY_SET", sheet, user, fields));
            ctx.json(find(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/defer with body {"until"}: defers an OPEN claim until a
     * date after the sheet's today. Refused (400) for a blank or bad date; refused (409) for a claim
     * not OPEN, a date not after today, or a claim whose due-by is inside a closed period.
     */
    public static void defer(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        DeferRequest req = ctx.bodyAsClass(DeferRequest.class);
        if (req == null || req.until() == null || req.until().isBlank()) {
            throw new BadRequestResponse("choose the date to defer the claim until");
        }
        LocalDate until = SheetController.parseDate(req.until());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Claim claim = find(c, sheet, claimId);
            if (!claim.status().equals("OPEN")) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot be deferred");
            }
            refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            if (!until.isAfter(SheetController.today(c, sheet))) {
                c.rollback();
                throw new ConflictResponse("a claim can be deferred only to a date after today");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET deferred_until = ? WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                ps.setDate(1, Date.valueOf(until));
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            String[] fields = withNumber(claim.number(),
                    "person", personName(c, sheet, claim.personId()), "amount", claim.amount(),
                    "date", claim.date());
            fields = java.util.Arrays.copyOf(fields, fields.length + 2);
            fields[fields.length - 2] = "until";
            fields[fields.length - 1] = until.toString();
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_DEFERRED", sheet, user, fields));
            ctx.json(find(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/waive: a steward waives an OPEN or PENDING claim's late
     * charge, and CLAIM_WAIVED naming the claim is written. A waived claim bears no late charge from
     * then on. Refused (403) for anyone else, (409) for any other status or a claim already waived.
     */
    public static void waive(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can waive a late charge");
            }
            Claim claim = find(c, sheet, claimId);
            if (!isOpenStatus(claim.status())) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot be waived");
            }
            if (claim.waived()) {
                c.rollback();
                throw new ConflictResponse("this claim's late charge is already waived");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET waived = TRUE WHERE id = ? AND sheet_id = ? AND status IN ('OPEN', 'PENDING') AND NOT waived")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_WAIVED", sheet, user, claimFields(c, sheet, claimId)));
            ctx.json(find(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/assign-review with body {"user"}: a steward assigns a
     * REVIEW claim to a user, and REVIEW_ASSIGNED naming the claim and ending user=&lt;user&gt; is
     * written. Refused (403) for anyone else, (400) for a blank user, (409) for any other status.
     */
    public static void assignReview(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        AssignReviewRequest req = ctx.bodyAsClass(AssignReviewRequest.class);
        String assignee = req == null || req.user() == null ? "" : req.user().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can assign a review");
            }
            if (assignee.isEmpty()) {
                c.rollback();
                throw new BadRequestResponse("type the user to assign the review to");
            }
            Claim claim = find(c, sheet, claimId);
            if (!claim.status().equals("REVIEW")) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot be assigned for review");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET review_assignee = ? WHERE id = ? AND sheet_id = ? AND status = 'REVIEW'")) {
                ps.setString(1, assignee);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            String[] named = claimFields(c, sheet, claimId);
            String[] fields = java.util.Arrays.copyOf(named, named.length + 2);
            fields[named.length] = "user";
            fields[named.length + 1] = assignee;
            Audit.commit(c, sheet, user, before, Audit.line("REVIEW_ASSIGNED", sheet, user, fields));
            ctx.json(find(c, sheet, claimId));
        }
    }

    /** The body of an assign-review: the user to assign the claim's review to. */
    public record AssignReviewRequest(String user) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/hold: toggles an OPEN or PENDING claim's hold, writing
     * CLAIM_HELD or CLAIM_RELEASED naming the claim. A held claim leaves the live totals exactly as a
     * held person's claims do (one bound by a statement stays in). Refused (409) for any other status.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Claim claim = find(c, sheet, claimId);
            if (!isOpenStatus(claim.status())) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot be held or released");
            }
            boolean held = !claim.held();
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET held = ? WHERE id = ? AND sheet_id = ? AND held = ? AND status IN ('OPEN', 'PENDING')")) {
                ps.setBoolean(1, held);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setBoolean(4, claim.held());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            Audit.commit(c, sheet, user, before,
                    Audit.line(held ? "CLAIM_HELD" : "CLAIM_RELEASED", sheet, user, claimFields(c, sheet, claimId)));
            ctx.json(find(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/remind: reminds an OPEN or PENDING claim, once per
     * sheet-today, and writes REMIND naming the claim. Its reminded date becomes the sheet's today.
     * When the sheet's escalation gap is set and the previous reminder was at least that many days
     * before the sheet's today, ESCALATE naming the claim follows the REMIND line, once per claim.
     * Refused (409) for a claim in any other status, or one already reminded on the sheet's today.
     */
    public static void remind(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Claim claim = find(c, sheet, claimId);
            if (!isOpenStatus(claim.status())) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot be reminded");
            }
            LocalDate today = SheetController.today(c, sheet);
            if (today.toString().equals(claim.reminded())) {
                c.rollback();
                throw new ConflictResponse("this claim was already reminded today");
            }
            // Escalated when the previous reminder was at least the sheet's escalation gap before today,
            // once per claim ever.
            Integer gap = SettingsController.escalateAfter(c, sheet);
            boolean escalate = gap != null && claim.reminded() != null && !escalated(c, sheet, claimId)
                    && java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(claim.reminded()), today) >= gap;
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET reminded_on = ? WHERE id = ? AND sheet_id = ? AND status IN ('OPEN', 'PENDING')"
                            + " AND (reminded_on IS NULL OR reminded_on <> ?)")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setDate(4, Date.valueOf(today));
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            String[] fields = withNumber(claim.number(),
                    "person", personName(c, sheet, claim.personId()), "amount", claim.amount(),
                    "date", claim.date());
            if (escalate) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET escalated = TRUE WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.commit(c, sheet, user, before, java.util.List.of(Audit.line("REMIND", sheet, user, fields),
                        Audit.line("ESCALATE", sheet, user, fields)));
            } else {
                Audit.commit(c, sheet, user, before, Audit.line("REMIND", sheet, user, fields));
            }
            ctx.json(find(c, sheet, claimId));
        }
    }

    /** Whether the claim was ever escalated. */
    private static boolean escalated(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT escalated FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/proof with body {"kind"}: adds a proof of that kind
     * (receipt or photo; receipt when none is given) to a claim, raising its proofs count by one, and
     * writes CLAIM_PROOF_ADDED with proofs=&lt;count&gt;, then kind=&lt;kind&gt; when one was given.
     * Refused (400) for another kind; (409) for a SETTLED or VOID claim, or one whose due-by is inside
     * a closed period.
     */
    public static void addProof(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String body = ctx.body();
        ProofRequest req = body == null || body.isBlank() ? null : ctx.bodyAsClass(ProofRequest.class);
        String chosen = req == null || req.kind() == null || req.kind().isBlank() ? null : req.kind().trim();
        if (chosen != null && !PROOF_KINDS.contains(chosen)) {
            throw new BadRequestResponse("a proof is a receipt or a photo");
        }
        boolean photo = "photo".equals(chosen);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Claim claim = find(c, sheet, claimId);
            if (claim.status().equals("SETTLED") || claim.status().equals("VOID") || claim.status().equals("DELETED")) {
                c.rollback();
                throw new ConflictResponse("a " + claim.status() + " claim cannot gain a proof");
            }
            refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET proofs = proofs + 1, photo_proofs = photo_proofs + ? WHERE id = ? AND sheet_id = ? AND status = ? AND proofs = ?")) {
                ps.setInt(1, photo ? 1 : 0);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, claim.status());
                ps.setInt(5, claim.proofs());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            String[] fields = withNumber(claim.number(),
                    "person", personName(c, sheet, claim.personId()), "amount", claim.amount(),
                    "date", claim.date());
            fields = java.util.Arrays.copyOf(fields, fields.length + (chosen == null ? 2 : 4));
            int at = fields.length - (chosen == null ? 2 : 4);
            fields[at] = "proofs";
            fields[at + 1] = Integer.toString(claim.proofs() + 1);
            if (chosen != null) {
                fields[at + 2] = "kind";
                fields[at + 3] = chosen;
            }
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_PROOF_ADDED", sheet, user, fields));
            ctx.json(find(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/split with body {"amount"}: splits an amount (more than
     * 0.00 and less than the claim's amount) off an OPEN claim. The claim keeps the rest and loses
     * any statement binding; a new OPEN claim with the split-off amount, the same date and note, the
     * no number (it is numbered when settled), opened by the user, with its due-by fixed now from the terms in force on the date
     * and naming the original's number as split-from, is listed as its person's newest claim.
     * Refused (400) for a bad amount; (409) for an amount not between 0.00 and the claim's, a claim
     * not OPEN or deferred, or one whose due-by is inside a closed period; (403) for a user whose role may not
     * open a claim. Writes CLAIM_SPLIT (the original with its remaining amount, ending
     * into= with nothing, as the new claim has no number), then CLAIM_OPENED for the new claim, then the rollup lines.
     */
    public static void split(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        SplitRequest req = ctx.bodyAsClass(SplitRequest.class);
        BigDecimal part = amount(new ClaimRequest(req == null ? null : req.amount(), null, null, null));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SplitChange split = splitOn(c, sheet, user, claimId, part);
            Audit.commit(c, sheet, user, split.before(), split.entries());
            ctx.json(new Split(find(c, sheet, claimId), find(c, sheet, split.createdId())));
        }
    }

    /** The body of {@link #split}, on the caller's connection and left uncommitted: a refusal throws (rolled back). */
    static SplitChange splitOn(Connection c, String sheet, String user, long claimId, BigDecimal part) throws SQLException {
        {
            Claim claim = find(c, sheet, claimId);
            if (!claim.status().equals("OPEN") || claim.deferred()) {
                c.rollback();
                throw new ConflictResponse("only an OPEN claim that is not deferred can be split");
            }
            LocalDate date = LocalDate.parse(claim.date());
            // A split is judged by the original claim alone.
            refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            if (!SettingsController.allowed(c, sheet, user, "open")) {
                c.rollback();
                throw new ForbiddenResponse("your role may not open a claim, so it may not split one");
            }
            BigDecimal whole = new BigDecimal(claim.amount());
            if (part.signum() <= 0 || part.compareTo(whole) >= 0) {
                c.rollback();
                throw new ConflictResponse("the amount split off must be more than 0.00 and less than the claim's");
            }
            BigDecimal rest = whole.subtract(part).setScale(2);
            LocalDate dueBy = SettingsController.dueBy(c, sheet, claim.personId(), date);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL "
                            + "WHERE id = ? AND sheet_id = ? AND status = 'OPEN' AND amount = ?")) {
                ps.setBigDecimal(1, rest);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setBigDecimal(4, whole);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim changed meanwhile");
                }
            }
            // The claim split off is OPEN, so it has no number until it is settled.
            String number = null;
            long newId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, claim_number, opened_by, due_by, split_from, late_entry, tags, terms) "
                            + "VALUES (?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, claim.personId());
                ps.setBigDecimal(3, part);
                ps.setDate(4, Date.valueOf(date));
                ps.setString(5, claim.note());
                ps.setString(6, number);
                ps.setString(7, user);
                ps.setDate(8, Date.valueOf(dueBy));
                ps.setString(9, claim.number());
                // A late entry when its own due-by falls in a soft-closed period.
                ps.setBoolean(10, PeriodController.softClosedOn(c, sheet, dueBy));
                // It carries the original's tags.
                ps.setString(11, claim.tags());
                ps.setInt(12, SettingsController.termsFor(c, sheet, claim.personId(), date));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    newId = keys.getLong(1);
                }
            }
            writeLog(c, sheet, user, newId);
            String person = personName(c, sheet, claim.personId());
            String[] fields = withNumber(claim.number(),
                    "person", person, "amount", rest.toPlainString(), "date", claim.date());
            fields = java.util.Arrays.copyOf(fields, fields.length + 2);
            fields[fields.length - 2] = "into";
            fields[fields.length - 1] = "";
            return new SplitChange(before, List.of(
                    Audit.line("CLAIM_SPLIT", sheet, user, fields),
                    Audit.line("CLAIM_OPENED", sheet, user, withNumber(number,
                            "person", person, "amount", part.toPlainString(), "date", claim.date()))), newId);
        }
    }

    /** Four eyes: the user who opened a claim, or last edited it, may not settle or approve it (403). */
    private static void refuseUnlessFourEyes(Connection c, String sheet, String user, Claim claim) throws SQLException {
        if (user.equals(claim.openedBy())) {
            c.rollback();
            throw new ForbiddenResponse("the user who opened a claim cannot settle it");
        }
        if (user.equals(editedBy(c, sheet, claim.id()))) {
            c.rollback();
            throw new ForbiddenResponse("the user who last edited a claim cannot settle it");
        }
    }

    /**
     * The proof rule (409): a claim whose due is above the proof threshold in force on its date is
     * not settled or approved while it lacks a proof, or one of each of the sheet's proof kinds.
     */
    private static void refuseUnlessProven(Connection c, String sheet, Claim claim) throws SQLException {
        List<String> kinds = SettingsController.proofKinds(c, sheet);
        if (claim.proofs() == 0 || kinds.stream().anyMatch(k -> claim.proofsOf(k) == 0)) {
            BigDecimal threshold = SettingsController.proofThresholdFor(c, sheet, claim.personId(), LocalDate.parse(claim.date()));
            BigDecimal due = dueNow(c, sheet, claim);
            if (threshold != null && due != null && due.compareTo(threshold) > 0) {
                c.rollback();
                throw new ConflictResponse("a claim whose due is above the proof threshold needs a proof of each kind required first");
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle-part with body {"amount"}: splits the amount off
     * an OPEN claim exactly as {@link #split} does, then settles the new claim as the user exactly as
     * {@link #settle} does (PENDING when the clerk limit says so). The four-eyes rules and the proof
     * rule are judged on the original claim. Any refusal of either step refuses the whole action and
     * writes nothing. Writes the split's lines and figures, then the settle's lines and figures.
     */
    public static void settlePart(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        SplitRequest req = ctx.bodyAsClass(SplitRequest.class);
        BigDecimal part = amount(new ClaimRequest(req == null ? null : req.amount(), null, null, null));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Claim claim = find(c, sheet, claimId);
            if (claim.status().equals("OPEN")) {
                refuseUnlessFourEyes(c, sheet, user, claim);
                refuseUnlessProven(c, sheet, claim);
            }
            SplitChange split = splitOn(c, sheet, user, claimId, part);
            StatusChange settle = changeStatusOn(c, sheet, user, split.createdId(), "SETTLED", "CLAIM_SETTLED",
                    null, null, false, true, null, "OPEN");
            Audit.commitGroups(c, sheet, user, List.of(split.before(), settle.before()),
                    List.of(split.entries(), settle.entries()));
            ctx.json(new Split(find(c, sheet, claimId), find(c, sheet, split.createdId())));
        }
    }

    /** A split made on a connection but not yet committed: the snapshot before it, its lines, the new claim's id. */
    record SplitChange(Rollup.Snapshot before, List<String> entries, long createdId) {
    }

    /** Body of a split: the amount split off. */
    public record SplitRequest(String amount) {
    }

    /** The result of a split: the original as it now is, and the new claim. */
    public record Split(Claim original, Claim created) {
    }

    /** Body of a deferral: the date the claim is deferred until. */
    public record DeferRequest(String until) {
    }

    /** Body of a reassignment: the id of the person the claim moves to. */
    public record ReassignRequest(Long personId) {
    }

    /** A 409 (writing nothing) when a claim's due-by {@code date} falls inside a closed period. */
    static void refuseIfClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        if (PeriodController.closedOn(c, sheet, date)) {
            c.rollback();
            throw new ConflictResponse("the claim's due-by is inside a closed period");
        }
    }

    /**
     * Takes the number for a claim dated {@code date} being opened: with period numbering on (its
     * from date set and the sheet's today on or after it) the next in the sequence of the period
     * holding the date, {@code <period name>-<n>}, or {@code X-<n>} when no period holds it;
     * otherwise the next sheet-wide number of the fiscal year (by the sheet's fiscal start month) the
     * date falls in, {@code FY<yyyy>-<n>}.
     */
    static String nextNumber(Connection c, String sheet, LocalDate date) throws SQLException {
        LocalDate from = SettingsController.periodNumberingFrom(c, sheet);
        if (from == null || SheetController.today(c, sheet).isBefore(from)) {
            String fy = fiscalYear(date, SettingsController.fiscalStartMonth(c, sheet));
            return fy + "-" + nextSheetNumber(c, sheet, fy);
        }
        String key = "X";
        String prefix = "X";
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    key = "P" + rs.getLong(1);
                    prefix = rs.getString(2);
                }
            }
        }
        // Lock the sheet's row first so two claims opened at once take distinct numbers.
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET id = id WHERE id = ?")) {
            ps.setString(1, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("no such sheet");
            }
        }
        long n = 1;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT last_n FROM claim_sequence WHERE sheet_id = ? AND seq_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    n = rs.getLong(1) + 1;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_sequence (sheet_id, seq_key, last_n) KEY (sheet_id, seq_key) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setLong(3, n);
            ps.executeUpdate();
        }
        return prefix + "-" + n;
    }

    /** The fiscal year, FY<yyyy>, {@code date} falls in: named by the calendar year its first day is in. */
    static String fiscalYear(LocalDate date, int startMonth) {
        return "FY" + (date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1);
    }

    /**
     * Takes the next number of fiscal year {@code fy} in the sheet-wide sequence its tree shares: one
     * more than the last number given in that fiscal year on any sheet of the tree (the sheet's top
     * ancestor and every sheet below it), each sheet keeping its last one in {@code claim_sequence}
     * under the key {@code FY<yyyy>}. The tree's top sheet's row is locked first, then the sheet's
     * own, so two claims opened at once anywhere in the tree take distinct numbers.
     */
    private static long nextSheetNumber(Connection c, String sheet, String fy) throws SQLException {
        String root = sheet;
        Set<String> seen = new HashSet<>();
        seen.add(sheet);
        for (String at = SettingsController.parent(c, sheet); at != null && seen.add(at);
                at = SettingsController.parent(c, at)) {
            root = at;
        }
        for (String id : root.equals(sheet) ? List.of(sheet) : List.of(root, sheet)) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET id = id WHERE id = ?")) {
                ps.setString(1, id);
                if (ps.executeUpdate() == 0 && id.equals(sheet)) {
                    throw new NotFoundResponse("no such sheet");
                }
            }
        }
        long last = 0;
        Set<String> tree = new HashSet<>();
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>();
        tree.add(root);
        todo.add(root);
        while (!todo.isEmpty()) {
            String id = todo.poll();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last_n FROM claim_sequence WHERE sheet_id = ? AND seq_key = ?")) {
                ps.setString(1, id);
                ps.setString(2, fy);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = Math.max(last, rs.getLong(1));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (tree.add(rs.getString(1))) {
                            todo.add(rs.getString(1));
                        }
                    }
                }
            }
        }
        long n = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_sequence (sheet_id, seq_key, last_n) KEY (sheet_id, seq_key) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, fy);
            ps.setLong(3, n);
            ps.executeUpdate();
        }
        return n;
    }

    /**
     * A claim's due as it shows now: the figure fixed when it was settled, otherwise the due its
     * last statement bound it to (as shown then, late charge included), otherwise its amount times
     * its grade's rate in force on its date, raised to the sheet's floor in force on its date, plus
     * the late charge on that floored figure; null (n/a) when there is none.
     */
    public static BigDecimal dueNow(Connection c, String sheet, Claim claim) throws SQLException {
        if ((claim.status().equals("SETTLED") || claim.status().equals("VOID")) && claim.settledDue() != null) {
            return new BigDecimal(claim.settledDue());
        }
        return liveDue(c, sheet, claim);
    }

    /**
     * A claim's live due: the due its statement bound it to while bound, otherwise its rate figure
     * raised to the sheet's floor in force on its date, plus the late charge on that floored figure. A correction has neither floor nor late charge.
     */
    private static BigDecimal liveDue(Connection c, String sheet, Claim claim) throws SQLException {
        return liveDue(c, sheet, claim, null);
    }

    /**
     * A claim's live due as it would show with {@code pct} as its grade's rate on its date (null: the
     * rate in force). A bound claim keeps its bound figure.
     */
    static BigDecimal liveDueAtRate(Connection c, String sheet, Claim claim, BigDecimal pct) throws SQLException {
        return liveDue(c, sheet, claim, pct);
    }

    private static BigDecimal liveDue(Connection c, String sheet, Claim claim, BigDecimal ratePct) throws SQLException {
        // A statement binds the due as shown, late charge and floor included: while bound, the
        // claim shows that figure, whatever the sheet's today, rates or settings become.
        if (claim.stated()) {
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        // The floor applies to the rate figure first; the late charge is worked out on the floored figure.
        BigDecimal figure = rateDue(c, sheet, claim, ratePct);
        if (figure != null && !claim.isCorrection()) {
            BigDecimal floor = SettingsController.floor(c, sheet, LocalDate.parse(claim.date()));
            if (figure.compareTo(floor) < 0) {
                figure = floor;
            }
        }
        return withLateCharge(c, sheet, claim, figure);
    }

    /**
     * {@code figure} plus the late charge of an overdue claim: for every full 30 days past its due-by
     * (fixed when it was created) plus its grade's grace days on the sheet's today, the sheet's late percent in force on that
     * boundary date (due-by plus grace plus 30, 60, 90 ... days) of the figure plus the charges of the
     * boundaries before it (compounding), rounded to cents by the claim's rounding, the charges added up (a boundary at 0.00 adds nothing); the figure as it is when
     * there is none (null stays null).
     */
    private static BigDecimal withLateCharge(Connection c, String sheet, Claim claim, BigDecimal figure)
            throws SQLException {
        // A correction bears no late charge.
        // A waived claim bears none from then on.
        if (figure == null || !isOpen(claim) || claim.deferred() || claim.isCorrection() || claim.waived()) {
            return figure;
        }
        LocalDate dueBy = graceEnd(c, sheet, claim);
        long days = java.time.temporal.ChronoUnit.DAYS.between(dueBy, SheetController.today(c, sheet));
        long periods = days > 0 ? days / 30 : 0;
        if (periods == 0) {
            return figure;
        }
        // Each full 30 days overdue charges the late percent in force on that boundary date.
        java.math.RoundingMode mode = rounding(c, sheet, claim);
        BigDecimal charge = BigDecimal.ZERO.setScale(2);
        for (long k = 1; k <= periods; k++) {
            BigDecimal pct = SettingsController.latePct(c, sheet, dueBy.plusDays(30 * k));
            if (pct.signum() == 0) {
                continue;
            }
            // Compounding: the percent applies to the figure plus the charges before it.
            charge = charge.add(due(figure.add(charge), pct, mode));
        }
        return figure.add(charge);
    }

    /** The date a claim is counted overdue from: its due-by plus its grade's grace (see {@link SettingsController#graceEnd}). */
    static LocalDate graceEnd(Connection c, String sheet, Claim claim) throws SQLException {
        return SettingsController.graceEnd(c, sheet, claim.personId(), LocalDate.parse(claim.date()),
                LocalDate.parse(claim.dueBy()));
    }

    /** Whether a claim is open: OPEN, or PENDING (awaiting a steward's approval). */
    static boolean isOpen(Claim claim) {
        return isOpenStatus(claim.status());
    }

    private static boolean isOpenStatus(String status) {
        return status.equals("OPEN") || status.equals("PENDING");
    }

    private static String deferredUntil(Date until) {
        return until == null ? null : until.toLocalDate().toString();
    }

    /**
     * Whether a claim is deferred now: open (or settled), with a deferred-until date after the
     * sheet's today, and not bound by a statement. A bound claim stays in the totals and can be
     * settled; its deferral takes effect only once the binding ends (the statement is cancelled, or
     * the next one leaves it unbound), and then leaves it out of the totals even if settled.
     */
    private static boolean deferred(String status, Date until, boolean stated, LocalDate today) {
        return (isOpenStatus(status) || status.equals("SETTLED")) && !stated && until != null && today.isBefore(until.toLocalDate());
    }

    /** A live claim's rate figure (before late charge and floor); null (n/a) when there is none. */
    private static BigDecimal rateDue(Connection c, String sheet, Claim claim, BigDecimal ratePct) throws SQLException {
        BigDecimal pct = ratePct != null ? ratePct
                : RateController.forClaim(c, sheet, claim.personId(), LocalDate.parse(claim.date()), claim.added());
        return pct == null ? null : due(new BigDecimal(claim.amount()), pct, rounding(c, sheet, claim));
    }

    /** An amount times a percent, divided by 100, rounded to cents by {@code mode}. */
    private static BigDecimal due(BigDecimal amount, BigDecimal pct, java.math.RoundingMode mode) {
        return amount.multiply(pct).divide(BigDecimal.valueOf(100)).setScale(2, mode);
    }

    /**
     * How a claim's live figures round: by the sheet's rounding mode in force on its date when one
     * is; with none, half up when its date is before the sheet's policy date, half to even on or
     * after it. A correction rounds by the date of the claim it corrects.
     */
    static java.math.RoundingMode rounding(Connection c, String sheet, Claim claim) throws SQLException {
        LocalDate date = LocalDate.parse(claim.date());
        if (claim.corrects() != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT claim_date FROM claim WHERE sheet_id = ? AND claim_number = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, claim.corrects());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        date = rs.getDate(1).toLocalDate();
                    }
                }
            }
        }
        String mode = SettingsController.rounding(c, sheet, date);
        if ("half-up".equals(mode)) {
            return java.math.RoundingMode.HALF_UP;
        }
        if ("half-even".equals(mode)) {
            return java.math.RoundingMode.HALF_EVEN;
        }
        return date.isBefore(SettingsController.policyDate(c, sheet))
                ? java.math.RoundingMode.HALF_UP : java.math.RoundingMode.HALF_EVEN;
    }

    /** A stored amount with two decimals, or null. */
    static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }

    /** The audit fields, with number=&lt;number&gt; at the end when the claim has one. */
    private static String[] withNumber(String number, String... fields) {
        if (number == null) {
            return fields;
        }
        String[] out = java.util.Arrays.copyOf(fields, fields.length + 2);
        out[fields.length] = "number";
        out[fields.length + 1] = number;
        return out;
    }

    /** The audit fields naming a claim, as every claim line has them; a 404 when there is no such claim. */
    static String[] claimFields(Connection c, String sheet, long claimId) throws SQLException {
        Claim claim = find(c, sheet, claimId);
        return withNumber(claim.number(),
                "person", personName(c, sheet, claim.personId()), "amount", claim.amount(),
                "date", claim.date());
    }

    /** The user who last saved an edit of a claim, or null when it was never edited. */
    private static String editedBy(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT edited_by FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** One claim on the sheet; a 404 when there is no such claim. */
    static Claim find(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, amount, claim_date, note, status, claim_number, settled_due, opened_by, stated, stated_due, corrects, due_by, deferred_until, proofs, split_from, late_entry, reminded_on, ref, tags, batch, added_seq, "
                + "(SELECT l.log_date FROM claim_log l WHERE l.sheet_id = claim.sheet_id AND l.claim_id = claim.id AND l.status = 'REVIEW' ORDER BY l.id DESC LIMIT 1), waived, photo_proofs, held, review_assignee, (SELECT l.log_date FROM claim_log l WHERE l.sheet_id = claim.sheet_id AND l.claim_id = claim.id AND l.status = 'PENDING' ORDER BY l.id DESC LIMIT 1) FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim");
                }
                return new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                        rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                        rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                        rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                        rs.getDate(13).toLocalDate().toString(), log(c, sheet, claimId),
                        deferredUntil(rs.getDate(14)), deferred(rs.getString(6), rs.getDate(14), rs.getBoolean(10), SheetController.today(c, sheet)), rs.getInt(15), rs.getString(16), rs.getBoolean(17), deferredUntil(rs.getDate(18)), rs.getString(19), rs.getString(20), (Integer) rs.getObject(21), rs.getLong(22), deferredUntil(rs.getDate(23)), rs.getBoolean(24), rs.getInt(25), rs.getBoolean(26), rs.getString(27), deferredUntil(rs.getDate(28)));
            }
        }
    }

    /** Every claim on a sheet by person id, each person's newest first. */
    public static Map<Long, List<Claim>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Claim>> out = new HashMap<>();
        Map<Long, List<String>> logs = logsBySheet(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, amount, claim_date, note, status, claim_number, settled_due, opened_by, stated, stated_due, corrects, due_by, deferred_until, proofs, split_from, late_entry, reminded_on, ref, tags, batch, added_seq, "
                + "(SELECT l.log_date FROM claim_log l WHERE l.sheet_id = claim.sheet_id AND l.claim_id = claim.id AND l.status = 'REVIEW' ORDER BY l.id DESC LIMIT 1), waived, photo_proofs, held, review_assignee, (SELECT l.log_date FROM claim_log l WHERE l.sheet_id = claim.sheet_id AND l.claim_id = claim.id AND l.status = 'PENDING' ORDER BY l.id DESC LIMIT 1) FROM claim WHERE sheet_id = ? ORDER BY listed DESC, id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Claim claim = new Claim(rs.getLong(1), rs.getLong(2),
                            rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                        rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                        rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                        rs.getDate(13).toLocalDate().toString(), logs.getOrDefault(rs.getLong(1), List.of()),
                        deferredUntil(rs.getDate(14)), deferred(rs.getString(6), rs.getDate(14), rs.getBoolean(10), today), rs.getInt(15), rs.getString(16), rs.getBoolean(17), deferredUntil(rs.getDate(18)), rs.getString(19), rs.getString(20), (Integer) rs.getObject(21), rs.getLong(22), deferredUntil(rs.getDate(23)), rs.getBoolean(24), rs.getInt(25), rs.getBoolean(26), rs.getString(27), deferredUntil(rs.getDate(28)));
                    out.computeIfAbsent(claim.personId(), k -> new ArrayList<>()).add(claim);
                }
            }
        }
        return out;
    }

    /**
     * Writes a claim's status log line for the status it has now: the user, the sheet's today and
     * its due as computed now (null for n/a). Part of the change's own transaction.
     */
    static void writeLog(Connection c, String sheet, String user, long claimId) throws SQLException {
        Claim claim = find(c, sheet, claimId);
        BigDecimal due = dueNow(c, sheet, claim);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, claim.status());
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.setBigDecimal(6, due);
            ps.executeUpdate();
        }
    }

    /** How many days after its settlement a steward may still void a settled claim. */
    static final int VOID_SETTLED_DAYS = 7;

    /** The date of a claim's latest SETTLED status log line, or null when it has none. */
    private static LocalDate settledOn(Connection c, String sheet, long claimId) throws SQLException {
        return loggedOn(c, sheet, claimId, "SETTLED");
    }

    /** The date of a claim's latest status log line for {@code status}, or null when it has none. */
    private static LocalDate loggedOn(Connection c, String sheet, long claimId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT log_date FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = ? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** A claim's status log, oldest first: {@code <STATUS> by <user> on <date> due=<due>}. */
    private static List<String> log(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, log_date, due FROM claim_log WHERE sheet_id = ? AND claim_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            return logs(ps).getOrDefault(claimId, List.of());
        }
    }

    /** Every claim's status log on a sheet, by claim id, each oldest first. */
    private static Map<Long, List<String>> logsBySheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, log_date, due FROM claim_log WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            return logs(ps);
        }
    }

    private static Map<Long, List<String>> logs(PreparedStatement ps) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String due = money(rs.getBigDecimal(5));
                out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " by "
                        + rs.getString(3) + " on " + rs.getDate(4).toLocalDate() + " due=" + (due == null ? "n/a" : due));
            }
        }
        return out;
    }

    /** The name of a person on the sheet; a 404 when there is no such person. */
    static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** A number with up to two decimals, 0.00 or more, scaled to two decimals; or a 400. */
    static BigDecimal amount(ClaimRequest req) {
        String text = req == null || req.amount() == null ? "" : req.amount().trim();
        if (!AMOUNT.matcher(text).matches()) {
            throw new BadRequestResponse("amount must be a number 0.00 or more with up to two decimals");
        }
        return new BigDecimal(text).setScale(2);
    }

    /**
     * A number with up to two decimals, scaled to two decimals, which may be negative (a
     * correction); or a 400.
     */
    static BigDecimal signedAmount(ClaimRequest req) {
        String text = req == null || req.amount() == null ? "" : req.amount().trim();
        if (!SIGNED_AMOUNT.matcher(text).matches()) {
            throw new BadRequestResponse("amount must be a number with up to two decimals");
        }
        return new BigDecimal(text).setScale(2);
    }

    /**
     * The number of the claim a correction corrects: required (a 400 when blank) for a negative
     * amount, and refused (a 400) for any other.
     */
    static String corrects(ClaimRequest req, BigDecimal amount) {
        String text = req.corrects() == null ? "" : req.corrects().trim();
        boolean correction = amount.signum() < 0;
        if (text.isEmpty()) {
            if (correction) {
                throw new BadRequestResponse("a negative amount must name the settled claim it corrects");
            }
            return null;
        }
        if (!correction) {
            throw new BadRequestResponse("only a negative amount corrects a claim");
        }
        if (!NUMBER.matcher(text).matches()) {
            throw new BadRequestResponse("corrects must be a claim number");
        }
        return text;
    }

    /**
     * A 409 (writing nothing) when {@code corrects} is given but is not the number of a SETTLED
     * claim of the same person on the sheet, or when the correction's {@code amount} exceeds what
     * remains of it: its amount less the corrections already made against it (VOID and DELETED ones,
     * and the claim {@code self} being saved, left out).
     */
    private static void refuseUnlessCorrectable(Connection c, String sheet, long personId, String corrects,
            BigDecimal amount, Long self) throws SQLException {
        refuseUnlessCorrectable(c, sheet, personId, corrects);
        refuseUnlessWithinRemaining(c, sheet, corrects, amount, self);
    }

    /** Refuses a correction of {@code corrects} by {@code amount} beyond what remains of it, the claim {@code self} aside. */
    private static void refuseUnlessWithinRemaining(Connection c, String sheet, String corrects, BigDecimal amount,
            Long self) throws SQLException {
        if (corrects == null) {
            return;
        }
        BigDecimal target;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount FROM claim WHERE sheet_id = ? AND claim_number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setString(2, corrects);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return; // what it corrects is no longer settled: nothing remains to exceed
                }
                target = rs.getBigDecimal(1);
            }
        }
        BigDecimal corrected;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(-amount), 0) FROM claim WHERE sheet_id = ? AND corrects = ? "
                        + "AND status NOT IN ('VOID', 'DELETED') AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, corrects);
            ps.setLong(3, self == null ? -1 : self);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                corrected = rs.getBigDecimal(1);
            }
        }
        BigDecimal remaining = target.subtract(corrected);
        if (amount.negate().compareTo(remaining) > 0) {
            c.rollback();
            throw new ConflictResponse("a correction of " + corrects + " may not exceed what remains of it ("
                    + money(remaining) + ")");
        }
    }

    private static void refuseUnlessCorrectable(Connection c, String sheet, long personId, String corrects)
            throws SQLException {
        if (corrects == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, corrects);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    c.rollback();
                    throw new ConflictResponse("claim " + corrects + " is not a settled claim of this person");
                }
            }
        }
    }

    /** The date given, or when blank the sheet's entry date while set, else its today (404 when the sheet was never loaded). */
    private static LocalDate date(Connection c, String sheet, ClaimRequest req) throws SQLException {
        LocalDate fallback = SettingsController.claimDefaultDate(c, sheet);
        return req.date() == null || req.date().isBlank() ? fallback : SheetController.parseDate(req.date());
    }

    private static String note(ClaimRequest req) {
        return req.note() == null ? "" : req.note().strip();
    }

    /** The external reference given, surrounding spaces removed; null when blank (no reference). */
    static String ref(ClaimRequest req) {
        return req.ref() == null || req.ref().isBlank() ? null : req.ref().strip();
    }

    /** The key a reference is compared by on the sheet: without regard to case. */
    static String refKey(String ref) {
        return ref.toLowerCase(java.util.Locale.ROOT);
    }

    /** Refuses (409) a reference already used on the sheet by a claim other than {@code except}. */
    static void refuseIfRefUsed(Connection c, String sheet, String ref, Long except) throws SQLException {
        if (ref == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT ref FROM claim WHERE sheet_id = ? AND ref IS NOT NULL AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, except == null ? -1 : except);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (refKey(rs.getString(1)).equals(refKey(ref))) {
                        c.rollback();
                        throw new ConflictResponse("the reference " + ref + " is already used on the sheet");
                    }
                }
            }
        }
    }

    /**
     * The tags given, a comma separated text: each trimmed and lower-cased, blanks and repeats
     * dropped, sorted and joined by commas ("a,b"); null when none.
     */
    static String tags(ClaimRequest req) {
        return normalTags(req.tags());
    }

    /**
     * A comma separated text of tags: each trimmed and lower-cased, blanks and repeats dropped,
     * sorted and joined by commas ("a,b"); null when none.
     */
    static String normalTags(String given) {
        if (given == null) {
            return null;
        }
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (String t : given.split(",")) {
            String tag = t.strip().toLowerCase(java.util.Locale.ROOT);
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        return out.isEmpty() ? null : String.join(",", out);
    }

    /** Records each of a claim's tags (as {@link #tags} gives them) as used on the sheet. */
    static void recordTags(Connection c, String sheet, String tags) throws SQLException {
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

    /** Every tag ever used on the sheet, sorted. */
    public static List<String> tagsBySheet(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT tag FROM sheet_tag WHERE sheet_id = ? ORDER BY tag")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** CLAIM_ADDED's fields, with tags=<comma separated, sorted> at the end when any were given. */
    static String[] withTags(String[] fields, String tags) {
        if (tags == null) {
            return fields;
        }
        String[] out = java.util.Arrays.copyOf(fields, fields.length + 2);
        out[fields.length] = "tags";
        out[fields.length + 1] = tags;
        return out;
    }

    /** CLAIM_ADDED's fields, with ref=<reference> at the end when one was given. */
    static String[] withRef(String[] fields, String ref) {
        if (ref == null) {
            return fields;
        }
        String[] out = java.util.Arrays.copyOf(fields, fields.length + 2);
        out[fields.length] = "ref";
        out[fields.length + 1] = ref;
        return out;
    }

    /** Body of an add or an edit. */
    public record ClaimRequest(String amount, String date, String note, String corrects, String ref, String tags) {

        public ClaimRequest(String amount, String date, String note, String corrects) {
            this(amount, date, note, corrects, null, null);
        }

        public ClaimRequest(String amount, String date, String note, String corrects, String ref) {
            this(amount, date, note, corrects, ref, null);
        }
    }

    /** The kinds a proof may be, in order. */
    static final List<String> PROOF_KINDS = List.of("receipt", "photo");

    /** Body of a proof added: its kind (receipt or photo), null or blank for receipt. */
    public record ProofRequest(String kind) {
    }

    /**
     * A claim as the screen shows it: the amount with two decimals, the date as yyyy-MM-dd, and
     * its number on the sheet (null for a draft, and for a claim voided while a draft), and the due fixed when it was
     * settled (null unless settled while its grade had a rate), and the user who opened it (null
     * when never opened), and whether its person's last statement bound it (stated) with the due
     * it was bound to (null when it had none), and for a correction (a negative amount) the
     * number of the settled claim it corrects (null otherwise), and its due-by (yyyy-MM-dd), fixed
     * when it was created from the terms in force on the day it was created (the sheet's today then), and its
     * status log, oldest first (see {@link #log}), and how many proofs it has, and for a claim split
     * off another the original's number (null otherwise), and whether it was added while its period
     * was soft-closed (a late entry), and the last day (yyyy-MM-dd) a reminder was written for it
     * (null when never reminded), and its tags, sorted and joined by commas (null when none), and
     * whether it is held (see {@link #hold}), and the user its review was last assigned to (null when
     * never; see {@link #assignReview}), and the sheet's today when it last went to PENDING (null when
     * never).
     */
    public record Claim(long id, long personId, String amount, String date, String note, String status,
            String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
            String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs, String splitFrom,
            boolean lateEntry, String reminded, String ref, String tags, Integer batch, long added, String reviewDay,
            boolean waived, int photos, boolean held, String reviewAssignee, String pendingDay) {

        /** How many of its proofs are receipts: those that are not photos. */
        public int receipts() {
            return proofs - photos;
        }

        /** How many proofs of {@code kind} (receipt or photo) it has. */
        public int proofsOf(String kind) {
            return kind.equals("photo") ? photos : receipts();
        }

        /** Whether this is a correction: a negative amount, due with no floor and no late charge. */
        public boolean isCorrection() {
            return amount.startsWith("-");
        }
    }
}
