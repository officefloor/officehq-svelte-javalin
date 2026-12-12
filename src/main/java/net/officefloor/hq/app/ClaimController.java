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
import java.util.List;
import java.util.regex.Pattern;

/**
 * A person's claims: each has an amount (required; 0.00 or more, at most two decimals), a date
 * (defaulting to the sheet's today) and a note (may be empty). Amounts travel as strings with two
 * decimals, so no value is ever rounded through a floating-point number.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");
    private static final int NOTE_MAX = 1000;
    private static final int REF_MAX = 200;
    private static final int TAG_MAX = 50;
    private static final int TAGS_MAX = 1000;

    private ClaimController() {
    }

    /**
     * A claim as the screen shows it. {@code settledDue} is the due fixed when the claim was settled
     * (null when it is not settled, or its grade had no rate then). {@code lockedBy} is the user whose open
     * editor locks the claim (null when none does).
     */
    public record Claim(long id, long personId, String amount, String date, String note, String status,
            String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
            String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
            boolean lateEntry, String reminded, String ref, List<String> tags, String editedBy, Integer batch,
            List<String> lines, boolean waived, int photoProofs, boolean held, List<Share> shares, String reviewAssigned) {

        /** A claim assigned for review to no one. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, List<String> tags, String editedBy, Integer batch,
                List<String> lines, boolean waived, int photoProofs, boolean held, List<Share> shares) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, editedBy, batch,
                    lines, waived, photoProofs, held, shares, null);
        }

        /** A claim shared with no one. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, List<String> tags, String editedBy, Integer batch,
                List<String> lines, boolean waived, int photoProofs, boolean held) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, editedBy, batch,
                    lines, waived, photoProofs, held, List.of());
        }

        /** A claim not held. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, List<String> tags, String editedBy, Integer batch,
                List<String> lines, boolean waived, int photoProofs) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, editedBy, batch,
                    lines, waived, photoProofs, false);
        }

        /** A claim with no photo proofs: its proofs are all receipts. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, List<String> tags, String editedBy, Integer batch,
                List<String> lines, boolean waived) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, editedBy, batch,
                    lines, waived, 0);
        }

        /** A claim whose late charge was never waived. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, List<String> tags, String editedBy, Integer batch,
                List<String> lines) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, editedBy, batch,
                    lines, false);
        }

        /** A claim without lines. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, List<String> tags, String editedBy, Integer batch) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, editedBy, batch,
                    List.of());
        }

        /** A claim no bulk settle settled. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, List<String> tags, String editedBy) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, editedBy, null);
        }

        /** A claim never edited. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref, List<String> tags) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, null);
        }

        /** A claim with the given external reference and no tags. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded, String ref) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, List.of());
        }

        /** A claim with the given reminded date and no external reference. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry, String reminded) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, null);
        }

        /** A claim with the given editor lock and late-entry mark, never reminded. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                boolean lateEntry) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, null);
        }

        /** A claim no editor locks, not a late entry. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, null, false);
        }

        /** A claim with the given editor lock, not a late entry. */
        public Claim(long id, long personId, String amount, String date, String note, String status,
                String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
                String dueBy, List<String> log, String deferredUntil, int proofs, String splitFrom, String lockedBy) {
            this(id, personId, amount, date, note, status, number, settledDue, openedBy, stated, statedDue, corrects,
                    dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, false);
        }

        /** This claim, marked a late entry or not. */
        Claim late(boolean late) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, late, reminded, ref, tags, editedBy, batch, lines, waived, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim with the given status log (oldest first). */
        Claim withLog(List<String> logLines) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, List.copyOf(logLines), deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref, tags, editedBy, batch, lines, waived, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim with the given reminded date (null: never reminded). */
        Claim withReminded(String day) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, day, ref, tags, editedBy, batch, lines, waived, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim with the given external reference (null: none). */
        Claim withRef(String reference) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, reference, tags, editedBy, batch, lines, waived, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim with the given tags (sorted; empty: none). */
        Claim withTags(List<String> labels) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    labels == null ? List.of() : List.copyOf(labels), editedBy, batch, lines, waived, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim as last edited by the given user (null: never edited). */
        Claim withEditedBy(String user) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    tags, user, batch, lines, waived, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim as settled by the given bulk settle batch (null: none). */
        Claim withBatch(Integer batchNumber) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    tags, editedBy, batchNumber, lines, waived, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim with the given lines, each as {@code <label> <qty> x <unit>} (empty: none). */
        Claim withLines(List<String> shown) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    tags, editedBy, batch, shown == null ? List.of() : List.copyOf(shown), waived, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim with its late charge waived or not. */
        Claim withWaived(boolean waivedNow) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    tags, editedBy, batch, lines, waivedNow, photoProofs, held, shares, reviewAssigned);
        }

        /** This claim with the given number of its proofs that are photos (the rest are receipts). */
        Claim withPhotoProofs(int photos) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    tags, editedBy, batch, lines, waived, photos, held, shares, reviewAssigned);
        }

        /** This claim held or not. */
        Claim withHeld(boolean heldNow) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    tags, editedBy, batch, lines, waived, photoProofs, heldNow, shares, reviewAssigned);
        }

        /** This claim shared with the given holders (in the order added; empty: none). */
        Claim withShares(List<Share> holders) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    tags, editedBy, batch, lines, waived, photoProofs, held, holders == null ? List.of() : List.copyOf(holders), reviewAssigned);
        }

        /** This claim assigned for review to the given user (null: no one). */
        Claim withReviewAssigned(String user) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, reminded, ref,
                    tags, editedBy, batch, lines, waived, photoProofs, held, shares, user);
        }

        /** How many of this claim's proofs are of the given kind (receipt or photo). */
        int proofsOf(String kind) {
            return PHOTO.equals(kind) ? photoProofs : proofs - photoProofs;
        }

        /** Whether this claim is a correction: its amount is negative. */
        boolean correction() {
            return amount.startsWith("-");
        }
    }

    /** The columns {@link #claimOf} reads, in order. */
    static final String CLAIM_COLUMNS =
            "id, person_id, amount, claim_date, note, status, number, settled_due, opened_by, stated, stated_due, corrects, due_by, deferred_until, proofs, split_from, locked_by, late_entry, reminded, ref, tags, edited_by, batch, lines, waived, proof_photos, held, shares, review_assigned";

    /** How many columns {@link #CLAIM_COLUMNS} names: a query may select more after them. */
    static final int CLAIM_COLUMN_COUNT = CLAIM_COLUMNS.split(",").length;

    /** The claim in the current row of a query selecting {@link #CLAIM_COLUMNS}. */
    static Claim claimOf(ResultSet rs) throws SQLException {
        return new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).toPlainString(),
                rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                rs.getString(7), plain(rs.getBigDecimal(8)), rs.getString(9), rs.getBoolean(10),
                plain(rs.getBigDecimal(11)), rs.getString(12),
                rs.getDate(13).toLocalDate().toString(), List.of(),
                rs.getDate(14) == null ? null : rs.getDate(14).toLocalDate().toString(), rs.getInt(15),
                rs.getString(16), rs.getString(17), rs.getBoolean(18),
                rs.getDate(19) == null ? null : rs.getDate(19).toLocalDate().toString(), rs.getString(20), tagList(rs.getString(21)), rs.getString(22),
                rs.getObject(23, Integer.class), ClaimLines.shown(rs.getString(24)), rs.getBoolean(25), rs.getInt(26), rs.getBoolean(27), sharesOf(rs.getString(28)), rs.getString(29));
    }

    /**
     * The due-by of a claim created now for the person on {@code date}: the terms-th business day
     * after the date (skipping Saturdays, Sundays and the holidays on the sheet now), for the terms
     * in force on the day it is created (see {@link #terms}).
     */
    static LocalDate dueBy(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return HolidayController.businessDaysAfter(c, sheet, date, terms(c, sheet, personId, date));
    }

    /**
     * The terms a claim created now for the person (on any {@code date}) is fixed with: those in
     * force on the day it is created, the sheet's today. The person's own terms in force that day
     * when they have them, else the terms in force that day of the grade the person had that day
     * (the sheet's terms in force that day when the grade has none of its own). The claim's own date
     * does not choose the terms.
     */
    static int terms(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return termsOn(c, sheet, personId, SheetController.today(c, sheet));
    }

    /** The terms in force for the person on {@code date}: their own, else their grade's that day, else the sheet's. */
    private static int termsOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        String grade = null;
        Integer own = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + Grades.onSql("p", "?") + ", " + PersonTerms.onSql("p", "?")
                        + " FROM person p WHERE p.id = ? AND p.sheet_id = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            ps.setLong(4, personId);
            ps.setString(5, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    grade = rs.getString(1);
                    own = rs.getObject(2, Integer.class);
                }
            }
        }
        return own != null ? own : DatedSettings.of(c, sheet).termsOf(grade, date);
    }

    /** Body of POST .../people/{personId}/claims and PUT .../claims/{claimId}. */
    public record ClaimRequest(String amount, String date, String note, String corrects, String ref, String tags) {
    }

    /**
     * A checked request: the amount, the date (null for the sheet's today), the note and the number
     * of the claim a correction (a negative amount) corrects (null for any other claim), and the
     * external reference (null for none), and the tags (trimmed, lower-cased, without repeats, sorted;
     * empty for none).
     */
    record Valid(BigDecimal amount, LocalDate date, String note, String corrects, String ref, List<String> tags) {
    }

    /** GET /api/sheets/{id}/claims — every claim on the sheet, newest first. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<Claim> claims = new ArrayList<>();
        try (Connection c = AsOf.connection(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE sheet_id = ? ORDER BY list_seq DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(claimOf(rs));
                }
            }
            claims = ClaimLog.attach(c, sheet, claims);
        }
        ctx.json(claims);
    }

    /** POST /api/sheets/{id}/people/{personId}/claims — add a claim for a person. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Valid body = valid(ctx.bodyAsClass(ClaimRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            ctx.status(201).json(addFor(c, sheet, user, personId, body));
        }
    }

    /**
     * Adds a DRAFT claim for a person by every rule of the claim form, within the caller's
     * transaction (the sheet already locked), commits it and records its audit lines; a refusal
     * rolls back and stores nothing.
     */
    static Claim addFor(Connection c, String sheet, String user, long personId, Valid body) throws SQLException {
        Rollup.Snapshot before = Rollup.take(c, sheet);
        LocalDate date = body.date() != null ? body.date() : SheetController.entryDefault(c, sheet);
        String personName = personName(c, sheet, personId);
        int terms = terms(c, sheet, personId, date);
        LocalDate dueBy = HolidayController.businessDaysAfter(c, sheet, date, terms);
        PeriodController.refuseIfClosed(c, sheet, dueBy);
        PersonController.refuseIfRetired(c, sheet, personId, date);
        refuseIfNotCorrecting(c, sheet, personId, body);
        refuseIfRefUsed(c, sheet, body.ref(), null);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, ref, tags, terms) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, body.amount());
            ps.setDate(4, Date.valueOf(date));
            ps.setString(5, body.note());
            ps.setString(6, body.corrects());
            ps.setDate(7, Date.valueOf(dueBy));
            ps.setString(8, body.ref());
            ps.setString(9, tagText(body.tags()));
            ps.setInt(10, terms);
            ps.executeUpdate();
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            ClaimLog.append(c, sheet, id, user);
            recordTags(c, sheet, body.tags());
            boolean late = markLate(c, sheet, id, dueBy);
            List<String> lines = new ArrayList<>();
            lines.add(addedEntry(sheet, user, personName, body.amount(), date, body.ref(), body.tags()));
            if (late) {
                lines.add(auditEntry("LATE_ENTRY", sheet, user, personName, body.amount(), date, null));
            }
            lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            Audit.commitAndRecord(c, lines);
            return new Claim(id, personId, body.amount().toPlainString(),
                    date.toString(), body.note(), "DRAFT", null, null, null, false, null, body.corrects(),
                    dueBy.toString(), ClaimLog.of(c, id), null, 0, null).late(late).withRef(body.ref()).withTags(body.tags());
        }
    }

    /** PUT /api/sheets/{id}/claims/{claimId} — change a claim's amount, date and note. */
    public static void update(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Valid body = valid(ctx.bodyAsClass(ClaimRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            LocalDate date = body.date() != null ? body.date() : SheetController.entryDefault(c, sheet);
            Claim was;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    was = claimOf(rs);
                }
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(was.dueBy()));
            // Only a draft may be edited; an opened claim is voided and added anew instead.
            if (!was.status().equals("DRAFT")) {
                c.rollback();
                throw new ConflictResponse("A " + was.status() + " claim cannot be edited; only a DRAFT can");
            }
            refuseIfLockedByOther(c, sheet, id, user);
            // With lines, the amount is theirs: an edit that types another amount is refused.
            if (!was.lines().isEmpty() && new BigDecimal(was.amount()).compareTo(body.amount()) != 0) {
                c.rollback();
                throw new ConflictResponse("A claim with lines takes its amount from them");
            }
            long personId = was.personId();
            PersonController.refuseIfRetired(c, sheet, personId, date);
            refuseIfNotCorrecting(c, sheet, personId, body, id);
            refuseIfRefUsed(c, sheet, body.ref(), id);
            String number = was.number();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ref = ?, tags = ?, locked_by = NULL, edited_by = ? "
                            + "WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, body.amount());
                ps.setDate(2, Date.valueOf(date));
                ps.setString(3, body.note());
                ps.setString(4, body.corrects());
                ps.setString(5, body.ref());
                ps.setString(6, tagText(body.tags()));
                ps.setString(7, user);
                ps.setLong(8, id);
                ps.setString(9, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such claim");
                }
            }
            recordTags(c, sheet, body.tags());
            Audit.commitAndRecord(c, auditEntry("CLAIM_EDITED", sheet, user,
                    personName(c, sheet, personId), body.amount(), date, number),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(new Claim(id, personId, body.amount().toPlainString(), date.toString(), body.note(),
                    was.status(), number, was.settledDue(), was.openedBy(), was.stated(), was.statedDue(),
                    body.corrects(), was.dueBy(), ClaimLog.of(c, id), was.deferredUntil(), was.proofs(), was.splitFrom()).late(was.lateEntry()).withReminded(was.reminded()).withRef(body.ref()).withTags(body.tags()).withEditedBy(user).withBatch(was.batch()).withLines(was.lines()).withWaived(was.waived()).withPhotoProofs(was.photoProofs()).withHeld(was.held()));
        }
    }

    /**
     * Edits a DRAFT claim's amount (and its reference, when one is given) by the rules of the claim
     * form, in the caller's transaction (on a sheet it has locked) without committing it; a
     * CLAIM_EDITED record is added to {@code lines} only when the amount changes. A refusal is an
     * HTTP response exception.
     */
    static void editAmountIn(Connection c, String sheet, String user, long id, BigDecimal amount, String ref,
            List<String> lines) throws SQLException {
        Claim was;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim");
                }
                was = claimOf(rs);
            }
        }
        PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(was.dueBy()));
        if (!was.status().equals("DRAFT")) {
            throw new ConflictResponse("A " + was.status() + " claim cannot be edited; only a DRAFT can");
        }
        refuseIfLockedByOther(c, sheet, id, user);
        boolean changed = new BigDecimal(was.amount()).compareTo(amount) != 0;
        if (changed && !was.lines().isEmpty()) {
            throw new ConflictResponse("A claim with lines takes its amount from them");
        }
        LocalDate date = LocalDate.parse(was.date());
        PersonController.refuseIfRetired(c, sheet, was.personId(), date);
        String newRef = ref != null ? ref : was.ref();
        refuseIfRefUsed(c, sheet, newRef, id);
        if (!changed && java.util.Objects.equals(newRef, was.ref())) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, ref = ?, locked_by = NULL"
                        + (changed ? ", edited_by = ?" : "") + " WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
            int i = 1;
            ps.setBigDecimal(i++, amount);
            ps.setString(i++, newRef);
            if (changed) {
                ps.setString(i++, user);
            }
            ps.setLong(i++, id);
            ps.setString(i, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("No such claim");
            }
        }
        if (changed) {
            lines.add(auditEntry("CLAIM_EDITED", sheet, user, personName(c, sheet, was.personId()), amount, date,
                    was.number()));
        }
    }

    /** Body of POST .../claims/{claimId}/lines. */
    public record LineRequest(String label, String qty, String unit) {
    }

    private static final Pattern QTY = Pattern.compile("\\d{1,6}");
    private static final Pattern UNIT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");
    private static final int LABEL_MAX = 200;

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lines — add a line to a DRAFT claim: a label, a quantity
     * (a whole number, at least 1) and a unit amount (two decimals). The claim's amount becomes the
     * quantities times the unit amounts added up. Adding a line counts as editing the claim; a claim
     * that is not a DRAFT, dated in a closed period or locked by another user is refused.
     */
    public static void addLine(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        LineRequest body = ctx.bodyAsClass(LineRequest.class);
        String label = body == null || body.label() == null ? "" : body.label().strip();
        if (label.isEmpty()) {
            throw new BadRequestResponse("A line needs a label");
        }
        if (label.length() > LABEL_MAX || label.chars().anyMatch(Character::isISOControl)) {
            throw new BadRequestResponse("A label is at most " + LABEL_MAX + " characters on one line");
        }
        String qtyText = body.qty() == null ? "" : body.qty().trim();
        if (!QTY.matcher(qtyText).matches() || Integer.parseInt(qtyText) < 1) {
            throw new BadRequestResponse("A quantity is a whole number, at least 1");
        }
        String unitText = body.unit() == null ? "" : body.unit().trim();
        if (!UNIT.matcher(unitText).matches()) {
            throw new BadRequestResponse("A unit amount is a number with at most two decimals");
        }
        ClaimLines.Line line = new ClaimLines.Line(label, Integer.parseInt(qtyText), new BigDecimal(unitText).setScale(2));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Claim was = claimById(c, sheet, id);
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(was.dueBy()));
            if (!was.status().equals("DRAFT")) {
                c.rollback();
                throw new ConflictResponse("A " + was.status() + " claim cannot be edited; only a DRAFT can");
            }
            refuseIfLockedByOther(c, sheet, id, user);
            String stored;
            try (PreparedStatement ps = c.prepareStatement("SELECT lines FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    stored = rs.getString(1);
                }
            }
            List<ClaimLines.Line> lines = ClaimLines.parse(stored);
            lines.add(line);
            BigDecimal amount = ClaimLines.total(lines);
            if (amount.precision() - amount.scale() > 13) {
                c.rollback();
                throw new BadRequestResponse("The claim's amount would be too large");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, lines = ?, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, amount);
                ps.setString(2, ClaimLines.stored(lines));
                ps.setString(3, user);
                ps.setLong(4, id);
                ps.setString(5, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new NotFoundResponse("No such claim");
                }
            }
            Audit.commitAndRecord(c, auditEntry("CLAIM_LINE_ADDED", sheet, user,
                    personName(c, sheet, was.personId()), amount, LocalDate.parse(was.date()), was.number())
                    + " label=" + line.label() + " qty=" + line.qty() + " unit=" + line.unit().toPlainString(),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(claimById(c, sheet, id));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lock — opening a claim's editor locks it for other users
     * until the editor is saved or cancelled, or the sheet's today changes. A claim that cannot be
     * edited (not a draft, or dated in a closed period) is refused and takes no lock; a claim locked
     * by another user is refused (423). The lock's holder may lock it again.
     */
    public static void lock(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Claim was = claimById(c, sheet, id);
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(was.dueBy()));
            if (!was.status().equals("DRAFT")) {
                c.rollback();
                throw new ConflictResponse("A " + was.status() + " claim cannot be edited; only a DRAFT can");
            }
            refuseIfLockedByOther(c, sheet, id, user);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, user);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            c.commit();
            ctx.json(was);
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/unlock — cancelling a claim's editor releases the lock
     * its user holds on it; a lock held by anyone else is left as it is.
     */
    public static void unlock(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            ps.setString(3, user);
            ps.executeUpdate();
        }
        ctx.status(204);
    }

    /** Release every claim lock on the sheet (its today changed). */
    static void releaseLocks(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND locked_by IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }

    /** Refuse (423, rolling back) when another user's open editor locks the claim. */
    static void refuseIfLockedByOther(Connection c, String sheet, long id, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT locked_by FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String by = rs.next() ? rs.getString(1) : null;
                if (by != null && !by.equals(user)) {
                    c.rollback();
                    throw new io.javalin.http.HttpResponseException(423, "The claim is being edited by " + by);
                }
            }
        }
    }

    private static Claim claimById(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    c.rollback();
                    throw new NotFoundResponse("No such claim");
                }
                return claimOf(rs).withLog(ClaimLog.of(c, id));
            }
        }
    }

    /** Body of PUT .../claims/{claimId}/person: the person the claim moves to. */
    public record ReassignRequest(Long personId) {
    }

    /** The statuses a claim may be moved to another person from. */
    private static final List<String> MOVABLE = List.of("DRAFT", "OPEN", "PENDING");

    /**
     * PUT /api/sheets/{id}/claims/{claimId}/person — a steward moves a DRAFT, OPEN or PENDING claim to
     * another person on the sheet. It keeps its date and has no number (a claim is numbered when it is settled; any number it
     * had is never used again), loses any figure a statement bound
     * it to (it is live again until its new person's next statement) and is listed as its new
     * person's newest claim. A settled or voided claim, a non-steward, the same person, a claim dated
     * in a closed period or after the new person's retirement is refused and writes nothing.
     */
    public static void reassign(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        ReassignRequest body = ctx.bodyAsClass(ReassignRequest.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("A person to move the claim to is required");
        }
        ctx.json(move(sheet, user, id, body.personId(), false));
    }

    /**
     * Moves one claim to a person in its own transaction, with its own audit records, by the rules
     * of {@link #reassign}; a move that is not allowed is refused (an HTTP response exception) and
     * writes nothing. A bulk move ({@code sameAllowed}) also takes a claim already its person's: it
     * is listed as their newest claim.
     */
    private static Claim move(String sheet, String user, long id, long to, boolean sameAllowed) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            if (!SettingsController.allowed(c, sheet, user, "reassign")) {
                c.rollback();
                throw new ForbiddenResponse("Your role may not move a claim to another person");
            }
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            if (!MOVABLE.contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be moved to another person");
            }
            if (claim.personId() == to && !sameAllowed) {
                c.rollback();
                throw new BadRequestResponse("The claim is already this person's");
            }
            String fromName = personName(c, sheet, claim.personId());
            String toName = personName(c, sheet, to);
            LocalDate date = LocalDate.parse(claim.date());
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            PersonController.refuseIfRetired(c, sheet, to, date);
            // A claim is numbered only when it is settled, so one moved before settlement has no
            // number to keep (a number it had from before is never used again).
            String number = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET person_id = ?, stated = FALSE, stated_due = NULL, number = ?, "
                            + "list_seq = NEXT VALUE FOR claim_list_seq "
                            + "WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setLong(1, to);
                ps.setString(2, number);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.setString(5, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's status changed meanwhile");
                }
            }
            String entry = auditEntry("CLAIM_REASSIGNED", sheet, user, toName, new BigDecimal(claim.amount()),
                    date, number) + " from=" + fromName + " to=" + toName;
            Audit.commitAndRecord(c, entry, Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            return new Claim(claim.id(), to, claim.amount(), claim.date(), claim.note(), claim.status(),
                    number, claim.settledDue(), claim.openedBy(), false, null, claim.corrects(), claim.dueBy(),
                    ClaimLog.of(c, id), claim.deferredUntil(), claim.proofs(), claim.splitFrom()).late(claim.lateEntry()).withReminded(claim.reminded()).withRef(claim.ref()).withTags(claim.tags()).withEditedBy(claim.editedBy()).withBatch(claim.batch()).withLines(claim.lines()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs()).withHeld(claim.held()).withShares(claim.shares()).withReviewAssigned(claim.reviewAssigned());
        }
    }

    /** Body of POST /api/sheets/{id}/claims-reassign: the ids of the claims selected and the person to move them to. */
    public record BulkReassignRequest(List<Long> ids, Long personId) {
    }

    /** What a bulk move did: how many it moved and refused, and every claim it moved, as it now is. */
    public record BulkReassignResult(int reassigned, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-reassign — move each selected claim to the chosen person by the
     * rules of moving one, in list order (people in list order, newest claim first within a person),
     * each in its own transaction with its own records; each that cannot be moved is left as it is
     * and counted as refused.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        BulkReassignRequest body = ctx.bodyAsClass(BulkReassignRequest.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("A person to move the claims to is required");
        }
        long to = body.personId();
        java.util.Set<Long> selected = new java.util.HashSet<>();
        if (body.ids() != null) {
            for (Long id : body.ids()) {
                if (id != null) {
                    selected.add(id);
                }
            }
        }
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, to);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("No such person to move the claims to");
                    }
                }
            }
            // A viewer, anyone on an archived sheet, or a screen shown as of a date moves nothing.
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.of(ctx) != null) {
                ctx.json(new BulkReassignResult(0, selected.size(), List.of()));
                return;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT k.id FROM claim k JOIN person p ON p.id = k.person_id WHERE k.sheet_id = ? "
                    + "ORDER BY p.list_pos, p.id, k.list_seq DESC")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (selected.contains(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
        }
        List<Claim> moved = new ArrayList<>();
        for (long id : ordered) {
            try {
                moved.add(move(sheet, user, id, to, true));
            } catch (io.javalin.http.HttpResponseException refused) {
                // left as it is
            }
        }
        ctx.json(new BulkReassignResult(moved.size(), selected.size() - moved.size(), moved));
    }

    /** A status change: the action's name, the statuses it may start from, the status it ends in. */
    private record Transition(String event, List<String> from, String to) {
    }

    private static final java.util.Map<String, Transition> TRANSITIONS = java.util.Map.of(
            "open", new Transition("CLAIM_OPENED", List.of("DRAFT"), "OPEN"),
            "settle", new Transition("CLAIM_SETTLED", List.of("OPEN"), "SETTLED"),
            "approve", new Transition("CLAIM_APPROVED", List.of("PENDING"), "SETTLED"),
            "reject", new Transition("CLAIM_REJECTED", List.of("PENDING"), "OPEN"),
            "review", new Transition("CLAIM_REVIEWED", List.of("REVIEW"), "OPEN"),
            "void", new Transition("CLAIM_VOIDED", List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "REVIEW"), "VOID"),
            "delete", new Transition("CLAIM_DELETED", List.of("DRAFT"), "DELETED"),
            "restore", new Transition("CLAIM_RESTORED", List.of("DELETED"), "DRAFT"));

    /** How many days after its settlement (the status log's SETTLED date) a steward may still void a settled claim. */
    static final int VOID_SETTLED_DAYS = 7;

    /** The event of a settle that a clerk makes above the clerk limit: the claim goes PENDING instead. */
    private static final String CLAIM_PENDING = "CLAIM_PENDING";

    /** The event of an open that leaves the claim in REVIEW (above the review threshold). */
    private static final String CLAIM_REVIEW = "CLAIM_REVIEW";

    /** Whether the claim's live due is above the review threshold in force on its date (none: never). */
    private static boolean overReviewThreshold(Connection c, String sheet, Claim claim) throws SQLException {
        LocalDate date = LocalDate.parse(claim.date());
        BigDecimal threshold = DatedSettings.of(c, sheet).reviewThresholdOn(date);
        if (threshold == null) {
            return false;
        }
        BigDecimal figure = Rollup.boundByStatement(claim) && claim.statedDue() != null
                ? new BigDecimal(claim.statedDue())
                : dueNow(c, sheet, claim.personId(), claim.id(), new BigDecimal(claim.amount()), date,
                        Rounding.of(c, sheet).modeOf(claim));
        BigDecimal due = Late.of(c, sheet).liveDue(claim, figure);
        return due != null && due.compareTo(threshold) > 0;
    }

    private static final int REASON_MAX = 200;

    /** Body of POST .../claims/{claimId}/reject: why the steward rejects the pending claim. */
    public record RejectRequest(String reason) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/{action} — open, review, settle, approve, reject, void,
     * delete or restore a claim. An open of a claim due above the review threshold in force on its date
     * leaves it in REVIEW (no number); only a steward reviews it, which opens it (CLAIM_REVIEWED, then
     * CLAIM_OPENED, still without a number: a claim is numbered when settled or approved). Only a DRAFT is deleted (DELETED counts nowhere); a DELETED claim is
     * restored to a DRAFT only on the sheet-today it was deleted. A change the claim's current status does not allow is refused (409) and writes nothing.
     */
    public static void changeStatus(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        Transition t = TRANSITIONS.get(ctx.pathParam("action"));
        if (t == null) {
            throw new NotFoundResponse("No such claim action");
        }
        String reason = null;
        if (t.event().equals("CLAIM_REJECTED")) {
            RejectRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RejectRequest.class);
            reason = body == null || body.reason() == null ? "" : body.reason().strip().replaceAll("\\s+", " ");
            if (reason.isEmpty()) {
                throw new BadRequestResponse("A reason is required to reject a claim");
            }
            if (reason.length() > REASON_MAX) {
                throw new BadRequestResponse("A reason is at most " + REASON_MAX + " characters");
            }
        }
        String voidReason = null;
        if (t.event().equals("CLAIM_VOIDED")) {
            RejectRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RejectRequest.class);
            voidReason = body == null || body.reason() == null || body.reason().isBlank() ? null : body.reason().strip();
        }
        AsOfSettle asOf = null;
        if (t.event().equals("CLAIM_SETTLED")) {
            SettleRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(SettleRequest.class);
            if (body != null && body.on() != null && !body.on().isBlank()) {
                LocalDate on;
                try {
                    on = LocalDate.parse(body.on().strip());
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("A settle date is a date as YYYY-MM-DD");
                }
                asOf = asOfSettle(sheet, id, on);
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            List<String> lines = new ArrayList<>();
            Claim changed = changeIn(c, sheet, user, id, t, reason, voidReason, null, lines, null, false, asOf);
            Audit.commitAndRecord(c, lines);
            ctx.json(changed);
        }
    }

    /** Body of POST .../claims/{claimId}/settle: the date to settle the claim as of (blank: the sheet's today). */
    public record SettleRequest(String on) {
    }

    /** A settle as of a date: the date, and the claim's due as the as-of view shows it at the end of that day. */
    private record AsOfSettle(LocalDate on, BigDecimal due) {
    }

    /**
     * The claim's due as it stood at the end of {@code on} — every change made while the sheet's today
     * was on or before it, with it as today, as the as-of view works it out. A date after the sheet's
     * today, or a claim that did not exist then, is refused (400) and writes nothing.
     */
    private static AsOfSettle asOfSettle(String sheet, long id, LocalDate on) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            if (on.isAfter(today)) {
                throw new BadRequestResponse("A claim can not be settled as of a date after the sheet's today ("
                        + today + ")");
            }
        }
        try (Connection c = AsOf.restored(sheet, on)) {
            Claim then;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("This claim did not exist on " + on);
                    }
                    then = claimOf(rs);
                }
            }
            if (then.status().equals("DELETED")) {
                throw new BadRequestResponse("This claim did not exist on " + on);
            }
            BigDecimal due = then.status().equals("SETTLED")
                    ? (then.settledDue() == null ? null : new BigDecimal(then.settledDue()))
                    : settleDue(c, sheet, then);
            return new AsOfSettle(on, due);
        }
    }

    /** Body of POST /api/sheets/{id}/claims-open: the ids of the claims selected. */
    public record BulkOpenRequest(List<Long> ids) {
    }

    /** What a bulk open did: how many it opened and refused, and every claim it opened. */
    public record BulkOpenResult(int opened, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-open — open each selected claim that can be opened, in list
     * order (people in list order, newest claim first within a person), each
     * as if opened by itself (none is numbered); each that cannot be opened is left as it is and counted as refused.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        Bulk done = bulk(ctx, TRANSITIONS.get("open"));
        ctx.json(new BulkOpenResult(done.changed().size(), done.refused(), done.changed()));
    }

    /** What a bulk settle did: how many it settled (or left PENDING) and refused, and every claim it changed. */
    public record BulkSettleResult(int settled, int refused, List<Claim> claims, int lastBatch) {
    }

    /**
     * POST /api/sheets/{id}/claims-settle — settle the selected claims, all or nothing, by the
     * signed-in user. If any selected claim cannot be settled (any refusal a single settle would
     * give; a clerk's settle leaving it PENDING is not one), none is settled, every one counts as
     * refused and nothing is written. Otherwise each is settled by the rules of settling one, in list
     * order (people in list order, newest claim first within a person), each writing its own
     * records, all in one transaction; the bulk is a batch, taking the sheet's next batch number,
     * which each claim keeps, and after the claims' lines a BATCH_SETTLED line is written. It answers
     * with the sheet's last batch number.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<Long> selected = selectedIds(ctx);
        Transition t = TRANSITIONS.get("settle");
        List<Claim> changed = new ArrayList<>();
        int refused = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            boolean refuseAll = SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.of(ctx) != null;
            if (!refuseAll && !selected.isEmpty()) {
                Rollup.lockSheet(c, sheet);
                List<Long> ordered = inListOrder(c, sheet, selected);
                Batch batch = new Batch();
                List<String> lines = new ArrayList<>();
                try {
                    if (ordered.size() != selected.size()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    for (long id : ordered) {
                        changed.add(changeIn(c, sheet, user, id, t, null, null, batch, lines));
                    }
                } catch (io.javalin.http.HttpResponseException refusal) {
                    refuseAll = true;
                }
                if (refuseAll) {
                    c.rollback();
                    changed.clear();
                } else {
                    lines.add(Audit.entry("BATCH_SETTLED", sheet, user, "batch=" + batch.number,
                            "count=" + batch.count, "total=" + batch.total.setScale(2, RoundingMode.HALF_UP).toPlainString()));
                    Audit.commitAndRecord(c, lines);
                }
            } else {
                c.rollback();
            }
            if (refuseAll) {
                refused = selected.size();
            }
            int last = lastBatch(c, sheet);
            c.commit();
            ctx.json(new BulkSettleResult(changed.size(), refused, changed, last));
        }
    }

    /** Body of POST /api/sheets/{id}/claims-void: the ids of the claims selected and the void reason (blank: none). */
    public record BulkVoidRequest(List<Long> ids, String reason) {
    }

    /** What a bulk void did: how many it voided and refused, and every claim it voided. */
    public record BulkVoidResult(int voided, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-void — void each selected claim in list order (people in list
     * order, newest claim first within a person) exactly as the row's void does, each in its own
     * transaction with its own CLAIM_VOIDED and rollup records; each refused is left as it is.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        BulkVoidRequest body = ctx.bodyAsClass(BulkVoidRequest.class);
        String reason = body == null || body.reason() == null || body.reason().isBlank() ? null : body.reason().strip();
        Bulk done = bulk(ctx, TRANSITIONS.get("void"), null, body == null ? null : body.ids(), reason);
        ctx.json(new BulkVoidResult(done.changed().size(), done.refused(), done.changed()));
    }

    /** The distinct claim ids a bulk request selects. */
    private static List<Long> selectedIds(Context ctx) {
        BulkOpenRequest body = ctx.bodyAsClass(BulkOpenRequest.class);
        java.util.Set<Long> selected = new java.util.LinkedHashSet<>();
        if (body != null && body.ids() != null) {
            for (Long id : body.ids()) {
                if (id != null) {
                    selected.add(id);
                }
            }
        }
        return new ArrayList<>(selected);
    }

    /** The given claims that are on the sheet, in list order. */
    private static List<Long> inListOrder(Connection c, String sheet, java.util.Collection<Long> ids) throws SQLException {
        java.util.Set<Long> wanted = new java.util.HashSet<>(ids);
        List<Long> ordered = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.id FROM claim k JOIN person p ON p.id = k.person_id WHERE k.sheet_id = ? "
                    + "ORDER BY p.list_pos, p.id, k.list_seq DESC")) {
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

    /** The outcome of one bulk status change: the claims changed and how many were refused. */
    private record Bulk(List<Claim> changed, int refused) {
    }

    /**
     * Applies one status change to each selected claim in list order, each in its own transaction
     * as if made by itself; a claim the change is refused for is left as it is.
     */
    private static Bulk bulk(Context ctx, Transition t) throws SQLException {
        return bulk(ctx, t, null);
    }

    /** As {@link #bulk(Context, Transition)}, each change made as part of the given batch (null: none). */
    private static Bulk bulk(Context ctx, Transition t, Batch batch) throws SQLException {
        BulkOpenRequest body = ctx.bodyAsClass(BulkOpenRequest.class);
        return bulk(ctx, t, batch, body == null ? null : body.ids(), null);
    }

    /** As {@link #bulk(Context, Transition, Batch)} for the given ids, each void made with {@code voidReason}. */
    private static Bulk bulk(Context ctx, Transition t, Batch batch, List<Long> ids, String voidReason) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        java.util.Set<Long> selected = new java.util.HashSet<>();
        if (ids != null) {
            for (Long id : ids) {
                if (id != null) {
                    selected.add(id);
                }
            }
        }
        // The selected claims of this sheet, in list order; an id not on the sheet is refused.
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT k.id FROM claim k JOIN person p ON p.id = k.person_id WHERE k.sheet_id = ? "
                    + "ORDER BY p.list_pos, p.id, k.list_seq DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (selected.contains(rs.getLong(1))) {
                        ordered.add(rs.getLong(1));
                    }
                }
            }
        }
        List<Claim> changed = new ArrayList<>();
        // A viewer, anyone on an archived sheet, or a screen shown as of a date changes nothing: the bulk goes through with every selected claim refused.
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.of(ctx) != null) {
                return new Bulk(changed, selected.size());
            }
        }
        for (long id : ordered) {
            try {
                changed.add(change(sheet, user, id, t, null, voidReason, batch));
            } catch (io.javalin.http.HttpResponseException refused) {
                // left as it is
            }
        }
        return new Bulk(changed, selected.size() - changed.size());
    }

    /**
     * Makes one status change in its own transaction, with its own audit records; a change that is
     * not allowed is refused (an HTTP response exception) and writes nothing.
     */
    private static Claim change(String sheet, String user, long id, Transition t, String reason,
            String voidReason) throws SQLException {
        return change(sheet, user, id, t, reason, voidReason, null);
    }

    /**
     * Makes one status change as {@link #change(String, String, long, Transition, String, String)}
     * does; a settle that goes through as part of a bulk settle's batch (null: none) is marked with
     * the batch's number.
     */
    private static Claim change(String sheet, String user, long id, Transition t, String reason,
            String voidReason, Batch batch) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            List<String> lines = new ArrayList<>();
            Claim changed = changeIn(c, sheet, user, id, t, reason, voidReason, batch, lines);
            Audit.commitAndRecord(c, lines);
            return changed;
        }
    }

    /**
     * Makes one status change in the caller's transaction (on a sheet it has locked) without
     * committing it, adding its audit records to {@code lines}; a change that is not allowed is
     * refused (an HTTP response exception, the transaction rolled back). A settle made as part of a
     * bulk settle's batch (null: none) is marked with the batch's number, taking the sheet's next
     * one with the first claim it settles.
     */
    private static Claim changeIn(Connection c, String sheet, String user, long id, Transition t, String reason,
            String voidReason, Batch batch, List<String> lines) throws SQLException {
        return changeIn(c, sheet, user, id, t, reason, voidReason, batch, lines, null, false);
    }

    /**
     * Opens a claim as the open button would, in the caller's transaction (on a sheet it has locked)
     * without committing it, adding its audit records to {@code lines}; its rollup lines measure the
     * change from {@code before}. A refusal is an HTTP response exception (the transaction rolled back).
     */
    static Claim openIn(Connection c, String sheet, String user, long id, Rollup.Snapshot before,
            List<String> lines) throws SQLException {
        return changeIn(c, sheet, user, id, TRANSITIONS.get("open"), null, null, null, lines, before, false);
    }

    /**
     * As {@link #changeIn(Connection, String, String, long, Transition, String, String, Batch, List)}, the
     * rollup measured from {@code since} (null: from now). When {@code judged}, the four-eyes rules and
     * the proof rule have already been judged on another claim (a part-settle's original) and are not
     * applied to this one.
     */
    private static Claim changeIn(Connection c, String sheet, String user, long id, Transition t, String reason,
            String voidReason, Batch batch, List<String> lines, Rollup.Snapshot since, boolean judged) throws SQLException {
        return changeIn(c, sheet, user, id, t, reason, voidReason, batch, lines, since, judged, null);
    }

    /**
     * As {@link #changeIn(Connection, String, String, long, Transition, String, String, Batch, List,
     * Rollup.Snapshot, boolean)}; a settle as of a date ({@code asOf}, null: none) freezes the claim's
     * due as it stood at the end of that date, and its audit line ends with on=the date.
     */
    private static Claim changeIn(Connection c, String sheet, String user, long id, Transition t, String reason,
            String voidReason, Batch batch, List<String> lines, Rollup.Snapshot since, boolean judged,
            AsOfSettle asOf) throws SQLException {
        if (asOf != null && !t.event().equals("CLAIM_SETTLED")) {
            asOf = null;
        }
        {
            Rollup.Snapshot before = since != null ? since : Rollup.take(c, sheet);
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            if (!t.from().contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be changed to " + t.to());
            }
            // A deleted claim is restored only on the same sheet-today it was deleted.
            if (t.event().equals("CLAIM_RESTORED")) {
                LocalDate deletedOn = ClaimLog.lastOn(c, id, "DELETED");
                if (deletedOn == null || !deletedOn.equals(SheetController.today(c, sheet))) {
                    c.rollback();
                    throw new ConflictResponse("A deleted claim can be restored only on the day it was deleted");
                }
                // A restored correction may not exceed what remains of the claim it corrects.
                if (claim.corrects() != null && new BigDecimal(claim.amount()).signum() < 0) {
                    refuseIfNotCorrecting(c, sheet, claim.personId(), new Valid(new BigDecimal(claim.amount()),
                            null, claim.note(), claim.corrects(), claim.ref(), List.of()), id);
                }
            }
            // A deferred claim cannot be settled until the sheet's today reaches its deferred-until date.
            if (t.to().equals("SETTLED") && Rollup.deferred(claim, SheetController.today(c, sheet))) {
                c.rollback();
                throw new ConflictResponse("This claim is deferred until " + claim.deferredUntil());
            }
            // The permission matrix decides which roles may open, settle or void a claim.
            String action = t.event().equals("CLAIM_OPENED") ? "open"
                    : t.event().equals("CLAIM_SETTLED") ? "settle"
                    : t.event().equals("CLAIM_VOIDED") ? "void" : null;
            if (action != null && !SettingsController.allowed(c, sheet, user, action)) {
                c.rollback();
                throw new ForbiddenResponse("Your role may not " + action + " a claim");
            }
            // Only a steward voids a SETTLED claim, and only within VOID_SETTLED_DAYS of its settlement.
            boolean voidingSettled = claim.status().equals("SETTLED") && t.to().equals("VOID");
            if (voidingSettled) {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    c.rollback();
                    throw new ForbiddenResponse("Only a steward can void a settled claim");
                }
                LocalDate settledOn = ClaimLog.lastOn(c, id, "SETTLED");
                LocalDate today = SheetController.today(c, sheet);
                if (settledOn == null || today.isAfter(settledOn.plusDays(VOID_SETTLED_DAYS))) {
                    c.rollback();
                    throw new ConflictResponse("A settled claim can be voided only within " + VOID_SETTLED_DAYS
                            + " days of its settlement");
                }
            }
            // While the sheet has void reasons, a void needs one of them; without any, none is kept.
            if (t.to().equals("VOID")) {
                List<String> reasons = VoidReasonController.reasons(c, sheet);
                if (reasons.isEmpty()) {
                    voidReason = null;
                } else if (voidReason == null) {
                    c.rollback();
                    throw new BadRequestResponse("Choose a reason to void this claim");
                } else if (!reasons.contains(voidReason)) {
                    c.rollback();
                    throw new BadRequestResponse(voidReason + " is not a void reason on this sheet");
                }
            } else {
                voidReason = null;
            }
            boolean approving = t.event().equals("CLAIM_APPROVED");
            if (t.to().equals("SETTLED") && !judged) {
                refuseIfFourEyes(c, user, claim);
            }
            // Only a steward, or the person's approver, approves or rejects a pending claim.
            if (claim.status().equals("PENDING") && !t.to().equals("VOID")
                    && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))
                    && !PersonController.isApprover(c, sheet, user, claim.personId())) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward can approve or reject a pending claim");
            }
            boolean opening = t.event().equals("CLAIM_OPENED");
            // Only a steward reviews a REVIEW claim, which opens it.
            boolean reviewing = t.event().equals("CLAIM_REVIEWED");
            if (reviewing && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward can review a claim");
            }
            // A period with a cap takes no more than that many OPEN or PENDING claims of a person.
            // While a flag on the person is in force, only a steward opens a claim of theirs.
            if (opening) {
                PersonController.refuseIfFlagged(c, sheet, user, claim.personId());
                // The sheet's maximum of open claims: no more than that many OPEN or PENDING per person.
                SettingsController.refuseIfMaxOpen(c, sheet, claim.personId());
            }
            if (opening || reviewing) {
                PeriodController.refuseIfCapped(c, sheet, claim.personId(), LocalDate.parse(claim.dueBy()));
            }
            // A claim whose due is above the note threshold in force on its date cannot be opened
            // while its note is empty.
            if (opening && (claim.note() == null || claim.note().isBlank())) {
                LocalDate date = LocalDate.parse(claim.date());
                BigDecimal threshold = DatedSettings.of(c, sheet).noteThresholdOn(date);
                if (threshold != null) {
                    BigDecimal figure = Rollup.boundByStatement(claim) && claim.statedDue() != null
                            ? new BigDecimal(claim.statedDue())
                            : dueNow(c, sheet, claim.personId(), claim.id(), new BigDecimal(claim.amount()), date,
                                    Rounding.of(c, sheet).modeOf(claim));
                    BigDecimal due = Late.of(c, sheet).liveDue(claim, figure);
                    if (due != null && due.compareTo(threshold) > 0) {
                        c.rollback();
                        throw new ConflictResponse("A claim due above the note threshold ("
                                + threshold.toPlainString() + ") needs a note before it is opened");
                    }
                }
            }
            // A claim whose due is above the review threshold in force on its date goes to REVIEW
            // when opened, without a number, until a steward reviews it.
            boolean toReview = opening && overReviewThreshold(c, sheet, claim);
            String openedBy = opening ? user : claim.openedBy();
            // A claim is numbered when it is settled or approved (see nextNumber, below); opening,
            // reviewing and a clerk's settle into PENDING give no number. A void keeps the number a
            // settled claim has (a number is never reused). The audit line carries the number the claim has.
            String number = claim.number();
            // A settle (or a reject) sets the claim's batch afresh: the bulk settle's batch it is made in
            // (which takes the sheet's next batch number with the first claim it settles), else none.
            boolean rebatch = t.event().equals("CLAIM_SETTLED") || t.event().equals("CLAIM_REJECTED");
            // Settling (or approving) fixes the claim's due: the figure as it shows now — the one its
            // statement bound it to, else its amount at its person's grade's
            // rate in force on the claim's date — plus the late charge on it now. Later rate, late
            // percent and today changes leave it be.
            String event = toReview ? CLAIM_REVIEW : reviewing ? "CLAIM_OPENED" : t.event();
            String to = toReview ? "REVIEW" : t.to();
            BigDecimal settledDue = claim.settledDue() == null ? null : new BigDecimal(claim.settledDue());
            if (to.equals("SETTLED")) {
                BigDecimal figure = Rollup.boundByStatement(claim) && claim.statedDue() != null
                        ? new BigDecimal(claim.statedDue())
                        : dueNow(c, sheet, claim.personId(), claim.id(), new BigDecimal(claim.amount()),
                                LocalDate.parse(claim.date()), Rounding.of(c, sheet).modeOf(claim));
                settledDue = asOf != null ? asOf.due() : Late.of(c, sheet).liveDue(claim, figure);
                // The proof rule is decided before the clerk limit.
                if (!judged) {
                    refuseIfUnproved(c, sheet, claim, settledDue);
                }
                // A clerk settling above the clerk limit leaves the claim PENDING a steward's approval.
                if (!approving && SettingsController.overClerkLimit(c, sheet, user, claim, settledDue)) {
                    event = CLAIM_PENDING;
                    to = "PENDING";
                    settledDue = null;
                }
            }
            if (to.equals("SETTLED") && number == null) {
                number = nextNumber(c, sheet, LocalDate.parse(claim.dueBy()));
            }
            String newNumber = number;
            Integer newBatch = rebatch ? null : claim.batch();
            Integer batchTaken = null;
            if (rebatch && batch != null) {
                batchTaken = batch.number == null ? nextBatch(c, sheet) : null;
                newBatch = batchTaken != null ? batchTaken : batch.number;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET status = ?, number = ?, settled_due = ?, opened_by = ?, "
                            + "void_reason = CASE WHEN ? THEN ? ELSE void_reason END, "
                            + "batch = CASE WHEN ? THEN ? ELSE batch END "
                            + "WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setString(1, to);
                ps.setString(2, newNumber);
                ps.setBigDecimal(3, settledDue);
                ps.setString(4, openedBy);
                ps.setBoolean(5, to.equals("VOID"));
                ps.setString(6, voidReason);
                ps.setBoolean(7, rebatch);
                ps.setObject(8, newBatch, java.sql.Types.INTEGER);
                ps.setLong(9, id);
                ps.setString(10, sheet);
                ps.setString(11, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's status changed meanwhile");
                }
            }
            ClaimLog.append(c, sheet, id, user);
            if (reviewing) {
                lines.add(auditEntry(t.event(), sheet, user, personName(c, sheet, claim.personId()),
                        new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), null));
            }
            String entry = auditEntry(event, sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), number);
            if (to.equals("SETTLED")) {
                entry += " due=" + (settledDue == null ? "n/a" : settledDue.toPlainString());
            }
            if (reason != null) {
                entry += " reason=" + reason;
            }
            if (asOf != null && event.equals("CLAIM_SETTLED")) {
                entry += " on=" + asOf.on();
            }
            if (voidingSettled) {
                entry += " reversed=" + (settledDue == null ? "n/a" : settledDue.toPlainString());
            }
            if (voidReason != null) {
                entry += " reason=" + voidReason;
            }
            List<String> more = new ArrayList<>();
            if (to.equals("SETTLED")) {
                more.addAll(WatchController.notifyLines(c, sheet, user, claim.personId(),
                        personName(c, sheet, claim.personId()), number));
            }
            more.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            lines.add(entry);
            lines.addAll(more);
            if (batchTaken != null) {
                batch.number = batchTaken;
            }
            if (batch != null) {
                batch.count++;
                if (to.equals("SETTLED") && settledDue != null) {
                    batch.total = batch.total.add(settledDue);
                }
            }
            return new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(), to,
                    newNumber, plain(settledDue), openedBy, claim.stated(), claim.statedDue(), claim.corrects(),
                    claim.dueBy(), ClaimLog.of(c, id), claim.deferredUntil(), claim.proofs(), claim.splitFrom()).late(claim.lateEntry()).withReminded(claim.reminded()).withRef(claim.ref()).withTags(claim.tags()).withEditedBy(claim.editedBy()).withBatch(newBatch).withLines(claim.lines()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs()).withHeld(claim.held()).withShares(claim.shares()).withReviewAssigned(claim.reviewAssigned());
        }
    }

    /** Four eyes: whoever opened a claim, or last edited it (through the claim form or the row's amount entry), may not settle or approve it. */
    private static void refuseIfFourEyes(Connection c, String user, Claim claim) throws SQLException {
        if (user.equals(claim.openedBy())) {
            c.rollback();
            throw new ForbiddenResponse("The user who opened a claim cannot settle it");
        }
        if (user.equals(claim.editedBy())) {
            c.rollback();
            throw new ForbiddenResponse("The user who last edited a claim cannot settle it");
        }
    }

    /** The due a settle of the claim would fix now: its bound or rated figure plus the late charge on it now. */
    private static BigDecimal settleDue(Connection c, String sheet, Claim claim) throws SQLException {
        BigDecimal figure = Rollup.boundByStatement(claim) && claim.statedDue() != null
                ? new BigDecimal(claim.statedDue())
                : dueNow(c, sheet, claim.personId(), claim.id(), new BigDecimal(claim.amount()),
                        LocalDate.parse(claim.date()), Rounding.of(c, sheet).modeOf(claim));
        return Late.of(c, sheet).liveDue(claim, figure);
    }

    /**
     * A claim whose due is above the proof threshold in force on its date (its person's grade's then
     * when one is set, else the sheet's) needs a proof before it is settled or approved — while the
     * sheet's proof kinds are set, a proof of each kind listed.
     */
    private static void refuseIfUnproved(Connection c, String sheet, Claim claim, BigDecimal due) throws SQLException {
        List<String> kinds = SettingsController.proofKinds(c, sheet);
        boolean missing = kinds.isEmpty() ? claim.proofs() == 0
                : kinds.stream().anyMatch(k -> claim.proofsOf(k) == 0);
        if (missing && due != null) {
            BigDecimal threshold = DatedSettings.of(c, sheet).proofThresholdOf(
                    Late.of(c, sheet).gradeOf(claim), LocalDate.parse(claim.date()));
            if (threshold != null && due.compareTo(threshold) > 0) {
                c.rollback();
                throw new ConflictResponse("A claim due above the proof threshold (" + threshold.toPlainString()
                        + ") needs " + (kinds.isEmpty() ? "a proof" : "a proof of each kind: " + String.join(", ", kinds))
                        + " before it is settled or approved");
            }
        }
    }

    /** The batch a bulk settle makes: its number, taken with the first claim it settles (null until then). */
    private static final class Batch {
        Integer number;
        /** How many claims the batch settled (one left PENDING counts). */
        int count;
        /** The frozen figures of the claims the batch left SETTLED, added up. */
        BigDecimal total = BigDecimal.ZERO;
    }

    /** Takes the sheet's next bulk settle batch number (1, 2, ...), in the caller's transaction. */
    private static int nextBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET last_batch = last_batch + 1 WHERE id = ?")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
        return lastBatch(c, sheet);
    }

    /** The number of the sheet's last bulk settle batch; 0 when there has been none. */
    static int lastBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT last_batch FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/resettle — a steward re-settles a SETTLED claim: it is
     * frozen again at the figure it would have today as an open claim bound by no statement (today's
     * rates, grades and floor, plus the late charge on it now). Its status log gains a SETTLED line.
     * Anyone but a steward, any other status, or a claim dated in a closed period is refused and
     * writes nothing.
     */
    public static void resettle(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward can re-settle a claim");
            }
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            if (!claim.status().equals("SETTLED")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be re-settled; only a SETTLED one can");
            }
            LocalDate date = LocalDate.parse(claim.date());
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            // The claim as if it were open and bound by no statement.
            Claim asOpen = new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(), "OPEN",
                    claim.number(), null, claim.openedBy(), false, null, claim.corrects(), claim.dueBy(), List.of(), null, claim.proofs(), claim.splitFrom()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs()).withHeld(claim.held()).withShares(claim.shares()).withReviewAssigned(claim.reviewAssigned());
            BigDecimal figure = dueNow(c, sheet, claim.personId(), claim.id(), new BigDecimal(claim.amount()), date,
                    Rounding.of(c, sheet).modeOf(asOpen));
            BigDecimal settledDue = Late.of(c, sheet).liveDue(asOpen, figure);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET settled_due = ? WHERE id = ? AND sheet_id = ? AND status = 'SETTLED'")) {
                ps.setBigDecimal(1, settledDue);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's status changed meanwhile");
                }
            }
            ClaimLog.append(c, sheet, id, user);
            String entry = auditEntry("CLAIM_RESETTLED", sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), date, claim.number())
                    + " old=" + (claim.settledDue() == null ? "n/a" : claim.settledDue())
                    + " new=" + (settledDue == null ? "n/a" : settledDue.toPlainString());
            List<String> more = new ArrayList<>(WatchController.notifyLines(c, sheet, user, claim.personId(),
                    personName(c, sheet, claim.personId()), claim.number()));
            more.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            Audit.commitAndRecord(c, entry, more);
            ctx.json(new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(),
                    claim.status(), claim.number(), plain(settledDue), claim.openedBy(), claim.stated(),
                    claim.statedDue(), claim.corrects(), claim.dueBy(), ClaimLog.of(c, id), claim.deferredUntil(), claim.proofs(), claim.splitFrom()).late(claim.lateEntry()).withReminded(claim.reminded()).withRef(claim.ref()).withTags(claim.tags()).withEditedBy(claim.editedBy()).withBatch(claim.batch()).withLines(claim.lines()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs()).withHeld(claim.held()).withShares(claim.shares()).withReviewAssigned(claim.reviewAssigned()));
        }
    }

    /** Body of POST .../claims/{claimId}/redate: the claim's new date (YYYY-MM-DD). */
    public record RedateRequest(String date) {
    }

    /** The statuses a claim may be re-dated from. */
    private static final List<String> REDATABLE = List.of("OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/redate — a steward moves an OPEN or PENDING claim to a
     * new date. Its due-by stays as it was fixed and a figure a statement bound it to stays bound;
     * so its period (that of its due-by) and its number stay too. Anyone but a steward, any other
     * status, a claim whose due-by is in a closed period or a new date after the person's
     * retirement is refused and writes nothing.
     */
    public static void redate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        RedateRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RedateRequest.class);
        if (body == null || body.date() == null || body.date().isBlank()) {
            throw new BadRequestResponse("A new date for the claim is required");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(body.date().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A date is YYYY-MM-DD");
        }
        ctx.json(redate(sheet, user, id, date));
    }

    /**
     * Re-date one claim by the rules of {@link #redate(Context)}, in its own transaction with its own
     * records; a refusal is thrown as the HTTP response it answers with and writes nothing.
     */
    private static Claim redate(String sheet, String user, long id, LocalDate date) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward can re-date a claim");
            }
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            if (!REDATABLE.contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be re-dated; only an OPEN or PENDING one can");
            }
            LocalDate old = LocalDate.parse(claim.date());
            // Its period is that of its due-by, which a re-date leaves as it is: so is its number.
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            PersonController.refuseIfRetired(c, sheet, claim.personId(), date);
            String number = claim.number();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET claim_date = ?, number = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, number);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.setString(5, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's status changed meanwhile");
                }
            }
            String entry = auditEntry("CLAIM_REDATED", sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), date, number) + " old=" + old + " new=" + date;
            Audit.commitAndRecord(c, entry, Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            return new Claim(claim.id(), claim.personId(), claim.amount(), date.toString(), claim.note(),
                    claim.status(), number, claim.settledDue(), claim.openedBy(), claim.stated(),
                    claim.statedDue(), claim.corrects(), claim.dueBy(), ClaimLog.of(c, id), claim.deferredUntil(),
                    claim.proofs(), claim.splitFrom()).late(claim.lateEntry()).withReminded(claim.reminded()).withRef(claim.ref()).withTags(claim.tags()).withEditedBy(claim.editedBy()).withBatch(claim.batch()).withLines(claim.lines()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs()).withHeld(claim.held()).withShares(claim.shares()).withReviewAssigned(claim.reviewAssigned());
        }
    }

    /** Body of POST .../claims/{claimId}/review-assign: the user to assign the REVIEW claim to. */
    public record AssignReviewRequest(String user) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/review-assign — a steward (or a user the steward role is
     * delegated to) assigns a REVIEW claim to a user: REVIEW_ASSIGNED naming the claim, ending
     * {@code user=<user>}. A blank user (or one with spaces), a claim in any other status, or anyone
     * but a steward is refused and writes nothing. The assignment stays on the claim once reviewed.
     */
    public static void assignReview(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        AssignReviewRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(AssignReviewRequest.class);
        String assignee = body == null || body.user() == null ? "" : body.user().trim();
        if (assignee.isEmpty() || assignee.length() > 200 || assignee.contains(" ")) {
            throw new BadRequestResponse("A user name is required, without spaces");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward can assign a claim's review");
            }
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            if (!"REVIEW".equals(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be assigned for review; only a REVIEW one can");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET review_assigned = ? WHERE id = ? AND sheet_id = ? AND status = 'REVIEW'")) {
                ps.setString(1, assignee);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's status changed meanwhile");
                }
            }
            String entry = auditEntry("REVIEW_ASSIGNED", sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number()) + " user=" + assignee;
            Audit.commitAndRecord(c, entry);
            ctx.json(claim.withLog(ClaimLog.of(c, id)).withReviewAssigned(assignee));
        }
    }

    /** Body of POST .../claims/{claimId}/due-by: the claim's new due-by (YYYY-MM-DD). */
    public record DueByRequest(String dueBy) {
    }

    /** The statuses a claim's due-by may be set directly from. */
    private static final List<String> DUE_BY_SETTABLE = List.of("DRAFT", "OPEN", "PENDING");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/due-by — a steward sets a DRAFT, OPEN or PENDING claim's
     * due-by directly: CLAIM_DUE_BY_SET naming the claim, ending {@code old=<old due-by> new=<new>}.
     * A due-by set this way stays as set (a holiday added later does not move it); overdue, the late
     * charge, grace and the claim's period follow it. Anyone but a steward, any other status, or an
     * old or new due-by in a closed period is refused and writes nothing.
     */
    public static void setDueBy(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        DueByRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(DueByRequest.class);
        if (body == null || body.dueBy() == null || body.dueBy().isBlank()) {
            throw new BadRequestResponse("A due-by date for the claim is required");
        }
        LocalDate dueBy;
        try {
            dueBy = LocalDate.parse(body.dueBy().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A date is YYYY-MM-DD");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward can set a claim's due-by");
            }
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            if (!DUE_BY_SETTABLE.contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status()
                        + " claim's due-by cannot be set; only a DRAFT, OPEN or PENDING one's can");
            }
            LocalDate old = LocalDate.parse(claim.dueBy());
            PeriodController.refuseIfClosed(c, sheet, old);
            PeriodController.refuseIfClosed(c, sheet, dueBy);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setDate(1, Date.valueOf(dueBy));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setString(4, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's status changed meanwhile");
                }
            }
            String entry = auditEntry("CLAIM_DUE_BY_SET", sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number())
                    + " old=" + old + " new=" + dueBy;
            Claim now = claimById(c, sheet, id);
            Audit.commitAndRecord(c, entry, Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(now);
        }
    }

    /** Body of POST /api/sheets/{id}/claims-redate: the ids of the claims selected and their new date. */
    public record BulkRedateRequest(List<Long> ids, String date) {
    }

    /** What a bulk re-date did: how many it re-dated and refused, and every claim it re-dated, as it now is. */
    public record BulkRedateResult(int redated, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/sheets/{id}/claims-redate — re-date each selected claim by the rules of re-dating
     * one, in list order (people in list order, newest claim first within a person), each in its
     * own transaction with its own records; each that cannot be re-dated is left as it is and
     * counted as refused.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        BulkRedateRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkRedateRequest.class);
        if (body == null) {
            throw new BadRequestResponse("The claims to re-date are required");
        }
        LocalDate date = null;
        if (body.date() != null && !body.date().isBlank()) {
            try {
                date = LocalDate.parse(body.date().trim());
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A date is YYYY-MM-DD");
            }
        }
        java.util.Set<Long> selected = new java.util.HashSet<>();
        if (body.ids() != null) {
            for (Long id : body.ids()) {
                if (id != null) {
                    selected.add(id);
                }
            }
        }
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            if (date == null) {
                date = SheetController.today(c, sheet); // a blank date is the sheet's today
            }
            // A viewer, anyone on an archived sheet, or a screen shown as of a date re-dates nothing.
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.of(ctx) != null) {
                ctx.json(new BulkRedateResult(0, selected.size(), List.of()));
                return;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT k.id FROM claim k JOIN person p ON p.id = k.person_id WHERE k.sheet_id = ? "
                    + "ORDER BY p.list_pos, p.id, k.list_seq DESC")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (selected.contains(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
        }
        List<Claim> redated = new ArrayList<>();
        LocalDate to = date;
        for (long id : ordered) {
            try {
                redated.add(redate(sheet, user, id, to));
            } catch (io.javalin.http.HttpResponseException refused) {
                // left as it is
            }
        }
        ctx.json(new BulkRedateResult(redated.size(), selected.size() - redated.size(), redated));
    }

    /** A proof's kind: a receipt (the kind of a proof added without one chosen). */
    static final String RECEIPT = "receipt";

    /** A proof's kind: a photo. */
    static final String PHOTO = "photo";

    /** The kinds a proof can be. */
    static final List<String> PROOF_KINDS = List.of(RECEIPT, PHOTO);

    /** Body of POST .../claims/{claimId}/proof: the proof's kind (blank or absent: none chosen, a receipt). */
    public record ProofRequest(String kind) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/proof — raise the claim's proofs count by one, a proof of
     * the kind chosen (receipt or photo; a receipt when none is chosen). A SETTLED or VOID claim, one
     * dated in a closed period, or an unknown kind is refused and writes nothing.
     */
    public static void addProof(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        ProofRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ProofRequest.class);
        String kind = body == null || body.kind() == null || body.kind().isBlank() ? null : body.kind().trim();
        if (kind != null && !PROOF_KINDS.contains(kind)) {
            throw new BadRequestResponse("A proof is a receipt or a photo");
        }
        int photos = PHOTO.equals(kind) ? 1 : 0;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            LocalDate date = LocalDate.parse(claim.date());
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            if (claim.status().equals("SETTLED") || claim.status().equals("VOID")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot take a proof");
            }
            int proofs = claim.proofs() + 1;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET proofs = ?, proof_photos = proof_photos + ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setInt(1, proofs);
                ps.setInt(2, photos);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.setString(5, claim.status());
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's status changed meanwhile");
                }
            }
            String entry = auditEntry("CLAIM_PROOF_ADDED", sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), date, claim.number()) + " proofs=" + proofs
                    + (kind == null ? "" : " kind=" + kind);
            Audit.commitAndRecord(c, entry, Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(),
                    claim.status(), claim.number(), claim.settledDue(), claim.openedBy(), claim.stated(),
                    claim.statedDue(), claim.corrects(), claim.dueBy(), ClaimLog.of(c, id), claim.deferredUntil(),
                    proofs, claim.splitFrom()).late(claim.lateEntry()).withReminded(claim.reminded()).withRef(claim.ref()).withTags(claim.tags()).withEditedBy(claim.editedBy()).withBatch(claim.batch()).withLines(claim.lines()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs() + photos).withHeld(claim.held()).withShares(claim.shares()).withReviewAssigned(claim.reviewAssigned()));
        }
    }

    /** Body of POST .../claims/{claimId}/defer: the date (YYYY-MM-DD) the claim is deferred until. */
    public record DeferRequest(String until) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/defer — defer an OPEN claim until a date after the
     * sheet's today (see {@link Rollup#deferred}). A claim that is not OPEN, a date not after today
     * or a claim dated in a closed period is refused and writes nothing.
     */
    public static void defer(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        DeferRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(DeferRequest.class);
        if (body == null || body.until() == null || body.until().isBlank()) {
            throw new BadRequestResponse("A date to defer the claim until is required");
        }
        LocalDate until;
        try {
            until = LocalDate.parse(body.until().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A date is YYYY-MM-DD");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            LocalDate date = LocalDate.parse(claim.date());
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            if (!claim.status().equals("OPEN")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be deferred; only an OPEN one can");
            }
            if (!until.isAfter(SheetController.today(c, sheet))) {
                c.rollback();
                throw new BadRequestResponse("A claim is deferred to a date after the sheet's today");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET deferred_until = ? WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                ps.setDate(1, Date.valueOf(until));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's status changed meanwhile");
                }
            }
            String entry = auditEntry("CLAIM_DEFERRED", sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), date, claim.number()) + " until=" + until;
            Audit.commitAndRecord(c, entry, Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(),
                    claim.status(), claim.number(), claim.settledDue(), claim.openedBy(), claim.stated(),
                    claim.statedDue(), claim.corrects(), claim.dueBy(), ClaimLog.of(c, id), until.toString(), claim.proofs(), claim.splitFrom()).late(claim.lateEntry()).withReminded(claim.reminded()).withRef(claim.ref()).withTags(claim.tags()).withEditedBy(claim.editedBy()).withBatch(claim.batch()).withLines(claim.lines()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs()).withHeld(claim.held()).withShares(claim.shares()).withReviewAssigned(claim.reviewAssigned()));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/remind — remind an OPEN or PENDING claim: write REMIND
     * naming the claim and mark the claim reminded on the sheet's today. A claim already reminded on
     * the sheet's today, or a claim in any other status, is refused and writes nothing.
     */
    public static void remind(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            if (!claim.status().equals("OPEN") && !claim.status().equals("PENDING")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be reminded; only an OPEN or PENDING one can");
            }
            LocalDate today = SheetController.today(c, sheet);
            if (today.toString().equals(claim.reminded())) {
                c.rollback();
                throw new ConflictResponse("This claim was already reminded today");
            }
            boolean escalate = false;
            Integer gap = SettingsController.escalateAfter(c, sheet);
            if (gap != null && claim.reminded() != null && !alreadyEscalated(c, sheet, id)
                    && !LocalDate.parse(claim.reminded()).plusDays(gap).isAfter(today)) {
                escalate = true;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET reminded = ?, escalated = escalated OR ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setBoolean(2, escalate);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            String person = personName(c, sheet, claim.personId());
            String entry = auditEntry("REMIND", sheet, user, person,
                    new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number());
            if (escalate) {
                Audit.commitAndRecord(c, entry, List.of(auditEntry("ESCALATE", sheet, user, person,
                        new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number())));
            } else {
                Audit.commitAndRecord(c, entry);
            }
            ctx.json(claim.withLog(ClaimLog.of(c, id)).withReminded(today.toString()));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/waive — a steward waives an OPEN or PENDING claim's late
     * charge: write CLAIM_WAIVED naming the claim (and the rollup lines its figures move) and mark it
     * waived; from then on it bears no late charge, whatever its overdue state. Anyone else (403), a
     * claim in any other status or one already waived (409) is refused and writes nothing.
     */
    public static void waive(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward can waive a claim's late charge");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            if (!claim.status().equals("OPEN") && !claim.status().equals("PENDING")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim's late charge cannot be waived; only an OPEN or PENDING one's can");
            }
            if (claim.waived()) {
                c.rollback();
                throw new ConflictResponse("This claim's late charge is already waived");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET waived = TRUE WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            String entry = auditEntry("CLAIM_WAIVED", sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number());
            Audit.commitAndRecord(c, entry, Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(claim.withLog(ClaimLog.of(c, id)).withWaived(true));
        }
    }

    /** One holder of a share of a claim: the person (on the claim's sheet) and their share in percent (two decimals). */
    public record Share(long personId, String share) {
    }

    /** A claim's shares as stored ("<person id>=<share>" entries, comma separated), as a list (empty for none). */
    static List<Share> sharesOf(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        List<Share> shares = new ArrayList<>();
        for (String entry : text.split(",")) {
            int eq = entry.indexOf('=');
            shares.add(new Share(Long.parseLong(entry.substring(0, eq)), entry.substring(eq + 1)));
        }
        return List.copyOf(shares);
    }

    /** A claim's shares as stored; null for none. */
    static String shareText(List<Share> shares) {
        if (shares == null || shares.isEmpty()) {
            return null;
        }
        List<String> entries = new ArrayList<>();
        for (Share s : shares) {
            entries.add(s.personId() + "=" + s.share());
        }
        return String.join(",", entries);
    }

    /** Body of POST .../claims/{claimId}/shares: the person to share the claim with and their share percent. */
    public record ShareRequest(Long personId, String share) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/shares — share a claim with another person on the sheet at
     * a share percent (two decimals, more than 0.00): write CLAIM_SHARED naming the claim, ending with
     * {@code with=<person> share=<share>}. The claim's own person, a person already holding a share of it,
     * or shares totalling more than 100.00 are refused, as is a SETTLED, VOID or DELETED claim; a
     * refusal writes nothing.
     */
    public static void share(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        ShareRequest body = ctx.bodyAsClass(ShareRequest.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose the person to share the claim with");
        }
        String text = body.share() == null ? "" : body.share().trim();
        if (!text.matches("\\d+(\\.\\d{1,2})?")) {
            throw new BadRequestResponse("A share is a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0 || share.compareTo(new BigDecimal("100.00")) > 0) {
            throw new BadRequestResponse("A share is more than 0.00 and at most 100.00");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            String status = claim.status();
            if (status.equals("SETTLED") || status.equals("VOID") || status.equals("DELETED")) {
                c.rollback();
                throw new ConflictResponse("A " + status + " claim cannot be shared");
            }
            long holder = body.personId();
            if (holder == claim.personId()) {
                c.rollback();
                throw new ConflictResponse("A claim cannot be shared with its own person");
            }
            String holderName;
            try {
                holderName = personName(c, sheet, holder);
            } catch (NotFoundResponse e) {
                c.rollback();
                throw e;
            }
            BigDecimal total = share;
            for (Share s : claim.shares()) {
                if (s.personId() == holder) {
                    c.rollback();
                    throw new ConflictResponse(holderName + " already holds a share of this claim");
                }
                total = total.add(new BigDecimal(s.share()));
            }
            if (total.compareTo(new BigDecimal("100.00")) > 0) {
                c.rollback();
                throw new ConflictResponse("The shares of a claim cannot total more than 100.00");
            }
            List<Share> shares = new ArrayList<>(claim.shares());
            shares.add(new Share(holder, share.toPlainString()));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET shares = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, shareText(shares));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            String entry = auditEntry("CLAIM_SHARED", sheet, user, personName(c, sheet, claim.personId()),
                    new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number())
                    + " with=" + holderName + " share=" + share.toPlainString();
            Audit.commitAndRecord(c, entry, Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(claim.withLog(ClaimLog.of(c, id)).withShares(shares));
        }
    }

    /** Body of POST .../claims/{claimId}/hold: whether the claim is to be held (false: released). */
    public record HoldRequest(Boolean held) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/hold — hold or release an OPEN or PENDING claim: write
     * CLAIM_HELD or CLAIM_RELEASED naming the claim. A held claim still counts in every total, as a
     * held person's claims do. A claim in any other status, or
     * one already in the state asked for, is refused and writes nothing.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        HoldRequest body = ctx.bodyAsClass(HoldRequest.class);
        if (body == null || body.held() == null) {
            throw new BadRequestResponse("Say whether the claim is to be held or released");
        }
        boolean held = body.held();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = claimOf(rs);
                }
            }
            if (!claim.status().equals("OPEN") && !claim.status().equals("PENDING")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be held or released; only an OPEN or PENDING one can");
            }
            if (claim.held() == held) {
                c.rollback();
                throw new ConflictResponse(held ? "This claim is already held" : "This claim is not held");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET held = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBoolean(1, held);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            String entry = auditEntry(held ? "CLAIM_HELD" : "CLAIM_RELEASED", sheet, user,
                    personName(c, sheet, claim.personId()), new BigDecimal(claim.amount()),
                    LocalDate.parse(claim.date()), claim.number());
            Audit.commitAndRecord(c, entry, Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(claim.withLog(ClaimLog.of(c, id)).withHeld(held));
        }
    }

    /** Whether the claim has already been escalated (a claim escalates once ever). */
    private static boolean alreadyEscalated(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT escalated FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** Body of POST .../claims/{claimId}/split: the amount split off the claim. */
    public record SplitRequest(String amount) {
    }

    /** What a split did: the original as it is left, and the new claim split off it. */
    public record SplitResult(Claim original, Claim split) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/split — split an amount (more than 0.00 and less than the
     * claim's amount) off an OPEN claim. The claim keeps the rest and loses any figure a statement
     * bound it to; a new OPEN claim with the split-off amount, the same date and note, the next
     * number, opened by the signed-in user and due by the terms in force on the date, names the
     * original's number as split-from. A PENDING, deferred, settled or otherwise not-OPEN claim, one
     * dated in a closed period, or a user whose role may not open a claim is refused and writes nothing.
     */
    public static void split(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        BigDecimal part = partOf(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            List<String> lines = new ArrayList<>();
            SplitResult done = splitIn(c, sheet, user, id, part, lines);
            Audit.commitAndRecord(c, lines);
            ctx.status(201).json(done);
        }
    }

    /** The amount a split or a part-settle takes off a claim (more than 0.00, at most two decimals). */
    private static BigDecimal partOf(Context ctx) {
        SplitRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitRequest.class);
        if (body == null || body.amount() == null || body.amount().isBlank()) {
            throw new BadRequestResponse("An amount to split off is required");
        }
        String text = body.amount().trim();
        if (!AMOUNT.matcher(text).matches() || text.length() > 15) {
            throw new BadRequestResponse("An amount is a number with at most two decimals");
        }
        BigDecimal part = new BigDecimal(text).setScale(2);
        if (part.signum() <= 0) {
            throw new BadRequestResponse("The amount split off must be more than 0.00");
        }
        return part;
    }

    /**
     * Splits {@code part} off the OPEN claim as the split button does, in the caller's transaction (on
     * a sheet it has locked) without committing it, adding its audit records to {@code lines}. A
     * refusal is an HTTP response exception (the transaction rolled back).
     */
    static SplitResult splitIn(Connection c, String sheet, String user, long id, BigDecimal part,
            List<String> lines) throws SQLException {
        Rollup.Snapshot before = Rollup.take(c, sheet);
        Claim claim;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    c.rollback();
                    throw new NotFoundResponse("No such claim");
                }
                claim = claimOf(rs);
            }
        }
        LocalDate date = LocalDate.parse(claim.date());
        PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
        if (!claim.status().equals("OPEN")) {
            c.rollback();
            throw new ConflictResponse("A " + claim.status() + " claim cannot be split; only an OPEN one can");
        }
        if (Rollup.deferred(claim, SheetController.today(c, sheet))) {
            c.rollback();
            throw new ConflictResponse("A deferred claim cannot be split");
        }
        // The new claim is the user's to open.
        if (!SettingsController.allowed(c, sheet, user, "open")) {
            c.rollback();
            throw new ForbiddenResponse("Your role may not open a claim, so it may not split one");
        }
        BigDecimal amount = new BigDecimal(claim.amount());
        if (part.compareTo(amount) >= 0) {
            c.rollback();
            throw new BadRequestResponse("The amount split off must be less than the claim's amount");
        }
        BigDecimal rest = amount.subtract(part);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL "
                        + "WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
            ps.setBigDecimal(1, rest);
            ps.setLong(2, id);
            ps.setString(3, sheet);
            if (ps.executeUpdate() == 0) {
                c.rollback();
                throw new ConflictResponse("The claim's status changed meanwhile");
            }
        }
        int terms = terms(c, sheet, claim.personId(), date);
        LocalDate dueBy = HolidayController.businessDaysAfter(c, sheet, date, terms);
        // The part split off is OPEN, so it has no number until it is settled.
        String number = null;
        long newId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, number, opened_by, "
                        + "due_by, split_from, late_entry, tags, terms) VALUES (?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?)",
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
            // A split is judged by the original claim alone: the part split off is a late entry when it is.
            ps.setBoolean(10, claim.lateEntry());
            // The part split off carries the original's tags.
            ps.setString(11, tagText(claim.tags()));
            ps.setInt(12, terms);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
        }
        ClaimLog.append(c, sheet, newId, user);
        String person = personName(c, sheet, claim.personId());
        lines.add(auditEntry("CLAIM_SPLIT", sheet, user, person, rest, date, claim.number()) + " into=" + (number == null ? "" : number));
        lines.add(auditEntry("CLAIM_OPENED", sheet, user, person, part, date, number));
        lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
        Claim original = new Claim(claim.id(), claim.personId(), rest.toPlainString(), claim.date(), claim.note(),
                claim.status(), claim.number(), claim.settledDue(), claim.openedBy(), false, null, claim.corrects(),
                claim.dueBy(), ClaimLog.of(c, id), claim.deferredUntil(), claim.proofs(), claim.splitFrom()).late(claim.lateEntry()).withReminded(claim.reminded()).withRef(claim.ref()).withTags(claim.tags()).withEditedBy(claim.editedBy()).withBatch(claim.batch()).withLines(claim.lines()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs()).withHeld(claim.held()).withShares(claim.shares()).withReviewAssigned(claim.reviewAssigned());
        Claim split = new Claim(newId, claim.personId(), part.toPlainString(), claim.date(), claim.note(), "OPEN",
                number, null, user, false, null, null, dueBy.toString(), ClaimLog.of(c, newId), null, 0,
                claim.number()).late(claim.lateEntry()).withTags(claim.tags());
        return new SplitResult(original, split);
}


    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle-part — split an amount off an OPEN claim exactly as
     * the split button does, and settle the new claim at once by the signed-in user exactly as the
     * settle button does (PENDING when the clerk limit says so), all in one transaction. The four-eyes
     * rules and the proof rule are judged on the original claim as it was before the split; the new
     * claim's opener is the signed-in user, who may still settle it. A split or a settle that would be
     * refused refuses the whole action and writes nothing.
     */
    public static void settlePart(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        BigDecimal part = partOf(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                Claim original;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT " + CLAIM_COLUMNS + " FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim");
                        }
                        original = claimOf(rs);
                    }
                }
                List<String> lines = new ArrayList<>();
                // The original is judged as it stands before the split.
                BigDecimal originalDue = original.status().equals("OPEN") ? settleDue(c, sheet, original) : null;
                SplitResult done = splitIn(c, sheet, user, id, part, lines);
                refuseIfFourEyes(c, user, original);
                refuseIfUnproved(c, sheet, original, originalDue);
                Claim settled = changeIn(c, sheet, user, done.split().id(), TRANSITIONS.get("settle"), null, null,
                        null, lines, null, true);
                Audit.commitAndRecord(c, lines);
                ctx.status(201).json(new SplitResult(done.original(), settled));
            } catch (RuntimeException | SQLException refused) {
                c.rollback();
                throw refused;
            }
        }
    }

    /**
     * Takes the next number for a claim with the due-by {@code date} being settled or approved (a claim belongs
     * to the period containing its due-by). While the sheet's period
     * numbering is on (its from-date is set and the sheet's today is on or after it) that is the
     * next in the claim's period, {@code <period name>-<n>}, or for a claim in no period the next
     * {@code X-<n>}; otherwise it is the sheet's next sheet-wide number in the
     * fiscal year of {@code date}, {@code FY<yyyy>-<n>}. Each counter is bumped in
     * place, locking its row until the transaction ends, so two claims opened at once get
     * consecutive numbers, and a rolled-back open gives its number back.
     */
    static String nextNumber(Connection c, String sheet, LocalDate date) throws SQLException {
        LocalDate from = SettingsController.periodNumberingFrom(c, sheet);
        if (from != null && !SheetController.today(c, sheet).isBefore(from)) {
            Long periodId = null;
            String periodName = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM period WHERE sheet_id = ? "
                    + "AND from_date <= ? AND to_date >= ? FETCH FIRST 1 ROW ONLY")) {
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
            if (periodId != null) {
                long n = bump(c, "UPDATE period SET last_claim_number = last_claim_number + 1 WHERE id = ?",
                        "SELECT last_claim_number FROM period WHERE id = ?", periodId);
                return periodName + "-" + n;
            }
            return "X-" + bump(c, "UPDATE sheet SET last_x_claim_number = last_x_claim_number + 1 WHERE id = ?",
                    "SELECT last_x_claim_number FROM sheet WHERE id = ?", sheet);
        }
        return nextTreeNumber(c, sheet, date);
    }

    /**
     * The next number of the sheet-wide sequence for the fiscal year of {@code date}, shared by all
     * the sheets of the sheet's tree (see {@link Parents#tree}): {@code FY<yyyy>-<n>}, one after the
     * last number given in that fiscal year on any of them. The fiscal year is the sheet's own (its
     * start month), named by the calendar year its first day falls in. The sheet records it as its
     * last number in that year; numbers given before stay as they are. The tree's sheet rows are
     * locked until the transaction ends, so two claims opened at once get consecutive numbers.
     */
    private static String nextTreeNumber(Connection c, String sheet, LocalDate date) throws SQLException {
        List<String> sheets = new ArrayList<>(Parents.tree(c, sheet));
        sheets.add(sheet);
        java.util.Collections.sort(sheets);
        boolean found = false;
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            for (String id : sheets) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        found |= id.equals(sheet);
                    }
                }
            }
        }
        if (!found) {
            throw new NotFoundResponse("No such sheet");
        }
        int startMonth = SettingsController.fiscalStartMonth(c, sheet);
        int year = date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1;
        long last = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT last_number FROM sheet_fy_claim_number WHERE sheet_id = ? AND fiscal_year = ?")) {
            for (String id : sheets) {
                ps.setString(1, id);
                ps.setInt(2, year);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = Math.max(last, rs.getLong(1));
                    }
                }
            }
        }
        long next = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO sheet_fy_claim_number (sheet_id, fiscal_year, last_number) KEY (sheet_id, fiscal_year) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setInt(2, year);
            ps.setLong(3, next);
            ps.executeUpdate();
        }
        return "FY" + year + "-" + next;
    }

    /** Adds one to a counter, by {@code update}, and reads it back, by {@code select}, for the row {@code key}. */
    private static long bump(Connection c, String update, String select, Object key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(update)) {
            ps.setObject(1, key);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("No such sheet");
            }
        }
        try (PreparedStatement ps = c.prepareStatement(select)) {
            ps.setObject(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /**
     * {@code amount} at the rate of the person's grade in force on {@code date} (the one with the
     * latest from-date on or before it; a rate with no from-date applies from the beginning of
     * time, and through its to-date when it has one), rounded to cents by {@code mode} — the rate
     * figure, before any late charge or floor; null when no rate of
     * the grade applies on that date. Only the rates that apply to the claim {@code claimId} are looked
     * at: a forward-only rate applies only to claims added after it was saved (a claim not yet stored
     * is one of those); with no claim (null), every rate is.
     */
    static BigDecimal dueNow(Connection c, String sheet, long personId, Long claimId, BigDecimal amount,
            LocalDate date, RoundingMode mode) throws SQLException {
        String grade;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + Grades.onSql("p", "?") + " FROM person p WHERE p.id = ? AND p.sheet_id = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                grade = rs.getString(1);
            }
        }
        // the sheet's own rate in force then, else the nearest ancestor's (see Parents)
        List<String> chain = new ArrayList<>();
        chain.add(sheet);
        chain.addAll(Parents.rateChain(c, sheet));
        for (String at : chain) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT pct, to_date FROM rate WHERE sheet_id = ? AND grade = ? "
                            + "AND (from_date IS NULL OR from_date <= ?) "
                            + "AND (forward_after IS NULL OR CAST(? AS BIGINT) IS NULL "
                            + "OR forward_after < COALESCE((SELECT k.added_seq FROM claim k WHERE k.id = ?), forward_after + 1)) "
                            + "ORDER BY from_date DESC NULLS LAST FETCH FIRST 1 ROW ONLY")) {
                ps.setString(1, at);
                ps.setString(2, grade);
                ps.setDate(3, Date.valueOf(date));
                ps.setObject(4, claimId, java.sql.Types.BIGINT);
                ps.setObject(5, claimId, java.sql.Types.BIGINT);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        continue;
                    }
                    Date to = rs.getDate(2);
                    if (to != null && to.toLocalDate().isBefore(date)) {
                        continue; // the rate ended before this date, and no later one is in force
                    }
                    // the rate figure alone: the late charge and then the floor are applied to it later
                    return amount.multiply(rs.getBigDecimal(1)).movePointLeft(2).setScale(2, mode);
                }
            }
        }
        return null;
    }

    /**
     * A correction (a negative amount) must name, by number, a SETTLED claim of the same person;
     * any other claim corrects nothing. A correction that does not is refused (409).
     */
    static void refuseIfNotCorrecting(Connection c, String sheet, long personId, Valid body) throws SQLException {
        refuseIfNotCorrecting(c, sheet, personId, body, null);
    }

    /**
     * As {@link #refuseIfNotCorrecting(Connection, String, long, Valid)}, and a correction may not
     * exceed what remains of the claim it corrects: its amount less the corrections already made
     * against it (VOID or DELETED ones left out; the claim being edited, {@code self}, left out too).
     */
    static void refuseIfNotCorrecting(Connection c, String sheet, long personId, Valid body, Long self) throws SQLException {
        if (body.amount().signum() >= 0) {
            return;
        }
        if (body.corrects() == null) {
            c.rollback();
            throw new ConflictResponse("A negative amount is a correction: name the settled claim it corrects");
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE sheet_id = ? AND person_id = ? "
                + "AND number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, body.corrects());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    c.rollback();
                    throw new ConflictResponse("A correction must name a settled claim of the same person");
                }
            }
        }
        BigDecimal remaining = BigDecimal.ZERO;
        try (PreparedStatement ps = c.prepareStatement("SELECT amount FROM claim WHERE sheet_id = ? AND person_id = ? "
                + "AND number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, body.corrects());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    remaining = rs.getBigDecimal(1);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(SUM(amount), 0) FROM claim WHERE sheet_id = ? "
                + "AND person_id = ? AND corrects = ? AND status NOT IN ('VOID', 'DELETED') AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, body.corrects());
            ps.setLong(4, self == null ? -1L : self);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    // the corrections are negative: adding them takes them off the target's amount
                    remaining = remaining.add(rs.getBigDecimal(1));
                }
            }
        }
        if (body.amount().negate().compareTo(remaining) > 0) {
            c.rollback();
            throw new ConflictResponse("A correction may not exceed what remains of " + body.corrects()
                    + " (" + remaining.max(BigDecimal.ZERO).setScale(2) + ")");
        }
    }

    /** A live due raised to the sheet's floor when it is below it. */
    static BigDecimal floored(BigDecimal due, BigDecimal floor) {
        return due.compareTo(floor) < 0 ? floor : due;
    }

    static String plain(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }

    /** The person's name; an unknown person is refused. */
    static String personName(Connection c, String sheet, long personId) throws SQLException {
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

    /**
     * The audit record of a claim's change: the person's name, the amount (two decimals), the date
     * and, when the claim has one, its number.
     */
    /**
     * Marks a claim just added as a late entry when its due-by ({@code date}) lies in a soft-closed period, within the
     * caller's transaction; true when it did.
     */
    static boolean markLate(Connection c, String sheet, long claimId, LocalDate date) throws SQLException {
        if (!PeriodController.softClosedOn(c, sheet, date)) {
            return false;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET late_entry = TRUE WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
        return true;
    }

    static String auditEntry(String event, String sheet, String user, String person, BigDecimal amount,
            LocalDate date, String number) {
        if (number == null) {
            return Audit.entry(event, sheet, user, "person=" + person, "amount=" + amount.toPlainString(),
                    "date=" + date);
        }
        return Audit.entry(event, sheet, user, "person=" + person, "amount=" + amount.toPlainString(),
                "date=" + date, "number=" + number);
    }

    /** The CLAIM_ADDED record: its reference, when it has one, at the end. */
    static String addedEntry(String sheet, String user, String person, BigDecimal amount, LocalDate date,
            String ref) {
        String entry = auditEntry("CLAIM_ADDED", sheet, user, person, amount, date, null);
        return ref == null ? entry : entry + " ref=" + ref;
    }

    /** {@link #addedEntry(String, String, String, BigDecimal, LocalDate, String)} with the claim's tags at its end, when it has any. */
    static String addedEntry(String sheet, String user, String person, BigDecimal amount, LocalDate date,
            String ref, List<String> tags) {
        String entry = addedEntry(sheet, user, person, amount, date, ref);
        return tags == null || tags.isEmpty() ? entry : entry + " tags=" + String.join(",", tags);
    }

    /** A claim's tags as stored: comma separated, sorted; null for none. */
    static String tagText(List<String> tags) {
        return tags == null || tags.isEmpty() ? null : String.join(",", tags);
    }

    /** A claim's tags as stored, as a list (empty for none). */
    static List<String> tagList(String text) {
        return text == null || text.isEmpty() ? List.of() : List.of(text.split(","));
    }

    /**
     * The tags typed on the claim form: comma separated, each trimmed and lower-cased, blanks and
     * repeats dropped, sorted.
     */
    static List<String> parseTags(String text) {
        java.util.TreeSet<String> tags = new java.util.TreeSet<>();
        if (text != null) {
            for (String part : text.split(",")) {
                String tag = part.strip().toLowerCase(java.util.Locale.ROOT);
                if (tag.isEmpty()) {
                    continue;
                }
                if (tag.length() > TAG_MAX) {
                    throw new BadRequestResponse("A tag is at most " + TAG_MAX + " characters");
                }
                tags.add(tag);
            }
        }
        if (String.join(",", tags).length() > TAGS_MAX) {
            throw new BadRequestResponse("A claim's tags are at most " + TAGS_MAX + " characters together");
        }
        return List.copyOf(tags);
    }

    /** Notes these tags as used on the sheet: the sheet shows a due-total for every tag it ever used. */
    static void recordTags(Connection c, String sheet, List<String> tags) throws SQLException {
        if (tags == null || tags.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO sheet_tag (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
            for (String tag : tags) {
                ps.setString(1, sheet);
                ps.setString(2, tag);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** GET /api/sheets/{id}/tags — every tag ever used on the sheet's claims, sorted. */
    public static void tags(Context ctx) throws SQLException {
        SheetController.user(ctx);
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

    /**
     * Refuses (rolling back) a reference already on another claim of the sheet, compared without
     * regard to case; {@code self} is the claim being edited (null when adding).
     */
    static void refuseIfRefUsed(Connection c, String sheet, String ref, Long self) throws SQLException {
        if (ref == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND ref_key = LOWER(?) AND (? IS NULL OR id <> ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, ref);
            ps.setObject(3, self);
            ps.setObject(4, self);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    c.rollback();
                    throw new ConflictResponse("The reference " + ref + " is already used on this sheet");
                }
            }
        }
    }

    static Valid valid(ClaimRequest body) {
        if (body == null || body.amount() == null || body.amount().isBlank()) {
            throw new BadRequestResponse("An amount is required");
        }
        String amount = body.amount().trim();
        if (!AMOUNT.matcher(amount).matches() || amount.length() > 15) {
            throw new BadRequestResponse("An amount is a number with at most two decimals");
        }
        LocalDate date = null;
        if (body.date() != null && !body.date().isBlank()) {
            try {
                date = LocalDate.parse(body.date().trim());
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A date is YYYY-MM-DD");
            }
        }
        String note = body.note() == null ? "" : body.note().strip();
        if (note.length() > NOTE_MAX) {
            throw new BadRequestResponse("A note is at most " + NOTE_MAX + " characters");
        }
        BigDecimal value = new BigDecimal(amount).setScale(2);
        String corrects = null;
        if (value.signum() < 0) {
            String named = body.corrects() == null ? "" : body.corrects().trim();
            if (!named.isEmpty()) {
                if (named.length() > 230) {
                    throw new BadRequestResponse("A claim is named by its number");
                }
                corrects = named;
            }
        }
        String ref = body.ref() == null ? "" : body.ref().strip();
        if (ref.length() > REF_MAX) {
            throw new BadRequestResponse("A reference is at most " + REF_MAX + " characters");
        }
        return new Valid(value, date, note, corrects, ref.isEmpty() ? null : ref, parseTags(body.tags()));
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
