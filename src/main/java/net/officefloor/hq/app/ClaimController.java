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
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** A person's claims: added from the person's row and edited through the same form. */
public final class ClaimController {

    private static final Pattern NUMBER = Pattern.compile("[^\\s]{1,600}");

    private static final Pattern AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");

    private ClaimController() {
    }

    /** The claim form; {@code ref} is its external reference (trimmed; blank: none). */
    public record ClaimForm(String amount, String date, String note, String corrects, String ref, String tags) {

        public ClaimForm(String amount, String date, String note, String corrects, String ref) {
            this(amount, date, note, corrects, ref, null);
        }

        public ClaimForm(String amount, String date, String note, String corrects) {
            this(amount, date, note, corrects, null);
        }

        public ClaimForm(String amount, String date, String note) {
            this(amount, date, note, null, null);
        }
    }

    /**
     * A claim as the screen shows it: the amount with two decimals, the date as YYYY-MM-DD, and its
     * number (null when it has none: a draft, or a claim voided while a draft; a voided claim keeps its number) and the due fixed when it was settled
     * (null unless settled while its grade had a rate; the screen then works the due out live), and
     * who opened it (null until it is opened), and whether it is bound to a statement ({@code stated})
     * with the figure it was bound to ({@code statedDue}; null when that figure was n/a), and the number
     * of the settled claim it corrects (null unless it is a correction: a negative amount), and its
     * due-by (YYYY-MM-DD), fixed when it was created as the terms-th business day after its date (skipping Saturdays,
     * Sundays and the sheet's holidays then) with its person's own terms, else the terms of their grade in force on
     * its date (else the sheet's terms), which the claim keeps; it does not follow later changes to the terms, but a
     * holiday added later re-fixes it (see {@link Holidays}).
     */
    public record Claim(long id, long personId, String amount, String date, String note, String status,
            String number, String settledDue, String openedBy, boolean stated, String statedDue,
            String corrects, String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs,
            String splitFrom, String lockedBy, boolean lateEntry, String remindedOn, String ref, List<String> tags,
            String voidReason, Long seq, String reviewDay, boolean waived, int proofsPhoto, boolean held,
            String reviewAssigned) {

        /** A claim not yet ordered against the rates (seq null: as if added now). */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs,
                String splitFrom, String lockedBy, boolean lateEntry, String remindedOn, String ref, List<String> tags,
                String voidReason) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, remindedOn,
                    ref, tags, voidReason, null, null, false, 0, false, null);
        }

        /**
         * The claim with its place in the order of changes (its added_seq): a forward-only rate applies to
         * it only when saved before it (null: as if added now).
         */
        Claim withSeq(Long to) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, ref, tags, voidReason, to, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /** A claim voided with no reason (or not voided). */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs,
                String splitFrom, String lockedBy, boolean lateEntry, String remindedOn, String ref, List<String> tags) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, remindedOn,
                    ref, tags, null);
        }

        /** The claim with the reason it was voided with (null: none). */
        Claim withVoidReason(String to) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, ref, tags, to, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /** A claim with no external reference. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs,
                String splitFrom, String lockedBy, boolean lateEntry, String remindedOn) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, remindedOn, null, List.of());
        }

        /** The claim with its external reference (null: none). */
        Claim withRef(String to) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, to, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /** A claim with its lock and late-entry mark, never reminded. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs,
                String splitFrom, String lockedBy, boolean lateEntry) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, null);
        }

        /** The claim with the last sheet's today a reminder was written for it (null: never reminded). */
        Claim withReminded(LocalDate on) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    on == null ? null : on.toString(), ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /** A claim with its lock, not a late entry. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs,
                String splitFrom, String lockedBy) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, false);
        }

        /** The claim marked a late entry (added while the period of its due-by was soft-closed) or not. */
        Claim withLateEntry(boolean late) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, late, remindedOn, ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /** A claim as it is changed: its lock (who has its editor open) is not reported. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs,
                String splitFrom) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, null);
        }

        /** The claim with the user whose open editor locks it (null: not locked). */
        Claim withLockedBy(String user) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, user, lateEntry, remindedOn, ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue,
                String corrects, String dueBy) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue,
                    corrects, dueBy, List.of(), null, false, 0, null);
        }

        /** The claim with its status log. */
        Claim withLog(List<String> log) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /** The claim with its proofs count. */
        Claim withProofs(int count) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, count, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /** The claim with the number of the claim it was split from (null: not split off another). */
        Claim withSplitFrom(String from) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, from, lockedBy, lateEntry, remindedOn, ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /**
         * The claim with the date it is deferred until (null: never deferred); it is deferred while the
         * sheet's today is before that date, it counts (it was OPEN when deferred; it may have been settled
         * while bound since) and no statement binds it: a bound claim's deferral takes effect only once the
         * binding ends.
         */
        Claim withDeferral(LocalDate until, LocalDate today) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, until == null ? null : until.toString(),
                    until != null && counts() && !stated && today.isBefore(until), proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /** The claim with its tags, sorted (none: empty). */
        Claim withTags(List<String> to) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, ref, to == null ? List.of() : to, voidReason, seq, reviewDay, waived, proofsPhoto, held, reviewAssigned);
        }

        /**
         * The claim with its review day: the sheet's today on which it last went to REVIEW (null: never).
         * A REVIEW claim whose review day plus the sheet's review SLA is before the sheet's today is late.
         */
        Claim withReviewDay(LocalDate on) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, ref, tags, voidReason, seq, on == null ? null : on.toString(), waived, proofsPhoto, held, reviewAssigned);
        }

        /** The claim with whether a steward waived its late charge: it then bears none, overdue or not. */
        Claim withWaived(boolean to) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, ref, tags, voidReason, seq, reviewDay, to, proofsPhoto, held, reviewAssigned);
        }

        /** The claim with how many of its proofs are photos (the rest are receipts). */
        Claim withProofsPhoto(int count) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, ref, tags, voidReason, seq, reviewDay, waived, count, held, reviewAssigned);
        }

        /** The claim held (taken out of the live totals while OPEN or PENDING and not bound) or not. */
        Claim withHeld(boolean to) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, to, reviewAssigned);
        }

        /** The claim with the user a steward assigned its review to (null: none); kept whatever its status. */
        Claim withReviewAssigned(String to) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, deferred, proofs, splitFrom, lockedBy, lateEntry,
                    remindedOn, ref, tags, voidReason, seq, reviewDay, waived, proofsPhoto, held, to);
        }

        /** A claim with a negative amount is a correction of the settled claim it names. */
        boolean correction() {
            return corrects != null;
        }

        /** Open (OPEN or PENDING) and settled claims count toward every total and are bound by a statement. */
        boolean counts() {
            return open() || status.equals("SETTLED");
        }

        /** An OPEN or PENDING claim: it goes overdue, bears the late charge and a hold takes it out. */
        boolean open() {
            return status.equals("OPEN") || status.equals("PENDING");
        }

        /** Whether a statement binds the claim (a pending claim as much as any other that counts). */
        boolean bound() {
            return stated;
        }

        /**
         * Whether the claim counts in a live total: an open claim of a person whose retirement date the
         * sheet's today has reached does not, unless a statement binds it; a deferred claim never does.
         * A hold (the person's or the claim's own) takes nothing out of a total: it only takes the
         * person out of the pools' cuts.
         */
        boolean countsLive(List<PersonHolds.Hold> holds, boolean retired) {
            // a deferred claim counts in no total until the sheet's today reaches its date; an open claim
            // of a person retired by the sheet's today leaves the totals
            return counts() && !deferred && !(open() && !bound() && retired);
        }

        /**
         * Whether the claim counts in claimed (a person's claimed and the claimed-total): as in a live
         * total.
         */
        boolean countsClaimed(boolean retired) {
            return counts() && !deferred && !(open() && !bound() && retired);
        }

        /**
         * The status the claim had at the end of a day, as its status log records it (each line dated
         * with the sheet's today when written): the last line dated on or before it; null when the
         * claim was added after that day.
         */
        String statusAsOf(LocalDate day) {
            String out = null;
            for (String line : log) {
                int at = line.lastIndexOf(" on ");
                if (at < 0 || line.length() < at + 14) {
                    continue;
                }
                if (!LocalDate.parse(line.substring(at + 4, at + 14)).isAfter(day)) {
                    out = line.substring(0, line.indexOf(' '));
                }
            }
            return out;
        }

        /**
         * Whether the claim counts in a period ending on a day: by the status it had at the end of that
         * day (not at all when added after it), with the live rules for deferred and held claims.
         */
        boolean countsAt(LocalDate day, List<PersonHolds.Hold> holds, boolean retired) {
            String then = statusAsOf(day);
            if (then == null) {
                return false;
            }
            Claim asOf = new Claim(id, personId, amount, date, note, then, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, false, proofs, splitFrom).withHeld(held);
            return asOf.countsLive(holds, retired) && !deferred;
        }
    }

    /** A status change: the status it leads to, the statuses it may start from and its audit event. */
    private enum Action {
        OPEN("OPEN", "CLAIM_OPENED", "DRAFT"),
        SETTLE("SETTLED", "CLAIM_SETTLED", "OPEN"),
        APPROVE("SETTLED", "CLAIM_APPROVED", "PENDING"),
        REJECT("OPEN", "CLAIM_REJECTED", "PENDING"),
        /** A steward's review of a claim sent to REVIEW when opened: it becomes OPEN (numbered only when settled). */
        REVIEW("OPEN", "CLAIM_REVIEWED", "REVIEW"),
        VOID("VOID", "CLAIM_VOIDED", "DRAFT", "OPEN", "REVIEW", "PENDING", "SETTLED"),
        DELETE("DELETED", "CLAIM_DELETED", "DRAFT"),
        RESTORE("DRAFT", "CLAIM_RESTORED", "DELETED");

        final String to;
        final String event;
        final List<String> from;

        Action(String to, String event, String... from) {
            this.to = to;
            this.event = event;
            this.from = List.of(from);
        }
    }

    /** A checked claim form; {@code ref} is the trimmed external reference, null when none was given. */
    record Valid(BigDecimal amount, LocalDate date, String note, String corrects, String ref, List<String> tags) {

        Valid(BigDecimal amount, LocalDate date, String note, String corrects, String ref) {
            this(amount, date, note, corrects, ref, List.of());
        }

        Valid(BigDecimal amount, LocalDate date, String note, String corrects) {
            this(amount, date, note, corrects, null);
        }
    }

    /**
     * The tags typed on the claim form (comma separated): each trimmed and lower-cased, blanks and
     * repeats dropped, sorted.
     */
    static List<String> parseTags(String text) {
        if (text == null) {
            return List.of();
        }
        TreeSet<String> out = new TreeSet<>();
        for (String part : text.split(",")) {
            String tag = part.trim().toLowerCase(Locale.ROOT);
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        return List.copyOf(out);
    }

    /** Tags as stored on a claim or person: joined by commas, null when none. */
    static String storedTags(List<String> tags) {
        return tags == null || tags.isEmpty() ? null : String.join(",", tags);
    }

    /** Tags as read from a claim's column. */
    static List<String> readTags(String stored) {
        return stored == null || stored.isEmpty() ? List.of() : List.of(stored.split(","));
    }

    /** The reason a claim was voided with (null: none). */
    private static String voidReasonOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT void_reason FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** A claim's tags, sorted; empty when it has none. */
    private static List<String> tagsOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT tags FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readTags(rs.getString(1)) : List.of();
            }
        }
    }

    /** Record tags as used on the sheet: the sheet keeps a due-total for every tag ever used on it. */
    static void useTags(Connection c, String sheet, List<String> tags) throws SQLException {
        for (String tag : tags) {
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_tag (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, tag);
                ps.executeUpdate();
            }
        }
    }

    /** Every tag ever used on the sheet, sorted. */
    static List<String> sheetTags(Connection c, String sheet) throws SQLException {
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

    /** GET the tags ever used on the sheet. */
    public static void tags(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        Database.inTransaction(c -> ctx.json(sheetTags(c, sheet)));
    }

    /** The key a reference is compared by: case does not matter. */
    private static String refKey(String ref) {
        return ref == null ? null : ref.toLowerCase(Locale.ROOT);
    }

    /** The body of a refusal for a reference already used: tells it from other conflicts. */
    private static final Map<String, String> REF_USED = Map.of("error", "ref");

    /**
     * Whether a reference is already used by another claim on the sheet (case-insensitive): then the
     * request is refused (409, with {@code {"error":"ref"}}) and the caller writes nothing;
     * {@code self} is the claim being edited (null for a new claim).
     */
    static boolean refusedUsedRef(Context ctx, Connection c, String sheet, String ref, Long self) throws SQLException {
        if (ref == null) {
            return false;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND ref_key = ? AND (? IS NULL OR id <> ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, refKey(ref));
            ps.setObject(3, self);
            ps.setObject(4, self);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    ctx.status(409).json(REF_USED);
                    return true;
                }
            }
        }
        return false;
    }

    /** A claim's external reference; null when it has none. */
    private static String refOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT ref FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * A correction (a negative amount) must name, by number, a SETTLED claim of the same person; any
     * other claim may not name one. Refused (400) otherwise.
     */
    static void refuseBadCorrection(Connection c, String sheet, Long personId, Valid v) throws SQLException {
        refuseBadCorrection(c, sheet, personId, v, null);
    }

    /**
     * As {@link #refuseBadCorrection(Connection, String, Long, Valid)}, and a correction may not exceed
     * what remains of its target: the target's amount less the corrections already made against it
     * (VOID or DELETED ones, and the claim being edited ({@code editedId}), left out).
     */
    static void refuseBadCorrection(Connection c, String sheet, Long personId, Valid v, Long editedId)
            throws SQLException {
        boolean negative = v.amount().signum() < 0;
        if (!negative) {
            if (v.corrects() != null) {
                throw new BadRequestResponse("Only a claim with a negative amount corrects another");
            }
            return;
        }
        if (v.corrects() == null || personId == null) {
            throw new BadRequestResponse("A negative amount is a correction: name the settled claim it corrects");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount FROM claim WHERE sheet_id = ? AND person_id = ? AND number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, v.corrects());
            BigDecimal target;
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("A correction names a SETTLED claim of the same person");
                }
                target = rs.getBigDecimal(1);
            }
            BigDecimal corrected;
            try (PreparedStatement sum = c.prepareStatement(
                    "SELECT COALESCE(SUM(amount), 0) FROM claim WHERE sheet_id = ? AND person_id = ? AND corrects = ?"
                            + " AND status NOT IN ('VOID', 'DELETED') AND id <> ?")) {
                sum.setString(1, sheet);
                sum.setLong(2, personId);
                sum.setString(3, v.corrects());
                sum.setLong(4, editedId == null ? -1L : editedId);
                try (ResultSet rs = sum.executeQuery()) {
                    rs.next();
                    corrected = rs.getBigDecimal(1).negate();
                }
            }
            BigDecimal remains = target.subtract(corrected);
            if (v.amount().negate().compareTo(remains) > 0) {
                throw new BadRequestResponse("A correction may not exceed what remains of the claim it corrects ("
                        + money(remains.max(BigDecimal.ZERO)) + ")");
            }
        }
    }

    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        ClaimForm form = ctx.bodyAsClass(ClaimForm.class);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            add(ctx, c, sheet, user, personId, form);
        });
    }

    /** Add a claim for the person from the claim form, by every rule of the form (201 with the claim). */
    static void add(Context ctx, Connection c, String sheet, String user, long personId, ClaimForm form)
            throws SQLException {
        String person = personName(c, sheet, personId);
        Valid v = checked(c, sheet, personId, form);
        if (refusedUsedRef(ctx, c, sheet, v.ref(), null)) {
            return;
        }
        ctx.status(201).json(insert(c, sheet, user, personId, person, v));
    }

    /**
     * The claim form checked by its rules for the person (a closed period, a retirement, a bad
     * correction refuse it, by throwing); the external reference is not checked here.
     */
    static Valid checked(Connection c, String sheet, long personId, ClaimForm form) throws SQLException {
        Valid v = validate(form, SettingsController.claimDefaultDate(c, sheet));
        PeriodController.refuseIfClosed(c, sheet, dueByFor(c, sheet, personId, v.date()));
        PersonController.refuseIfRetired(c, sheet, personId, v.date());
        refuseBadCorrection(c, sheet, personId, v);
        return v;
    }

    public record PasteForm(String text) {
    }

    public record PasteResult(int added) {
    }

    /**
     * A checked line of a paste: the person it is for, the claim it gives, and the DRAFT it updates
     * (null: a claim is added).
     */
    private record PastedClaim(long personId, String person, Valid claim, Long draftId) {
    }

    /** A claim as it stood before a paste, for matching its lines. */
    private record Standing(long id, long personId, LocalDate date, String note, String status) {
    }

    /** The sheet's claims before a paste that a line may match (void and deleted ones never do), newest first. */
    private static List<Standing> standing(Connection c, String sheet) throws SQLException {
        List<Standing> all = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, claim_date, note, status FROM claim WHERE sheet_id = ?"
                        + " AND status NOT IN ('VOID', 'DELETED') ORDER BY list_seq DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String note = rs.getString(4);
                    all.add(new Standing(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate(),
                            note == null ? "" : note.trim(), rs.getString(5)));
                }
            }
        }
        return all;
    }

    /**
     * Paste lines of {@code name,amount,date,note} (the note may hold commas or be absent; a blank
     * date is the entry date while set, else the sheet's today; a note ending in {@code " #<reference>"} gives the
     * claim that external reference, which is then not part of the note): every line is checked first by the claim form's rules
     * (a reference used on the sheet, or by an earlier line of the paste, refuses it), for a person
     * on the sheet by name (trimmed, case-insensitive). A line whose person, date and note match
     * claims of theirs as they stood before the paste (not void or deleted) updates the newest
     * matching DRAFT to its amount instead of adding one; matches with no DRAFT refuse the paste.
     * Then, in paste order, each line's claim is added (or edited) and opened by the signed-in user
     * exactly as the open button would; any refusal refuses the whole paste and writes nothing.
     */
    public static void paste(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PasteForm form = ctx.bodyAsClass(PasteForm.class);
        String text = form == null || form.text() == null ? "" : form.text();
        // one transaction, its audit records held back until it commits: a refusal writes nothing
        Audit.deferred(() -> Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            LocalDate today = SettingsController.claimDefaultDate(c, sheet);
            List<Standing> before = standing(c, sheet);
            List<PastedClaim> checked = new ArrayList<>();
            Set<String> refs = new HashSet<>();
            Set<Long> drafts = new HashSet<>();
            int lineNo = 0;
            for (String line : text.split("\\r?\\n")) {
                lineNo++;
                if (line.isBlank()) {
                    continue;
                }
                String[] fields = line.split(",", 4);
                if (fields.length < 3) {
                    throw new BadRequestResponse("Line " + lineNo + ": type name,amount,date,note");
                }
                Long personId = PersonController.idByName(c, sheet, fields[0].trim());
                if (personId == null) {
                    throw new BadRequestResponse("Line " + lineNo + ": no such person on this sheet");
                }
                String note = fields.length > 3 ? fields[3].trim() : "";
                String ref = null;
                int hash = note.lastIndexOf(" #");
                if (hash >= 0) {
                    ref = note.substring(hash + 2);
                    note = note.substring(0, hash);
                }
                Valid v = validate(new ClaimForm(fields[1], fields[2], note, null, ref), today);
                // the newest DRAFT of the person's claims before the paste with the line's date and note
                Long draftId = null;
                boolean matched = false;
                for (Standing s : before) {
                    if (s.personId() == personId && s.date().equals(v.date()) && s.note().equals(v.note())) {
                        matched = true;
                        if (s.status().equals("DRAFT")) {
                            draftId = s.id();
                            break;
                        }
                    }
                }
                if (matched && draftId == null) {
                    throw new BadRequestResponse("Line " + lineNo + ": it matches claims of which none is a DRAFT");
                }
                // a DRAFT already updated by an earlier line is no longer a DRAFT to open
                if (draftId != null && !drafts.add(draftId)) {
                    throw new BadRequestResponse("Line " + lineNo + ": its DRAFT is updated by an earlier line");
                }
                if (refusedUsedRef(ctx, c, sheet, v.ref(), draftId)) {
                    return;
                }
                // a reference given twice in the paste refuses it as one already used would
                if (v.ref() != null && !refs.add(refKey(v.ref()))) {
                    ctx.status(409).json(REF_USED);
                    return;
                }
                if (draftId == null) {
                    PeriodController.refuseIfClosed(c, sheet, dueByFor(c, sheet, personId, v.date()));
                }
                PersonController.refuseIfRetired(c, sheet, personId, v.date());
                refuseBadCorrection(c, sheet, personId, v);
                checked.add(new PastedClaim(personId, personName(c, sheet, personId), v, draftId));
            }
            if (checked.isEmpty()) {
                throw new BadRequestResponse("Paste at least one line of name,amount,date,note");
            }
            for (PastedClaim p : checked) {
                long id = p.draftId() == null
                        ? insert(c, sheet, user, p.personId(), p.person(), p.claim()).id()
                        : editPastedDraft(c, sheet, user, p.draftId(), p.person(), p.claim());
                change(c, sheet, user, id, Action.OPEN, null);
            }
            ctx.status(201).json(new PasteResult(checked.size()));
        }));
    }

    /**
     * Edit a DRAFT a pasted line matched to the line's amount (and its reference, when it gives one),
     * by the rules of the claim editor; CLAIM_EDITED is written when it changes. Its id.
     */
    private static long editPastedDraft(Connection c, String sheet, String user, long id, String person, Valid v)
            throws SQLException {
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        BigDecimal amount;
        String lockedBy;
        String ref;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount, locked_by, ref FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim on this sheet");
                }
                amount = rs.getBigDecimal(1);
                lockedBy = rs.getString(2);
                ref = rs.getString(3);
            }
        }
        // another user's open editor locks the claim
        if (lockedBy != null && !lockedBy.equals(user)) {
            throw new HttpResponseException(423, "The claim is being edited by " + lockedBy);
        }
        String newRef = v.ref() != null ? v.ref() : ref;
        if (amount.compareTo(v.amount()) == 0 && java.util.Objects.equals(newRef, ref)) {
            return id;
        }
        // a claim with lines has their total as its amount: an edit may not give another
        BigDecimal lined = ClaimLines.total(c, sheet, id);
        if (lined != null && lined.compareTo(v.amount()) != 0) {
            throw new BadRequestResponse("A claim with lines has their total as its amount");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, ref = ?, ref_key = ?, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBigDecimal(1, v.amount());
            ps.setString(2, newRef);
            ps.setString(3, refKey(newRef));
            ps.setString(4, user);
            ps.setLong(5, id);
            ps.setString(6, sheet);
            ps.executeUpdate();
        }
        audit("CLAIM_EDITED", sheet, user, person, one(c, sheet, id));
        Rollup.audit(c, sheet, user, before);
        return id;
    }

    /**
     * Give a plan-made claim the plan's new amount when it is still a DRAFT, as the claim editor would
     * edit it (writing CLAIM_EDITED); a claim in any other status, already at the amount, or that the
     * editor would refuse (locked by another user, in a closed period, its person retired on its date,
     * or with lines of another total) keeps its amount.
     */
    static void editPlanDraft(Connection c, String user, long id, BigDecimal newAmount) throws SQLException {
        String sheet;
        long personId;
        String person;
        String status;
        BigDecimal amount;
        LocalDate date;
        LocalDate dueBy;
        String lockedBy;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.sheet_id, cl.person_id, p.name, cl.status, cl.amount, cl.claim_date, cl.due_by, cl.locked_by"
                        + " FROM claim cl JOIN person p ON p.id = cl.person_id WHERE cl.id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                sheet = rs.getString(1);
                personId = rs.getLong(2);
                person = rs.getString(3);
                status = rs.getString(4);
                amount = rs.getBigDecimal(5);
                date = rs.getDate(6).toLocalDate();
                dueBy = rs.getDate(7).toLocalDate();
                lockedBy = rs.getString(8);
            }
        }
        if (!status.equals("DRAFT") || amount.compareTo(newAmount) == 0) {
            return;
        }
        if (lockedBy != null && !lockedBy.equals(user)) {
            return;
        }
        try {
            PeriodController.refuseIfClosed(c, sheet, dueBy);
            PersonController.refuseIfRetired(c, sheet, personId, date);
        } catch (HttpResponseException refused) {
            return;
        }
        BigDecimal lined = ClaimLines.total(c, sheet, id);
        if (lined != null && lined.compareTo(newAmount) != 0) {
            return;
        }
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBigDecimal(1, newAmount);
            ps.setString(2, user);
            ps.setLong(3, id);
            ps.setString(4, sheet);
            ps.executeUpdate();
        }
        audit("CLAIM_EDITED", sheet, user, person, one(c, sheet, id));
        Rollup.audit(c, sheet, user, before);
    }

    /**
     * The terms a claim of the person created on a day (the sheet's today then) is due by: the person's own terms in
     * force on that day, else the terms of their grade in force on it, else the sheet's terms in force on it.
     */
    private static int termsFor(Connection c, String sheet, long personId, String grade, LocalDate createdOn)
            throws SQLException {
        Integer own = PersonController.termsOf(c, sheet, personId, createdOn);
        return own != null ? own : SettingsController.termsFor(c, sheet, grade, createdOn);
    }

    /**
     * The due-by a new claim of the person dated on a date would be fixed with: the terms-th business
     * day after its date (skipping Saturdays, Sundays and the sheet's holidays).
     * The claim belongs to the period containing this day.
     */
    static LocalDate dueByFor(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return Holidays.businessDaysAfter(c, sheet, date, termsFor(c, sheet, personId, date));
    }

    /**
     * The terms a new claim of the person is fixed with, kept on the claim: those in force on the day it is
     * created (the sheet's today), whatever the claim's date; the grade is the one the person has that day.
     */
    static int termsFor(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        String grade = PersonGrades.on(PersonGrades.of(c, sheet, personId), today);
        return termsFor(c, sheet, personId, grade, today);
    }

    /** Add a validated DRAFT claim for the person, with its audit records. */
    static Claim insert(Connection c, String sheet, String user, long personId, String person, Valid v)
            throws SQLException {
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        int terms = termsFor(c, sheet, personId, v.date());
        LocalDate dueBy = Holidays.businessDaysAfter(c, sheet, v.date(), terms);
        boolean late = PeriodController.softClosed(c, sheet, dueBy);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, late_entry, ref, ref_key, tags, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, v.amount());
            ps.setDate(4, Date.valueOf(v.date()));
            ps.setString(5, v.note());
            ps.setObject(6, v.corrects());
            ps.setDate(7, Date.valueOf(dueBy));
            ps.setBoolean(8, late);
            ps.setString(9, v.ref());
            ps.setString(10, refKey(v.ref()));
            ps.setString(11, storedTags(v.tags()));
            ps.setInt(12, terms);
            ps.executeUpdate();
            useTags(c, sheet, v.tags());
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            Claim stored = claim(id, personId, v, "DRAFT", null, null, null, false, null, dueBy.toString())
                    .withLateEntry(late);
            Claim claim = stored.withSeq(seqOf(c, stored));
            List<String> extra = new ArrayList<>();
            if (v.ref() != null) {
                extra.add("ref=" + v.ref());
            }
            if (!v.tags().isEmpty()) {
                extra.add("tags=" + storedTags(v.tags()));
            }
            audit("CLAIM_ADDED", sheet, user, person, claim, null, extra.toArray(String[]::new));
            if (late) {
                audit("LATE_ENTRY", sheet, user, person, claim);
            }
            Rollup.audit(c, sheet, user, before);
            log(c, sheet, user, claim, due(c, sheet, PersonGrades.of(c, sheet, personId), claim));
            return claim.withLog(logOf(c, sheet, id));
        }
    }

    public static void update(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        ClaimForm form = ctx.bodyAsClass(ClaimForm.class);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Valid v = validate(form, SheetController.today(c, sheet));
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            long personId;
            String person;
            String status;
            String number;
            String settledDue;
            String openedBy;
            boolean stated;
            String statedDue;
            String dueBy;
            String lockedBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, p.name, cl.status, cl.number, cl.settled_due, cl.opened_by,"
                            + " cl.stated, cl.stated_due, cl.claim_date, cl.due_by, cl.locked_by FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    personId = rs.getLong(1);
                    person = rs.getString(2);
                    status = rs.getString(3);
                    number = rs.getString(4);
                    settledDue = money(rs.getBigDecimal(5));
                    openedBy = rs.getString(6);
                    stated = rs.getBoolean(7);
                    statedDue = money(rs.getBigDecimal(8));
                    dueBy = rs.getDate(10).toLocalDate().toString();
                    lockedBy = rs.getString(11);
                }
            }
            // another user's open editor locks the claim
            if (refusedLocked(ctx, lockedBy, user)) {
                return;
            }
            // only a draft may be edited: to change an open claim, void it and add a new one
            if (!status.equals("DRAFT")) {
                throw new ConflictResponse("Only a DRAFT claim can be edited; void it and add a new one");
            }
            // its period is that of its due-by, fixed at creation, which an edit leaves as it is
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(dueBy));
            PersonController.refuseIfRetired(c, sheet, personId, v.date());
            refuseBadCorrection(c, sheet, personId, v, id);
            // a claim with lines has their total as its amount: an edit may not type another
            BigDecimal lined = ClaimLines.total(c, sheet, id);
            if (lined != null && lined.compareTo(v.amount()) != 0) {
                throw new BadRequestResponse("A claim with lines has their total as its amount");
            }
            if (refusedUsedRef(ctx, c, sheet, v.ref(), id)) {
                return;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ref = ?, ref_key = ?, tags = ?, locked_by = NULL, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, v.amount());
                ps.setDate(2, Date.valueOf(v.date()));
                ps.setString(3, v.note());
                ps.setObject(4, v.corrects());
                ps.setString(5, v.ref());
                ps.setString(6, refKey(v.ref()));
                ps.setString(7, storedTags(v.tags()));
                ps.setString(8, user);
                ps.setLong(9, id);
                ps.setString(10, sheet);
                ps.executeUpdate();
            }
            useTags(c, sheet, v.tags());
            Claim claim = claim(id, personId, v, status, number, settledDue, openedBy, stated, statedDue, dueBy);
            audit("CLAIM_EDITED", sheet, user, person, claim);
            Rollup.audit(c, sheet, user, before);
            ctx.json(claim.withLog(logOf(c, sheet, id))
                    .withDeferral(deferredUntil(c, sheet, id), SheetController.today(c, sheet)).withProofs(proofsOf(c, sheet, id)).withProofsPhoto(photosOf(c, sheet, id)).withSplitFrom(splitFromOf(c, sheet, id)).withLateEntry(lateEntryOf(c, sheet, id)).withReminded(remindedOf(c, sheet, id)).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id)).withSeq(storedSeq(c, id)));
        });
    }

    /**
     * Whether another user's open editor locks the claim: then the request is refused (423, with who
     * holds the lock) and the caller writes nothing.
     */
    private static boolean refusedLocked(Context ctx, String lockedBy, String user) {
        if (lockedBy != null && !lockedBy.equals(user)) {
            ctx.status(423).json(Map.of("lockedBy", lockedBy));
            return true;
        }
        return false;
    }

    /**
     * Open a claim's editor: the claim is locked for every other user until the editor is saved or
     * cancelled, or the sheet's today changes. Any other claim of the same person the user had locked
     * is let go (a person's claims share one editor). Refused (409) for a claim that is not a DRAFT,
     * (423) for a claim in a closed period or locked by another user; a refusal takes no lock.
     */
    public static void lock(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            long personId;
            String status;
            LocalDate date;
            String lockedBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, status, due_by, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    personId = rs.getLong(1);
                    status = rs.getString(2);
                    date = rs.getDate(3).toLocalDate();
                    lockedBy = rs.getString(4);
                }
            }
            if (!status.equals("DRAFT")) {
                throw new ConflictResponse("Only a DRAFT claim can be edited; void it and add a new one");
            }
            PeriodController.refuseIfClosed(c, sheet, date);
            if (refusedLocked(ctx, lockedBy, user)) {
                return;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND person_id = ? AND locked_by = ? AND id <> ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setString(3, user);
                ps.setLong(4, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, user);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            ctx.status(204);
        });
    }

    /** Cancel a claim's editor: the user's lock on it, if they hold one, is let go. */
    public static void unlock(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Database.inTransaction(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.setString(3, user);
                ps.executeUpdate();
            }
            ctx.status(204);
        });
    }

    public record ReasonForm(String reason) {
    }

    /** Move a claim to a new status; refused (409) when its current status does not allow it. */
    public static void changeStatus(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Action action;
        try {
            action = Action.valueOf(ctx.pathParam("action").toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new NotFoundResponse("No such claim action");
        }
        String reason = null;
        if (action == Action.REJECT) {
            ReasonForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReasonForm.class);
            reason = form == null || form.reason() == null ? "" : form.reason().trim();
            if (reason.isEmpty()) {
                throw new BadRequestResponse("A rejection needs a reason");
            }
        }
        if (action == Action.VOID) {
            ReasonForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReasonForm.class);
            reason = form == null || form.reason() == null || form.reason().trim().isEmpty() ? null : form.reason().trim();
        }
        LocalDate on = null;
        if (action == Action.SETTLE && !ctx.body().isBlank()) {
            SettleForm form = ctx.bodyAsClass(SettleForm.class);
            if (form.on() != null && !form.on().isBlank()) {
                try {
                    on = LocalDate.parse(form.on().trim());
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
                }
            }
        }
        String why = reason;
        LocalDate settleOn = on;
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            ctx.json(change(c, sheet, user, id, action, why, false, settleOn));
        });
    }

    public record BulkForm(List<Long> claimIds) {
    }

    public record BulkResult(int opened, int refused) {
    }

    /**
     * Open the selected claims together: each that can be opened is opened in list
     * order, people in the order they were added and each person's newest claim first; each that
     * cannot is left as it is, counted as refused.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        int[] counts = bulkChange(ctx, Action.OPEN);
        ctx.json(new BulkResult(counts[0], counts[1]));
    }

    public record BulkSettleResult(int settled, int refused) {
    }

    /**
     * Settle the selected claims together, all or nothing: when any of them cannot be settled by the
     * signed-in user (any refusal a single settle would give; going to PENDING is not one), none is
     * settled, every one counts as refused and nothing is written. Otherwise each is settled in list
     * order by exactly the rules of settling one claim (one that goes to PENDING counts as settled),
     * all taking one batch number, and a BATCH_SETTLED record follows the claims' own records.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        BulkForm form = ctx.bodyAsClass(BulkForm.class);
        List<Long> ids = form == null || form.claimIds() == null ? List.of() : form.claimIds();
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        int selected = (int) ids.stream().distinct().count();
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.asOfOf(ctx) != null) {
                ctx.json(new BulkSettleResult(0, selected));
                return;
            }
        }
        Database.inTransaction(c -> SheetController.ensure(c, sheet, user));
        List<Long> ordered = listOrder(sheet, ids);
        if (ordered.isEmpty() || ordered.size() < selected) {
            // an id not on this sheet is a refusal: the whole batch is refused
            ctx.json(new BulkSettleResult(0, selected));
            return;
        }
        try {
            // one transaction, its audit records held back until it commits: a refusal writes nothing
            Audit.deferred(() -> Database.inTransaction(c -> {
                int batch = nextSettleBatch(c, sheet);
                BigDecimal total = BigDecimal.ZERO.setScale(2);
                for (long id : ordered) {
                    Claim claim = change(c, sheet, user, id, Action.SETTLE, null);
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE claim SET settle_batch = ? WHERE id = ? AND sheet_id = ?")) {
                        ps.setInt(1, batch);
                        ps.setLong(2, id);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                    if (claim.status().equals("SETTLED") && claim.settledDue() != null) {
                        total = total.add(new BigDecimal(claim.settledDue()));
                    }
                }
                Audit.change("BATCH_SETTLED", sheet, user, "batch=" + batch, "count=" + ordered.size(),
                        "total=" + total.setScale(2).toPlainString());
            }));
        } catch (HttpResponseException e) {
            ctx.json(new BulkSettleResult(0, selected));
            return;
        }
        ctx.json(new BulkSettleResult(ordered.size(), 0));
    }

    public record BulkVoidForm(List<Long> claimIds, String reason) {
    }

    public record BulkVoidResult(int voided, int refused) {
    }

    /**
     * Void the selected claims together, in list order, each by exactly the rules of voiding one
     * claim (with the reason chosen, when given) and in its own transaction, with its CLAIM_VOIDED
     * and rollup records; each that cannot be voided is left as it is, counted as refused.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        BulkVoidForm form = ctx.bodyAsClass(BulkVoidForm.class);
        List<Long> ids = form == null || form.claimIds() == null ? List.of() : form.claimIds();
        String reason = form == null || form.reason() == null || form.reason().trim().isEmpty()
                ? null : form.reason().trim();
        int[] counts = bulkApply(ctx, ids, (c, sheet, user, id) -> change(c, sheet, user, id, Action.VOID, reason));
        ctx.json(new BulkVoidResult(counts[0], counts[1]));
    }

    /** The selected claims of this sheet in list order (people by their position, each newest first); other ids are dropped. */
    private static List<Long> listOrder(String sheet, List<Long> ids) throws SQLException {
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT cl.id FROM claim cl JOIN person p ON p.id = cl.person_id WHERE cl.sheet_id = ?"
                                + " ORDER BY p.list_pos, p.id, cl.list_seq DESC")) {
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

    /** Take the sheet's next settle batch number (1, 2, ...), kept as its last batch. */
    private static int nextSettleBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE sheet SET last_settle_batch = COALESCE(last_settle_batch, 0) + 1 WHERE id = ?")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT last_settle_batch FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    public record SettleBatches(Integer last, Map<Long, Integer> claims) {
    }

    /**
     * The sheet's settle batches: the last batch's number (null: none yet) and the batch number of
     * each claim a bulk settle settled, by claim id (a claim settled one at a time is left out).
     */
    public static void settleBatches(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            Integer last = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT last_settle_batch FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = (Integer) rs.getObject(1);
                    }
                }
            }
            Map<Long, Integer> claims = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, settle_batch FROM claim WHERE sheet_id = ? AND settle_batch IS NOT NULL")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        claims.put(rs.getLong(1), rs.getInt(2));
                    }
                }
            }
            ctx.json(new SettleBatches(last, claims));
        }
    }

    /** Apply one action to the selected claims by {@link #bulkApply}. */
    private static int[] bulkChange(Context ctx, Action action) throws SQLException {
        BulkForm form = ctx.bodyAsClass(BulkForm.class);
        List<Long> ids = form == null || form.claimIds() == null ? List.of() : form.claimIds();
        return bulkApply(ctx, ids, (c, sheet, user, id) -> change(c, sheet, user, id, action, null));
    }

    /** One claim's change within a bulk action; refused by an HTTP exception. */
    private interface ClaimStep {
        void apply(Connection c, String sheet, String user, long id) throws SQLException;
    }

    /**
     * Apply one step to the selected claims, in list order, each in its own transaction: the counts
     * of those that went through and those refused (including ids not on this sheet).
     */
    private static int[] bulkApply(Context ctx, List<Long> ids, ClaimStep step) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        // a viewer's bulk action goes through with nothing done: every selected claim is refused
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.asOfOf(ctx) != null) {
                return new int[] {0, (int) ids.stream().distinct().count()};
            }
        }
        Database.inTransaction(c -> SheetController.ensure(c, sheet, user));
        // the selected claims of this sheet in list order; any other id is refused
        List<Long> ordered = listOrder(sheet, ids);
        int done = 0;
        int refused = (int) ids.stream().distinct().count() - ordered.size();
        for (long id : ordered) {
            try {
                // each claim in its own transaction: a refused one writes nothing
                Database.inTransaction(c -> step.apply(c, sheet, user, id));
                done++;
            } catch (HttpResponseException e) {
                refused++;
            }
        }
        return new int[] {done, refused};
    }

    /** The user who last edited the claim (null: never edited). */
    private static String editedBy(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT edited_by FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Move one claim to a new status with its audit records; refused by an HTTP exception. */
    private static Claim change(Connection c, String sheet, String user, long id, Action action,
            String reason) throws SQLException {
        return change(c, sheet, user, id, action, reason, false, null);
    }

    private static Claim change(Connection c, String sheet, String user, long id, Action action,
            String reason, boolean partOf) throws SQLException {
        return change(c, sheet, user, id, action, reason, partOf, null);
    }

    /** The settle form: the date the claim is settled as of (blank: the sheet's today, live). */
    public record SettleForm(String on) {
    }

    /**
     * The due a claim had at the end of a day, as the as-of view works it out (the sheet as it stood
     * then, that day as its today); refused (409) when the claim did not exist then.
     */
    private static BigDecimal dueAsOf(String sheet, long id, LocalDate on) throws SQLException {
        return AsOf.readAsOf(sheet, on, () -> {
            try (Connection v = Database.dataSource().getConnection()) {
                Claim then;
                try {
                    then = one(v, sheet, id);
                } catch (NotFoundResponse e) {
                    throw new ConflictResponse("The claim did not exist on " + on);
                }
                return due(v, sheet, PersonGrades.of(v, sheet, then.personId()), then);
            }
        });
    }

    /** Refuse a settle (or approve) of the claim by its opener or its last editor: the four-eyes rules. */
    private static void refuseFourEyes(Connection c, String sheet, String user, long id, Claim current,
            Action action) throws SQLException {
        // four eyes: the user who opened a claim may not settle it
        if (action == Action.SETTLE && user.equals(current.openedBy())) {
            throw new ForbiddenResponse("The user who opened a claim cannot settle it");
        }
        // four eyes: nor may the user who last edited it settle or approve it
        if ((action == Action.SETTLE || action == Action.APPROVE) && user.equals(editedBy(c, sheet, id))) {
            throw new ForbiddenResponse("The user who last edited a claim cannot settle or approve it");
        }
    }

    /**
     * Refuse a settle (or approve) of a claim whose due is above the proof threshold in force on its
     * date without a proof (of each listed kind while the sheet has proof kinds).
     */
    private static void refuseWithoutProof(Connection c, String sheet, long id, Claim current,
            List<PersonGrades.GradeFrom> grades, Action action) throws SQLException {
        // a claim whose due is above the proof threshold in force on its date (its person's grade's
        // then, when set, else the sheet's) needs a proof to be settled or approved; this comes
        // before the clerk limit, so it never goes to PENDING
        if (action == Action.SETTLE || action == Action.APPROVE) {
            LocalDate claimDate = LocalDate.parse(current.date());
            BigDecimal threshold = SettingsController.proofThresholdFor(c, sheet,
                    PersonGrades.on(grades, claimDate), claimDate);
            BigDecimal due = due(c, sheet, grades, current);
            if (threshold != null && due != null && due.compareTo(threshold) > 0 && proofsOf(c, sheet, id) == 0) {
                throw new HttpResponseException(422, "A claim with a due above the proof threshold needs a proof first");
            }
            // while the sheet has proof kinds, such a claim needs a proof of each listed kind
            if (threshold != null && due != null && due.compareTo(threshold) > 0) {
                int photos = photosOf(c, sheet, id);
                int receipts = proofsOf(c, sheet, id) - photos;
                for (String kind : SettingsController.proofKinds(c, sheet)) {
                    if ((kind.equals("photo") ? photos : receipts) == 0) {
                        throw new HttpResponseException(422,
                                "A claim with a due above the proof threshold needs a " + kind + " proof first");
                    }
                }
            }
        }
    }

    /** Refused (409) while the sheet has a maximum of open claims and the person already has that many OPEN or PENDING. */
    private static void refuseIfAtMaxOpen(Connection c, String sheet, long personId) throws SQLException {
        Integer max = SettingsController.maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ?"
                + " AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) >= max) {
                    throw new ConflictResponse("The person already has " + max + " open claims");
                }
            }
        }
    }

    /**
     * Move one claim to a new status with its audit records; refused by an HTTP exception. A claim
     * split off to be settled at once has its four-eyes and proof rules judged on the original claim
     * (partOf), so they are not judged here.
     */
    private static Claim change(Connection c, String sheet, String user, long id, Action action,
            String reason, boolean partOf, LocalDate on) throws SQLException {
        {
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String person;
            List<PersonGrades.GradeFrom> grades;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, p.id, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(10),
                            rs.getBoolean(11), money(rs.getBigDecimal(12)), rs.getString(13),
                            rs.getDate(14).toLocalDate().toString());
                    person = rs.getString(6);
                    grades = PersonGrades.of(c, sheet, rs.getLong(9));
                }
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            if (!action.from.contains(current.status())) {
                throw new ConflictResponse("A " + current.status() + " claim cannot be moved to " + action.to);
            }
            // a period may cap how many OPEN or PENDING claims each person has in it
            // while a person's flag is in force only a steward may open a claim of theirs
            if (action == Action.OPEN) {
                PersonFlags.refuseIfFlagged(c, sheet, user, current.personId());
                refuseIfAtMaxOpen(c, sheet, current.personId());
            }
            if (action == Action.OPEN || action == Action.REVIEW) {
                PeriodController.refuseIfCapped(c, sheet, current.personId(), LocalDate.parse(current.dueBy()));
            }
            // a deferred claim cannot be settled until the sheet's today reaches its date, unless a
            // statement binds it (its deferral takes effect only once the binding ends)
            if (action == Action.SETTLE && !current.bound() && deferredUntil(c, sheet, id) != null
                    && SheetController.today(c, sheet).isBefore(deferredUntil(c, sheet, id))) {
                throw new ConflictResponse("A deferred claim cannot be settled until its date");
            }
            if (!partOf) {
                refuseFourEyes(c, sheet, user, id, current, action);
            }
            boolean steward = SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD);
            // the permission matrix: which roles may open, settle or void
            String permission = switch (action) {
                case OPEN -> "open";
                case SETTLE -> "settle";
                case VOID -> "void";
                case APPROVE, REJECT, REVIEW, DELETE, RESTORE -> null;
            };
            if (permission != null && !SettingsController.allowed(c, sheet, user, permission)) {
                throw new ForbiddenResponse("Your role may not " + permission + " a claim");
            }
            // only a steward, or the person's approver, approves or rejects a pending claim, and its
            // opener may not approve it
            if ((action == Action.APPROVE || action == Action.REJECT) && !steward
                    && !PersonApprovers.isApprover(c, sheet, user, current.personId())) {
                throw new ForbiddenResponse("Only a steward can approve or reject a pending claim");
            }
            // only a steward reviews a claim held for review
            if (action == Action.REVIEW && !steward) {
                throw new ForbiddenResponse("Only a steward can review a claim");
            }
            if (action == Action.APPROVE && user.equals(current.openedBy())) {
                throw new ForbiddenResponse("The user who opened a claim cannot approve it");
            }
            // a settled claim may be voided only by a steward, within 7 days of its settlement (the
            // status log's SETTLED date) by the sheet's today
            // while the sheet's list of void reasons is not empty, a void needs a reason from it
            if (action == Action.VOID) {
                List<String> reasons = VoidReasons.of(c, sheet);
                if (!reasons.isEmpty() && (reason == null || !reasons.contains(reason))) {
                    throw new BadRequestResponse("A void needs a reason from the sheet's list");
                }
            }
            // a deleted claim can be restored only on the sheet's today it was deleted
            if (action == Action.RESTORE) {
                LocalDate deletedOn = loggedOn(c, sheet, id, "DELETED");
                if (deletedOn == null || !SheetController.today(c, sheet).equals(deletedOn)) {
                    throw new ConflictResponse("A deleted claim can be restored only on the day it was deleted");
                }
            }
            boolean voidSettled = action == Action.VOID && current.status().equals("SETTLED");
            if (voidSettled) {
                if (!steward) {
                    throw new ForbiddenResponse("Only a steward can void a settled claim");
                }
                LocalDate settledOn = settledOn(c, sheet, id);
                if (settledOn == null || SheetController.today(c, sheet).isAfter(settledOn.plusDays(7))) {
                    throw new ConflictResponse("A settled claim can be voided only within 7 days of its settlement");
                }
            }
            if (!partOf) {
                refuseWithoutProof(c, sheet, id, current, grades, action);
            }
            // a settle as of a date freezes the due the claim had at the end of that day; a date after
            // the sheet's today, or one before the claim existed, is refused
            BigDecimal dueThen = null;
            if (action == Action.SETTLE && on != null) {
                if (on.isAfter(SheetController.today(c, sheet))) {
                    throw new BadRequestResponse("A claim cannot be settled as of a date after today");
                }
                dueThen = dueAsOf(sheet, id, on);
            }
            // a claim whose due is above the note threshold in force on its date cannot be opened with
            // an empty note
            if (action == Action.OPEN && (current.note() == null || current.note().trim().isEmpty())) {
                BigDecimal threshold = SettingsController.noteThreshold(c, sheet, LocalDate.parse(current.date()));
                BigDecimal due = threshold == null ? null : due(c, sheet, grades, current);
                if (threshold != null && due != null && due.compareTo(threshold) > 0) {
                    throw new HttpResponseException(422, "A claim with a due above the note threshold needs a note to be opened");
                }
            }
            // a clerk settling a claim whose due is above the clerk limit in force on the claim's date
            // (its person's grade's when set, else the sheet's; n/a is within any) sends it to PENDING,
            // for a steward to approve
            String to = action.to;
            String event = action.event;
            if (action == Action.SETTLE && !steward) {
                BigDecimal limit = SettingsController.clerkLimitFor(c, sheet,
                        PersonGrades.on(grades, SheetController.today(c, sheet)), LocalDate.parse(current.date()));
                BigDecimal due = due(c, sheet, grades, current);
                if (limit != null && due != null && due.compareTo(limit) > 0) {
                    to = "PENDING";
                    event = "CLAIM_PENDING";
                }
            }
            // a claim whose due is above the review threshold in force on its date goes to REVIEW when
            // opened, unnumbered, for a steward to review
            if (action == Action.OPEN) {
                BigDecimal threshold = SettingsController.reviewThreshold(c, sheet, LocalDate.parse(current.date()));
                BigDecimal due = threshold == null ? null : due(c, sheet, grades, current);
                if (threshold != null && due != null && due.compareTo(threshold) > 0) {
                    to = "REVIEW";
                    event = "CLAIM_REVIEW";
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET status = ?" + (action == Action.SETTLE ? ", settle_batch = NULL" : "")
                            + " WHERE id = ? AND sheet_id = ? AND status = ?")) {
                // a settle is one at a time (no batch) unless a bulk settle then marks it with its batch
                ps.setString(1, to);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setString(4, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's status was changed meanwhile");
                }
            }
            String number = switch (action) {
                // a claim is numbered when it is settled (or approved), in the sequence its due-by places it
                // in then; one numbered before (when opened, as claims once were) keeps its number
                case SETTLE, APPROVE -> to.equals("SETTLED") && current.number() == null
                        ? nextNumber(c, sheet, LocalDate.parse(current.dueBy())) : current.number();
                case OPEN, REVIEW, VOID, REJECT, DELETE, RESTORE -> current.number();
            };
            // settling fixes the due at the figure it has now (its statement's bound figure, else at the
            // grade's rate in force on the claim's date) with its late charge frozen in; it is null when no
            // rate applies. Approving fixes the pending claim's figure (its statement's bound figure, as for any
            // other claim)
            // a voided settled claim keeps its frozen figure, which leaves every total with it
            BigDecimal settledDue = to.equals("SETTLED") ? (on != null ? dueThen : due(c, sheet, grades, current))
                    : voidSettled && current.settledDue() != null ? new BigDecimal(current.settledDue()) : null;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET number = ?, settled_due = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setObject(1, number);
                ps.setBigDecimal(2, settledDue);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            if (action == Action.VOID) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET void_reason = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, reason);
                    ps.setLong(2, id);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            String openedBy = action == Action.OPEN ? user : current.openedBy();
            if (action == Action.OPEN) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET opened_by = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, user);
                    ps.setLong(2, id);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            Claim claim = new Claim(id, current.personId(), current.amount(), current.date(), current.note(),
                    to, number, money(settledDue), openedBy, current.stated(), current.statedDue(),
                    current.corrects(), current.dueBy());
            // a voided claim keeps its number, and its record carries it
            if (voidSettled) {
                String reversed = "reversed=" + (current.settledDue() == null ? "n/a" : current.settledDue());
                if (reason == null) {
                    audit(event, sheet, user, person, claim, null, reversed);
                } else {
                    audit(event, sheet, user, person, claim, null, reversed, "reason=" + reason);
                }
            } else if (action == Action.REVIEW) {
                // the review names the claim as it was; its opening follows (both unnumbered until settled)
                audit(event, sheet, user, person, new Claim(id, current.personId(), current.amount(), current.date(),
                        current.note(), to, null, null, openedBy, current.stated(), current.statedDue(),
                        current.corrects(), current.dueBy()));
                audit(Action.OPEN.event, sheet, user, person, claim);
            } else if (on != null && to.equals("SETTLED")) {
                audit(event, sheet, user, person, claim, reason, "on=" + on);
            } else {
                audit(event, sheet, user, person, claim, reason);
            }
            if (to.equals("SETTLED")) {
                PersonWatches.notify(c, sheet, user, current.personId(), person, number);
            }
            Rollup.audit(c, sheet, user, before);
            log(c, sheet, user, claim, due(c, sheet, grades, claim));
            return claim.withLog(logOf(c, sheet, id))
                    .withDeferral(deferredUntil(c, sheet, id), SheetController.today(c, sheet)).withProofs(proofsOf(c, sheet, id)).withProofsPhoto(photosOf(c, sheet, id)).withSplitFrom(splitFromOf(c, sheet, id)).withLateEntry(lateEntryOf(c, sheet, id)).withReminded(remindedOf(c, sheet, id)).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id));
        }
    }

    /**
     * Re-settle a SETTLED claim: freeze it again at the figure it would have today as an open claim
     * bound by no statement (today's rates, grades, floor and late charge). Only a steward may;
     * refused (403) for anyone else, (409) for a claim that is not SETTLED, (423) for a claim in a
     * closed period.
     */
    public static void resettle(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can re-settle a claim");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String person;
            List<PersonGrades.GradeFrom> grades;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                    grades = PersonGrades.of(c, sheet, current.personId());
                }
            }
            if (!current.status().equals("SETTLED")) {
                throw new ConflictResponse("Only a SETTLED claim can be re-settled");
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            // the figure it would have today as an open claim bound by no statement
            Claim asOpen = new Claim(id, current.personId(), current.amount(), current.date(), current.note(),
                    "OPEN", current.number(), null, current.openedBy(), false, null, current.corrects(),
                    current.dueBy());
            BigDecimal settledDue = due(c, sheet, grades, asOpen);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET settled_due = ? WHERE id = ? AND sheet_id = ? AND status = 'SETTLED'")) {
                ps.setBigDecimal(1, settledDue);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's status was changed meanwhile");
                }
            }
            Claim claim = new Claim(id, current.personId(), current.amount(), current.date(), current.note(),
                    current.status(), current.number(), money(settledDue), current.openedBy(), current.stated(),
                    current.statedDue(), current.corrects(), current.dueBy());
            List<String> fields = new ArrayList<>(List.of(
                    "person=" + person, "amount=" + claim.amount(), "date=" + claim.date()));
            if (claim.number() != null) {
                fields.add("number=" + claim.number());
            }
            fields.add("old=" + (current.settledDue() == null ? "n/a" : current.settledDue()));
            fields.add("new=" + (claim.settledDue() == null ? "n/a" : claim.settledDue()));
            Audit.change("CLAIM_RESETTLED", sheet, user, fields.toArray(String[]::new));
            PersonWatches.notify(c, sheet, user, current.personId(), person, claim.number());
            Rollup.audit(c, sheet, user, before);
            log(c, sheet, user, claim, settledDue);
            ctx.json(claim.withLog(logOf(c, sheet, id))
                    .withDeferral(deferredUntil(c, sheet, id), SheetController.today(c, sheet)).withProofs(proofsOf(c, sheet, id)).withProofsPhoto(photosOf(c, sheet, id)).withSplitFrom(splitFromOf(c, sheet, id)).withLateEntry(lateEntryOf(c, sheet, id)).withReminded(remindedOf(c, sheet, id)).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id)).withSeq(storedSeq(c, id)));
        });
    }

    public record ReassignForm(Long personId) {
    }

    /**
     * Move a DRAFT, OPEN or PENDING claim to another person on the sheet; only a steward may. It keeps
     * its date but takes the next number of the sequence it is numbered in (a draft has none), loses
     * any figure a statement bound it to (live again until its new person's next statement),
     * and is listed as its new person's newest claim. Refused (409) for a settled or voided claim,
     * (403) for a user who is not a steward.
     */
    public static void reassign(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        ReassignForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReassignForm.class);
        if (form == null || form.personId() == null) {
            throw new BadRequestResponse("Name the person to move the claim to");
        }
        long toId = form.personId();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            ctx.json(move(c, sheet, user, id, toId, false));
        });
    }

    /**
     * Move one claim to a person with its audit records, by the rules of {@link #reassign}; refused by
     * an HTTP exception. {@code samePerson}: a claim already the person's is moved (re-listed as their
     * newest) rather than refused.
     */
    private static Claim move(Connection c, String sheet, String user, long id, long toId, boolean samePerson)
            throws SQLException {
        {
            if (!SettingsController.allowed(c, sheet, user, "reassign")) {
                throw new ForbiddenResponse("Your role may not move a claim to another person");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String from;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            false, null, rs.getString(10), rs.getDate(11).toLocalDate().toString());
                    from = rs.getString(6);
                }
            }
            String to = personName(c, sheet, toId);
            if (!List.of("DRAFT", "OPEN", "PENDING").contains(current.status())) {
                throw new ConflictResponse("A " + current.status() + " claim cannot be moved to another person");
            }
            if (toId == current.personId() && !samePerson) {
                throw new BadRequestResponse("The claim is already this person's");
            }
            // a correction moves like any other draft or open claim, keeping the number it corrects
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            PersonController.refuseIfRetired(c, sheet, toId, LocalDate.parse(current.date()));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET person_id = ?, stated = FALSE, stated_due = NULL,"
                            + " list_seq = NEXT VALUE FOR claim_list_seq"
                            + " WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setLong(1, toId);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setString(4, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's status was changed meanwhile");
                }
            }
            History.bind(c, sheet, id, false, null);
            // a numbered claim takes the next number of the sequence it is numbered in; its old one is spent
            String number = current.number();
            if (number != null) {
                number = nextNumber(c, sheet, LocalDate.parse(current.dueBy()));
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET number = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, number);
                    ps.setLong(2, id);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            Claim claim = new Claim(id, toId, current.amount(), current.date(), current.note(), current.status(),
                    number, current.settledDue(), current.openedBy(), false, null, current.corrects(),
                    current.dueBy());
            List<String> fields = new ArrayList<>(List.of(
                    "person=" + to, "amount=" + claim.amount(), "date=" + claim.date()));
            if (claim.number() != null) {
                fields.add("number=" + claim.number());
            }
            fields.add("from=" + from);
            fields.add("to=" + to);
            Audit.change("CLAIM_REASSIGNED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            return claim.withLog(logOf(c, sheet, id))
                    .withDeferral(deferredUntil(c, sheet, id), SheetController.today(c, sheet)).withProofs(proofsOf(c, sheet, id)).withProofsPhoto(photosOf(c, sheet, id)).withSplitFrom(splitFromOf(c, sheet, id)).withLateEntry(lateEntryOf(c, sheet, id)).withReminded(remindedOf(c, sheet, id)).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id));
        }
    }

    public record BulkReassignForm(List<Long> claimIds, Long personId) {
    }

    public record BulkReassignResult(int reassigned, int refused) {
    }

    /**
     * Move the selected claims to one person together, in list order, each by exactly the rules of
     * moving one claim; each that cannot be moved is left as it is, counted as refused.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        BulkReassignForm form = ctx.bodyAsClass(BulkReassignForm.class);
        List<Long> ids = form == null || form.claimIds() == null ? List.of() : form.claimIds();
        Long toId = form == null ? null : form.personId();
        int[] counts = bulkApply(ctx, ids, (c, sheet, user, id) -> {
            if (toId == null) {
                throw new BadRequestResponse("Name the person to move the claims to");
            }
            move(c, sheet, user, id, toId, true);
        });
        ctx.json(new BulkReassignResult(counts[0], counts[1]));
    }

    public record DeferForm(String until) {
    }

    /**
     * Defer an OPEN claim until a date after the sheet's today. Refused (400) for a missing date or one
     * not after today, (409) for a claim that is not OPEN, (423) for a claim in a closed period.
     */
    public static void defer(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        DeferForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(DeferForm.class);
        String text = form == null || form.until() == null ? "" : form.until().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("A date to defer the claim until is required");
        }
        LocalDate until;
        try {
            until = LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            LocalDate today = SheetController.today(c, sheet);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                }
            }
            if (!current.status().equals("OPEN")) {
                throw new ConflictResponse("Only an OPEN claim can be deferred");
            }
            if (!until.isAfter(today)) {
                throw new BadRequestResponse("A claim is deferred to a date after today");
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET deferred_until = ?, deferred_on = ? WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                ps.setDate(1, Date.valueOf(until));
                ps.setDate(2, Date.valueOf(today));
                ps.setLong(3, id);
                ps.setString(4, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's status was changed meanwhile");
                }
            }
            List<String> fields = new ArrayList<>(List.of(
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()));
            if (current.number() != null) {
                fields.add("number=" + current.number());
            }
            fields.add("until=" + until);
            Audit.change("CLAIM_DEFERRED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            ctx.json(current.withLog(logOf(c, sheet, id)).withDeferral(until, today).withProofs(proofsOf(c, sheet, id)).withProofsPhoto(photosOf(c, sheet, id)).withSplitFrom(splitFromOf(c, sheet, id)).withLateEntry(lateEntryOf(c, sheet, id)).withReminded(remindedOf(c, sheet, id)).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id)).withSeq(storedSeq(c, id)));
        });
    }

    /**
     * Remind an OPEN or PENDING claim: written as REMIND, and the claim's reminded date becomes the
     * sheet's today. Refused (409) for a claim in any other status, or one already reminded on the
     * sheet's today. When the sheet has an escalation gap and the claim's previous reminder was at
     * least that many days before the sheet's today, the claim escalates: ESCALATE is written after
     * the REMIND line, once per claim ever.
     */
    public static void remind(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            LocalDate today = SheetController.today(c, sheet);
            Claim current;
            String person;
            LocalDate reminded;
            boolean escalated;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by, cl.reminded_on, cl.escalated"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                    reminded = rs.getDate(14) == null ? null : rs.getDate(14).toLocalDate();
                    escalated = rs.getBoolean(15);
                }
            }
            if (!current.open()) {
                throw new ConflictResponse("Only an OPEN or PENDING claim can be reminded");
            }
            if (today.equals(reminded)) {
                throw new ConflictResponse("The claim was already reminded today");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET reminded_on = ? WHERE id = ? AND sheet_id = ? AND status IN ('OPEN', 'PENDING')"
                            + " AND (reminded_on IS NULL OR reminded_on <> ?)")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setDate(4, Date.valueOf(today));
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed meanwhile");
                }
            }
            audit("REMIND", sheet, user, person, current);
            Integer gap = SettingsController.escalateAfter(c, sheet);
            if (gap != null && !escalated && reminded != null && !reminded.plusDays(gap).isAfter(today)) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET escalated = TRUE WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                audit("ESCALATE", sheet, user, person, current);
            }
            ctx.json(current.withLog(logOf(c, sheet, id)).withDeferral(deferredUntil(c, sheet, id), today)
                    .withProofs(proofsOf(c, sheet, id)).withProofsPhoto(photosOf(c, sheet, id)).withSplitFrom(splitFromOf(c, sheet, id))
                    .withLateEntry(lateEntryOf(c, sheet, id)).withReminded(today).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id)).withSeq(storedSeq(c, id)));
        });
    }

    /**
     * Waive an OPEN or PENDING claim's late charge; only a steward may (403). From then on the claim
     * bears no late charge, whatever its overdue state. Refused (409) for a claim in any other status
     * or one already waived. Written as CLAIM_WAIVED naming the claim.
     */
    public static void waive(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can waive a claim's late charge");
            }
            LocalDate today = SheetController.today(c, sheet);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String person;
            boolean waived;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by, cl.waived_on"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                    waived = rs.getDate(14) != null;
                }
            }
            if (!current.open()) {
                throw new ConflictResponse("Only an OPEN or PENDING claim's late charge can be waived");
            }
            if (waived) {
                throw new ConflictResponse("The claim's late charge was already waived");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET waived_on = ? WHERE id = ? AND sheet_id = ? AND status IN ('OPEN', 'PENDING')"
                            + " AND waived_on IS NULL")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed meanwhile");
                }
            }
            audit("CLAIM_WAIVED", sheet, user, person, current);
            Rollup.audit(c, sheet, user, before);
            ctx.json(one(c, sheet, id));
        });
    }

    public record AssignReviewForm(String user) {
    }

    /**
     * Assign a REVIEW claim's review to a user; only a steward may (403). Refused (400) for a blank
     * user, (409) for a claim in any other status. Written as REVIEW_ASSIGNED naming the claim and
     * ending {@code user=<user>}.
     */
    public static void assignReview(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        AssignReviewForm form = ctx.bodyAsClass(AssignReviewForm.class);
        String assignee = form == null || form.user() == null ? "" : form.user().trim();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can assign a claim's review");
            }
            if (assignee.isEmpty()) {
                throw new BadRequestResponse("A user name is required");
            }
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                }
            }
            if (!current.status().equals("REVIEW")) {
                throw new ConflictResponse("Only a REVIEW claim's review can be assigned");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET review_assigned = ? WHERE id = ? AND sheet_id = ? AND status = 'REVIEW'")) {
                ps.setString(1, assignee);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed meanwhile");
                }
            }
            audit("REVIEW_ASSIGNED", sheet, user, person, current, null, "user=" + assignee);
            ctx.json(one(c, sheet, id));
        });
    }

    /**
     * Hold an OPEN or PENDING claim, or release it when held (a toggle). A held claim still counts in
     * every total. Refused (409) for a claim in any other status. Written as CLAIM_HELD or
     * CLAIM_RELEASED naming the claim.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String person;
            boolean held;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by, cl.held"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                    held = rs.getBoolean(14);
                }
            }
            if (!current.open()) {
                throw new ConflictResponse("Only an OPEN or PENDING claim can be held or released");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET held = ? WHERE id = ? AND sheet_id = ? AND status IN ('OPEN', 'PENDING')"
                            + " AND held = ?")) {
                ps.setBoolean(1, !held);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setBoolean(4, held);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed meanwhile");
                }
            }
            audit(held ? "CLAIM_RELEASED" : "CLAIM_HELD", sheet, user, person, current);
            Rollup.audit(c, sheet, user, before);
            ctx.json(one(c, sheet, id));
        });
    }

    public record RedateForm(String date) {
    }

    /**
     * Re-date an OPEN or PENDING claim; only a steward may. Its due-by stays as it was fixed and a
     * figure a statement bound it to stays bound; its period, being that of its due-by, and so its
     * number stay as they were. Refused (400) for a
     * missing or bad date, (403) for a user who is not a steward, (409) for a claim that is not OPEN or
     * PENDING, (423) when its due-by is in a closed period, (422) for a date after the
     * person's retirement.
     */
    public static void redate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        RedateForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(RedateForm.class);
        LocalDate date = redateDate(form == null ? null : form.date());
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            ctx.json(redateOne(c, sheet, user, id, date));
        });
    }

    /** The new date of a re-date; refused (400) when missing or not a date. */
    private static LocalDate redateDate(String given) {
        String text = given == null ? "" : given.trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("A new date for the claim is required");
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
    }

    /** Re-date one claim with its audit records, by the rules of {@link #redate}; refused by an HTTP exception. */
    private static Claim redateOne(Connection c, String sheet, String user, long id, LocalDate date)
            throws SQLException {
        {
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can re-date a claim");
            }
            LocalDate today = SheetController.today(c, sheet);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                }
            }
            if (!current.open()) {
                throw new ConflictResponse("Only an OPEN or PENDING claim can be re-dated");
            }
            LocalDate old = LocalDate.parse(current.date());
            // its period is that of its due-by, which a re-date leaves as it is: so is its number
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            PersonController.refuseIfRetired(c, sheet, current.personId(), date);
            String number = current.number();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET claim_date = ?, number = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, number);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.setString(5, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's status was changed meanwhile");
                }
            }
            Claim claim = new Claim(id, current.personId(), current.amount(), date.toString(), current.note(),
                    current.status(), number, current.settledDue(), current.openedBy(), current.stated(),
                    current.statedDue(), current.corrects(), current.dueBy());
            audit("CLAIM_REDATED", sheet, user, person, claim, null, "old=" + old, "new=" + date);
            Rollup.audit(c, sheet, user, before);
            return claim.withLog(logOf(c, sheet, id))
                    .withDeferral(deferredUntil(c, sheet, id), today).withProofs(proofsOf(c, sheet, id)).withProofsPhoto(photosOf(c, sheet, id))
                    .withSplitFrom(splitFromOf(c, sheet, id)).withLateEntry(lateEntryOf(c, sheet, id)).withReminded(remindedOf(c, sheet, id)).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id));
        }
    }

    public record DueByForm(String date) {
    }

    /**
     * Set the due-by of a DRAFT, OPEN or PENDING claim directly; only a steward may. A due-by set this
     * way stays as set (a holiday added later does not move it); overdue, the late charge, grace and the
     * claim's period follow it. Refused (400) for a missing or bad date, (403) for a user who is not a
     * steward, (409) for a claim in any other status, (423) when its due-by now or the new one is in a
     * closed period. Written as CLAIM_DUE_BY_SET naming the claim, ending old=&lt;due-by&gt; new=&lt;due-by&gt;.
     */
    public static void setDueBy(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        DueByForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(DueByForm.class);
        String text = form == null || form.date() == null ? "" : form.date().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("A new due-by for the claim is required");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can set a claim's due-by");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                }
            }
            if (!List.of("DRAFT", "OPEN", "PENDING").contains(current.status())) {
                throw new ConflictResponse("Only a DRAFT, OPEN or PENDING claim can have its due-by set");
            }
            LocalDate old = LocalDate.parse(current.dueBy());
            PeriodController.refuseIfClosed(c, sheet, old);
            PeriodController.refuseIfClosed(c, sheet, date);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setString(4, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's status was changed meanwhile");
                }
            }
            audit("CLAIM_DUE_BY_SET", sheet, user, person, current, null, "old=" + old, "new=" + date);
            Rollup.audit(c, sheet, user, before);
            ctx.json(one(c, sheet, id));
        });
    }

    public record BulkRedateForm(List<Long> claimIds, String date) {
    }

    public record BulkRedateResult(int redated, int refused) {
    }

    /**
     * Re-date the selected claims together, in list order, each by exactly the rules of re-dating
     * one claim; each that cannot be re-dated is left as it is, counted as refused.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        BulkRedateForm form = ctx.bodyAsClass(BulkRedateForm.class);
        List<Long> ids = form == null || form.claimIds() == null ? List.of() : form.claimIds();
        String given = form == null ? null : form.date();
        int[] counts = bulkApply(ctx, ids, (c, sheet, user, id) -> redateOne(c, sheet, user, id, redateDate(given)));
        ctx.json(new BulkRedateResult(counts[0], counts[1]));
    }

    public record SplitForm(String amount) {
    }

    /** A split: the original claim with the rest of its amount, and the new claim split off it. */
    public record SplitResult(Claim original, Claim created) {
    }

    /**
     * Split an amount off an OPEN claim: the claim keeps the rest of its amount and loses any figure a
     * statement bound it to; a new OPEN claim with the split-off amount, the same date and note, the
     * next number, opened by the user and with a due-by fixed now from the terms in force on the date
     * names the original's number as split-from. Refused (400) for an amount not more than 0.00 and
     * less than the claim's, (409) for a claim that is not OPEN or is deferred, (423) for a claim in a
     * closed period, (403) for a user whose role may not open a claim.
     */
    public static void split(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        SplitForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitForm.class);
        String text = form == null || form.amount() == null ? "" : form.amount().trim();
        if (!AMOUNT.matcher(text).matches()) {
            throw new BadRequestResponse("An amount to split off is a number with up to two decimals");
        }
        BigDecimal part = new BigDecimal(text).setScale(2);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            ctx.json(splitOff(c, sheet, user, id, part));
        });
    }

    /**
     * Split the part off an OPEN claim (see {@link #split}) with its audit records; refused by an HTTP
     * exception.
     */
    private static SplitResult splitOff(Connection c, String sheet, String user, long id, BigDecimal part)
            throws SQLException {
        {
            LocalDate today = SheetController.today(c, sheet);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                }
            }
            if (!current.status().equals("OPEN")) {
                throw new ConflictResponse("Only an OPEN claim can be split");
            }
            LocalDate until = deferredUntil(c, sheet, id);
            if (until != null && today.isBefore(until)) {
                throw new ConflictResponse("A deferred claim cannot be split");
            }
            LocalDate date = LocalDate.parse(current.date());
            // a split is judged by the original claim alone
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            // the new claim is the user's to open
            if (!SettingsController.allowed(c, sheet, user, "open")) {
                throw new ForbiddenResponse("Your role may not open a claim, so it may not split one");
            }
            BigDecimal amount = new BigDecimal(current.amount());
            if (part.signum() <= 0 || part.compareTo(amount) >= 0) {
                throw new BadRequestResponse("Split off more than 0.00 and less than the claim's amount");
            }
            BigDecimal rest = amount.subtract(part).setScale(2);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL"
                            + " WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                ps.setBigDecimal(1, rest);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's status was changed meanwhile");
                }
            }
            History.bind(c, sheet, id, false, null);
            Claim original = new Claim(id, current.personId(), rest.toPlainString(), current.date(), current.note(),
                    current.status(), current.number(), current.settledDue(), current.openedBy(), false, null,
                    current.corrects(), current.dueBy());
            int terms = termsFor(c, sheet, current.personId(), date);
            LocalDate dueBy = Holidays.businessDaysAfter(c, sheet, date, terms);
            // the part is numbered when it is settled, not now
            String number = null;
            boolean late = lateEntryOf(c, sheet, id);
            List<String> originalTags = tagsOf(c, sheet, id);
            long newId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, number, opened_by,"
                            + " due_by, split_from, late_entry, tags, terms) VALUES (?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, current.personId());
                ps.setBigDecimal(3, part);
                ps.setDate(4, Date.valueOf(date));
                ps.setString(5, current.note());
                ps.setString(6, number);
                ps.setString(7, user);
                ps.setDate(8, Date.valueOf(dueBy));
                ps.setString(9, current.number());
                // judged by the original claim alone: the part is a late entry when the original is
                ps.setBoolean(10, late);
                // the part carries the original's tags
                ps.setString(11, storedTags(originalTags));
                ps.setInt(12, terms);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    newId = keys.getLong(1);
                }
            }
            Claim created = new Claim(newId, current.personId(), part.toPlainString(), current.date(),
                    current.note(), "OPEN", number, null, user, false, null, null, dueBy.toString());
            List<String> fields = new ArrayList<>(List.of(
                    "person=" + person, "amount=" + original.amount(), "date=" + original.date()));
            if (original.number() != null) {
                fields.add("number=" + original.number());
            }
            fields.add("into=" + (number == null ? "" : number));
            Audit.change("CLAIM_SPLIT", sheet, user, fields.toArray(String[]::new));
            audit(Action.OPEN.event, sheet, user, person, created);
            Rollup.audit(c, sheet, user, before);
            log(c, sheet, user, created, due(c, sheet, PersonGrades.of(c, sheet, current.personId()), created));
            return new SplitResult(
                    original.withLog(logOf(c, sheet, id)).withDeferral(until, today).withProofs(proofsOf(c, sheet, id)).withProofsPhoto(photosOf(c, sheet, id))
                            .withSplitFrom(splitFromOf(c, sheet, id)).withLateEntry(lateEntryOf(c, sheet, id)).withReminded(remindedOf(c, sheet, id)).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id)),
                    created.withLog(logOf(c, sheet, newId)).withDeferral(null, today).withSplitFrom(current.number()).withLateEntry(late).withTags(originalTags));
        }
    }

    /**
     * Settle part of an OPEN claim: the amount is split off exactly as {@link #split} does, and the new
     * claim is settled at once by the user exactly as a settle does (going to PENDING when the clerk
     * limit says so). The four-eyes rules and the proof rule are judged on the original claim; the new
     * claim's opener is the user, who may still settle it. Any refusal of the split or the settle
     * refuses the whole action and writes nothing.
     */
    public static void settlePart(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        SplitForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitForm.class);
        String text = form == null || form.amount() == null ? "" : form.amount().trim();
        if (!AMOUNT.matcher(text).matches()) {
            throw new BadRequestResponse("An amount to settle is a number with up to two decimals");
        }
        BigDecimal part = new BigDecimal(text).setScale(2);
        Audit.deferred(() -> Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Claim original = one(c, sheet, id);
            if (!original.status().equals("OPEN")) {
                throw new ConflictResponse("Only an OPEN claim can be part-settled");
            }
            refuseFourEyes(c, sheet, user, id, original, Action.SETTLE);
            refuseWithoutProof(c, sheet, id, original, PersonGrades.of(c, sheet, original.personId()), Action.SETTLE);
            SplitResult split = splitOff(c, sheet, user, id, part);
            Claim settled = change(c, sheet, user, split.created().id(), Action.SETTLE, null, true);
            ctx.json(new SplitResult(split.original(), settled));
        }));
    }

    /**
     * Raise a claim's proofs count by one. Refused (409) for a SETTLED or VOID claim, (423) for a claim
     * whose date is in a closed period.
     */
    public static void addProof(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        ProofForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(ProofForm.class);
        String kindText = form == null || form.kind() == null ? "" : form.kind().trim();
        if (!kindText.isEmpty() && !PROOF_KINDS.contains(kindText)) {
            throw new BadRequestResponse("A proof's kind is receipt or photo");
        }
        // receipt when none is chosen
        String kind = kindText.isEmpty() ? "receipt" : kindText;
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, cl.amount, cl.claim_date, cl.note, cl.status, p.name, cl.number,"
                            + " cl.settled_due, cl.opened_by, cl.stated, cl.stated_due, cl.corrects, cl.due_by"
                            + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    current = new Claim(id, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString());
                    person = rs.getString(6);
                }
            }
            if (current.status().equals("SETTLED") || current.status().equals("VOID")
                    || current.status().equals("DELETED")) {
                throw new ConflictResponse("A " + current.status() + " claim takes no more proofs");
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(current.dueBy()));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET proofs = proofs + 1, proofs_photo = proofs_photo + ? WHERE id = ? AND sheet_id = ?"
                            + " AND status = ?")) {
                ps.setInt(1, kind.equals("photo") ? 1 : 0);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setString(4, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim's status was changed meanwhile");
                }
            }
            int proofs = proofsOf(c, sheet, id);
            List<String> fields = new ArrayList<>(List.of(
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()));
            if (current.number() != null) {
                fields.add("number=" + current.number());
            }
            fields.add("proofs=" + proofs);
            if (!kindText.isEmpty()) {
                fields.add("kind=" + kind);
            }
            Audit.change("CLAIM_PROOF_ADDED", sheet, user, fields.toArray(String[]::new));
            ctx.json(current.withLog(logOf(c, sheet, id))
                    .withDeferral(deferredUntil(c, sheet, id), SheetController.today(c, sheet)).withProofs(proofs).withProofsPhoto(photosOf(c, sheet, id)).withSplitFrom(splitFromOf(c, sheet, id)).withLateEntry(lateEntryOf(c, sheet, id)).withReminded(remindedOf(c, sheet, id)).withRef(refOf(c, sheet, id)).withTags(tagsOf(c, sheet, id)).withVoidReason(voidReasonOf(c, sheet, id)).withReviewDay(loggedOn(c, sheet, id, "REVIEW")).withWaived(waivedOf(c, sheet, id)).withHeld(heldOf(c, sheet, id)).withReviewAssigned(reviewAssignedOf(c, sheet, id)).withSeq(storedSeq(c, id)));
        });
    }

    /** Whether a claim is held. */
    static boolean heldOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT held FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** The user a steward assigned the claim's review to, or null when none. */
    static String reviewAssignedOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT review_assigned FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Whether a steward waived a claim's late charge. */
    static boolean waivedOf(Connection c, String sheet, long id) throws SQLException {
        return waivedOn(c, sheet, id) != null;
    }

    /** The sheet's today on which a claim's late charge was waived; null when it never was. */
    static LocalDate waivedOn(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT waived_on FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The last sheet's today on which a claim was reminded; null when it never was. */
    private static LocalDate remindedOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT reminded_on FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** Whether a claim was added while its period was soft-closed (a late entry). */
    private static boolean lateEntryOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT late_entry FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** The number of the claim a claim was split from; null when it was not split off another. */
    private static String splitFromOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT split_from FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** How many of a claim's proofs are photos; the rest are receipts. */
    private static int photosOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proofs_photo FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setString(2, sheet);
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** The kinds a proof may have. */
    static final List<String> PROOF_KINDS = List.of("receipt", "photo");

    /** The kind of proof being added (blank or null: none chosen, a receipt). */
    public record ProofForm(String kind) {
    }

    /** A claim's proofs count. */
    private static int proofsOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proofs FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** The date a claim is deferred until; null when it was never deferred. */
    private static LocalDate deferredUntil(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT deferred_until FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /**
     * The next number for a claim settled now, by its due-by. While the sheet's period numbering
     * is on (set, and the sheet's today on or after it) it is the next of the claim's period
     * sequence, <period name>-<n> (X-<n> for a claim in no period); otherwise FY<yyyy>-<n>, the next number
     * within the fiscal year its due-by falls in of the sheet-wide sequence the sheets of its tree share (see {@link SheetController#treeSheets}). A
     * counter's row stays locked until the transaction ends, so claims settled at the same moment are
     * numbered one after the other; a rolled-back settle gives its number back, so there are no gaps.
     */
    static String nextNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        LocalDate from = SettingsController.periodNumberingFrom(c, sheet);
        if (from != null && !SheetController.today(c, sheet).isBefore(from)) {
            String prefix = PeriodController.periodName(c, sheet, dueBy);
            if (prefix == null) {
                prefix = "X";
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO period_number p USING (VALUES (CAST(? AS VARCHAR(200)), CAST(? AS VARCHAR(500)))) v (sheet_id, prefix)"
                            + " ON p.sheet_id = v.sheet_id AND p.prefix = v.prefix"
                            + " WHEN MATCHED THEN UPDATE SET p.last = p.last + 1"
                            + " WHEN NOT MATCHED THEN INSERT (sheet_id, prefix, last) VALUES (v.sheet_id, v.prefix, 1)")) {
                ps.setString(1, sheet);
                ps.setString(2, prefix);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last FROM period_number WHERE sheet_id = ? AND prefix = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, prefix);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return prefix + "-" + rs.getInt(1);
                }
            }
        }
        // the sheets of a tree share one sheet-wide sequence per fiscal year: FY<yyyy>-<n>, the next
        // after the last given anywhere in the tree within the fiscal year the claim's due-by falls in
        int fy = PeriodController.fiscalYear(dueBy, SettingsController.fiscalStartMonth(c, sheet));
        List<String> tree = new ArrayList<>(SheetController.treeSheets(c, sheet));
        java.util.Collections.sort(tree);
        int last = 0;
        for (String s : tree) {
            // lock each sheet's row in a fixed order, so trees numbering at the same moment never deadlock
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, s);
                ps.executeQuery().close();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last FROM fiscal_year_number WHERE sheet_id = ? AND fy = ?")) {
                ps.setString(1, s);
                ps.setInt(2, fy);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = Math.max(last, rs.getInt(1));
                    }
                }
            }
        }
        int next = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO fiscal_year_number f USING (VALUES (CAST(? AS VARCHAR(200)), CAST(? AS INT), CAST(? AS INT))) v (sheet_id, fy, last)"
                        + " ON f.sheet_id = v.sheet_id AND f.fy = v.fy"
                        + " WHEN MATCHED THEN UPDATE SET f.last = v.last"
                        + " WHEN NOT MATCHED THEN INSERT (sheet_id, fy, last) VALUES (v.sheet_id, v.fy, v.last)")) {
            ps.setString(1, sheet);
            ps.setInt(2, fy);
            ps.setInt(3, next);
            ps.executeUpdate();
        }
        return "FY" + fy + "-" + next;
    }

    /**
     * A claim change's audit record: the amount and date exactly as the screen shows them, then the
     * claim's number when it has one.
     */
    private static void audit(String event, String sheet, String user, String person, Claim claim) {
        audit(event, sheet, user, person, claim, null);
    }

    private static void audit(String event, String sheet, String user, String person, Claim claim,
            String reason, String... extra) {
        List<String> fields = new ArrayList<>(List.of(
                "person=" + person, "amount=" + claim.amount(), "date=" + claim.date()));
        if (claim.number() != null) {
            fields.add("number=" + claim.number());
        }
        if (event.equals(Action.SETTLE.event) || event.equals(Action.APPROVE.event)) {
            fields.add("due=" + (claim.settledDue() == null ? "n/a" : claim.settledDue()));
        }
        if (reason != null) {
            fields.add("reason=" + reason);
        }
        fields.addAll(List.of(extra));
        Audit.change(event, sheet, user, fields.toArray(String[]::new));
    }

    /**
     * Write a line of the claim's status log: the status it has now, by the user, on the sheet's today,
     * with its due as computed at this moment (null: n/a).
     */
    private static void log(Connection c, String sheet, String user, Claim claim, BigDecimal due)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, on_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claim.id());
            ps.setString(3, claim.status());
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.setBigDecimal(6, due);
            ps.executeUpdate();
        }
    }

    /** A status log line as the screen shows it: {@code <STATUS> by <user> on <date> due=<due>}. */
    private static String logLine(ResultSet rs, int from) throws SQLException {
        String due = money(rs.getBigDecimal(from + 3));
        return rs.getString(from) + " by " + rs.getString(from + 1) + " on " + rs.getDate(from + 2).toLocalDate()
                + " due=" + (due == null ? "n/a" : due);
    }

    /** The sheet's today on which a claim was last settled, by its status log; null if never. */
    private static LocalDate settledOn(Connection c, String sheet, long id) throws SQLException {
        return loggedOn(c, sheet, id, "SETTLED");
    }

    /** The last date the claim's status log shows it moving to a status; null when it never did. */
    private static LocalDate loggedOn(Connection c, String sheet, long id, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT MAX(on_date) FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            ps.setString(3, status);
            try (ResultSet rs = ps.executeQuery()) {
                Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** One claim's status log, oldest first. */
    private static List<String> logOf(Connection c, String sheet, long id) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, by_user, on_date, due FROM claim_log WHERE sheet_id = ? AND claim_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(logLine(rs, 1));
                }
            }
        }
        return out;
    }

    /** Every claim on the sheet, grouped by person, newest first, each with its status log. */
    static Map<Long, List<Claim>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> logs = new HashMap<>();
        Map<Long, LocalDate> reviewDays = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, on_date, due FROM claim_log WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    logs.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(logLine(rs, 2));
                    if ("REVIEW".equals(rs.getString(2))) {
                        reviewDays.merge(rs.getLong(1), rs.getDate(4).toLocalDate(), (a, b) -> a.isAfter(b) ? a : b);
                    }
                }
            }
        }
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<Claim>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, amount, claim_date, note, status, number, settled_due, opened_by, stated, stated_due, corrects, due_by, deferred_until, proofs, split_from, locked_by, late_entry, reminded_on, ref, tags, void_reason, added_seq, waived_on, proofs_photo, held, review_assigned"
                        + " FROM claim WHERE sheet_id = ? ORDER BY list_seq DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Claim cl = new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                            rs.getString(7), money(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), money(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString(),
                            logs.getOrDefault(rs.getLong(1), List.of()), null, false, rs.getInt(15), rs.getString(16))
                            .withDeferral(rs.getDate(14) == null ? null : rs.getDate(14).toLocalDate(), today)
                            .withLockedBy(rs.getString(17)).withLateEntry(rs.getBoolean(18))
                            .withReminded(rs.getDate(19) == null ? null : rs.getDate(19).toLocalDate())
                            .withRef(rs.getString(20)).withTags(readTags(rs.getString(21))).withVoidReason(rs.getString(22))
                            .withSeq(rs.getObject(23) == null ? null : rs.getLong(23))
                            .withReviewDay(reviewDays.get(rs.getLong(1)))
                            .withWaived(rs.getDate(24) != null)
                            .withProofsPhoto(rs.getInt(25)).withHeld(rs.getBoolean(26))
                            .withReviewAssigned(rs.getString(27));
                    out.computeIfAbsent(cl.personId(), k -> new ArrayList<>()).add(cl);
                }
            }
        }
        return out;
    }

    /** One claim of the sheet as the screen shows it, or 404 when there is no such claim. */
    static Claim one(Connection c, String sheet, long id) throws SQLException {
        for (List<Claim> claims : bySheet(c, sheet).values()) {
            for (Claim claim : claims) {
                if (claim.id() == id) {
                    return claim;
                }
            }
        }
        throw new NotFoundResponse("No such claim on this sheet");
    }

    private static Claim claim(long id, long personId, Valid v, String status, String number,
            String settledDue, String openedBy, boolean stated, String statedDue, String dueBy) {
        return new Claim(id, personId, v.amount().toPlainString(), v.date().toString(), v.note(), status, number,
                settledDue, openedBy, stated, statedDue, v.corrects(), dueBy).withRef(v.ref()).withTags(v.tags());
    }

    /**
     * The due figure a claim has now (as the screen shows it): the figure fixed when it was settled,
     * else the due its statement bound it to (late charge included), else its amount at the rate of the grade in force on its
     * date, at that grade's rate in force on it (no floor: that is applied last, in {@link #due}). Null
     * when that is n/a.
     */
    static BigDecimal figure(Connection c, String sheet, List<PersonGrades.GradeFrom> grades, Claim claim)
            throws SQLException {
        return figure(c, sheet, grades, claim, null, null);
    }

    /**
     * {@link #figure(Connection, String, List, Claim)} as it would be were {@code rate} the rate of
     * {@code grade} on every date (both null: the sheet's own rates).
     */
    static BigDecimal figure(Connection c, String sheet, List<PersonGrades.GradeFrom> grades, Claim claim,
            String overGrade, BigDecimal overRate) throws SQLException {
        if (claim.settledDue() != null) {
            return new BigDecimal(claim.settledDue());
        }
        // a statement binds the claim to its figure (a pending claim too)
        if (claim.bound()) {
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        LocalDate date = LocalDate.parse(claim.date());
        String grade = PersonGrades.on(grades, date);
        BigDecimal rate = grade == null ? null
                : grade.equals(overGrade) ? overRate : RateController.rateFor(c, sheet, grade, date, seqOf(c, claim));
        if (rate == null) {
            return null;
        }
        return new BigDecimal(claim.amount()).multiply(rate).divide(BigDecimal.valueOf(100), 2,
                rounding(c, sheet, claim));
    }

    /**
     * A claim's place in the order of changes (see {@link RateController#appliesTo}): the one it carries,
     * else the one stored for it; null for a claim not stored yet (as if added now).
     */
    static Long seqOf(Connection c, Claim claim) throws SQLException {
        return claim.seq() != null ? claim.seq() : storedSeq(c, claim.id());
    }

    /** The seq stored for a claim (its added_seq), or null when there is no such claim. */
    static Long storedSeq(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT added_seq FROM claim WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getObject(1) != null ? rs.getLong(1) : null;
            }
        }
    }

    /**
     * The due a claim shows now: the greater of the floor in force on its date and its {@link #figure}
     * (the floored figure), plus the late charge worked out on that floored figure (a settled claim's frozen due stands as it is, as does the due a statement
     * bound a claim to, late charge included; a correction has no floor and no charge). Null when the figure is n/a.
     */
    static BigDecimal due(Connection c, String sheet, List<PersonGrades.GradeFrom> grades, Claim claim)
            throws SQLException {
        return due(c, sheet, grades, claim, null, null);
    }

    /** {@link #due(Connection, String, List, Claim)} were {@code rate} the rate of {@code grade} on every date. */
    static BigDecimal due(Connection c, String sheet, List<PersonGrades.GradeFrom> grades, Claim claim,
            String overGrade, BigDecimal overRate) throws SQLException {
        BigDecimal figure = figure(c, sheet, grades, claim, overGrade, overRate);
        // a settled claim's frozen due stands; a statement binds the due as shown, late charge included
        if (figure == null || claim.settledDue() != null || claim.bound()) {
            return figure;
        }
        if (claim.correction()) {
            return figure;
        }
        // the floor applies to the rate figure first; the late charge is worked out on that floored figure
        BigDecimal floored = figure.max(SettingsController.floor(c, sheet, LocalDate.parse(claim.date())));
        return floored.add(lateCharge(c, sheet, claim, floored));
    }

    /**
     * An overdue claim's late charge: for every full 30 days past its due-by, the late percent in force
     * on that boundary date of its figure plus the charges of the boundaries before it (compounding), rounded like a due, added up, past its due-by (fixed when it was created) up to the sheet's
     * today. A claim a statement binds bears none beyond what the statement bound (see {@link #due}). Zero for a claim that is not overdue.
     */
    static BigDecimal lateCharge(Connection c, String sheet, Claim claim, BigDecimal figure) throws SQLException {
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        // a correction never gains a late charge
        // nor does a deferred claim: it is not overdue until the sheet's today reaches its date
        if (!claim.open() || claim.correction() || claim.deferred()) {
            return zero;
        }
        // nor does a claim whose late charge a steward waived, whatever its overdue state
        if (claim.waived() || waivedOf(c, sheet, claim.id())) {
            return zero;
        }
        LocalDate dueBy = overdueFrom(c, sheet, claim);
        LocalDate today = SheetController.today(c, sheet);
        if (!dueBy.isBefore(today)) {
            return zero;
        }
        long periods = java.time.temporal.ChronoUnit.DAYS.between(dueBy, today) / 30;
        if (periods == 0) {
            return zero;
        }
        // each full 30 days adds the late percent in force on that boundary date (the due-by plus
        // 30, 60, 90 ... days) of the figure plus the earlier boundaries' charges, rounded like the claim; a boundary at 0.00 adds nothing
        RoundingMode mode = rounding(c, sheet, claim);
        BigDecimal total = zero;
        for (long k = 1; k <= periods; k++) {
            BigDecimal pct = SettingsController.latePct(c, sheet, dueBy.plusDays(30 * k));
            if (pct.signum() == 0) {
                continue;
            }
            // compounding: the charge is on the figure plus the charges of the boundaries before it
            total = total.add(figure.add(total).multiply(pct).divide(BigDecimal.valueOf(100), 2, mode));
        }
        return total.setScale(2);
    }

    /**
     * The date a claim's lateness counts from: its due-by plus the grace of its person's grade in force
     * on its date (in force on that date); its due-by when there is none. It is overdue once this is
     * before the sheet's today, and its late charge's 30-day boundaries count from it.
     */
    static LocalDate overdueFrom(Connection c, String sheet, Claim claim) throws SQLException {
        return overdueFrom(c, sheet, PersonGrades.of(c, sheet, claim.personId()), claim);
    }

    /** {@link #overdueFrom(Connection, String, Claim)} with the person's grades given. */
    static LocalDate overdueFrom(Connection c, String sheet, List<PersonGrades.GradeFrom> grades, Claim claim)
            throws SQLException {
        LocalDate date = LocalDate.parse(claim.date());
        String grade = PersonGrades.on(grades, date);
        return LocalDate.parse(claim.dueBy()).plusDays(SettingsController.graceFor(c, sheet, grade, date));
    }

    /**
     * How a claim's live figures round: by its date against the sheet's policy date, a correction by
     * the date of the claim it corrects. A negative amount rounds as its size does.
     */
    static RoundingMode rounding(Connection c, String sheet, Claim claim) throws SQLException {
        // BigDecimal rounds a negative value by its size, for half up and half to even alike
        return SettingsController.rounding(c, sheet, roundingDate(c, sheet, claim));
    }

    /** The date a claim rounds by: its own, a correction's the date of the claim it corrects. */
    static LocalDate roundingDate(Connection c, String sheet, Claim claim) throws SQLException {
        LocalDate date = LocalDate.parse(claim.date());
        if (claim.correction()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT claim_date FROM claim WHERE sheet_id = ? AND person_id = ? AND number = ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, claim.personId());
                ps.setString(3, claim.corrects());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        date = rs.getDate(1).toLocalDate();
                    }
                }
            }
        }
        return date;
    }

    /** A money value as the screen shows it (two decimals), or null. */
    private static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }

    static Valid validate(ClaimForm form, LocalDate today) {
        String amount = form == null || form.amount() == null ? "" : form.amount().trim();
        if (amount.isEmpty()) {
            throw new BadRequestResponse("An amount is required");
        }
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("An amount is a number with up to two decimals (negative for a correction)");
        }
        String dateText = form.date() == null ? "" : form.date().trim();
        LocalDate date;
        if (dateText.isEmpty()) {
            date = today;
        } else {
            try {
                date = LocalDate.parse(dateText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
            }
        }
        String note = form.note() == null ? "" : form.note().trim();
        String correctsText = form.corrects() == null ? "" : form.corrects().trim();
        String corrects = null;
        if (!correctsText.isEmpty()) {
            if (!NUMBER.matcher(correctsText).matches()) {
                throw new BadRequestResponse("A correction names the number of the claim it corrects");
            }
            corrects = correctsText;
        }
        String ref = form.ref() == null || form.ref().isBlank() ? null : form.ref().trim();
        return new Valid(new BigDecimal(amount).setScale(2), date, note, corrects, ref, parseTags(form.tags()));
    }

    /** The name of a person on the sheet, or 404 when there is no such person. */
    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                return rs.getString(1);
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
