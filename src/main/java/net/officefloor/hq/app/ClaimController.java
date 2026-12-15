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
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's claims: each has an amount (required, up to two decimals), a date (defaults to the
 * sheet's today) and a note (may be empty). A claim with a negative amount is a correction: it must
 * name, by number, a SETTLED claim of the same person that it corrects.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");

    private ClaimController() {
    }

    /**
     * A claim as the screen shows it: the amount with two decimals, the date as YYYY-MM-DD. {@code due}
     * is the due fixed when it was settled; null while its due is live. {@code openedBy} is the user who
     * opened it; null for a claim never opened. {@code stated} is whether its person's last statement
     * bound it; {@code statedDue} the figure it was bound to (null when it had none). {@code corrects} is
     * the number of the claim a correction corrects; null for an ordinary claim. {@code deferredUntil} is the date
     * an OPEN claim was deferred until (null when never deferred); it is deferred while the sheet's today is before it.
     * {@code lateEntry} is whether it was added while the period containing its date was soft-closed; null in a
     * reply that does not report it (the screen keeps what it had). {@code remindedOn} is the last sheet-today a
     * reminder was written for it; null when never reminded, or in a reply that does not report it.
     */
    record Claim(long id, long personId, String amount, String date, String note, String status, String number,
            String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
            List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
            Boolean lateEntry, String remindedOn, String ref, String tags, Integer batch, Boolean waived, Integer photos, Boolean held) {

        /** A claim whose held flag this reply does not report (the screen keeps what it had). */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                Boolean lateEntry, String remindedOn, String ref, String tags, Integer batch, Boolean waived, Integer photos) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, null);
        }

        /** The claim with whether it is held. */
        Claim withHeld(boolean held) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** A claim whose photo proofs this reply does not report (the screen keeps what it had). */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                Boolean lateEntry, String remindedOn, String ref, String tags, Integer batch, Boolean waived) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, null);
        }

        /** The claim with how many of its proofs are photos (the rest are receipts). */
        Claim withPhotos(int photos) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** A claim whose waived late charge this reply does not report (the screen keeps what it had). */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                Boolean lateEntry, String remindedOn, String ref, String tags, Integer batch) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, null);
        }

        /** The claim with whether its late charge is waived. */
        Claim withWaived(boolean waived) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** A claim whose settle batch this reply does not report (the screen keeps what it had). */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                Boolean lateEntry, String remindedOn, String ref, String tags) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, null);
        }

        /** The claim with number {@code number} (null for none). */
        Claim withNumber(String number) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** The claim with the number of the bulk settle that settled it (null for none). */
        Claim withBatch(Integer batch) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** A claim whose tags this reply does not report (the screen keeps what it had). */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                Boolean lateEntry, String remindedOn, String ref) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, null);
        }

        /** A claim whose external reference this reply does not report (the screen keeps what it had). */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                Boolean lateEntry, String remindedOn) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, null);
        }

        /** A claim whose reminded date this reply does not report (the screen keeps what it had: it is never cleared). */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy,
                Boolean lateEntry) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, null);
        }

        /** A claim whose late entry this reply does not report. */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom, String lockedBy) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, null);
        }

        /** A claim no editor locks. */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs, String splitFrom) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, null);
        }

        /** A claim not split off another. */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil, int proofs) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, null);
        }

        /** A claim with no proofs. */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log, String deferredUntil) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, 0);
        }

        /** A claim never deferred. */
        Claim(long id, long personId, String amount, String date, String note, String status, String number,
                String due, String openedBy, boolean stated, String statedDue, String corrects, String dueBy,
                List<ClaimLog.Entry> log) {
            this(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, null, 0);
        }

        /** The claim with its status log. */
        Claim withLog(List<ClaimLog.Entry> log) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** The claim with its proofs count. */
        Claim withProofs(int proofs) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** The claim with the number of the claim it was split from. */
        Claim withSplitFrom(String splitFrom) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** The claim with the date it is deferred until. */
        Claim withDeferredUntil(String deferredUntil) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }

        /** The claim with its external reference ("" for none). */
        Claim withRef(String ref) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref == null ? "" : ref, tags, batch, waived, photos, held);
        }

        /** The claim with its tags, sorted and comma separated ("" for none). */
        Claim withTags(String tags) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags == null ? "" : tags, batch, waived, photos, held);
        }

        /** The claim with whether it is a late entry. */
        Claim withLateEntry(boolean lateEntry) {
            return new Claim(id, personId, amount, date, note, status, number, due, openedBy, stated, statedDue, corrects, dueBy, log, deferredUntil, proofs, splitFrom, lockedBy, lateEntry, remindedOn, ref, tags, batch, waived, photos, held);
        }
    }

    /** A status change asked for: who asks, on which sheet. */
    record ChangeStatus(String sheet, String user, String reason, String on) {
    }

    /** A settle as of a past day: the date, and the claim's due as it stood at the end of that day (null: n/a). */
    private record SettleAsOf(LocalDate on, BigDecimal due) {
    }

    /** A status change: the statuses it may start from, the status it moves to and its audit event. */
    /** A status change: the statuses it moves from, the one it moves to, its event and the permission-matrix action it takes (null: none). */
    private record Transition(List<String> from, String to, String event, String permission) {
    }

    private static final Map<String, Transition> TRANSITIONS = Map.of(
            "open", new Transition(List.of("DRAFT"), "OPEN", "CLAIM_OPENED", "open"),
            "settle", new Transition(List.of("OPEN"), "SETTLED", "CLAIM_SETTLED", "settle"),
            "approve", new Transition(List.of("PENDING"), "SETTLED", "CLAIM_APPROVED", null),
            "reject", new Transition(List.of("PENDING"), "OPEN", "CLAIM_REJECTED", null),
            "void", new Transition(List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "REVIEW"), "VOID", "CLAIM_VOIDED", "void"),
            // A steward's review opens a REVIEW claim: CLAIM_REVIEWED, then CLAIM_OPENED with its number.
            "review", new Transition(List.of("REVIEW"), "OPEN", "CLAIM_REVIEWED", null),
            "delete", new Transition(List.of("DRAFT"), "DELETED", "CLAIM_DELETED", null),
            "restore", new Transition(List.of("DELETED"), "DRAFT", "CLAIM_RESTORED", null));

    /** How many days after its settlement (by the sheet's today) a steward may still void a SETTLED claim. */
    private static final int VOID_SETTLED_DAYS = 7;

    /** {@code ref} is the external reference typed (blank for none); null in an edit leaves the claim's own.
     *  {@code tags} is the comma separated tags typed (blank for none); null in an edit leaves the claim's own. */
    record SaveClaim(String sheet, String user, String amount, String date, String note, String corrects, String ref, String tags) {
    }

    /** {@code ref} is the external reference, trimmed; null for none, or (in an edit) for the claim's own kept.
     *  {@code tags} are the tags normalised (see {@link #normalTags}); null in an edit for the claim's own kept. */
    private record Valid(String sheet, String user, BigDecimal amount, LocalDate date, String note, String corrects, String ref, String tags) {
    }

    /** GET /api/sheets/{sheet}/claims -> [{id, personId, amount, date, note, status, number, due, openedBy}], newest first
     *  (a reassigned claim counts as arriving when it was moved). */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Claim> claims = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, amount, claim_date, note, status, claim_number, settled_due, opened_by, stated, stated_due, corrects, due_by, deferred_until, proofs, split_from, locked_by, late_entry, reminded_on, ext_ref, tags, settle_batch, waived, proof_photos, held FROM claim WHERE sheet_id = ? ORDER BY listed DESC, id DESC")) {
            ps.setString(1, sheet);
            Map<Long, List<ClaimLog.Entry>> logs = ClaimLog.ofSheet(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(new Claim(rs.getLong(1), rs.getLong(2), money(rs.getBigDecimal(3)),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6), rs.getString(7),
                            moneyOrNull(rs.getBigDecimal(8)), rs.getString(9), rs.getBoolean(10),
                            moneyOrNull(rs.getBigDecimal(11)), rs.getString(12), rs.getDate(13).toLocalDate().toString(),
                            logs.getOrDefault(rs.getLong(1), List.of()), dateOrNull(rs.getDate(14)), rs.getInt(15), rs.getString(16), rs.getString(17), rs.getBoolean(18), dateOrNull(rs.getDate(19)), rs.getString(20) == null ? "" : rs.getString(20), rs.getString(21) == null ? "" : rs.getString(21), (Integer) rs.getObject(22, Integer.class), rs.getBoolean(23), rs.getInt(24), rs.getBoolean(25)));
                }
            }
        }
        ctx.json(claims);
    }

    /**
     * GET /api/sheets/{sheet}/duplicates -> ["&lt;name&gt; &lt;date&gt; &lt;amount&gt; x&lt;count&gt;", ...]: for each
     * person, date and amount with two or more claims (VOID and DELETED claims left out), people in list
     * order, then by date, then by amount. It records nothing.
     */
    public static void duplicates(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<String> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, cl.claim_date, cl.amount, COUNT(*) FROM claim cl JOIN person p ON p.id = cl.person_id"
                                + " WHERE cl.sheet_id = ? AND cl.status NOT IN ('VOID', 'DELETED')"
                                + " GROUP BY p.list_position, p.id, p.name, cl.claim_date, cl.amount HAVING COUNT(*) >= 2"
                                + " ORDER BY p.list_position, p.id, cl.claim_date, cl.amount")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1) + " " + rs.getDate(2).toLocalDate() + " " + money(rs.getBigDecimal(3))
                            + " x" + rs.getLong(4));
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/people/{id}/claims {sheet, user, amount, date, note} -> the claim. */
    public static void add(Context ctx) throws SQLException {
        long personId = ctx.pathParamAsClass("id", Long.class).get();
        add(ctx, personId, ctx.bodyAsClass(SaveClaim.class));
    }

    /** A claim from a template asked for: who asks, on which sheet, and the template's name. */
    record FromTemplate(String sheet, String user, String template) {
    }

    /**
     * POST /api/people/{id}/claims/from-template {sheet, user, template} -> the claim. A DRAFT claim with the
     * template's amount and note as they are now, with no date given (so dated like the claim form's blank date),
     * added by every rule of the claim form; an unknown template is refused (404).
     */
    public static void addFromTemplate(Context ctx) throws SQLException {
        long personId = ctx.pathParamAsClass("id", Long.class).get();
        FromTemplate body = ctx.bodyAsClass(FromTemplate.class);
        String sheet = trimmed(body.sheet());
        TemplateController.Template t = TemplateController.find(sheet, trimmed(body.template()));
        if (t == null) {
            throw new NotFoundResponse("No such template on this sheet");
        }
        add(ctx, personId, new SaveClaim(sheet, body.user(), t.amount(), "", t.note(), "", "", ""));
    }

    private static void add(Context ctx, long personId, SaveClaim saved) throws SQLException {
        Valid body = valid(saved);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, body.sheet());
            Claim added = insert(c, personId, body);
            rollup.audit(c, body.sheet(), body.user());
            c.commit();
            ctx.json(added);
        }
    }

    /**
     * Add a DRAFT claim for a plan: {@code amount} on {@code date} with an empty note, by every rule of the claim
     * form, on {@code c} (not committed; the caller audits the roll-up and commits). Gives the new claim's id;
     * a refusal throws, having written nothing.
     */
    static long addPlanned(Connection c, String sheet, String user, long personId, BigDecimal amount, LocalDate date) throws SQLException {
        Valid body = valid(new SaveClaim(sheet, user, money(amount), date.toString(), "", "", "", ""));
        return insert(c, personId, body).id();
    }

    /** The checked claim {@code body} added for the person by every rule of the claim form, audited; not committed. */
    private static Claim insert(Connection c, long personId, Valid body) throws SQLException {
        String personName;
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, body.sheet());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                personName = rs.getString(1);
            }
        }
        PersonController.refuseIfRetired(c, personId, body.sheet(), body.date());
        // The claim belongs to the period of the due-by it is fixed with: its date plus the terms it gets.
        int terms = SettingsController.terms(c, body.sheet(), personId, body.date());
        LocalDate dueBy = HolidayController.dueBy(c, body.sheet(), body.date(), terms);
        PeriodController.refuseIfClosed(c, body.sheet(), dueBy);
        refuseIfNotCorrecting(c, personId, body, null);
        refuseIfRefUsed(c, body.sheet(), body.ref(), null);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, late_entry, ext_ref, tags, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            boolean late = PeriodController.softClosed(c, body.sheet(), dueBy);
            ps.setString(1, body.sheet());
            ps.setLong(2, personId);
            ps.setBigDecimal(3, body.amount());
            ps.setDate(4, Date.valueOf(body.date()));
            ps.setString(5, body.note());
            ps.setObject(6, body.corrects());
            ps.setDate(7, Date.valueOf(dueBy));
            ps.setBoolean(8, late);
            ps.setString(9, stored(body.ref()));
            ps.setString(10, stored(body.tags()));
            ps.setInt(11, terms);
            ps.executeUpdate();
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            ClaimLog.Entry drafted = ClaimLog.write(c, body.sheet(), id, "DRAFT", body.user());
            useTags(c, body.sheet(), body.tags());
            audit("CLAIM_ADDED", body, personName, null);
            if (late) {
                audit("LATE_ENTRY", body, personName, null);
            }
            return new Claim(id, personId, money(body.amount()), body.date().toString(), body.note(), "DRAFT", null, null, null, false, null, body.corrects(), dueBy.toString(), List.of(drafted)).withLateEntry(late).withRef(body.ref()).withTags(body.tags());
        }
    }

    /** A paste of claims: lines of name,amount,date,note. */
    record Paste(String sheet, String user, String text) {
    }

    /** A pasted line checked: the claim, the person it is for, and the DRAFT it updates (null: it adds one). */
    private record PastedClaim(Valid claim, long personId, String personName, Long draftId) {
    }

    /** A claim as it stood before a paste, for matching its lines: person, date, note, status. */
    private record Standing(long id, long personId, LocalDate date, String note, String status) {
    }

    /**
     * POST /api/claims/paste {sheet, user, text} -> {added, claims}. Each non-blank line is
     * name,amount,date,note (the note may hold commas; a blank date is the sheet's entry date, else its today; the note may be
     * absent) for the person of that name on the sheet (matched as names are: trimmed, without regard to case).
     * A line whose person, date and note match one of that person's claims as they stood before the paste (not
     * VOID or DELETED; never another line of the paste) updates the newest such DRAFT to its amount instead of
     * adding a claim; one whose matches hold no DRAFT is an error. Every claim of the paste, in order, is then
     * opened by the user exactly as the open button would (taking the sheet's next number). Every line is checked
     * by the claim form's rules and by the open's; if any fails, the paste is refused and nothing is written.
     * {@code added} counts the lines that went through.
     */
    public static void paste(Context ctx) throws SQLException {
        Paste body = ctx.bodyAsClass(Paste.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        List<String[]> lines = new ArrayList<>();
        for (String line : (body.text() == null ? "" : body.text()).split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] fields = line.split(",", 4);
            if (fields.length < 2) {
                throw new BadRequestResponse("Each line must be name,amount,date,note");
            }
            lines.add(fields);
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,amount,date,note");
        }
        Transition open = TRANSITIONS.get("open");
        List<Claim> done = new ArrayList<>();
        Audit.hold();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // locks the sheet's row: pastes on one sheet are taken one at a time
                // The sheet's claims as they stood before the paste, newest first.
                List<Standing> before = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, claim_date, note, status FROM claim WHERE sheet_id = ? ORDER BY listed DESC, id DESC")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            before.add(new Standing(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate(),
                                    rs.getString(4) == null ? "" : rs.getString(4), rs.getString(5)));
                        }
                    }
                }
                List<PastedClaim> checked = new ArrayList<>();
                java.util.Set<String> refs = new java.util.HashSet<>();
                java.util.Set<Long> taken = new java.util.HashSet<>();
                int lineNo = 0;
                for (String[] f : lines) {
                    lineNo++;
                    String note = f.length > 3 ? f[3] : "";
                    String ref = "";
                    java.util.regex.Matcher m = PASTED_REF.matcher(note);
                    if (m.matches() && !m.group(2).isBlank()) {
                        note = m.group(1);
                        ref = m.group(2);
                    }
                    Valid claim = valid(new SaveClaim(sheet, user, f[1], f.length > 2 ? f[2] : "", note, null, ref, null));
                    if (stored(claim.ref()) != null && !refs.add(claim.ref().toLowerCase(java.util.Locale.ROOT))) {
                        throw new ConflictResponse("The reference " + claim.ref() + " is given twice in this paste");
                    }
                    long personId;
                    String personName;
                    Long found = PersonController.findByNameOrAlias(c, sheet, f[0].trim());
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT id, name FROM person WHERE sheet_id = ? AND id = ?")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, found == null ? -1 : found);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                throw new ConflictResponse("No person named " + f[0].trim() + " on this sheet");
                            }
                            personId = rs.getLong(1);
                            personName = rs.getString(2);
                        }
                    }
                    String lineNote = claim.note() == null ? "" : claim.note();
                    List<Standing> matches = before.stream()
                            .filter(s -> s.personId() == personId && s.date().equals(claim.date()) && s.note().equals(lineNote)
                                    && !s.status().equals("VOID") && !s.status().equals("DELETED"))
                            .toList();
                    Long draftId = null;
                    if (!matches.isEmpty()) {
                        Standing draft = matches.stream().filter(s -> s.status().equals("DRAFT")).findFirst().orElse(null);
                        if (draft == null) {
                            throw new ConflictResponse("Line " + lineNo + ": it matches a claim that is no longer a draft");
                        }
                        if (!taken.add(draft.id())) {
                            throw new ConflictResponse("Line " + lineNo + ": its draft is updated by an earlier line");
                        }
                        draftId = draft.id();
                        refuseIfRefUsed(c, sheet, claim.ref(), draftId);
                    } else {
                        refuseIfRefUsed(c, sheet, claim.ref(), null);
                        PeriodController.refuseIfClosed(c, sheet, SettingsController.dueBy(c, sheet, personId, claim.date()));
                    }
                    PersonController.refuseIfRetired(c, personId, sheet, claim.date());
                    refuseIfNotCorrecting(c, personId, claim, null);
                    checked.add(new PastedClaim(claim, personId, personName, draftId));
                }
                for (PastedClaim p : checked) {
                    Rollup rollup = Rollup.of(c, sheet);
                    long id = p.draftId() == null ? insertPasted(c, sheet, user, p) : editPasted(c, sheet, user, p);
                    done.add(move(c, sheet, user, id, open, ""));
                    rollup.audit(c, sheet, user);
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException | RuntimeException e) {
            Audit.discard();
            throw e;
        }
        Audit.release();
        ctx.json(Map.of("added", done.size(), "claims", done));
    }

    /** Add a pasted line's DRAFT claim (its CLAIM_ADDED written) and give its id. */
    private static long insertPasted(Connection c, String sheet, String user, PastedClaim p) throws SQLException {
        Valid v = p.claim();
        int terms = SettingsController.terms(c, sheet, p.personId(), v.date());
        LocalDate dueBy = HolidayController.dueBy(c, sheet, v.date(), terms);
        long id;
        boolean late = PeriodController.softClosed(c, sheet, dueBy);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, ext_ref, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, p.personId());
            ps.setBigDecimal(3, v.amount());
            ps.setDate(4, Date.valueOf(v.date()));
            ps.setString(5, v.note());
            ps.setDate(6, Date.valueOf(dueBy));
            ps.setBoolean(7, late);
            ps.setString(8, stored(v.ref()));
            ps.setInt(9, terms);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
        }
        ClaimLog.write(c, sheet, id, "DRAFT", user);
        audit("CLAIM_ADDED", v, p.personName(), null);
        if (late) {
            audit("LATE_ENTRY", v, p.personName(), null);
        }
        return id;
    }

    /**
     * Change a plan-generated claim's amount as the claim form would edit it: only a DRAFT whose amount differs, not
     * locked by another user, outside every closed period and without lines is edited (CLAIM_EDITED written); any
     * other is left as it is. Returns the sheet the claim is on when it was edited, else null.
     */
    static String editPlanned(Connection c, String user, long id, BigDecimal amount) throws SQLException {
        String sheet;
        String personName;
        String number;
        LocalDate date;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.sheet_id, p.name, c.status, c.claim_number, c.claim_date, c.due_by, c.locked_by, c.amount, c.note"
                        + " FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                sheet = rs.getString(1);
                personName = rs.getString(2);
                number = rs.getString(4);
                date = rs.getDate(5).toLocalDate();
                String lockedBy = rs.getString(7);
                if (!"DRAFT".equals(rs.getString(3)) || rs.getBigDecimal(8).compareTo(amount) == 0
                        || (lockedBy != null && !lockedBy.equals(user))
                        || inClosedPeriod(c, sheet, rs.getDate(6).toLocalDate())
                        || ClaimLineController.hasLines(c, id)) {
                    return null;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBigDecimal(1, amount);
            ps.setString(2, user);
            ps.setLong(3, id);
            ps.setString(4, sheet);
            ps.executeUpdate();
        }
        ClaimLog.version(c, sheet, id);
        audit("CLAIM_EDITED", new Valid(sheet, user, amount, date, null, null, null, null), personName, number);
        return sheet;
    }

    /** Whether {@code date} falls in a closed period of the sheet. */
    private static boolean inClosedPeriod(Connection c, String sheet, LocalDate date) throws SQLException {
        try {
            PeriodController.refuseIfClosed(c, sheet, date);
            return false;
        } catch (ConflictResponse closed) {
            return true;
        }
    }

    /** Edit the DRAFT a pasted line matches to the line's amount (CLAIM_EDITED written when it changes) and give its id. */
    private static long editPasted(Connection c, String sheet, String user, PastedClaim p) throws SQLException {
        Valid v = p.claim();
        long id = p.draftId();
        BigDecimal amount;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount, due_by, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim on this sheet");
                }
                amount = rs.getBigDecimal(1);
                String lockedBy = rs.getString(3);
                if (lockedBy != null && !lockedBy.equals(user)) {
                    throw new ConflictResponse("The claim is being edited by " + lockedBy);
                }
                PeriodController.refuseIfClosed(c, sheet, rs.getDate(2).toLocalDate());
            }
        }
        boolean changed = amount.compareTo(v.amount()) != 0;
        boolean newRef = stored(v.ref()) != null;
        if (changed && ClaimLineController.hasLines(c, id)) {
            throw new ConflictResponse("A claim with lines takes its amount from its lines");
        }
        if (changed || newRef) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, ext_ref = COALESCE(?, ext_ref), edited_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, v.amount());
                ps.setString(2, stored(v.ref()));
                ps.setString(3, user);
                ps.setLong(4, id);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
            ClaimLog.version(c, sheet, id);
        }
        if (changed) {
            audit("CLAIM_EDITED", v, p.personName(), null);
        }
        return id;
    }

    /** POST /api/claims/{id} {sheet, user, amount, date, note} -> the claim. */
    public static void update(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Valid body = valid(ctx.bodyAsClass(SaveClaim.class));
        long personId;
        String status;
        String number;
        String due;
        String openedBy;
        boolean stated;
        String statedDue;
        String dueBy;
        int proofs;
        String ref;
        String tags;
        List<ClaimLog.Entry> log;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, body.sheet());
            String personName;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, p.name, c.status, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.claim_date, c.due_by, c.proofs, c.locked_by, c.ext_ref, c.tags, c.amount FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, body.sheet());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    personId = rs.getLong(1);
                    personName = rs.getString(2);
                    status = rs.getString(3);
                    number = rs.getString(4);
                    due = moneyOrNull(rs.getBigDecimal(5));
                    openedBy = rs.getString(6);
                    stated = rs.getBoolean(7);
                    statedDue = moneyOrNull(rs.getBigDecimal(8));
                    dueBy = rs.getDate(10).toLocalDate().toString();
                    proofs = rs.getInt(11);
                    String lockedBy = rs.getString(12);
                    ref = body.ref() != null ? body.ref() : rs.getString(13);
                    tags = body.tags() != null ? body.tags() : (rs.getString(14) == null ? "" : rs.getString(14));
                    if (lockedBy != null && !lockedBy.equals(body.user())) {
                        c.rollback();
                        throw new ConflictResponse("The claim is being edited by " + lockedBy);
                    }
                    // An edit leaves the due-by fixed at creation, so the claim stays in its period.
                    PeriodController.refuseIfClosed(c, body.sheet(), rs.getDate(10).toLocalDate());
                    // A claim with lines takes its amount from them: an edit may not type another.
                    if (rs.getBigDecimal(15).compareTo(body.amount()) != 0 && ClaimLineController.hasLines(c, id)) {
                        c.rollback();
                        throw new ConflictResponse("A claim with lines takes its amount from its lines");
                    }
                }
            }
            // Only a draft can be edited: an open claim is changed by voiding it and adding a new one.
            if (!status.equals("DRAFT")) {
                c.rollback();
                throw new ConflictResponse("A " + status + " claim cannot be edited");
            }
            PersonController.refuseIfRetired(c, personId, body.sheet(), body.date());
            refuseIfNotCorrecting(c, personId, body, id);
            refuseIfRefUsed(c, body.sheet(), ref, id);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ext_ref = ?, tags = ?, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, body.amount());
                ps.setDate(2, Date.valueOf(body.date()));
                ps.setString(3, body.note());
                ps.setObject(4, body.corrects());
                ps.setString(5, stored(ref));
                ps.setString(6, stored(tags));
                ps.setString(7, body.user());
                ps.setLong(8, id);
                ps.setString(9, body.sheet());
                ps.executeUpdate();
            }
            ClaimLog.version(c, body.sheet(), id);
            // A save closes the editor: the claim is no longer locked.
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = NULL WHERE id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            log = ClaimLog.of(c, body.sheet(), id);
            useTags(c, body.sheet(), tags);
            audit("CLAIM_EDITED", body, personName, number);
            rollup.audit(c, body.sheet(), body.user());
            c.commit();
        }
        ctx.json(new Claim(id, personId, money(body.amount()), body.date().toString(), body.note(), status, number, due, openedBy, stated, statedDue,
                body.corrects(), dueBy, log).withProofs(proofs).withRef(ref).withTags(tags));
    }

    /** Who asks to lock or unlock a claim, on which sheet. */
    record LockClaim(String sheet, String user) {
    }

    /**
     * POST /api/claims/{id}/lock {sheet, user} -> {id, lockedBy}. Opening a claim's editor locks it for every other
     * user until the editor is saved or cancelled, or the sheet's today changes. Only a DRAFT outside every closed
     * period can be edited, so only it can be locked; one locked by another user is refused (409). Locking a claim
     * releases any other claim of the same person the user had locked (their one editor moves to it). Writes no audit.
     */
    public static void lock(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        LockClaim body = ctx.bodyAsClass(LockClaim.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                long personId;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, status, due_by, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim on this sheet");
                        }
                        personId = rs.getLong(1);
                        String status = rs.getString(2);
                        if (!status.equals("DRAFT")) {
                            throw new ConflictResponse("A " + status + " claim cannot be edited");
                        }
                        PeriodController.refuseIfClosed(c, sheet, rs.getDate(3).toLocalDate());
                        String lockedBy = rs.getString(4);
                        if (lockedBy != null && !lockedBy.equals(user)) {
                            throw new ConflictResponse("The claim is being edited by " + lockedBy);
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND person_id = ? AND locked_by = ? AND id <> ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, user);
                    ps.setLong(4, id);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = ? WHERE id = ?")) {
                    ps.setString(1, user);
                    ps.setLong(2, id);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("id", id, "lockedBy", user));
    }

    /** POST /api/claims/{id}/unlock {sheet, user} -> {id}. Cancelling the editor releases the user's own lock on the
     *  claim; a lock held by another user is left as it is. Writes no audit. */
    public static void unlock(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        LockClaim body = ctx.bodyAsClass(LockClaim.class);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
            ps.setLong(1, id);
            ps.setString(2, trimmed(body.sheet()));
            ps.setString(3, trimmed(body.user()));
            ps.executeUpdate();
        }
        ctx.json(Map.of("id", id));
    }

    /** Release every lock on the sheet's claims: its today changed. */
    static void releaseLocks(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND locked_by IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/claims/{id}/{action} {sheet, user} -> the claim, where action is open, settle or void.
     * A change the claim's status does not allow is refused (409) and writes nothing.
     */
    public static void changeStatus(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Transition t = TRANSITIONS.get(ctx.pathParam("action"));
        if (t == null) {
            throw new NotFoundResponse("No such status change");
        }
        ChangeStatus body = ctx.bodyAsClass(ChangeStatus.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String reason = trimmed(body.reason());
        if (t.event().equals("CLAIM_REJECTED") && reason.isEmpty()) {
            throw new BadRequestResponse("A reason is required to reject a claim");
        }
        String on = trimmed(body.on());
        SettleAsOf asOf = t.event().equals("CLAIM_SETTLED") && !on.isEmpty() ? settleAsOf(sheet, id, on) : null;
        ctx.json(transition(sheet, user, id, t, reason, asOf));
    }

    /**
     * The claim's due as it stood at the end of {@code text} (a date on or before the sheet's today), as the as-of
     * view works it out; a date after today, or a claim that did not exist then, is refused (409).
     */
    private static SettleAsOf settleAsOf(String sheet, long id, String text) throws SQLException {
        LocalDate on;
        try {
            on = LocalDate.parse(text);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("The settle date must be a date (YYYY-MM-DD)");
        }
        LocalDate today;
        try (Connection c = Database.dataSource().getConnection()) {
            today = sheetToday(c, sheet);
        }
        if (today == null || on.isAfter(today)) {
            throw new ConflictResponse("A claim cannot be settled as of a date after the sheet's today");
        }
        Object[] found = AsOfView.read(sheet, on, c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                }
            }
            return new Object[] {Rollup.claimDue(c, sheet, id)};
        });
        if (found == null) {
            throw new ConflictResponse("The claim did not exist as of " + on);
        }
        return new SettleAsOf(on, (BigDecimal) found[0]);
    }

    /** A reassignment asked for: who asks, on which sheet, and the person the claim moves to. */
    record Reassign(String sheet, String user, Long personId) {
    }

    /**
     * POST /api/claims/{id}/reassign {sheet, user, personId} -> the claim. A user whose role may reassign (by default a steward) moves a DRAFT, OPEN or
     * PENDING claim to another person on the sheet; it keeps its date, takes the next number in the sequence it
     * would be numbered in (a draft has none), loses any figure a statement
     * bound it to, and is listed as its new person's newest claim. A move not allowed is refused (409) and writes nothing.
     */
    public static void reassign(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Reassign body = ctx.bodyAsClass(Reassign.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty() || body.personId() == null) {
            throw new BadRequestResponse("A sheet id, a signed-in user and the person to move to are required");
        }
        ctx.json(reassignOne(sheet, user, id, body.personId(), false));
    }

    /**
     * Move claim {@code id} to person {@code toId} in its own transaction by the rules of moving one claim and
     * return it; a move not allowed is refused (an HTTP error response) and writes nothing. {@code sameAllowed}
     * lets a claim be moved to the person it is already with (a bulk move re-lists it as their newest).
     */
    private static Claim reassignOne(String sheet, String user, long id, long toId, boolean sameAllowed) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            long fromId;
            String fromName;
            Claim claim;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, p.name, c.amount, c.claim_date, c.note, c.status, c.claim_number, c.settled_due, c.opened_by, c.corrects, c.due_by, c.deferred_until, c.proofs "
                            + "FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    fromId = rs.getLong(1);
                    fromName = rs.getString(2);
                    claim = new Claim(id, toId, money(rs.getBigDecimal(3)), rs.getDate(4).toLocalDate().toString(),
                            rs.getString(5), rs.getString(6), rs.getString(7), moneyOrNull(rs.getBigDecimal(8)),
                            rs.getString(9), false, null, rs.getString(10), rs.getDate(11).toLocalDate().toString(), List.of(),
                            dateOrNull(rs.getDate(12)), rs.getInt(13));
                }
            }
            String toName;
            try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, toId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("No such person on this sheet");
                    }
                    toName = rs.getString(1);
                }
            }
            if (!SettingsController.allowed(c, sheet, user, SettingsController.PERM_REASSIGN)) {
                c.rollback();
                throw new ConflictResponse("The user's role may not reassign a claim");
            }
            if (!List.of("DRAFT", "OPEN", "PENDING").contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be reassigned");
            }
            if (toId == fromId && !sameAllowed) {
                c.rollback();
                throw new ConflictResponse("The claim is already this person's");
            }
            LocalDate date = LocalDate.parse(claim.date());
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            PersonController.refuseIfRetired(c, toId, sheet, date);
            // A numbered claim takes the next number in the sequence it would be numbered in now; its old one is not given out again.
            if (claim.number() != null) {
                claim = claim.withNumber(nextNumber(c, sheet, LocalDate.parse(claim.dueBy())));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET person_id = ?, stated = FALSE, stated_due = NULL, listed = NEXT VALUE FOR claim_listed_seq, claim_number = ? "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, toId);
                ps.setString(2, claim.number());
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            // a share held by the claim's new person goes
            ClaimShareController.dropOwnShares(c);
            ClaimLog.version(c, sheet, id);
            Audit.record("CLAIM_REASSIGNED sheet=" + sheet + " by=" + user + " person=" + toName
                    + " amount=" + claim.amount() + " date=" + claim.date() + numbered(claim.number())
                    + " from=" + fromName + " to=" + toName);
            rollup.audit(c, sheet, user);
            c.commit();
            return claim.withLog(ClaimLog.of(c, sheet, id)).withSplitFrom(splitFrom(c, sheet, id));
        }
    }

    /** A bulk reassignment asked for: who asks, on which sheet, the claims selected and the person they move to. */
    record BulkReassign(String sheet, String user, List<Long> ids, Long personId) {
    }

    /** What a bulk reassignment did: how many it moved and refused, and the claims it moved. */
    record BulkReassigned(int reassigned, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/claims/bulk-reassign {sheet, user, ids, personId} -> {reassigned, refused, claims}. Each selected
     * claim is moved to the person on its own by the rules of moving one claim, in list order (people in list
     * order, a person's newest claim first); one the move is refused for is left as it is and counted as refused.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        BulkReassign body = ctx.bodyAsClass(BulkReassign.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty() || body.personId() == null) {
            throw new BadRequestResponse("A sheet id, a signed-in user and the person to move to are required");
        }
        long toId = body.personId();
        Bulk done = bulkEach(sheet, user, body.ids(), id -> reassignOne(sheet, user, id, toId, true));
        ctx.json(new BulkReassigned(done.claims().size(), done.refused(), done.claims()));
    }

    /**
     * POST /api/claims/{id}/resettle {sheet, user} -> the claim. Only a steward re-settles a SETTLED claim outside
     * every closed period: its due is frozen again at the figure it would have today as an OPEN claim bound by no
     * statement (the rates, grades, floor and late charge in force now). The status log gains a SETTLED line.
     * A re-settle not allowed is refused (409) and writes nothing.
     */
    public static void resettle(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        ChangeStatus body = ctx.bodyAsClass(ChangeStatus.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            Claim claim;
            String personName;
            LocalDate roundDate;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, "
                            + Rollup.ROUND_DATE + ", c.due_by, c.deferred_until, " + Rollup.DEFERRED + ", c.proofs FROM claim c "
                            + "JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(14).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(15)), rs.getInt(17));
                    personName = rs.getString(6);
                    roundDate = rs.getDate(13).toLocalDate();
                }
            }
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                c.rollback();
                throw new ConflictResponse("Only a steward can re-settle a claim");
            }
            if (!claim.status().equals("SETTLED")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be re-settled");
            }
            LocalDate date = LocalDate.parse(claim.date());
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            BigDecimal old = Rollup.claimDue(c, sheet, id);
            // The figure as an OPEN claim bound by no statement: the grade and rate in force on its date, the floor, then its late charge by today.
            RoundingMode mode = Rollup.Policy.of(c, sheet).mode(roundDate);
            String grade = Grades.of(c, claim.personId(), sheet).on(date);
            BigDecimal due = dueNow(c, sheet, grade, date, new BigDecimal(claim.amount()), mode, id);
            due = Rollup.Late.of(c, sheet).liveDue(id, due, new BigDecimal(claim.amount()), Rollup.floor(c, sheet, date), "OPEN",
                    LocalDate.parse(claim.dueBy()), date, grade, mode);
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET settled_due = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, due);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            ClaimLog.write(c, sheet, id, "SETTLED", user);
            Audit.record("CLAIM_RESETTLED sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + claim.amount() + " date=" + claim.date() + numbered(claim.number())
                    + " old=" + StatementController.shown(old) + " new=" + StatementController.shown(due));
            Watches.notify(c, sheet, user, claim.personId(), personName, claim.number());
            rollup.audit(c, sheet, user);
            c.commit();
            ctx.json(new Claim(id, claim.personId(), claim.amount(), claim.date(), claim.note(), claim.status(), claim.number(),
                    moneyOrNull(due), claim.openedBy(), claim.stated(), claim.statedDue(), claim.corrects(), claim.dueBy(),
                    ClaimLog.of(c, sheet, id), claim.deferredUntil(), claim.proofs(), splitFrom(c, sheet, id)));
        }
    }

    /** The kinds a proof can be: the first is the kind of a proof added with none chosen. */
    static final List<String> PROOF_KINDS = List.of("receipt", "photo");

    /** A proof asked for: who asks, on which sheet, and its kind (blank or null: none chosen, a receipt). */
    record AddProof(String sheet, String user, String kind) {
    }

    /**
     * POST /api/claims/{id}/proof {sheet, user, kind} -> the claim. Raises the claim's proofs count by one, of the
     * kind chosen (receipt or photo; a receipt when none is chosen); refused (400/409), writing nothing, for a kind
     * that is neither, for a SETTLED or VOID claim and for one in a closed period.
     */
    public static void addProof(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        AddProof body = ctx.bodyAsClass(AddProof.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String chosen = trimmed(body.kind());
        if (!chosen.isEmpty() && !PROOF_KINDS.contains(chosen)) {
            throw new BadRequestResponse("A proof is a receipt or a photo");
        }
        String kind = chosen.isEmpty() ? PROOF_KINDS.get(0) : chosen;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Claim claim;
            String personName;
            int photos;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, c.due_by, c.deferred_until, c.proofs, c.proof_photos "
                            + "FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(14)), rs.getInt(15) + 1);
                    personName = rs.getString(6);
                    photos = rs.getInt(16) + ("photo".equals(kind) ? 1 : 0);
                }
            }
            if (claim.status().equals("SETTLED") || claim.status().equals("VOID") || claim.status().equals("DELETED")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot gain a proof");
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET proofs = ?, proof_photos = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setInt(1, claim.proofs());
                ps.setInt(2, photos);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Audit.record("CLAIM_PROOF_ADDED sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + claim.amount() + " date=" + claim.date() + numbered(claim.number())
                    + " proofs=" + claim.proofs() + (chosen.isEmpty() ? "" : " kind=" + chosen));
            c.commit();
            ctx.json(claim.withLog(ClaimLog.of(c, sheet, id)).withSplitFrom(splitFrom(c, sheet, id)).withPhotos(photos));
        }
    }

    /**
     * Whether a claim with {@code proofs} proofs, {@code photos} of them photos, lacks a proof the sheet asks for of
     * one above the proof threshold: with proof kinds set, at least one of each listed kind; else at least one.
     */
    static boolean lacksProof(Connection c, String sheet, int proofs, int photos) throws SQLException {
        List<String> kinds = SettingsController.proofKinds(c, sheet);
        if (kinds.isEmpty()) {
            return proofs == 0;
        }
        for (String k : kinds) {
            int n = "photo".equals(k) ? photos : proofs - photos;
            if (n <= 0) {
                return true;
            }
        }
        return false;
    }

    /** A deferral asked for: who asks, on which sheet, and the date the claim is deferred until. */
    record Defer(String sheet, String user, String until) {
    }

    /**
     * POST /api/claims/{id}/defer {sheet, user, until} -> the claim. An OPEN claim outside every closed period is
     * deferred until a date after the sheet's today: until the sheet's today reaches it, the claim counts in no
     * total, is not overdue, cannot be settled and is left unbound by a statement. A deferral not allowed is
     * refused (400/409) and writes nothing.
     */
    public static void defer(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Defer body = ctx.bodyAsClass(Defer.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate until;
        try {
            until = LocalDate.parse(trimmed(body.until()));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The deferred-until date must be a date (YYYY-MM-DD)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            Claim claim;
            String personName;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, c.due_by, c.proofs "
                            + "FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString(), List.of(), until.toString(), rs.getInt(14));
                    personName = rs.getString(6);
                }
            }
            if (!claim.status().equals("OPEN")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be deferred");
            }
            LocalDate today = SheetController.today(sheet);
            if (!until.isAfter(today)) {
                c.rollback();
                throw new ConflictResponse("A claim can only be deferred to a date after the sheet's today");
            }
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET deferred_until = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(until));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            ClaimLog.version(c, sheet, id);
            Audit.record("CLAIM_DEFERRED sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + claim.amount() + " date=" + claim.date() + numbered(claim.number())
                    + " until=" + until);
            rollup.audit(c, sheet, user);
            c.commit();
            ctx.json(claim.withLog(ClaimLog.of(c, sheet, id)).withSplitFrom(splitFrom(c, sheet, id)));
        }
    }

    /**
     * POST /api/claims/{id}/hold {sheet, user} -> the claim. Toggles whether an OPEN or PENDING claim is held:
     * CLAIM_HELD when it was not, CLAIM_RELEASED when it was. A held claim still counts in every
     * total, as a held person's claims do. A claim in any other status is refused (409)
     * and writes nothing.
     */
    public static void hold(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        ChangeStatus body = ctx.bodyAsClass(ChangeStatus.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            Claim claim;
            String personName;
            boolean held;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, c.due_by, c.deferred_until, c.proofs, c.held "
                            + "FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    held = rs.getBoolean(16);
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(14)), rs.getInt(15));
                    personName = rs.getString(6);
                }
            }
            if (!Rollup.isOpen(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be held or released");
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET held = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBoolean(1, !held);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.record((held ? "CLAIM_RELEASED" : "CLAIM_HELD") + " sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + claim.amount() + " date=" + claim.date() + numbered(claim.number()));
            rollup.audit(c, sheet, user);
            c.commit();
            ctx.json(claim.withLog(ClaimLog.of(c, sheet, id)).withSplitFrom(splitFrom(c, sheet, id)).withHeld(!held));
        }
    }

    /**
     * POST /api/claims/{id}/remind {sheet, user} -> the claim. An OPEN or PENDING claim is reminded once per
     * sheet-today: REMIND is written and the claim's reminded date becomes the sheet's today. A second reminder
     * on the same day, or one on a claim in any other status, is refused (409) and writes nothing.
     */
    public static void remind(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        ChangeStatus body = ctx.bodyAsClass(ChangeStatus.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Claim claim;
            String personName;
            LocalDate remindedOn;
            boolean escalated;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, c.due_by, c.deferred_until, c.proofs, c.reminded_on, c.escalated "
                            + "FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(14)), rs.getInt(15));
                    personName = rs.getString(6);
                    remindedOn = rs.getDate(16) == null ? null : rs.getDate(16).toLocalDate();
                    escalated = rs.getBoolean(17);
                }
            }
            if (!claim.status().equals("OPEN") && !claim.status().equals("PENDING")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be reminded");
            }
            LocalDate today = SheetController.today(sheet);
            if (today.equals(remindedOn)) {
                c.rollback();
                throw new ConflictResponse("The claim was already reminded on " + today);
            }
            Integer gap = SettingsController.escalateAfter(c, sheet);
            boolean escalate = !escalated && gap != null && remindedOn != null
                    && java.time.temporal.ChronoUnit.DAYS.between(remindedOn, today) >= gap;
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET reminded_on = ?, escalated = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setBoolean(2, escalated || escalate);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            String named = " person=" + personName + " amount=" + claim.amount() + " date=" + claim.date() + numbered(claim.number());
            Audit.record("REMIND sheet=" + sheet + " by=" + user + named);
            if (escalate) {
                Audit.record("ESCALATE sheet=" + sheet + " by=" + user + named);
            }
            c.commit();
            ctx.json(new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(), claim.status(),
                    claim.number(), claim.due(), claim.openedBy(), claim.stated(), claim.statedDue(), claim.corrects(),
                    claim.dueBy(), ClaimLog.of(c, sheet, id), claim.deferredUntil(), claim.proofs(), splitFrom(c, sheet, id),
                    null, null, today.toString()));
        }
    }

    /**
     * POST /api/claims/{id}/waive {sheet, user} -> the claim. A steward waives the late charge of an OPEN or PENDING
     * claim: from then on (the sheet's today) it bears no late charge, whatever its overdue state. CLAIM_WAIVED is
     * written naming the claim. A waiver by anyone else, of a claim in any other status, or of a claim already
     * waived is refused (409) and writes nothing.
     */
    public static void waive(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        ChangeStatus body = ctx.bodyAsClass(ChangeStatus.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            Claim claim;
            String personName;
            boolean waived;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, c.due_by, c.deferred_until, c.proofs, c.waived "
                            + "FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(14)), rs.getInt(15));
                    personName = rs.getString(6);
                    waived = rs.getBoolean(16);
                }
            }
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                c.rollback();
                throw new ConflictResponse("Only a steward can waive a claim's late charge");
            }
            if (!claim.status().equals("OPEN") && !claim.status().equals("PENDING")) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim's late charge cannot be waived");
            }
            if (waived) {
                c.rollback();
                throw new ConflictResponse("The claim's late charge is already waived");
            }
            LocalDate today = SheetController.today(sheet);
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET waived = TRUE, waived_on = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, today == null ? null : Date.valueOf(today));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.record("CLAIM_WAIVED sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + claim.amount() + " date=" + claim.date() + numbered(claim.number()));
            rollup.audit(c, sheet, user);
            c.commit();
            ctx.json(claim.withLog(ClaimLog.of(c, sheet, id)).withSplitFrom(splitFrom(c, sheet, id)).withWaived(true));
        }
    }

    /** A re-dating asked for: who asks, on which sheet, and the claim's new date. */
    record Redate(String sheet, String user, String date) {
    }

    /**
     * POST /api/claims/{id}/redate {sheet, user, date} -> the claim. Only a steward re-dates an OPEN or PENDING claim
     * whose due-by is outside every closed period to a date (its own date included) not after its person's retirement.
     * Its due-by stays as it was fixed and a figure a statement bound it to stays bound; so its period, which
     * follows its due-by, and its number stay too. A re-dating not allowed is refused (400/409) and writes nothing.
     */
    public static void redate(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Redate body = ctx.bodyAsClass(Redate.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate date = redateDate(body.date());
        ctx.json(redateOne(sheet, user, id, date));
    }

    /** The new date of a re-dating; one that is not a date is a bad request. */
    private static LocalDate redateDate(String raw) {
        try {
            return LocalDate.parse(trimmed(raw));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The new date must be a date (YYYY-MM-DD)");
        }
    }

    /**
     * Re-date claim {@code id} to {@code date} in its own transaction by the rules of re-dating one claim and return
     * it; a re-dating not allowed is refused (an HTTP error response) and writes nothing.
     */
    private static Claim redateOne(String sheet, String user, long id, LocalDate date) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            Claim claim;
            String personName;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, c.due_by, c.deferred_until, c.proofs "
                            + "FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(14)), rs.getInt(15));
                    personName = rs.getString(6);
                }
            }
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                c.rollback();
                throw new ConflictResponse("Only a steward can re-date a claim");
            }
            if (!List.of("OPEN", "PENDING").contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot be re-dated");
            }
            LocalDate old = LocalDate.parse(claim.date());
            // The claim's period is that of its due-by, which a re-dating leaves as it was fixed: so does its number.
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            PersonController.refuseIfRetired(c, claim.personId(), sheet, date);
            String number = claim.number();
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET claim_date = ?, claim_number = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, number);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            ClaimLog.version(c, sheet, id);
            Audit.record("CLAIM_REDATED sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + claim.amount() + " date=" + date + numbered(number)
                    + " old=" + old + " new=" + date);
            rollup.audit(c, sheet, user);
            c.commit();
            Claim redated = new Claim(id, claim.personId(), claim.amount(), date.toString(), claim.note(), claim.status(), number,
                    claim.due(), claim.openedBy(), claim.stated(), claim.statedDue(), claim.corrects(), claim.dueBy(), List.of(),
                    claim.deferredUntil(), claim.proofs());
            return redated.withLog(ClaimLog.of(c, sheet, id)).withSplitFrom(splitFrom(c, sheet, id));
        }
    }

    /** A due-by set directly: who asks, on which sheet, and the claim's new due-by. */
    record SetDueBy(String sheet, String user, String date) {
    }

    /**
     * POST /api/claims/{id}/due-by {sheet, user, date} -> the claim. Only a steward sets the due-by of a DRAFT, OPEN or
     * PENDING claim, neither from nor into a closed period. A due-by set this way stays as set (a holiday added later
     * does not move it); overdue, the late charge, grace and the claim's period follow it. Its number stays as it was.
     * A setting not allowed is refused (400/409) and writes nothing.
     */
    public static void setDueBy(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        SetDueBy body = ctx.bodyAsClass(SetDueBy.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate dueBy;
        try {
            dueBy = LocalDate.parse(trimmed(body.date()));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The new due-by must be a date (YYYY-MM-DD)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            Claim claim;
            String personName;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, c.due_by, c.deferred_until, c.proofs "
                            + "FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                            rs.getBoolean(10), moneyOrNull(rs.getBigDecimal(11)), rs.getString(12),
                            rs.getDate(13).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(14)), rs.getInt(15));
                    personName = rs.getString(6);
                }
            }
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                c.rollback();
                throw new ConflictResponse("Only a steward can set a claim's due-by");
            }
            if (!List.of("DRAFT", "OPEN", "PENDING").contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim's due-by cannot be set");
            }
            LocalDate old = LocalDate.parse(claim.dueBy());
            PeriodController.refuseIfClosed(c, sheet, old);
            PeriodController.refuseIfClosed(c, sheet, dueBy);
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(dueBy));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            ClaimLog.version(c, sheet, id);
            Audit.record("CLAIM_DUE_BY_SET sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + claim.amount() + " date=" + claim.date() + numbered(claim.number())
                    + " old=" + old + " new=" + dueBy);
            rollup.audit(c, sheet, user);
            c.commit();
            Claim set = new Claim(id, claim.personId(), claim.amount(), claim.date(), claim.note(), claim.status(), claim.number(),
                    claim.due(), claim.openedBy(), claim.stated(), claim.statedDue(), claim.corrects(), dueBy.toString(), List.of(),
                    claim.deferredUntil(), claim.proofs());
            ctx.json(set.withLog(ClaimLog.of(c, sheet, id)).withSplitFrom(splitFrom(c, sheet, id)));
        }
    }

    /** A bulk re-dating asked for: who asks, on which sheet, the claims selected and their new date. */
    record BulkRedate(String sheet, String user, List<Long> ids, String date) {
    }

    /** What a bulk re-dating did: how many it re-dated and refused, and the claims it re-dated. */
    record BulkRedated(int redated, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/claims/bulk-redate {sheet, user, ids, date} -> {redated, refused, claims}. Each selected claim is
     * re-dated on its own by the rules of re-dating one claim, in list order (people in list order, a person's
     * newest claim first); one the re-dating is refused for is left as it is and counted as refused.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        BulkRedate body = ctx.bodyAsClass(BulkRedate.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate date = redateDate(body.date());
        Bulk done = bulkEach(sheet, user, body.ids(), id -> redateOne(sheet, user, id, date));
        ctx.json(new BulkRedated(done.claims().size(), done.refused(), done.claims()));
    }

    /** A split asked for: who asks, on which sheet, and the amount split off. */
    record Split(String sheet, String user, String amount) {
    }

    /**
     * POST /api/claims/{id}/split {sheet, user, amount} -> {claim, split}. An OPEN claim outside every closed period, not
     * deferred, has an amount (more than 0.00 and less than its own) split off: it keeps the rest and loses any figure a
     * statement bound it to; a new OPEN claim with the split-off amount, the same date and note, the sheet's next number,
     * opened by the user (whose role must be allowed to open a claim) and due by the terms in force on the date, names the
     * original's number as the claim it was split from. A split not allowed is refused (400/409) and writes nothing.
     */
    public static void split(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Split body = ctx.bodyAsClass(Split.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String amountText = trimmed(body.amount());
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount must be a number with up to two decimals");
        }
        BigDecimal part = new BigDecimal(amountText).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            Split2 done = splitIn(c, sheet, user, id, part);
            rollup.audit(c, sheet, user);
            c.commit();
            ctx.json(Map.of("claim", done.kept(), "split", done.made()));
        }
    }

    /**
     * POST /api/claims/{id}/settle-part {sheet, user, amount} -> {claim, split}. An OPEN claim has the amount split off
     * by the rules of the split button and the claim split off settled at once by the user by the rules of the settle
     * button (to PENDING when the clerk limit says so), the four-eyes rules and the proof rule judged on the original
     * claim. If either would be refused, the whole action is refused (400/409) and writes nothing.
     */
    public static void settlePart(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Split body = ctx.bodyAsClass(Split.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String amountText = trimmed(body.amount());
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount must be a number with up to two decimals");
        }
        BigDecimal part = new BigDecimal(amountText).setScale(2);
        Audit.hold();
        boolean kept = false;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Judge judge = judgeOf(c, sheet, id);
                Rollup rollup = Rollup.of(c, sheet);
                Split2 done = splitIn(c, sheet, user, id, part);
                rollup.audit(c, sheet, user);
                Rollup settled = Rollup.of(c, sheet);
                Claim made = move(c, sheet, user, done.made().id(), TRANSITIONS.get("settle"), "", judge);
                settled.audit(c, sheet, user);
                c.commit();
                kept = true;
                ctx.json(Map.of("claim", done.kept(), "split", made.withLateEntry(done.made().lateEntry()).withTags(done.made().tags())));
            } finally {
                if (!kept) {
                    c.rollback();
                }
            }
        } finally {
            if (kept) {
                Audit.release();
            } else {
                Audit.discard();
            }
        }
    }

    /** What a settle of a part of claim {@code id} is judged on: the claim's opener, last editor, proofs and settle due. */
    private static Judge judgeOf(Connection c, String sheet, long id) throws SQLException {
        Claim claim;
        LocalDate roundDate;
        String editedBy;
        int photos;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, c.claim_number, c.settled_due, c.opened_by, c.stated, c.stated_due, c.corrects, "
                        + Rollup.ROUND_DATE + ", c.due_by, c.deferred_until, c.proofs, c.edited_by, c.proof_photos FROM claim c "
                        + "JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim on this sheet");
                }
                claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                        rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                        rs.getString(6), moneyOrNull(rs.getBigDecimal(7)), rs.getString(8),
                        rs.getBoolean(9), moneyOrNull(rs.getBigDecimal(10)), rs.getString(11),
                        rs.getDate(13).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(14)), rs.getInt(15));
                roundDate = rs.getDate(12).toLocalDate();
                editedBy = rs.getString(16);
                photos = rs.getInt(17);
            }
        }
        String grade = Grades.of(c, claim.personId(), sheet).on(LocalDate.parse(claim.date()));
        BigDecimal due = liveDueOf(c, sheet, claim, grade, roundDate);
        return new Judge(claim.openedBy(), editedBy, claim.proofs(), photos, due);
    }

    /** What a split did: the original claim as kept, and the claim split off it. */
    record Split2(Claim kept, Claim made) {
    }

    /**
     * Split {@code part} off claim {@code id} within the caller's transaction by the rules of the split button
     * (its audit lines written, not the rollup's); a split not allowed is refused (an HTTP error response) and the
     * transaction rolled back.
     */
    private static Split2 splitIn(Connection c, String sheet, String user, long id, BigDecimal part) throws SQLException {
        Claim claim;
        String personName;
        String tags;
        boolean deferred;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, c.opened_by, c.corrects, c.due_by, c.deferred_until, "
                        + Rollup.DEFERRED + ", c.proofs, c.split_from, c.tags FROM claim c "
                        + "JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such claim on this sheet");
                }
                claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                        rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                        rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(9),
                        false, null, rs.getString(10), rs.getDate(11).toLocalDate().toString(), List.of(),
                        dateOrNull(rs.getDate(12)), rs.getInt(14), rs.getString(15));
                tags = rs.getString(16);
                personName = rs.getString(6);
                deferred = rs.getBoolean(13);
            }
        }
        if (!claim.status().equals("OPEN")) {
            c.rollback();
            throw new ConflictResponse("A " + claim.status() + " claim cannot be split");
        }
        if (deferred) {
            c.rollback();
            throw new ConflictResponse("The claim is deferred until " + claim.deferredUntil());
        }
        LocalDate date = LocalDate.parse(claim.date());
        // A split is judged by the original claim alone: its due-by's period.
        PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
        if (!SettingsController.allowed(c, sheet, user, SettingsController.PERM_OPEN)) {
            c.rollback();
            throw new ConflictResponse("The user's role may not open a claim");
        }
        BigDecimal whole = new BigDecimal(claim.amount());
        if (part.signum() <= 0 || part.compareTo(whole) >= 0) {
            c.rollback();
            throw new ConflictResponse("The amount split off must be more than 0.00 and less than the claim's amount");
        }
        BigDecimal rest = whole.subtract(part).setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL WHERE id = ? AND sheet_id = ?")) {
            ps.setBigDecimal(1, rest);
            ps.setLong(2, id);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        ClaimLog.version(c, sheet, id);
        int terms = SettingsController.terms(c, sheet, claim.personId(), date);
        LocalDate dueBy = HolidayController.dueBy(c, sheet, date, terms);
        // The split-off claim is OPEN, so it has no number until it is settled.
        String number = null;
        // The split-off claim is a late entry when its own due-by falls in a soft-closed period.
        boolean late = PeriodController.softClosed(c, sheet, dueBy);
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
            ps.setBoolean(10, late);
            ps.setString(11, tags);
            ps.setInt(12, terms);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
        }
        ClaimLog.Entry opened = ClaimLog.write(c, sheet, newId, "OPEN", user);
        Audit.record("CLAIM_SPLIT sheet=" + sheet + " by=" + user + " person=" + personName
                + " amount=" + money(rest) + " date=" + claim.date() + numbered(claim.number())
                + " into=" + (number == null ? "" : number));
        Audit.record("CLAIM_OPENED sheet=" + sheet + " by=" + user + " person=" + personName
                + " amount=" + money(part) + " date=" + claim.date() + numbered(number));
        Claim kept = new Claim(id, claim.personId(), money(rest), claim.date(), claim.note(), claim.status(), claim.number(),
                claim.due(), claim.openedBy(), false, null, claim.corrects(), claim.dueBy(), ClaimLog.of(c, sheet, id),
                claim.deferredUntil(), claim.proofs(), claim.splitFrom());
        Claim made = new Claim(newId, claim.personId(), money(part), claim.date(), claim.note(), "OPEN", number,
                null, user, false, null, null, dueBy.toString(), List.of(opened), null, 0, claim.number()).withLateEntry(late).withTags(tags);
        return new Split2(kept, made);
    }

    /** The number of the claim {@code id} was split from; null for one not split off another. */
    private static String splitFrom(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT split_from FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** How many of claim {@code id}'s proofs are photos. */
    private static int proofPhotos(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT proof_photos FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** A bulk open asked for: who asks, on which sheet, and the claims selected. */
    record BulkOpen(String sheet, String user, List<Long> ids) {
    }

    /** What a bulk open did: how many it opened and refused, and the claims it opened. */
    record BulkOpened(int opened, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/claims/bulk-open {sheet, user, ids} -> {opened, refused, claims}. Each selected claim is
     * opened on its own, in list order (people in list order, a person's newest claim first), so each
     * takes the sheet's next number; one the open is refused for is left as it is and counted as refused.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        BulkOpen body = ctx.bodyAsClass(BulkOpen.class);
        Bulk done = bulk(body.sheet(), body.user(), body.ids(), TRANSITIONS.get("open"));
        ctx.json(new BulkOpened(done.claims().size(), done.refused(), done.claims()));
    }

    /** A bulk void asked for: who asks, on which sheet, the claims selected and the void reason chosen (blank for none). */
    record BulkVoid(String sheet, String user, List<Long> ids, String reason) {
    }

    /** What a bulk void did: how many it voided and refused, and the claims it voided. */
    record BulkVoided(int voided, int refused, List<Claim> claims) {
    }

    /**
     * POST /api/claims/bulk-void {sheet, user, ids, reason} -> {voided, refused, claims}. Each selected claim is
     * voided on its own exactly as the row's void does (with the reason given), in list order (people in list order,
     * a person's newest claim first); one the void is refused for is left as it is and counted as refused.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        BulkVoid body = ctx.bodyAsClass(BulkVoid.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String reason = trimmed(body.reason());
        Transition t = TRANSITIONS.get("void");
        Bulk done = bulkEach(sheet, user, body.ids(), id -> transition(sheet, user, id, t, reason));
        ctx.json(new BulkVoided(done.claims().size(), done.refused(), done.claims()));
    }

    /** A bulk settle asked for: who asks, on which sheet, and the claims selected. */
    record BulkSettle(String sheet, String user, List<Long> ids) {
    }

    /** What a bulk settle did: how many it settled (a claim that went to PENDING counts) and refused, and those claims. */
    record BulkSettled(int settled, int refused, List<Claim> claims, Integer batch) {
    }

    /** GET /api/sheets/{sheet}/settle-batch -> {last}: the number of the sheet's last settle batch, null for none. */
    public static void lastBatch(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        Integer last = null;
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT settle_batches FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getInt(1) > 0) {
                    last = rs.getInt(1);
                }
            }
        }
        ctx.json(java.util.Collections.singletonMap("last", last));
    }

    /** Number the claims a bulk settle settled as the sheet's next batch, and give that number. */
    private static int numberBatch(String sheet, List<Claim> settled) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET settle_batches = settle_batches + 1 WHERE id = ?")) {
                    ps.setString(1, sheet);
                    ps.executeUpdate();
                }
                int batch;
                try (PreparedStatement ps = c.prepareStatement("SELECT settle_batches FROM sheet WHERE id = ?")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        batch = rs.getInt(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET settle_batch = ? WHERE id = ? AND sheet_id = ?")) {
                    for (Claim claim : settled) {
                        ps.setInt(1, batch);
                        ps.setLong(2, claim.id());
                        ps.setString(3, sheet);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                c.commit();
                return batch;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/claims/bulk-settle {sheet, user, ids} -> {settled, refused, claims}. Each selected claim is
     * settled on its own by the rules of settling one claim, in list order (people in list order, a person's
     * newest claim first); one that goes to PENDING counts as settled. All or nothing: if the settle would be
     * refused for any one, none is settled, every one counts as refused and nothing is written. Otherwise,
     * after the claims' own lines, BATCH_SETTLED batch= count= total= (the SETTLED claims' frozen figures) is written.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        BulkSettle body = ctx.bodyAsClass(BulkSettle.class);
        Transition settle = TRANSITIONS.get("settle");
        // All or nothing: first try every selected claim without keeping anything (no store write, no audit
        // line); if any one would be refused, none is settled and every one counts as refused.
        Bulk trial;
        DRY_RUN.set(true);
        Audit.mute(true);
        try {
            trial = bulk(body.sheet(), body.user(), body.ids(), settle);
        } finally {
            Audit.mute(false);
            DRY_RUN.remove();
        }
        if (trial.refused() > 0 || trial.claims().isEmpty()) {
            ctx.json(new BulkSettled(0, trial.refused() + trial.claims().size(), List.of(), null));
            return;
        }
        Bulk done = bulk(body.sheet(), body.user(), body.ids(), settle);
        if (done.claims().isEmpty()) {
            ctx.json(new BulkSettled(0, done.refused(), done.claims(), null));
            return;
        }
        String sheet = trimmed(body.sheet());
        int batch = numberBatch(sheet, done.claims());
        BigDecimal total = BigDecimal.ZERO;
        for (Claim claim : done.claims()) {
            if ("SETTLED".equals(claim.status()) && claim.due() != null) {
                total = total.add(new BigDecimal(claim.due()));
            }
        }
        Audit.record("BATCH_SETTLED sheet=" + sheet + " by=" + trimmed(body.user()) + " batch=" + batch
                + " count=" + done.claims().size() + " total=" + money(total));
        List<Claim> settled = done.claims().stream().map(claim -> claim.withBatch(batch)).toList();
        ctx.json(new BulkSettled(settled.size(), done.refused(), settled, batch));
    }

    /** Set while a bulk settle tries its claims: a transition then checks and works, but keeps nothing. */
    private static final ThreadLocal<Boolean> DRY_RUN = ThreadLocal.withInitial(() -> false);

    /** What a bulk status change did: the claims it moved, and how many it refused. */
    private record Bulk(List<Claim> claims, int refused) {
    }

    /**
     * Move each selected claim on by {@code t}, each in its own transaction, in list order; a claim the
     * change is refused for (or one not on this sheet) is left as it is and counted as refused.
     */
    private static Bulk bulk(String rawSheet, String rawUser, List<Long> ids, Transition t) throws SQLException {
        String sheet = trimmed(rawSheet);
        String user = trimmed(rawUser);
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return bulkEach(sheet, user, ids, id -> transition(sheet, user, id, t, ""));
    }

    /** One claim's change in a bulk action: the claim changed, or an HTTP error response when refused. */
    @FunctionalInterface
    private interface BulkStep {
        Claim apply(long id) throws SQLException;
    }

    /**
     * Apply {@code step} to each selected claim, each in its own transaction, in list order; a claim the
     * change is refused for (or one not on this sheet) is left as it is and counted as refused.
     */
    private static Bulk bulkEach(String sheet, String user, List<Long> ids, BulkStep step) throws SQLException {
        List<Long> selected = ids == null ? List.of() : ids.stream().distinct().toList();
        if (SettingsController.isViewer(sheet, user) || SheetController.archived(sheet)) {
            // a viewer, or anyone on an archived sheet, changes nothing: every item is refused
            return new Bulk(List.of(), selected.size());
        }
        List<Long> ordered = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT c.id FROM claim c JOIN person p ON p.id = c.person_id WHERE c.sheet_id = ? ORDER BY p.list_position, p.id, c.listed DESC, c.id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (selected.contains(rs.getLong(1))) {
                        ordered.add(rs.getLong(1));
                    }
                }
            }
        }
        List<Claim> moved = new ArrayList<>();
        int refused = selected.size() - ordered.size(); // a claim not on this sheet cannot be moved
        for (long id : ordered) {
            try {
                moved.add(step.apply(id));
            } catch (HttpResponseException e) {
                refused++;
            }
        }
        return new Bulk(moved, refused);
    }

    /**
     * Move claim {@code id} on by {@code t} in its own transaction and return it; a change the claim does
     * not allow is refused (an HTTP error response) and writes nothing.
     */
    private static Claim transition(String sheet, String user, long id, Transition t, String reason) throws SQLException {
        return transition(sheet, user, id, t, reason, null);
    }

    /** As {@link #transition(String, String, long, Transition, String)}, a settle made as of {@code asOf} when given. */
    private static Claim transition(String sheet, String user, long id, Transition t, String reason, SettleAsOf asOf) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            Claim moved = move(c, sheet, user, id, t, reason, null, asOf);
            rollup.audit(c, sheet, user);
            if (DRY_RUN.get()) {
                c.rollback();
            } else {
                c.commit();
            }
            return moved;
        }
    }

    /**
     * Move claim {@code id} on by {@code t} within the caller's transaction (its own audit line written, not the
     * rollup's); a change the claim does not allow is refused (an HTTP error response) and the transaction rolled back.
     */
    private static Claim move(Connection c, String sheet, String user, long id, Transition t, String reason) throws SQLException {
        return move(c, sheet, user, id, t, reason, null);
    }

    /**
     * What a settle is judged on in place of the claim settled: a part-settle judges the four-eyes rules and the
     * proof rule on the claim the part was split from (its opener, last editor, proofs and settle due).
     */
    private record Judge(String openedBy, String editedBy, int proofs, int photos, BigDecimal due) {
    }

    /** As {@link #move(Connection, String, String, long, Transition, String)}, judged on {@code judge} when given. */
    private static Claim move(Connection c, String sheet, String user, long id, Transition t, String reason, Judge judge) throws SQLException {
        return move(c, sheet, user, id, t, reason, judge, null);
    }

    /** As {@link #move(Connection, String, String, long, Transition, String, Judge)}; a settle with {@code asOf}
     *  freezes the claim's due as it stood at the end of that day, and its CLAIM_SETTLED line ends with on=. */
    private static Claim move(Connection c, String sheet, String user, long id, Transition t, String reason, Judge judge, SettleAsOf asOf) throws SQLException {
        {
            Claim claim;
            String personName;
            String grade;
            LocalDate roundDate;
            boolean deferred;
            String editedBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name, c.claim_number, c.settled_due, p.grade, c.opened_by, c.stated, c.stated_due, c.corrects, "
                            + Rollup.ROUND_DATE + ", c.due_by, c.deferred_until, " + Rollup.DEFERRED + ", c.proofs, c.edited_by FROM claim c "
                            + "JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    claim = new Claim(id, rs.getLong(1), money(rs.getBigDecimal(2)),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5),
                            rs.getString(7), moneyOrNull(rs.getBigDecimal(8)), rs.getString(10),
                            rs.getBoolean(11), moneyOrNull(rs.getBigDecimal(12)), rs.getString(13),
                            rs.getDate(15).toLocalDate().toString(), List.of(), dateOrNull(rs.getDate(16)), rs.getInt(18));
                    personName = rs.getString(6);
                    roundDate = rs.getDate(14).toLocalDate();
                    deferred = rs.getBoolean(17);
                    editedBy = rs.getString(19);
                }
            }
            // The grade in force on the claim's date finds its rate.
            grade = Grades.of(c, claim.personId(), sheet).on(LocalDate.parse(claim.date()));
            PeriodController.refuseIfClosed(c, sheet, LocalDate.parse(claim.dueBy()));
            if (!t.from().contains(claim.status())) {
                c.rollback();
                throw new ConflictResponse("A " + claim.status() + " claim cannot become " + t.to());
            }
            // The sheet's permission matrix decides which roles may open, settle or void a claim.
            if (t.permission() != null && !SettingsController.allowed(c, sheet, user, t.permission())) {
                c.rollback();
                throw new ConflictResponse("The user's role may not " + t.permission() + " a claim");
            }
            // A deferred claim cannot be settled until the sheet's today reaches the date it is deferred until.
            if (t.to().equals("SETTLED") && deferred) {
                c.rollback();
                throw new ConflictResponse("The claim is deferred until " + claim.deferredUntil());
            }
            // Four eyes: the user who opened a claim may not settle it.
            if (t.to().equals("SETTLED") && user.equals(judge != null ? judge.openedBy() : claim.openedBy())) {
                c.rollback();
                throw new ConflictResponse("The user who opened a claim cannot settle it");
            }
            // Four eyes: nor may the user who last edited it.
            if (t.to().equals("SETTLED") && user.equals(judge != null ? judge.editedBy() : editedBy)) {
                c.rollback();
                throw new ConflictResponse("The user who last edited a claim cannot settle it");
            }
            // A DELETED claim is restored only on the sheet's today it was deleted (its status log's last DELETED date).
            if (t.to().equals("DRAFT") && claim.status().equals("DELETED")) {
                LocalDate deletedOn = null;
                for (ClaimLog.Entry e : ClaimLog.of(c, sheet, id)) {
                    if (e.status().equals("DELETED")) {
                        deletedOn = LocalDate.parse(e.date());
                    }
                }
                LocalDate today = sheetToday(c, sheet);
                if (deletedOn == null || today == null || !today.equals(deletedOn)) {
                    c.rollback();
                    throw new ConflictResponse("A deleted claim can be restored only on the day it was deleted");
                }
                // A restored correction may not exceed what remains of the claim it corrects.
                if (claim.corrects() != null) {
                    BigDecimal target = null;
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT amount FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_number = ? AND status = 'SETTLED'")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, claim.personId());
                        ps.setString(3, claim.corrects());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                target = rs.getBigDecimal(1);
                            }
                        }
                    }
                    if (target != null) {
                        try {
                            refuseIfOverCorrecting(c, sheet, claim.personId(), claim.corrects(), target, new BigDecimal(claim.amount()), id);
                        } catch (ConflictResponse e) {
                            c.rollback();
                            throw e;
                        }
                    }
                }
            }
            // A SETTLED claim is voided only by a steward, within VOID_SETTLED_DAYS of the sheet's today it was last
            // settled on (its status log's SETTLED date); it keeps its number and its frozen figure, which leaves every total.
            boolean voidingSettled = t.to().equals("VOID") && claim.status().equals("SETTLED");
            if (voidingSettled) {
                if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                    c.rollback();
                    throw new ConflictResponse("Only a steward can void a settled claim");
                }
                LocalDate settledOn = null;
                for (ClaimLog.Entry e : ClaimLog.of(c, sheet, id)) {
                    if (e.status().equals("SETTLED")) {
                        settledOn = LocalDate.parse(e.date());
                    }
                }
                LocalDate today = sheetToday(c, sheet);
                if (settledOn == null || today == null || today.isAfter(settledOn.plusDays(VOID_SETTLED_DAYS))) {
                    c.rollback();
                    throw new ConflictResponse("A settled claim can be voided only within " + VOID_SETTLED_DAYS + " days of its settlement");
                }
            }
            // While the sheet has void reasons, a claim is voided only with one chosen from them; it keeps the reason.
            boolean voiding = t.to().equals("VOID");
            String voidReason = null;
            if (voiding) {
                List<String> reasons = VoidReasonController.of(c, sheet);
                if (!reasons.isEmpty()) {
                    if (reason.isEmpty()) {
                        c.rollback();
                        throw new BadRequestResponse("Choose a reason to void the claim");
                    }
                    if (!reasons.contains(reason)) {
                        c.rollback();
                        throw new ConflictResponse("That reason is not on the sheet's list of void reasons");
                    }
                    voidReason = reason;
                }
            }
            boolean approving = t.event().equals("CLAIM_APPROVED");
            boolean rejecting = t.event().equals("CLAIM_REJECTED");
            // Only a steward, or the person's approver, approves or rejects a PENDING claim, and the user who
            // opened it may not approve it.
            if ((approving || rejecting)
                    && !SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)
                    && !user.equals(PersonController.approverOf(c, claim.personId()))) {
                c.rollback();
                throw new ConflictResponse("Only a steward can approve or reject a pending claim");
            }
            if (approving && user.equals(claim.openedBy())) {
                c.rollback();
                throw new ConflictResponse("The user who opened a claim cannot approve it");
            }
            if (approving && user.equals(editedBy)) {
                c.rollback();
                throw new ConflictResponse("The user who last edited a claim cannot approve it");
            }
            // Only a steward reviews a REVIEW claim; reviewing opens it.
            boolean reviewing = t.event().equals("CLAIM_REVIEWED");
            if (reviewing && !SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                c.rollback();
                throw new ConflictResponse("Only a steward can review a claim");
            }
            boolean firstOpen = t.event().equals("CLAIM_OPENED");
            boolean opening = firstOpen || reviewing;
            // While a person's flag is in force, only a steward opens a claim of theirs.
            if (firstOpen && PersonController.flagged(c, claim.personId(), sheet)
                    && !SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                c.rollback();
                throw new ConflictResponse("The person is flagged: only a steward can open their claims");
            }
            // A claim whose live due is above the note threshold in force on its date is not opened with an empty note.
            if (firstOpen && (claim.note() == null || claim.note().isBlank())) {
                LocalDate claimDate = LocalDate.parse(claim.date());
                BigDecimal threshold = DatedSettings.of(c, sheet).noteThresholdOn(claimDate);
                if (threshold != null) {
                    BigDecimal live = liveDueOf(c, sheet, claim, grade, roundDate);
                    if (live != null && live.compareTo(threshold) > 0) {
                        c.rollback();
                        throw new ConflictResponse("The claim's due is above the note threshold: add a note first");
                    }
                }
            }
            // A claim whose live due is above the review threshold in force on its date goes to REVIEW when opened,
            // without a number, until a steward reviews it; who opened it is recorded.
            boolean toReview = false;
            if (firstOpen) {
                BigDecimal threshold = DatedSettings.of(c, sheet).reviewThresholdOn(LocalDate.parse(claim.date()));
                if (threshold != null) {
                    BigDecimal live = liveDueOf(c, sheet, claim, grade, roundDate);
                    toReview = live != null && live.compareTo(threshold) > 0;
                }
            }
            String openedBy = firstOpen ? user : claim.openedBy();
            // A claim is numbered when it is settled or approved (below), not when it is opened. A voided claim
            // keeps the number it has; a number is never given out again.
            String number = claim.number();
            if (opening) {
                // Lock the sheet's row, so two opens for one person are counted one at a time.
                lockSheet(c, sheet);
                // The sheet's maximum of open claims: no more of a person's claims are opened once that many are OPEN or PENDING.
                try {
                    refuseIfAtMaxOpen(c, sheet, claim.personId());
                } catch (HttpResponseException e) {
                    c.rollback();
                    throw e;
                }
            }
            if (opening && !toReview) {
                // A period with a cap opens no more of a person's claims due in it once that many are OPEN or PENDING.
                try {
                    PeriodController.refuseIfCapped(c, sheet, claim.personId(), LocalDate.parse(claim.dueBy()));
                } catch (HttpResponseException e) {
                    c.rollback();
                    throw e;
                }
            }
            // Settling fixes the claim's due at its person's grade rate in force on the claim's date; with no rate
            // there is no figure to keep, and the due stays live. A claim bound by a statement settles at its bound figure.
            boolean settling = t.to().equals("SETTLED");
            // The claim rounds by the sheet's policy date, against its own date (a correction: the date of the claim it corrects).
            RoundingMode mode = Rollup.Policy.of(c, sheet).mode(roundDate);
            // A PENDING claim bound by a statement is approved at its bound figure, like any bound claim.
            BigDecimal due = voidingSettled ? (claim.due() == null ? null : new BigDecimal(claim.due()))
                    : !settling ? null
                    : asOf != null ? asOf.due()
                    : claim.stated() ? (claim.statedDue() == null ? null : new BigDecimal(claim.statedDue()))
                    : dueNow(c, sheet, grade, LocalDate.parse(claim.date()), new BigDecimal(claim.amount()), mode, claim.id());
            // Settling freezes the late charge the claim has gathered by the sheet's today into its due; a bound
            // figure already carries its late charge and settles as it is.
            if (settling && due != null && !claim.stated() && asOf == null) {
                LocalDate claimDate = LocalDate.parse(claim.date());
                due = Rollup.Late.of(c, sheet).liveDue(claim.id(), due, new BigDecimal(claim.amount()), Rollup.floor(c, sheet, claimDate),
                        claim.status(), LocalDate.parse(claim.dueBy()), claimDate, grade, mode);
            }
            // A claim whose due is above the proof threshold in force on its date is not settled or approved
            // while it has no proofs; this comes before the clerk limit, so such a claim never goes to PENDING.
            BigDecimal proofDue = judge != null ? judge.due() : due;
            if (settling && proofDue != null && (judge != null ? lacksProof(c, sheet, judge.proofs(), judge.photos())
                    : lacksProof(c, sheet, claim.proofs(), proofPhotos(c, sheet, claim.id())))) {
                BigDecimal threshold = DatedSettings.of(c, sheet).proofThresholdOf(grade, LocalDate.parse(claim.date()));
                if (threshold != null && proofDue.compareTo(threshold) > 0) {
                    c.rollback();
                    throw new ConflictResponse("The claim's due is above the proof threshold: add a proof first");
                }
            }
            // A clerk settles a claim whose due is above the clerk limit in force for it (its person's grade's, else the sheet's) only as far as PENDING: it
            // waits, live, for a steward to approve or reject it. A due of n/a is within any limit; a steward settles anything.
            String to = toReview ? "REVIEW" : t.to();
            String event = toReview ? "CLAIM_REVIEW" : t.event();
            if (settling && !approving && due != null) {
                BigDecimal limit = SettingsController.clerkLimit(c, sheet, claim.personId(), LocalDate.parse(claim.date()));
                if (limit != null && due.compareTo(limit) > 0
                        && !SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                    to = "PENDING";
                    event = "CLAIM_PENDING";
                    settling = false;
                    due = null;
                }
            }
            // Settling or approving gives a claim with no number the next number in its sequence, placed by its due-by;
            // the sheet row is locked so two claims settled at once get consecutive numbers.
            if (to.equals("SETTLED") && number == null) {
                number = nextNumber(c, sheet, LocalDate.parse(claim.dueBy()));
            }
            String stored = number;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET status = ?, claim_number = ?, settled_due = ?, opened_by = ?, void_reason = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, to);
                ps.setObject(2, stored);
                ps.setBigDecimal(3, due);
                ps.setString(4, openedBy);
                ps.setString(5, voidReason);
                ps.setLong(6, id);
                ps.setString(7, sheet);
                ps.executeUpdate();
            }
            ClaimLog.write(c, sheet, id, to, user);
            if (reviewing) {
                Audit.record(event + " sheet=" + sheet + " by=" + user + " person=" + personName
                        + " amount=" + claim.amount() + " date=" + claim.date());
                event = "CLAIM_OPENED";
            }
            Audit.record(event + " sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + claim.amount() + " date=" + claim.date() + numbered(number)
                    + (settling ? " due=" + (due == null ? "n/a" : money(due)) : "")
                    + (rejecting ? " reason=" + reason : "")
                    + (voidingSettled ? " reversed=" + (due == null ? "n/a" : money(due)) : "")
                    + (voidReason != null ? " reason=" + voidReason : "")
                    + (settling && asOf != null ? " on=" + asOf.on() : ""));
            if (settling) {
                Watches.notify(c, sheet, user, claim.personId(), personName, number);
            }
            return new Claim(id, claim.personId(), claim.amount(), claim.date(), claim.note(), to, stored,
                    moneyOrNull(due), openedBy, claim.stated(), claim.statedDue(), claim.corrects(), claim.dueBy(), ClaimLog.of(c, sheet, id),
                    claim.deferredUntil(), claim.proofs(), splitFrom(c, sheet, id));
        }
    }

    /** A claim's live due as it would be opened: its bound figure, else its rate figure, raised to the floor, plus its late charge; null for none. */
    private static BigDecimal liveDueOf(Connection c, String sheet, Claim claim, String grade, LocalDate roundDate) throws SQLException {
        LocalDate claimDate = LocalDate.parse(claim.date());
        RoundingMode mode = Rollup.Policy.of(c, sheet).mode(roundDate);
        if (claim.stated()) {
            // a bound figure is the due as shown when the statement was taken, late charge included
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        BigDecimal figure = dueNow(c, sheet, grade, claimDate, new BigDecimal(claim.amount()), mode, claim.id());
        return Rollup.Late.of(c, sheet).liveDue(claim.id(), figure, new BigDecimal(claim.amount()),
                Rollup.floor(c, sheet, claimDate), claim.status(), LocalDate.parse(claim.dueBy()), claimDate, grade, mode);
    }

    /** The sheet's today; null when it has none. */
    private static LocalDate sheetToday(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /**
     * The due on {@code amount} at {@code grade}'s rate on the sheet in force on {@code date} (the rate
     * whose from-date is the latest on or before it, unless its to-date is before it; one with no from-date
     * applies from the beginning of time): amount x rate / 100, rounded to two decimals by {@code mode} (the claim's rounding) — the rate
     * figure, before the floor and any late charge (see {@link Rollup.Late#liveDue}); null when no rate applies. The
     * grade's rate rows are locked so they cannot change between being read and the settle being committed.
     */
    static BigDecimal dueNow(Connection c, String sheet, String grade, LocalDate date, BigDecimal amount,
            RoundingMode mode, Long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pct FROM rate WHERE sheet_id = ? AND grade = ? ORDER BY from_key FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.executeQuery().close();
        }
        // a rate applies through its to-date; past it, with no later rate, there is none. None in force on the sheet:
        // its parent's, then the parent's parent ... (up to three levels). For claim {@code claimId}, a forward-only rate
        // saved after it was added is left out (null: the rate in force).
        BigDecimal pct = Rollup.rateOn(Rollup.rates(c, sheet), grade, date, claimId);
        return pct == null ? null : amount.multiply(pct).movePointLeft(2).setScale(2, mode);
    }

    /**
     * The number an opened claim takes, under a lock on the sheet's row (within the caller's transaction).
     * While the sheet's period numbering from is set and its today is on or after it, the claim is numbered
     * within the period its due-by falls in, {@code <period name>-<n>}, or {@code X-<n>} for a claim in no
     * period; otherwise it takes the next sheet-wide number of the fiscal year its due-by falls in (by the
     * sheet's fiscal start month), {@code FY<yyyy>-<n>}, counting from 1 in each fiscal year, the sequence
     * shared by the sheets of a tree.
     */
    /** Lock the sheet's row within the caller's transaction. */
    /** Refuse (409) opening a claim of the person when the sheet has a maximum of open claims and they already
     *  have that many OPEN or PENDING; within the caller's transaction, after it has locked the sheet's row. */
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
                if (rs.getLong(1) >= max) {
                    throw new ConflictResponse("The person already has " + max + " open claims, the sheet's maximum");
                }
            }
        }
    }

    private static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
    }

    static String nextNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        LocalDate today;
        Date from;
        int startMonth;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT today, period_numbering_from, fiscal_start_month FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                today = rs.getDate(1).toLocalDate();
                from = rs.getDate(2);
                startMonth = rs.getInt(3);
            }
        }
        if (from != null && !today.isBefore(from.toLocalDate())) {
            return nextInPeriod(c, sheet, dueBy);
        }
        String key = fiscalYearName(dueBy, startMonth);
        // The sheets of a tree share one sheet-wide sequence per fiscal year: the next number follows the
        // last given in that fiscal year on any of them.
        int next = 1;
        for (String member : treeOf(c, sheet)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT last_n FROM claim_sequence WHERE sheet_id = ? AND seq_key = ? FOR UPDATE")) {
                ps.setString(1, member);
                ps.setString(2, key);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        next = Math.max(next, rs.getInt(1) + 1);
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_sequence (sheet_id, seq_key, last_n) KEY (sheet_id, seq_key) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setInt(3, next);
            ps.executeUpdate();
        }
        return key + "-" + next;
    }

    /**
     * The name of the fiscal year containing {@code date}, for a fiscal year starting on the first of
     * {@code startMonth}: FY<yyyy>, by the calendar year its first day falls in.
     */
    static String fiscalYearName(LocalDate date, int startMonth) {
        int year = date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1;
        return "FY" + year;
    }

    /**
     * The sheets of the sheet's tree: its root (the topmost sheet up its chain of parents) and all the root's
     * descendants, in id order; the sheet alone when it is in no tree.
     */
    static List<String> treeOf(Connection c, String sheet) throws SQLException {
        java.util.Set<String> chain = new java.util.LinkedHashSet<>(List.of(sheet));
        String root = sheet;
        for (String up = Rollup.parentOf(c, root); up != null && chain.add(up); up = Rollup.parentOf(c, up)) {
            root = up;
        }
        java.util.TreeSet<String> tree = new java.util.TreeSet<>(Rollup.descendants(c, root));
        tree.add(root);
        tree.add(sheet);
        return new ArrayList<>(tree);
    }

    /** The next number in the sequence of the period containing {@code date}, a claim's due-by (or of claims in no period). */
    private static String nextInPeriod(Connection c, String sheet, LocalDate date) throws SQLException {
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
        int next = 1;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT last_n FROM claim_sequence WHERE sheet_id = ? AND seq_key = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    next = rs.getInt(1) + 1;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_sequence (sheet_id, seq_key, last_n) KEY (sheet_id, seq_key) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setInt(3, next);
            ps.executeUpdate();
        }
        return prefix + "-" + next;
    }

    /**
     * A correction (a negative amount) must name, by number, a SETTLED claim of the same person; an
     * ordinary claim names none. Refused (409) otherwise.
     */
    private static void refuseIfNotCorrecting(Connection c, long personId, Valid body, Long excludeId) throws SQLException {
        boolean correction = body.amount().signum() < 0;
        if (!correction) {
            if (body.corrects() != null) {
                throw new BadRequestResponse("Only a correction (a negative amount) names a claim it corrects");
            }
            return;
        }
        if (body.corrects() == null) {
            throw new BadRequestResponse("A negative amount must name the settled claim it corrects");
        }
        BigDecimal target;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_number = ? AND status = 'SETTLED'")) {
            ps.setString(1, body.sheet());
            ps.setLong(2, personId);
            ps.setString(3, body.corrects());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new ConflictResponse("A correction must name a settled claim of the same person");
                }
                target = rs.getBigDecimal(1);
            }
        }
        refuseIfOverCorrecting(c, body.sheet(), personId, body.corrects(), target, body.amount(), excludeId);
    }

    /**
     * A correction may not exceed what remains of the claim it corrects: the target's amount less the
     * amounts of the corrections already made against it (VOID or DELETED ones, and {@code excludeId}, left out).
     * Refused (409) otherwise.
     */
    private static void refuseIfOverCorrecting(Connection c, String sheet, long personId, String corrects,
            BigDecimal target, BigDecimal amount, Long excludeId) throws SQLException {
        BigDecimal corrected = BigDecimal.ZERO;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM claim WHERE sheet_id = ? AND person_id = ? AND corrects = ?"
                        + " AND status NOT IN ('VOID', 'DELETED') AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, corrects);
            ps.setLong(4, excludeId == null ? -1 : excludeId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    corrected = rs.getBigDecimal(1);
                }
            }
        }
        BigDecimal remaining = target.add(corrected); // corrections are negative
        if (amount.negate().compareTo(remaining) > 0) {
            throw new ConflictResponse("A correction may not exceed what remains of " + corrects + " (" + money(remaining.max(BigDecimal.ZERO)) + ")");
        }
    }

    /** The request checked: an amount with up to two decimals, a date (blank is the sheet's entry date, else its today), the number it corrects (blank for none). */
    private static Valid valid(SaveClaim body) throws SQLException {
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String amount = trimmed(body.amount());
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("The amount must be a number with up to two decimals");
        }
        String correctsText = trimmed(body.corrects());
        String corrects = correctsText.isEmpty() ? null : correctsText;
        String dateText = trimmed(body.date());
        LocalDate date;
        if (dateText.isEmpty()) {
            date = SheetController.entryDate(sheet); // the entry date while set, else the sheet's today
        } else {
            SheetController.today(sheet); // the sheet must exist
            try {
                date = LocalDate.parse(dateText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The date must be a date (YYYY-MM-DD)");
            }
        }
        String note = body.note() == null ? "" : body.note();
        String ref = body.ref() == null ? null : body.ref().trim();
        if (ref != null && ref.length() > 255) {
            throw new BadRequestResponse("The reference must be at most 255 characters");
        }
        String tags = body.tags() == null ? null : normalTags(body.tags());
        if (tags != null && tags.length() > 1000) {
            throw new BadRequestResponse("The tags must be at most 1000 characters");
        }
        return new Valid(sheet, user, new BigDecimal(amount).setScale(2), date, note, corrects, ref, tags);
    }

    /** Tags as typed (comma separated), each trimmed and lower-cased, blanks and repeats dropped, sorted and joined by commas. */
    static String normalTags(String typed) {
        return String.join(",", new java.util.TreeSet<>(java.util.Arrays.stream(typed.split(","))
                .map(t -> t.trim().toLowerCase(java.util.Locale.ROOT)).filter(t -> !t.isEmpty()).toList()));
    }

    /** Keep every one of {@code tags} (comma separated) among the tags ever used on the sheet. */
    static void useTags(Connection c, String sheet, String tags) throws SQLException {
        if (tags == null || tags.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("MERGE INTO sheet_tag (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
            for (String t : tags.split(",")) {
                ps.setString(1, sheet);
                ps.setString(2, t);
                ps.executeUpdate();
            }
        }
    }

    /** GET /api/sheets/{sheet}/tags -> every tag ever used on the sheet, sorted. */
    public static void tags(Context ctx) throws SQLException {
        List<String> tags = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT tag FROM sheet_tag WHERE sheet_id = ? ORDER BY tag")) {
            ps.setString(1, ctx.pathParam("sheet"));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tags.add(rs.getString(1));
                }
            }
        }
        ctx.json(tags);
    }

    /** Record a saved claim in the audit file; called just before the write is committed. */
    private static void audit(String event, Valid body, String personName, String number) {
        Audit.record(event + " sheet=" + body.sheet() + " by=" + body.user() + " person=" + personName
                + " amount=" + money(body.amount()) + " date=" + body.date() + numbered(number)
                + (event.equals("CLAIM_ADDED") && body.ref() != null && !body.ref().isEmpty() ? " ref=" + body.ref() : "")
                + (event.equals("CLAIM_ADDED") && body.tags() != null && !body.tags().isEmpty() ? " tags=" + body.tags() : ""));
    }

    /** A pasted note ending in " #<reference>": the note before it, and the reference. */
    private static final Pattern PASTED_REF = Pattern.compile("(.*\\S) #(.*)", Pattern.DOTALL);

    /**
     * Refuse (409) a reference another claim on the sheet already carries, compared without regard to case; a null or
     * blank reference is none and is never refused. {@code self} is the claim being edited (null for a new one).
     */
    private static String stored(String ref) {
        return ref == null || ref.isEmpty() ? null : ref;
    }

    private static void refuseIfRefUsed(Connection c, String sheet, String ref, Long self) throws SQLException {
        if (ref == null || ref.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND ext_ref_key = LOWER(?) AND (? IS NULL OR id <> ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, ref);
            ps.setObject(3, self);
            ps.setObject(4, self);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("The reference " + ref + " is already used on this sheet");
                }
            }
        }
    }

    /** The audit field for a claim's number, at the end of its line; nothing for a claim without one. */
    private static String numbered(String number) {
        return number == null ? "" : " number=" + number;
    }

    static String money(BigDecimal amount) {
        return amount.setScale(2).toPlainString();
    }

    private static String dateOrNull(Date date) {
        return date == null ? null : date.toLocalDate().toString();
    }

    private static String moneyOrNull(BigDecimal amount) {
        return amount == null ? null : money(amount);
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
