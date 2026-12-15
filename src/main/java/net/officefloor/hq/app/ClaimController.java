package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's claims: an amount (required, a number with up to two decimals), a date
 * (blank takes the sheet's entry date while it is set, else the sheet's today) and a note (may be empty). Listed newest first. A claim has a
 * status: it starts DRAFT, is opened (OPEN) and then settled (SETTLED); a DRAFT or OPEN claim can be
 * voided (VOID), and a steward may void a SETTLED claim within 7 days of its settlement (its frozen
 * figure leaves every total; CLAIM_VOIDED ends reversed=<that figure>). VOID is final. Settling (or approving) a claim gives it the next number (FY<yyyy>-<n>, restarting each fiscal year) of its tree's shared sheet-wide sequence (no
 * gaps, never reused), or while period numbering is on the next number in its period; a DRAFT, OPEN, PENDING or REVIEW claim has no number (one numbered before keeps it) and a voided claim keeps its. Only a DRAFT claim can be
 * edited (409 otherwise); to change an open claim, void it and add a new one. Opening records who opened it,
 * and that user cannot settle it (four eyes). A clerk cannot settle a claim whose due is above
 * the sheet's clerk limit: their settle leaves it PENDING (CLAIM_PENDING) instead; a steward settles
 * it outright. A steward other than its opener approves a PENDING claim (SETTLED, its due frozen
 * then, CLAIM_APPROVED) or rejects it with a reason (back to OPEN, CLAIM_REJECTED). A PENDING claim
 * is otherwise handled like an OPEN one (counts, goes overdue, can be voided), except that it is not
 * bound by its person's statement: it carries its live figure. A claim due by a date inside a closed period
 * cannot be added, edited, opened, settled, approved, rejected, voided or
 * re-settled (409). A DRAFT claim can be deleted (DELETED, CLAIM_DELETED): it counts nowhere and can
 * only be restored to DRAFT (CLAIM_RESTORED), on the sheet's today it was deleted. A steward may re-settle a SETTLED claim, freezing its due again (see resettle).
 * A claim whose live due is above the review threshold in force on its date goes to REVIEW when
 * opened (CLAIM_REVIEW, unnumbered, recording its opener); a steward's review makes it OPEN
 * (CLAIM_REVIEWED, then CLAIM_OPENED). A REVIEW claim counts in no total, cannot be
 * edited, settled or split, and can be voided. A bulk open counts it as opened.
 *
 * <p>A claim with a negative amount is a correction: it is allowed only when the form names, by
 * number (corrects), a SETTLED claim of the same person; otherwise it is refused (400 when no number
 * is given, 409 when the number names no settled claim of the person). Only a correction names a
 * claim it corrects. A correction's due is its amount times the rate, rounded like any claim, with
 * no floor and no late charge. It is numbered, opened and settled like any claim and counts in every
 * total.
 *
 * <p>A claim may carry an external reference (trimmed; blank is none), unique on the sheet without
 * regard to case: an add or edit naming one another claim of the sheet holds is refused (409).
 * CLAIM_ADDED ends ref=<reference> when the claim has one.
 *
 * <p>A claim may carry tags: given as comma separated text, each tag trimmed and lower-cased, repeats
 * dropped, kept sorted. They change with an edit (so only while the claim can be edited); a claim
 * split off another carries the original's. Every tag ever given on a sheet is kept in sheet_tag.
 * CLAIM_ADDED ends tags=<tags, comma separated, sorted> when any were given.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");

    private ClaimController() {
    }

    record ClaimInput(String amount, String date, String note, String corrects, String ref, String tags) {

        ClaimInput(String amount, String date, String note, String corrects) {
            this(amount, date, note, corrects, null, null);
        }

        ClaimInput(String amount, String date, String note, String corrects, String ref) {
            this(amount, date, note, corrects, ref, null);
        }
    }

    /**
     * A claim as the client sees it: amount with two decimals, date yyyy-mm-dd. settledDue is the due
     * fixed when the claim was settled (null when not settled, or settled with no rate). openedBy is
     * the user who opened it (null when never opened). stated is whether the claim is bound to the
     * figure it had at its person's last statement, statedDue that figure (null when it had none).
     * statedNa is whether that statement bound it to n/a (the rate that would apply had ended).
     * corrects is the number of the settled claim a correction corrects (null for an ordinary claim).
     * dueBy is the date it is due by, fixed when the claim was created (see SettingController.dueBy).
     * log is its status log, oldest first. deferredUntil is the date an OPEN claim is deferred until
     * (yyyy-mm-dd; null when it never was, or its status has changed since other than to VOID, which keeps
     * it): it is deferred while it is OPEN and that
     * date is after the sheet's today. proofs is its proofs count (see addProof). added is the
     * sequence number it took when it was added: a forward-only rate applies to it only when saved
     * before it (see RateController.Row). reviewOn is its review day: the sheet's today when it last went
     * to REVIEW (yyyy-mm-dd; null when it never did). waived is whether a steward waived its late charge
     * (see waive): it bears none from then on. proofPhotos is how many of its proofs are photos; the rest
     * are receipts. held is whether the claim itself is on hold (see hold). reviewAssigned is the user a
     * steward assigned its review to (see assignReview; null when never assigned). pendingOn is its
     * pending day: the sheet's today when it last went to PENDING (yyyy-mm-dd; null when it never did).
     */
    record Claim(long id, long personId, String amount, String date, String note, String status, String number,
            String settledDue, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
            List<LogLine> log, boolean statedNa, String deferredUntil, int proofs, String splitFrom,
            String lockedBy, boolean lateEntry, String reminded, String ref, List<String> tags, String voidReason,
            List<Comment> comments, Integer batch, List<Line> lines, long added, String reviewOn, boolean waived, int proofPhotos, boolean held, List<Share> shares, String reviewAssigned, String pendingOn) {
    }

    /** A share of a claim held by another person of the sheet: the holder's id and name, and the share percent (two decimals). */
    record Share(long personId, String name, String share) {
    }

    record ShareInput(String personId, String share) {
    }

    /** A share percent: up to three whole digits and up to two decimals. */
    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");

    /** The statuses a claim cannot be shared in. */
    private static final List<String> UNSHARABLE = List.of("SETTLED", "VOID", "DELETED");

    /** A line of a DRAFT claim: its label, quantity (at least 1) and unit amount (two decimals). */
    record Line(String label, int qty, String unit) {
    }

    record LineInput(String label, String qty, String unit) {
    }

    /** A line's quantity: a whole number, at least 1. */
    private static final Pattern QTY = Pattern.compile("[0-9]{1,6}");

    /** A line's unit amount: a number, not below zero, with up to two decimals. */
    private static final Pattern UNIT = Pattern.compile("[0-9]{1,12}(\\.[0-9]{1,2})?");

    /** A comment on a claim: who wrote it, the sheet's today then (yyyy-mm-dd), its text. */
    record Comment(String by, String on, String text) {
    }

    record CommentInput(String text) {
    }

    /**
     * The condition on claim (unaliased, in a query on claim) for a claim deferred until a date after
     * the sheet's today: until then it counts in no total, is not overdue, cannot be settled and no
     * statement binds it; from that day on it is a claim like any other. A claim a statement binds is
     * not deferred while bound: it stays in the totals and counts and can be settled (keeping the date
     * it was deferred until whatever status it moves to), and the deferral takes effect once the binding
     * ends (the statement is cancelled, or the next statement leaves it unbound).
     */
    static final String DEFERRED = "(claim.status IN ('OPEN', 'PENDING', 'SETTLED') AND NOT claim.stated"
            + " AND claim.deferred_until IS NOT NULL AND claim.deferred_until > "
            + "COALESCE((SELECT sh.today FROM sheet sh WHERE sh.id = claim.sheet_id), CURRENT_DATE))";

    record DeferInput(String until) {
    }

    /** A line of a claim's status log: the status, who made it, the sheet's today then, the due then (null: n/a). */
    record LogLine(String status, String by, String on, String due) {
    }

    /** A status change: the action, the statuses it may start from, the status it ends in, its audit event. */
    private record Transition(String action, List<String> from, String to, String event) {
    }

    private static final Map<String, Transition> TRANSITIONS = Map.of(
            "open", new Transition("open", List.of("DRAFT"), "OPEN", "CLAIM_OPENED"),
            "settle", new Transition("settle", List.of("OPEN"), "SETTLED", "CLAIM_SETTLED"),
            "approve", new Transition("approve", List.of("PENDING"), "SETTLED", "CLAIM_APPROVED"),
            "reject", new Transition("reject", List.of("PENDING"), "OPEN", "CLAIM_REJECTED"),
            "review", new Transition("review", List.of("REVIEW"), "OPEN", "CLAIM_REVIEWED"),
            "void", new Transition("void", List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "REVIEW"), "VOID", "CLAIM_VOIDED"),
            "delete", new Transition("delete", List.of("DRAFT"), "DELETED", "CLAIM_DELETED"),
            "restore", new Transition("restore", List.of("DELETED"), "DRAFT", "CLAIM_RESTORED"));

    /** How many days after its settlement (by the sheet's today) a steward may still void a SETTLED claim. */
    private static final int VOID_SETTLED_DAYS = 7;

    /** A settle by a clerk of a claim whose due is above the clerk limit: it waits for a steward. */
    private static final Transition PENDING = new Transition("settle", List.of("OPEN"), "PENDING", "CLAIM_PENDING");

    /**
     * An open of a claim whose live due is above the review threshold in force on its date: it waits,
     * unnumbered, for a steward's review (which makes it OPEN).
     */
    private static final Transition TO_REVIEW = new Transition("open", List.of("DRAFT"), "REVIEW", "CLAIM_REVIEW");

    record ReasonInput(String reason, String on) {
    }

    /** corrects: the number of the settled claim a correction (negative amount) corrects; null otherwise. */
    /** ref: the claim's external reference (trimmed), null when none was given. */
    /** tags: the claim's tags, normalised and sorted (empty when none). */
    record Valid(BigDecimal amount, LocalDate date, String note, String corrects, String ref, List<String> tags) {

        Valid(BigDecimal amount, LocalDate date, String note, String corrects, String ref) {
            this(amount, date, note, corrects, ref, List.of());
        }

        Valid(BigDecimal amount, LocalDate date, String note, String corrects) {
            this(amount, date, note, corrects, null, List.of());
        }

        Valid(BigDecimal amount, LocalDate date, String note) {
            this(amount, date, note, null, null, List.of());
        }
    }

    /** GET /api/sheets/{id}/claims -> [{id, personId, amount, date, note, status}] newest first. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(claimsOf(c, sheet, null));
        }
    }

    /** The sheet's claims newest first: all of them, or a person's only when personId is given. */
    static List<Claim> claimsOf(Connection c, String sheet, Long personId) throws SQLException {
        return claimsOf(c, sheet, personId, null);
    }

    /** A claim of the sheet as it is now; refused (404) when there is no such claim. */
    static Claim find(Connection c, String sheet, long claimId) throws SQLException {
        List<Claim> found = claimsOf(c, sheet, null, claimId);
        if (found.isEmpty()) {
            throw new NotFoundResponse("no such claim");
        }
        return found.get(0);
    }

    private static List<Claim> claimsOf(Connection c, String sheet, Long personId, Long claimId) throws SQLException {
        List<Claim> claims = new ArrayList<>();
        Map<Long, List<LogLine>> logs = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, on_date, due FROM claim_log WHERE sheet_id = ? "
                        + "AND (? IS NULL OR claim_id = ?) ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setObject(2, claimId);
            ps.setObject(3, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    logs.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new LogLine(rs.getString(2),
                            rs.getString(3), rs.getDate(4) == null ? null : rs.getDate(4).toLocalDate().toString(),
                            moneyOrNull(rs.getBigDecimal(5))));
                }
            }
        }
        Map<Long, List<Comment>> comments = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, by_user, on_date, text FROM claim_comment WHERE sheet_id = ? "
                        + "AND (? IS NULL OR claim_id = ?) ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setObject(2, claimId);
            ps.setObject(3, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    comments.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Comment(rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4)));
                }
            }
        }
        Map<Long, List<Line>> lines = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, label, qty, unit FROM claim_line WHERE sheet_id = ? "
                        + "AND (? IS NULL OR claim_id = ?) ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setObject(2, claimId);
            ps.setObject(3, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Line(rs.getString(2),
                            rs.getInt(3), money(rs.getBigDecimal(4))));
                }
            }
        }
        Map<Long, List<Share>> shares = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.claim_id, s.person_id, p.name, s.share FROM claim_share s JOIN person p ON p.id = s.person_id"
                        + " WHERE s.sheet_id = ? AND (? IS NULL OR s.claim_id = ?) ORDER BY s.id")) {
            ps.setString(1, sheet);
            ps.setObject(2, claimId);
            ps.setObject(3, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    shares.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Share(rs.getLong(2),
                            rs.getString(3), money(rs.getBigDecimal(4))));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, amount, claim_date, note, status, claim_number, settled_due, opened_by, "
                        + "stated, stated_due, corrects, due_by, stated_na, deferred_until, proofs, split_from, locked_by, late_entry, reminded_on, ref, tags, void_reason, settle_batch, added_seq, review_on, waived, proof_photos, held, review_assigned, pending_on FROM claim WHERE sheet_id = ? AND (? IS NULL OR person_id = ?) "
                        + "AND (? IS NULL OR id = ?) ORDER BY list_order DESC")) {
            ps.setString(1, sheet);
            ps.setObject(2, personId);
            ps.setObject(3, personId);
            ps.setObject(4, claimId);
            ps.setObject(5, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(new Claim(rs.getLong(1), rs.getLong(2), money(rs.getBigDecimal(3)),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)),
                            rs.getString(9), rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)),
                            rs.getString(12), rs.getDate(13).toLocalDate().toString(),
                            logs.getOrDefault(rs.getLong(1), List.of()), rs.getBoolean(14),
                            rs.getDate(15) == null ? null : rs.getDate(15).toLocalDate().toString(),
                            rs.getInt(16), rs.getString(17), rs.getString(18), rs.getBoolean(19),
                            rs.getDate(20) == null ? null : rs.getDate(20).toLocalDate().toString(), rs.getString(21),
                            tagList(rs.getString(22)), rs.getString(23),
                            comments.getOrDefault(rs.getLong(1), List.of()),
                            (Integer) rs.getObject(24),
                            lines.getOrDefault(rs.getLong(1), List.of()), rs.getLong(25),
                            rs.getDate(26) == null ? null : rs.getDate(26).toLocalDate().toString(), rs.getBoolean(27), rs.getInt(28), rs.getBoolean(29),
                            shares.getOrDefault(rs.getLong(1), List.of()), rs.getString(30),
                            rs.getDate(31) == null ? null : rs.getDate(31).toLocalDate().toString()));
                }
            }
        }
        return claims;
    }

    /** POST /api/sheets/{id}/people/{personId}/claims {amount, date, note} -> claim. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Valid in = valid(ctx, sheet);
        insert(ctx, user, sheet, personId, in);
    }

    /**
     * Adds a valid claim for a person, by every rule of the claim form (closed periods, retired
     * people, corrections, references), writes CLAIM_ADDED and answers 201 with the claim.
     */
    static void insert(Context ctx, String user, String sheet, long personId, Valid in) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            long id = insert(c, user, sheet, personId, in);
            ctx.status(201).json(find(c, sheet, id));
        }
    }

    /**
     * Adds a valid claim for a person on the connection, by every rule of the claim form, writes
     * CLAIM_ADDED and answers the new claim's id; a refusal throws before anything is written.
     */
    static long insert(Connection c, String user, String sheet, long personId, Valid in) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, ref, ref_key, tags, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, in.amount());
            ps.setDate(4, Date.valueOf(in.date()));
            ps.setString(5, in.note());
            ps.setString(6, in.corrects());
            ps.setString(8, in.ref());
            ps.setString(9, refKey(in.ref()));
            ps.setString(10, tagsText(in.tags()));
            long id;
            LocalDate dueBy;
            synchronized (Audit.class) {
                String person = personName(c, sheet, personId);
                dueBy = SettingController.dueBy(c, sheet, personId, in.date());
                PeriodController.refuseIfClosed(c, sheet, dueBy);
                PersonController.refuseIfRetired(c, sheet, personId, in.date());
                refuseUnlessCorrectable(c, sheet, personId, in, null);
                refuseIfRefUsed(c, sheet, in.ref(), null);
                ps.setDate(7, Date.valueOf(dueBy));
                ps.setInt(11, SettingController.termsOf(c, sheet, personId, in.date()));
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
                log(c, sheet, user, id);
                keepTags(c, sheet, in.tags());
                boolean late = PeriodController.markLateEntry(c, sheet, id);
                Audit.record(claimLine("CLAIM_ADDED", sheet, user, person, in, null) + refField(in) + tagsField(in));
                if (late) {
                    Audit.record(claimLine("LATE_ENTRY", sheet, user, person, in, null));
                }
                Rollup.record(c, sheet, user, before);
            }
            return id;
        }
    }

    /** PUT /api/sheets/{id}/claims/{claimId} {amount, date, note} -> claim. */
    public static void update(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Valid in = valid(ctx, sheet);
        try (Connection c = Database.dataSource().getConnection()) {
            edit(c, user, sheet, claimId, in);
            ctx.json(find(c, sheet, claimId));
        }
    }

    /**
     * Edits a DRAFT claim to a valid input by every rule of the claim editor, writing CLAIM_EDITED
     * (and the rollup); a refusal throws before anything is written.
     */
    static void edit(Connection c, String user, String sheet, long claimId, Valid in) throws SQLException {
        {
            long personId;
            String status;
            String number;
            BigDecimal settledDue;
            String openedBy;
            boolean stated;
            BigDecimal statedDue;
            LocalDate oldDate;
            LocalDate dueBy;
            String lockedBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, status, claim_number, settled_due, opened_by, stated, stated_due, claim_date, due_by, "
                            + "locked_by FROM claim "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim");
                    }
                    personId = rs.getLong(1);
                    status = rs.getString(2);
                    number = rs.getString(3);
                    settledDue = rs.getBigDecimal(4);
                    openedBy = rs.getString(5);
                    stated = rs.getBoolean(6);
                    statedDue = rs.getBigDecimal(7);
                    oldDate = rs.getDate(8).toLocalDate();
                    dueBy = rs.getDate(9).toLocalDate();
                    lockedBy = rs.getString(10);
                }
            }
            if (!"DRAFT".equals(status)) {
                throw new ConflictResponse("only a DRAFT claim can be edited; void it and add a new one");
            }
            if (lockedBy != null && !lockedBy.equals(user)) {
                throw new ConflictResponse("the claim is being edited by " + lockedBy);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ref = ?, ref_key = ?, tags = ?, locked_by = NULL, "
                            + "edited_by = ? "
                            + "WHERE id = ? AND sheet_id = ? AND status = 'DRAFT' AND (locked_by IS NULL OR locked_by = ?)")) {
                ps.setBigDecimal(1, in.amount());
                ps.setDate(2, Date.valueOf(in.date()));
                ps.setString(3, in.note());
                ps.setString(4, in.corrects());
                ps.setString(5, in.ref());
                ps.setString(6, refKey(in.ref()));
                ps.setString(7, tagsText(in.tags()));
                ps.setString(8, user);
                ps.setLong(9, claimId);
                ps.setString(10, sheet);
                ps.setString(11, user);
                synchronized (Audit.class) {
                    String person = personName(c, sheet, personId);
                    // its period is its due-by's, which an edit leaves as it is
                    PeriodController.refuseIfClosed(c, sheet, dueBy);
                    PersonController.refuseIfRetired(c, sheet, personId, in.date());
                    refuseUnlessCorrectable(c, sheet, personId, in, claimId);
                    refuseIfRefUsed(c, sheet, in.ref(), claimId);
                    BigDecimal linesTotal = linesTotal(c, sheet, claimId);
                    if (linesTotal != null && linesTotal.compareTo(in.amount()) != 0) {
                        throw new ConflictResponse("the claim has lines: its amount is their total, " + money(linesTotal));
                    }
                    Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim is no longer a draft, or another user is editing it");
                    }
                    keepTags(c, sheet, in.tags());
                    Audit.record(claimLine("CLAIM_EDITED", sheet, user, person, in, number));
                    Rollup.record(c, sheet, user, before);
                }
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lock -> the claim. Opening a claim's editor locks it for
     * every other user until that editor is saved or cancelled ({@link #unlock}) or the sheet's today
     * changes. Refused (409, taking no lock) for a claim that cannot be edited: not DRAFT, due by a date inside
     * a closed period, or locked by another user. A viewer is refused by RoleController.refuseViewer.
     * Opening another of the same person's claims moves this user's lock to it. Nothing is audited.
     */
    public static void lock(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Claim claim = find(c, sheet, claimId);
                if (!"DRAFT".equals(claim.status())) {
                    throw new ConflictResponse("only a DRAFT claim can be edited; void it and add a new one");
                }
                PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
                if (claim.lockedBy() != null && !claim.lockedBy().equals(user)) {
                    throw new ConflictResponse("the claim is being edited by " + claim.lockedBy());
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND person_id = ? AND locked_by = ? AND id <> ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claim.personId());
                    ps.setString(3, user);
                    ps.setLong(4, claimId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET locked_by = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, user);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId}/unlock -> the claim: cancels this user's editor, releasing its lock. */
    public static void unlock(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                find(c, sheet, claimId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    ps.setString(3, user);
                    ps.executeUpdate();
                }
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** Every claim lock on a sheet ends when its today changes. */
    static void releaseLocks(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = NULL WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/{action} (open, settle, approve, reject {reason}, void, delete, restore)
     * -> claim. A change its current status does not allow is refused (409) and writes nothing; a
     * reject without a reason is refused (400).
     */
    public static void changeStatus(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Transition t = TRANSITIONS.get(ctx.pathParam("action"));
        if (t == null) {
            throw new NotFoundResponse("no such action");
        }
        String reason = null;
        if ("reject".equals(t.action())) {
            ReasonInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReasonInput.class);
            reason = in == null || in.reason() == null ? "" : in.reason().trim().replaceAll("\\s+", " ");
            if (reason.isEmpty()) {
                throw new BadRequestResponse("a reason is required to reject a claim");
            }
        } else if ("void".equals(t.action())) {
            // A void's reason is chosen from the sheet's void reasons; checked against them in transition.
            ReasonInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReasonInput.class);
            reason = VoidReasonController.normalise(in == null ? null : in.reason());
        }
        LocalDate settleOn = null;
        if ("settle".equals(t.action())) {
            // A settle may be as of a date on or before the sheet's today (blank: as it stands now).
            ReasonInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReasonInput.class);
            String text = in == null || in.on() == null ? "" : in.on().trim();
            if (!text.isEmpty()) {
                settleOn = SheetController.parseDate(text);
                if (settleOn == null) {
                    throw new BadRequestResponse("the settle date must be a date yyyy-mm-dd");
                }
                if (settleOn.isAfter(SheetController.today(sheet))) {
                    throw new ConflictResponse("a claim cannot be settled as of a date after the sheet's today");
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(transition(c, sheet, user, claimId, t, reason, false, true, false, settleOn));
        }
    }

    /** reason: the void reason chosen for a bulk void; ignored by the other bulk actions. */
    record BulkInput(List<Long> ids, String reason) {
    }

    record BulkResult(int opened, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims/open {ids} -> {opened, refused, claims}. Opens each selected claim
     * that can be opened, in list order (people in their list order, each person's claims newest
     * first), numbering them in that order; each that cannot be opened (or is not on the sheet) is
     * refused and left as it is. claims are the claims opened, as they are now.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        Bulk b = bulk(ctx, TRANSITIONS.get("open"));
        ctx.json(new BulkResult(b.done(), b.refused(), b.claims()));
    }

    record BulkSettleResult(int settled, int refused, List<Claim> claims, Integer batch) {
    }

    /**
     * POST /api/sheets/{id}/claims/settle {ids} -> {settled, refused, claims}. All or nothing: when any
     * selected claim cannot be settled by the signed-in user (any refusal settling one claim gives, or
     * it is not on the sheet), none is settled, every one counts as refused and nothing is written.
     * Otherwise each is settled in list order by exactly the rules of settling one claim (a claim a
     * clerk's settle leaves PENDING counts as settled), then BATCH_SETTLED batch= count= total= (the
     * frozen figures of those SETTLED, added up) is audited. claims are the claims changed, as they are now.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        Integer[] batch = {null};
        String user = SessionController.user(ctx);
        Bulk b = bulk(ctx, TRANSITIONS.get("settle"), true, (c, changed) -> {
            batch[0] = lastSettleBatch(c, sheet);
            if (changed.isEmpty()) {
                return changed; // settled nothing: not a batch
            }
            batch[0] = batch[0] == null ? 1 : batch[0] + 1;
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET last_settle_batch = ? WHERE id = ?")) {
                ps.setInt(1, batch[0]);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            List<Claim> now = new ArrayList<>();
            for (Claim claim : changed) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET settle_batch = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setInt(1, batch[0]);
                    ps.setLong(2, claim.id());
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                now.add(find(c, sheet, claim.id()));
            }
            BigDecimal total = BigDecimal.ZERO;
            for (Claim claim : now) {
                if ("SETTLED".equals(claim.status()) && claim.settledDue() != null) {
                    total = total.add(new BigDecimal(claim.settledDue()));
                }
            }
            Audit.record("BATCH_SETTLED sheet=" + sheet + " by=" + user + " batch=" + batch[0]
                    + " count=" + now.size() + " total=" + money(total));
            return now;
        });
        if (batch[0] == null) {
            try (Connection c = Database.dataSource().getConnection()) {
                batch[0] = lastSettleBatch(c, sheet);
            }
        }
        ctx.json(new BulkSettleResult(b.done(), b.refused(), b.claims(), batch[0]));
    }

    private record Bulk(int done, int refused, List<Claim> claims) {
    }

    record BulkVoidResult(int voided, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims/void {ids, reason} -> {voided, refused, claims}. Voids each selected
     * claim, in list order, by exactly the rules of voiding one claim with that reason (each writing its
     * CLAIM_VOIDED and rollup lines); each that cannot be voided (or is not on the sheet) is refused and
     * left as it is. claims are the claims voided, as they are now.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        Bulk b = bulk(ctx, TRANSITIONS.get("void"));
        ctx.json(new BulkVoidResult(b.done(), b.refused(), b.claims()));
    }

    /** Applies a transition to each selected claim in list order; one that is refused is left as it is. */
    /** The number of the sheet's last settle batch; null when there has been none. */
    static Integer lastSettleBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT last_settle_batch FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? (Integer) rs.getObject(1) : null;
            }
        }
    }

    /** Work done after a bulk change, under the same lock, on the claims it changed: the claims as they are then. */
    private interface AfterBulk {
        List<Claim> apply(Connection c, List<Claim> changed) throws SQLException;
    }

    private static Bulk bulk(Context ctx, Transition t) throws SQLException {
        return bulk(ctx, t, false, (c, changed) -> changed);
    }

    /**
     * allOrNothing: when any selected claim would be refused (or is not on the sheet), none is changed,
     * every one counts as refused and nothing is written.
     */
    private static Bulk bulk(Context ctx, Transition t, boolean allOrNothing, AfterBulk after) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkInput in = ctx.bodyAsClass(BulkInput.class);
        java.util.Set<Long> selected = new java.util.LinkedHashSet<>(
                in == null || in.ids() == null ? List.of() : in.ids());
        selected.remove(null);
        String reason = "void".equals(t.action()) ? VoidReasonController.normalise(in == null ? null : in.reason()) : null;
        if (RoleController.isViewer(sheet, user) || SheetController.isArchived(sheet)) {
            return new Bulk(0, selected.size(), List.of()); // a viewer, or an archived sheet, changes nothing
        }
        int done = 0;
        List<Claim> changed = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT cl.id FROM claim cl JOIN person p ON p.id = cl.person_id WHERE cl.sheet_id = ? ORDER BY p.position, cl.list_order DESC")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (selected.contains(rs.getLong(1))) {
                                ordered.add(rs.getLong(1));
                            }
                        }
                    }
                }
                if (allOrNothing) {
                    if (ordered.size() < selected.size()) {
                        return new Bulk(0, selected.size(), List.of());
                    }
                    for (long id : ordered) {
                        try {
                            transition(c, sheet, user, id, t, reason, true);
                        } catch (io.javalin.http.HttpResponseException refused) {
                            return new Bulk(0, selected.size(), List.of());
                        }
                    }
                }
                for (long id : ordered) {
                    try {
                        changed.add(transition(c, sheet, user, id, t, reason));
                        done++;
                    } catch (io.javalin.http.HttpResponseException refused) {
                        // left as it is
                    }
                }
                changed = after.apply(c, changed);
            }
        }
        return new Bulk(done, selected.size() - done, changed);
    }

    /** Changes a claim's status, auditing it; a change that is not allowed is refused and writes nothing. */
    private static Claim transition(Connection c, String sheet, String user, long claimId, Transition t,
            String reason) throws SQLException {
        return transition(c, sheet, user, claimId, t, reason, false);
    }

    /**
     * Changes a claim's status, auditing it; with checkOnly, only checks that the change would go
     * through (refused as the change would be) and writes nothing, returning null.
     */
    private static Claim transition(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, boolean checkOnly) throws SQLException {
        return transition(c, sheet, user, claimId, t, reason, checkOnly, true);
    }

    /**
     * Opens a DRAFT claim exactly as the open button would (every refusal it would give), within the
     * connection's open transaction when it has one, writing CLAIM_OPENED but no ROLLUP/TOTALS lines
     * (the caller records those).
     */
    static Claim openWithoutRollup(Connection c, String sheet, String user, long claimId) throws SQLException {
        return transition(c, sheet, user, claimId, TRANSITIONS.get("open"), null, false, false);
    }

    /**
     * withRollup: whether the change writes its own ROLLUP/TOTALS lines. When the connection is already
     * in a transaction the change joins it (the caller commits or rolls back).
     */
    private static Claim transition(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, boolean checkOnly, boolean withRollup) throws SQLException {
        return transition(c, sheet, user, claimId, t, reason, checkOnly, withRollup, false);
    }

    /**
     * judgedOnOriginal: the claim was just split off another by a part-settle, whose four-eyes and
     * proof rules were judged on that original claim, so they are not judged again on this one.
     */
    private static Claim transition(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, boolean checkOnly, boolean withRollup, boolean judgedOnOriginal) throws SQLException {
        return transition(c, sheet, user, claimId, t, reason, checkOnly, withRollup, judgedOnOriginal, null);
    }

    /**
     * settleOn: for a settle, the date (on or before the sheet's today) it is settled as of: the due
     * frozen is the claim's as it stood at the end of that date ({@link #dueAsOf}), and CLAIM_SETTLED
     * ends with on=<date>; null settles it as it stands now.
     */
    private static Claim transition(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, boolean checkOnly, boolean withRollup, boolean judgedOnOriginal, LocalDate settleOn)
            throws SQLException {
        if (!"settle".equals(t.action())) {
            settleOn = null;
        }
        synchronized (Audit.class) {
            long personId;
            Valid claim;
            String status;
            String number;
            String openedBy;
            boolean stated;
            BigDecimal statedDue;
            boolean statedNa;
            LocalDate roundDate;
            LocalDate dueBy;
            boolean deferred;
            int proofs;
            int proofPhotos;
            BigDecimal frozen;
            String editedBy;
            boolean waived;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, amount, claim_date, note, status, claim_number, opened_by, stated, stated_due, "
                            + "corrects, " + SettingController.ROUND_DATE + ", due_by, stated_na, " + DEFERRED + ", proofs, "
                            + "settled_due, edited_by, waived, proof_photos "
                            + "FROM claim "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim");
                    }
                    personId = rs.getLong(1);
                    claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                            rs.getString(10));
                    status = rs.getString(5);
                    number = rs.getString(6);
                    openedBy = rs.getString(7);
                    stated = rs.getBoolean(8);
                    statedDue = rs.getBigDecimal(9);
                    roundDate = rs.getDate(11).toLocalDate();
                    dueBy = rs.getDate(12).toLocalDate();
                    statedNa = rs.getBoolean(13);
                    deferred = rs.getBoolean(14);
                    proofs = rs.getInt(15);
                    frozen = rs.getBigDecimal(16);
                    editedBy = rs.getString(17);
                    waived = rs.getBoolean(18);
                    proofPhotos = rs.getInt(19);
                }
            }
            PeriodController.refuseIfClosed(c, sheet, dueBy);
            if (!t.from().contains(status)) {
                throw new ConflictResponse("a " + status + " claim cannot be changed to " + t.to());
            }
            if (SettingController.PERM_ACTIONS.contains(t.action())
                    && !SettingController.permitted(c, sheet, user, t.action())) {
                throw new ConflictResponse("your role cannot " + t.action() + " a claim");
            }
            if ("settle".equals(t.action()) && deferred) {
                throw new ConflictResponse("a deferred claim cannot be settled until the date it is deferred until");
            }
            if (!judgedOnOriginal && "SETTLED".equals(t.to()) && user.equals(openedBy)) {
                throw new ConflictResponse("the user who opened a claim cannot "
                        + ("approve".equals(t.action()) ? "approve" : "settle") + " it");
            }
            if (!judgedOnOriginal && "SETTLED".equals(t.to()) && user.equals(editedBy)) {
                throw new ConflictResponse("the user who last edited a claim cannot "
                        + ("approve".equals(t.action()) ? "approve" : "settle") + " it");
            }
            boolean steward = RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user));
            if (("approve".equals(t.action()) || "reject".equals(t.action())) && !steward
                    && !PersonController.isApprover(c, sheet, user, personId)) {
                throw new ConflictResponse("only a steward can " + t.action() + " a pending claim");
            }
            if ("review".equals(t.action()) && !steward) {
                throw new ConflictResponse("only a steward can review a claim");
            }
            if ("open".equals(t.action())) {
                PersonController.refuseIfFlagged(c, sheet, user, personId);
            }
            if ("restore".equals(t.action())) {
                refuseUnlessRestorable(c, sheet, claimId);
            }
            boolean voidSettled = "void".equals(t.action()) && "SETTLED".equals(status);
            if (voidSettled) {
                refuseUnlessVoidable(c, sheet, claimId, steward);
            }
            if ("void".equals(t.action())) {
                // While the sheet has void reasons, a void needs one chosen from them.
                List<String> voidReasons = VoidReasonController.reasons(c, sheet);
                if (voidReasons.isEmpty()) {
                    reason = null;
                } else if (reason == null || reason.isEmpty()) {
                    throw new BadRequestResponse("choose a reason to void the claim");
                } else if (!voidReasons.contains(reason)) {
                    throw new BadRequestResponse("that reason is not on the sheet's void reasons");
                }
            }
            if ("open".equals(t.action())) {
                // A claim whose live due is above the note threshold in force on its date cannot be
                // opened with an empty note (a due of n/a is above no threshold).
                if (claim.note() == null || claim.note().isBlank()) {
                    BigDecimal threshold = SettingController.dated(c, sheet).noteThreshold(claim.date());
                    if (threshold != null) {
                        BigDecimal due = statedDue != null ? statedDue : SettingController.late(c, sheet).withCharge(status, waived, personId, claim.amount(),
                                claim.date(), dueBy, boundNa(status, stated, statedNa) ? null
                                        : currentDue(c, sheet, personId, claimId, claim.amount(), claim.date(), roundDate));
                        if (due != null && due.compareTo(threshold) > 0) {
                            throw new ConflictResponse("a claim whose due is above the note threshold needs a note to be opened");
                        }
                    }
                }
                PeriodController.refuseIfCapped(c, sheet, personId, dueBy);
                SettingController.refuseIfMaxOpen(c, sheet, personId);
                openedBy = user;
                // A claim whose live due is above the review threshold in force on its date goes to
                // REVIEW instead (a due of n/a is above no threshold).
                BigDecimal review = SettingController.dated(c, sheet).reviewThreshold(claim.date());
                if (review != null) {
                    BigDecimal due = statedDue != null ? statedDue : SettingController.late(c, sheet).withCharge("OPEN", waived, personId, claim.amount(),
                            claim.date(), dueBy, boundNa(status, stated, statedNa) ? null
                                    : currentDue(c, sheet, personId, claimId, claim.amount(), claim.date(), roundDate));
                    if (due != null && due.compareTo(review) > 0) {
                        t = TO_REVIEW;
                    }
                }
            }
            String person = personName(c, sheet, personId);
            // The number the audit line carries: a new one on settling or approving, the one it had otherwise.
            String auditNumber = number;
            String newNumber = number; // a voided claim keeps its number (never reused)
            // Settling fixes the due the claim has now: its statement's bound figure (late charge included), otherwise the person's grade's rate in force on
            // the claim's date. The late charge the claim has gained by now is frozen in with it.
            // Voiding a SETTLED claim keeps its frozen figure (shown on the claim; VOID counts in no total).
            // Settled as of a date: the due the claim had at the end of that date, as the as-of view works it out.
            BigDecimal settledDue = voidSettled ? frozen
                    : !"SETTLED".equals(t.to()) ? null
                    : settleOn != null ? dueAsOf(c, sheet, claimId, settleOn)
                    : statedDue != null ? statedDue : SettingController.late(c, sheet).withCharge(status, waived, personId, claim.amount(), claim.date(), dueBy,
                            boundNa(status, stated, statedNa) ? null
                                    : currentDue(c, sheet, personId, claimId, claim.amount(), claim.date(), roundDate));
            // A claim whose due is above the proof threshold in force on its date needs a proof to be
            // settled or approved, and one of each of the sheet's proof kinds while they are set (a due of
            // n/a is above no threshold); this comes before the clerk limit.
            if (!judgedOnOriginal && "SETTLED".equals(t.to()) && settledDue != null) {
                List<String> kinds = SettingController.proofKinds(c, sheet);
                boolean lacking = proofs == 0
                        || (kinds.contains("receipt") && proofs - proofPhotos == 0)
                        || (kinds.contains("photo") && proofPhotos == 0);
                if (lacking) {
                    BigDecimal threshold = SettingController.dated(c, sheet)
                            .proofThreshold(PersonController.gradeOn(c, personId, claim.date()), claim.date());
                    if (threshold != null && settledDue.compareTo(threshold) > 0) {
                        throw new ConflictResponse(proofs == 0
                                ? "a claim whose due is above the proof threshold needs a proof first"
                                : "a claim whose due is above the proof threshold needs a proof of each kind " + String.join(",", kinds));
                    }
                }
            }
            // A clerk settles only a claim whose due is within the clerk limit (its person's grade's, else the sheet's; a due of
            // n/a is within any limit); above it the claim goes PENDING for a steward to approve.
            if ("settle".equals(t.action()) && settledDue != null && !steward) {
                BigDecimal limit = SettingController.clerkLimit(c, sheet, personId);
                if (limit != null && settledDue.compareTo(limit) > 0) {
                    t = PENDING;
                    settledDue = null;
                }
            }
            if (checkOnly) {
                return null;
            }
            // a claim settled one at a time is in no batch (a bulk settle sets its batch afterwards)
            boolean settling = "settle".equals(t.action()) || t == PENDING;
            Rollup.Snapshot before = withRollup ? Rollup.snapshot(c, sheet) : null;
            boolean own = c.getAutoCommit();
            if (own) {
                c.setAutoCommit(false);
            }
            try {
                // a claim is numbered when it is settled or approved (one numbered before keeps its number)
                if ("SETTLED".equals(t.to()) && number == null) {
                    newNumber = nextNumber(c, sheet, dueBy);
                    auditNumber = newNumber;
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET status = ?, claim_number = ?, settled_due = ?, opened_by = ?, "
                                // a voided claim keeps the date it was deferred until (VOID is final), and so
                                // does a bound one (its deferral takes effect once the binding ends)
                                + "deferred_until = CASE WHEN ? = 'VOID' OR stated THEN deferred_until END, "
                                + "void_reason = ?, "
                                + "settle_batch = CASE WHEN ? THEN NULL ELSE settle_batch END, "
                                // the sheet's today when it goes to REVIEW is its review day
                                + "review_on = CASE WHEN ? = 'REVIEW' THEN (SELECT today FROM sheet WHERE id = ?) ELSE review_on END, "
                                // the sheet's today when it goes to PENDING is its pending day (the latest time)
                                + "pending_on = CASE WHEN ? = 'PENDING' THEN (SELECT today FROM sheet WHERE id = ?) ELSE pending_on END "
                                + "WHERE id = ? AND sheet_id = ? AND status = ?")) {
                    ps.setString(1, t.to());
                    ps.setString(2, newNumber);
                    ps.setBigDecimal(3, settledDue);
                    ps.setString(4, openedBy);
                    ps.setString(5, t.to());
                    ps.setString(6, "VOID".equals(t.to()) ? reason : null);
                    ps.setBoolean(7, settling);
                    ps.setString(8, t.to());
                    ps.setString(9, sheet);
                    ps.setString(10, t.to());
                    ps.setString(11, sheet);
                    ps.setLong(12, claimId);
                    ps.setString(13, sheet);
                    ps.setString(14, status);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim's status has changed");
                    }
                }
                log(c, sheet, user, claimId);
                if (own) {
                    c.commit();
                }
            } catch (RuntimeException | SQLException e) {
                if (own) {
                    c.rollback();
                }
                throw e;
            } finally {
                if (own) {
                    c.setAutoCommit(true);
                }
            }
            if ("review".equals(t.action())) {
                // reviewed (no number yet), then opened with its number
                Audit.record(claimLine(t.event(), sheet, user, person, claim, null));
            }
            String line = claimLine("review".equals(t.action()) ? "CLAIM_OPENED" : t.event(), sheet, user, person,
                    claim, auditNumber);
            if ("SETTLED".equals(t.to())) {
                line += " due=" + (settledDue == null ? "n/a" : money(settledDue));
            }
            if ("SETTLED".equals(t.to()) && settleOn != null) {
                line += " on=" + settleOn;
            }
            if (voidSettled) {
                line += " reversed=" + (frozen == null ? "n/a" : money(frozen));
            }
            if (reason != null) {
                line += " reason=" + reason;
            }
            Audit.record(line);
            if ("SETTLED".equals(t.to())) {
                WatchController.notifyWatchers(c, sheet, user, personId, person, auditNumber);
            }
            if (withRollup) {
                Rollup.record(c, sheet, user, before);
            }
            return find(c, sheet, claimId);
        }
    }

    /**
     * A DELETED claim may be restored (to DRAFT) only on the sheet's today it was deleted (the date of
     * its status log's latest DELETED line); refused (409) on any later day.
     */
    private static void refuseUnlessRestorable(Connection c, String sheet, long claimId) throws SQLException {
        LocalDate deletedOn = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT on_date FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = 'DELETED' "
                        + "ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    deletedOn = rs.getDate(1).toLocalDate();
                }
            }
        }
        LocalDate today = SettingController.late(c, sheet).today();
        if (deletedOn == null || today == null || !today.equals(deletedOn)) {
            throw new ConflictResponse("a deleted claim can be restored only on the day it was deleted");
        }
    }

    /**
     * A SETTLED claim may be voided only by a steward, and only within {@link #VOID_SETTLED_DAYS} days of
     * its settlement (the date of its status log's latest SETTLED line) by the sheet's today; refused
     * (409) otherwise.
     */
    private static void refuseUnlessVoidable(Connection c, String sheet, long claimId, boolean steward)
            throws SQLException {
        if (!steward) {
            throw new ConflictResponse("only a steward can void a settled claim");
        }
        LocalDate settledOn = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT MAX(on_date) FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    settledOn = rs.getDate(1).toLocalDate();
                }
            }
        }
        LocalDate today = SettingController.late(c, sheet).today();
        if (settledOn == null || today == null || today.isAfter(settledOn.plusDays(VOID_SETTLED_DAYS))) {
            throw new ConflictResponse("a settled claim can be voided only within " + VOID_SETTLED_DAYS
                    + " days of its settlement");
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/defer {until: yyyy-mm-dd} -> the claim. Defers an OPEN
     * claim until a date after the sheet's today (see {@link #DEFERRED}); CLAIM_DEFERRED is audited,
     * ending until=<date>. Refused (writing nothing) for a date that is not one (400), a claim that is
     * not OPEN, a date not after the sheet's today, or a claim due by a date inside a closed period (409).
     */
    public static void defer(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        DeferInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(DeferInput.class);
        LocalDate until = SheetController.parseDate(in == null ? null : in.until());
        if (until == null) {
            throw new BadRequestResponse("the date to defer until must be a date yyyy-mm-dd");
        }
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                    }
                }
                if (!"OPEN".equals(status)) {
                    throw new ConflictResponse("only an OPEN claim can be deferred");
                }
                refuseIfDueInClosed(c, sheet, claimId);
                if (!until.isAfter(today)) {
                    throw new ConflictResponse("a claim can be deferred only to a date after the sheet's today");
                }
                String person = personName(c, sheet, personId);
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET deferred_until = ? WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                    ps.setDate(1, Date.valueOf(until));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim's status has changed");
                    }
                }
                Audit.record(claimLine("CLAIM_DEFERRED", sheet, user, person, claim, number) + " until=" + until);
                Rollup.record(c, sheet, user, before);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** The body of an assignment of a claim's review: the user it is assigned to. */
    record AssignReviewInput(String user) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/assign-review {user} -> the claim. A steward assigns a
     * REVIEW claim's review to a user: REVIEW_ASSIGNED is audited (a claim line ending user=<user>).
     * Refused (400) for a blank user; refused (409, writing nothing) for anyone but a steward or a
     * claim in any other status.
     */
    public static void assignReview(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        AssignReviewInput in = ctx.bodyAsClass(AssignReviewInput.class);
        String to = in.user() == null ? "" : in.user().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("a user to assign the review to is required");
        }
        if (to.contains(" ")) {
            throw new BadRequestResponse("a user name has no spaces");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                    }
                }
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can assign a claim's review");
                }
                if (!"REVIEW".equals(status)) {
                    throw new ConflictResponse("only a REVIEW claim's review can be assigned");
                }
                String person = personName(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET review_assigned = ? WHERE id = ? AND sheet_id = ? AND status = 'REVIEW'")) {
                    ps.setString(1, to);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim has changed");
                    }
                }
                Audit.record(claimLine("REVIEW_ASSIGNED", sheet, user, person, claim, number) + " user=" + to);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** The statuses a claim's late charge may be waived in. */
    private static final List<String> WAIVABLE = List.of("OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/waive -> the claim. A steward waives an OPEN or PENDING
     * claim's late charge: from then on it bears none, whatever its overdue state (it may still be
     * overdue). CLAIM_WAIVED is audited (a claim line), then any ROLLUP/TOTALS lines for what moved.
     * Refused (409, writing nothing) for anyone but a steward, a claim in any other status, or one
     * already waived.
     */
    public static void waive(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                boolean waived;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects, waived "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                        waived = rs.getBoolean(8);
                    }
                }
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can waive a claim's late charge");
                }
                if (!WAIVABLE.contains(status)) {
                    throw new ConflictResponse("only an OPEN or PENDING claim's late charge can be waived");
                }
                if (waived) {
                    throw new ConflictResponse("the claim's late charge is already waived");
                }
                String person = personName(c, sheet, personId);
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET waived = TRUE WHERE id = ? AND sheet_id = ? AND status = ? AND NOT waived")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    ps.setString(3, status);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim has changed");
                    }
                }
                Audit.record(claimLine("CLAIM_WAIVED", sheet, user, person, claim, number));
                Rollup.record(c, sheet, user, before);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/shares {personId, share} -> the claim. Shares the claim with
     * another person of the sheet: CLAIM_SHARED (a claim line ending with=<holder> share=<share>), then
     * any ROLLUP/TOTALS lines for what moved. Refused (400) for a share that is not a number with up to
     * two decimals above 0.00; refused (409, writing nothing) for the claim's own person, a person who
     * already holds a share of it, shares that would total more than 100.00, or a SETTLED, VOID or
     * DELETED claim.
     */
    public static void share(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ShareInput in = ctx.bodyAsClass(ShareInput.class);
        String text = in.share() == null ? "" : in.share().trim();
        if (!SHARE.matcher(text).matches()) {
            throw new BadRequestResponse("share must be a number with up to two decimals");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0) {
            throw new BadRequestResponse("share must be more than 0.00");
        }
        long holderId;
        try {
            holderId = Long.parseLong(in.personId() == null ? "" : in.personId().trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("a person to share with is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                    }
                }
                if (UNSHARABLE.contains(status)) {
                    throw new ConflictResponse("a SETTLED, VOID or DELETED claim cannot be shared");
                }
                if (holderId == personId) {
                    throw new ConflictResponse("a claim cannot be shared with its own person");
                }
                String holder;
                try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, holderId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such person");
                        }
                        holder = rs.getString(1);
                    }
                }
                BigDecimal total = BigDecimal.ZERO;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, share FROM claim_share WHERE claim_id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (rs.getLong(1) == holderId) {
                                throw new ConflictResponse("the person already holds a share of the claim");
                            }
                            total = total.add(rs.getBigDecimal(2));
                        }
                    }
                }
                if (total.add(share).compareTo(BigDecimal.valueOf(100)) > 0) {
                    throw new ConflictResponse("the claim's shares would total more than 100.00");
                }
                String person = personName(c, sheet, personId);
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_share (sheet_id, claim_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setLong(3, holderId);
                    ps.setBigDecimal(4, share);
                    ps.executeUpdate();
                }
                Audit.record(claimLine("CLAIM_SHARED", sheet, user, person, claim, number)
                        + " with=" + holder + " share=" + money(share));
                Rollup.record(c, sheet, user, before);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** The statuses a claim may be held or released in. */
    private static final List<String> HOLDABLE = List.of("OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/hold -> the claim. Toggles the hold on an OPEN or PENDING
     * claim: an unheld one is held (CLAIM_HELD), a held one released (CLAIM_RELEASED), each a claim
     * line, then any ROLLUP/TOTALS lines for what moved. A held claim still counts in every total
     * (see {@link Rollup#COUNTS}). Refused (409, writing nothing) for a claim in any other status.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                boolean held;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects, held "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                        held = rs.getBoolean(8);
                    }
                }
                if (!HOLDABLE.contains(status)) {
                    throw new ConflictResponse("only an OPEN or PENDING claim can be held or released");
                }
                String person = personName(c, sheet, personId);
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET held = ? WHERE id = ? AND sheet_id = ? AND status = ? AND held = ?")) {
                    ps.setBoolean(1, !held);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.setString(4, status);
                    ps.setBoolean(5, held);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim has changed");
                    }
                }
                Audit.record(claimLine(held ? "CLAIM_RELEASED" : "CLAIM_HELD", sheet, user, person, claim, number));
                Rollup.record(c, sheet, user, before);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** The statuses a claim may be reminded in. */
    private static final List<String> REMINDABLE = List.of("OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/remind -> the claim. Writes a reminder for an OPEN or PENDING
     * claim: REMIND is audited (a claim line) and the claim's reminded date becomes the sheet's today.
     * Refused (409, writing nothing) for a claim in any other status, or one already reminded on the
     * sheet's today. When the sheet's escalate-after is set and the previous reminder was at least that
     * many days before the sheet's today, the claim is escalated: ESCALATE follows the REMIND line, once
     * per claim ever.
     */
    public static void remind(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                LocalDate reminded;
                boolean escalated;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects, reminded_on, escalated "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                        reminded = rs.getDate(8) == null ? null : rs.getDate(8).toLocalDate();
                        escalated = rs.getBoolean(9);
                    }
                }
                if (!REMINDABLE.contains(status)) {
                    throw new ConflictResponse("only an OPEN or PENDING claim can be reminded");
                }
                if (today.equals(reminded)) {
                    throw new ConflictResponse("the claim was already reminded today");
                }
                String person = personName(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET reminded_on = ? WHERE id = ? AND sheet_id = ? AND status = ? "
                                + "AND (reminded_on IS NULL OR reminded_on <> ?)")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.setString(4, status);
                    ps.setDate(5, Date.valueOf(today));
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim has changed");
                    }
                }
                Integer gap = SettingController.escalateAfter(c, sheet);
                boolean escalate = gap != null && !escalated && reminded != null
                        && !reminded.plusDays(gap).isAfter(today);
                if (escalate) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE claim SET escalated = TRUE WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, claimId);
                        ps.setString(2, sheet);
                        ps.executeUpdate();
                    }
                }
                Audit.record(claimLine("REMIND", sheet, user, person, claim, number));
                if (escalate) {
                    Audit.record(claimLine("ESCALATE", sheet, user, person, claim, number));
                }
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    record RedateInput(String date) {
    }

    /** The statuses a claim may be re-dated in. */
    private static final List<String> REDATABLE = List.of("OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/redate {date: yyyy-mm-dd} -> the claim. A steward moves
     * an OPEN or PENDING claim to a new date. Its due-by stays as it was fixed, and a figure bound by
     * a statement stays bound; its period, being its due-by's, stays too, and so does its number.
     * CLAIM_REDATED is audited (with the new date and number), ending old=<old date> new=<new date>.
     * Refused (writing nothing) for a date that is not one (400), anyone but a steward, a claim that
     * is not OPEN or PENDING, a claim due by a date inside a closed period, or a new
     * date after its person's retirement (409).
     */
    public static void redate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        RedateInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(RedateInput.class);
        LocalDate newDate = SheetController.parseDate(in == null ? null : in.date());
        if (newDate == null) {
            throw new BadRequestResponse("the new date must be a date yyyy-mm-dd");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(redateOne(c, sheet, user, claimId, newDate));
        }
    }

    record BulkRedateInput(List<Long> ids, String date) {
    }

    record BulkRedateResult(int redated, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims/redate {ids, date} -> {redated, refused, claims}. Re-dates each
     * selected claim, in list order, by exactly the rules of re-dating one claim, each writing its
     * CLAIM_REDATED (and rollup) lines; each that cannot be re-dated (or is not on the sheet) is refused
     * and left as it is. A date that is not one is refused (400). claims are the claims re-dated, as
     * they are now.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkRedateInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkRedateInput.class);
        java.util.Set<Long> selected = new java.util.LinkedHashSet<>(
                in == null || in.ids() == null ? List.of() : in.ids());
        selected.remove(null);
        LocalDate newDate = SheetController.parseDate(in == null ? null : in.date());
        if (newDate == null) {
            throw new BadRequestResponse("the new date must be a date yyyy-mm-dd");
        }
        if (RoleController.isViewer(sheet, user) || SheetController.isArchived(sheet)) {
            ctx.json(new BulkRedateResult(0, selected.size(), List.of()));
            return;
        }
        int done = 0;
        List<Claim> redated = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                for (long id : listOrder(c, sheet, selected)) {
                    try {
                        redated.add(redateOne(c, sheet, user, id, newDate));
                        done++;
                    } catch (io.javalin.http.HttpResponseException refused) {
                        // left as it is
                    }
                }
            }
        }
        ctx.json(new BulkRedateResult(done, selected.size() - done, redated));
    }

    /** Re-dates one claim, auditing it; a re-date that is not allowed is refused and writes nothing. */
    private static Claim redateOne(Connection c, String sheet, String user, long claimId, LocalDate newDate)
            throws SQLException {
        {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                    }
                }
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can re-date a claim");
                }
                if (!REDATABLE.contains(status)) {
                    throw new ConflictResponse("a " + status + " claim cannot be re-dated");
                }
                LocalDate oldDate = claim.date();
                // its period is its due-by's, which a re-date leaves as it is
                refuseIfDueInClosed(c, sheet, claimId);
                PersonController.refuseIfRetired(c, sheet, personId, newDate);
                String person = personName(c, sheet, personId);
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                String newNumber = number;
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE claim SET claim_date = ?, claim_number = ? WHERE id = ? AND sheet_id = ? "
                                    + "AND status = ? AND claim_date = ?")) {
                        ps.setDate(1, Date.valueOf(newDate));
                        ps.setString(2, newNumber);
                        ps.setLong(3, claimId);
                        ps.setString(4, sheet);
                        ps.setString(5, status);
                        ps.setDate(6, Date.valueOf(oldDate));
                        if (ps.executeUpdate() == 0) {
                            throw new ConflictResponse("the claim has changed");
                        }
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Valid moved = new Valid(claim.amount(), newDate, claim.note(), claim.corrects());
                Audit.record(claimLine("CLAIM_REDATED", sheet, user, person, moved, newNumber)
                        + " old=" + oldDate + " new=" + newDate);
                Rollup.record(c, sheet, user, before);
                return find(c, sheet, claimId);
            }
        }
    }

    record DueByInput(String dueBy) {
    }

    /** The statuses a claim's due-by may be set in. */
    private static final List<String> DUE_BY_SETTABLE = List.of("DRAFT", "OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/due-by {dueBy: yyyy-mm-dd} -> the claim. A steward sets
     * a DRAFT, OPEN or PENDING claim's due-by directly. It stays as set: a holiday added later does
     * not move it. Overdue, the late charge, grace and the claim's period follow it. CLAIM_DUE_BY_SET
     * is audited (a claim line) ending old=<old due-by> new=<new due-by>. Refused (writing nothing)
     * for a date that is not one (400), anyone but a steward, any other status, or an old or new
     * due-by inside a closed period (409).
     */
    public static void setDueBy(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        DueByInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(DueByInput.class);
        LocalDate newDue = SheetController.parseDate(in == null ? null : in.dueBy());
        if (newDue == null) {
            throw new BadRequestResponse("the due-by must be a date yyyy-mm-dd");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                LocalDate oldDue;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects, due_by "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                        oldDue = rs.getDate(8).toLocalDate();
                    }
                }
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can set a claim's due-by");
                }
                if (!DUE_BY_SETTABLE.contains(status)) {
                    throw new ConflictResponse("a " + status + " claim's due-by cannot be set");
                }
                PeriodController.refuseIfClosed(c, sheet, oldDue);
                PeriodController.refuseIfClosed(c, sheet, newDue);
                String person = personName(c, sheet, personId);
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ? AND sheet_id = ? "
                                + "AND status = ? AND due_by = ?")) {
                    ps.setDate(1, Date.valueOf(newDue));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.setString(4, status);
                    ps.setDate(5, Date.valueOf(oldDue));
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim has changed");
                    }
                }
                Audit.record(claimLine("CLAIM_DUE_BY_SET", sheet, user, person, claim, number)
                        + " old=" + oldDue + " new=" + newDue);
                Rollup.record(c, sheet, user, before);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** Refused (409) when the claim's due-by, as fixed at its creation, falls inside a closed period. */
    private static void refuseIfDueInClosed(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT due_by FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    PeriodController.refuseIfClosed(c, sheet, rs.getDate(1).toLocalDate());
                }
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/comments {text} -> the claim. Adds a comment (trimmed) to a
     * claim of any status, kept with the user and the sheet's today; COMMENT_ADDED is audited (a claim
     * line) ending text=<text>. Refused (400, writing nothing) for an empty comment.
     */
    public static void addComment(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        CommentInput in = ctx.bodyAsClass(CommentInput.class);
        String text = in == null || in.text() == null ? "" : in.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("a comment cannot be empty");
        }
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String number;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, claim_number, corrects "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(6));
                        number = rs.getString(5);
                    }
                }
                String person = personName(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_comment (sheet_id, claim_id, by_user, on_date, text) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setString(3, user);
                    ps.setDate(4, Date.valueOf(today));
                    ps.setString(5, text);
                    ps.executeUpdate();
                }
                Audit.record(claimLine("COMMENT_ADDED", sheet, user, person, claim, number) + " text=" + text);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** The total of a claim's lines (quantity times unit amount, added up); null when it has none. */
    static BigDecimal linesTotal(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*), SUM(qty * unit) FROM claim_line WHERE sheet_id = ? AND claim_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 0 ? null : rs.getBigDecimal(2).setScale(2, RoundingMode.HALF_UP);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lines {label, qty, unit} -> the claim. Adds a line to a
     * DRAFT claim; the claim's amount becomes its lines' total. Adding a line counts as editing the
     * claim (it is kept as the claim's last editor). CLAIM_LINE_ADDED is audited (a claim line with
     * the new amount) ending label=<label> qty=<qty> unit=<unit>. Refused (400) for an empty label,
     * a quantity that is not a whole number of at least 1, or a unit amount that is not a number with
     * up to two decimals; refused (409) for a claim that is not a DRAFT, due by a date inside a closed
     * period, or locked by another user. A refusal writes nothing.
     */
    public static void addLine(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        LineInput in = ctx.bodyAsClass(LineInput.class);
        String label = in == null || in.label() == null ? "" : in.label().trim();
        String qtyText = in == null || in.qty() == null ? "" : in.qty().trim();
        String unitText = in == null || in.unit() == null ? "" : in.unit().trim();
        if (label.isEmpty()) {
            throw new BadRequestResponse("a line needs a label");
        }
        if (!QTY.matcher(qtyText).matches() || Integer.parseInt(qtyText) < 1) {
            throw new BadRequestResponse("a line's quantity is a whole number, at least 1");
        }
        if (!UNIT.matcher(unitText).matches()) {
            throw new BadRequestResponse("a line's unit amount is a number with up to two decimals");
        }
        int qty = Integer.parseInt(qtyText);
        BigDecimal unit = new BigDecimal(unitText).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Claim claim = find(c, sheet, claimId);
                if (!"DRAFT".equals(claim.status())) {
                    throw new ConflictResponse("only a DRAFT claim can have lines");
                }
                PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
                if (claim.lockedBy() != null && !claim.lockedBy().equals(user)) {
                    throw new ConflictResponse("the claim is being edited by " + claim.lockedBy());
                }
                BigDecimal before = linesTotal(c, sheet, claimId);
                BigDecimal amount = (before == null ? BigDecimal.ZERO : before)
                        .add(unit.multiply(BigDecimal.valueOf(qty))).setScale(2);
                Rollup.Snapshot snapshot = Rollup.snapshot(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setString(3, label);
                    ps.setInt(4, qty);
                    ps.setBigDecimal(5, unit);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setBigDecimal(1, amount);
                    ps.setString(2, user);
                    ps.setLong(3, claimId);
                    ps.setString(4, sheet);
                    ps.executeUpdate();
                }
                String person = personName(c, sheet, claim.personId());
                Valid now = new Valid(amount, LocalDate.parse(claim.date()), claim.note(), claim.corrects());
                Audit.record(claimLine("CLAIM_LINE_ADDED", sheet, user, person, now, claim.number())
                        + " label=" + label + " qty=" + qty + " unit=" + money(unit));
                Rollup.record(c, sheet, user, snapshot);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /** The body of an added proof: its kind, receipt or photo (blank for a receipt, not audited). */
    record ProofInput(String kind) {
    }

    /** The statuses a claim may gain a proof in. */
    private static final List<String> PROVABLE = List.of("DRAFT", "OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/proof -> the claim. Raises the claim's proofs count by one;
     * Its kind is receipt or photo (receipt when none
     * is given). CLAIM_PROOF_ADDED is audited, ending proofs=<count>, then kind=<kind> when one was given. Refused (409, writing nothing) for a SETTLED
     * or VOID claim, or a claim due by a date inside a closed period.
     */
    public static void addProof(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ProofInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(ProofInput.class);
        String kind = in == null || in.kind() == null || in.kind().isBlank() ? null : in.kind().trim();
        if (kind != null && !SettingController.KINDS.contains(kind)) {
            throw new BadRequestResponse("a proof's kind must be receipt or photo");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                int proofs;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, corrects, proofs "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(7));
                        status = rs.getString(5);
                        number = rs.getString(6);
                        proofs = rs.getInt(8);
                    }
                }
                if (!PROVABLE.contains(status)) {
                    throw new ConflictResponse("a " + status + " claim cannot gain a proof");
                }
                refuseIfDueInClosed(c, sheet, claimId);
                String person = personName(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET proofs = proofs + 1, proof_photos = proof_photos + ? "
                                + "WHERE id = ? AND sheet_id = ? AND status = ? AND proofs = ?")) {
                    ps.setInt(1, "photo".equals(kind) ? 1 : 0);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.setString(4, status);
                    ps.setInt(5, proofs);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim has changed");
                    }
                }
                Audit.record(claimLine("CLAIM_PROOF_ADDED", sheet, user, person, claim, number) + " proofs=" + (proofs + 1)
                        + (kind == null ? "" : " kind=" + kind));
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/resettle -> the claim. A steward re-settles a SETTLED
     * claim: its due is frozen again at the figure it would have today as an OPEN claim bound by no
     * statement (today's rates, grades, floor and late charge; null when no rate applies). Its status
     * log gains a SETTLED line and CLAIM_RESETTLED is audited, ending old=<previous> new=<new>. Refused
     * (409, writing nothing) for anyone but a steward, a claim that is not SETTLED, or a claim dated
     * inside a closed period.
     */
    public static void resettle(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                long personId;
                Valid claim;
                String status;
                String number;
                BigDecimal oldSettled;
                BigDecimal statedDue;
                boolean statedNa;
                boolean waived;
                LocalDate roundDate;
                LocalDate dueBy;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, amount, claim_date, note, status, claim_number, settled_due, stated_due, "
                                + "corrects, " + SettingController.ROUND_DATE + ", due_by, stated, stated_na, waived "
                                + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        personId = rs.getLong(1);
                        claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                                rs.getString(9));
                        status = rs.getString(5);
                        number = rs.getString(6);
                        oldSettled = rs.getBigDecimal(7);
                        statedDue = rs.getBigDecimal(8);
                        roundDate = rs.getDate(10).toLocalDate();
                        dueBy = rs.getDate(11).toLocalDate();
                        statedNa = boundNa(status, rs.getBoolean(12), rs.getBoolean(13));
                        waived = rs.getBoolean(14);
                    }
                }
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can re-settle a claim");
                }
                if (!"SETTLED".equals(status)) {
                    throw new ConflictResponse("a " + status + " claim cannot be re-settled");
                }
                PeriodController.refuseIfClosed(c, sheet, dueBy);
                SettingController.Late late = SettingController.late(c, sheet);
                // The figure it has now (as its log would show it), and the one it gets.
                BigDecimal oldDue = oldSettled; // the figure frozen when it was settled (n/a included)
                BigDecimal newDue = late.withCharge("OPEN", waived, personId, claim.amount(), claim.date(), dueBy,
                        currentDue(c, sheet, personId, claimId, claim.amount(), claim.date(), roundDate));
                String person = personName(c, sheet, personId);
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE claim SET settled_due = ? WHERE id = ? AND sheet_id = ? AND status = 'SETTLED'")) {
                        ps.setBigDecimal(1, newDue);
                        ps.setLong(2, claimId);
                        ps.setString(3, sheet);
                        if (ps.executeUpdate() == 0) {
                            throw new ConflictResponse("the claim's status has changed");
                        }
                    }
                    log(c, sheet, user, claimId);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record(claimLine("CLAIM_RESETTLED", sheet, user, person, claim, number)
                        + " old=" + (oldDue == null ? "n/a" : money(oldDue))
                        + " new=" + (newDue == null ? "n/a" : money(newDue)));
                WatchController.notifyWatchers(c, sheet, user, personId, person, number);
                Rollup.record(c, sheet, user, before);
                ctx.json(find(c, sheet, claimId));
            }
        }
    }

    record SplitInput(String amount) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/split {amount} -> the new claim. Splits an amount (more
     * than 0.00 and less than the claim's amount) off an OPEN claim: the claim keeps the rest and loses
     * any figure a statement bound it to; a new OPEN claim of the same person, date and note, with the
     * split-off amount, the next number, opened by the signed-in user, its due-by fixed now from the
     * terms in force on the date, and naming the original's number as split-from, is listed as the
     * person's newest claim. Refused (writing nothing): an amount that is not a number with up to two
     * decimals (400), not above 0.00 or not below the claim's amount, a claim that is not OPEN or is
     * deferred, an original claim due by a date in a closed period, or a user whose role may not open a claim (409).
     * Writes CLAIM_SPLIT (the original with its remaining amount, ending into=<new number>), then
     * CLAIM_OPENED for the new claim, then the ROLLUP/TOTALS lines.
     */
    public static void split(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        BigDecimal part = partAmount(ctx, "the amount to split off must be a number with up to two decimals");
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Split s;
                c.setAutoCommit(false);
                try {
                    s = splitOff(c, sheet, user, claimId, part);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                s.audit().run();
                ctx.json(new SplitResult(find(c, sheet, claimId), find(c, sheet, s.newId())));
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle-part {amount} -> {original, split}. Part-settles an
     * OPEN claim: the amount is split off exactly as split does, and the new claim is settled at once by
     * the signed-in user exactly as the settle button does (PENDING when the clerk limit says so). The
     * four-eyes rules and the proof rule are judged on the original claim (the new claim's opener is the
     * signed-in user, who may still part-settle it). A split or a settle that would be refused refuses
     * the whole action (writing nothing). Writes the split's lines (CLAIM_SPLIT, CLAIM_OPENED,
     * ROLLUP/TOTALS), then the settle's (CLAIM_SETTLED or CLAIM_PENDING, ROLLUP/TOTALS).
     */
    public static void settlePart(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        BigDecimal part = partAmount(ctx, "the amount to settle must be a number with up to two decimals");
        Transition settle = TRANSITIONS.get("settle");
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Claim settled;
                c.setAutoCommit(false);
                try {
                    // the settle's rules, four eyes and proof included, judged on the original claim
                    transition(c, sheet, user, claimId, settle, null, true, false);
                    Split s = splitOff(c, sheet, user, claimId, part);
                    // the new claim's own settle must go through too before anything is written
                    transition(c, sheet, user, s.newId(), settle, null, true, false, true);
                    s.audit().run();
                    settled = transition(c, sheet, user, s.newId(), settle, null, false, true, true);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                ctx.json(new SplitResult(find(c, sheet, claimId), settled));
            }
        }
    }

    /** The amount of a split or part-settle body: a number with up to two decimals (400 otherwise). */
    private static BigDecimal partAmount(Context ctx, String refusal) {
        SplitInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitInput.class);
        String text = in == null || in.amount() == null ? "" : in.amount().trim();
        if (!text.matches("\\d+(\\.\\d{1,2})?")) {
            throw new BadRequestResponse(refusal);
        }
        return new BigDecimal(text).setScale(2);
    }

    /** Writes the audit lines of a change once it is sure to go through. */
    private interface Auditing {
        void run() throws SQLException;
    }

    /** A split written but not yet audited: the new claim's id, and how to audit the split. */
    private record Split(long newId, Auditing audit) {
    }

    /**
     * Splits an amount off an OPEN claim (see split) within the connection's open transaction, refused
     * as split refuses; the caller commits (or not), then runs the returned audit (CLAIM_SPLIT,
     * CLAIM_OPENED, ROLLUP/TOTALS).
     */
    private static Split splitOff(Connection c, String sheet, String user, long claimId, BigDecimal part)
            throws SQLException {
        long personId;
        Valid claim;
        String status;
        String number;
        boolean deferred;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, amount, claim_date, note, status, claim_number, corrects, " + DEFERRED
                        + " FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim");
                }
                personId = rs.getLong(1);
                claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                        rs.getString(7));
                status = rs.getString(5);
                number = rs.getString(6);
                deferred = rs.getBoolean(8);
            }
        }
        if (!"OPEN".equals(status)) {
            throw new ConflictResponse("a " + status + " claim cannot be split");
        }
        if (deferred) {
            throw new ConflictResponse("a deferred claim cannot be split");
        }
        // judged by the original claim alone
        refuseIfDueInClosed(c, sheet, claimId);
        if (!SettingController.permitted(c, sheet, user, "open")) {
            throw new ConflictResponse("your role cannot open a claim, so it cannot split one");
        }
        if (part.signum() <= 0 || part.compareTo(claim.amount()) >= 0) {
            throw new ConflictResponse("the amount split off must be more than 0.00 and less than the claim's amount");
        }
        BigDecimal rest = claim.amount().subtract(part);
        String person = personName(c, sheet, personId);
        LocalDate dueBy = SettingController.dueBy(c, sheet, personId, claim.date());
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        long newId;
        String newNumber;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL, stated_na = FALSE "
                        + "WHERE id = ? AND sheet_id = ? AND status = 'OPEN' AND amount = ?")) {
            ps.setBigDecimal(1, rest);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.setBigDecimal(4, claim.amount());
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("the claim has changed");
            }
        }
        newNumber = null; // numbered when it is settled
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, status, "
                        + "claim_number, opened_by, split_from, late_entry, tags, terms) VALUES (?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, "
                        + "(SELECT o.late_entry FROM claim o WHERE o.id = ? AND o.sheet_id = ?), "
                        + "(SELECT o.tags FROM claim o WHERE o.id = ? AND o.sheet_id = ?), ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, part);
            ps.setDate(4, Date.valueOf(claim.date()));
            ps.setString(5, claim.note());
            ps.setDate(6, Date.valueOf(dueBy));
            ps.setString(7, newNumber);
            ps.setString(8, user);
            ps.setString(9, number);
            // a split is judged by the original claim alone: it is a late entry as that one is
            ps.setLong(10, claimId);
            ps.setString(11, sheet);
            // a split carries the original's tags
            ps.setLong(12, claimId);
            ps.setString(13, sheet);
            ps.setInt(14, SettingController.termsOf(c, sheet, personId, claim.date()));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
        }
        log(c, sheet, user, newId);
        String splitNumber = newNumber;
        return new Split(newId, () -> {
            Audit.record(claimLine("CLAIM_SPLIT", sheet, user, person,
                    new Valid(rest, claim.date(), claim.note()), number) + " into=" + (splitNumber == null ? "" : splitNumber));
            Audit.record(claimLine("CLAIM_OPENED", sheet, user, person,
                    new Valid(part, claim.date(), claim.note()), splitNumber));
            Rollup.record(c, sheet, user, before);
        });
    }

    /** The original claim after a split, and the new claim split off it. */
    record SplitResult(Claim original, Claim split) {
    }

    record ReassignInput(Long personId) {
    }

    /** The statuses a claim may be moved to another person from. */
    private static final List<String> REASSIGNABLE = List.of("DRAFT", "OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/reassign {personId} -> claim. A user whose role may reassign (perm-reassign; standing rule: a steward) moves a DRAFT,
     * OPEN or PENDING claim to another person on the sheet. It keeps its date and, if numbered, takes the next
     * number in the sequence it would be numbered in (see nextNumber; its old number is never reused), loses any
     * figure a statement bound it to (live again until its new person's next statement) and is listed
     * as its new person's newest claim. Refused (409, writing nothing) for a role not allowed to reassign, a
     * SETTLED or VOID claim, the same person, a person retired before the claim's date, or a claim
     * due by a date in a closed period. Writes CLAIM_REASSIGNED (the claim line with the new person, then
     * from=<old name> to=<new name>) and the ROLLUP/TOTALS lines that follow.
     */
    public static void reassign(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ReassignInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReassignInput.class);
        if (in == null || in.personId() == null) {
            throw new BadRequestResponse("name the person to move the claim to");
        }
        long toId = in.personId();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(reassignOne(c, sheet, user, claimId, toId, false));
        }
    }

    record BulkReassignInput(List<Long> ids, Long personId) {
    }

    record BulkReassignResult(int reassigned, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims/reassign {ids, personId} -> {reassigned, refused, claims}. Moves each
     * selected claim to the person, in list order, by the rules of moving one claim (who may, which
     * statuses, closed periods, retirement), each writing its CLAIM_REASSIGNED and rollup lines; a claim
     * already that person's is re-listed as their newest. Each that cannot be moved (or is not on the
     * sheet) is refused and left as it is. claims are the claims moved, as they are now, in move order.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkReassignInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkReassignInput.class);
        java.util.Set<Long> selected = new java.util.LinkedHashSet<>(
                in == null || in.ids() == null ? List.of() : in.ids());
        selected.remove(null);
        if (in == null || in.personId() == null) {
            throw new BadRequestResponse("name the person to move the claims to");
        }
        if (RoleController.isViewer(sheet, user) || SheetController.isArchived(sheet)) {
            ctx.json(new BulkReassignResult(0, selected.size(), List.of()));
            return;
        }
        long toId = in.personId();
        int done = 0;
        List<Claim> moved = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                personName(c, sheet, toId); // refuses a person not on the sheet
                for (long id : listOrder(c, sheet, selected)) {
                    try {
                        moved.add(reassignOne(c, sheet, user, id, toId, true));
                        done++;
                    } catch (io.javalin.http.HttpResponseException refused) {
                        // left as it is
                    }
                }
            }
        }
        ctx.json(new BulkReassignResult(done, selected.size() - done, moved));
    }

    /** The selected claims on the sheet, in list order (people in their list order, each person's claims newest first). */
    private static List<Long> listOrder(Connection c, String sheet, java.util.Set<Long> selected) throws SQLException {
        List<Long> ordered = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id FROM claim cl JOIN person p ON p.id = cl.person_id WHERE cl.sheet_id = ? ORDER BY p.position, cl.list_order DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (selected.contains(rs.getLong(1))) {
                        ordered.add(rs.getLong(1));
                    }
                }
            }
        }
        return ordered;
    }

    /** Moves one claim to a person, auditing it; a move that is not allowed is refused and writes nothing. */
    private static Claim reassignOne(Connection c, String sheet, String user, long claimId, long toId,
            boolean samePersonRelists) throws SQLException {
        synchronized (Audit.class) {
            long fromId;
            Valid claim;
            String status;
            String number;
            LocalDate dueBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, amount, claim_date, note, status, claim_number, corrects, due_by "
                            + "FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim");
                    }
                    fromId = rs.getLong(1);
                    claim = new Valid(rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                            rs.getString(7));
                    status = rs.getString(5);
                    number = rs.getString(6);
                    Date due = rs.getDate(8);
                    dueBy = due == null ? claim.date() : due.toLocalDate();
                }
            }
            if (!SettingController.permitted(c, sheet, user, "reassign")) {
                throw new ConflictResponse("your role cannot move a claim to another person");
            }
            if (!REASSIGNABLE.contains(status)) {
                throw new ConflictResponse("a " + status + " claim cannot be moved");
            }
            if (fromId == toId && !samePersonRelists) {
                throw new ConflictResponse("the claim is already that person's");
            }
            String from = personName(c, sheet, fromId);
            String to = personName(c, sheet, toId);
            refuseIfDueInClosed(c, sheet, claimId);
            PersonController.refuseIfRetired(c, sheet, toId, claim.date());
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            // a numbered claim takes the next number in its sequence; its old number is never reused
            String newNumber = number;
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                if (number != null) {
                    newNumber = nextNumber(c, sheet, dueBy);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET person_id = ?, stated = FALSE, stated_due = NULL, stated_na = FALSE, "
                                + "claim_number = ?, list_order = NEXT VALUE FOR claim_list_order "
                                + "WHERE id = ? AND sheet_id = ? AND status = ? AND person_id = ?")) {
                    ps.setLong(1, toId);
                    ps.setString(2, newNumber);
                    ps.setLong(3, claimId);
                    ps.setString(4, sheet);
                    ps.setString(5, status);
                    ps.setLong(6, fromId);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the claim has changed");
                    }
                }
                // a share the claim's new person held of it is theirs outright now
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM claim_share WHERE claim_id = ? AND person_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setLong(2, toId);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(auto);
            }
            Audit.record(claimLine("CLAIM_REASSIGNED", sheet, user, to, claim, newNumber)
                    + " from=" + from + " to=" + to);
            Rollup.record(c, sheet, user, before);
            return find(c, sheet, claimId);
        }
    }

    private static Valid valid(Context ctx, String sheet) throws SQLException {
        return valid(ctx.bodyAsClass(ClaimInput.class), sheet);
    }

    static Valid valid(ClaimInput in, String sheet) throws SQLException {
        String amount = in == null || in.amount() == null ? "" : in.amount().trim();
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("amount must be a number 0.00 or more with up to two decimals");
        }
        String dateText = in == null || in.date() == null ? "" : in.date().trim();
        LocalDate date;
        if (dateText.isEmpty()) {
            date = SheetController.today(sheet); // refuses an unknown sheet
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate entry = SettingController.entryDate(c, sheet);
                if (entry != null) {
                    date = entry;
                }
            }
        } else {
            date = SheetController.parseDate(dateText);
            if (date == null) {
                throw new BadRequestResponse("date must be yyyy-mm-dd");
            }
            SheetController.today(sheet); // refuses an unknown sheet
        }
        String note = in == null || in.note() == null ? "" : in.note().trim();
        BigDecimal value = new BigDecimal(amount).setScale(2);
        String correctsText = in == null || in.corrects() == null ? "" : in.corrects().trim();
        String corrects = null;
        if (!correctsText.isEmpty()) {
            if (correctsText.length() > 600) {
                throw new BadRequestResponse("corrects must be the number of a settled claim");
            }
            corrects = correctsText;
        }
        if (isCorrection(value) && corrects == null) {
            throw new BadRequestResponse("a negative amount is a correction and must name the settled claim it corrects");
        }
        if (!isCorrection(value) && corrects != null) {
            throw new BadRequestResponse("only a correction (a negative amount) corrects a claim");
        }
        String refText = in == null || in.ref() == null ? "" : in.ref().trim();
        if (refText.length() > 600) {
            throw new BadRequestResponse("a reference is at most 600 characters");
        }
        List<String> tags = tagList(in == null ? null : in.tags());
        for (String t : tags) {
            if (t.length() > 600) {
                throw new BadRequestResponse("a tag is at most 600 characters");
            }
        }
        if (tagsText(tags) != null && tagsText(tags).length() > 2000) {
            throw new BadRequestResponse("the tags are at most 2000 characters together");
        }
        return new Valid(value, date, note, corrects, refText.isEmpty() ? null : refText, tags);
    }

    /** Tags as given (comma separated): each trimmed and lower-cased, blanks and repeats dropped, sorted. */
    static List<String> tagList(String text) {
        if (text == null) {
            return List.of();
        }
        java.util.TreeSet<String> set = new java.util.TreeSet<>();
        for (String t : text.split(",")) {
            String tag = t.trim().toLowerCase(java.util.Locale.ROOT);
            if (!tag.isEmpty()) {
                set.add(tag);
            }
        }
        return List.copyOf(set);
    }

    /** The tags as stored: comma joined, sorted; null for none. */
    static String tagsText(List<String> tags) {
        return tags.isEmpty() ? null : String.join(",", tags);
    }

    /** The ` tags=<tags>` CLAIM_ADDED ends with when the claim has tags; empty otherwise. */
    static String tagsField(Valid in) {
        return in.tags().isEmpty() ? "" : " tags=" + tagsText(in.tags());
    }

    /** Keeps tags as used on the sheet, for its per-tag due-totals. */
    static void keepTags(Connection c, String sheet, List<String> tags) throws SQLException {
        for (String t : tags) {
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_tag (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, t);
                ps.executeUpdate();
            }
        }
    }

    /** GET /api/sheets/{id}/tags -> every tag ever used on the sheet, sorted. */
    public static void tags(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<String> tags = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT tag FROM sheet_tag WHERE sheet_id = ? ORDER BY tag")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tags.add(rs.getString(1));
                }
            }
        }
        ctx.json(tags);
    }

    /** The key a reference is compared by (without regard to case); null for no reference. */
    static String refKey(String ref) {
        return ref == null ? null : ref.toLowerCase(java.util.Locale.ROOT);
    }

    /** The ` ref=<reference>` CLAIM_ADDED ends with when the claim has a reference; empty otherwise. */
    static String refField(Valid in) {
        return in.ref() == null ? "" : " ref=" + in.ref();
    }

    /** A reference already used by another claim of the sheet (without regard to case) is refused (409). */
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
                    throw new ConflictResponse("the reference " + ref + " is already used on the sheet");
                }
            }
        }
    }

    /** Whether an amount makes its claim a correction: it is below zero. */
    static boolean isCorrection(BigDecimal amount) {
        return amount.signum() < 0;
    }

    /**
     * A correction is refused (409) unless the number it corrects is a SETTLED claim of the same
     * person, and unless it is within what remains of that claim: its amount less the amounts of the
     * corrections already made against it (VOID or DELETED ones, and the claim being edited, left out).
     */
    private static void refuseUnlessCorrectable(Connection c, String sheet, long personId, Valid in, Long editedId)
            throws SQLException {
        if (in.corrects() == null) {
            return;
        }
        BigDecimal target;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, in.corrects());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new ConflictResponse("claim " + in.corrects() + " is not a settled claim of this person");
                }
                target = rs.getBigDecimal(1);
            }
        }
        BigDecimal corrected;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM claim WHERE sheet_id = ? AND corrects = ? "
                        + "AND status NOT IN ('VOID', 'DELETED') AND (? IS NULL OR id <> ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, in.corrects());
            if (editedId == null) {
                ps.setNull(3, java.sql.Types.BIGINT);
                ps.setNull(4, java.sql.Types.BIGINT);
            } else {
                ps.setLong(3, editedId);
                ps.setLong(4, editedId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                corrected = rs.getBigDecimal(1);
            }
        }
        // corrections are negative: what remains is the target plus their (negative) sum
        BigDecimal remaining = target.add(corrected);
        if (in.amount().negate().compareTo(remaining) > 0) {
            throw new ConflictResponse("the correction exceeds what remains of claim " + in.corrects() + ", "
                    + money(remaining.max(BigDecimal.ZERO)));
        }
    }

    /** The current name of a person on the sheet; refused (404) when there is no such person. */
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

    /**
     * A claim amount's due now: times its person's grade's rate in force on the claim's date (the
     * one with the latest from-date on or before it, unless its to-date is before the date) / 100, rounded to cents by roundDate against the
     * sheet's policy date (half up before it, half to even on or after) — the rate figure, before
     * any late charge and the floor (see {@link SettingController.Late#withCharge}); null when no
     * rate of the grade applies on that date.
     */
    static BigDecimal currentDue(Connection c, String sheet, long personId, Long claimId, BigDecimal amount,
            LocalDate date, LocalDate roundDate) throws SQLException {
        return rateOf(c, sheet, personId, claimId, amount, date, roundDate, false);
    }

    /**
     * Whether the rate that would apply to a claim of the person dated date (the one with the latest
     * from-date on or before it, of the grade in force then) ended before that date.
     */
    static boolean rateEnded(Connection c, String sheet, long personId, Long claimId, LocalDate date) throws SQLException {
        return rateOf(c, sheet, personId, claimId, BigDecimal.ONE, date, date, true) != null;
    }

    /**
     * Whether a statement binds the claim to n/a: it is stated, its statement found that the rate
     * that would apply had ended.
     */
    static boolean boundNa(String status, boolean stated, boolean statedNa) {
        return stated && statedNa;
    }

    /** currentDue; or, when ended, a non-null value exactly when the rate that would apply has ended. */
    private static BigDecimal rateOf(Connection c, String sheet, long personId, Long claimId, BigDecimal amount,
            LocalDate date, LocalDate roundDate, boolean ended) throws SQLException {
        long added = RateController.IN_FORCE; // no claim: the rate in force
        if (claimId != null) {
            try (PreparedStatement ps = c.prepareStatement("SELECT added_seq FROM claim WHERE id = ?")) {
                ps.setLong(1, claimId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        added = rs.getLong(1);
                    }
                }
            }
        }
        String grade;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + PersonController.gradeOn("p.id", "CAST(? AS DATE)") + " FROM person p WHERE p.id = ? AND p.sheet_id = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getString(1) == null) {
                    return null;
                }
                grade = rs.getString(1);
            }
        }
        RateController.Chain chain = RateController.chain(c, sheet);
        if (ended) {
            return chain.ended(grade, date, added) ? BigDecimal.ONE : null; // the rate that would apply ended before the date
        }
        BigDecimal rate = chain.on(grade, date, added);
        return rate == null ? null
                : amount.multiply(rate).divide(BigDecimal.valueOf(100), 2,
                        SettingController.rounding(SettingController.dated(c, sheet), SettingController.policyDate(c, sheet), roundDate));
    }

    /**
     * Writes a line of a claim's status log for the status it has now (in the caller's transaction,
     * if any): the user, the sheet's today, and the claim's due as computed now — the figure fixed
     * when settled, otherwise its statement's bound figure or its live figure,
     * with any late charge on top; null (n/a) with no figure.
     */
    static void log(Connection c, String sheet, String user, long claimId) throws SQLException {
        BigDecimal due = dueOf(c, sheet, claimId);
        LocalDate today = SettingController.late(c, sheet).today();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, on_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, getStatus(c, sheet, claimId));
            ps.setString(4, user);
            ps.setDate(5, today == null ? null : Date.valueOf(today));
            ps.setBigDecimal(6, due);
            ps.executeUpdate();
        }
    }

    /** The claim's status as the connection sees it. */
    private static String getStatus(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT status FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim");
                }
                return rs.getString(1);
            }
        }
    }

    /**
     * The claim's due as computed now on the connection (live, or on a view of the sheet as of a
     * date): the figure fixed when settled, otherwise its statement's bound figure or its live
     * figure, with any late charge on top; null (n/a) with no figure.
     */
    static BigDecimal dueOf(Connection c, String sheet, long claimId) throws SQLException {
        long personId;
        BigDecimal amount;
        LocalDate date;
        String status;
        BigDecimal settledDue;
        BigDecimal statedDue;
        boolean statedNa;
        LocalDate roundDate;
        LocalDate dueBy;
        boolean waived;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, amount, claim_date, status, settled_due, stated_due, "
                        + SettingController.ROUND_DATE + ", due_by, stated, stated_na, waived FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim");
                }
                personId = rs.getLong(1);
                amount = rs.getBigDecimal(2);
                date = rs.getDate(3).toLocalDate();
                status = rs.getString(4);
                settledDue = rs.getBigDecimal(5);
                statedDue = rs.getBigDecimal(6);
                roundDate = rs.getDate(7).toLocalDate();
                dueBy = rs.getDate(8).toLocalDate();
                statedNa = boundNa(status, rs.getBoolean(9), rs.getBoolean(10));
                waived = rs.getBoolean(11);
            }
        }
        SettingController.Late late = SettingController.late(c, sheet);
        BigDecimal due = settledDue != null ? settledDue
                : statedDue != null ? statedDue // bound as shown, late charge included
                : late.withCharge(status, waived, personId, amount, date, dueBy,
                        statedNa ? null
                        : currentDue(c, sheet, personId, claimId, amount, date, roundDate));
        return due;
    }

    /**
     * The claim's due as it stood at the end of date, that date standing in for the sheet's today:
     * worked out on the sheet as it stood then ({@link SheetHistory#view}), as the as-of view works
     * it out. Refused (409) when the claim was not on the sheet then. Call inside
     * {@code synchronized (Audit.class)}, on a connection seeing the live sheet.
     */
    static BigDecimal dueAsOf(Connection c, String sheet, long claimId, LocalDate date) throws SQLException {
        String schema = SheetHistory.view(c, sheet, date);
        if (schema == null) {
            throw new NotFoundResponse("no such sheet");
        }
        try (Statement st = c.createStatement()) {
            st.execute("SET SCHEMA " + schema);
            AsOfView.setAsOf(date); // ancestors' rates as of the date too
            try {
                boolean existed;
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        existed = rs.next();
                    }
                }
                if (!existed) {
                    throw new ConflictResponse("the claim was not on the sheet on " + date);
                }
                return dueOf(c, sheet, claimId);
            } finally {
                AsOfView.setAsOf(null);
                st.execute("SET SCHEMA PUBLIC");
                SheetHistory.drop(c, schema);
            }
        }
    }

    /**
     * Hands out the next claim number for a claim due by date (its period is its due-by's), within the caller's transaction:
     * while period numbering is on (see {@link SettingController#periodNumbering}) the next number in
     * its period's sequence, "<period name>-<n>", or "X-<n>" in the no-period sequence; otherwise the
     * next sheet-wide number "FY<yyyy>-<n>", counting from 1 within the fiscal year (by the sheet's
     * fiscal-start-month) of the due-by date, shared by every sheet of the sheet's tree (its topmost
     * ancestor and all that one's descendants): one more than the last given in that fiscal year
     * anywhere in the tree. Numbers given before (plain "1", "2", ...) stay. Each sequence never
     * reuses a number.
     */
    static String nextNumber(Connection c, String sheet, LocalDate date) throws SQLException {
        if (SettingController.periodNumbering(c, sheet)) {
            Long periodId = null;
            String periodName = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                ps.setDate(3, Date.valueOf(date));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        periodId = rs.getLong(1);
                        periodName = rs.getString(2);
                    }
                }
            }
            String key = periodId == null ? "none" : "period:" + periodId;
            int n;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last_number FROM claim_sequence WHERE sheet_id = ? AND seq_key = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setString(2, key);
                try (ResultSet rs = ps.executeQuery()) {
                    n = rs.next() ? rs.getInt(1) + 1 : 1;
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_sequence (sheet_id, seq_key, last_number) KEY (sheet_id, seq_key) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, key);
                ps.setInt(3, n);
                ps.executeUpdate();
            }
            return (periodName == null ? "X" : periodName) + "-" + n;
        }
        // The sheets of a tree (the sheet's topmost ancestor and all its descendants, read live)
        // share one sheet-wide sequence: the next number follows the last one given anywhere in it.
        List<String> up = RateController.ancestors(c, sheet, Integer.MAX_VALUE);
        String root = up.isEmpty() ? sheet : up.get(up.size() - 1);
        List<String> tree = new ArrayList<>();
        tree.add(root);
        tree.addAll(ConsolidatedController.descendants(c, root));
        if (!tree.contains(sheet)) {
            tree.add(sheet);
        }
        // The sequence restarts each fiscal year: the fiscal year (of this sheet's fiscal-start-month)
        // the date falls in, named FY<yyyy> by the calendar year of its first day. Each sheet keeps the
        // last number it gave in each fiscal year (claim_sequence, seq_key "fy:FY<yyyy>"); the tree's
        // sheet rows are locked so two openings anywhere in the tree never take the same number.
        int startMonth = SettingController.fiscalStartMonth(c, sheet);
        int fyYear = date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1;
        String fy = "FY" + fyYear;
        String key = "fy:" + fy;
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ANY(?) FOR UPDATE")) {
            ps.setArray(1, c.createArrayOf("VARCHAR", tree.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                boolean found = false;
                while (rs.next()) {
                    found |= sheet.equals(rs.getString(1));
                }
                if (!found) {
                    throw new NotFoundResponse("no such sheet");
                }
            }
        }
        int last = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT MAX(last_number) FROM claim_sequence WHERE sheet_id = ANY(?) AND seq_key = ?")) {
            ps.setArray(1, c.createArrayOf("VARCHAR", tree.toArray()));
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    last = rs.getInt(1);
                }
            }
        }
        int n = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_sequence (sheet_id, seq_key, last_number) KEY (sheet_id, seq_key) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setInt(3, n);
            ps.executeUpdate();
        }
        return fy + "-" + n;
    }

    /**
     * An audit line for a claim change: event, sheet, user, then person, amount, date, and the claim's
     * number when it has one.
     */
    static String claimLine(String event, String sheet, String user, String person, Valid in,
            String number) {
        return event + " sheet=" + sheet + " by=" + user + " person=" + person
                + " amount=" + money(in.amount()) + " date=" + in.date()
                + (number == null ? "" : " number=" + number);
    }

    static String moneyOrNull(BigDecimal amount) {
        return amount == null ? null : money(amount);
    }

    static String money(BigDecimal amount) {
        return amount.setScale(2).toPlainString();
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
