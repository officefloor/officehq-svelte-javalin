package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A person's claims: an amount (up to two decimals), a date, a note and a status. A claim with a
 * negative amount is a correction: it names, by number, a SETTLED claim of the same person that it
 * corrects; its due is its amount times the rate, with no floor and no late charge.
 * A claim starts as DRAFT; it can be opened (OPEN) and then settled (SETTLED), taking its number then; a DRAFT, OPEN or
 * PENDING claim can be voided (VOID). A clerk's settle of a claim whose due is above the clerk limit
 * puts it PENDING instead: a steward other than its opener approves it (SETTLED) or rejects it with a
 * reason (back to OPEN). A PENDING claim is otherwise handled like an OPEN one, except that no
 * statement binds it. SETTLED and VOID are final, except that a steward can re-settle a SETTLED
 * claim (freezing its due again at today's figure), and can void a SETTLED claim (not in a closed
 * period) within 7 days of its settlement: it keeps its frozen figure, which then counts in no total. A steward can move a DRAFT, OPEN or PENDING claim
 * to another person: it keeps its date, keeps any number it already has (a claim not yet settled has none), loses any figure a statement bound it to and is
 * listed as its new person's newest claim. Only a DRAFT can be edited; a voided claim keeps
 * its number. A DRAFT (not in a closed period) can be deleted (DELETED): it counts nowhere and
 * cannot be edited, opened or voided; on the same sheet-today it was deleted it can be restored
 * to a DRAFT, on a later day not.
 * <p>
 * A claim whose due is above the review threshold in force on its date goes to REVIEW when opened
 * instead of OPEN: it records who opened it but has no number. Only a steward reviews it, making it
 * OPEN, still with no number. A REVIEW claim counts in no total, cannot be edited, settled or split,
 * and can be voided.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("-?(?:\\d+(\\.\\d{1,2})?|\\.\\d{1,2})");

    /** A status change: the statuses it may start from, the status it leads to and its audit event. */
    private record Transition(Set<String> from, String to, String event) {
    }

    /** The permission matrix's action for each status change it covers. */
    private static final Map<String, String> PERMISSION = Map.of(
            "CLAIM_OPENED", "open", "CLAIM_SETTLED", "settle", "CLAIM_VOIDED", "void");

    private static final Map<String, Transition> TRANSITIONS = Map.of(
            "open", new Transition(Set.of("DRAFT"), "OPEN", "CLAIM_OPENED"),
            "settle", new Transition(Set.of("OPEN"), "SETTLED", "CLAIM_SETTLED"),
            "approve", new Transition(Set.of("PENDING"), "SETTLED", "CLAIM_APPROVED"),
            "reject", new Transition(Set.of("PENDING"), "OPEN", "CLAIM_REJECTED"),
            "review", new Transition(Set.of("REVIEW"), "OPEN", "CLAIM_REVIEWED"),
            "void", new Transition(Set.of("DRAFT", "OPEN", "PENDING", "SETTLED", "REVIEW"), "VOID", "CLAIM_VOIDED"),
            "delete", new Transition(Set.of("DRAFT"), "DELETED", "CLAIM_DELETED"),
            "restore", new Transition(Set.of("DELETED"), "DRAFT", "CLAIM_RESTORED"));

    /** How many days after its settlement (the status log's SETTLED date) a steward may void a settled claim. */
    private static final int VOID_SETTLED_DAYS = 7;

    /** Whether a claim of {@code status} counts as open: OPEN, or PENDING a steward's approval. */
    static boolean isOpen(String status) {
        return "OPEN".equals(status) || "PENDING".equals(status);
    }

    /** Whether a claim is bound by its person's last statement: stated (PENDING included). */
    static boolean bound(String status, boolean stated) {
        return stated;
    }

    /**
     * Whether the claim (alias {@code cl}) is deferred: its deferred-until date is after the sheet's
     * today and no statement binds it. Until then it counts in no total, is not overdue, cannot be
     * settled and no statement binds it. A deferral of a bound claim takes effect only once the
     * binding ends (the statement is cancelled, or the next statement leaves it unbound).
     */
    static final String DEFERRED_CL = "(cl.deferred_until IS NOT NULL AND NOT cl.stated AND cl.deferred_until >"
            + " (SELECT s.today FROM sheet s WHERE s.id = cl.sheet_id))";

    /**
     * Whether a claim deferred until {@code until} (null: never) is deferred on {@code today}: not
     * while a statement binds it ({@code stated}).
     */
    static boolean deferred(String until, boolean stated, LocalDate today) {
        return !stated && until != null && LocalDate.parse(until).isAfter(today);
    }

    /** A rejection's reason. */
    public record RejectInput(String reason) {
    }

    /** A settle's as-of date (yyyy-mm-dd); blank: settle at the sheet's today. */
    public record SettleInput(String on) {
    }

    /** A settle as of a past date: the date, and the claim's due as it stood at the end of it. */
    private record SettleOn(LocalDate on, BigDecimal due) {
    }

    private ClaimController() {
    }

    /**
     * {@code corrects}: the number of the settled claim a correction corrects; blank for any other claim.
     * {@code ref}: the claim's external reference, unique on the sheet without regard to case; blank: none.
     */
    public record ClaimInput(String amount, String date, String note, String corrects, String ref, String tags) {

        /** An input without tags. */
        public ClaimInput(String amount, String date, String note, String corrects, String ref) {
            this(amount, date, note, corrects, ref, null);
        }
    }

    /**
     * A claim as sent to the screen; {@code amount} is a string with two decimals. {@code settledDue}
     * is the due fixed when the claim was settled (two decimals), or null when it has none.
     * {@code stated} tells whether the person's last statement bound the claim, and {@code statedDue}
     * is the figure it was bound to (null when it had none). {@code dueBy} is fixed when the claim is
     * created: its date plus its person's own terms, else those of their grade in force on that date,
     * else the sheet's in force on that date.
     * {@code deferredUntil} is the date the claim was last deferred to (null when never); it is
     * deferred while that date is after the sheet's today. {@code proofs} is the claim's proofs count.
     * {@code remindedOn} is the sheet's today the claim was last reminded on (null when never).
     * {@code ref} is the claim's external reference (null when none).
     * {@code tags} are the claim's tags, sorted and comma separated (null when none).
     * {@code comments} are the claim's comments, oldest first.
     * {@code lines} are the claim's lines, oldest first; a claim with lines has their total as its amount.
     * {@code waived} tells whether a steward waived the claim's late charge: it bears none from then on.
     * {@code held} tells whether the claim is held: while live it then counts in no total unless bound.
     */
    public record Claim(long id, long personId, String amount, String date, String note, String status,
            String number, String settledDue, String openedBy, boolean stated, String statedDue,
            String corrects, String dueBy, List<LogEntry> log, String deferredUntil, int proofs, String splitFrom,
            boolean lateEntry, String remindedOn, String ref, String tags, List<Comment> comments, Integer batch,
            List<Line> lines, boolean waived, int proofPhotos, boolean held, List<ShareController.Share> shares,
            String reviewUser) {

        /** A claim whose review assignment is not known here; {@link ClaimController#withLog} reads it from the store. */
        Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<LogEntry> log, String deferredUntil, int proofs, String splitFrom,
                boolean lateEntry, String remindedOn, String ref, String tags, List<Comment> comments, Integer batch,
                List<Line> lines, boolean waived, int proofPhotos, boolean held, List<ShareController.Share> shares) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, proofs, splitFrom, lateEntry, remindedOn, ref, tags, comments,
                    batch, lines, waived, proofPhotos, held, shares, null);
        }

        /** The claim with the user its review is assigned to. */
        Claim withReviewUser(String user) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lateEntry, remindedOn,
                    ref, tags, comments, batch, lines, waived, proofPhotos, held, shares, user);
        }

        /** A claim whose shares are not known here; {@link ClaimController#withLog} reads them from the store. */
        Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<LogEntry> log, String deferredUntil, int proofs, String splitFrom,
                boolean lateEntry, String remindedOn, String ref, String tags, List<Comment> comments, Integer batch,
                List<Line> lines, boolean waived, int proofPhotos, boolean held) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, proofs, splitFrom, lateEntry, remindedOn, ref, tags, comments,
                    batch, lines, waived, proofPhotos, held, List.of());
        }

        /** How many of the claim's proofs are receipts: every proof that is not a photo. */
        @com.fasterxml.jackson.annotation.JsonProperty("proofReceipts")
        public int proofReceipts() {
            return proofs - proofPhotos;
        }

        /** A claim whose reminded date and reference are not known here; {@link ClaimController#withLog} reads them from the store. */
        Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<LogEntry> log, String deferredUntil, int proofs, String splitFrom,
                boolean lateEntry) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, proofs, splitFrom, lateEntry, null, null, null, List.of(), null, List.of(), false, 0, false);
        }

        /** The claim with its status log, reminded date and reference. */
        Claim withLog(List<LogEntry> entries, String reminded, String reference, String tagged,
                List<Comment> written, Integer settleBatch, List<Line> itemised, boolean isWaived, int photos,
                boolean isHeld, List<ShareController.Share> held, String reviewer) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, entries, deferredUntil, proofs, splitFrom, lateEntry, reminded,
                    reference, tagged, written, settleBatch, itemised, isWaived, photos, isHeld, held, reviewer);
        }
    }

    /** A comment on a claim: who wrote it, the sheet's today when it was written, and its text. */
    public record Comment(String by, String date, String text) {
    }

    /** The text of a comment to add. */
    public record CommentInput(String text) {
    }

    /** A line of a claim: a label, a whole quantity (at least 1) and a unit amount (two decimals). */
    public record Line(String label, int qty, String unit) {
    }

    /** A line to add, as typed: a label, a quantity and a unit amount. */
    public record LineInput(String label, String qty, String unit) {
    }

    private static final Pattern QTY = Pattern.compile("\\d{1,9}");

    private static final Pattern UNIT = Pattern.compile("(?:\\d{1,15}(\\.\\d{1,2})?|\\.\\d{1,2})");

    /**
     * A line of a claim's status log: the status, who changed it, the sheet's today then and the
     * claim's due as computed then (two decimals; null: n/a).
     */
    public record LogEntry(String status, String by, String date, String due) {
    }

    /** {@code corrects} is the number of the claim a correction corrects; null for any other claim. */
    record Valid(BigDecimal amount, LocalDate date, String note, String corrects) {
    }

    /** Whether an amount is a correction's: below zero. */
    static boolean isCorrection(BigDecimal amount) {
        return amount.signum() < 0;
    }

    /** GET /api/sheets/{id}/claims — every claim on the sheet, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Claim> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM claim WHERE sheet_id = ? ORDER BY listed DESC")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(row(rs));
                    }
                }
            }
            out = withLogs(c, sheet, out);
        }
        ctx.json(out);
    }

    /**
     * Writes a line of the claim's status log, inside the caller's transaction once the claim holds
     * its new status: the status, who changed it, the sheet's today and the claim's due as it is now.
     */
    private static void log(Connection c, String sheet, long claimId, String status, String by) throws SQLException {
        BigDecimal due = Rollup.figureOf(c, sheet, claimId);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            ps.setString(4, by);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.setBigDecimal(6, due == null ? null : due.setScale(2));
            ps.executeUpdate();
        }
    }

    /** The sheet's claims' status logs, by claim id, each oldest first. */
    private static Map<Long, List<LogEntry>> logs(Connection c, String sheet, Long claimId) throws SQLException {
        Map<Long, List<LogEntry>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, log_date, due FROM claim_log WHERE sheet_id = ?"
                        + (claimId == null ? "" : " AND claim_id = ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (claimId != null) {
                ps.setLong(2, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new LogEntry(rs.getString(2),
                            rs.getString(3), rs.getDate(4).toLocalDate().toString(), money(rs.getBigDecimal(5))));
                }
            }
        }
        return out;
    }

    /** The sheet's claims' comments (or one claim's), by claim id, each oldest first. */
    private static Map<Long, List<Comment>> comments(Connection c, String sheet, Long claimId) throws SQLException {
        Map<Long, List<Comment>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, by_user, comment_date, text FROM claim_comment WHERE sheet_id = ?"
                        + (claimId == null ? "" : " AND claim_id = ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (claimId != null) {
                ps.setLong(2, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Comment(rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4)));
                }
            }
        }
        return out;
    }

    /** The sheet's claims' lines (or one claim's), by claim id, each oldest first. */
    private static Map<Long, List<Line>> lines(Connection c, String sheet, Long claimId) throws SQLException {
        Map<Long, List<Line>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, label, qty, unit FROM claim_line WHERE sheet_id = ?"
                        + (claimId == null ? "" : " AND claim_id = ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (claimId != null) {
                ps.setLong(2, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Line(rs.getString(2),
                            rs.getInt(3), rs.getBigDecimal(4).setScale(2).toPlainString()));
                }
            }
        }
        return out;
    }

    /** The total of the claim's lines (quantity times unit amount, added up); null when it has none. */
    private static BigDecimal linesTotal(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*), COALESCE(SUM(qty * unit), 0) FROM claim_line WHERE sheet_id = ? AND claim_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 0 ? null : rs.getBigDecimal(2).setScale(2, RoundingMode.UNNECESSARY);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/line — adds a line to a DRAFT claim (not in a closed
     * period, nor locked by another user): a label, a whole quantity of at least 1 and a unit amount
     * with up to two decimals. The claim's amount becomes its lines' total, and the line counts as an
     * edit of the claim. CLAIM_LINE_ADDED is audited, naming the claim with its new amount and ending
     * {@code label=<label> qty=<qty> unit=<unit>}. Refused (400/404/409) before anything is written.
     */
    public static void addLine(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        LineInput body = ctx.bodyAsClass(LineInput.class);
        String label = body == null || body.label() == null ? "" : body.label().trim();
        String qtyText = body == null || body.qty() == null ? "" : body.qty().trim();
        String unitText = body == null || body.unit() == null ? "" : body.unit().trim();
        if (label.isEmpty()) {
            throw new BadRequestResponse("A line needs a label");
        }
        if (label.length() > 200) {
            throw new BadRequestResponse("A line's label is at most 200 characters");
        }
        if (!QTY.matcher(qtyText).matches() || Integer.parseInt(qtyText) < 1) {
            throw new BadRequestResponse("A line's quantity must be a whole number of at least 1");
        }
        if (!UNIT.matcher(unitText).matches()) {
            throw new BadRequestResponse("A line's unit amount must be a number with up to two decimals");
        }
        int qty = Integer.parseInt(qtyText);
        BigDecimal unit = new BigDecimal(unitText).setScale(2);
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!"DRAFT".equals(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be edited");
            }
            PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
            ClaimLockController.requireNotLockedByOther(c, sheet, claimId, by);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit, line_date) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setString(3, label);
                ps.setInt(4, qty);
                ps.setBigDecimal(5, unit);
                ps.setDate(6, Date.valueOf(SheetController.today(c, sheet)));
                ps.executeUpdate();
            }
            BigDecimal amount = linesTotal(c, sheet, claimId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, amount);
                ps.setString(2, by);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            Claim claim = new Claim(was.id(), was.personId(), amount.toPlainString(), was.date(), was.note(),
                    was.status(), was.number(), was.settledDue(), was.openedBy(), was.stated(), was.statedDue(),
                    was.corrects(), was.dueBy(), List.of(), was.deferredUntil(), was.proofs(), was.splitFrom(),
                    was.lateEntry());
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                    "date=" + claim.date()));
            if (claim.number() != null) {
                fields.add("number=" + claim.number());
            }
            fields.add("label=" + label);
            fields.add("qty=" + qty);
            fields.add("unit=" + unit.toPlainString());
            Audit.change("CLAIM_LINE_ADDED", sheet, by, fields.toArray(String[]::new));
            before.audit(c, by);
            return withLog(c, sheet, claim);
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/comment — adds a comment to the claim, kept with the
     * signed-in user and the sheet's today; COMMENT_ADDED is audited, naming the claim like every
     * claim line and ending {@code text=<text>}. A blank comment is refused (400) before anything is
     * written.
     */
    public static void addComment(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        CommentInput body = ctx.bodyAsClass(CommentInput.class);
        String text = body == null || body.text() == null ? "" : body.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("A comment cannot be empty");
        }
        if (text.length() > 2000) {
            throw new BadRequestResponse("A comment is at most 2000 characters");
        }
        Claim saved = Database.transaction(c -> {
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setString(3, by);
                ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
                ps.setString(5, text);
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + was.amount(),
                    "date=" + was.date()));
            if (was.number() != null) {
                fields.add("number=" + was.number());
            }
            fields.add("text=" + text);
            Audit.change("COMMENT_ADDED", sheet, by, fields.toArray(String[]::new));
            return withLog(c, sheet, was);
        });
        ctx.json(saved);
    }

    /** The claim with its status log, reminded date and reference read from the store. */
    static Claim withLog(Connection c, String sheet, Claim claim) throws SQLException {
        String reminded = null;
        String reference = null;
        String tagged = null;
        Integer settleBatch = null;
        boolean waived = false;
        int photos = 0;
        boolean held = false;
        String reviewer = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT reminded_on, ref, tags, settle_batch, waived, proof_photos, held, review_user FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claim.id());
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    reminded = date(rs.getDate(1));
                    reference = rs.getString(2);
                    tagged = rs.getString(3);
                    settleBatch = rs.getObject(4, Integer.class);
                    waived = rs.getBoolean(5);
                    photos = rs.getInt(6);
                    held = rs.getBoolean(7);
                    reviewer = rs.getString(8);
                }
            }
        }
        return claim.withLog(logs(c, sheet, claim.id()).getOrDefault(claim.id(), List.of()), reminded, reference, tagged,
                comments(c, sheet, claim.id()).getOrDefault(claim.id(), List.of()), settleBatch,
                lines(c, sheet, claim.id()).getOrDefault(claim.id(), List.of()), waived, photos, held,
                ShareController.sharesOf(c, sheet).getOrDefault(claim.id(), List.of()), reviewer);
    }

    /** The claims, each with its status log read from the store. */
    static List<Claim> withLogs(Connection c, String sheet, List<Claim> claims) throws SQLException {
        Map<Long, List<LogEntry>> all = logs(c, sheet, null);
        Map<Long, List<Comment>> written = comments(c, sheet, null);
        Map<Long, List<Line>> itemised = lines(c, sheet, null);
        Map<Long, List<ShareController.Share>> shared = ShareController.sharesOf(c, sheet);
        List<Claim> out = new ArrayList<>();
        for (Claim claim : claims) {
            out.add(claim.withLog(all.getOrDefault(claim.id(), List.of()), claim.remindedOn(), claim.ref(), claim.tags(),
                    written.getOrDefault(claim.id(), List.of()), claim.batch(),
                    itemised.getOrDefault(claim.id(), List.of()), claim.waived(), claim.proofPhotos(), claim.held(),
                    shared.getOrDefault(claim.id(), List.of()), claim.reviewUser()));
        }
        return out;
    }

    /** The columns {@link #row} reads, in order. */
    static final String COLUMNS =
            "id, person_id, amount, claim_date, note, status, claim_label, settled_due, opened_by, stated, stated_due, corrects, due_by, deferred_until, proofs, split_from, late_entry, reminded_on, ref, tags, settle_batch, waived, proof_photos, held, review_user";

    /** A claim from a row selected with {@link #COLUMNS}. */
    static Claim row(ResultSet rs) throws SQLException {
        return new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9), rs.getBoolean(10),
                money(rs.getBigDecimal(11)), rs.getString(12), rs.getDate(13).toLocalDate().toString(), List.of(), date(rs.getDate(14)),
                rs.getInt(15), rs.getString(16), rs.getBoolean(17), date(rs.getDate(18)), rs.getString(19), rs.getString(20), List.of(),
                rs.getObject(21, Integer.class), List.of(), rs.getBoolean(22), rs.getInt(23), rs.getBoolean(24)).withReviewUser(rs.getString(25));
    }

    /** A date as yyyy-mm-dd, or null. */
    private static String date(Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    /** POST /api/sheets/{id}/people/{personId}/claims — adds a claim; a blank date is the sheet's
     *  entry date, or its today when there is none. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        ClaimInput body = ctx.bodyAsClass(ClaimInput.class);
        Claim added = Database.transaction(c -> insert(c, sheet, by, personId, body));
        ctx.status(201).json(added);
    }

    /**
     * Adds a DRAFT claim for the person inside the caller's transaction, writing its audit lines; a
     * blank date is the sheet's entry date, or its today when there is none. Refused (400/404/409) before anything is written.
     */
    static Claim insert(Connection c, String sheet, String by, long personId, ClaimInput body) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Valid in = check(c, sheet, body);
        String ref = requireUniqueRef(c, sheet, body == null ? null : body.ref(), null);
        String tags = tags(body == null ? null : body.tags());
        String person = personName(c, sheet, personId);
        PersonController.requireNotRetiredOn(c, sheet, personId, in.date());
        requireCorrectable(c, sheet, personId, in);
        // The claim belongs to the period holding the due-by it is fixed with now, with the terms in
        // force on the day it is created (the sheet's today).
        int terms = termsNow(c, sheet, personId);
        LocalDate dueBy = HolidayController.dueBy(c, sheet, in.date(), terms);
        PeriodController.requireOpen(c, sheet, dueBy);
        boolean late = PeriodController.softClosed(c, sheet, dueBy);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, listed, due_by, late_entry, ref, tags, terms_days) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, in.amount());
            ps.setDate(4, Date.valueOf(in.date()));
            ps.setString(5, in.note());
            ps.setObject(6, in.corrects());
            ps.setLong(7, nextListed(c, sheet));
            ps.setDate(8, Date.valueOf(dueBy));
            ps.setBoolean(9, late);
            ps.setString(10, ref);
            ps.setString(11, tags);
            ps.setInt(12, terms);
            ps.executeUpdate();
            useTags(c, sheet, tags);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                Claim claim = claim(keys.getLong(1), personId, in, "DRAFT", null, null, null, false, null,
                        dueBy.toString(), null, 0, late);
                log(c, sheet, claim.id(), "DRAFT", by);
                List<String> fields = new ArrayList<>(List.of("person=" + person, "amount=" + claim.amount(),
                        "date=" + claim.date()));
                if (ref != null) {
                    fields.add("ref=" + ref);
                }
                if (tags != null) {
                    fields.add("tags=" + tags);
                }
                Audit.change("CLAIM_ADDED", sheet, by, fields.toArray(String[]::new));
                if (late) {
                    audit("LATE_ENTRY", sheet, by, person, claim);
                }
                before.audit(c, by);
                return withLog(c, sheet, claim);
            }
        }
    }

    /**
     * Applies every rule a new claim's values must meet on their own — a valid amount and date, a
     * correction naming the claim it corrects — and refuses (400) when they do not; writes nothing.
     * Whether the named claim is one the person's correction may correct is checked with the person
     * ({@link #requireCorrectable}), and whether its due-by falls in a closed period with the terms it
     * would get ({@link #requireOpenFor}).
     */
    static Valid check(Connection c, String sheet, ClaimInput body) throws SQLException {
        return valid(body, SettingController.entryDefault(c, sheet));
    }

    /**
     * The due-by a claim dated {@code date} for the person would be fixed with now: the terms-th
     * business day after its date (skipping weekends and the sheet's holidays), with the terms in force
     * on the day it is created ({@link #termsNow}).
     */
    static LocalDate dueByFor(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return HolidayController.dueBy(c, sheet, date, termsNow(c, sheet, personId));
    }

    /**
     * The terms a claim of the person created now is fixed with: those in force on the sheet's today
     * — the person's own then, else those of the grade they have then, else the sheet's then.
     */
    static int termsNow(Connection c, String sheet, long personId) throws SQLException {
        return SettingController.termsOn(c, sheet, personId, SheetController.today(c, sheet));
    }

    /** Refuses (409) a claim about to be added for the person when its due-by falls in a closed period. */
    static void requireOpenFor(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        PeriodController.requireOpen(c, sheet, dueByFor(c, sheet, personId, date));
    }

    /**
     * Refused (404/409) when the claim cannot be edited: it is not a DRAFT, or its due-by is in a
     * closed period.
     */
    static void requireEditable(Connection c, String sheet, long claimId) throws SQLException {
        Claim claim = stored(c, sheet, claimId).claim();
        if (!"DRAFT".equals(claim.status())) {
            throw new ConflictResponse("A " + claim.status() + " claim cannot be edited");
        }
        PeriodController.requireOpen(c, sheet, LocalDate.parse(claim.dueBy()));
    }

    /**
     * Tags as given (comma separated): each trimmed and lower-cased, blanks and repeats dropped,
     * sorted and comma separated; null when there are none.
     */
    static String tags(String raw) {
        if (raw == null) {
            return null;
        }
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (String t : raw.split(",")) {
            String tag = t.trim().toLowerCase(java.util.Locale.ROOT);
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        if (out.isEmpty()) {
            return null;
        }
        String joined = String.join(",", out);
        if (joined.length() > 2000) {
            throw new BadRequestResponse("Tags are at most 2000 characters");
        }
        return joined;
    }

    /** Records the tags (as {@link #tags(String)} gives them) as used on the sheet. */
    static void useTags(Connection c, String sheet, String tags) throws SQLException {
        if (tags == null) {
            return;
        }
        for (String tag : tags.split(",")) {
            try (PreparedStatement ps = c.prepareStatement("MERGE INTO sheet_tag (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, tag);
                ps.executeUpdate();
            }
        }
    }

    /** GET /api/sheets/{id}/tags — every tag ever used on the sheet, sorted. */
    public static void usedTags(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT tag FROM sheet_tag WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(rs.getString(1));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT tags FROM claim WHERE sheet_id = ? AND tags IS NOT NULL")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.addAll(List.of(rs.getString(1).split(",")));
                    }
                }
            }
        }
        ctx.json(out);
    }

    /** A reference as given: its surrounding spaces removed; null when blank. */
    static String ref(String raw) {
        String ref = raw == null ? "" : raw.trim();
        return ref.isEmpty() ? null : ref;
    }

    /**
     * The reference given, normalised ({@link #ref(String)}); refused (400) when another claim on the
     * sheet (any but {@code except}) already carries it, compared without regard to case.
     */
    static String requireUniqueRef(Connection c, String sheet, String raw, Long except) throws SQLException {
        String ref = ref(raw);
        if (ref == null) {
            return null;
        }
        if (ref.length() > 200) {
            throw new BadRequestResponse("A reference is at most 200 characters");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND LOWER(ref) = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, ref);
            ps.setLong(3, except == null ? -1L : except);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new BadRequestResponse("The reference " + ref + " is already used on the sheet");
                }
            }
        }
        return ref;
    }

    /** POST /api/sheets/{id}/claims/{claimId} — saves a claim's amount, date, note and reference. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        ClaimInput body = ctx.bodyAsClass(ClaimInput.class);
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Valid in = valid(body, SettingController.entryDefault(c, sheet));
            Stored stored = stored(c, sheet, claimId);
            // Only a DRAFT can be edited; to change an open claim, void it and add a new one.
            if (!"DRAFT".equals(stored.claim().status())) {
                throw new ConflictResponse("A " + stored.claim().status() + " claim cannot be edited");
            }
            // An edit leaves the due-by as it was fixed, so the claim stays in its period.
            PeriodController.requireOpen(c, sheet, LocalDate.parse(stored.claim().dueBy()));
            ClaimLockController.requireNotLockedByOther(c, sheet, claimId, by);
            // A claim with lines has their total as its amount: typing another one is refused.
            BigDecimal lined = linesTotal(c, sheet, claimId);
            if (lined != null && lined.compareTo(in.amount()) != 0) {
                throw new ConflictResponse("The claim's amount is the total of its lines (" + lined.toPlainString() + ")");
            }
            PersonController.requireNotRetiredOn(c, sheet, stored.claim().personId(), in.date());
            requireCorrectable(c, sheet, stored.claim().personId(), in, claimId);
            String ref = requireUniqueRef(c, sheet, body == null ? null : body.ref(), claimId);
            String tags = tags(body == null ? null : body.tags());
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ref = ?, tags = ?, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, in.amount());
                ps.setDate(2, Date.valueOf(in.date()));
                ps.setString(3, in.note());
                ps.setObject(4, in.corrects());
                ps.setString(5, ref);
                ps.setString(6, tags);
                ps.setString(7, by);
                ps.setLong(8, claimId);
                ps.setString(9, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            useTags(c, sheet, tags);
            Claim claim = claim(claimId, stored.claim().personId(), in, stored.claim().status(), stored.claim().number(),
                    stored.claim().settledDue(), stored.claim().openedBy(), stored.claim().stated(),
                    stored.claim().statedDue(), stored.claim().dueBy(), stored.claim().deferredUntil(),
                    stored.claim().proofs(), stored.claim().lateEntry());
            ClaimLockController.release(c, sheet, claimId, by);
            audit("CLAIM_EDITED", sheet, by, stored.person(), claim);
            before.audit(c, by);
            return withLog(c, sheet, claim);
        });
        ctx.json(saved);
    }

    /**
     * Sets a DRAFT claim's amount inside the caller's transaction, by the rules of the claim editor's
     * save (its date, note and correction kept); writes {@code CLAIM_EDITED} only when the amount
     * changes. Refused (400/404/409) before anything is written.
     */
    static Claim editAmount(Connection c, String sheet, String by, long claimId, String amount) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Stored stored = stored(c, sheet, claimId);
        Claim was = stored.claim();
        if (!"DRAFT".equals(was.status())) {
            throw new ConflictResponse("A " + was.status() + " claim cannot be edited");
        }
        Valid in = valid(new ClaimInput(amount, was.date(), was.note(), was.corrects(), null),
                SettingController.entryDefault(c, sheet));
        if (in.amount().compareTo(new BigDecimal(was.amount())) == 0) {
            return was;
        }
        PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
        ClaimLockController.requireNotLockedByOther(c, sheet, claimId, by);
        BigDecimal lined = linesTotal(c, sheet, claimId);
        if (lined != null && lined.compareTo(in.amount()) != 0) {
            throw new ConflictResponse("The claim's amount is the total of its lines (" + lined.toPlainString() + ")");
        }
        requireCorrectable(c, sheet, was.personId(), in, claimId);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
            ps.setBigDecimal(1, in.amount());
            ps.setString(2, by);
            ps.setLong(3, claimId);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        Claim claim = claim(claimId, was.personId(), in, was.status(), was.number(), was.settledDue(),
                was.openedBy(), was.stated(), was.statedDue(), was.dueBy(), was.deferredUntil(), was.proofs(),
                was.lateEntry());
        audit("CLAIM_EDITED", sheet, by, stored.person(), claim);
        before.audit(c, by);
        return claim;
    }

    /** Opens the claim inside the caller's transaction exactly as the open button does; refused (404/409). */
    static Claim open(Connection c, String sheet, String by, long claimId) throws SQLException {
        return transition(c, sheet, by, claimId, TRANSITIONS.get("open"), null, null);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/{action} — changes a claim's status: {@code open},
     * {@code settle}, {@code approve}, {@code reject} (with a {@code reason}) or {@code void}. A change
     * its current status does not allow is refused (409).
     */
    public static void changeStatus(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Transition t = TRANSITIONS.get(ctx.pathParam("action"));
        if (t == null) {
            throw new NotFoundResponse("No such action");
        }
        String by = SessionController.user(ctx);
        String reason = null;
        if ("CLAIM_REJECTED".equals(t.event())) {
            RejectInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RejectInput.class);
            reason = body == null || body.reason() == null ? "" : body.reason().trim();
            if (reason.isEmpty()) {
                throw new BadRequestResponse("A rejection needs a reason");
            }
        }
        String voidReason = null;
        if ("CLAIM_VOIDED".equals(t.event())) {
            RejectInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RejectInput.class);
            voidReason = body == null || body.reason() == null ? "" : body.reason().trim();
        }
        SettleOn settleOn = null;
        if ("CLAIM_SETTLED".equals(t.event())) {
            SettleInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(SettleInput.class);
            String raw = body == null || body.on() == null ? "" : body.on().trim();
            if (!raw.isEmpty()) {
                settleOn = settleOn(sheet, claimId, raw);
            }
        }
        String why = reason;
        String voidWhy = voidReason;
        SettleOn asOf = settleOn;
        Claim saved = Database.transaction(c -> transition(c, sheet, by, claimId, t, why, voidWhy, null, asOf));
        ctx.json(saved);
    }

    /** The claims to open together: their ids. */
    public record BulkInput(List<Long> ids) {
    }

    /** What a bulk open did: how many it opened, how many it refused, and the claims it opened. */
    public record BulkResult(int opened, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-bulk/open — opens every selected claim that can be opened, each on
     * its own as the single open does, in list order (people in the order they were added, newest
     * claim first within a person), so they are numbered in that order. A claim that cannot be
     * opened (or is not on the sheet) is left as it is and counted as refused.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        Bulk done = bulk(ctx, TRANSITIONS.get("open"));
        ctx.json(new BulkResult(done.changed().size(), done.refused(), done.changed()));
    }

    /** The claims to void together: their ids, and the reason chosen (while the sheet has void reasons). */
    public record BulkVoidInput(List<Long> ids, String reason) {
    }

    /** What a bulk void did: how many it voided, how many it refused, and the claims it voided. */
    public record BulkVoidResult(int voided, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-bulk/void — voids every selected claim that can be voided, each on
     * its own exactly as the single void does (with the chosen reason), in list order (people in the
     * order they were added, newest claim first within a person). A claim that cannot be voided (or is
     * not on the sheet) is left as it is and counted as refused.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        BulkVoidInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkVoidInput.class);
        Set<Long> wanted = new java.util.LinkedHashSet<>(body == null || body.ids() == null ? List.of() : body.ids());
        wanted.remove(null);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        if (RoleController.viewer(ctx) || SheetController.archived(ctx)) {
            // a viewer's bulk change, or any on an archived sheet, does nothing
            ctx.json(new BulkVoidResult(0, wanted.size(), List.of()));
            return;
        }
        Transition voidT = TRANSITIONS.get("void");
        List<Claim> voided = new ArrayList<>();
        for (long claimId : listOrder(sheet, wanted)) {
            try {
                voided.add(Database.transaction(c -> transition(c, sheet, by, claimId, voidT, null, reason)));
            } catch (HttpResponseException refused) {
                // Left as it is: the refusal rolled back its own transaction only.
            }
        }
        ctx.json(new BulkVoidResult(voided.size(), wanted.size() - voided.size(), voided));
    }

    /** What a bulk settle did: how many it settled (or put PENDING), how many it refused, and those claims. */
    public record BulkSettleResult(int settled, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-bulk/settle — settles the selected claims all or nothing, by the
     * rules of the single settle, by the signed-in user, in list order. If any of them cannot be
     * settled (or is not on the sheet) none is: every one counts as refused and nothing is written.
     * Otherwise they all are (a claim that goes PENDING counts as settled), become the sheet's next
     * batch, and after the claims' own lines a {@code BATCH_SETTLED} line is written.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        BulkInput body = ctx.bodyAsClass(BulkInput.class);
        Set<Long> wanted = new java.util.LinkedHashSet<>(body == null || body.ids() == null ? List.of() : body.ids());
        wanted.remove(null);
        if (wanted.isEmpty()) {
            ctx.json(new BulkSettleResult(0, 0, List.of()));
            return;
        }
        if (RoleController.viewer(ctx) || SheetController.archived(ctx)) {
            // a viewer's bulk change, or any on an archived sheet, does nothing
            ctx.json(new BulkSettleResult(0, wanted.size(), List.of()));
            return;
        }
        List<Long> ordered = listOrder(sheet, wanted);
        if (ordered.size() != wanted.size()) {
            // a selected claim not on the sheet cannot be settled, so none is
            ctx.json(new BulkSettleResult(0, wanted.size(), List.of()));
            return;
        }
        Transition settleT = TRANSITIONS.get("settle");
        List<Claim> claims;
        try {
            claims = Audit.held(() -> Database.transaction(c -> {
                List<Claim> changed = new ArrayList<>();
                for (long claimId : ordered) {
                    changed.add(transition(c, sheet, by, claimId, settleT, null, null));
                }
                return batch(c, sheet, by, changed);
            }));
        } catch (HttpResponseException refused) {
            // One refusal refuses them all: the transaction rolled back and its lines were dropped.
            ctx.json(new BulkSettleResult(0, wanted.size(), List.of()));
            return;
        }
        ctx.json(new BulkSettleResult(claims.size(), 0, claims));
    }

    /**
     * Makes the claims a bulk settle settled (or put PENDING) the sheet's next batch: the sheet's last
     * batch number goes up by one and each claim carries it. Writes the batch's line: its number, how
     * many claims it has and the frozen figures of those SETTLED, added up. Returns the claims as
     * stored now.
     */
    private static List<Claim> batch(Connection c, String sheet, String by, List<Claim> settled) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET settle_batch = settle_batch + 1 WHERE id = ?")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
        int number = lastBatch(c, sheet);
        List<Claim> out = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET settle_batch = ? WHERE id = ? AND sheet_id = ?")) {
            for (Claim claim : settled) {
                ps.setInt(1, number);
                ps.setLong(2, claim.id());
                ps.setString(3, sheet);
                ps.executeUpdate();
                out.add(withLog(c, sheet, claim));
                if ("SETTLED".equals(claim.status()) && claim.settledDue() != null) {
                    total = total.add(new BigDecimal(claim.settledDue()));
                }
            }
        }
        Audit.change("BATCH_SETTLED", sheet, by, "batch=" + number, "count=" + settled.size(),
                "total=" + money(total));
        return out;
    }

    /** The number of the sheet's last settle batch; 0 when there has been none. */
    static int lastBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT settle_batch FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** The outcome of a bulk status change: the claims it changed and how many it refused. */
    private record Bulk(List<Claim> changed, int refused) {
    }

    /**
     * Applies {@code t} to every selected claim, each on its own as the single change does, in list
     * order (people in the order they were added, newest claim first within a person).
     */
    private static Bulk bulk(Context ctx, Transition t) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        BulkInput body = ctx.bodyAsClass(BulkInput.class);
        Set<Long> wanted = new java.util.LinkedHashSet<>(body == null || body.ids() == null ? List.of() : body.ids());
        wanted.remove(null);
        if (RoleController.viewer(ctx) || SheetController.archived(ctx)) {
            // a viewer's bulk change, or any on an archived sheet, does nothing
            return new Bulk(List.of(), wanted.size());
        }
        List<Long> ordered = listOrder(sheet, wanted);
        List<Claim> changed = new ArrayList<>();
        for (long claimId : ordered) {
            try {
                changed.add(Database.transaction(c -> transition(c, sheet, by, claimId, t, null, null)));
            } catch (HttpResponseException refused) {
                // Left as it is: the refusal rolled back its own transaction only.
            }
        }
        return new Bulk(changed, wanted.size() - changed.size());
    }

    /** The wanted claims on the sheet, in list order (people in their list positions, newest claim first). */
    private static List<Long> listOrder(String sheet, Set<Long> wanted) throws SQLException {
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT cl.id FROM claim cl JOIN person p ON p.id = cl.person_id"
                                + " WHERE cl.sheet_id = ? ORDER BY p.list_pos, p.id, cl.listed DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (wanted.contains(rs.getLong(1))) {
                        ordered.add(rs.getLong(1));
                    }
                }
            }
        }
        return ordered;
    }

    /** Refused (409) when the sheet has a maximum of open claims and the person already has that
     *  many OPEN or PENDING claims. */
    static void requireUnderMaxOpen(Connection c, String sheet, long personId) throws SQLException {
        Integer max = SettingController.maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM claim WHERE sheet_id = ?"
                + " AND person_id = ? AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) >= max) {
                    throw new ConflictResponse("This person already has " + max
                            + " open or pending claims, the most the sheet allows");
                }
            }
        }
    }

    /**
     * Applies the status change {@code t} to the claim inside the caller's transaction, writing its
     * audit lines; refused (404/409) before anything is written.
     */
    private static Claim transition(Connection c, String sheet, String by, long claimId, Transition t,
            String reason, String voidReason) throws SQLException {
        return transition(c, sheet, by, claimId, t, reason, voidReason, null);
    }

    /**
     * As {@link #transition(Connection, String, String, long, Transition, String, String)}, but with the
     * four-eyes rules and the proof rule judged on {@code judgedOn} (as it was before the action) when
     * it is given, instead of on the claim itself: a part-settle judges them on the original claim.
     */
    private static Claim transition(Connection c, String sheet, String by, long claimId, Transition t,
            String reason, String voidReason, Claim judgedOn) throws SQLException {
        return transition(c, sheet, by, claimId, t, reason, voidReason, judgedOn, null);
    }

    /**
     * A settle as of a past date: the claim's due as it stood at the end of {@code raw} (a date on or
     * before the sheet's today), as the as-of view works it out. Refused (409) for a date after today
     * or a claim the sheet did not have then.
     */
    private static SettleOn settleOn(String sheet, long claimId, String raw) throws SQLException {
        LocalDate on;
        try {
            on = LocalDate.parse(raw);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("A settle date must be yyyy-mm-dd");
        }
        LocalDate today;
        try (Connection c = Database.dataSource().getConnection()) {
            stored(c, sheet, claimId);
            today = SheetController.today(c, sheet);
        }
        if (on.isAfter(today)) {
            throw new ConflictResponse("A claim cannot be settled as of a date after the sheet's today");
        }
        BigDecimal due = AsOfController.at(sheet, on, c -> {
            boolean existed;
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    existed = rs.next();
                }
            }
            if (!existed) {
                throw new ConflictResponse("The claim did not exist on " + on);
            }
            Claim then = stored(c, sheet, claimId).claim();
            return then.settledDue() != null ? new BigDecimal(then.settledDue()) : frozen(c, sheet, then, Late.of(c, sheet));
        });
        return new SettleOn(on, due);
    }

    /** The figure settling {@code was} freezes: its bound figure, else its due with its late charge. */
    private static BigDecimal frozen(Connection c, String sheet, Claim was, Late late) throws SQLException {
        return bound(was.status(), was.stated()) && was.statedDue() != null ? new BigDecimal(was.statedDue())
                : late.withCharge(liveDue(new BigDecimal(was.amount()),
                                rateOn(c, sheet, was.id(), was.personId(), LocalDate.parse(was.date())),
                                late.mode(roundingDate(c, sheet, was.personId(), LocalDate.parse(was.date()),
                                        was.corrects()))),
                        new BigDecimal(was.amount()), was.status(), LocalDate.parse(was.date()),
                        LocalDate.parse(was.dueBy()), was.personId(), was.id());
    }

    private static Claim transition(Connection c, String sheet, String by, long claimId, Transition t,
            String reason, String voidReason, Claim judgedOn, SettleOn settleOn) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Stored stored = stored(c, sheet, claimId);
        Claim was = stored.claim();
        PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
        if (!t.from().contains(was.status())) {
            throw new ConflictResponse("A " + was.status() + " claim cannot be changed to " + t.to());
        }
        // A deleted claim is restored only on the sheet's today it was deleted.
        if ("CLAIM_RESTORED".equals(t.event())) {
            LocalDate deletedOn = lastLogged(c, sheet, claimId, "DELETED");
            if (deletedOn == null || !deletedOn.equals(SheetController.today(c, sheet))) {
                throw new ConflictResponse("A deleted claim can be restored only on the day it was deleted");
            }
        }
        // While the sheet has void reasons, a void needs one chosen from the list; with none, a void
        // carries no reason.
        String voidedWith = null;
        if ("VOID".equals(t.to())) {
            List<String> voidReasons = VoidReasonController.reasons(c, sheet);
            if (!voidReasons.isEmpty()) {
                if (voidReason == null || !voidReasons.contains(voidReason)) {
                    throw new ConflictResponse("A void needs a reason chosen from the sheet's list");
                }
                voidedWith = voidReason;
            }
        }
        // A SETTLED claim is voided only by a steward, within VOID_SETTLED_DAYS of its settlement by
        // the sheet's today (its period open, checked above); its frozen figure is kept on the claim
        // but, VOID, it counts in no total.
        boolean voidingSettled = "VOID".equals(t.to()) && "SETTLED".equals(was.status());
        if (voidingSettled) {
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can void a settled claim");
            }
            LocalDate settledOn = settledOn(c, sheet, claimId);
            if (settledOn == null
                    || SheetController.today(c, sheet).isAfter(settledOn.plusDays(VOID_SETTLED_DAYS))) {
                throw new ConflictResponse("A settled claim can be voided only within " + VOID_SETTLED_DAYS
                        + " days of its settlement");
            }
        }
        // The permission matrix: the roles that may open, settle or void (approving and rejecting
        // stay with stewards, below).
        String action = voidingSettled ? null : PERMISSION.get(t.event());
        if (action != null && !RoleController.allowed(c, sheet, by, action)) {
            throw new ConflictResponse("Your role may not " + action + " a claim");
        }
        // A deferred claim cannot be settled until the sheet's today reaches its deferred-until date.
        if ("CLAIM_SETTLED".equals(t.event()) && deferred(was.deferredUntil(), was.stated(), SheetController.today(c, sheet))) {
            throw new ConflictResponse("A deferred claim cannot be settled until " + was.deferredUntil());
        }
        Claim judged = judgedOn == null ? was : judgedOn;
        // Four eyes: the user who opened a claim cannot settle it.
        if ("SETTLED".equals(t.to()) && by.equals(judged.openedBy())) {
            throw new ConflictResponse("The user who opened a claim cannot settle it");
        }
        // Four eyes: nor can the user who last edited it settle or approve it.
        if ("SETTLED".equals(t.to()) && by.equals(editedBy(c, sheet, judged.id()))) {
            throw new ConflictResponse("The user who last edited a claim cannot settle or approve it");
        }
        boolean steward = RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by));
        // Only a steward, or the person's approver, approves or rejects a PENDING claim, and not
        // the user who opened it.
        if ("PENDING".equals(was.status()) && !"VOID".equals(t.to())) {
            if (!steward && !ApproverController.isApprover(c, sheet, was.personId(), by)) {
                throw new ConflictResponse("Only a steward can approve or reject a pending claim");
            }
            if ("SETTLED".equals(t.to()) && by.equals(was.openedBy())) {
                throw new ConflictResponse("The user who opened a claim cannot approve it");
            }
        }
        // Only a steward reviews a REVIEW claim (to OPEN).
        boolean reviewing = "CLAIM_REVIEWED".equals(t.event());
        if (reviewing && !steward) {
            throw new ConflictResponse("Only a steward can review a claim");
        }
        boolean opening = "OPEN".equals(t.to()) && "DRAFT".equals(was.status());
        // While its person's flag is in force, only a steward opens a claim of theirs.
        if (opening && !steward && FlagController.flagged(c, sheet, was.personId())) {
            throw new ConflictResponse("Only a steward can open a claim of a flagged person");
        }
        // The sheet's maximum of open claims: a person already holding that many OPEN or PENDING
        // claims has no more opened.
        if (opening) {
            requireUnderMaxOpen(c, sheet, was.personId());
        }
        String openedBy = opening ? by : was.openedBy();
        Late late = Late.of(c, sheet);
        // A claim whose due is above the review threshold in force on its date goes to REVIEW when
        // opened, with no number until a steward reviews it.
        boolean toReview = false;
        if (opening) {
            LocalDate date = LocalDate.parse(was.date());
            BigDecimal threshold = late.settings().reviewThreshold(date);
            if (threshold != null) {
                BigDecimal due = late.withCharge(liveDue(new BigDecimal(was.amount()),
                                rateOn(c, sheet, was.id(), was.personId(), date),
                                late.mode(roundingDate(c, sheet, was.personId(), date, was.corrects()))),
                        new BigDecimal(was.amount()), was.status(), date, LocalDate.parse(was.dueBy()), was.personId(), was.id());
                toReview = due != null && due.compareTo(threshold) > 0;
            }
        }
        // Opening (or a review) is held to the period's cap. A claim takes its number only when it is
        // settled or approved (below); voiding keeps a settled claim's number (never reused).
        Integer sheetNumber = null;
        String number = was.number();
        if ((opening && !toReview) || reviewing) {
            PeriodController.requireUnderCap(c, sheet, was.personId(), LocalDate.parse(was.dueBy()));
        }
        // Settling fixes the due at the rate its person's grade has on the claim's date, with its
        // late charge, at least the sheet's floor; none when
        // there is no such rate. A claim bound by a statement keeps the figure it was bound to.
        // Settling freezes in the late charge the claim has on the sheet's today. A PENDING claim a
        // statement binds is bound like any other, so approving it freezes its bound figure.
        BigDecimal settledDue = voidingSettled ? (was.settledDue() == null ? null : new BigDecimal(was.settledDue()))
                : !"SETTLED".equals(t.to()) ? null
                : settleOn != null ? settleOn.due()
                // A bound figure is the one shown at the statement, late charge included.
                : bound(was.status(), was.stated()) && was.statedDue() != null ? new BigDecimal(was.statedDue())
                : late.withCharge(bound(was.status(), was.stated()) && was.statedDue() != null
                        ? new BigDecimal(was.statedDue())
                        : liveDue(new BigDecimal(was.amount()),
                                rateOn(c, sheet, was.id(), was.personId(), LocalDate.parse(was.date())),
                                late.mode(roundingDate(c, sheet, was.personId(), LocalDate.parse(was.date()),
                                        was.corrects()))),
                        new BigDecimal(was.amount()), was.status(), LocalDate.parse(was.date()),
                        LocalDate.parse(was.dueBy()), was.personId(), was.id());
        // A claim whose due is above the note threshold in force on its date is opened only with a note.
        if (opening && (was.note() == null || was.note().isBlank())) {
            LocalDate date = LocalDate.parse(was.date());
            BigDecimal threshold = late.settings().noteThreshold(date);
            if (threshold != null) {
                BigDecimal due = late.withCharge(liveDue(new BigDecimal(was.amount()),
                                rateOn(c, sheet, was.id(), was.personId(), date),
                                late.mode(roundingDate(c, sheet, was.personId(), date, was.corrects()))),
                        new BigDecimal(was.amount()), was.status(), date, LocalDate.parse(was.dueBy()), was.personId(), was.id());
                if (due != null && due.compareTo(threshold) > 0) {
                    throw new ConflictResponse("A claim whose due is above the note threshold needs a note to be opened");
                }
            }
        }
        // A claim whose due is above the proof threshold in force on its date (its person's grade's
        // own on that date when one is set, else the sheet's) is settled or approved
        // only once it has a proof, and, while the sheet has proof kinds, a proof of each of them;
        // checked before the clerk limit, so it never goes PENDING without them.
        BigDecimal judgedDue = judgedOn == null || !"SETTLED".equals(t.to()) ? settledDue
                : bound(judged.status(), judged.stated()) && judged.statedDue() != null ? new BigDecimal(judged.statedDue())
                : late.withCharge(liveDue(new BigDecimal(judged.amount()),
                                rateOn(c, sheet, judged.id(), judged.personId(), LocalDate.parse(judged.date())),
                                late.mode(roundingDate(c, sheet, judged.personId(), LocalDate.parse(judged.date()),
                                        judged.corrects()))),
                        new BigDecimal(judged.amount()), judged.status(), LocalDate.parse(judged.date()),
                        LocalDate.parse(judged.dueBy()), judged.personId(), judged.id());
        if ("SETTLED".equals(t.to()) && judgedDue != null) {
            List<String> kinds = SettingController.proofKinds(c, sheet);
            boolean missing = judged.proofs() == 0;
            for (String kind : kinds) {
                int has = SettingController.PROOF_PHOTO.equals(kind) ? judged.proofPhotos() : judged.proofReceipts();
                missing |= has == 0;
            }
            if (missing) {
                LocalDate date = LocalDate.parse(judged.date());
                String grade = PersonController.gradeOn(late.grades().getOrDefault(judged.personId(), List.of()), date);
                BigDecimal threshold = late.settings().proofThreshold(grade, date);
                if (threshold != null && judgedDue.compareTo(threshold) > 0) {
                    throw new ConflictResponse(judged.proofs() == 0
                            ? "A claim whose due is above the proof threshold needs a proof first"
                            : "A claim whose due is above the proof threshold needs a proof of each kind " + String.join(", ", kinds) + " first");
                }
            }
        }
        // A clerk settles only a claim whose due is at or below the clerk limit in force on the claim's
        // date (its person's grade's — their grade on the sheet's today — when one is set, else the sheet's; a due of
        // n/a is within any limit); above it the claim goes PENDING a steward's approval. A steward
        // settles anything.
        String to = t.to();
        String event = t.event();
        if (toReview) {
            to = "REVIEW";
            event = "CLAIM_REVIEW";
        }
        if ("CLAIM_SETTLED".equals(event) && settledDue != null && !steward) {
            String limitGrade = PersonController.gradeOn(late.grades().getOrDefault(was.personId(), List.of()),
                    SheetController.today(c, sheet));
            BigDecimal limit = SettingController.clerkLimit(c, sheet, limitGrade, LocalDate.parse(was.date()));
            if (limit != null && settledDue.compareTo(limit) > 0) {
                to = "PENDING";
                event = "CLAIM_PENDING";
                settledDue = null;
            }
        }
        // Settling or approving gives the next number — the sheet tree's shared sequence per fiscal
        // year, or within the claim's period once period numbering is in force — by its due-by then.
        // A claim numbered before keeps its number.
        if ("SETTLED".equals(to) && number == null) {
            number = takeNumber(c, sheet, LocalDate.parse(was.dueBy())).label();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET status = ?, claim_label = ?, settled_due = ?, opened_by = ?,"
                        + " claim_number = CASE WHEN ? THEN ? ELSE claim_number END,"
                        + " void_reason = CASE WHEN ? THEN ? ELSE void_reason END,"
                        + " settle_batch = CASE WHEN ? THEN settle_batch ELSE NULL END"
                        + " WHERE id = ? AND sheet_id = ? AND status = ?")) {
            ps.setString(1, to);
            ps.setString(2, number);
            ps.setBigDecimal(3, settledDue);
            ps.setString(4, openedBy);
            ps.setBoolean(5, opening);
            ps.setObject(6, sheetNumber, java.sql.Types.INTEGER);
            ps.setBoolean(7, "VOID".equals(to));
            ps.setString(8, voidedWith);
            // a claim keeps its batch only when a steward approves it out of PENDING
            ps.setBoolean(9, "PENDING".equals(was.status()) && "SETTLED".equals(to));
            ps.setLong(10, claimId);
            ps.setString(11, sheet);
            ps.setString(12, was.status());
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        Claim claim = new Claim(was.id(), was.personId(), was.amount(), was.date(), was.note(), to, number,
                money(settledDue), openedBy, was.stated(), was.statedDue(), was.corrects(), was.dueBy(), List.of(),
                was.deferredUntil(), was.proofs(), was.splitFrom(), was.lateEntry());
        // A numbered claim's audit line carries its number; a settled one ends with its due.
        String auditNumber = number;
        if ("SETTLED".equals(to)) {
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                    "date=" + claim.date(), "number=" + auditNumber,
                    "due=" + (settledDue == null ? "n/a" : claim.settledDue())));
            if (settleOn != null) {
                fields.add("on=" + settleOn.on());
            }
            Audit.change(event, sheet, by, fields.toArray(String[]::new));
            WatchController.notify(c, sheet, by, was.personId(), stored.person(), auditNumber);
        } else if (voidingSettled) {
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                    "date=" + claim.date()));
            if (auditNumber != null) {
                fields.add("number=" + auditNumber);
            }
            fields.add("reversed=" + (claim.settledDue() == null ? "n/a" : claim.settledDue()));
            if (voidedWith != null) {
                fields.add("reason=" + voidedWith);
            }
            Audit.change(event, sheet, by, fields.toArray(String[]::new));
        } else if (voidedWith != null) {
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                    "date=" + claim.date()));
            if (auditNumber != null) {
                fields.add("number=" + auditNumber);
            }
            fields.add("reason=" + voidedWith);
            Audit.change(event, sheet, by, fields.toArray(String[]::new));
        } else if (reason != null) {
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                    "date=" + claim.date()));
            if (auditNumber != null) {
                fields.add("number=" + auditNumber);
            }
            fields.add("reason=" + reason);
            Audit.change(event, sheet, by, fields.toArray(String[]::new));
        } else if (reviewing) {
            audit(event, sheet, by, stored.person(), claim, null);
            audit("CLAIM_OPENED", sheet, by, stored.person(), claim, auditNumber);
        } else {
            audit(event, sheet, by, stored.person(), claim, auditNumber);
        }
        log(c, sheet, claimId, to, by);
        before.audit(c, by);
        return withLog(c, sheet, claim);
    }

    /** The date of the claim's last status-log line of {@code status}; null when it has none. */
    private static LocalDate lastLogged(Connection c, String sheet, long claimId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT log_date FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = ?"
                        + " ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The date the claim was last settled, as its status log records it; null when it has no SETTLED line. */
    private static LocalDate settledOn(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT log_date FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = 'SETTLED'"
                        + " ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/resettle — a steward re-settles a SETTLED claim (not in a
     * closed period): its settled due is frozen again at the figure it would have today as an open
     * claim bound by no statement (today's rates, grades, floor and late charge). The status log gains
     * a SETTLED line and CLAIM_RESETTLED is audited with the old and new figures. Refused (404/409)
     * before anything is written.
     */
    public static void resettle(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can re-settle a claim");
            }
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!"SETTLED".equals(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be re-settled");
            }
            LocalDate date = LocalDate.parse(was.date());
            PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
            BigDecimal amount = new BigDecimal(was.amount());
            Late late = Late.of(c, sheet);
            BigDecimal settledDue = late.withCharge(
                    liveDue(amount, rateOn(c, sheet, was.id(), was.personId(), date),
                            late.mode(roundingDate(c, sheet, was.personId(), date, was.corrects()))),
                    amount, "OPEN", date, LocalDate.parse(was.dueBy()), was.personId(), was.id());
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET settled_due = ? WHERE id = ? AND sheet_id = ? AND status = 'SETTLED'")) {
                ps.setBigDecimal(1, settledDue);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            Claim claim = new Claim(was.id(), was.personId(), was.amount(), was.date(), was.note(), was.status(),
                    was.number(), money(settledDue), was.openedBy(), was.stated(), was.statedDue(), was.corrects(),
                    was.dueBy(), List.of(), was.deferredUntil(), was.proofs(), was.splitFrom(), was.lateEntry());
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                    "date=" + claim.date()));
            if (claim.number() != null) {
                fields.add("number=" + claim.number());
            }
            fields.add("old=" + (was.settledDue() == null ? "n/a" : was.settledDue()));
            fields.add("new=" + (claim.settledDue() == null ? "n/a" : claim.settledDue()));
            Audit.change("CLAIM_RESETTLED", sheet, by, fields.toArray(String[]::new));
            WatchController.notify(c, sheet, by, was.personId(), stored.person(), claim.number());
            log(c, sheet, claimId, "SETTLED", by);
            before.audit(c, by);
            return withLog(c, sheet, claim);
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/proof — raises the claim's proofs count by one; not on a
     * SETTLED or VOID claim, nor one in a closed period. The proof's kind is {@code receipt} or
     * {@code photo}; none chosen is a receipt. CLAIM_PROOF_ADDED is audited, ending
     * {@code proofs=<count>}, then {@code kind=<kind>} when a kind was chosen. Refused (400/404/409)
     * before anything is written.
     */
    public static void addProof(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        String body = ctx.body();
        ProofInput input = body == null || body.isBlank() ? null : ctx.bodyAsClass(ProofInput.class);
        String chosen = input == null || input.kind() == null ? "" : input.kind().trim();
        if (!chosen.isEmpty() && !SettingController.PROOF_KINDS_ALLOWED.contains(chosen)) {
            throw new BadRequestResponse("A proof's kind must be receipt or photo");
        }
        boolean photo = SettingController.PROOF_PHOTO.equals(chosen);
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if ("SETTLED".equals(was.status()) || "VOID".equals(was.status()) || "DELETED".equals(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be given a proof");
            }
            PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET proofs = proofs + 1, proof_photos = proof_photos + ? WHERE id = ? AND sheet_id = ? AND status = ? AND proofs = ?")) {
                ps.setInt(1, photo ? 1 : 0);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, was.status());
                ps.setInt(5, was.proofs());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            Claim claim = new Claim(was.id(), was.personId(), was.amount(), was.date(), was.note(), was.status(),
                    was.number(), was.settledDue(), was.openedBy(), was.stated(), was.statedDue(), was.corrects(),
                    was.dueBy(), List.of(), was.deferredUntil(), was.proofs() + 1, was.splitFrom(), was.lateEntry());
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                    "date=" + claim.date()));
            if (claim.number() != null) {
                fields.add("number=" + claim.number());
            }
            fields.add("proofs=" + claim.proofs());
            if (!chosen.isEmpty()) {
                fields.add("kind=" + chosen);
            }
            Audit.change("CLAIM_PROOF_ADDED", sheet, by, fields.toArray(String[]::new));
            before.audit(c, by);
            return withLog(c, sheet, claim);
        });
        ctx.json(saved);
    }

    /** A proof to add: its kind, {@code receipt} or {@code photo}; blank or null for none chosen (a receipt). */
    public record ProofInput(String kind) {
    }

    /** The date to defer a claim until (yyyy-mm-dd). */
    public record DeferInput(String until) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/defer — defers an OPEN claim (not in a closed period)
     * until a date after the sheet's today; CLAIM_DEFERRED is audited, ending {@code until=<date>}.
     * Refused (400/404/409) before anything is written.
     */
    public static void defer(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        DeferInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(DeferInput.class);
        String raw = body == null || body.until() == null ? "" : body.until().trim();
        LocalDate until;
        try {
            until = LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The date to defer until must be yyyy-mm-dd");
        }
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!"OPEN".equals(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be deferred");
            }
            if (!until.isAfter(SheetController.today(c, sheet))) {
                throw new ConflictResponse("A claim can only be deferred to a date after today");
            }
            PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET deferred_until = ? WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                ps.setDate(1, Date.valueOf(until));
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            Claim claim = new Claim(was.id(), was.personId(), was.amount(), was.date(), was.note(), was.status(),
                    was.number(), was.settledDue(), was.openedBy(), was.stated(), was.statedDue(), was.corrects(),
                    was.dueBy(), List.of(), until.toString(), was.proofs(), was.splitFrom(), was.lateEntry());
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                    "date=" + claim.date()));
            if (claim.number() != null) {
                fields.add("number=" + claim.number());
            }
            fields.add("until=" + until);
            Audit.change("CLAIM_DEFERRED", sheet, by, fields.toArray(String[]::new));
            before.audit(c, by);
            return withLog(c, sheet, claim);
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/remind — reminds an OPEN or PENDING claim, once per
     * sheet's today: the claim's reminded date becomes the sheet's today and REMIND is audited, naming
     * the claim like every claim line. When the sheet has an escalation gap and the claim's previous
     * reminder was at least that many days before the sheet's today, the claim is escalated: ESCALATE,
     * naming it the same way, follows the REMIND line, once per claim ever. Refused (404/409) before
     * anything is written.
     */
    public static void remind(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        Claim saved = Database.transaction(c -> {
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!isOpen(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be reminded");
            }
            LocalDate today = SheetController.today(c, sheet);
            LocalDate previous = null;
            boolean escalated = false;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT reminded_on, escalated FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        Date d = rs.getDate(1);
                        previous = d == null ? null : d.toLocalDate();
                        escalated = rs.getBoolean(2);
                    }
                }
            }
            Integer gap = SettingController.escalateAfter(c, sheet);
            boolean escalate = gap != null && !escalated && previous != null
                    && !previous.plusDays(gap).isAfter(today);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET reminded_on = ?, escalated = escalated OR ? WHERE id = ? AND sheet_id = ? AND status = ?"
                            + " AND (reminded_on IS NULL OR reminded_on <> ?)")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setBoolean(2, escalate);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                ps.setString(5, was.status());
                ps.setDate(6, Date.valueOf(today));
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was already reminded today");
                }
            }
            audit("REMIND", sheet, by, stored.person(), was);
            if (escalate) {
                audit("ESCALATE", sheet, by, stored.person(), was);
            }
            return withLog(c, sheet, was);
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/waive — a steward waives an OPEN or PENDING claim's late
     * charge: the claim bears no late charge from then on, whatever its overdue state. CLAIM_WAIVED is
     * audited, naming the claim like every claim line. Refused (404/409) before anything is written:
     * by anyone not a steward, for a claim of any other status, or one already waived.
     */
    public static void waive(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can waive a claim's late charge");
            }
            if (!isOpen(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim's late charge cannot be waived");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET waived = TRUE WHERE id = ? AND sheet_id = ? AND status = ? AND NOT waived")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.setString(3, was.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's late charge is already waived");
                }
            }
            audit("CLAIM_WAIVED", sheet, by, stored.person(), was);
            before.audit(c, by);
            return withLog(c, sheet, was);
        });
        ctx.json(saved);
    }

    /** The user a REVIEW claim's review is assigned to, as typed. */
    public record ReviewAssignInput(String user) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/review-assign — a steward assigns a REVIEW claim's review
     * to a user (replacing any earlier assignee): REVIEW_ASSIGNED is audited, naming the claim like
     * every claim line, then {@code user=<user>}. Refused (400/409) before anything is written: a blank
     * user, a claim of any other status, or anyone not a steward.
     */
    public static void assignReview(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        ReviewAssignInput body = ctx.bodyAsClass(ReviewAssignInput.class);
        String user = body == null || body.user() == null ? "" : body.user().trim();
        Claim saved = Database.transaction(c -> {
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can assign a review");
            }
            if (!"REVIEW".equals(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim has no review to assign");
            }
            if (user.isEmpty()) {
                throw new BadRequestResponse("Type the user to assign the review to");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET review_user = ? WHERE id = ? AND sheet_id = ? AND status = 'REVIEW'")) {
                ps.setString(1, user);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed meanwhile");
                }
            }
            auditWith("REVIEW_ASSIGNED", sheet, by, stored.person(), was, was.number(), "user=" + user);
            return withLog(c, sheet, was);
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/hold — holds an OPEN or PENDING claim, or releases it when
     * held: CLAIM_HELD or CLAIM_RELEASED is audited, naming the claim like every claim line. While held
     * the claim counts in no live total unless bound by a statement. Refused (404/409) before anything
     * is written for a claim of any other status.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!isOpen(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be held or released");
            }
            boolean hold = !was.held();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET held = ? WHERE id = ? AND sheet_id = ? AND status = ? AND held = ?")) {
                ps.setBoolean(1, hold);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, was.status());
                ps.setBoolean(5, was.held());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed meanwhile");
                }
            }
            audit(hold ? "CLAIM_HELD" : "CLAIM_RELEASED", sheet, by, stored.person(), was);
            before.audit(c, by);
            return withLog(c, sheet, was);
        });
        ctx.json(saved);
    }

    /**
     * GET /api/sheets/{id}/claims/{claimId}/timeline — the audit lines about the claim, newest first,
     * each as the audit file holds it: for a numbered claim the lines carrying {@code number=<its
     * number>}; for a claim with no number the lines without a number that name its person, amount and
     * date together ({@code person=}, {@code amount=}, {@code date=}; the name compared as names are
     * compared, case ignored). 404 when the sheet has no such claim.
     */
    public static void timeline(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Stored stored = Database.transaction(c -> stored(c, sheet, claimId));
        Claim claim = stored.claim();
        String number = claim.number();
        List<String> out = new ArrayList<>();
        for (String line : Audit.linesOf(sheet)) {
            if (aboutClaim(line, number, stored.person(), claim.amount(), claim.date())) {
                out.add(line);
            }
        }
        java.util.Collections.reverse(out);
        ctx.json(out);
    }

    /** Whether the audit {@code line} is about the claim (see {@link #timeline}). */
    private static boolean aboutClaim(String line, String number, String person, String amount, String date) {
        String[] fields = line.split(" ");
        boolean numbered = false;
        boolean personSeen = false;
        boolean amountSeen = false;
        boolean dateSeen = false;
        for (int i = 1; i < fields.length; i++) {
            String f = fields[i];
            if (f.startsWith("number=")) {
                if (number != null && f.equals("number=" + number)) {
                    return true;
                }
                numbered = true;
            } else if (f.startsWith("person=")) {
                personSeen |= f.substring(7).equalsIgnoreCase(person.trim());
            } else if (f.equals("amount=" + amount)) {
                amountSeen = true;
            } else if (f.equals("date=" + date)) {
                dateSeen = true;
            }
        }
        return number == null && !numbered && personSeen && amountSeen && dateSeen;
    }

    /** The new date of a claim (yyyy-mm-dd). */
    public record RedateInput(String date) {
    }

    /** The statuses a claim's due-by may be set on. */
    private static final Set<String> DUE_BY_SETTABLE = Set.of("DRAFT", "OPEN", "PENDING");

    /** The body of setting a claim's due-by: the new due-by (yyyy-mm-dd). */
    public record DueByInput(String dueBy) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/due-by — a steward sets the due-by of a DRAFT, OPEN or
     * PENDING claim directly. Neither the old nor the new due-by may be in a closed period. A due-by
     * set this way stays as set: a holiday added later does not move it; overdue, the late charge,
     * grace and the claim's period follow it. CLAIM_DUE_BY_SET is audited, ending
     * {@code old=<old due-by> new=<new due-by>}. Refused (400/404/409) before anything is written.
     */
    public static void setDueBy(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        DueByInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(DueByInput.class);
        String raw = body == null || body.dueBy() == null ? "" : body.dueBy().trim();
        LocalDate to;
        try {
            to = LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The new due-by must be yyyy-mm-dd");
        }
        Claim saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can set a claim's due-by");
            }
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!DUE_BY_SETTABLE.contains(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim's due-by cannot be set");
            }
            LocalDate from = LocalDate.parse(was.dueBy());
            PeriodController.requireOpen(c, sheet, from);
            PeriodController.requireOpen(c, sheet, to);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ? AND sheet_id = ? AND status = ? AND due_by = ?")) {
                ps.setDate(1, Date.valueOf(to));
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, was.status());
                ps.setDate(5, Date.valueOf(from));
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + was.amount(),
                    "date=" + was.date()));
            if (was.number() != null) {
                fields.add("number=" + was.number());
            }
            fields.add("old=" + from);
            fields.add("new=" + to);
            Audit.change("CLAIM_DUE_BY_SET", sheet, by, fields.toArray(String[]::new));
            before.audit(c, by);
            return withLog(c, sheet, stored(c, sheet, claimId).claim());
        });
        ctx.json(saved);
    }

    /** The statuses a claim may be re-dated from. */
    private static final Set<String> REDATABLE = Set.of("OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/redate — a steward re-dates an OPEN or PENDING claim.
     * Its due-by may not be in a closed period, and the new date may not be after its person's
     * retirement. Its due-by stays as it was fixed and a figure a statement bound it to stays bound,
     * so it keeps its period and its number. CLAIM_REDATED is audited, ending {@code old=<old date> new=<new date>}.
     * Refused (400/404/409) before anything is written.
     */
    public static void redate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        RedateInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RedateInput.class);
        LocalDate to = redateTo(body == null ? null : body.date());
        Claim saved = Database.transaction(c -> redate(c, sheet, by, claimId, to));
        ctx.json(saved);
    }

    /** Parses a new claim date (yyyy-mm-dd); 400 when it is not one. */
    private static LocalDate redateTo(String date) {
        String raw = date == null ? "" : date.trim();
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The new date must be yyyy-mm-dd");
        }
    }

    /**
     * Re-dates one claim by the rules of the single re-date, writing its audit lines; refused
     * (404/409) before anything is written.
     */
    private static Claim redate(Connection c, String sheet, String by, long claimId, LocalDate to) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
            throw new ConflictResponse("Only a steward can re-date a claim");
        }
        Stored stored = stored(c, sheet, claimId);
        Claim was = stored.claim();
        if (!REDATABLE.contains(was.status())) {
            throw new ConflictResponse("A " + was.status() + " claim cannot be re-dated");
        }
        LocalDate from = LocalDate.parse(was.date());
        // The due-by stays as it was fixed, so the claim keeps its period and its number.
        PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
        PersonController.requireNotRetiredOn(c, sheet, was.personId(), to);
        String number = was.number();
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET claim_date = ? WHERE id = ? AND sheet_id = ? AND status = ? AND claim_date = ?")) {
            ps.setDate(1, Date.valueOf(to));
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.setString(4, was.status());
            ps.setDate(5, Date.valueOf(from));
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        Claim claim = new Claim(was.id(), was.personId(), was.amount(), to.toString(), was.note(), was.status(),
                number, was.settledDue(), was.openedBy(), was.stated(), was.statedDue(), was.corrects(),
                was.dueBy(), List.of(), was.deferredUntil(), was.proofs(), was.splitFrom(), was.lateEntry());
        List<String> fields = new ArrayList<>(List.of("person=" + stored.person(), "amount=" + claim.amount(),
                "date=" + claim.date()));
        if (claim.number() != null) {
            fields.add("number=" + claim.number());
        }
        fields.add("old=" + from);
        fields.add("new=" + to);
        Audit.change("CLAIM_REDATED", sheet, by, fields.toArray(String[]::new));
        before.audit(c, by);
        return withLog(c, sheet, claim);
    }

    /** The claims to re-date together, and their new date. */
    public record BulkRedateInput(List<Long> ids, String date) {
    }

    /** What a bulk re-date did: how many it re-dated, how many it refused, and the claims it re-dated. */
    public record BulkRedateResult(int redated, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-bulk/redate — re-dates every selected claim to the given date, each
     * on its own by the rules of the single re-date, in list order (people in the order they were
     * added, newest claim first within a person). A claim that cannot be re-dated (or is not on the
     * sheet) is left as it is and counted as refused.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        BulkRedateInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkRedateInput.class);
        LocalDate to = redateTo(body == null ? null : body.date());
        Set<Long> wanted = new java.util.LinkedHashSet<>(body.ids() == null ? List.of() : body.ids());
        wanted.remove(null);
        if (RoleController.viewer(ctx) || SheetController.archived(ctx)) {
            ctx.json(new BulkRedateResult(0, wanted.size(), List.of()));
            return;
        }
        List<Long> ordered = listOrder(sheet, wanted);
        List<Claim> redated = new ArrayList<>();
        for (long claimId : ordered) {
            try {
                redated.add(Database.transaction(c -> redate(c, sheet, by, claimId, to)));
            } catch (HttpResponseException refused) {
                // Left as it is: the refusal rolled back its own transaction only.
            }
        }
        ctx.json(new BulkRedateResult(redated.size(), wanted.size() - redated.size(), redated));
    }

    /** The person a claim is moved to. */
    public record ReassignInput(Long personId) {
    }

    /** The statuses a claim may be moved to another person from. */
    private static final Set<String> MOVABLE = Set.of("DRAFT", "OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/reassign — a steward moves a DRAFT, OPEN or PENDING claim
     * to another person on the sheet. The claim keeps its date, keeps any number it has
     * (one not yet settled has none: it is numbered at settlement), loses any figure a
     * statement bound it to (it is live until its new person's next statement) and is listed as its
     * new person's newest claim. Refused (400/404/409) before anything is written.
     */
    public static void reassign(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        ReassignInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReassignInput.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose the person to move the claim to");
        }
        long toId = body.personId();
        Claim saved = Database.transaction(c -> move(c, sheet, by, claimId, toId, false));
        ctx.json(saved);
    }

    /**
     * Moves the claim to the person {@code toId} inside the caller's transaction by the rules of the
     * single move, writing its audit lines; refused (404/409) before anything is written. A bulk move
     * also takes a claim already the person's: it is listed as their newest claim again.
     */
    private static Claim move(Connection c, String sheet, String by, long claimId, long toId, boolean bulk)
            throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        if (!RoleController.allowed(c, sheet, by, "reassign")) {
            throw new ConflictResponse("Your role may not move a claim to another person");
        }
        Stored stored = stored(c, sheet, claimId);
        Claim was = stored.claim();
        if (!MOVABLE.contains(was.status())) {
            throw new ConflictResponse("A " + was.status() + " claim cannot be moved");
        }
        if (!bulk && was.personId() == toId) {
            throw new ConflictResponse("The claim is already that person's");
        }
        String to = personName(c, sheet, toId);
        LocalDate date = LocalDate.parse(was.date());
        PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
        PersonController.requireNotRetiredOn(c, sheet, toId, date);
        // A correction keeps the claim it names when it moves: what it corrects was checked when it
        // was saved, and is not checked again against its new person.
        // A claim not yet settled has no number to keep: it is numbered when it is settled. One
        // numbered before numbering moved to settlement keeps its number.
        Integer sheetNumber = null;
        String number = was.number();
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, stated = FALSE, stated_due = NULL, listed = ?,"
                        + " claim_label = ?, claim_number = ?"
                        + " WHERE id = ? AND sheet_id = ? AND person_id = ? AND status = ?")) {
            ps.setLong(1, toId);
            ps.setLong(2, nextListed(c, sheet));
            ps.setString(3, number);
            ps.setObject(4, sheetNumber, java.sql.Types.INTEGER);
            ps.setLong(5, claimId);
            ps.setString(6, sheet);
            ps.setLong(7, was.personId());
            ps.setString(8, was.status());
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The claim was changed by someone else");
            }
        }
        Claim claim = new Claim(was.id(), toId, was.amount(), was.date(), was.note(), was.status(),
                number, was.settledDue(), was.openedBy(), false, null, was.corrects(), was.dueBy(), List.of(),
                was.deferredUntil(), was.proofs(), was.splitFrom(), was.lateEntry());
        List<String> fields = new ArrayList<>(List.of("person=" + to, "amount=" + claim.amount(),
                "date=" + claim.date()));
        if (claim.number() != null) {
            fields.add("number=" + claim.number());
        }
        fields.add("from=" + stored.person());
        fields.add("to=" + to);
        Audit.change("CLAIM_REASSIGNED", sheet, by, fields.toArray(String[]::new));
        before.audit(c, by);
        return withLog(c, sheet, claim);
    }

    /** The claims to move together, and the person to move them to. */
    public record BulkReassignInput(List<Long> ids, Long personId) {
    }

    /** What a bulk move did: how many it moved, how many it refused, and the claims it moved in order. */
    public record BulkReassignResult(int reassigned, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-bulk/reassign — moves every selected claim to the chosen person,
     * each on its own by the rules of the single move, in list order (people in the order they were
     * added, newest claim first within a person). A claim that cannot be moved (or is not on the
     * sheet) is left as it is and counted as refused.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        BulkReassignInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkReassignInput.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose the person to move the claims to");
        }
        long toId = body.personId();
        Set<Long> wanted = new java.util.LinkedHashSet<>(body.ids() == null ? List.of() : body.ids());
        wanted.remove(null);
        if (RoleController.viewer(ctx) || SheetController.archived(ctx)) {
            ctx.json(new BulkReassignResult(0, wanted.size(), List.of()));
            return;
        }
        List<Long> ordered = listOrder(sheet, wanted);
        List<Claim> moved = new ArrayList<>();
        for (long claimId : ordered) {
            try {
                moved.add(Database.transaction(c -> move(c, sheet, by, claimId, toId, true)));
            } catch (HttpResponseException refused) {
                // Left as it is: the refusal rolled back its own transaction only.
            }
        }
        ctx.json(new BulkReassignResult(moved.size(), wanted.size() - moved.size(), moved));
    }

    /** The amount to split off a claim. */
    public record SplitInput(String amount) {
    }

    /** What a split did: the original claim as it is now, and the new claim split off it. */
    public record SplitResult(Claim original, Claim added) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/split — splits an amount (above 0.00 and below the
     * claim's amount) off an OPEN claim that is not deferred nor in a closed period, by a user whose
     * role may open a claim. The claim keeps the rest of its amount and loses any figure a statement
     * bound it to; a new OPEN claim with the split-off amount, the same date and note, the next
     * number, opened by the user and with a due-by fixed now from the terms in force on the date, is
     * listed as its person's newest claim and shows the original's number as split-from; it is a late
     * entry when that due-by falls in a soft-closed period.
     * CLAIM_SPLIT (ending {@code into=<new number>}), then CLAIM_OPENED for the new claim, then the
     * rollup lines are audited. Refused (400/404/409) before anything is written.
     */
    public static void split(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        SplitInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitInput.class);
        String raw = body == null || body.amount() == null ? "" : body.amount().trim();
        if (!AMOUNT.matcher(raw).matches()) {
            throw new BadRequestResponse("The amount to split off must be a number with up to two decimals");
        }
        BigDecimal part = new BigDecimal(raw).setScale(2);
        SplitResult result = Database.transaction(c -> splitOff(c, sheet, by, claimId, part));
        ctx.json(result);
    }

    /** Splits {@code part} off the claim inside the caller's transaction exactly as the split button does; refused (400/404/409). */
    private static SplitResult splitOff(Connection c, String sheet, String by, long claimId, BigDecimal part)
            throws SQLException {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Stored stored = stored(c, sheet, claimId);
            Claim was = stored.claim();
            if (!"OPEN".equals(was.status())) {
                throw new ConflictResponse("A " + was.status() + " claim cannot be split");
            }
            LocalDate today = SheetController.today(c, sheet);
            if (deferred(was.deferredUntil(), was.stated(), today)) {
                throw new ConflictResponse("A deferred claim cannot be split");
            }
            LocalDate date = LocalDate.parse(was.date());
            // A split is judged by the original claim alone: its due-by's period.
            PeriodController.requireOpen(c, sheet, LocalDate.parse(was.dueBy()));
            if (!RoleController.allowed(c, sheet, by, "open")) {
                throw new ConflictResponse("Your role may not open a claim, so it may not split one");
            }
            BigDecimal amount = new BigDecimal(was.amount());
            if (part.signum() <= 0 || part.compareTo(amount) >= 0) {
                throw new BadRequestResponse("The amount to split off must be above 0.00 and below the claim's amount");
            }
            BigDecimal rest = amount.subtract(part).setScale(2);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL"
                            + " WHERE id = ? AND sheet_id = ? AND status = 'OPEN' AND amount = ?")) {
                ps.setBigDecimal(1, rest);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setBigDecimal(4, amount);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            // The part split off is a claim created now: the terms in force on the sheet's today.
            int terms = SettingController.termsOn(c, sheet, was.personId(), today);
            LocalDate dueBy = HolidayController.dueBy(c, sheet, date, terms);
            // The new claim is a late entry when its own due-by falls in a soft-closed period.
            boolean late = PeriodController.softClosed(c, sheet, dueBy);
            Integer sheetNumber = null;
            // The part split off is not settled, so it has no number yet.
            String number = null;
            long newId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, listed, due_by, status,"
                            + " claim_label, claim_number, opened_by, split_from, late_entry, tags, terms_days) VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?,"
                            + " (SELECT tags FROM claim WHERE id = ? AND sheet_id = ?), ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, was.personId());
                ps.setBigDecimal(3, part);
                ps.setDate(4, Date.valueOf(date));
                ps.setString(5, was.note());
                ps.setLong(6, nextListed(c, sheet));
                ps.setDate(7, Date.valueOf(dueBy));
                ps.setString(8, number);
                ps.setObject(9, sheetNumber, java.sql.Types.INTEGER);
                ps.setString(10, by);
                ps.setString(11, was.number());
                ps.setBoolean(12, late);
                ps.setLong(13, was.id());
                ps.setString(14, sheet);
                ps.setInt(15, terms);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    newId = keys.getLong(1);
                }
            }
            Claim original = new Claim(was.id(), was.personId(), rest.toPlainString(), was.date(), was.note(),
                    was.status(), was.number(), was.settledDue(), was.openedBy(), false, null, was.corrects(),
                    was.dueBy(), List.of(), was.deferredUntil(), was.proofs(), was.splitFrom(), was.lateEntry());
            Claim added = new Claim(newId, was.personId(), part.toPlainString(), was.date(), was.note(), "OPEN",
                    number, null, by, false, null, null, dueBy.toString(), List.of(), null, 0, was.number(), late);
            List<String> splitFields = new ArrayList<>(List.of("person=" + stored.person(),
                    "amount=" + original.amount(), "date=" + original.date()));
            if (original.number() != null) {
                splitFields.add("number=" + original.number());
            }
            splitFields.add("into=" + (number == null ? "" : number));
            Audit.change("CLAIM_SPLIT", sheet, by, splitFields.toArray(String[]::new));
            audit("CLAIM_OPENED", sheet, by, stored.person(), added);
            log(c, sheet, newId, "OPEN", by);
            before.audit(c, by);
            return new SplitResult(withLog(c, sheet, original), withLog(c, sheet, added));
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle-part — splits {@code amount} off an OPEN claim
     * exactly as the split does, and settles the new claim at once by the signed-in user exactly as
     * the settle does (PENDING when the clerk limit says so), with the four-eyes rules and the proof
     * rule judged on the original claim as it was. Either refused refuses the whole: nothing is
     * written, to the store or the audit file. Returns the original as it is now and the new claim.
     */
    public static void settlePart(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String by = SessionController.user(ctx);
        SplitInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitInput.class);
        String raw = body == null || body.amount() == null ? "" : body.amount().trim();
        if (!AMOUNT.matcher(raw).matches()) {
            throw new BadRequestResponse("The amount to settle must be a number with up to two decimals");
        }
        BigDecimal part = new BigDecimal(raw).setScale(2);
        SplitResult result = Audit.held(() -> Database.transaction(c -> {
            Claim judged = stored(c, sheet, claimId).claim();
            SplitResult split = splitOff(c, sheet, by, claimId, part);
            Claim settled = transition(c, sheet, by, split.added().id(), TRANSITIONS.get("settle"), null, null, judged);
            return new SplitResult(split.original(), settled);
        }));
        ctx.json(result);
    }

    /**
     * The sheet's next place in the claim list (newest first): above every claim on it. Taken under
     * the sheet's lock ({@link Rollup#before}), so two changes never take the same place.
     */
    static long nextListed(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(MAX(listed), 0) + 1 FROM claim WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    record Stored(Claim claim, String person) {
    }

    /** The claim {@code claimId} on the sheet with its person's name; 404 when there is none. */
    /** The user who last edited the claim, or null when it was never edited. */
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

    static Stored stored(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.claim_label,"
                        + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by, cl.deferred_until, cl.proofs, cl.split_from, cl.late_entry, cl.proof_photos, cl.held"
                        + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                        + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                Claim claim = new Claim(claimId, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                        rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                        rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                        rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                        rs.getDate(13).toLocalDate().toString(), List.of(), date(rs.getDate(14)),
                        rs.getInt(15), rs.getString(16), rs.getBoolean(17), null, null, null, List.of(), null,
                        List.of(), false, rs.getInt(18), rs.getBoolean(19));
                return new Stored(claim, rs.getString(6));
            }
        }
    }

    /** Amounts as the screen shows them (two decimals), dates as yyyy-mm-dd. */
    private static void audit(String event, String sheet, String by, String person, Claim claim) {
        audit(event, sheet, by, person, claim, claim.number());
    }

    /** A claim with a number carries {@code number=} at the end of its audit line. */
    private static void audit(String event, String sheet, String by, String person, Claim claim, String number) {
        auditWith(event, sheet, by, person, claim, number);
    }

    /** A claim line naming the claim (its number at the end of that when it has one), then {@code extra}. */
    static void auditWith(String event, String sheet, String by, String person, Claim claim, String number,
            String... extra) {
        List<String> fields = new ArrayList<>(List.of("person=" + person, "amount=" + claim.amount(),
                "date=" + claim.date()));
        if (number != null) {
            fields.add("number=" + number);
        }
        fields.addAll(List.of(extra));
        Audit.change(event, sheet, by, fields.toArray(String[]::new));
    }

    /** A number taken for a claim: the old plain sheet-wide number (always null now: numbers are FY<yyyy>-<n> or per period) and the number shown. */
    record Numbered(Integer sheetNumber, String label) {
    }

    /**
     * Takes the next number a claim due by {@code dueBy} is given on the sheet now: the sheet's next,
     * or its period's once period numbering is in force (as a moved claim is renumbered).
     */
    static Numbered takeNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        if (periodNumbering(c, sheet)) {
            return new Numbered(null, nextPeriodNumber(c, sheet, dueBy));
        }
        return new Numbered(null, nextNumber(c, sheet, dueBy));
    }

    /**
     * Takes the next claim number of the sheet's tree, {@code FY<yyyy>-<n>}: within the fiscal year (of the sheet's
     * fiscal start month) holding {@code dueBy}, the date that places a claim in a period. The sheets sharing its
     * topmost ancestor share one sequence per fiscal year, so the number follows the last one given in that year on
     * any sheet of the tree (each sheet records the last number it gave in each year). The tree's rows are locked, in
     * id order, until the transaction ends, so two claims opened at once anywhere in the tree get different numbers.
     */
    private static String nextNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        int startMonth = SettingController.fiscalStartMonth(c, sheet);
        int year = dueBy.getMonthValue() >= startMonth ? dueBy.getYear() : dueBy.getYear() - 1;
        String fy = "FY" + year;
        List<String> up = RateController.ancestors(c, sheet, Integer.MAX_VALUE);
        String root = up.isEmpty() ? sheet : up.get(up.size() - 1);
        java.util.TreeSet<String> tree = new java.util.TreeSet<>(SheetController.descendants(c, root));
        tree.add(root);
        tree.add(sheet);
        int last = 0;
        boolean found = false;
        for (String id : tree) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE sheet SET last_claim_number = last_claim_number WHERE id = ?")) {
                ps.setString(1, id);
                if (ps.executeUpdate() == 0) {
                    continue;
                }
            }
            found |= id.equals(sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last_number FROM fiscal_number_seq WHERE sheet_id = ? AND fiscal_year = ?")) {
                ps.setString(1, id);
                ps.setString(2, fy);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = Math.max(last, rs.getInt(1));
                    }
                }
            }
        }
        if (!found) {
            throw new NotFoundResponse("No such sheet");
        }
        int next = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO fiscal_number_seq s USING (VALUES (CAST(? AS VARCHAR(200)), CAST(? AS VARCHAR(20)), ?)) v (sheet_id, fiscal_year, last_number)"
                        + " ON s.sheet_id = v.sheet_id AND s.fiscal_year = v.fiscal_year"
                        + " WHEN MATCHED THEN UPDATE SET last_number = v.last_number"
                        + " WHEN NOT MATCHED THEN INSERT (sheet_id, fiscal_year, last_number) VALUES (v.sheet_id, v.fiscal_year, v.last_number)")) {
            ps.setString(1, sheet);
            ps.setString(2, fy);
            ps.setInt(3, next);
            ps.executeUpdate();
        }
        return fy + "-" + next;
    }

    /** Whether period numbering is in force: the setting is a date and the sheet's today is on or after it. */
    private static boolean periodNumbering(Connection c, String sheet) throws SQLException {
        LocalDate from = SettingController.periodNumberingFrom(c, sheet);
        return from != null && !SheetController.today(c, sheet).isBefore(from);
    }

    /**
     * Takes the next number within the period holding {@code date} (a claim's due-by; {@code <name>-<n>}), or within
     * the sequence of claims in no period ({@code X-<n>}). The sequence row is locked by the update
     * until the transaction ends, so two claims opened at once get different numbers.
     */
    private static String nextPeriodNumber(Connection c, String sheet, LocalDate date) throws SQLException {
        String prefix = periodPrefix(c, sheet, date);
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO period_number_seq s USING (VALUES (CAST(? AS VARCHAR(200)), CAST(? AS VARCHAR(200)))) v (sheet_id, prefix)"
                        + " ON s.sheet_id = v.sheet_id AND s.prefix = v.prefix"
                        + " WHEN MATCHED THEN UPDATE SET last_number = s.last_number + 1"
                        + " WHEN NOT MATCHED THEN INSERT (sheet_id, prefix, last_number) VALUES (v.sheet_id, v.prefix, 1)")) {
            ps.setString(1, sheet);
            ps.setString(2, prefix);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT last_number FROM period_number_seq WHERE sheet_id = ? AND prefix = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, prefix);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return prefix + "-" + rs.getInt(1);
            }
        }
    }

    /** The name of the period holding {@code date}, or {@code X} when it is in no period. */
    private static String periodPrefix(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "X";
            }
        }
    }

    private static Claim claim(long id, long personId, Valid in, String status, String number,
            String settledDue, String openedBy, boolean stated, String statedDue, String dueBy, String deferredUntil,
            int proofs, boolean lateEntry) {
        return new Claim(id, personId, in.amount().toPlainString(), in.date().toString(), in.note(), status, number,
                settledDue, openedBy, stated, statedDue, in.corrects(), dueBy, List.of(), deferredUntil, proofs, null, lateEntry);
    }

    /** Two decimals, or null. */
    static String money(BigDecimal v) {
        return v == null ? null : v.setScale(2).toPlainString();
    }

    /** amount × pct / 100, rounded to the cent by {@code mode} (as the screen works it); null without a rate. */
    static BigDecimal due(BigDecimal amount, BigDecimal pct, RoundingMode mode) {
        return pct == null ? null : amount.multiply(pct).movePointLeft(2).setScale(2, mode);
    }

    /**
     * The date a claim rounds by: its own date, or for a correction the date of the claim (of the
     * same person) it corrects, when there is one.
     */
    static LocalDate roundingDate(Connection c, String sheet, long personId, LocalDate date, String corrects)
            throws SQLException {
        if (corrects == null) {
            return date;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_date FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_label = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, corrects);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getDate(1).toLocalDate() : date;
            }
        }
    }

    /**
     * What a sheet's late charge and rounding work from: its today, its late percent and its policy
     * date (the sheet's today when blank). A claim is overdue when it is OPEN (or PENDING) and its
     * due-by (fixed when it was created) plus its grace days is before today: the grace in force on
     * the claim's date for the grade its person has on that date (none when blank).
     */
    record Late(LocalDate today, SettingController.Values settings, LocalDate policy,
            Map<Long, List<PersonController.GradeFrom>> grades, Set<Long> waived) {

        static Late of(Connection c, String sheet) throws SQLException {
            LocalDate today = SheetController.today(c, sheet);
            LocalDate policy = SettingController.policyDate(c, sheet);
            return new Late(today, SettingController.values(c, sheet),
                    policy == null ? today : policy, PersonController.grades(c, sheet), waivedClaims(c, sheet));
        }

        /** The ids of the sheet's claims whose late charge was waived. */
        private static Set<Long> waivedClaims(Connection c, String sheet) throws SQLException {
            Set<Long> out = new HashSet<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM claim WHERE sheet_id = ? AND waived")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(rs.getLong(1));
                    }
                }
            }
            return out;
        }

        /** The date a claim of the person dated {@code date} due by {@code dueBy} is late from: its
         *  due-by plus the grace in force on its date for its person's grade on that date. */
        LocalDate graced(long personId, LocalDate date, LocalDate dueBy) {
            String grade = PersonController.gradeOn(grades.getOrDefault(personId, List.of()), date);
            Integer grace = settings.grace(grade, date);
            return grace == null ? dueBy : dueBy.plusDays(grace);
        }

        /** Whether an open claim of the person dated {@code date} due by {@code dueBy} is overdue on today. */
        boolean overdue(long personId, LocalDate date, LocalDate dueBy) {
            return graced(personId, date, dueBy).isBefore(today);
        }

        /** The floor in force on a claim's date {@code date}. */
        BigDecimal floor(LocalDate date) {
            return settings.floor(date);
        }

        /** How a claim rounding by {@code date} rounds: by the rounding mode in force on that date when
         *  there is one; else half up before the policy date, half to even on or after it. */
        RoundingMode mode(LocalDate date) {
            RoundingMode set = settings.rounding(date);
            if (set != null) {
                return set;
            }
            return date.isBefore(policy) ? RoundingMode.HALF_UP : RoundingMode.HALF_EVEN;
        }

        /** The full 30 days an open claim due by {@code dueBy} is overdue on today; 0 when it is not. */
        int periods(String status, LocalDate dueBy) {
            if (!isOpen(status)) {
                return 0;
            }
            long days = java.time.temporal.ChronoUnit.DAYS.between(dueBy, today);
            return days <= 0 ? 0 : (int) (days / 30);
        }

        /**
         * The figure raised to the floor in force on the claim's date {@code date}, with its late charge
         * (worked out on that floored figure) on top: for every full 30 days the claim is overdue, the
         * late percent in force on that boundary date (its due-by plus grace plus 30, 60, 90 ... days) of the
         * figure plus the charges of the boundaries before it (compounding), each rounded like the claim, added up; a boundary whose percent is 0.00 adds
         * nothing. A null figure
         * stays null; a correction ({@code amount} below zero) has no late charge and no floor. A claim
         * {@code claimId} whose late charge was waived has none, whatever its overdue state.
         */
        BigDecimal withCharge(BigDecimal figure, BigDecimal amount, String status, LocalDate date, LocalDate shownDueBy,
                long personId, long claimId) {
            if (figure == null || isCorrection(amount)) {
                return figure;
            }
            LocalDate dueBy = graced(personId, date, shownDueBy);
            int n = waived.contains(claimId) ? 0 : periods(status, dueBy);
            RoundingMode mode = mode(date);
            // The floor first, then the late charge worked out on the floored figure.
            BigDecimal total = floored(figure, floor(date));
            for (int k = 1; k <= n; k++) {
                BigDecimal pct = settings.latePct(dueBy.plusDays(30L * k));
                if (pct != null && pct.signum() != 0) {
                    total = total.add(due(total, pct, mode));
                }
            }
            return total;
        }
    }

    /**
     * A claim's rate figure at {@code pct}, before any late charge and the floor (both applied by
     * {@link Late#withCharge}); null without a rate.
     */
    static BigDecimal liveDue(BigDecimal amount, BigDecimal pct, RoundingMode mode) {
        return due(amount, pct, mode);
    }

    /** A rate figure raised to the sheet's floor; null (no rate) stays null. */
    static BigDecimal floored(BigDecimal due, BigDecimal floor) {
        return due == null || floor == null || due.compareTo(floor) >= 0 ? due : floor.setScale(2);
    }

    /**
     * The sheet's rate in force on {@code date} for the grade the person has on that date: the one
     * whose from-date is the latest on or before it (no from-date: from the beginning of time), unless
     * its to-date is before {@code date}; with none, the parent sheets' ({@link RateController.Chain});
     * null when no level has one. Forward-only rates apply only to claims added after them.
     */
    private static BigDecimal rateOn(Connection c, String sheet, long claimId, long personId, LocalDate date)
            throws SQLException {
        String grade = PersonController.gradeOn(
                PersonController.grades(c, sheet).getOrDefault(personId, List.of()), date);
        // A forward-only rate saved after the claim was added does not apply to it.
        return RateController.chain(c, sheet).on(grade, date, claimId);
    }

    /** Checks a claim's values; a blank date is {@code today}: the sheet's default entry date. */
    private static Valid valid(ClaimInput in, LocalDate today) {
        String amount = in == null || in.amount() == null ? "" : in.amount().trim();
        String date = in == null || in.date() == null ? "" : in.date().trim();
        String note = in == null || in.note() == null ? "" : in.note().trim();
        String corrects = in == null || in.corrects() == null ? "" : in.corrects().trim();
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("The amount must be a number with up to two decimals");
        }
        BigDecimal value = new BigDecimal(amount).setScale(2);
        String number = null;
        if (isCorrection(value)) {
            if (corrects.matches("\\d{1,9}")) {
                number = Integer.valueOf(corrects).toString();
            } else if (corrects.matches("\\S.{0,198}-\\d{1,9}")) {
                number = corrects;
            } else {
                throw new BadRequestResponse("A negative amount must name the number of the settled claim it corrects");
            }
        } else if (!corrects.isEmpty()) {
            throw new BadRequestResponse("Only a negative amount corrects a claim");
        }
        LocalDate d;
        try {
            d = date.isEmpty() ? today : LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The date must be yyyy-mm-dd");
        }
        return new Valid(value.signum() == 0 ? value.abs() : value, d, note, number);
    }

    /**
     * Refuses (409) a correction whose number is not that of a SETTLED claim of the same person;
     * any other claim passes.
     */
    private static void requireCorrectable(Connection c, String sheet, long personId, Valid in) throws SQLException {
        requireCorrectable(c, sheet, personId, in, null);
    }

    /**
     * As {@link #requireCorrectable(Connection, String, long, Valid)}, and refuses (409) a correction
     * larger than what remains of the claim it corrects: its amount less the corrections already made
     * against it (VOID and DELETED ones, and the claim {@code selfId} itself, left out).
     */
    private static void requireCorrectable(Connection c, String sheet, long personId, Valid in, Long selfId)
            throws SQLException {
        if (in.corrects() == null) {
            return;
        }
        BigDecimal target;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_label = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, in.corrects());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new ConflictResponse("A correction must name a settled claim of the same person");
                }
                target = rs.getBigDecimal(1);
            }
        }
        BigDecimal corrected;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM claim WHERE sheet_id = ? AND person_id = ? AND corrects = ?"
                        + " AND status NOT IN ('VOID', 'DELETED') AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, in.corrects());
            ps.setLong(4, selfId == null ? -1L : selfId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                corrected = rs.getBigDecimal(1);
            }
        }
        BigDecimal remaining = target.add(corrected).setScale(2);
        if (in.amount().negate().compareTo(remaining) > 0) {
            throw new ConflictResponse("A correction may not exceed what remains of the claim it corrects ("
                    + remaining.max(BigDecimal.ZERO.setScale(2)).toPlainString() + ")");
        }
    }

    /** The name of the person {@code personId} on the sheet; 404 when there is no such person. */
    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL")) {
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
}
