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
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The people on a sheet: listed by their position (new people at the end), added and edited through a form. */
public final class PersonController {

    private static final java.util.regex.Pattern TERMS = java.util.regex.Pattern.compile("\\d{1,4}");

    private PersonController() {
    }

    /**
     * A person as typed in the form; on an edit, {@code version} is the version the editor loaded.
     * {@code gradeFrom} is the date the grade is recorded from (blank: the sheet's today); the first
     * grade a person is given applies from the beginning of time, whatever it says.
     */
    public record PersonForm(String name, String grade, String gradeFrom, Long version, String terms, String contact,
            String tags, String termsFrom) {

        PersonForm(String name, String grade, String gradeFrom, Long version, String terms, String contact,
                String tags) {
            this(name, grade, gradeFrom, version, terms, contact, tags, null);
        }

        PersonForm(String name, String grade, String gradeFrom, Long version, String terms, String contact) {
            this(name, grade, gradeFrom, version, terms, contact, null);
        }
    }

    /**
     * A validated person form: its from-date null when left blank; {@code tags} the person's tags,
     * sorted (null: not given, so a save keeps the tags stored).
     */
    record ValidForm(String name, String grade, LocalDate gradeFrom, Long version, Integer terms, String contact,
            List<String> tags, LocalDate termsFrom) {

        ValidForm(String name, String grade, LocalDate gradeFrom, Long version, Integer terms, String contact,
                List<String> tags) {
            this(name, grade, gradeFrom, version, terms, contact, tags, null);
        }

        ValidForm(String name, String grade, LocalDate gradeFrom, Long version, Integer terms, String contact) {
            this(name, grade, gradeFrom, version, terms, contact, null);
        }

        /** This form with another grade. */
        ValidForm withGrade(String other) {
            return new ValidForm(name, other, gradeFrom, version, terms, contact, tags, termsFrom);
        }
    }

    /**
     * A person as the screen shows them: with their claims, how many statements were taken, and the
     * last statement's due-total (null: n/a, or none taken) and date (null: none taken), and the ids
     * of their patrons (other people on the sheet). {@code grade} is the grade in force on the sheet's
     * today (null: none yet); {@code grades} every grade recorded, earliest first; {@code terms} the
     * person's own terms in days (null: none); {@code contact} their contact (null: none);
     * {@code aliases} their aliases, sorted as names are compared; {@code clashing} whether their name
     * or an alias is used as a name or alias on another sheet of the sheet's tree; {@code tags} the
     * person's tags, sorted (none: empty); {@code snapshots} their snapshot lines, oldest first, each
     * as {@code <the day being left> <due-total>}; {@code statements} their statement lines still
     * standing, oldest first, each as {@code <statement date> <due-total>}.
     */
    public record Person(long id, String name, String grade, long version, List<ClaimController.Claim> claims,
            int statementCount, String statedTotal, String statementDate, String retiredFrom, boolean held,
            List<PersonHolds.Hold> holds, List<Long> patrons, List<PersonGrades.GradeFrom> grades, Integer terms,
            String contact, List<String> aliases, boolean clashing, String origin,
            List<PersonRetirements.Retirement> retirements, List<String> tags, List<String> snapshots,
            List<String> statements) {

        /** The person with their holds: held when they have any. */
        Person(long id, String name, String grade, long version, List<ClaimController.Claim> claims,
                int statementCount, String statedTotal, String statementDate, String retiredFrom,
                List<PersonHolds.Hold> holds, List<Long> patrons, List<PersonGrades.GradeFrom> grades,
                Integer terms, String contact, List<String> aliases, boolean clashing, String origin,
                List<PersonRetirements.Retirement> retirements, List<String> tags, List<String> snapshots,
                List<String> statements) {
            this(id, name, grade, version, claims, statementCount, statedTotal, statementDate, retiredFrom,
                    !holds.isEmpty(), holds, patrons, grades, terms, contact, aliases, clashing, origin, retirements, tags,
                    snapshots, statements);
        }

        /** A person with a retirement date set counts as retired, whatever the date. */
        public boolean retired() {
            return retiredFrom != null;
        }

        /** Whether the sheet's today has reached the person's retirement date. */
        boolean retiredOn(LocalDate today) {
            return retiredFrom != null && !today.isBefore(LocalDate.parse(retiredFrom));
        }
    }

    /** The retire form: the date the person is retired from (blank: the sheet's today). */
    public record RetireForm(String date) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(people(c, sheet));
        }
    }

    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        ValidForm form = validate(ctx.bodyAsClass(PersonForm.class));
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            ctx.status(201).json(insert(c, sheet, user, form));
        });
    }

    /** Add a validated person to the sheet, with its audit records; refused (409) when the name is in use. */
    static Person insert(Connection c, String sheet, String user, ValidForm form) throws SQLException {
        RetiredGrades.refuseIfRetired(c, sheet, form.grade());
        requireUniqueName(c, sheet, form.name(), null);
        requireUniqueInTree(c, sheet, form.name());
        requireUniqueContact(c, sheet, form.contact(), null);
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, terms, added_on, contact, tags, list_pos) VALUES (?, ?, ?, ?, ?, ?,"
                        + " (SELECT COALESCE(MAX(q.list_pos), 0) + 1 FROM person q WHERE q.sheet_id = ?))",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, form.name());
            // terms with a from-date are recorded from it, with none before
            ps.setObject(3, form.termsFrom() == null ? form.terms() : null);
            ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
            List<String> tags = form.tags() == null ? List.of() : form.tags();
            ps.setString(5, form.contact());
            ps.setString(6, ClaimController.storedTags(tags));
            ps.setString(7, sheet);
            executeUnique(ps);
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            // the first grade a person is given applies from the beginning of time
            PersonGrades.record(c, sheet, id, form.grade(), null);
            if (form.termsFrom() != null) {
                PersonTerms.record(c, sheet, id, form.terms(), form.termsFrom());
            }
            ClaimController.useTags(c, sheet, tags);
            List<String> fields = new ArrayList<>(List.of("name=" + form.name(), "grade=" + form.grade()));
            if (form.terms() != null) {
                fields.add("terms=" + form.terms());
            }
            if (form.contact() != null) {
                fields.add("contact=" + form.contact());
            }
            Audit.change("PERSON_ADDED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            return person(c, sheet, id);
        }
    }

    /** The import box's input: lines of {@code name,grade,terms,contact}. */
    public record ImportForm(String text) {
    }

    /** How many people an import added, and how many it updated. */
    public record ImportResult(int added, int updated) {
    }

    /**
     * Import lines of {@code name,grade,terms,contact} (terms and contact may be absent or blank;
     * blank lines are skipped): every line is checked first by the person form's rules, and a name
     * or contact repeated within the paste refuses it as one already in use would; when any line
     * fails nothing is imported. Otherwise, in order, a line whose name matches a person on the
     * sheet (by name or alias) updates them as the person form saves them — grade from the sheet's
     * today, terms and contact set when the line gives them — and every other line adds a person
     * as the form adds them.
     */
    public static void importPeople(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        ImportForm body = ctx.bodyAsClass(ImportForm.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<ValidForm> checked = new ArrayList<>();
        // which lines left the grade blank: a person they add takes the sheet's default grade
        List<Boolean> gradeBlank = new ArrayList<>();
        int lineNo = 0;
        for (String line : text.split("\\r?\\n")) {
            lineNo++;
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("Line " + lineNo + ": type name,grade,terms,contact");
            }
            boolean blank = f[1].isBlank();
            gradeBlank.add(blank);
            checked.add(validate(new PersonForm(f[0], blank ? "A" : f[1], null, null,
                    f.length > 2 ? f[2] : null, f.length > 3 ? f[3] : null)));
        }
        if (checked.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,grade,terms,contact");
        }
        Set<String> names = new java.util.HashSet<>();
        Set<String> contacts = new java.util.HashSet<>();
        for (ValidForm form : checked) {
            if (!names.add(PersonAliases.key(form.name()))) {
                throw nameInUse();
            }
            if (form.contact() != null && !contacts.add(form.contact())) {
                throw new ConflictResponse("That contact is already in use on this sheet");
            }
        }
        Audit.deferred(() -> Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            // each line in order: a name matching a person (by name or alias) updates them as the
            // form would save them; any other line adds, as the form adds; a refusal rolls back all
            Set<Long> matched = new java.util.HashSet<>();
            int added = 0;
            int updated = 0;
            String defaultGrade = SettingsController.defaultGrade(c, sheet);
            for (int i = 0; i < checked.size(); i++) {
                ValidForm form = checked.get(i);
                boolean blankGrade = gradeBlank.get(i);
                Long id = idByName(c, sheet, form.name());
                if (id == null) {
                    requireUniqueInTree(c, sheet, form.name());
                    insert(c, sheet, user, blankGrade ? form.withGrade(defaultGrade) : form);
                    added++;
                    continue;
                }
                if (!matched.add(id)) {
                    throw nameInUse();
                }
                Person current = person(c, sheet, id);
                requireUniqueInTree(c, sheet, current.name());
                if (PersonAliases.clashing(PersonAliases.treeKeys(c, sheet), "", current.aliases())) {
                    throw nameInUse();
                }
                // a blank grade keeps the person's grade as it is
                ValidForm edit = new ValidForm(current.name(),
                        blankGrade && current.grade() != null ? current.grade() : form.grade(), null, current.version(),
                        form.terms() != null ? form.terms() : current.terms(),
                        form.contact() != null ? form.contact() : current.contact());
                if (save(c, sheet, user, current, edit) == null) {
                    throw new ConflictResponse("Someone else saved " + current.name() + " meanwhile");
                }
                updated++;
            }
            ctx.status(201).json(new ImportResult(added, updated));
        }));
    }

    /** The quick-add bar's input: a person's name and a claim amount. */
    public record QuickAddForm(String name, String amount) {
    }

    /**
     * Quick-add: a DRAFT claim of the amount, dated the entry date while set (else the sheet's today) with an empty note, for the
     * named person (matched as names are compared: trimmed, without regard to case), who is added
     * with the sheet's default grade (A when blank) when not on the sheet. All of it is checked before anything is written, so a
     * refusal leaves no new person and no audit record. Answers with the person as stored now.
     */
    public static void quickAdd(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        QuickAddForm body = ctx.bodyAsClass(QuickAddForm.class);
        ValidForm checked = validate(new PersonForm(body == null ? null : body.name(), "A", null, null, null, null));
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            // a person added here has the sheet's default grade (A when blank) and no own terms
            ValidForm form = checked.withGrade(SettingsController.defaultGrade(c, sheet));
            ClaimController.Valid claim = ClaimController.validate(
                    new ClaimController.ClaimForm(body.amount(), null, ""), SettingsController.claimDefaultDate(c, sheet));
            Long found = idByName(c, sheet, form.name());
            PeriodController.refuseIfClosed(c, sheet, found != null
                    ? ClaimController.dueByFor(c, sheet, found, claim.date())
                    : Holidays.businessDaysAfter(c, sheet, claim.date(),
                            SettingsController.termsFor(c, sheet, form.grade(), SheetController.today(c, sheet))));
            // quick-add names no claim to correct, so a negative amount is refused
            ClaimController.refuseBadCorrection(c, sheet, null, claim);
            Long id = found;
            String name;
            if (id == null) {
                Person added = insert(c, sheet, user, form);
                id = added.id();
                name = added.name();
            } else {
                name = person(c, sheet, id).name();
                refuseIfRetired(c, sheet, id, claim.date());
            }
            ClaimController.insert(c, sheet, user, id, name, claim);
            ctx.status(201).json(person(c, sheet, id));
        });
    }

    /** The id of the person on the sheet with this name or alias (trimmed, case-insensitive), or null. */
    static Long idByName(Connection c, String sheet, String name) throws SQLException {
        Long byName = idByOwnName(c, sheet, name);
        return byName != null ? byName : PersonAliases.personIdByAlias(c, sheet, name);
    }

    /** The id of the person on the sheet with this name (trimmed, case-insensitive), or null. */
    private static Long idByOwnName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    public static void update(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        ValidForm form = validate(ctx.bodyAsClass(PersonForm.class));
        Database.inTransaction(c -> {
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (form.version() == null || form.version() != current.version()) {
                // Saved by someone else since the editor loaded it: refuse, and send what is stored now.
                ctx.status(HttpStatus.PRECONDITION_FAILED).json(current);
                return;
            }
            // the name must not clash across the tree, nor may any alias the person keeps
            requireUniqueInTree(c, sheet, form.name());
            if (PersonAliases.clashing(PersonAliases.treeKeys(c, sheet), "", current.aliases())) {
                throw nameInUse();
            }
            Person saved = save(c, sheet, user, current, form);
            if (saved == null) {
                // a save that raced past the check above
                ctx.status(HttpStatus.PRECONDITION_FAILED).json(person(c, sheet, id));
                return;
            }
            ctx.json(saved);
        });
    }

    /**
     * Save a validated form over the person as stored, with its audit records: null when the stored
     * version moved on since {@code current} was read. Refused (409) when the name is in use.
     */
    private static Person save(Connection c, String sheet, String user, Person current, ValidForm form)
            throws SQLException {
        long id = current.id();
        // a retired grade cannot be chosen: only a save leaving it as it was, with no from-date
        if (!(form.grade().equals(current.grade()) && form.gradeFrom() == null)) {
            RetiredGrades.refuseIfRetired(c, sheet, form.grade());
        }
        requireUniqueName(c, sheet, form.name(), id);
        requireUniqueContact(c, sheet, form.contact(), id);
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        // tags not given keep those stored
        List<String> tags = form.tags() == null ? current.tags() : form.tags();
        // terms with a from-date are recorded from it; terms changed from those the row showed, with no
        // from-date, are the terms from the beginning of time; otherwise the stored terms are kept
        boolean termsChanged = !java.util.Objects.equals(form.terms(), current.terms());
        Integer baseTerms = form.termsFrom() == null && termsChanged ? form.terms() : baseTerms(c, sheet, id);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET name = ?, terms = ?, contact = ?, tags = ?, version = version + 1"
                        + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
            ps.setString(1, form.name());
            ps.setObject(2, baseTerms);
            ps.setString(3, form.contact());
            ps.setString(4, ClaimController.storedTags(tags));
            ps.setLong(5, id);
            ps.setString(6, sheet);
            ps.setLong(7, current.version());
            if (executeUnique(ps) == 0) {
                return null;
            }
        }
        if (form.termsFrom() != null) {
            PersonTerms.record(c, sheet, id, form.terms(), form.termsFrom());
        }
        // a save leaving the grade as the row showed it, with the from-date blank, records nothing;
        // any other records the form's grade from its from-date (blank: the sheet's today)
        if (!(form.grade().equals(current.grade()) && form.gradeFrom() == null)) {
            PersonGrades.record(c, sheet, id, form.grade(),
                    form.gradeFrom() == null ? today : form.gradeFrom());
        }
        ClaimController.useTags(c, sheet, tags);
        Person saved = person(c, sheet, id);
        List<String> fields = new ArrayList<>(List.of("name=" + saved.name(), "grade=" + saved.grade()));
        // terms changed from what the row showed: the terms now in force on the sheet's today, empty when none
        if (termsChanged) {
            fields.add("terms=" + (saved.terms() == null ? "" : saved.terms()));
        }
        // contact changed from the one stored: its new value, empty when cleared
        if (!java.util.Objects.equals(form.contact(), current.contact())) {
            fields.add("contact=" + (form.contact() == null ? "" : form.contact()));
        }
        Audit.change("PERSON_EDITED", sheet, user, fields.toArray(String[]::new));
        Rollup.audit(c, sheet, user, before);
        return saved;
    }

    /** The inline grade form on a person's row: the grade chosen. */
    public record InlineGradeForm(String grade) {
    }

    /**
     * Give one person the chosen grade from the sheet's today, from the select on their row: saved
     * exactly as the person form would save them with everything else left as stored, with the same
     * PERSON_EDITED and rollup records. Refused (400) for a grade not of the sheet, (404) for a person
     * not on the sheet; a refusal changes nothing.
     */
    public static void inlineGrade(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        InlineGradeForm body = ctx.bodyAsClass(InlineGradeForm.class);
        ValidForm valid = validate(new PersonForm("-", body == null ? null : body.grade(), null, null, null, null));
        Database.inTransaction(c -> {
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            Person saved = save(c, sheet, user, current, new ValidForm(current.name(), valid.grade(), null,
                    current.version(), current.terms(), current.contact()));
            if (saved == null) {
                ctx.status(HttpStatus.PRECONDITION_FAILED).json(person(c, sheet, id));
                return;
            }
            ctx.json(saved);
        });
    }

    /** The bulk grade form: the selected people, the grade, and its from-date (blank: the sheet's today). */
    public record BulkGradeForm(List<Long> personIds, String grade, String from) {
    }

    /** How many people a bulk grade changed. */
    public record BulkGradeResult(int changed) {
    }

    /**
     * Give the selected people a grade together from a date (blank: the sheet's today): each, in list
     * order, is saved exactly as the person form would save them with their name and terms left as
     * they are, with the same PERSON_EDITED and rollup records. Refused (400) for a grade not of the sheet
     * or a date not YYYY-MM-DD, (404) for a person not on the sheet; a refusal changes nothing.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkGradeForm form = ctx.bodyAsClass(BulkGradeForm.class);
        List<Long> ids = form == null || form.personIds() == null ? List.of() : form.personIds();
        ValidForm valid = validate(new PersonForm("-", form == null ? null : form.grade(),
                form == null ? null : form.from(), null, null, null));
        // a viewer's bulk grade goes through with nothing done, as the other bulk actions do
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.asOfOf(ctx) != null) {
                ctx.json(new BulkGradeResult(0));
                return;
            }
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            // a blank from-date stays blank: the save treats it as the person form does
            LocalDate from = valid.gradeFrom();
            int changed = 0;
            for (Person current : people(c, sheet)) {
                if (!ids.contains(current.id())) {
                    continue;
                }
                save(c, sheet, user, current, new ValidForm(current.name(), valid.grade(), from,
                        current.version(), current.terms(), current.contact()));
                changed++;
            }
            if (changed != ids.stream().distinct().count()) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            ctx.json(new BulkGradeResult(changed));
        });
    }

    /** The grade merge form: the grade merged and the grade it is merged into. */
    public record GradeMergeForm(String from, String into) {
    }

    /** How many people a grade merge moved. */
    public record GradeMergeResult(int merged) {
    }

    /**
     * Merge a grade into another: every person whose grade in force on the sheet's today is the
     * merged grade is given the other from the sheet's today, each in list order saved exactly as the
     * person form would save them, with the same PERSON_EDITED and rollup records, after one
     * GRADE_MERGED record. The merge is retroactive: every grade record of a moved person on the merged
     * grade then becomes the other grade, so all their claims, whatever their date, use the other
     * grade's rates, terms and thresholds; frozen and statement-bound figures are unchanged. The
     * figures the merge as a whole moved are recorded last. Refused (400) for a grade not of the sheet or the same grade twice, (403) for
     * anyone but a steward; a refusal changes nothing.
     */
    public static void mergeGrade(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        GradeMergeForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(GradeMergeForm.class);
        String from = form == null || form.from() == null ? "" : form.from().trim();
        String into = form == null || form.into() == null ? "" : form.into().trim();
        if (!RetiredGrades.CODE.matcher(from).matches() || !RetiredGrades.CODE.matcher(into).matches()) {
            throw new BadRequestResponse("A grade is one of the sheet's grades");
        }
        if (from.equals(into)) {
            throw new BadRequestResponse("A grade cannot be merged into itself");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can merge grades");
            }
            RetiredGrades.requireKnown(c, sheet, from);
            RetiredGrades.refuseIfRetired(c, sheet, into);
            LocalDate today = SheetController.today(c, sheet);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Audit.change("GRADE_MERGED", sheet, user, "from=" + from, "into=" + into);
            int merged = 0;
            for (Person current : people(c, sheet)) {
                if (!from.equals(PersonGrades.on(PersonGrades.of(c, sheet, current.id()), today))) {
                    continue;
                }
                Person latest = person(c, sheet, current.id());
                if (save(c, sheet, user, latest, new ValidForm(latest.name(), into, null,
                        latest.version(), latest.terms(), latest.contact())) == null) {
                    throw new ConflictResponse("A person changed while the grade was merged");
                }
                // retroactive: every grade record of theirs on the merged grade becomes the other
                PersonGrades.regrade(c, sheet, current.id(), from, into);
                merged++;
            }
            // then the figures the merge as a whole moved
            Rollup.audit(c, sheet, user, before);
            ctx.json(new GradeMergeResult(merged));
        });
    }

    /**
     * Take the person's statement: record their due-total now, and bind every claim of theirs that
     * counts to the figure it has now (unbinding the ones that do not count). Their due-total is the
     * sum of the counting claims' figures; it is n/a when their grade has no rate in force on the
     * sheet's today, unless a counting claim has a figure (fixed, or at the grade in force on its
     * date) — as on screen.
     */
    /** The statement form: the date it is taken as of (blank: now, on the sheet's today). */
    public record StatementForm(String asOf) {
    }

    /** A claim's figures at the end of a day: whether it counted, its bound figure and its due. */
    private record Stated(boolean counts, BigDecimal figure, BigDecimal due) {
    }

    /**
     * Take the person's statement: record their due-total now, and bind every claim of theirs that
     * counts to the figure it has now (unbinding the ones that do not count). Their due-total is the
     * sum of the counting claims' figures; it is n/a when their grade has no rate in force on the
     * sheet's today, unless a counting claim has a figure (fixed, or at the grade in force on its
     * date) — as on screen.
     *
     * <p>Taken as of a date (on or before the sheet's today), it binds the claims that counted at the
     * end of that date to their figures as they stood then — every change made while the sheet's
     * today was on or before it counts, every later one does not — and that date stands in for the
     * sheet's today in every figure; every other claim of theirs is unbound. The statement's date is
     * that date. Refused (422) for a date after the sheet's today, or before the person was added.
     */
    public static void statement(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        StatementForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(StatementForm.class);
        String asOfText = form == null || form.asOf() == null ? "" : form.asOf().trim();
        LocalDate asOf;
        if (asOfText.isEmpty()) {
            asOf = null;
        } else {
            try {
                asOf = LocalDate.parse(asOfText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A statement's date is YYYY-MM-DD, or blank for now");
            }
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            LocalDate today = SheetController.today(c, sheet);
            if (asOf != null && asOf.isAfter(today)) {
                throw new HttpResponseException(422, "A statement is taken as of a date on or before today");
            }
            LocalDate addedOn = History.addedOn(c, sheet, id);
            if (asOf != null && addedOn != null && asOf.isBefore(addedOn)) {
                throw new HttpResponseException(422, "The person was not on the sheet on " + asOf);
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            LocalDate day = asOf == null ? today : asOf;
            List<PersonGrades.GradeFrom> grades = asOf == null ? current.grades() : History.grades(c, sheet, id, asOf);
            List<PersonHolds.Hold> holds = asOf == null ? current.holds() : History.holds(c, sheet, id, asOf);
            boolean retired = asOf == null ? current.retiredOn(today)
                    : retiredOn(History.retiredFrom(c, sheet, id, asOf), asOf);
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            boolean figured = false;
            int counted = 0;
            // the person's cap is the one in force on the date of their latest claim that counts
            LocalDate latest = null;
            try (PreparedStatement bind = c.prepareStatement(
                    "UPDATE claim SET stated = ?, stated_due = ? WHERE id = ? AND sheet_id = ?")) {
                for (ClaimController.Claim claim : current.claims()) {
                    Stated stated = asOf == null ? statedNow(c, sheet, current, claim, retired)
                            : statedAsOf(c, sheet, grades, holds, retired, claim, asOf);
                    if (stated.counts()) {
                        counted++;
                        LocalDate claimDate = LocalDate.parse(claim.date());
                        if (latest == null || claimDate.isAfter(latest)) {
                            latest = claimDate;
                        }
                        if (stated.due() != null) {
                            total = total.add(stated.due());
                        }
                        figured |= stated.due() != null;
                    }
                    bind.setBoolean(1, stated.counts());
                    bind.setBigDecimal(2, stated.figure());
                    bind.setLong(3, claim.id());
                    bind.setString(4, sheet);
                    bind.executeUpdate();
                    History.bind(c, sheet, claim.id(), stated.counts(), stated.figure());
                }
            }
            if (asOf == null) {
                // like the person's due-total now: their parts of others' shared claims added, the parts
                // of their own claims shared with others taken off
                Rollup.SharedParts parts = Rollup.sharedParts(c, sheet, today);
                for (ClaimController.Claim claim : current.claims()) {
                    BigDecimal given = parts.given().get(claim.id());
                    if (given != null) {
                        total = total.subtract(given);
                    }
                }
                BigDecimal held = parts.held().get(id);
                if (held != null) {
                    total = total.add(held);
                    figured = true;
                }
            }
            String gradeOnDay = PersonGrades.on(grades, day);
            boolean rateOnDay = gradeOnDay != null && (asOf == null
                    ? RateController.rateOn(c, sheet, gradeOnDay, today)
                    : History.rateOn(c, sheet, gradeOnDay, asOf, asOf)) != null;
            BigDecimal sum = rateOnDay || figured ? total : null;
            BigDecimal dueTotal;
            if (asOf == null) {
                dueTotal = SettingsController.capped(sum, SettingsController.capFor(c, sheet, latest),
                        Pools.personCuts(c, sheet).get(id));
            } else {
                BigDecimal cap = History.moneyOn(c, sheet, "cap", latest != null ? latest : asOf, asOf, null);
                dueTotal = sum != null && cap != null && sum.compareTo(cap) > 0 ? cap : sum;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count + 1, stated_total = ?, statement_date = ?"
                            + " WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, dueTotal);
                ps.setDate(2, Date.valueOf(day));
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (person_id, sheet_id, seq, stated_total, statement_date) VALUES (?, ?, ?, ?, ?)")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.setInt(3, current.statementCount() + 1);
                ps.setBigDecimal(4, dueTotal);
                ps.setDate(5, Date.valueOf(day));
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of("name=" + current.name(),
                    "due-total=" + (dueTotal == null ? "n/a" : money(dueTotal)), "claims=" + counted));
            if (asOf != null) {
                fields.add("asof=" + asOf);
            }
            Audit.change("STATEMENT", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            ctx.json(person(c, sheet, id));
        });
    }

    /** A claim as a statement taken now finds it. */
    private static Stated statedNow(Connection c, String sheet, Person person, ClaimController.Claim claim,
            boolean retired) throws SQLException {
        if (!claim.countsLive(person.holds(), retired)) {
            return new Stated(false, null, null);
        }
        // the statement binds the claim's due as shown, late charge included (an already bound one
        // stays at the figure it was bound to)
        BigDecimal due = ClaimController.due(c, sheet, person.grades(), claim);
        return new Stated(true, due, due);
    }

    /**
     * A claim as it stood at the end of a day: its status, settled figure, binding and deferral then,
     * figured with the grades, rates, floor and late percent as they stood then, that day standing in
     * for the sheet's today.
     */
    private static Stated statedAsOf(Connection c, String sheet, List<PersonGrades.GradeFrom> grades,
            List<PersonHolds.Hold> holds, boolean retired, ClaimController.Claim claim, LocalDate day)
            throws SQLException {
        History.Status status = History.status(c, sheet, claim.id(), day);
        if (status == null) {
            return new Stated(false, null, null);
        }
        String settledDue = status.status().equals("SETTLED") ? status.due() : null;
        History.Binding binding = History.binding(c, sheet, claim.id(), day);
        LocalDate deferredOn = History.deferredOn(c, sheet, claim.id());
        boolean deferred = claim.deferredUntil() != null && deferredOn != null && !deferredOn.isAfter(day)
                && (status.status().equals("OPEN") || status.status().equals("SETTLED")) && !binding.stated()
                && day.isBefore(LocalDate.parse(claim.deferredUntil()));
        ClaimController.Claim then = new ClaimController.Claim(claim.id(), claim.personId(), claim.amount(),
                claim.date(), claim.note(), status.status(), claim.number(), settledDue, claim.openedBy(),
                binding.stated(), binding.statedDue(), claim.corrects(), claim.dueBy(), claim.log(),
                claim.deferredUntil(), deferred, claim.proofs(), claim.splitFrom()).withSeq(claim.seq()).withHeld(claim.held());
        if (!then.countsLive(holds, retired)) {
            return new Stated(false, null, null);
        }
        BigDecimal figure = figureAsOf(c, sheet, grades, then, day);
        BigDecimal due = dueAsOf(c, sheet, grades, then, figure, day);
        return new Stated(true, due, due);
    }

    /** {@link ClaimController#figure} as it stood at the end of a day. */
    private static BigDecimal figureAsOf(Connection c, String sheet, List<PersonGrades.GradeFrom> grades,
            ClaimController.Claim claim, LocalDate day) throws SQLException {
        if (claim.settledDue() != null) {
            return new BigDecimal(claim.settledDue());
        }
        if (claim.bound()) {
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        LocalDate date = LocalDate.parse(claim.date());
        String grade = PersonGrades.on(grades, date);
        BigDecimal rate = grade == null ? null : History.rateFor(c, sheet, grade, date, day, ClaimController.seqOf(c, claim));
        if (rate == null) {
            return null;
        }
        return new BigDecimal(claim.amount()).multiply(rate).divide(BigDecimal.valueOf(100), 2,
                roundingAsOf(c, sheet, claim, day));
    }

    /** {@link ClaimController#due} as it stood at the end of a day. */
    private static BigDecimal dueAsOf(Connection c, String sheet, List<PersonGrades.GradeFrom> grades,
            ClaimController.Claim claim, BigDecimal figure,
            LocalDate day) throws SQLException {
        if (figure == null || claim.settledDue() != null || claim.bound() || claim.correction()) {
            return figure;
        }
        BigDecimal floor = History.moneyOn(c, sheet, "floor", LocalDate.parse(claim.date()), day,
                new BigDecimal("1.00"));
        BigDecimal floored = figure.max(floor);
        return floored.add(lateChargeAsOf(c, sheet, grades, claim, floored, day));
    }

    /** {@link ClaimController#lateCharge} with the day standing in for the sheet's today. */
    private static BigDecimal lateChargeAsOf(Connection c, String sheet, List<PersonGrades.GradeFrom> grades,
            ClaimController.Claim claim, BigDecimal figure, LocalDate day) throws SQLException {
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        if (!claim.open() || claim.correction() || claim.deferred()) {
            return zero;
        }
        // a claim whose late charge was waived on or before the day bears none from then on
        LocalDate waivedOn = ClaimController.waivedOn(c, sheet, claim.id());
        if (waivedOn != null && !waivedOn.isAfter(day)) {
            return zero;
        }
        // lateness counts from the due-by plus the grace of the grade in force on the claim's date, as it stood then
        LocalDate date = LocalDate.parse(claim.date());
        String grade = PersonGrades.on(grades, date);
        java.util.Optional<String> grace = grade == null ? null
                : History.settingOn(c, sheet, "grace-" + grade, date, day);
        LocalDate dueBy = LocalDate.parse(claim.dueBy())
                .plusDays(grace == null || grace.isEmpty() ? 0 : Integer.parseInt(grace.get()));
        if (!dueBy.isBefore(day)) {
            return zero;
        }
        long periods = java.time.temporal.ChronoUnit.DAYS.between(dueBy, day) / 30;
        java.math.RoundingMode mode = roundingAsOf(c, sheet, claim, day);
        BigDecimal total = zero;
        for (long k = 1; k <= periods; k++) {
            BigDecimal pct = History.moneyOn(c, sheet, "late-pct", dueBy.plusDays(30 * k), day, zero);
            if (pct.signum() != 0) {
                total = total.add(figure.add(total).multiply(pct).divide(BigDecimal.valueOf(100), 2, mode));
            }
        }
        return total.setScale(2);
    }

    /** How a claim rounds with the day standing in for the sheet's today (a blank policy date). */
    private static java.math.RoundingMode roundingAsOf(Connection c, String sheet, ClaimController.Claim claim,
            LocalDate day) throws SQLException {
        LocalDate policy = SettingsController.policyDateSet(c, sheet);
        LocalDate date = ClaimController.roundingDate(c, sheet, claim);
        // a rounding mode in force on the claim's date, as it stood then, decides first
        java.util.Optional<String> set = History.settingOn(c, sheet, "rounding", date, day);
        java.math.RoundingMode mode = set == null || set.isEmpty() ? null : SettingsController.roundingMode(set.get());
        if (mode != null) {
            return mode;
        }
        return date.isBefore(policy != null ? policy : day) ? java.math.RoundingMode.HALF_UP
                : java.math.RoundingMode.HALF_EVEN;
    }

    /**
     * Cancel the person's last statement: the claims it bound are live again (a figure an earlier
     * statement bound is not restored), the statement count goes down by one, and the row shows the
     * statement before it (or none). Only a steward may; refused (403) for anyone else, (409) for a
     * person with no statement.
     */
    public static void cancelStatement(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can cancel a statement");
            }
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (current.statementCount() <= 0) {
                throw new ConflictResponse("This person has no statement to cancel");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            int seq = current.statementCount();
            // the last statement bound (or unbound) every claim, so any claim still bound is bound by it
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE person_id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            History.unbindAll(c, sheet, id);
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE person_id = ? AND seq = ?")) {
                ps.setLong(1, id);
                ps.setInt(2, seq);
                ps.executeUpdate();
            }
            BigDecimal previousTotal = null;
            Date previousDate = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT stated_total, statement_date FROM statement WHERE person_id = ? AND seq = ?")) {
                ps.setLong(1, id);
                ps.setInt(2, seq - 1);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        previousTotal = rs.getBigDecimal(1);
                        previousDate = rs.getDate(2);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count - 1, stated_total = ?, statement_date = ?"
                            + " WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, previousTotal);
                ps.setDate(2, previousDate);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Audit.change("STATEMENT_CANCELLED", sheet, user, "name=" + current.name(),
                    "due-total=" + (current.statedTotal() == null ? "n/a" : current.statedTotal()));
            Rollup.audit(c, sheet, user, before);
            ctx.json(person(c, sheet, id));
        });
    }

    /**
     * Retire the person from a date (blank: the sheet's today). They count as retired at once; a
     * claim of theirs dated after it is refused from then on. Their claims keep counting.
     */
    public static void retire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        RetireForm form = ctx.bodyAsClass(RetireForm.class);
        String text = form == null || form.date() == null ? "" : form.date().trim();
        LocalDate typed = retireDate(text);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            retire(c, sheet, user, current, typed == null ? SheetController.today(c, sheet) : typed);
            ctx.json(person(c, sheet, id));
        });
    }

    /** A typed retirement date: null for blank (the sheet's today); refused (400) when not YYYY-MM-DD. */
    private static LocalDate retireDate(String text) {
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
    }

    /** Retire the person from the date, with its PERSON_RETIRED and rollup records. */
    private static void retire(Connection c, String sheet, String user, Person current, LocalDate from)
            throws SQLException {
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setDate(1, Date.valueOf(from));
            ps.setLong(2, current.id());
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        History.retire(c, sheet, current.id(), from);
        Audit.change("PERSON_RETIRED", sheet, user, "name=" + current.name(), "from=" + from);
        Rollup.audit(c, sheet, user, before);
    }

    /**
     * Unretire a retired person on the sheet's today: they are no longer retired, and the retirement
     * is kept as a past one, from its date to today. Refused (422) for anyone not retired.
     */
    public static void unretire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (!current.retired()) {
                throw new HttpResponseException(422, "The person is not retired");
            }
            LocalDate today = SheetController.today(c, sheet);
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = NULL WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            PersonRetirements.add(c, sheet, id, LocalDate.parse(current.retiredFrom()), today);
            History.retire(c, sheet, id, null);
            Audit.change("PERSON_UNRETIRED", sheet, user, "name=" + current.name(), "on=" + today);
            Rollup.audit(c, sheet, user, before);
            ctx.json(person(c, sheet, id));
        });
    }

    /** The bulk retire form: the selected people and the date they retire from (blank: the sheet's today). */
    public record BulkRetireForm(List<Long> personIds, String date) {
    }

    /** How many people a bulk retire retired. */
    public record BulkRetireResult(int retired) {
    }

    /**
     * Retire the selected people together from a date (blank: the sheet's today): each, in list
     * order, is retired exactly as the row's retire does, with the same PERSON_RETIRED and rollup
     * records. Refused (400) for a date not YYYY-MM-DD, (404) for a person not on the sheet; a
     * refusal changes nothing. A viewer's goes through with nothing done.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkRetireForm form = ctx.bodyAsClass(BulkRetireForm.class);
        List<Long> ids = form == null || form.personIds() == null ? List.of() : form.personIds();
        LocalDate typed = retireDate(form == null || form.date() == null ? "" : form.date().trim());
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.asOfOf(ctx) != null) {
                ctx.json(new BulkRetireResult(0));
                return;
            }
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            LocalDate from = typed == null ? SheetController.today(c, sheet) : typed;
            List<Person> chosen = people(c, sheet).stream().filter(p -> ids.contains(p.id())).toList();
            // every one is checked before any is retired, so a refusal writes nothing
            if (chosen.size() != ids.stream().distinct().count()) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            for (Person current : chosen) {
                retire(c, sheet, user, current, from);
            }
            ctx.json(new BulkRetireResult(chosen.size()));
        });
    }

    /** The move form: the direction to move the person in the list, "up" or "down". */
    public record MoveForm(String direction) {
    }

    /**
     * Swap the person with the one above ("up") or below ("down") them in the list. Refused (422) for
     * the top person moving up or the bottom person moving down, (400) for any other direction.
     */
    public static void move(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        MoveForm form = ctx.bodyAsClass(MoveForm.class);
        String direction = form == null || form.direction() == null ? "" : form.direction().trim();
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("Move up or down");
        }
        boolean up = direction.equals("up");
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            List<long[]> order = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, list_pos FROM person WHERE sheet_id = ? ORDER BY list_pos, id FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        order.add(new long[] {rs.getLong(1), rs.getLong(2)});
                    }
                }
            }
            int at = -1;
            for (int i = 0; i < order.size(); i++) {
                if (order.get(i)[0] == id) {
                    at = i;
                }
            }
            if (at < 0) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            int to = up ? at - 1 : at + 1;
            if (to < 0 || to >= order.size()) {
                throw new HttpResponseException(HttpStatus.UNPROCESSABLE_CONTENT.getCode(),
                        up ? "The top person cannot move up" : "The bottom person cannot move down");
            }
            // positions are swapped as numbers 1..n, so ties or gaps left by others never stall a move
            for (int i = 0; i < order.size(); i++) {
                long pos = i == at ? to + 1 : i == to ? at + 1 : i + 1;
                if (order.get(i)[1] != pos) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET list_pos = ? WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, pos);
                        ps.setLong(2, order.get(i)[0]);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                }
            }
            Person moved = person(c, sheet, id);
            Audit.change("PERSON_MOVED", sheet, user, "name=" + moved.name(), "position=" + (to + 1));
            ctx.json(people(c, sheet));
        });
    }

    /** The hold form: the hold's from-date (blank: the sheet's today) and to-date (blank: open ended). */
    public record HoldForm(String from, String to) {
    }

    /**
     * Put the person on hold from a date (blank: the sheet's today) to an optional date; a person may
     * have several holds. Their claims still count in every total; a hold only takes them out of the
     * pools' cuts (their share spread over the others). Refused (400) for a date not YYYY-MM-DD, (422) for a to-date before the
     * from-date.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        HoldForm form = ctx.bodyAsClass(HoldForm.class);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            LocalDate from = holdDate(form == null ? null : form.from(), "from");
            LocalDate to = holdDate(form == null ? null : form.to(), "to");
            if (from == null) {
                from = SheetController.today(c, sheet);
            }
            checkHoldDates(from, to);
            hold(c, sheet, user, current, from, to);
            ctx.json(person(c, sheet, id));
        });
    }

    /** Refused (422) for a hold whose to-date is before its from-date. */
    private static void checkHoldDates(LocalDate from, LocalDate to) {
        if (to != null && to.isBefore(from)) {
            throw new HttpResponseException(422, "A hold's to-date is not before its from-date");
        }
    }

    /** Hold the person from a date to a date (null: open ended), with its PERSON_HELD and rollup records. */
    private static void hold(Connection c, String sheet, String user, Person current, LocalDate from, LocalDate to)
            throws SQLException {
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        PersonHolds.record(c, sheet, current.id(), from, to);
        Audit.change("PERSON_HELD", sheet, user, "name=" + current.name(), "from=" + from);
        Rollup.audit(c, sheet, user, before);
    }

    /** The bulk hold form: the selected people and the hold's from-date (blank: the sheet's today) and to-date (blank: open ended). */
    public record BulkHoldForm(List<Long> personIds, String from, String to) {
    }

    /** How many people a bulk hold held. */
    public record BulkHoldResult(int held) {
    }

    /**
     * Hold the selected people together: each, in list order, is held exactly as the row's hold
     * does, with the same PERSON_HELD and rollup records. Refused (400) for a date not YYYY-MM-DD,
     * (422) for a to-date before the from-date, (404) for a person not on the sheet; a refusal
     * changes nothing. A viewer's goes through with nothing done.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkHoldForm form = ctx.bodyAsClass(BulkHoldForm.class);
        List<Long> ids = form == null || form.personIds() == null ? List.of() : form.personIds();
        LocalDate typedFrom = holdDate(form == null ? null : form.from(), "from");
        LocalDate to = holdDate(form == null ? null : form.to(), "to");
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.asOfOf(ctx) != null) {
                ctx.json(new BulkHoldResult(0));
                return;
            }
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            LocalDate from = typedFrom == null ? SheetController.today(c, sheet) : typedFrom;
            checkHoldDates(from, to);
            List<Person> chosen = people(c, sheet).stream().filter(p -> ids.contains(p.id())).toList();
            // every one is checked before any is held, so a refusal writes nothing
            if (chosen.size() != ids.stream().distinct().count()) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            for (Person current : chosen) {
                hold(c, sheet, user, current, from, to);
            }
            ctx.json(new BulkHoldResult(chosen.size()));
        });
    }

    /** A hold's date as typed: null when blank. */
    private static LocalDate holdDate(String text, String which) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A hold's " + which + "-date is YYYY-MM-DD");
        }
    }

    /** The patron form: the id of the person on the sheet named as a patron. */
    public record PatronForm(Long patronId) {
    }

    /**
     * Name another person on the sheet as the person's patron: refused (422) for the person
     * themselves, (409) for someone already their patron, (404) for someone not on the sheet.
     */
    public static void addPatron(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        PatronForm form = ctx.bodyAsClass(PatronForm.class);
        if (form == null || form.patronId() == null) {
            throw new BadRequestResponse("A patron is required");
        }
        long patronId = form.patronId();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Person current = person(c, sheet, id);
            Person patron = person(c, sheet, patronId);
            if (current == null || patron == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (id == patronId) {
                throw new HttpResponseException(422, "A person cannot be their own patron");
            }
            if (current.patrons().contains(patronId)) {
                throw new ConflictResponse("That person is already a patron");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setLong(3, patronId);
                ps.executeUpdate();
            } catch (SQLIntegrityConstraintViolationException e) {
                throw new ConflictResponse("That person is already a patron");
            }
            Audit.change("PATRON_ADDED", sheet, user, "name=" + current.name(), "patron=" + patron.name());
            ctx.json(person(c, sheet, id));
        });
    }

    /** Every person's patron ids on the sheet, by person id, in the order they were named. */
    private static Map<Long, List<Long>> patronsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY named_seq, patron_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** The person's own terms in days in force on a date, or null when they have none then. */
    static Integer termsOf(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        Integer base;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                base = rs.next() ? rs.getObject(1, Integer.class) : null;
            }
        }
        return PersonTerms.on(base, PersonTerms.of(c, sheet, personId), date);
    }

    /** The person's own terms from the beginning of time, as stored (null: none). */
    private static Integer baseTerms(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getObject(1, Integer.class) : null;
            }
        }
    }

    /** Every retired person's retirement date on the sheet, by person id. */
    static Map<Long, LocalDate> retiredBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, LocalDate> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, retired_from FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getDate(2).toLocalDate());
                }
            }
        }
        return out;
    }

    /** Whether the sheet's today has reached a retirement date (null: not retired). */
    static boolean retiredOn(LocalDate retiredFrom, LocalDate today) {
        return retiredFrom != null && !today.isBefore(retiredFrom);
    }

    /** Refuse (422) a claim dated after the person's retirement date. */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Date from = rs.getDate(1);
                    if (from != null && date.isAfter(from.toLocalDate())) {
                        throw new HttpResponseException(422,
                                "The person is retired from " + from.toLocalDate());
                    }
                }
            }
        }
        PersonRetirements.Retirement past = PersonRetirements.covering(c, sheet, personId, date);
        if (past != null) {
            throw new HttpResponseException(422,
                    "The person was retired from " + past.from() + " to " + past.to());
        }
    }

    private static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }

    private static String date(Date value) {
        return value == null ? null : value.toLocalDate().toString();
    }

    /** One person as stored now, with their claims; null when not on the sheet. */
    static Person person(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, version, statement_count, stated_total, statement_date, retired_from, terms, contact,"
                        + " origin_sheet, tags FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                List<PersonGrades.GradeFrom> grades = PersonGrades.of(c, sheet, id);
                List<String> aliases = PersonAliases.of(c, sheet, id);
                return new Person(id, rs.getString(1), PersonGrades.on(grades, SheetController.today(c, sheet)),
                        rs.getLong(2), ClaimController.bySheet(c, sheet).getOrDefault(id, List.of()),
                        rs.getInt(3), money(rs.getBigDecimal(4)), date(rs.getDate(5)), date(rs.getDate(6)), PersonHolds.of(c, sheet, id),
                        patronsBySheet(c, sheet).getOrDefault(id, List.of()), grades,
                        PersonTerms.on(rs.getObject(7, Integer.class), PersonTerms.of(c, sheet, id),
                                SheetController.today(c, sheet)), rs.getString(8), aliases,
                        PersonAliases.clashing(PersonAliases.treeKeys(c, sheet), rs.getString(1), aliases),
                        rs.getString(9), PersonRetirements.of(c, sheet, id),
                        ClaimController.readTags(rs.getString(10)), PersonSnapshots.of(c, sheet, id),
                        PersonStatements.of(c, sheet, id));
            }
        }
    }

    private static ValidForm validate(PersonForm form) {
        String name = form == null || form.name() == null ? "" : form.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        String grade = form.grade() == null ? "" : form.grade().trim();
        if (!RetiredGrades.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("A grade is one of the sheet's grades");
        }
        String fromText = form.gradeFrom() == null ? "" : form.gradeFrom().trim();
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            try {
                from = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A grade's from-date is YYYY-MM-DD");
            }
        }
        String termsText = form.terms() == null ? "" : form.terms().trim();
        Integer terms = null;
        if (!termsText.isEmpty()) {
            if (!TERMS.matcher(termsText).matches()) {
                throw new BadRequestResponse("A person's terms are a whole number of days, 0 or more");
            }
            terms = Integer.valueOf(termsText);
        }
        String termsFromText = form.termsFrom() == null ? "" : form.termsFrom().trim();
        LocalDate termsFrom = null;
        if (!termsFromText.isEmpty()) {
            try {
                termsFrom = LocalDate.parse(termsFromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A terms from-date is YYYY-MM-DD");
            }
        }
        String contactText = form.contact() == null ? "" : form.contact().trim().toLowerCase(java.util.Locale.ROOT);
        String contact = contactText.isEmpty() ? null : contactText;
        List<String> tags = form.tags() == null ? null : ClaimController.parseTags(form.tags());
        return new ValidForm(name, grade, from, form.version(), terms, contact, tags, termsFrom);
    }

    /**
     * Refuse a name already used on the sheet by another person, or as any alias on the sheet
     * (case-insensitive, trimmed).
     */
    private static void requireUniqueName(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        if (PersonAliases.nameOrAliasInUse(c, sheet, name, exceptId)) {
            throw nameInUse();
        }
    }

    /** Refuse (409) a name used as a name or alias on another sheet of the sheet's tree. */
    private static void requireUniqueInTree(Connection c, String sheet, String name) throws SQLException {
        if (PersonAliases.inUseInTree(c, sheet, name)) {
            throw nameInUse();
        }
    }

    /** Refuse (409) a contact already given to another person on the sheet; a null contact is none. */
    private static void requireUniqueContact(Connection c, String sheet, String contact, Long exceptId)
            throws SQLException {
        if (contact == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND contact = ? AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("That contact is already in use on this sheet");
                }
            }
        }
    }

    /** Run an insert or update; a race past {@link #requireUniqueName} is caught by the constraint. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new ConflictResponse("That name or contact is already in use on this sheet");
        }
    }

    private static ConflictResponse nameInUse() {
        return new ConflictResponse("That name is already in use on this sheet");
    }

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        var claims = ClaimController.bySheet(c, sheet);
        var patrons = patronsBySheet(c, sheet);
        var grades = PersonGrades.bySheet(c, sheet);
        var holds = PersonHolds.bySheet(c, sheet);
        var aliases = PersonAliases.bySheet(c, sheet);
        var treeKeys = PersonAliases.treeKeys(c, sheet);
        var retirements = PersonRetirements.bySheet(c, sheet);
        var snapshots = PersonSnapshots.bySheet(c, sheet);
        var statements = PersonStatements.bySheet(c, sheet);
        var datedTerms = PersonTerms.bySheet(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, version, statement_count, stated_total, statement_date, retired_from, terms, contact,"
                        + " origin_sheet, tags FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    List<PersonGrades.GradeFrom> mine = grades.getOrDefault(id, List.of());
                    out.add(new Person(id, rs.getString(2), PersonGrades.on(mine, today), rs.getLong(3),
                            claims.getOrDefault(id, List.of()), rs.getInt(4), money(rs.getBigDecimal(5)),
                            date(rs.getDate(6)), date(rs.getDate(7)), holds.getOrDefault(id, List.of()),
                            patrons.getOrDefault(id, List.of()), mine,
                            PersonTerms.on(rs.getObject(8, Integer.class), datedTerms.getOrDefault(id, List.of()), today),
                            rs.getString(9), aliases.getOrDefault(id, List.of()),
                            PersonAliases.clashing(treeKeys, rs.getString(2), aliases.getOrDefault(id, List.of())),
                            rs.getString(10), retirements.getOrDefault(id, List.of()),
                            ClaimController.readTags(rs.getString(11)),
                            snapshots.getOrDefault(id, List.of()),
                            statements.getOrDefault(id, List.of())));
                }
            }
        }
        return out;
    }

    static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
