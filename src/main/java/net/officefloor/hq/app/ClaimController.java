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
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.regex.Pattern;

/**
 * Claims a person has: an amount (up to two decimals; below zero only for a correction, which names
 * by number a SETTLED claim of the same person that it corrects), a date (the sheet's today when
 * left blank), a note (may be empty), an external reference (trimmed; none when blank; used at most once per sheet, ignoring case) and a status (DRAFT, OPEN, PENDING, SETTLED or VOID). Listed under their person newest first.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");

    private ClaimController() {
    }

    /**
     * A claim as the front end sees it; the amount has two decimals. The settled due is the due fixed
     * when the claim was settled, with two decimals; null when it has none (its due is then live).
     * Stated is whether the person's last statement bound the claim; the stated due is the due (late charge and floor included) it
     * was bound to (null when it had none, or when it is not bound). A correction's corrects date is
     * the date of the claim it corrects (null for any other claim): it rounds by that date. The due-by
     * was fixed when the claim was created (see {@link #termsFor}). The log is the claim's status log,
     * oldest first (see {@link #logStatus}). The deferred-until is the date an OPEN claim was deferred to
     * (null when never deferred); deferred is whether the sheet's today is still before it and no statement
     * binds the claim (a bound claim's deferral takes effect only once the binding ends) — a deferred
     * claim counts in no total, is not overdue, cannot be settled and is left unbound by a statement.
     * The locked-by is the user whose open editor holds the claim (see {@link #lock}); null when none.
     * The reminded-on is the last sheet-today a reminder was written for the claim (see {@link #remind}); null when none.
     * The comments are the claim's comments, oldest first, each as {@code <user> on <date>: <text>} (see {@link #addComment}).
     * The edited-by is the user who last edited the claim (its form or its row's amount entry); null when never
     * edited. Like its opener, that user may not settle or approve it.
     * Held is whether the claim is held (see {@link #hold}): a held claim still counts in every total.
     * The settle batch is the number of the bulk settle that settled it (or made it PENDING); null
     * when it was settled one at a time, or never settled (see {@link #bulkSettle}).
     * The lines are the claim's lines, in the order added, each as {@code <label> <qty> x <unit>} (see
     * {@link #addLine}); a claim with lines has their total as its amount.
     * Added is its place in the order claims were added (see V87): a forward-only rate applies only to
     * claims added after it was saved (see StatementController#forClaim).
     */
    public record Claim(long id, long personId, String amount, String date, String note, String status,
            String number, String settledDue, String openedBy, boolean stated, String statedDue, String corrects,
            String correctsDate, String dueBy, List<String> log, String deferredUntil, boolean deferred, int proofs, String splitFrom,
            String lockedBy, boolean lateEntry, String remindedOn, int grace, String ref, String tags, String voidReason,
            List<String> comments, String editedBy, Integer settleBatch, List<String> lines, long added, String reviewOn,
            boolean waived, int photoProofs, boolean held, List<Share> shares, String reviewAssignee, String pendingOn) {

        /**
         * The claim with the grace days given: those in force on its date for the grade its person
         * has in force on its date (0 for none). It is overdue only once its due-by plus them is past.
         */
        Claim withGrace(int days) {
            return new Claim(id, personId, amount, date, note, status, number, settledDue, openedBy, stated,
                    statedDue, corrects, correctsDate, dueBy, log, deferredUntil, deferred, proofs, splitFrom,
                    lockedBy, lateEntry, remindedOn, days, ref, tags, voidReason, comments, editedBy, settleBatch, lines, added, reviewOn, waived, photoProofs, held, shares, reviewAssignee, pendingOn);
        }

        /** The day the claim's lateness counts from: its due-by plus its grace days. */
        LocalDate lateFrom() {
            return LocalDate.parse(dueBy).plusDays(grace);
        }

        /** The date the claim's figures round by: a correction's corrected claim's date, else its own. */
        LocalDate roundingDate() {
            return LocalDate.parse(correctsDate != null ? correctsDate : date);
        }

        /** Whether the claim is a correction: its amount is below zero. */
        boolean correction() {
            return new BigDecimal(amount).signum() < 0;
        }
    }

    /** The request body of an add or an edit. */
    public record ClaimBody(String amount, String date, String note, String corrects, String ref, String tags) {
    }

    /** POST /api/sheets/{id}/people/{personId}/claims — add a claim to a person. */
    public static void add(Context ctx) throws SQLException {
        SheetController.user(ctx);
        add(ctx, ctx.bodyAsClass(ClaimBody.class));
    }

    /** The request body of a claim from a template: the template's name. */
    public record FromTemplateBody(String template) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/claims/from-template — add a DRAFT claim with the
     * named template's amount and note as they are now, with no date (so dated as the claim form
     * dates one), by every rule of the claim form. Refused (404) when the sheet has no such
     * template, writing nothing. The claim keeps no link to the template.
     */
    public static void fromTemplate(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        FromTemplateBody body = ctx.bodyAsClass(FromTemplateBody.class);
        TemplateController.Template t;
        try (Connection c = Database.dataSource().getConnection()) {
            t = TemplateController.template(c, sheet, body == null ? null : body.template());
        }
        if (t == null) {
            throw new NotFoundResponse("the sheet has no such template");
        }
        add(ctx, new ClaimBody(t.amount(), "", t.note(), "", "", ""));
    }

    private static void add(Context ctx, ClaimBody body) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        BigDecimal amount = amount(body);
        String note = note(body);
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate date = date(body, SettingsController.entryDay(c, sheet));
            String personName = requirePerson(c, sheet, personId);
            PersonController.requireNotRetiredOn(c, sheet, personId, date);
            int terms = termsFor(c, sheet, personId);
            LocalDate dueBy = HolidayController.businessDaysAfter(c, sheet, date, terms);
            PeriodController.requireOpenOn(c, sheet, dueBy);
            String corrects = requireCorrects(c, sheet, personId, amount, body);
            String ref = ref(body);
            requireRefFree(c, sheet, ref, null);
            String tags = tags(body);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, corrects, due_by, late_entry, ext_ref, tags, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                boolean lateEntry = PeriodController.softClosedOn(c, sheet, dueBy);
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(date));
                ps.setString(5, note);
                ps.setObject(6, corrects);
                ps.setDate(7, Date.valueOf(dueBy));
                ps.setBoolean(8, lateEntry);
                ps.setString(9, ref);
                ps.setString(10, tags);
                ps.setInt(11, terms);
                executeRefUnique(ps);
                recordTags(c, sheet, tags);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    logStatus(c, sheet, user, keys.getLong(1));
                    audit("CLAIM_ADDED", sheet, user, personName, amount, date, null, refField(ref) + tagsField(tags));
                    if (lateEntry) {
                        audit("LATE_ENTRY", sheet, user, personName, amount, date, null);
                    }
                    ctx.status(201).json(requireClaim(c, sheet, keys.getLong(1)));
                }
            }
        }
    }

    /**
     * Adds a DRAFT claim of the amount, dated the date, with an empty note and no reference or tags,
     * to the person, by every rule of the claim form; the audit lines it makes are added to
     * {@code lines}, to be written once the caller commits. Refused (an {@link HttpResponseException},
     * writing nothing) as the claim form would refuse it. Answers the new claim's id.
     */
    static long addDraft(Connection c, String sheet, String user, long personId, BigDecimal amount,
            LocalDate date, List<String> lines) throws SQLException {
        ClaimBody body = new ClaimBody(amount.toPlainString(), date.toString(), "", "", "", "");
        String personName = requirePerson(c, sheet, personId);
        PersonController.requireNotRetiredOn(c, sheet, personId, date);
        int terms = termsFor(c, sheet, personId);
        LocalDate dueBy = HolidayController.businessDaysAfter(c, sheet, date, terms);
        PeriodController.requireOpenOn(c, sheet, dueBy);
        requireCorrects(c, sheet, personId, amount, body);
        boolean lateEntry = PeriodController.softClosedOn(c, sheet, dueBy);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, amount);
            ps.setDate(4, Date.valueOf(date));
            ps.setString(5, "");
            ps.setDate(6, Date.valueOf(dueBy));
            ps.setBoolean(7, lateEntry);
            ps.setInt(8, terms);
            ps.executeUpdate();
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
                logStatus(c, sheet, user, id);
            }
            lines.add(auditLine("CLAIM_ADDED", sheet, user, personName, amount, date, null, ""));
            if (lateEntry) {
                lines.add(auditLine("LATE_ENTRY", sheet, user, personName, amount, date, null, ""));
            }
            return id;
        }
    }

    /**
     * Changes a claim's amount as the claim form's save would, keeping its date, note, reference and
     * tags: when it is a DRAFT (on any sheet) whose amount differs, and the form would take it. The
     * CLAIM_EDITED line is added to {@code lines}, to be written once the caller commits. Answers
     * whether it was changed; a claim the form would refuse is left as it is.
     */
    static boolean editDraftAmount(Connection c, String user, long claimId, BigDecimal amount, List<String> lines)
            throws SQLException {
        String sheet;
        try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id FROM claim WHERE id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                sheet = rs.getString(1);
            }
        }
        Claim before = requireClaim(c, sheet, claimId);
        if (!before.status().equals("DRAFT") || new BigDecimal(before.amount()).compareTo(amount) == 0) {
            return false;
        }
        try {
            BigDecimal linesTotal = linesTotal(c, sheet, claimId);
            if (linesTotal != null && amount.compareTo(linesTotal) != 0) {
                throw new BadRequestResponse("a claim with lines has their total as its amount");
            }
            String personName = requirePerson(c, sheet, before.personId());
            LocalDate date = LocalDate.parse(before.date());
            requireNotLockedByOther(c, sheet, claimId, user);
            PeriodController.requireOpenOn(c, sheet, LocalDate.parse(before.dueBy()));
            PersonController.requireNotRetiredOn(c, sheet, before.personId(), date);
            ClaimBody body = new ClaimBody(amount.toPlainString(), before.date(), before.note(),
                    before.corrects() == null ? "" : before.corrects(), null, null);
            requireCorrects(c, sheet, before.personId(), amount, body, claimId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, amount);
                ps.setString(2, user);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                if (ps.executeUpdate() == 0) {
                    return false;
                }
            }
            lines.add(auditLine("CLAIM_EDITED", sheet, user, personName, amount, date, before.number(), ""));
            return true;
        } catch (HttpResponseException refused) {
            return false; // the claim form would refuse it: it keeps its amount
        }
    }

    /** The request body of a quick-add: a person's name and a claim's amount. */
    public record QuickAddBody(String name, String amount) {
    }

    /**
     * POST /api/sheets/{id}/quick-add — add a DRAFT claim of the amount, dated the sheet's today with
     * an empty note, for the person of that name (compared as a person's name is: trimmed, ignoring
     * case), first adding them with the sheet's default grade (A unless set) when the sheet has no one of that name. The person and
     * claim rules all apply, and the whole is one change: a refusal writes nothing at all. Answers
     * the person as they now are, with the new claim first.
     *
     * Registered untracked: it holds the sheet's rollup lock itself, so its audit reads as the two
     * changes it is made of (the person's lines and their rollup, then the claim's), written once
     * both have committed.
     */
    public static void quickAdd(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        QuickAddBody body = ctx.bodyAsClass(QuickAddBody.class);
        PersonController.PersonBody personBody = PersonController.valid(
                new PersonController.PersonBody(body == null ? null : body.name(), "A", null, null, null));
        BigDecimal amount = amount(new ClaimBody(body.amount(), null, null, null, null, null));
        if (amount.signum() < 0) {
            throw new BadRequestResponse("a quick-add cannot add a correction");
        }
        synchronized (Rollup.lock(sheet)) {
            List<String> lines = new ArrayList<>();
            PersonController.Person person;
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    LocalDate date = SettingsController.entryDay(c, sheet); // refuses a sheet never loaded
                    Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                    Long personId = personNamed(c, sheet, personBody.name());
                    if (personId == null) {
                        personBody = PersonController.valid(new PersonController.PersonBody(personBody.name(),
                                SettingsController.defaultGrade(c, sheet), null, null, null));
                        GradeController.requireActive(c, sheet, personBody.grade());
                        PersonController.requireFreeInTree(c, sheet, List.of(personBody.name()), null);
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                                Statement.RETURN_GENERATED_KEYS)) {
                            ps.setString(1, sheet);
                            ps.setString(2, personBody.name());
                            ps.setString(3, personBody.grade());
                            PersonController.executeUnique(ps);
                            try (ResultSet keys = ps.getGeneratedKeys()) {
                                keys.next();
                                personId = keys.getLong(1);
                            }
                        }
                        PersonController.recordGrade(c, sheet, personId, personBody.grade(), null);
                        lines.add(PersonController.auditLine("PERSON_ADDED", sheet, user, personBody));
                        Rollup.Snapshot added = Rollup.snapshot(c, sheet);
                        lines.addAll(Rollup.lines(sheet, user, before, added));
                        before = added;
                    }
                    String personName = requirePerson(c, sheet, personId);
                    PersonController.requireNotRetiredOn(c, sheet, personId, date);
                    int terms = termsFor(c, sheet, personId);
                    LocalDate dueBy = HolidayController.businessDaysAfter(c, sheet, date, terms);
                    PeriodController.requireOpenOn(c, sheet, dueBy);
                    boolean lateEntry = PeriodController.softClosedOn(c, sheet, dueBy);
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, sheet);
                        ps.setLong(2, personId);
                        ps.setBigDecimal(3, amount);
                        ps.setDate(4, Date.valueOf(date));
                        ps.setString(5, "");
                        ps.setDate(6, Date.valueOf(dueBy));
                        ps.setBoolean(7, lateEntry);
                        ps.setInt(8, terms);
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            logStatus(c, sheet, user, keys.getLong(1));
                        }
                    }
                    lines.add(auditLine("CLAIM_ADDED", sheet, user, personName, amount, date, null, ""));
                    if (lateEntry) {
                        lines.add(auditLine("LATE_ENTRY", sheet, user, personName, amount, date, null, ""));
                    }
                    lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                    person = PersonController.person(c, sheet, personId);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            }
            lines.forEach(Audit::record);
            ctx.status(201).json(person);
        }
    }

    /** The request body of a paste: lines of name,amount,date,note. */
    public record PasteBody(String text) {
    }

    /** How a paste went: how many lines went through, as claims added and as DRAFTs updated. */
    public record Pasted(int added, int updated, int done) {
    }

    /**
     * One checked line of a paste, ready to write: a new claim (draftId null) or the pre-paste DRAFT
     * it updates.
     */
    private record PasteLine(long personId, String personName, BigDecimal amount, LocalDate date, String note,
            LocalDate dueBy, int terms, String ref, Long draftId) {
    }

    /**
     * POST /api/sheets/{id}/paste-claims — a claim per line of name,amount,date,note (a note ending in
     * " #&lt;reference&gt;" gives the claim that reference, checked as an add checks it and also against
     * the paste's other lines; the note may hold commas and may be absent; a blank date is the sheet's
     * today), in order, for the person of that name (compared as a person's name is), each arriving
     * OPEN: opened by the signed-in user exactly as the open button would (unnumbered until settled).
     *
     * A line naming a person, date and note that match one of their claims as they stood before the
     * paste (not VOID or DELETED; lines never match each other) updates that claim instead: the
     * newest matching DRAFT is edited to the line's amount (CLAIM_EDITED when it changes) and opened.
     * A line whose matches include no DRAFT is refused (409).
     *
     * Every line is checked first by the rules of adding (or editing) one claim, then each is written
     * and opened; any refusal (including the open's: a note required, a period's cap, a permission)
     * refuses the whole paste and nothing is written. Blank lines are skipped; a paste with no lines
     * is refused. Registered untracked: it holds the sheet's rollup lock itself, working out the
     * rollup lines line by line, and answers how many lines went through.
     */
    public static void paste(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        PasteBody body = ctx.bodyAsClass(PasteBody.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<String[]> rows = new ArrayList<>();
        for (String raw : text.split("\\r?\\n")) {
            if (raw.isBlank()) {
                continue;
            }
            String[] fields = raw.split(",", 4);
            if (fields.length < 2) {
                throw new BadRequestResponse("each line must be name,amount,date,note");
            }
            rows.add(fields);
        }
        if (rows.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        synchronized (Rollup.lock(sheet)) {
            List<String> lines = new ArrayList<>();
            int added = 0;
            int updated = 0;
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate today = SettingsController.entryDay(c, sheet);
                List<PasteLine> checked = new ArrayList<>();
                java.util.Set<String> refs = new java.util.HashSet<>();
                java.util.Set<Long> taken = new java.util.HashSet<>();
                for (String[] fields : rows) {
                    String name = fields[0].trim();
                    if (name.isEmpty()) {
                        throw new BadRequestResponse("each line must name a person");
                    }
                    String[] noteRef = pastedNoteAndRef(fields.length > 3 ? fields[3] : null);
                    ClaimBody claim = new ClaimBody(fields[1], fields.length > 2 ? fields[2] : null,
                            noteRef[0], null, noteRef[1], null);
                    BigDecimal amount = amount(claim);
                    LocalDate date = date(claim, today);
                    Long personId = personNamed(c, sheet, name);
                    if (personId == null) {
                        throw new NotFoundResponse("no person on the sheet is named " + name);
                    }
                    String personName = requirePerson(c, sheet, personId);
                    String note = note(claim);
                    PersonController.requireNotRetiredOn(c, sheet, personId, date);
                    String ref = ref(claim);
                    if (ref != null && !refs.add(ref.toLowerCase())) {
                        throw refTaken(ref); // a repeat within the paste itself
                    }
                    Long draftId = matchingDraft(c, sheet, personId, date, note, taken);
                    if (draftId != null) {
                        taken.add(draftId);
                        Claim draft = requireClaim(c, sheet, draftId);
                        requireNotLockedByOther(c, sheet, draftId, user);
                        PeriodController.requireOpenOn(c, sheet, LocalDate.parse(draft.dueBy()));
                        BigDecimal linesTotal = linesTotal(c, sheet, draftId);
                        if (linesTotal != null && amount.compareTo(linesTotal) != 0) {
                            throw new BadRequestResponse("a claim with lines has their total as its amount");
                        }
                        requireCorrects(c, sheet, personId, amount, claim);
                        requireRefFree(c, sheet, ref, draftId);
                        checked.add(new PasteLine(personId, personName, amount, date, note,
                                LocalDate.parse(draft.dueBy()), 0, ref, draftId));
                        continue;
                    }
                    int terms = termsFor(c, sheet, personId);
                    LocalDate dueBy = HolidayController.businessDaysAfter(c, sheet, date, terms);
                    PeriodController.requireOpenOn(c, sheet, dueBy);
                    requireCorrects(c, sheet, personId, amount, claim);
                    requireRefFree(c, sheet, ref, null);
                    checked.add(new PasteLine(personId, personName, amount, date, note, dueBy, terms, ref, null));
                }
                c.setAutoCommit(false);
                try {
                    for (PasteLine line : checked) {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        long claimId;
                        if (line.draftId() != null) {
                            claimId = line.draftId();
                            Claim was = requireClaim(c, sheet, claimId);
                            boolean changed = new BigDecimal(was.amount()).compareTo(line.amount()) != 0;
                            if (changed || line.ref() != null) {
                                try (PreparedStatement ps = c.prepareStatement(
                                        "UPDATE claim SET amount = ?, ext_ref = COALESCE(?, ext_ref), locked_by = NULL"
                                                + (changed ? ", edited_by = ?" : "")
                                                + " WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                                    int i = 1;
                                    ps.setBigDecimal(i++, line.amount());
                                    ps.setString(i++, line.ref());
                                    if (changed) {
                                        ps.setString(i++, user);
                                    }
                                    ps.setLong(i++, claimId);
                                    ps.setString(i++, sheet);
                                    if (executeRefUnique(ps) == 0) {
                                        throw new ConflictResponse("only a draft claim can be edited");
                                    }
                                }
                            }
                            if (changed) {
                                lines.add(auditLine("CLAIM_EDITED", sheet, user, line.personName(), line.amount(),
                                        line.date(), was.number(), ""));
                            }
                            updated++;
                        } else {
                            boolean lateEntry = PeriodController.softClosedOn(c, sheet, line.dueBy());
                            try (PreparedStatement ps = c.prepareStatement(
                                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, ext_ref, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                                    Statement.RETURN_GENERATED_KEYS)) {
                                ps.setString(1, sheet);
                                ps.setLong(2, line.personId());
                                ps.setBigDecimal(3, line.amount());
                                ps.setDate(4, Date.valueOf(line.date()));
                                ps.setString(5, line.note());
                                ps.setDate(6, Date.valueOf(line.dueBy()));
                                ps.setBoolean(7, lateEntry);
                                ps.setString(8, line.ref());
                                ps.setInt(9, line.terms());
                                executeRefUnique(ps);
                                try (ResultSet keys = ps.getGeneratedKeys()) {
                                    keys.next();
                                    claimId = keys.getLong(1);
                                    logStatus(c, sheet, user, claimId);
                                }
                            }
                            lines.add(auditLine("CLAIM_ADDED", sheet, user, line.personName(), line.amount(), line.date(), null, refField(line.ref())));
                            if (lateEntry) {
                                lines.add(auditLine("LATE_ENTRY", sheet, user, line.personName(), line.amount(), line.date(), null, ""));
                            }
                            added++;
                        }
                        Changed opened = transition(c, sheet, user, claimId, TRANSITIONS.get("open"), null);
                        lines.addAll(opened.lines());
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            }
            lines.forEach(Audit::record);
            ctx.status(201).json(new Pasted(added, updated, added + updated));
        }
    }

    /**
     * The claim a pasted line updates: among the person's claims of that date and note as they stood
     * before the paste (not VOID or DELETED), the newest DRAFT not already taken by an earlier line of
     * the paste; null when there are no matches (the line adds a claim). Refuses (409) a line whose
     * matches include no DRAFT.
     */
    private static Long matchingDraft(Connection c, String sheet, long personId, LocalDate date, String note,
            java.util.Set<Long> taken) throws SQLException {
        boolean any = false;
        boolean anyDraft = false;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, status FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_date = ?"
                        + " AND TRIM(COALESCE(note, '')) = ? AND status NOT IN ('VOID', 'DELETED')"
                        + " ORDER BY list_order DESC, id DESC")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(date));
            ps.setString(4, note);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    any = true;
                    if (rs.getString(2).equals("DRAFT")) {
                        anyDraft = true;
                        if (!taken.contains(rs.getLong(1))) {
                            return rs.getLong(1);
                        }
                    }
                }
            }
        }
        if (any && !anyDraft) {
            throw new ConflictResponse("a line matches a claim that is no longer a draft");
        }
        return null;
    }
    /**
     * A new claim's terms, in business days, as in force on the day it is created (the sheet's today):
     * the first of the person's own terms in force that day (their latest dated terms on or before it,
     * else their undated ones), the terms of the grade they have that day, the sheet's terms (each as
     * in force that day). Its due-by is the terms-th business day after its date (see
     * {@link HolidayController#businessDaysAfter}); the terms are kept with the claim, so the due-by is
     * worked out again when a holiday is added.
     */
    private static int termsFor(Connection c, String sheet, long personId) throws SQLException {
        LocalDate created = SheetController.today(c, sheet);
        Integer own = PersonController.termsOn(c, sheet, personId, created);
        if (own != null) {
            return own;
        }
        List<PersonController.GradeFrom> grades = PersonController.grades(c, sheet, personId);
        String grade = PersonController.gradeOn(grades, created);
        if (grade == null && !grades.isEmpty()) {
            grade = grades.get(0).grade(); // created before the person's first grade: that grade
        }
        return SettingsController.termsFor(c, sheet, grade, created);
    }

    /** The id of the person on the sheet with that name or alias (trimmed, ignoring case), or null. */
    private static Long personNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        }
        return PersonController.personAliased(c, sheet, name); // or the person with that alias
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId} — edit a DRAFT claim's amount, date and note. A claim in
     * any other status is refused (409) and nothing is written.
     */
    public static void update(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ClaimBody body = ctx.bodyAsClass(ClaimBody.class);
        String note = note(body);
        try (Connection c = Database.dataSource().getConnection()) {
            BigDecimal linesTotal = linesTotal(c, sheet, claimId);
            // A claim with lines keeps their total as its amount: a blank amount, or that total, is
            // taken; any other amount typed is refused (400).
            boolean blank = body == null || body.amount() == null || body.amount().isBlank();
            BigDecimal amount = linesTotal != null && blank ? linesTotal : amount(body);
            if (linesTotal != null && amount.compareTo(linesTotal) != 0) {
                throw new BadRequestResponse("a claim with lines has their total as its amount");
            }
            LocalDate date = date(body, SheetController.today(c, sheet));
            Claim before = requireClaim(c, sheet, claimId);
            String personName = requirePerson(c, sheet, before.personId());
            // Only a DRAFT may be edited; to change an open claim, void it and add a new one.
            if (!before.status().equals("DRAFT")) {
                throw new ConflictResponse("only a draft claim can be edited");
            }
            requireNotLockedByOther(c, sheet, claimId, user);
            // Its due-by (which an edit leaves as it is) may not be inside a closed period.
            PeriodController.requireOpenOn(c, sheet, LocalDate.parse(before.dueBy()));
            PersonController.requireNotRetiredOn(c, sheet, before.personId(), date);
            String corrects = requireCorrects(c, sheet, before.personId(), amount, body, claimId);
            String ref = ref(body);
            requireRefFree(c, sheet, ref, claimId);
            String tags = tags(body);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ?, corrects = ?, ext_ref = ?, tags = ?, locked_by = NULL, edited_by = ? "
                            + "WHERE id = ? AND sheet_id = ? AND status = 'DRAFT'")) {
                ps.setBigDecimal(1, amount);
                ps.setDate(2, Date.valueOf(date));
                ps.setString(3, note);
                ps.setObject(4, corrects);
                ps.setString(5, ref);
                ps.setString(6, tags);
                ps.setString(7, user);
                ps.setLong(8, claimId);
                ps.setString(9, sheet);
                if (executeRefUnique(ps) == 0) {
                    throw new ConflictResponse("only a draft claim can be edited");
                }
            }
            recordTags(c, sheet, tags);
            audit("CLAIM_EDITED", sheet, user, personName, amount, date, before.number());
            ctx.json(requireClaim(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lock — open a claim's editor: locks the claim for the
     * signed-in user until they save or cancel it, or the sheet's today changes. A claim that cannot
     * be edited (not a DRAFT: 409; due-by in a closed period: 423) or that another user's editor holds
     * (409, with {@code lockedBy} in the details) is refused and takes no lock. Writes no audit line.
     */
    public static void lock(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            Claim claim = requireClaim(c, sheet, claimId);
            if (!claim.status().equals("DRAFT")) {
                throw new ConflictResponse("only a draft claim can be edited");
            }
            PeriodController.requireOpenOn(c, sheet, LocalDate.parse(claim.dueBy()));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT' "
                            + "AND (locked_by IS NULL OR locked_by = ?)")) {
                ps.setString(1, user);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, user);
                if (ps.executeUpdate() == 0) {
                    requireNotLockedByOther(c, sheet, claimId, user);
                    throw new ConflictResponse("only a draft claim can be edited");
                }
            }
            ctx.json(requireClaim(c, sheet, claimId));
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/unlock — cancel a claim's editor: releases the lock
     * when the signed-in user holds it; a lock another user holds is left as it is.
     */
    public static void unlock(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            requireClaim(c, sheet, claimId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET locked_by = NULL WHERE id = ? AND sheet_id = ? AND locked_by = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                ps.setString(3, user);
                ps.executeUpdate();
            }
            ctx.status(204);
        }
    }

    /** Releases every claim lock on the sheet: done when the sheet's today changes. */
    static void unlockAll(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND locked_by IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }

    /** Refuses (409, with {@code lockedBy} in the details) a claim whose editor another user holds. */
    private static void requireNotLockedByOther(Connection c, String sheet, long claimId, String user)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT locked_by FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String holder = rs.next() ? rs.getString(1) : null;
                if (holder != null && !holder.equals(user)) {
                    throw new ConflictResponse("the claim is being edited by " + holder,
                            Map.of("lockedBy", holder));
                }
            }
        }
    }

    /** The due a settle as of a date freezes (null: n/a), as the sheet stood at the end of that date. */
    private record AsOfDue(BigDecimal due) {
    }

    /** Whether the connection's sheet has the claim. */
    private static boolean claimExists(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** A status change: the statuses it may be taken from, the status it sets and its audit event. */
    private record Transition(List<String> from, String to, String event) {
    }

    private static final Map<String, Transition> TRANSITIONS = Map.of(
            "open", new Transition(List.of("DRAFT"), "OPEN", "CLAIM_OPENED"),
            "settle", new Transition(List.of("OPEN"), "SETTLED", "CLAIM_SETTLED"),
            "void", new Transition(List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "REVIEW"), "VOID", "CLAIM_VOIDED"),
            "review", new Transition(List.of("REVIEW"), "OPEN", "CLAIM_REVIEWED"),
            "approve", new Transition(List.of("PENDING"), "SETTLED", "CLAIM_APPROVED"),
            "reject", new Transition(List.of("PENDING"), "OPEN", "CLAIM_REJECTED"),
            "delete", new Transition(List.of("DRAFT"), "DELETED", "CLAIM_DELETED"),
            "restore", new Transition(List.of("DELETED"), "DRAFT", "CLAIM_RESTORED"));

    /** The request body of a status change: a reject's reason, or a void's (from the sheet's list; ignored by any other change). */
    public record ActionBody(String reason, String on) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/{action} — open, settle or void a claim. A change its
     * current status does not allow is refused (409) and writes nothing. Opening records the user who
     * opened the claim; that user may not settle it (refused with 403, writing nothing). A clerk's
     * settle of a claim whose due is above the sheet's clerk limit makes it PENDING instead. Only a
     * steward may approve (to SETTLED) or reject (back to OPEN, with a reason) a PENDING claim, and
     * not the user who opened it approving it (refused with 403, writing nothing). A reject with no
     * reason is refused (400). A settle or approve of a claim with no proofs whose due is above the
     * proof threshold in force on its date is refused (422) before the clerk limit is considered. A
     * SETTLED claim may be voided only by a steward (else 403) and only while the sheet's today is
     * within 7 days of its latest SETTLED status-log date (else 409); its frozen figure then leaves
     * every total, it keeps its number, and CLAIM_VOIDED ends with reversed=<the frozen figure>.
     * While the sheet has void reasons (see {@link VoidReasonController}), a void must name one of them
     * (else 400); it is kept on the claim and CLAIM_VOIDED ends with reason=<it>. A DRAFT claim may be
     * deleted (to DELETED: it counts nowhere and can be neither edited, opened nor voided); a DELETED
     * claim may be restored to DRAFT only on the sheet's today it was deleted (else 409). A settle may
     * name a date ({@code on}): its frozen figure is then the claim's due as the sheet stood at the end
     * of that day (see {@link History#asOf}), and CLAIM_SETTLED ends with on=<the date>; a date after
     * the sheet's today is refused (400), as is a claim the sheet did not have then (409).
     */
    public static void changeStatus(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Transition t = TRANSITIONS.get(ctx.pathParam("action"));
        if (t == null) {
            throw new NotFoundResponse("no such action");
        }
        String reason = null;
        if (t.event().equals("CLAIM_REJECTED")) {
            ActionBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ActionBody.class);
            reason = body == null || body.reason() == null ? "" : body.reason().trim();
            if (reason.isEmpty()) {
                throw new BadRequestResponse("a reject must give a reason");
            }
        } else if (t.event().equals("CLAIM_VOIDED")) {
            ActionBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ActionBody.class);
            reason = body == null || body.reason() == null ? "" : body.reason().trim();
        }
        LocalDate on = null;
        if (t.event().equals("CLAIM_SETTLED")) {
            ActionBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ActionBody.class);
            String raw = body == null || body.on() == null ? "" : body.on().trim();
            if (!raw.isEmpty()) {
                try {
                    on = LocalDate.parse(raw);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("the settle date is not a date");
                }
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Changed changed = transition(c, sheet, user, claimId, t, reason, false, on);
                // Recorded while the rows are still locked, so audit lines follow the order of the changes.
                changed.lines().forEach(Audit::record);
                c.commit();
                ctx.json(changed.claim());
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** A claim as a status change left it, and the audit lines of the change (its own, then any NOTIFY). */
    private record Changed(Claim claim, List<String> lines) {
    }

    /**
     * Makes a status change in the connection's transaction, refusing it (throwing, the caller rolls
     * back) as {@link #changeStatus} describes; the audit line is answered, not written.
     */
    private static Changed transition(Connection c, String sheet, String user, long claimId, Transition t,
            String reason) throws SQLException {
        return transition(c, sheet, user, claimId, t, reason, false);
    }

    /**
     * As {@link #transition(Connection, String, String, long, Transition, String)}; with
     * judgedElsewhere, a settle's four-eyes and proof rules are left out (the caller judged them on
     * another claim, see {@link #settlePart}).
     */
    private static Changed transition(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, boolean judgedElsewhere) throws SQLException {
        return transition(c, sheet, user, claimId, t, reason, judgedElsewhere, null);
    }

    /**
     * As {@link #transition(Connection, String, String, long, Transition, String, boolean)}; a settle
     * with a date (on) freezes the claim's due as the sheet stood at the end of that day.
     */
    private static Changed transition(Connection c, String sheet, String user, long claimId, Transition t,
            String reason, boolean judgedElsewhere, LocalDate on) throws SQLException {
        // A settle as of a date: the due it would freeze, as worked out at the end of that day.
        AsOfDue asOfDue = null;
        if (on != null && t.event().equals("CLAIM_SETTLED")) {
            if (on.isAfter(SheetController.today(c, sheet))) {
                throw new BadRequestResponse("a claim may not be settled as of a date after the sheet's today");
            }
            requireClaim(c, sheet, claimId);
            try (History.AsOf then = History.asOf(sheet, on)) {
                if (!claimExists(then.connection(), sheet, claimId)) {
                    throw new ConflictResponse("the claim was not on the sheet on that date");
                }
                asOfDue = new AsOfDue(dueNow(then.connection(), sheet, claimId, "OPEN"));
            }
        }
        PeriodController.requireOpenOn(c, sheet, LocalDate.parse(requireClaim(c, sheet, claimId).dueBy()));
        boolean approving = t.event().equals("CLAIM_APPROVED");
        boolean rejecting = t.event().equals("CLAIM_REJECTED");
        if ((approving || rejecting)
                && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))
                && !PersonController.isApprover(c, sheet, requireClaim(c, sheet, claimId).personId(), user)) {
            throw new ForbiddenResponse("only a steward or the person's approver can approve or reject a pending claim");
        }
        boolean reviewing = t.event().equals("CLAIM_REVIEWED");
        if (reviewing && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("only a steward can review a claim");
        }
        switch (t.event()) {
            case "CLAIM_OPENED" -> {
                SettingsController.requireAllowed(c, sheet, user, "open");
                // While the person is flagged, only a steward may open their claims.
                if (PersonController.flaggedNow(c, sheet, requireClaim(c, sheet, claimId).personId())
                        && !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can open a claim of a flagged person");
                }
            }
            case "CLAIM_SETTLED" -> SettingsController.requireAllowed(c, sheet, user, "settle");
            case "CLAIM_VOIDED" -> SettingsController.requireAllowed(c, sheet, user, "void");
            default -> {
            }
        }
        // While the sheet's list of void reasons is not empty, a void must name one on it.
        String voidReason = null;
        if (t.event().equals("CLAIM_VOIDED")) {
            List<String> reasons = VoidReasonController.reasons(c, sheet);
            if (!reasons.isEmpty()) {
                if (reason == null || !reasons.contains(reason)) {
                    throw new BadRequestResponse("a void must give a reason from the sheet's list");
                }
                voidReason = reason;
            }
        }
        // The guard on the current status is in the UPDATE itself, so two users at once cannot
        // both change it; the row stays locked until the commit.
        // The four-eyes guard (the opener may not settle) is in the UPDATE too.
        boolean opening = t.event().equals("CLAIM_OPENED");
        boolean settling = t.to().equals("SETTLED");
        boolean fourEyes = settling && !judgedElsewhere;
        // A SETTLED claim may be voided only by a steward, within VOID_SETTLED_DAYS of its settlement.
        Claim was = requireClaim(c, sheet, claimId);
        String reversed = null;
        if (t.event().equals("CLAIM_VOIDED") && was.status().equals("SETTLED")) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward can void a settled claim");
            }
            LocalDate settledOn = settledOn(c, sheet, claimId);
            LocalDate today = StatementController.late(c, sheet).today();
            if (settledOn == null || today.isAfter(settledOn.plusDays(VOID_SETTLED_DAYS))) {
                throw new ConflictResponse("a settled claim can be voided only within "
                        + VOID_SETTLED_DAYS + " days of its settlement");
            }
            reversed = was.settledDue() == null ? "n/a" : was.settledDue();
        }
        if (t.event().equals("CLAIM_RESTORED") && was.status().equals("DELETED")) {
            LocalDate deletedOn = lastLogged(c, sheet, claimId, "DELETED");
            if (deletedOn == null || !deletedOn.equals(SheetController.today(c, sheet))) {
                throw new ConflictResponse("a deleted claim can be restored only on the day it was deleted");
            }
            if (was.corrects() != null) {
                requireWithinRemaining(c, sheet, was.personId(), was.corrects(), new BigDecimal(was.amount()), claimId);
            }
        }
        if ((opening || reviewing) && t.from().contains(was.status())) {
            // A period may cap the person's OPEN and PENDING claims due by a day in it.
            PeriodController.requireUnderCap(c, sheet, was.personId(), claimId, LocalDate.parse(was.dueBy()));
        }
        if (opening && t.from().contains(was.status())) {
            requireUnderMaxOpen(c, sheet, was.personId(), claimId);
        }
        if (settling && !approving && requireClaim(c, sheet, claimId).deferred()) {
            throw new ConflictResponse("a deferred claim cannot be settled until its deferred-until date");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET status = ?" + (opening ? ", opened_by = ?" : "")
                        + " WHERE id = ? AND sheet_id = ? AND status IN ("
                        + String.join(", ", t.from().stream().map(s -> "?").toList()) + ")"
                        + (fourEyes ? " AND (opened_by IS NULL OR opened_by <> ?)"
                                + " AND (edited_by IS NULL OR edited_by <> ?)" : ""))) {
            int i = 1;
            ps.setString(i++, t.to());
            if (opening) {
                ps.setString(i++, user);
            }
            ps.setLong(i++, claimId);
            ps.setString(i++, sheet);
            for (String from : t.from()) {
                ps.setString(i++, from);
            }
            if (fourEyes) {
                ps.setString(i++, user);
                ps.setString(i++, user);
            }
            if (ps.executeUpdate() == 0) {
                Claim current = requireClaim(c, sheet, claimId);
                if (settling && t.from().contains(current.status()) && user.equals(current.openedBy())) {
                    throw new ForbiddenResponse("the user who opened this claim cannot "
                            + (approving ? "approve" : "settle") + " it");
                }
                if (settling && t.from().contains(current.status()) && user.equals(current.editedBy())) {
                    throw new ForbiddenResponse("the user who last edited this claim cannot "
                            + (approving ? "approve" : "settle") + " it");
                }
                throw new ConflictResponse("this claim's status does not allow that change");
            }
        }
        if (opening && needsNote(c, sheet, claimId)) {
            throw new HttpResponseException(422, "this claim's due is above the note threshold: add a note before opening it");
        }
        if (settling && !judgedElsewhere && needsProof(c, sheet, claimId, approving ? "PENDING" : "OPEN", asOfDue)) {
            throw new HttpResponseException(422, "this claim's due is above the proof threshold: add a proof before settling it");
        }
        String event = t.event();
        // A claim whose due is above the review threshold in force on its date waits for a steward's review.
        boolean toReview = opening && needsReview(c, sheet, claimId);
        if (toReview) {
            setStatus(c, sheet, claimId, "REVIEW");
            event = "CLAIM_REVIEW";
        }
        if (settling && !approving) {
            // Settled one at a time unless a bulk settle numbers it (see #bulkSettle).
            setSettleBatch(c, sheet, claimId, null);
        }
        if (settling && !approving && aboveClerkLimit(c, sheet, claimId, user, asOfDue)) {
            // Waits for a steward's approval instead of settling.
            setStatus(c, sheet, claimId, "PENDING");
            event = "CLAIM_PENDING";
        }
        Claim before = requireClaim(c, sheet, claimId);
        String number = before.number();
        if (number == null && before.status().equals("SETTLED")) {
            // A claim is numbered when it is settled or approved (by the due-by that places it then);
            // a claim numbered before keeps its number.
            number = nextNumber(c, sheet, LocalDate.parse(before.dueBy()));
            setNumber(c, sheet, claimId, number);
        }
        // A voided claim keeps its number; numbers are never reused.
        String extra = "";
        if (before.status().equals("SETTLED")) {
            // A claim's figure (its bound one while a statement binds it) is frozen on approval or settle.
            BigDecimal due = asOfDue == null ? fixDue(c, sheet, claimId, approving ? "PENDING" : "OPEN")
                    : fixDue(c, sheet, claimId, asOfDue.due());
            extra = " due=" + (due == null ? "n/a" : due.toPlainString());
        }
        if (asOfDue != null && event.equals("CLAIM_SETTLED")) {
            extra += " on=" + on;
        }
        if (rejecting) {
            extra = " reason=" + reason;
        }
        if (reversed != null) {
            extra = " reversed=" + reversed;
        }
        if (voidReason != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET void_reason = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, voidReason);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            extra += " reason=" + voidReason;
        }
        logStatus(c, sheet, user, claimId);
        Claim claim = requireClaim(c, sheet, claimId);
        String personName = requirePerson(c, sheet, claim.personId());
        List<String> lines = new ArrayList<>();
        if (reviewing) {
            // Reviewed, then opened (unnumbered until it is settled).
            lines.add(auditLine(event, sheet, user, personName,
                    new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), null, ""));
            event = "CLAIM_OPENED";
        }
        lines.add(auditLine(event, sheet, user, personName,
                new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), number, extra));
        if (event.equals("CLAIM_SETTLED") || event.equals("CLAIM_APPROVED")) {
            lines.addAll(notifyLines(c, sheet, user, claim.personId(), personName, number));
        }
        return new Changed(claim, lines);
    }

    /**
     * One NOTIFY line per user watching the person, in the order they started watching, for a
     * settled, approved or re-settled claim of theirs.
     */
    private static List<String> notifyLines(Connection c, String sheet, String user, long personId,
            String personName, String number) throws SQLException {
        List<String> out = new ArrayList<>();
        for (String watcher : PersonController.watchers(c, sheet, personId)) {
            out.add("NOTIFY sheet=" + sheet + " by=" + user + " user=" + watcher + " person=" + personName
                    + " number=" + number);
        }
        return out;
    }

    /** The request body of a defer: the date (YYYY-MM-DD) the claim is deferred until. */
    public record DeferBody(String until) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/defer — defers an OPEN claim until a date after the
     * sheet's today (see {@link Claim}). Refused, writing nothing: a claim that is not OPEN (409); a
     * missing date, or one not after today (400); a claim whose due-by is in a closed period (423).
     */
    public static void defer(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        DeferBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(DeferBody.class);
        String raw = body == null || body.until() == null ? "" : body.until().trim();
        LocalDate until;
        try {
            until = LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the deferred-until date must be a date (YYYY-MM-DD)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Claim before = requireClaim(c, sheet, claimId);
                if (!before.status().equals("OPEN")) {
                    throw new ConflictResponse("only an open claim can be deferred");
                }
                PeriodController.requireOpenOn(c, sheet, LocalDate.parse(before.dueBy()));
                if (!until.isAfter(SheetController.today(c, sheet))) {
                    throw new BadRequestResponse("a claim can only be deferred to a date after today");
                }
                // The guard on the status is in the UPDATE itself; the row stays locked until the commit.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET deferred_until = ? WHERE id = ? AND sheet_id = ? AND status = 'OPEN'")) {
                    ps.setDate(1, Date.valueOf(until));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("only an open claim can be deferred");
                    }
                }
                Claim claim = requireClaim(c, sheet, claimId);
                Audit.record(auditLine("CLAIM_DEFERRED", sheet, user, requirePerson(c, sheet, claim.personId()),
                        new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number(),
                        " until=" + until));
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
     * POST /api/sheets/{id}/claims/{claimId}/remind — reminds an OPEN or PENDING claim: REMIND is
     * written and the claim's reminded-on becomes the sheet's today. Refused, writing nothing: a claim
     * in any other status, or one already reminded on the sheet's today (409). When the sheet has an
     * escalation gap and the claim's previous reminder was at least that many days before the sheet's
     * today, ESCALATE follows the REMIND line, once per claim ever.
     */
    public static void remind(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                requireClaim(c, sheet, claimId);
                LocalDate today = SheetController.today(c, sheet);
                // The previous reminder and whether the claim was ever escalated, read under a row lock.
                LocalDate previous = null;
                boolean escalated = false;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT reminded_on, escalated FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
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
                Integer gap = SettingsController.escalateAfter(c, sheet);
                boolean escalate = !escalated && gap != null && previous != null
                        && !previous.plusDays(gap).isAfter(today);
                // The guards are in the UPDATE itself; the row stays locked until the commit.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET reminded_on = ? WHERE id = ? AND sheet_id = ? AND status IN ('OPEN', 'PENDING') "
                                + "AND (reminded_on IS NULL OR reminded_on <> ?)")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    ps.setDate(4, Date.valueOf(today));
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("only an open or pending claim, not yet reminded today, can be reminded");
                    }
                }
                if (escalate) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE claim SET escalated = TRUE WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, claimId);
                        ps.setString(2, sheet);
                        ps.executeUpdate();
                    }
                }
                Claim claim = requireClaim(c, sheet, claimId);
                String person = requirePerson(c, sheet, claim.personId());
                Audit.record(auditLine("REMIND", sheet, user, person,
                        new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number(), ""));
                if (escalate) {
                    Audit.record(auditLine("ESCALATE", sheet, user, person,
                            new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number(), ""));
                }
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
     * POST /api/sheets/{id}/claims/{claimId}/hold — toggles an OPEN or PENDING claim's hold: a claim not
     * held is held (CLAIM_HELD), a held one released (CLAIM_RELEASED). A held claim still counts in
     * every total. Refused (409), writing nothing, for a claim in any other status.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                requireClaim(c, sheet, claimId);
                // The guard is in the UPDATE itself; the row stays locked until the commit.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET held = NOT held WHERE id = ? AND sheet_id = ? AND status IN ('OPEN', 'PENDING')")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("only an open or pending claim can be held or released");
                    }
                }
                Claim claim = requireClaim(c, sheet, claimId);
                String person = requirePerson(c, sheet, claim.personId());
                Audit.record(auditLine(claim.held() ? "CLAIM_HELD" : "CLAIM_RELEASED", sheet, user, person,
                        new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number(), ""));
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
     * POST /api/sheets/{id}/claims/{claimId}/waive — a steward waives an OPEN or PENDING claim's late
     * charge: CLAIM_WAIVED is written and the claim bears no late charge from then on, whatever its
     * overdue state. Refused, writing nothing: by anyone but a steward (403); a claim in any other
     * status, or one already waived (409).
     */
    public static void waive(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can waive a claim's late charge");
                }
                requireClaim(c, sheet, claimId);
                // The guards are in the UPDATE itself; the row stays locked until the commit.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET waived = TRUE WHERE id = ? AND sheet_id = ? AND status IN ('OPEN', 'PENDING') "
                                + "AND waived = FALSE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("only an open or pending claim, not yet waived, can be waived");
                    }
                }
                Claim claim = requireClaim(c, sheet, claimId);
                String person = requirePerson(c, sheet, claim.personId());
                Audit.record(auditLine("CLAIM_WAIVED", sheet, user, person,
                        new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number(), ""));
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

    /** The request body of a review assignment: the user the claim is assigned to. */
    public record ReviewAssignBody(String user) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/review-assign — a steward assigns a REVIEW claim to a
     * user (REVIEW_ASSIGNED ... user=<user>). Refused, writing nothing: by anyone but a steward (403);
     * a blank user (400); a claim in any other status (409).
     */
    public static void assignReview(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ReviewAssignBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReviewAssignBody.class);
        String assignee = body == null || body.user() == null ? "" : body.user().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can assign a claim's review");
                }
                if (assignee.isEmpty()) {
                    throw new BadRequestResponse("a review must be assigned to a user");
                }
                requireClaim(c, sheet, claimId);
                // The guard is in the UPDATE itself; the row stays locked until the commit.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET review_assignee = ? WHERE id = ? AND sheet_id = ? AND status = 'REVIEW'")) {
                    ps.setString(1, assignee);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("only a claim in review can have its review assigned");
                    }
                }
                Claim claim = requireClaim(c, sheet, claimId);
                String person = requirePerson(c, sheet, claim.personId());
                Audit.record(auditLine("REVIEW_ASSIGNED", sheet, user, person,
                        new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number(),
                        " user=" + assignee));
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

    /** The request body of a split: the amount split off the claim. */
    public record SplitBody(String amount) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/split — splits an amount (more than 0.00 and less than
     * the claim's amount) off an OPEN claim. The claim keeps the rest and loses any figure a statement
     * bound it to; a new OPEN claim of the split-off amount, with the same date and note, no
     * number (it is numbered when settled), opened by the user, its due-by fixed now from the terms in force today, and the
     * original's number as its split-from, and the original's late entry, is listed first under the person. Refused, writing
     * nothing: a role that may not open a claim (403); a claim that is not OPEN, or is deferred (409);
     * a claim whose due-by is in a closed period (423); an amount out of range (400). Answers the new claim,
     * then the original.
     */
    public static void split(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        SplitBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitBody.class);
        String raw = body == null || body.amount() == null ? "" : body.amount().trim();
        if (!AMOUNT.matcher(raw).matches()) {
            throw new BadRequestResponse("the amount must be a number with up to two decimals");
        }
        BigDecimal part = new BigDecimal(raw).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Split split = splitIn(c, sheet, user, claimId, part);
                // Recorded while the rows are still locked, so audit lines follow the order of the changes.
                split.lines().forEach(Audit::record);
                List<Claim> out = List.of(requireClaim(c, sheet, split.newId()), requireClaim(c, sheet, claimId));
                c.commit();
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** A split as {@link #splitIn} made it: the new claim's id and the audit lines of the split. */
    private record Split(long newId, List<String> lines) {
    }

    /**
     * Makes a split in the connection's transaction, refusing it (throwing, the caller rolls back) as
     * {@link #split} describes; the audit lines are answered, not written.
     */
    private static Split splitIn(Connection c, String sheet, String user, long claimId, BigDecimal part)
            throws SQLException {
        SettingsController.requireAllowed(c, sheet, user, "open");
        Claim before = requireClaim(c, sheet, claimId);
        if (!before.status().equals("OPEN") || before.deferred()) {
            throw new ConflictResponse("only an open claim, not deferred, can be split");
        }
        LocalDate date = LocalDate.parse(before.date());
        // judged by the original claim alone
        PeriodController.requireOpenOn(c, sheet, LocalDate.parse(before.dueBy()));
        BigDecimal whole = new BigDecimal(before.amount());
        if (part.signum() <= 0 || part.compareTo(whole) >= 0) {
            throw new BadRequestResponse("the amount split off must be more than 0.00 and less than the claim's");
        }
        BigDecimal rest = whole.subtract(part);
        // The guards on the status and amount are in the UPDATE itself; the row stays locked until the commit.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET amount = ?, stated = FALSE, stated_due = NULL "
                        + "WHERE id = ? AND sheet_id = ? AND status = 'OPEN' AND amount = ?")) {
            ps.setBigDecimal(1, rest);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.setBigDecimal(4, whole);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("only an open claim can be split");
            }
        }
        int newTerms = termsFor(c, sheet, before.personId());
        LocalDate newDueBy = HolidayController.businessDaysAfter(c, sheet, date, newTerms);
        // The part split off is OPEN, so it has no number until it is settled.
        String number = null;
        long newId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, status, opened_by, "
                        + "claim_number, split_from, late_entry, tags, terms) VALUES (?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, before.personId());
            ps.setBigDecimal(3, part);
            ps.setDate(4, Date.valueOf(date));
            ps.setString(5, before.note());
            ps.setDate(6, Date.valueOf(newDueBy));
            ps.setString(7, user);
            ps.setString(8, number);
            ps.setString(9, before.number());
            ps.setBoolean(10, before.lateEntry()); // judged by the original claim alone
            ps.setString(11, before.tags()); // carries the original's tags
            ps.setInt(12, newTerms);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
        }
        logStatus(c, sheet, user, newId);
        String personName = requirePerson(c, sheet, before.personId());
        return new Split(newId, List.of(
                auditLine("CLAIM_SPLIT", sheet, user, personName, rest, date, before.number(), " into="),
                auditLine("CLAIM_OPENED", sheet, user, personName, part, date, number, "")));
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/settle-part — splits an amount off an OPEN claim exactly
     * as {@link #split} does, then settles the new claim by the user exactly as a settle does (see
     * {@link #changeStatus}; PENDING when the clerk limit says so). The four-eyes rules (the user who
     * opened or last edited the claim may not settle it) and the proof rule are judged on the original
     * claim as it was before the split; the new claim's opener is the user. A split or a settle that
     * would be refused refuses the whole action, writing nothing. The split's lines and rollup lines,
     * then the settle's, are written in order. Registered untracked, as {@link #bulkSettle}. Answers
     * the new claim, then the original.
     */
    public static void settlePart(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        SplitBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(SplitBody.class);
        String raw = body == null || body.amount() == null ? "" : body.amount().trim();
        if (!AMOUNT.matcher(raw).matches()) {
            throw new BadRequestResponse("the amount must be a number with up to two decimals");
        }
        BigDecimal part = new BigDecimal(raw).setScale(2);
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                List<String> lines = new ArrayList<>();
                List<Claim> out;
                c.setAutoCommit(false);
                try {
                    Claim original = requireClaim(c, sheet, claimId);
                    if (!original.status().equals("OPEN")) {
                        throw new ConflictResponse("only an open claim can be part-settled");
                    }
                    SettingsController.requireAllowed(c, sheet, user, "settle");
                    if (user.equals(original.openedBy())) {
                        throw new ForbiddenResponse("the user who opened this claim cannot settle it");
                    }
                    if (user.equals(original.editedBy())) {
                        throw new ForbiddenResponse("the user who last edited this claim cannot settle it");
                    }
                    if (needsProof(c, sheet, claimId, "OPEN")) {
                        throw new HttpResponseException(422,
                                "this claim's due is above the proof threshold: add a proof before settling it");
                    }
                    Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                    Split split = splitIn(c, sheet, user, claimId, part);
                    lines.addAll(split.lines());
                    Rollup.Snapshot mid = Rollup.snapshot(c, sheet);
                    lines.addAll(Rollup.lines(sheet, user, before, mid));
                    Changed settled = transition(c, sheet, user, split.newId(), TRANSITIONS.get("settle"), null, true);
                    lines.addAll(settled.lines());
                    lines.addAll(Rollup.lines(sheet, user, mid, Rollup.snapshot(c, sheet)));
                    out = List.of(requireClaim(c, sheet, split.newId()), requireClaim(c, sheet, claimId));
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                lines.forEach(Audit::record);
                ctx.json(out);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/resettle — a steward freezes a SETTLED claim again at the
     * figure it would have today as an open claim bound by no statement: today's rates, grades, floor
     * and late charge. Its status log gains a SETTLED line. Refused, writing nothing: by anyone but a
     * steward (403); a claim in any other status (409); a claim whose due-by is in a closed period (423).
     */
    public static void resettle(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can re-settle a claim");
                }
                Claim before = requireClaim(c, sheet, claimId);
                if (!before.status().equals("SETTLED")) {
                    throw new ConflictResponse("only a settled claim can be re-settled");
                }
                PeriodController.requireOpenOn(c, sheet, LocalDate.parse(before.dueBy()));
                String personName = requirePerson(c, sheet, before.personId());
                // Worked out as an open claim bound by no statement, so today's figures and late charge count.
                Claim open = new Claim(before.id(), before.personId(), before.amount(), before.date(), before.note(),
                        "OPEN", before.number(), null, before.openedBy(), false, null, before.corrects(),
                        before.correctsDate(), before.dueBy(), before.log(), before.deferredUntil(), false, before.proofs(), before.splitFrom(), before.lockedBy(), before.lateEntry(), before.remindedOn(), before.grace(), before.ref(), before.tags(), before.voidReason(), before.comments(), before.editedBy(), before.settleBatch(), before.lines(), before.added(), before.reviewOn(), before.waived(), before.photoProofs(), before.held(), before.shares(), before.reviewAssignee(), before.pendingOn());
                BigDecimal due = StatementController.due(open, StatementController.ratesByGrade(c, sheet),
                        PersonController.grades(c, sheet, before.personId()),
                        SettingsController.floor(c, sheet), StatementController.late(c, sheet));
                // The guard on the status is in the UPDATE itself; the row stays locked until the commit.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET settled_due = ? WHERE id = ? AND sheet_id = ? AND status = 'SETTLED'")) {
                    ps.setBigDecimal(1, due);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("only a settled claim can be re-settled");
                    }
                }
                logStatus(c, sheet, user, claimId);
                Claim claim = requireClaim(c, sheet, claimId);
                Audit.record(auditLine("CLAIM_RESETTLED", sheet, user, personName, new BigDecimal(claim.amount()),
                        LocalDate.parse(claim.date()), claim.number(),
                        " old=" + (before.settledDue() == null ? "n/a" : before.settledDue())
                                + " new=" + (due == null ? "n/a" : due.toPlainString())));
                notifyLines(c, sheet, user, claim.personId(), personName, claim.number()).forEach(Audit::record);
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

    /** The request body of a re-date: the claim's new date (blank for the sheet's today). */
    public record RedateBody(String date) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/redate — a steward moves an OPEN or PENDING claim to a new
     * date. Its due-by stays as it was fixed, and so does its period (that of its due-by) and its
     * number; a figure a statement bound it to stays bound. Refused, writing nothing: by anyone but a
     * steward (403); a claim in any other status (409); a claim whose due-by is in a closed period (423); a new date after its person's retirement
     * (422); a date that is not a date (400).
     */
    public static void redate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        RedateBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RedateBody.class);
        String text = body == null || body.date() == null ? "" : body.date().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate date = redateDate(c, sheet, text);
                Audit.record(redateOne(c, sheet, user, claimId, date));
                c.commit();
                ctx.json(requireClaim(c, sheet, claimId));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The date a re-date moves claims to: the text given, or the sheet's today when blank (400 when not a date). */
    private static LocalDate redateDate(Connection c, String sheet, String text) throws SQLException {
        try {
            return text.isEmpty() ? SheetController.today(c, sheet) : LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the date must be a date (yyyy-mm-dd)");
        }
    }

    /**
     * Re-dates one claim by the rules of {@link #redate}, inside the caller's transaction; answers its
     * CLAIM_REDATED line. A refusal is thrown as its HTTP response.
     */
    private static String redateOne(Connection c, String sheet, String user, long claimId, LocalDate date)
            throws SQLException {
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("only a steward can re-date a claim");
        }
        Claim before = requireClaim(c, sheet, claimId);
        if (!before.status().equals("OPEN") && !before.status().equals("PENDING")) {
            throw new ConflictResponse("only an open or pending claim can be re-dated");
        }
        LocalDate old = LocalDate.parse(before.date());
        // Its period is that of its due-by, which a re-date leaves as it is.
        PeriodController.requireOpenOn(c, sheet, LocalDate.parse(before.dueBy()));
        PersonController.requireNotRetiredOn(c, sheet, before.personId(), date);
        String personName = requirePerson(c, sheet, before.personId());
        String number = before.number();
        // The guard on the status is in the UPDATE itself; the row stays locked until the commit.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET claim_date = ?, claim_number = ? WHERE id = ? AND sheet_id = ? "
                        + "AND status IN ('OPEN', 'PENDING')")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setObject(2, number);
            ps.setLong(3, claimId);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("only an open or pending claim can be re-dated");
            }
        }
        return auditLine("CLAIM_REDATED", sheet, user, personName, new BigDecimal(before.amount()),
                date, number, " old=" + old + " new=" + date);
    }

    /** The request body of setting a due-by: the claim's new due-by. */
    public record DueByBody(String dueBy) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/due-by — a steward sets a DRAFT, OPEN or PENDING claim's
     * due-by directly. A due-by set this way stays as set: a holiday added later does not move it. Its
     * overdue, late charge, grace and period follow the set date. Refused, writing nothing: by anyone but
     * a steward (403); a claim in any other status (409); a claim whose old or new due-by is in a closed
     * period (423); a due-by that is not a date (400).
     */
    public static void setDueBy(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        DueByBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(DueByBody.class);
        String text = body == null || body.dueBy() == null ? "" : body.dueBy().trim();
        LocalDate dueBy;
        try {
            dueBy = LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the due-by must be a date (yyyy-mm-dd)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can set a claim's due-by");
                }
                Claim before = requireClaim(c, sheet, claimId);
                if (!List.of("DRAFT", "OPEN", "PENDING").contains(before.status())) {
                    throw new ConflictResponse("only a draft, open or pending claim can have its due-by set");
                }
                LocalDate old = LocalDate.parse(before.dueBy());
                PeriodController.requireOpenOn(c, sheet, old);
                PeriodController.requireOpenOn(c, sheet, dueBy);
                String personName = requirePerson(c, sheet, before.personId());
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET due_by = ?, due_by_set = TRUE WHERE id = ? AND sheet_id = ? "
                                + "AND status IN ('DRAFT', 'OPEN', 'PENDING')")) {
                    ps.setDate(1, Date.valueOf(dueBy));
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("only a draft, open or pending claim can have its due-by set");
                    }
                }
                Audit.record(auditLine("CLAIM_DUE_BY_SET", sheet, user, personName, new BigDecimal(before.amount()),
                        LocalDate.parse(before.date()), before.number(), " old=" + old + " new=" + dueBy));
                c.commit();
                ctx.json(requireClaim(c, sheet, claimId));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The request body of a bulk re-date: the claims selected and their new date (blank for the sheet's today). */
    public record BulkRedateBody(List<Long> claimIds, String date) {
    }

    /** How a bulk re-date went: how many claims were re-dated and how many refused. */
    public record BulkRedated(int redated, int refused) {
    }

    /**
     * POST /api/sheets/{id}/bulk-redate — re-dates each selected claim, in list order, by exactly the
     * rules of re-dating one claim (see {@link #redate}); each that cannot be re-dated is refused and
     * left as it is. Each claim is its own change, with its own audit and rollup lines. A date that is
     * not a date refuses the whole request (400). Registered untracked, as {@link #bulkOpen}.
     */
    public static void bulkRedate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        BulkRedateBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkRedateBody.class);
        List<Long> selected = body == null || body.claimIds() == null ? List.of() : body.claimIds();
        String text = body == null || body.date() == null ? "" : body.date().trim();
        synchronized (Rollup.lock(sheet)) {
            int done = 0;
            int refused = 0;
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate date = redateDate(c, sheet, text);
                if (SheetController.archived(c, sheet)) {
                    ctx.json(new BulkRedated(0, (int) selected.stream().distinct().count()));
                    return;
                }
                List<Long> ordered = listOrder(c, sheet, selected);
                refused += (int) selected.stream().distinct().filter(id -> !ordered.contains(id)).count();
                for (long claimId : ordered) {
                    c.setAutoCommit(false);
                    try {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        List<String> lines = new ArrayList<>();
                        lines.add(redateOne(c, sheet, user, claimId, date));
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                        c.commit();
                        lines.forEach(Audit::record);
                        done++;
                    } catch (HttpResponseException e) {
                        c.rollback();
                        refused++;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
            }
            ctx.json(new BulkRedated(done, refused));
        }
    }

    /** The request body of a reassign: the id of the person the claim moves to. */
    public record ReassignBody(Long personId) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/reassign — a steward moves a DRAFT, OPEN or PENDING claim
     * to another person on the sheet. The claim keeps its date, takes the next number in its sequence
     * when it has one (its old number is never reused; a claim not yet settled has none and gets none), loses any figure a
     * statement bound it to (it is live until its new person's next statement), and is listed first
     * under its new person. Refused, writing nothing: by anyone but a steward (403); a SETTLED or VOID
     * claim, or a correction (which names a settled claim of its own person) (409); the claim's own
     * person, or no such person (400/404); a claim whose due-by is in a closed period (423); a new person retired
     * before the claim's date (422). Answers both people as they now are: the old, then the new.
     */
    public static void reassign(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ReassignBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ReassignBody.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("choose the person to move the claim to");
        }
        long toId = body.personId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                SettingsController.requireAllowed(c, sheet, user, "reassign");
                long fromId = requireClaim(c, sheet, claimId).personId();
                Audit.record(move(c, sheet, user, claimId, toId, false));
                c.commit();
                ctx.json(List.of(PersonController.person(c, sheet, fromId), PersonController.person(c, sheet, toId)));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * Moves one claim to another person by the rules of {@link #reassign}, inside the caller's
     * transaction; answers its CLAIM_REASSIGNED line. A refusal is thrown as its HTTP response. With
     * {@code sameAllowed}, a claim already the person's is relisted first under them rather than refused.
     */
    private static String move(Connection c, String sheet, String user, long claimId, long toId, boolean sameAllowed)
            throws SQLException {
        SettingsController.requireAllowed(c, sheet, user, "reassign");
        Claim claim = requireClaim(c, sheet, claimId);
        long fromId = claim.personId();
        if (!sameAllowed && fromId == toId) {
            throw new BadRequestResponse("the claim is already this person's");
        }
        String fromName = requirePerson(c, sheet, fromId);
        String toName = requirePerson(c, sheet, toId);
        if (claim.correction()) {
            throw new ConflictResponse("a correction cannot move to another person");
        }
        LocalDate date = LocalDate.parse(claim.date());
        PeriodController.requireOpenOn(c, sheet, LocalDate.parse(claim.dueBy()));
        PersonController.requireNotRetiredOn(c, sheet, toId, date);
        // The guard on the status is in the UPDATE itself, so a claim settled or voided at the
        // same time does not move; the row stays locked until the commit.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, stated = FALSE, stated_due = NULL, "
                        + "list_order = NEXT VALUE FOR claim_list_order_seq "
                        + "WHERE id = ? AND sheet_id = ? AND person_id = ? "
                        + "AND status IN ('DRAFT', 'OPEN', 'PENDING')")) {
            ps.setLong(1, toId);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.setLong(4, fromId);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("a settled or voided claim cannot move to another person");
            }
        }
        // A numbered claim moved (or relisted under its own person by a bulk reassign) takes the next
        // number in its sequence; its old number is never used again. A claim not yet settled has none and gets none.
        String number = claim.number();
        if (number != null) {
            number = nextNumber(c, sheet, LocalDate.parse(claim.dueBy()));
            setNumber(c, sheet, claimId, number);
        }
        return auditLine("CLAIM_REASSIGNED", sheet, user, toName, new BigDecimal(claim.amount()), date,
                number, " from=" + fromName + " to=" + toName);
    }

    /** The request body of a bulk reassign: the claims selected and the person they move to. */
    public record BulkReassignBody(List<Long> claimIds, Long personId) {
    }

    /** How a bulk reassign went: how many claims were moved and how many refused. */
    public record BulkReassigned(int reassigned, int refused) {
    }

    /**
     * POST /api/sheets/{id}/bulk-reassign — moves each selected claim, in list order, to the chosen
     * person by exactly the rules of moving one claim (see {@link #reassign}); each that cannot move is
     * refused and left as it is. Each claim is its own change, with its own audit and rollup lines.
     * Registered untracked, as {@link #bulkOpen}.
     */
    public static void bulkReassign(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        BulkReassignBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkReassignBody.class);
        List<Long> selected = body == null || body.claimIds() == null ? List.of() : body.claimIds();
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("choose the person to move the claims to");
        }
        long toId = body.personId();
        synchronized (Rollup.lock(sheet)) {
            int done = 0;
            int refused = 0;
            try (Connection c = Database.dataSource().getConnection()) {
                if (SheetController.archived(c, sheet)) {
                    ctx.json(new BulkReassigned(0, (int) selected.stream().distinct().count()));
                    return;
                }
                List<Long> ordered = listOrder(c, sheet, selected);
                refused += (int) selected.stream().distinct().filter(id -> !ordered.contains(id)).count();
                for (long claimId : ordered) {
                    c.setAutoCommit(false);
                    try {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        List<String> lines = new ArrayList<>();
                        lines.add(move(c, sheet, user, claimId, toId, true));
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                        c.commit();
                        lines.forEach(Audit::record);
                        done++;
                    } catch (HttpResponseException e) {
                        c.rollback();
                        refused++;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
            }
            ctx.json(new BulkReassigned(done, refused));
        }
    }

    /** The selected claims in list order: people by their position, each person's newest claim first. */
    private static List<Long> listOrder(Connection c, String sheet, List<Long> selected) throws SQLException {
        List<Long> ordered = new ArrayList<>();
        Map<Long, List<Claim>> byPerson = claimsByPerson(c, sheet);
        PersonController.listOrder(c, sheet).forEach(personId -> {
            for (Claim claim : byPerson.getOrDefault(personId, List.of())) {
                if (selected.contains(claim.id())) {
                    ordered.add(claim.id());
                }
            }
        });
        return ordered;
    }

    /** The ids of the claims to take in a bulk action. */
    public record BulkBody(List<Long> claimIds) {
    }

    /** How a bulk open went: how many claims were opened and how many refused. */
    public record BulkOpened(int opened, int refused) {
    }

    /**
     * POST /api/sheets/{id}/bulk-open — opens each selected claim that can be opened, in list
     * order (people by their position, each person's newest claim first) (a claim
     * is numbered only when settled or approved); each that cannot is refused and left as it is. Each claim is its own change, with its
     * own audit and rollup lines.
     *
     * Registered untracked: it holds the sheet's rollup lock itself, working out the rollup lines
     * claim by claim.
     */
    public static void bulkOpen(Context ctx) throws SQLException {
        int[] counts = bulk(ctx, TRANSITIONS.get("open"));
        ctx.json(new BulkOpened(counts[0], counts[1]));
    }

    /** The request body of a bulk void: the selected claims and the reason (from the sheet's list). */
    public record BulkVoidBody(List<Long> claimIds, String reason) {
    }

    /** How a bulk void went: how many claims were voided and how many refused. */
    public record BulkVoided(int voided, int refused) {
    }

    /**
     * POST /api/sheets/{id}/bulk-void — voids each selected claim, in list order, by exactly the rules
     * of voiding one claim (see {@link #changeStatus}), with the one reason given; each that cannot be
     * voided is refused and left as it is. Each claim is its own change, with its own CLAIM_VOIDED and
     * rollup lines. Registered untracked, as {@link #bulkOpen}.
     */
    public static void bulkVoid(Context ctx) throws SQLException {
        BulkVoidBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkVoidBody.class);
        List<Long> selected = body == null || body.claimIds() == null ? List.of() : body.claimIds();
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        int[] counts = bulk(ctx, TRANSITIONS.get("void"), selected, reason);
        ctx.json(new BulkVoided(counts[0], counts[1]));
    }

    /**
     * How a bulk settle went: how many claims were settled (or made PENDING) and how many refused,
     * and the number of the sheet's last settle batch after it (0 when there has been none).
     */
    public record BulkSettled(int settled, int refused, int lastBatch) {
    }

    /**
     * POST /api/sheets/{id}/bulk-settle — all or nothing. Settles each selected claim, in list order,
     * by exactly the rules of settling one claim (see {@link #changeStatus}); a claim made PENDING
     * counts as settled. If any selected claim cannot be settled, none is: every one counts as refused
     * and nothing is written. Otherwise the bulk settle is a batch, numbered next on the sheet
     * (1, 2, ...); each claim keeps that number. Each claim's own audit and rollup lines are written
     * in order, then one BATCH_SETTLED line with the batch's count and the sum of the frozen figures of
     * the claims it SETTLED. Registered untracked, as {@link #bulkOpen}.
     */
    public static void bulkSettle(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        BulkBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(BulkBody.class);
        List<Long> selected = body == null || body.claimIds() == null ? List.of() : body.claimIds();
        int distinct = (int) selected.stream().distinct().count();
        Transition t = TRANSITIONS.get("settle");
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                if (distinct == 0) {
                    ctx.json(new BulkSettled(0, 0, SheetController.lastSettleBatch(c, sheet)));
                    return;
                }
                List<Long> ordered = SheetController.archived(c, sheet) ? List.of() : listOrder(c, sheet, selected);
                if (ordered.size() != distinct) {
                    // An archived sheet, or a claim not on it, refuses the whole batch.
                    ctx.json(new BulkSettled(0, distinct, SheetController.lastSettleBatch(c, sheet)));
                    return;
                }
                List<String> lines = new ArrayList<>();
                int batch;
                c.setAutoCommit(false);
                try {
                    batch = nextSettleBatch(c, sheet);
                    BigDecimal total = BigDecimal.ZERO.setScale(2);
                    for (long claimId : ordered) {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        Changed changed = transition(c, sheet, user, claimId, t, null);
                        setSettleBatch(c, sheet, claimId, batch);
                        Claim claim = requireClaim(c, sheet, claimId);
                        if (claim.status().equals("SETTLED") && claim.settledDue() != null) {
                            total = total.add(new BigDecimal(claim.settledDue()));
                        }
                        lines.addAll(changed.lines());
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                    }
                    lines.add("BATCH_SETTLED sheet=" + sheet + " by=" + user + " batch=" + batch
                            + " count=" + ordered.size() + " total=" + total.setScale(2).toPlainString());
                    c.commit();
                } catch (HttpResponseException e) {
                    // One claim refused: the whole batch is refused and nothing is written.
                    c.rollback();
                    ctx.json(new BulkSettled(0, distinct, SheetController.lastSettleBatch(c, sheet)));
                    return;
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                lines.forEach(Audit::record);
                ctx.json(new BulkSettled(ordered.size(), 0, batch));
            }
        }
    }

    /**
     * Takes a status change on each selected claim in list order, each its own change under the
     * sheet's rollup lock; answers how many went through and how many were refused.
     */
    /**
     * Refuses (409) opening a claim while its person already has the sheet's maximum of OPEN or
     * PENDING claims (other than this one); no maximum, no refusal. The person's row is locked until
     * the commit, so two opens at once cannot both pass the count.
     */
    static void requireUnderMaxOpen(Connection c, String sheet, long personId, long claimId) throws SQLException {
        Integer max = SettingsController.maxOpen(c, sheet);
        if (max == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.executeQuery().close();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ? AND id <> ?"
                        + " AND status IN ('OPEN', 'PENDING')")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) >= max) {
                    throw new ConflictResponse("this person already has " + max + " open claims, the sheet's maximum");
                }
            }
        }
    }

    private static int[] bulk(Context ctx, Transition t) throws SQLException {
        BulkBody body = ctx.bodyAsClass(BulkBody.class);
        List<Long> selected = body == null || body.claimIds() == null ? List.of() : body.claimIds();
        return bulk(ctx, t, selected, null);
    }

    /** As {@link #bulk(Context, Transition)}, with the selected claims and a void's reason given. */
    private static int[] bulk(Context ctx, Transition t, List<Long> selected, String reason) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        synchronized (Rollup.lock(sheet)) {
            int done = 0;
            int refused = 0;
            try (Connection c = Database.dataSource().getConnection()) {
                if (SheetController.archived(c, sheet)) {
                    // An archived sheet refuses every change: each selected claim is refused.
                    return new int[] {0, (int) selected.stream().distinct().count()};
                }
                List<Long> ordered = listOrder(c, sheet, selected);
                refused += (int) selected.stream().distinct().filter(id -> !ordered.contains(id)).count();
                for (long claimId : ordered) {
                    c.setAutoCommit(false);
                    try {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        Changed changed = transition(c, sheet, user, claimId, t, reason);
                        List<String> lines = new ArrayList<>();
                        lines.addAll(changed.lines());
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                        c.commit();
                        lines.forEach(Audit::record);
                        done++;
                    } catch (HttpResponseException e) {
                        c.rollback();
                        refused++;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
            }
            return new int[] {done, refused};
        }
    }

    /**
     * Takes the next claim number of the sheet's tree, FY&lt;yyyy&gt;-&lt;n&gt;: the numbering restarts each
     * fiscal year, the year being the fiscal year (by the sheet's fiscal year start month) of the
     * claim's due-by, the date that places a claim in a period. The sheets of a tree (the sheet, its
     * ancestors and its descendants, see PersonController#treeSheets) share one sequence per fiscal
     * year, so n is the next after the last given in that year on any of them; it is kept as this
     * sheet's last number of the year. The rows of every sheet of the tree are locked (in id order)
     * until the commit, so two claims opened at once anywhere in the tree get different numbers, with
     * no gaps. With period numbering in force, the period's number is taken instead.
     */
    static String nextNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        LocalDate from = SettingsController.periodNumberingFrom(c, sheet);
        if (from != null && !SheetController.today(c, sheet).isBefore(from)) {
            return nextPeriodNumber(c, sheet, dueBy);
        }
        int startMonth = SettingsController.fiscalStartMonth(c, sheet);
        int fy = dueBy.getMonthValue() >= startMonth ? dueBy.getYear() : dueBy.getYear() - 1;
        java.util.TreeSet<String> tree = new java.util.TreeSet<>(PersonController.treeSheets(c, sheet));
        tree.add(sheet);
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            for (String id : tree) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() && id.equals(sheet)) {
                        throw new NotFoundResponse("no such sheet");
                    }
                }
            }
        }
        long last = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT last_number FROM claim_fy_sequence WHERE sheet_id = ? AND fy = ?")) {
            for (String id : tree) {
                ps.setString(1, id);
                ps.setInt(2, fy);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = Math.max(last, rs.getLong(1));
                    }
                }
            }
        }
        long next = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_fy_sequence (sheet_id, fy, last_number) KEY (sheet_id, fy) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setInt(2, fy);
            ps.setLong(3, next);
            ps.executeUpdate();
        }
        return "FY" + fy + "-" + next;
    }

    /**
     * Takes the next number in the sequence of the period the claim's due-by is in (its name, then
     * the number), or of the claims in no period (X, then the number). The sheet's row is locked
     * first, so two claims opened at once get different numbers.
     */
    private static String nextPeriodNumber(Connection c, String sheet, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such sheet");
                }
            }
        }
        long periodId = 0;
        String prefix = "X";
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(dueBy));
            ps.setDate(3, java.sql.Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    periodId = rs.getLong(1);
                    prefix = rs.getString(2);
                }
            }
        }
        long last = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT last_number FROM claim_sequence WHERE sheet_id = ? AND period_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    last = rs.getLong(1);
                }
            }
        }
        long next = last + 1;
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO claim_sequence (sheet_id, period_id, last_number) KEY (sheet_id, period_id) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, periodId);
            ps.setLong(3, next);
            ps.executeUpdate();
        }
        return prefix + "-" + next;
    }

    /**
     * Fixes a claim's due as it is now: its amount times its person's grade's rate in force on the
     * claim's date (the one with the latest from-date on or before it), divided by 100,
     * rounded to the cent by the sheet's policy date (see StatementController.rounding). With no rate for the grade nothing is fixed and null is answered.
     * A claim bound by its person's last statement fixes the figure it was bound to instead. An
     * overdue claim's late charge as it is today is fixed in on top, and then the sheet's floor in force
     * on its date is applied (see StatementController.due).
     */
    private static BigDecimal fixDue(Connection c, String sheet, long claimId, String asStatus)
            throws SQLException {
        return fixDue(c, sheet, claimId, dueNow(c, sheet, claimId, asStatus));
    }

    /** Freezes the due given (none when null) as the claim's settled due; answers it. */
    private static BigDecimal fixDue(Connection c, String sheet, long claimId, BigDecimal due)
            throws SQLException {
        if (due == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET settled_due = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBigDecimal(1, due);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        return due;
    }

    /**
     * Whether a clerk settling the claim must leave it PENDING: its due, as it would be fixed now, is
     * above the clerk limit in force on the claim's date: its person's grade's (the grade the person
     * has on the sheet's today) when one is set, else the sheet's. A steward settles anything; with no limit, or a claim whose due
     * is n/a, a clerk settles it too.
     */
    private static boolean aboveClerkLimit(Connection c, String sheet, long claimId, String user)
            throws SQLException {
        return aboveClerkLimit(c, sheet, claimId, user, null);
    }

    /** As {@link #aboveClerkLimit(Connection, String, long, String)}, judging the as-of due when given. */
    private static boolean aboveClerkLimit(Connection c, String sheet, long claimId, String user, AsOfDue asOfDue)
            throws SQLException {
        if (SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            return false;
        }
        Claim claim = requireClaim(c, sheet, claimId);
        String grade = PersonController.gradeOn(PersonController.grades(c, sheet, claim.personId()),
                SheetController.today(c, sheet));
        BigDecimal limit = SettingsController.clerkLimitFor(c, sheet, grade, LocalDate.parse(claim.date()));
        if (limit == null) {
            return false;
        }
        BigDecimal due = asOfDue != null ? asOfDue.due() : dueNow(c, sheet, claimId, "OPEN");
        return due != null && due.compareTo(limit) > 0;
    }

    /**
     * Whether settling (or approving) the claim is refused for want of a proof: it has no proofs and
     * its due, as it would be fixed now, is above the proof threshold in force on its date: its
     * person's grade's (the grade the person has on that date) when one is in force, else the sheet's.
     * With no threshold, or a claim whose due is n/a, a proof is not needed.
     */
    private static boolean needsProof(Connection c, String sheet, long claimId, String asStatus)
            throws SQLException {
        return needsProof(c, sheet, claimId, asStatus, null);
    }

    /** As {@link #needsProof(Connection, String, long, String)}, judging the as-of due when given. */
    private static boolean needsProof(Connection c, String sheet, long claimId, String asStatus, AsOfDue asOfDue)
            throws SQLException {
        Claim claim = requireClaim(c, sheet, claimId);
        List<String> kinds = SettingsController.proofKinds(c, sheet);
        int photos = claim.photoProofs();
        int receipts = claim.proofs() - photos;
        boolean proven = kinds.isEmpty() ? claim.proofs() > 0
                : (!kinds.contains("receipt") || receipts > 0) && (!kinds.contains("photo") || photos > 0);
        if (proven) {
            return false;
        }
        LocalDate date = LocalDate.parse(claim.date());
        String grade = PersonController.gradeOn(PersonController.grades(c, sheet, claim.personId()), date);
        BigDecimal threshold = SettingsController.proofThresholdFor(c, sheet, grade, date);
        if (threshold == null) {
            return false;
        }
        BigDecimal due = asOfDue != null ? asOfDue.due() : dueNow(c, sheet, claimId, asStatus);
        return due != null && due.compareTo(threshold) > 0;
    }

    /**
     * Whether opening the claim sends it to REVIEW: its due, as it would be fixed now, is above the
     * sheet's review threshold in force on its date. With no threshold, or a claim whose due is n/a, it
     * opens as OPEN.
     */
    private static boolean needsReview(Connection c, String sheet, long claimId) throws SQLException {
        Claim claim = requireClaim(c, sheet, claimId);
        BigDecimal threshold = SettingsController.reviewThreshold(c, sheet, LocalDate.parse(claim.date()));
        if (threshold == null) {
            return false;
        }
        BigDecimal due = dueNow(c, sheet, claimId, "OPEN");
        return due != null && due.compareTo(threshold) > 0;
    }

    /**
     * Whether opening the claim is refused for want of a note: its note is empty and its due, as it
     * would be fixed now, is above the sheet's note threshold in force on its date. With no
     * threshold, or a claim whose due is n/a, a note is not needed.
     */
    private static boolean needsNote(Connection c, String sheet, long claimId) throws SQLException {
        Claim claim = requireClaim(c, sheet, claimId);
        if (claim.note() != null && !claim.note().trim().isEmpty()) {
            return false;
        }
        BigDecimal threshold = SettingsController.noteThreshold(c, sheet, LocalDate.parse(claim.date()));
        if (threshold == null) {
            return false;
        }
        BigDecimal due = dueNow(c, sheet, claimId, "OPEN");
        return due != null && due.compareTo(threshold) > 0;
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/proof — raises the claim's proofs count by one, with the
     * kind in the body (receipt or photo; a receipt when none is chosen). Refused, writing nothing: a
     * kind other than those (400); a SETTLED, VOID or DELETED claim (409); a claim whose due-by is in a
     * closed period (423). CLAIM_PROOF_ADDED ends with kind=<kind> when a kind was chosen.
     */
    public static void addProof(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ProofBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ProofBody.class);
        String chosen = body == null || body.kind() == null ? "" : body.kind().trim();
        if (!chosen.isEmpty() && !SettingsController.PROOF_KINDS.contains(chosen)) {
            throw new BadRequestResponse("a proof's kind must be receipt or photo");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Claim before = requireClaim(c, sheet, claimId);
                if (before.status().equals("SETTLED") || before.status().equals("VOID")
                        || before.status().equals("DELETED")) {
                    throw new ConflictResponse("a settled, void or deleted claim cannot gain a proof");
                }
                PeriodController.requireOpenOn(c, sheet, LocalDate.parse(before.dueBy()));
                // The guard on the status is in the UPDATE itself; the row stays locked until the commit.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET proofs = proofs + 1, photo_proofs = photo_proofs + ? WHERE id = ? AND sheet_id = ? "
                                + "AND status NOT IN ('SETTLED', 'VOID', 'DELETED')")) {
                    ps.setInt(1, chosen.equals("photo") ? 1 : 0);
                    ps.setLong(2, claimId);
                    ps.setString(3, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("a settled or void claim cannot gain a proof");
                    }
                }
                Claim claim = requireClaim(c, sheet, claimId);
                Audit.record(auditLine("CLAIM_PROOF_ADDED", sheet, user, requirePerson(c, sheet, claim.personId()),
                        new BigDecimal(claim.amount()), LocalDate.parse(claim.date()), claim.number(),
                        " proofs=" + claim.proofs() + (chosen.isEmpty() ? "" : " kind=" + chosen)));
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

    /** The request body of a proof add: its kind, receipt or photo; blank or missing for a receipt. */
    public record ProofBody(String kind) {
    }

    /** A line's quantity: a whole number, at least 1. */
    private static final Pattern QTY = Pattern.compile("\\d{1,6}");
    /** A line's unit amount: not below zero, up to two decimals. */
    private static final Pattern UNIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");

    /** The lines of the sheet's claims (or of the one claim given), by claim id, in the order added. */
    private static Map<Long, List<String>> lines(Connection c, String sheet, Long claimId) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, label, qty, unit_amount FROM claim_line WHERE sheet_id = ?"
                        + (claimId == null ? "" : " AND claim_id = ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (claimId != null) {
                ps.setLong(2, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " "
                            + rs.getInt(3) + " x " + rs.getBigDecimal(4).setScale(2).toPlainString());
                }
            }
        }
        return out;
    }

    /** The total of the claim's lines (quantity times unit amount, added up); null when it has none. */
    private static BigDecimal linesTotal(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*), COALESCE(SUM(qty * unit_amount), 0) FROM claim_line WHERE sheet_id = ? AND claim_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 0 ? null : rs.getBigDecimal(2).setScale(2, RoundingMode.HALF_EVEN);
            }
        }
    }

    /** The request body of a line. */
    public record LineBody(String label, String qty, String unit) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/line — adds a line to a DRAFT claim, which then takes the
     * total of its lines as its amount; adding a line counts as editing the claim. Refused, writing
     * nothing: a blank label, a quantity not a whole number of at least 1, or a unit amount not a
     * number with up to two decimals (400); a claim not a DRAFT, or whose editor another user holds
     * (409); a claim whose due-by is in a closed period (423).
     */
    public static void addLine(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        LineBody body = ctx.bodyAsClass(LineBody.class);
        String label = body == null || body.label() == null ? "" : body.label().trim();
        String rawQty = body == null || body.qty() == null ? "" : body.qty().trim();
        String rawUnit = body == null || body.unit() == null ? "" : body.unit().trim();
        if (label.isEmpty() || label.length() > 200) {
            throw new BadRequestResponse("a line needs a label of at most 200 characters");
        }
        if (!QTY.matcher(rawQty).matches() || Integer.parseInt(rawQty) < 1) {
            throw new BadRequestResponse("a line's quantity must be a whole number, at least 1");
        }
        if (!UNIT.matcher(rawUnit).matches()) {
            throw new BadRequestResponse("a line's unit amount must be a number with up to two decimals");
        }
        int qty = Integer.parseInt(rawQty);
        BigDecimal unit = new BigDecimal(rawUnit).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Claim before = requireClaim(c, sheet, claimId);
                if (!before.status().equals("DRAFT")) {
                    throw new ConflictResponse("only a draft claim can have lines added");
                }
                requireNotLockedByOther(c, sheet, claimId, user);
                PeriodController.requireOpenOn(c, sheet, LocalDate.parse(before.dueBy()));
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit_amount) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setString(3, label);
                    ps.setInt(4, qty);
                    ps.setBigDecimal(5, unit);
                    ps.executeUpdate();
                }
                BigDecimal amount = linesTotal(c, sheet, claimId);
                // The guard on the status is in the UPDATE itself; the row stays locked until the commit.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ? AND status = 'DRAFT' "
                                + "AND (locked_by IS NULL OR locked_by = ?)")) {
                    ps.setBigDecimal(1, amount);
                    ps.setString(2, user);
                    ps.setLong(3, claimId);
                    ps.setString(4, sheet);
                    ps.setString(5, user);
                    if (ps.executeUpdate() == 0) {
                        requireNotLockedByOther(c, sheet, claimId, user);
                        throw new ConflictResponse("only a draft claim can have lines added");
                    }
                }
                Audit.record(auditLine("CLAIM_LINE_ADDED", sheet, user, requirePerson(c, sheet, before.personId()),
                        amount, LocalDate.parse(before.date()), before.number(),
                        " label=" + label + " qty=" + qty + " unit=" + unit.toPlainString()));
                c.commit();
                ctx.json(requireClaim(c, sheet, claimId));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The comments of the sheet's claims (or of the one claim given), by claim id, oldest first. */
    private static Map<Long, List<String>> comments(Connection c, String sheet, Long claimId) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, by_user, comment_date, text FROM claim_comment WHERE sheet_id = ?"
                        + (claimId == null ? "" : " AND claim_id = ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (claimId != null) {
                ps.setLong(2, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " on "
                            + rs.getDate(3).toLocalDate() + ": " + rs.getString(4));
                }
            }
        }
        return out;
    }

    /** A share of a claim held by another person on the sheet: their id, name and share in percent (two decimals). */
    public record Share(long personId, String name, String share) {
    }

    /** The shares of the sheet's claims (or of the one claim given), by claim id, in the order given. */
    private static Map<Long, List<Share>> shares(Connection c, String sheet, Long claimId) throws SQLException {
        Map<Long, List<Share>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.claim_id, s.person_id, p.name, s.share FROM claim_share s "
                        + "JOIN person p ON p.id = s.person_id AND p.sheet_id = s.sheet_id WHERE s.sheet_id = ?"
                        + (claimId == null ? "" : " AND s.claim_id = ?") + " ORDER BY s.id")) {
            ps.setString(1, sheet);
            if (claimId != null) {
                ps.setLong(2, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Share(rs.getLong(2),
                            rs.getString(3), rs.getBigDecimal(4).setScale(2).toPlainString()));
                }
            }
        }
        return out;
    }

    /** The request body of a share: the person to share with and their share in percent. */
    public record ShareBody(Long personId, String share) {
    }

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");

    /**
     * POST /api/sheets/{id}/claims/{claimId}/share — shares the claim with another person on the sheet
     * at a share in percent (up to two decimals, more than 0.00): CLAIM_SHARED naming the claim, ending
     * with=&lt;person&gt; share=&lt;share&gt;. Refused, writing nothing: a share out of range, the claim's own
     * person, or shares that would add up to more than 100.00 (400); no such person (404); a person
     * already holding a share, or a SETTLED, VOID or DELETED claim (409).
     */
    public static void share(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ShareBody body = ctx.bodyAsClass(ShareBody.class);
        String raw = body == null || body.share() == null ? "" : body.share().trim();
        if (!SHARE.matcher(raw).matches()) {
            throw new BadRequestResponse("the share must be a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(raw).setScale(2);
        if (share.signum() <= 0 || share.compareTo(new BigDecimal("100.00")) > 0) {
            throw new BadRequestResponse("the share must be more than 0.00 and at most 100.00");
        }
        if (body.personId() == null) {
            throw new BadRequestResponse("choose the person to share the claim with");
        }
        long holderId = body.personId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Lock the claim's row so concurrent shares of it are checked one after the other.
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT status FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, claimId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such claim");
                        }
                        String status = rs.getString(1);
                        if (status.equals("SETTLED") || status.equals("VOID") || status.equals("DELETED")) {
                            throw new ConflictResponse("a settled, void or deleted claim cannot be shared");
                        }
                    }
                }
                Claim claim = requireClaim(c, sheet, claimId);
                String holder = requirePerson(c, sheet, holderId);
                if (holderId == claim.personId()) {
                    throw new BadRequestResponse("a claim cannot be shared with its own person");
                }
                BigDecimal total = share;
                for (Share s : claim.shares()) {
                    if (s.personId() == holderId) {
                        throw new ConflictResponse("that person already holds a share of this claim");
                    }
                    total = total.add(new BigDecimal(s.share()));
                }
                if (total.compareTo(new BigDecimal("100.00")) > 0) {
                    throw new BadRequestResponse("the claim's shares would add up to more than 100.00");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_share (sheet_id, claim_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setLong(3, holderId);
                    ps.setBigDecimal(4, share);
                    ps.executeUpdate();
                }
                String person = requirePerson(c, sheet, claim.personId());
                Claim saved = requireClaim(c, sheet, claimId);
                c.commit();
                audit("CLAIM_SHARED", sheet, user, person, new BigDecimal(claim.amount()),
                        LocalDate.parse(claim.date()), claim.number(),
                        " with=" + holder + " share=" + share.toPlainString());
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The request body of a comment. */
    public record CommentBody(String text) {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/comment — adds a comment to the claim, kept with the user
     * and the sheet's today. A comment with no text (blank) is refused (400), writing nothing.
     */
    public static void addComment(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        CommentBody body = ctx.bodyAsClass(CommentBody.class);
        String text = body == null || body.text() == null ? "" : body.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("a comment needs some text");
        }
        if (text.length() > 2000) {
            throw new BadRequestResponse("a comment may be at most 2000 characters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Claim before = requireClaim(c, sheet, claimId);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text) "
                                + "VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, claimId);
                    ps.setString(3, user);
                    ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
                    ps.setString(5, text);
                    ps.executeUpdate();
                }
                Audit.record(auditLine("COMMENT_ADDED", sheet, user, requirePerson(c, sheet, before.personId()),
                        new BigDecimal(before.amount()), LocalDate.parse(before.date()), before.number(),
                        " text=" + text));
                c.commit();
                ctx.json(requireClaim(c, sheet, claimId));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** How many days after its settlement (by the sheet's today) a steward may still void a SETTLED claim. */
    static final int VOID_SETTLED_DAYS = 7;

    /** The date of the claim's latest SETTLED line in its status log; null with none. */
    private static LocalDate settledOn(Connection c, String sheet, long claimId) throws SQLException {
        return lastLogged(c, sheet, claimId, "SETTLED");
    }

    /** The latest status-log date on which the claim took the status; null when it never did. */
    private static LocalDate lastLogged(Connection c, String sheet, long claimId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT MAX(log_date) FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND status = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, status);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** Gives a claim the number of the bulk settle that settled it (null: settled one at a time). */
    private static void setSettleBatch(Connection c, String sheet, long claimId, Integer batch) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET settle_batch = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setObject(1, batch);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
    }

    /** Takes the sheet's next settle batch number; the UPDATE locks the sheet's row until the commit. */
    private static int nextSettleBatch(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE sheet SET settle_batch = settle_batch + 1 WHERE id = ?")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
        return SheetController.lastSettleBatch(c, sheet);
    }

    private static void setStatus(Connection c, String sheet, long claimId, String status) throws SQLException {
        // A claim going to REVIEW records the sheet's today as its review day.
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET status = ?"
                + ("REVIEW".equals(status) ? ", review_on = (SELECT s.today FROM sheet s WHERE s.id = claim.sheet_id)" : "")
                + ("PENDING".equals(status) ? ", pending_on = (SELECT s.today FROM sheet s WHERE s.id = claim.sheet_id)" : "")
                + " WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, status);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
    }

    /**
     * The due a claim would have fixed if it were settled now (see fixDue) from the status given
     * (bound by a statement while one binds it, whether OPEN or PENDING), with its late charge as it is today on top; null
     * when it has none.
     */
    private static BigDecimal dueNow(Connection c, String sheet, long claimId, String asStatus)
            throws SQLException {
        Claim claim = requireClaim(c, sheet, claimId);
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claim.personId());
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person");
                }
            }
        }
        // Worked out as the claim is before it is settled, so its late charge counts.
        Claim open = new Claim(claim.id(), claim.personId(), claim.amount(), claim.date(), claim.note(), asStatus,
                claim.number(), null, claim.openedBy(), claim.stated(), claim.statedDue(), claim.corrects(),
                claim.correctsDate(), claim.dueBy(), claim.log(), claim.deferredUntil(), claim.deferred(), claim.proofs(), claim.splitFrom(), claim.lockedBy(), claim.lateEntry(), claim.remindedOn(), claim.grace(), claim.ref(), claim.tags(), claim.voidReason(), claim.comments(), claim.editedBy(), claim.settleBatch(), claim.lines(), claim.added(), claim.reviewOn(), claim.waived(), claim.photoProofs(), claim.held(), claim.shares(), claim.reviewAssignee(), claim.pendingOn());
        return StatementController.due(open, StatementController.ratesByGrade(c, sheet),
                PersonController.grades(c, sheet, claim.personId()),
                SettingsController.floor(c, sheet), StatementController.late(c, sheet));
    }

    /** An amount times a rate percent, divided by 100, rounded to the cent as given; null with no rate. */
    static BigDecimal due(BigDecimal amount, BigDecimal pct, RoundingMode rounding) {
        return pct == null ? null : amount.multiply(pct).divide(BigDecimal.valueOf(100), 2, rounding);
    }

    private static void setNumber(Connection c, String sheet, long claimId, String number) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET claim_number = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setObject(1, number);
            ps.setLong(2, claimId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
    }

    private static Claim requireClaim(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, amount, claim_date, note, status, claim_number, settled_due, opened_by, stated, stated_due, corrects, due_by, "
                        + "(SELECT k.claim_date FROM claim k WHERE k.sheet_id = claim.sheet_id AND k.person_id = claim.person_id "
                        + "AND k.claim_number = claim.corrects), deferred_until, "
                        + "(deferred_until IS NOT NULL AND NOT stated AND deferred_until > (SELECT s.today FROM sheet s WHERE s.id = claim.sheet_id)), proofs, split_from, locked_by, late_entry, reminded_on, ext_ref, tags, void_reason, edited_by, settle_batch, added_seq, review_on, waived, photo_proofs, held, review_assignee, pending_on "
                        + "FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such claim");
                }
                Claim claim = claim(rs, logs(c, sheet, claimId).getOrDefault(claimId, List.of()),
                        comments(c, sheet, claimId).getOrDefault(claimId, List.of()),
                        lines(c, sheet, claimId).getOrDefault(claimId, List.of()),
                        shares(c, sheet, claimId).getOrDefault(claimId, List.of()));
                return claim.withGrace(SettingsController.graceFor(SettingsController.graces(c, sheet),
                        PersonController.grades(c, sheet, claim.personId()), LocalDate.parse(claim.date())));
            }
        }
    }

    /**
     * Writes a line to the claim's status log for the status it now has: the user, the sheet's today
     * and the claim's due as it is computed now (see StatementController#due; n/a with none).
     */
    private static void logStatus(Connection c, String sheet, String user, long claimId) throws SQLException {
        Claim claim = requireClaim(c, sheet, claimId);
        StatementController.Late late = StatementController.late(c, sheet);
        BigDecimal due = StatementController.due(claim, StatementController.ratesByGrade(c, sheet),
                PersonController.grades(c, sheet, claim.personId()), SettingsController.floor(c, sheet), late);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setString(3, claim.status());
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(late.today()));
            ps.setString(6, due == null ? "n/a" : due.setScale(2, RoundingMode.HALF_EVEN).toPlainString());
            ps.executeUpdate();
        }
    }

    /** The status log lines of the sheet's claims (or of the one claim given), by claim id, oldest first. */
    private static Map<Long, List<String>> logs(Connection c, String sheet, Long claimId) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, status, by_user, log_date, due FROM claim_log WHERE sheet_id = ?"
                        + (claimId == null ? "" : " AND claim_id = ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (claimId != null) {
                ps.setLong(2, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2) + " by "
                            + rs.getString(3) + " on " + rs.getDate(4).toLocalDate() + " due=" + rs.getString(5));
                }
            }
        }
        return out;
    }

    private static Claim claim(ResultSet rs, List<String> log, List<String> comments, List<String> lines,
            List<Share> shares) throws SQLException {
        return new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6),
                rs.getString(7),
                rs.getBigDecimal(8) == null ? null : rs.getBigDecimal(8).setScale(2).toPlainString(),
                rs.getString(9), rs.getBoolean(10),
                rs.getBigDecimal(11) == null ? null : rs.getBigDecimal(11).setScale(2).toPlainString(),
                rs.getString(12),
                rs.getDate(14) == null ? null : rs.getDate(14).toLocalDate().toString(),
                rs.getDate(13).toLocalDate().toString(), log,
                rs.getDate(15) == null ? null : rs.getDate(15).toLocalDate().toString(), rs.getBoolean(16),
                rs.getInt(17), rs.getString(18), rs.getString(19), rs.getBoolean(20),
                rs.getDate(21) == null ? null : rs.getDate(21).toLocalDate().toString(), 0, rs.getString(22), rs.getString(23), rs.getString(24), comments, rs.getString(25),
                (Integer) rs.getObject(26), lines, rs.getLong(27),
                rs.getDate(28) == null ? null : rs.getDate(28).toLocalDate().toString(), rs.getBoolean(29), rs.getInt(30), rs.getBoolean(31), shares, rs.getString(32),
                rs.getDate(33) == null ? null : rs.getDate(33).toLocalDate().toString());
    }

    /** Every claim on the sheet by person id, each person's newest first. */
    static Map<Long, List<Claim>> claimsByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<Claim>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, amount, claim_date, note, status, claim_number, settled_due, opened_by, stated, stated_due, corrects, due_by, "
                        + "(SELECT k.claim_date FROM claim k WHERE k.sheet_id = claim.sheet_id AND k.person_id = claim.person_id "
                        + "AND k.claim_number = claim.corrects), deferred_until, "
                        + "(deferred_until IS NOT NULL AND NOT stated AND deferred_until > (SELECT s.today FROM sheet s WHERE s.id = claim.sheet_id)), proofs, split_from, locked_by, late_entry, reminded_on, ext_ref, tags, void_reason, edited_by, settle_batch, added_seq, review_on, waived, photo_proofs, held, review_assignee, pending_on "
                        + "FROM claim WHERE sheet_id = ? ORDER BY list_order DESC, id DESC")) {
            ps.setString(1, sheet);
            Map<Long, List<String>> logs = logs(c, sheet, null);
            Map<Long, List<String>> comments = comments(c, sheet, null);
            Map<Long, List<String>> lines = lines(c, sheet, null);
            Map<Long, List<Share>> shares = shares(c, sheet, null);
            Map<String, NavigableMap<LocalDate, String>> graces = SettingsController.graces(c, sheet);
            Map<Long, List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Claim claim = claim(rs, logs.getOrDefault(rs.getLong(1), List.of()),
                            comments.getOrDefault(rs.getLong(1), List.of()),
                            lines.getOrDefault(rs.getLong(1), List.of()),
                            shares.getOrDefault(rs.getLong(1), List.of()));
                    claim = claim.withGrace(SettingsController.graceFor(graces,
                            grades.getOrDefault(claim.personId(), List.of()), LocalDate.parse(claim.date())));
                    out.computeIfAbsent(claim.personId(), k -> new ArrayList<>()).add(claim);
                }
            }
        }
        return out;
    }

    private static BigDecimal amount(ClaimBody body) {
        String raw = body == null || body.amount() == null ? "" : body.amount().trim();
        if (!AMOUNT.matcher(raw).matches()) {
            throw new BadRequestResponse("the amount must be a number with up to two decimals");
        }
        return new BigDecimal(raw).setScale(2);
    }

    /**
     * The number a claim of this amount corrects: null for an amount of 0.00 or more, which may not
     * name one. A negative amount is a correction, refused (400) unless the body names by number a
     * SETTLED claim of the same person.
     */
    private static String requireCorrects(Connection c, String sheet, long personId, BigDecimal amount,
            ClaimBody body, Long excludeId) throws SQLException {
        String raw = body == null || body.corrects() == null ? "" : body.corrects().trim();
        if (amount.signum() >= 0) {
            if (!raw.isEmpty()) {
                throw new BadRequestResponse("only a claim with a negative amount can correct another");
            }
            return null;
        }
        if (raw.isEmpty()) {
            throw new BadRequestResponse("a negative amount must name the number of the settled claim it corrects");
        }
        String number = raw;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND person_id = ? AND claim_number = ? AND status = 'SETTLED'")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, number);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("a correction must name a settled claim of the same person");
                }
            }
        }
        requireWithinRemaining(c, sheet, personId, number, amount, excludeId);
        return number;
    }

    private static String requireCorrects(Connection c, String sheet, long personId, BigDecimal amount,
            ClaimBody body) throws SQLException {
        return requireCorrects(c, sheet, personId, amount, body, null);
    }

    /**
     * Refuses (400) a correction of this (negative) amount larger than what remains of the claim it
     * corrects: that claim's amount less the amounts of the corrections already made against it,
     * VOID and DELETED ones left out (and {@code excludeId}, the claim being changed, if any).
     */
    static void requireWithinRemaining(Connection c, String sheet, long personId, String number,
            BigDecimal amount, Long excludeId) throws SQLException {
        BigDecimal remaining;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.amount + COALESCE((SELECT SUM(x.amount) FROM claim x WHERE x.sheet_id = k.sheet_id "
                        + "AND x.person_id = k.person_id AND x.corrects = k.claim_number "
                        + "AND x.status NOT IN ('VOID', 'DELETED') AND x.id <> ?), 0) "
                        + "FROM claim k WHERE k.sheet_id = ? AND k.person_id = ? AND k.claim_number = ? AND k.status = 'SETTLED'")) {
            ps.setLong(1, excludeId == null ? -1L : excludeId);
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.setString(4, number);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("a correction must name a settled claim of the same person");
                }
                remaining = rs.getBigDecimal(1);
            }
        }
        if (amount.negate().compareTo(remaining) > 0) {
            throw new BadRequestResponse("a correction may not exceed what remains of the claim it corrects ("
                    + remaining.setScale(2).toPlainString() + ")");
        }
    }

    private static LocalDate date(ClaimBody body, LocalDate today) {
        String raw = body == null || body.date() == null ? "" : body.date().trim();
        if (raw.isEmpty()) {
            return today;
        }
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the date must be a date (YYYY-MM-DD)");
        }
    }

    private static String note(ClaimBody body) {
        return body == null || body.note() == null ? "" : body.note().trim();
    }

    /** A claim's external reference, trimmed; null when blank (a blank reference is no reference). */
    private static String ref(ClaimBody body) {
        String raw = body == null || body.ref() == null ? "" : body.ref().trim();
        return raw.isEmpty() ? null : raw;
    }

    /**
     * A pasted line's note split into the note and its reference: a note (trimmed) ending in
     * " #<reference>" gives that reference, and the part before it is the note. {note, ref-or-null}.
     */
    private static String[] pastedNoteAndRef(String raw) {
        String note = raw == null ? "" : raw.trim();
        int at = note.lastIndexOf(" #");
        if (at >= 0 && !note.substring(at + 2).isBlank()) {
            return new String[] { note.substring(0, at), note.substring(at + 2) };
        }
        return new String[] { note, null };
    }

    /**
     * Refuses (409, with {@code refTaken} in the details) a reference another claim on the sheet
     * already has, compared without regard to case; the claim being edited (if any) is left out.
     */
    private static void requireRefFree(Connection c, String sheet, String ref, Long claimId) throws SQLException {
        if (ref == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim WHERE sheet_id = ? AND ref_key = LOWER(?)" + (claimId == null ? "" : " AND id <> ?"))) {
            ps.setString(1, sheet);
            ps.setString(2, ref);
            if (claimId != null) {
                ps.setLong(3, claimId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw refTaken(ref);
                }
            }
        }
    }

    private static ConflictResponse refTaken(String ref) {
        return new ConflictResponse("the reference " + ref + " is already used on the sheet", Map.of("refTaken", ref));
    }

    /** Runs an insert or update of a claim's reference, refusing (409) one the unique index rejects. */
    private static int executeRefUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (java.sql.SQLIntegrityConstraintViolationException e) {
            throw refTaken("");
        }
    }

    /**
     * A claim's tags from the body: comma separated, each trimmed and lower-cased, blanks and repeats
     * dropped, sorted and joined by commas; null when there are none.
     */
    static String tags(ClaimBody body) {
        return normalTags(body == null ? null : body.tags());
    }

    /**
     * Tags as typed (comma separated; null for none): each trimmed and lower-cased, blanks and repeats
     * dropped, sorted and joined by commas; null when there are none.
     */
    static String normalTags(String typed) {
        String raw = typed == null ? "" : typed;
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (String part : raw.split(",")) {
            String tag = part.trim().toLowerCase(java.util.Locale.ROOT);
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        return out.isEmpty() ? null : String.join(",", out);
    }

    /** Keeps each of the tags (as stored on a claim; null for none) among the sheet's tags ever used. */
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

    /** GET /api/sheets/{id}/tags — every tag ever given to a claim on the sheet, sorted. */
    public static void tagsUsed(Context ctx) throws SQLException {
        String sheet = SheetController.sheetId(ctx);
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

    /** The tags field of a CLAIM_ADDED line: " tags=<tags>", or nothing without any. */
    private static String tagsField(String tags) {
        return tags == null ? "" : " tags=" + tags;
    }

    /** The ref field of a CLAIM_ADDED line: " ref=<reference>", or nothing without one. */
    private static String refField(String ref) {
        return ref == null ? "" : " ref=" + ref;
    }

    /**
     * Records a claim change, once it is written: the event, sheet, user, then person, amount, date,
     * and the claim's number when it has one.
     */
    private static void audit(String event, String sheet, String user, String person, BigDecimal amount,
            LocalDate date, String number) {
        audit(event, sheet, user, person, amount, date, number, "");
    }

    /** As above, with extra fields (each led by a space) at the end of the line. */
    private static void audit(String event, String sheet, String user, String person, BigDecimal amount,
            LocalDate date, String number, String extra) {
        Audit.record(auditLine(event, sheet, user, person, amount, date, number, extra));
    }

    private static String auditLine(String event, String sheet, String user, String person, BigDecimal amount,
            LocalDate date, String number, String extra) {
        return event + " sheet=" + sheet + " by=" + user + " person=" + person
                + " amount=" + amount.setScale(2).toPlainString() + " date=" + date
                + (number == null ? "" : " number=" + number) + extra;
    }

    /** The person's name; refuses a person not on the sheet. */
    private static String requirePerson(Connection c, String sheet, long personId) throws SQLException {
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
}
