package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The people kept on a sheet: each has a name and a dated grade (A, B or C): each grade recorded is in
 * force from its from-date (the first one from the beginning of time) until the next one.
 */
public final class PersonController {


    /** A person's own terms as the form sends them: a whole number of days, 0 or more. */
    private static final Pattern TERMS = Pattern.compile("\\d{1,4}");

    private PersonController() {
    }

    /**
     * A person's values as a form sends them; {@code version} is the version an editor loaded.
     * {@code termsFrom}: the date the terms are recorded from (blank: from the beginning of time).
     */
    public record PersonInput(String name, String grade, String gradeFrom, String terms, String contact, Integer version, String tags,
            String termsFrom) {
    }

    /** A person's own terms recorded from a date: {@code terms} null means none of their own from then. */
    public record TermsFrom(LocalDate from, Integer terms) {
    }

    /**
     * The SQL condition that the person {@code p}'s retirement date is reached: the sheet's today is on
     * or after it. From then on their live claims leave the totals.
     */
    static final String RETIRED_NOW_P = "(p.retired_from IS NOT NULL AND p.retired_from <="
            + " (SELECT s.today FROM sheet s WHERE s.id = p.sheet_id))";

    /** A hold of a person: from {@code from} to {@code to} inclusive (null: open-ended). */
    public record Hold(String from, String to) {

        boolean covers(LocalDate date) {
            return !LocalDate.parse(from).isAfter(date) && (to == null || !LocalDate.parse(to).isBefore(date));
        }
    }

    /** A SNAPSHOT written for a person: the day being left and their due-total as it stood ("n/a": none). */
    public record SnapshotLine(String day, String dueTotal) {
    }

    /** A past retirement of a person: from its from-date to the day they were unretired. */
    public record Retirement(String from, String to) {
    }

    /** A grade recorded for a person, in force from {@code from} (null: from the beginning of time). */
    public record GradeFrom(String grade, String from) {
    }

    /**
     * A person as sent to the screen, with their statements: how many were taken, and the last one's
     * due-total ("n/a" when it had none) and date; both null before the first statement. {@code held}:
     * whether the person has any hold; {@code holds}: every hold, in the order made (their OPEN claims
     * dated within one, and not bound by a statement, count in no live total). {@code patrons}: the
     * ids of the people the person has named as their patrons. {@code grade}: the grade in force on the
     * sheet's today; {@code grades}: every grade recorded, earliest from-date first.
     */
    public record Person(long id, String name, String grade, int version, int statements, String statedTotal,
            String statedOn, String retiredFrom, boolean held, List<Long> patrons, List<GradeFrom> grades,
            List<Hold> holds, Integer terms, String contact, List<String> aliases, boolean clashing,
            String origin, List<Retirement> retirements, String tags, List<SnapshotLine> snapshots,
            List<StatementLine> statementLines) {

        /** The person with their past retirements, in the order they were unretired. */
        Person withRetirements(List<Retirement> all) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    patrons, grades, holds, terms, contact, aliases, clashing, origin, List.copyOf(all), tags, snapshots, statementLines);
        }

        Person(long id, String name, int version, String retiredFrom, Integer terms, String contact) {
            this(id, name, null, version, 0, null, null, retiredFrom, false, List.of(), List.of(), List.of(), terms,
                    contact, List.of(), false, null, List.of(), null, List.of(), List.of());
        }

        /** The person with their snapshot lines, oldest first. */
        Person withSnapshots(List<SnapshotLine> all) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    patrons, grades, holds, terms, contact, aliases, clashing, origin, retirements, tags,
                    List.copyOf(all), statementLines);
        }

        /** The person with their tags (sorted and comma separated; null: none). */
        Person withTags(String all) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    patrons, grades, holds, terms, contact, aliases, clashing, origin, retirements, all, snapshots, statementLines);
        }

        Person withAliases(List<String> all) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    patrons, grades, holds, terms, contact, List.copyOf(all), clashing, origin, retirements, tags, snapshots, statementLines);
        }

        Person withClashing(boolean c) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    patrons, grades, holds, terms, contact, aliases, c, origin, retirements, tags, snapshots, statementLines);
        }

        /** The person as having come, by a transfer, from the sheet {@code from} ({@code null}: not). */
        Person withOrigin(String from) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    patrons, grades, holds, terms, contact, aliases, clashing, from, retirements, tags, snapshots, statementLines);
        }

        Person withHolds(List<Hold> all) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, !all.isEmpty(),
                    patrons, grades, List.copyOf(all), terms, contact, aliases, clashing, origin, retirements, tags, snapshots, statementLines);
        }

        /** Whether {@code date} is within one of the person's holds. */
        boolean heldOn(LocalDate date) {
            return holds.stream().anyMatch(h -> h.covers(date));
        }

        Person withStatements(Statements s) {
            return new Person(id, name, grade, version, s.count(), s.lastTotal(), s.lastOn(), retiredFrom, held,
                    patrons, grades, holds, terms, contact, aliases, clashing, origin, retirements, tags, snapshots,
                    List.copyOf(s.lines()));
        }

        Person withPatrons(List<Long> ids) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    List.copyOf(ids), grades, holds, terms, contact, aliases, clashing, origin, retirements, tags, snapshots, statementLines);
        }

        /** The person with these terms of their own (those in force on the sheet's today). */
        Person withTerms(Integer t) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    patrons, grades, holds, t, contact, aliases, clashing, origin, retirements, tags, snapshots, statementLines);
        }

        Person withGrades(List<GradeFrom> all, LocalDate today) {
            return new Person(id, name, PersonController.gradeOn(all, today), version, statements, statedTotal, statedOn,
                    retiredFrom, held, patrons, List.copyOf(all), holds, terms, contact, aliases, clashing, origin, retirements, tags, snapshots, statementLines);
        }

        /** The person's grade in force on {@code date}. */
        String gradeOn(LocalDate date) {
            return PersonController.gradeOn(grades, date);
        }
    }

    /** The body of an add-patron: the id of the person named as patron. */
    public record PatronInput(Long patron) {
    }

    /** The body of a hold: its from-date (blank: the sheet's today) and its to-date (blank: open-ended). */
    public record HoldInput(String from, String to) {
    }

    /** The body of a retire: the date the person is retired from; blank is the sheet's today. */
    public record RetireInput(String date) {
    }

    /** A person's statements: how many, and the last one's due-total and date. */
    /** One statement still standing: its date and due-total ("n/a" when it had none). */
    public record StatementLine(String on, String dueTotal) {
    }

    record Statements(int count, String lastTotal, String lastOn, List<StatementLine> lines) {
        static final Statements NONE = new Statements(0, null, null, List.of());
    }

    /** The reply to a save refused because someone else saved the person since the editor loaded it. */
    public record StaleEdit(String error, Person current) {
    }

    /** GET /api/sheets/{id}/people — every person on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(people(c, sheet));
        }
    }

    /**
     * GET /api/sheets/{id}/snapshots — the snapshot lines of every person on the sheet who has any,
     * by person id, oldest first, re-read from the store (for comparing two snapshot dates).
     */
    public static void snapshotList(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(snapshots(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people — adds a person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        PersonInput in = valid(ctx.bodyAsClass(PersonInput.class));
        Integer terms = in.terms().isEmpty() ? null : Integer.valueOf(in.terms());
        String contact = in.contact().isEmpty() ? null : in.contact();
        LocalDate termsFrom = in.termsFrom().isEmpty() ? null : LocalDate.parse(in.termsFrom());
        Person added = Database.transaction(c -> {
            GradeController.requireGrade(c, sheet, in.grade());
            if (termsFrom == null) {
                return insert(c, sheet, by, in.name(), in.grade(), terms, contact, in.tags());
            }
            // Terms with a from-date: the person has none of their own before it.
            Person p = insert(c, sheet, by, in.name(), in.grade(), null, contact, in.tags());
            recordTerms(c, sheet, p.id(), terms, termsFrom);
            return person(c, sheet, p.id());
        });
        ctx.status(201).json(added);
    }

    /** The body of a people import: lines of {@code name,grade,terms,contact}. */
    public record ImportInput(String text) {
    }

    /** What an import did: how many it added and updated, and those people as stored now, in line order. */
    public record Imported(int added, int updated, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people-import — per pasted line of {@code name,grade,terms,contact} (terms
     * and contact may be absent or blank; a blank grade is the sheet's default grade): a line whose name matches a person on the sheet (by name or
     * alias, as names are compared) updates that person as the person form's save would — the grade
     * from the sheet's today, the terms and contact only when the line gives them — writing
     * PERSON_EDITED; any other line adds a person as the person form adds one. Every line is checked
     * first with the form's rules, and a name, person or contact given twice in the paste is refused;
     * when any line fails nothing is changed and nothing is written to the audit file.
     */
    public static void importPeople(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        ImportInput body = ctx.bodyAsClass(ImportInput.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<PersonInput> inputs = new ArrayList<>();
        List<Boolean> blankGrades = new ArrayList<>();
        for (String raw : text.split("\\r?\\n")) {
            if (raw.isBlank()) {
                continue;
            }
            String[] parts = raw.split(",", 4);
            if (parts.length < 2) {
                throw new BadRequestResponse("Each line must be name,grade,terms,contact");
            }
            // A blank grade takes the sheet's default grade, read in the import's transaction.
            boolean blankGrade = parts[1].isBlank();
            blankGrades.add(blankGrade);
            inputs.add(valid(new PersonInput(parts[0], blankGrade ? "A" : parts[1], "", parts.length > 2 ? parts[2] : "",
                    parts.length > 3 ? parts[3] : "", null, null, "")));
        }
        if (inputs.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,grade,terms,contact");
        }
        Imported imported = Audit.held(() -> Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when the sheet does not exist; locks it for the whole import
            Set<String> names = new HashSet<>();
            Set<Long> targets = new HashSet<>();
            Set<String> contacts = new HashSet<>();
            List<Person> matches = new ArrayList<>();
            List<String> sheetGrades = GradeController.grades(c, sheet);
            for (int i = 0; i < inputs.size(); i++) {
                PersonInput in = inputs.get(i);
                if (!blankGrades.get(i) && !sheetGrades.contains(in.grade())) {
                    throw new BadRequestResponse("The grade " + in.grade() + " is not one of the sheet's grades");
                }
                if (!names.add(key(c, in.name()))) {
                    throw new BadRequestResponse("The name " + in.name() + " is given twice in the paste");
                }
                if (!in.contact().isEmpty() && !contacts.add(in.contact())) {
                    throw new BadRequestResponse("The contact " + in.contact() + " is given twice in the paste");
                }
                Person match = byName(c, sheet, in.name());
                matches.add(match);
                String contact = in.contact().isEmpty() ? null : in.contact();
                if (match == null) {
                    requireUniqueName(c, sheet, in.name(), null);
                    requireUniqueContact(c, sheet, contact, null);
                } else {
                    if (!targets.add(match.id())) {
                        throw new BadRequestResponse("The person " + match.name() + " is given twice in the paste");
                    }
                    requireAliasesNotInTree(c, sheet, match.id());
                    requireUniqueContact(c, sheet, contact, match.id());
                }
            }
            List<Person> people = new ArrayList<>();
            int added = 0;
            int updated = 0;
            String defaultGrade = SettingController.defaultGrade(c, sheet);
            for (int i = 0; i < inputs.size(); i++) {
                PersonInput in = inputs.get(i);
                if (blankGrades.get(i)) {
                    in = new PersonInput(in.name(), defaultGrade, in.gradeFrom(), in.terms(), in.contact(),
                            in.version(), in.tags(), in.termsFrom());
                }
                Integer terms = in.terms().isEmpty() ? null : Integer.valueOf(in.terms());
                String contact = in.contact().isEmpty() ? null : in.contact();
                Person match = matches.get(i);
                if (match == null) {
                    people.add(insert(c, sheet, by, in.name(), in.grade(), terms, contact));
                    added++;
                } else {
                    people.add(importUpdate(c, sheet, by, match.id(), in.grade(), terms, contact));
                    updated++;
                }
            }
            return new Imported(added, updated, people);
        }));
        ctx.status(201).json(imported);
    }

    /**
     * Updates a matched person from an import line as the person form's save would, with no from-date:
     * the grade is recorded from the sheet's today when it differs, and the terms and contact are set
     * only when given (null: kept). Writes PERSON_EDITED and the rollup lines.
     */
    private static Person importUpdate(Connection c, String sheet, String by, long personId, String grade,
            Integer givenTerms, String givenContact) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Person current = person(c, sheet, personId);
        Integer base = baseTerms(c, sheet, personId);
        // Given terms differing from those the row shows are recorded from the beginning of time.
        boolean termsChanged = givenTerms != null && !Objects.equals(givenTerms, current.terms())
                && !Objects.equals(givenTerms, base);
        Integer terms = givenTerms != null && !Objects.equals(givenTerms, current.terms()) ? givenTerms : base;
        String contact = givenContact == null ? current.contact() : givenContact;
        requireUniqueContact(c, sheet, contact, personId);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET terms_days = ?, contact = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setObject(1, terms, Types.INTEGER);
            ps.setString(2, contact);
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            executeUnique(ps);
        }
        if (!grade.equals(current.grade())) {
            recordGrade(c, sheet, personId, grade, SheetController.today(c, sheet));
        }
        Person p = person(c, sheet, personId);
        List<String> extra = new ArrayList<>();
        if (termsChanged) {
            extra.add("terms=" + (p.terms() == null ? "" : p.terms()));
        }
        if (!Objects.equals(contact, current.contact())) {
            extra.add("contact=" + (contact == null ? "" : contact));
        }
        audit("PERSON_EDITED", sheet, by, p, extra.toArray(String[]::new));
        before.audit(c, by);
        return p;
    }

    /**
     * POST /api/sheets/{id}/people/{personId} — saves a person's name and grade. The body carries the
     * version the editor loaded; when the person has been saved since, the save is refused (409) with
     * the person's current values, and nothing is stored.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        PersonInput in = valid(ctx.bodyAsClass(PersonInput.class));
        if (in.version() == null) {
            throw new BadRequestResponse("The version the editor loaded is required");
        }
        Object reply = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            GradeController.requireGrade(c, sheet, in.grade());
            Person current = person(c, sheet, personId);
            if (current.version() != in.version()) {
                return new StaleEdit("stale", current);
            }
            requireUniqueName(c, sheet, in.name(), personId);
            requireAliasesNotInTree(c, sheet, personId);
            String contact = in.contact().isEmpty() ? null : in.contact();
            requireUniqueContact(c, sheet, contact, personId);
            LocalDate today = SheetController.today(c, sheet);
            LocalDate gradeFrom = in.gradeFrom().isEmpty() ? null : LocalDate.parse(in.gradeFrom());
            Integer terms = in.terms().isEmpty() ? null : Integer.valueOf(in.terms());
            LocalDate termsFrom = in.termsFrom().isEmpty() ? null : LocalDate.parse(in.termsFrom());
            // Terms with a from-date are recorded from it; with none, from the beginning of time, unless
            // the save leaves them as the row showed them.
            Integer base = baseTerms(c, sheet, personId);
            boolean termsChanged = false;
            if (termsFrom != null) {
                termsChanged = recordTerms(c, sheet, personId, terms, termsFrom);
            } else if (!Objects.equals(terms, current.terms())) {
                // Terms differing from those the row showed are a change, audited with those in force.
                termsChanged = true;
                base = terms;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, terms_days = ?, contact = ?, tags = ?, version = version + 1"
                            + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, in.name());
                ps.setObject(2, base, Types.INTEGER);
                ps.setString(3, contact);
                ps.setString(4, in.tags());
                ps.setLong(5, personId);
                ps.setString(6, sheet);
                ps.setInt(7, in.version());
                if (executeUnique(ps) == 0) {
                    return new StaleEdit("stale", person(c, sheet, personId));
                }
            }
            ClaimController.useTags(c, sheet, in.tags());
            // A save leaving the grade as the row showed it, with no from-date, records no grade.
            if (gradeFrom != null || !in.grade().equals(current.grade())) {
                recordGrade(c, sheet, personId, in.grade(), gradeFrom == null ? today : gradeFrom);
            }
            Person p = person(c, sheet, personId);
            // The terms and the contact are audited only when the save changed them from what was stored.
            // The terms audited are those in force on the sheet's today.
            List<String> extra = new ArrayList<>();
            if (termsChanged) {
                extra.add("terms=" + (p.terms() == null ? "" : p.terms()));
            }
            if (!Objects.equals(contact, current.contact())) {
                extra.add("contact=" + (contact == null ? "" : contact));
            }
            audit("PERSON_EDITED", sheet, by, p, extra.toArray(String[]::new));
            before.audit(c, by);
            return p;
        });
        if (reply instanceof StaleEdit) {
            ctx.status(409);
        }
        ctx.json(reply);
    }

    /** The body of a row's grade save: the grade chosen on the row. */
    public record GradeInput(String grade) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/grade — records the grade chosen on the person's row
     * from the sheet's today, exactly as the person form's save would (with its PERSON_EDITED and
     * rollup lines). Refused (400) when the grade is not A, B or C; 404 when there is no such person.
     */
    public static void grade(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        GradeInput body = ctx.bodyAsClass(GradeInput.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        Person result = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            GradeController.requireGrade(c, sheet, grade);
            Person current = lockedPerson(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            // As the person form's save: the grade the row shows records no grade.
            if (!grade.equals(current.grade())) {
                recordGrade(c, sheet, personId, grade, SheetController.today(c, sheet));
            }
            Person p = person(c, sheet, personId);
            audit("PERSON_EDITED", sheet, by, p);
            before.audit(c, by);
            return p;
        });
        ctx.json(result);
    }

    /** The body of a bulk grade: the selected people, the grade and its from-date (blank: the sheet's today). */
    public record BulkGradeInput(List<Long> ids, String grade, String from) {
    }

    /** What a bulk grade did: how many people it changed, and those people as stored now. */
    public record BulkGradeResult(int graded, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people-bulk/grade — gives every selected person the grade from the
     * from-date (blank: the sheet's today), each in list order exactly as the person form's save
     * would, with its own PERSON_EDITED and rollup lines. Refused (400) when no one is selected, the
     * grade is not A, B or C or the from-date is not yyyy-mm-dd; 404 when a selected person is not on
     * the sheet. A refusal stores nothing.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        BulkGradeInput body = ctx.bodyAsClass(BulkGradeInput.class);
        Set<Long> wanted = new java.util.LinkedHashSet<>(body == null || body.ids() == null ? List.of() : body.ids());
        wanted.remove(null);
        if (wanted.isEmpty()) {
            throw new BadRequestResponse("Select the people to grade");
        }
        String grade = body.grade() == null ? "" : body.grade().trim();
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        LocalDate givenFrom = holdDate(body.from(), "from-date");
        if (RoleController.viewer(ctx)) {
            // a viewer's bulk change goes through with nothing done
            ctx.json(new BulkGradeResult(0, List.of()));
            return;
        }
        BulkGradeResult result = Database.transaction(c -> {
            GradeController.requireGrade(c, sheet, grade);
            List<Long> ordered = new ArrayList<>();
            for (Person p : people(c, sheet)) {
                if (wanted.contains(p.id())) {
                    ordered.add(p.id());
                }
            }
            if (ordered.size() != wanted.size()) {
                throw new NotFoundResponse("No such person");
            }
            LocalDate from = givenFrom != null ? givenFrom : SheetController.today(c, sheet);
            List<Person> changed = new ArrayList<>();
            for (long personId : ordered) {
                Rollup.Snapshot before = Rollup.before(c, sheet);
                Person current = lockedPerson(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                // As the person form's save: the grade the row shows, with no from-date, records no grade.
                if (givenFrom != null || !grade.equals(current.grade())) {
                    recordGrade(c, sheet, personId, grade, from);
                }
                Person p = person(c, sheet, personId);
                audit("PERSON_EDITED", sheet, by, p);
                before.audit(c, by);
                changed.add(p);
            }
            return new BulkGradeResult(changed.size(), changed);
        });
        ctx.json(result);
    }

    /** The body of a grade merge: the grade merged and the grade it is merged into. */
    public record GradeMergeInput(String from, String into) {
    }

    /** What a grade merge did: how many people it regraded, and those people as stored now. */
    public record GradeMergeResult(int merged, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/grades/merge — a steward merges a grade into another: every person whose
     * grade in force on the sheet's today is the merged grade is given the other from the sheet's
     * today, each in list order exactly as the person form's save would (PERSON_EDITED and the rollup
     * lines), after GRADE_MERGED; then, retroactively, every grade record of those people on the
     * merged grade becomes the other grade, whatever its from-date; then the rollup lines of the figures the whole merge moved. Refused (400) when a grade is not A, B or C or both are the same,
     * (403) for anyone but a steward. A refusal stores nothing.
     */
    public static void mergeGrades(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        GradeMergeInput body = ctx.bodyAsClass(GradeMergeInput.class);
        String from = body == null || body.from() == null ? "" : body.from().trim();
        String into = body == null || body.into() == null ? "" : body.into().trim();
        if (!GradeController.isCode(from) || !GradeController.isCode(into)) {
            throw new BadRequestResponse("Choose two of the sheet's grades");
        }
        if (from.equals(into)) {
            throw new BadRequestResponse("A grade cannot be merged into itself");
        }
        GradeMergeResult result = Database.transaction(c -> {
            if (SheetController.archived(c, sheet)) {
                throw new ConflictResponse("An archived sheet cannot be changed");
            }
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only a steward can merge grades");
            }
            GradeController.requireGrade(c, sheet, from);
            GradeController.requireGrade(c, sheet, into);
            // The figures the merge as a whole moved are audited after each person's own lines.
            Rollup.Snapshot merge = Rollup.before(c, sheet);
            List<Long> ordered = new ArrayList<>();
            for (Person p : people(c, sheet)) {
                if (from.equals(p.grade())) {
                    ordered.add(p.id());
                }
            }
            if (!ordered.isEmpty()) {
                GradeController.requireNotRetired(c, sheet, into);
            }
            Audit.change("GRADE_MERGED", sheet, by, "from=" + from, "into=" + into);
            LocalDate today = SheetController.today(c, sheet);
            List<Person> changed = new ArrayList<>();
            for (long personId : ordered) {
                Rollup.Snapshot before = Rollup.before(c, sheet);
                lockedPerson(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                recordGrade(c, sheet, personId, into, today);
                Person p = person(c, sheet, personId);
                audit("PERSON_EDITED", sheet, by, p);
                before.audit(c, by);
                changed.add(p);
            }
            // The merge is retroactive: every grade record of a moved person on the merged grade,
            // whatever its from-date, becomes the other grade.
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person_grade SET grade = ? WHERE sheet_id = ? AND person_id = ? AND grade = ?")) {
                for (long personId : ordered) {
                    ps.setString(1, into);
                    ps.setString(2, sheet);
                    ps.setLong(3, personId);
                    ps.setString(4, from);
                    ps.addBatch();
                }
                if (!ordered.isEmpty()) {
                    ps.executeBatch();
                }
            }
            for (int i = 0; i < changed.size(); i++) {
                changed.set(i, person(c, sheet, changed.get(i).id()));
            }
            merge.audit(c, by);
            return new GradeMergeResult(changed.size(), changed);
        });
        ctx.json(result);
    }

    /** The body of a bulk retire: the selected people and the date they are retired from (blank: the sheet's today). */
    public record BulkRetireInput(List<Long> ids, String date) {
    }

    /** What a bulk retire did: how many people it retired, and those people as stored now. */
    public record BulkRetireResult(int retired, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people-bulk/retire — retires every selected person from the date
     * (blank: the sheet's today), each in list order exactly as the row's retire would, with its own
     * PERSON_RETIRED and rollup lines. Refused (400) when no one is selected or the date is not
     * yyyy-mm-dd; 404 when a selected person is not on the sheet. A refusal stores nothing.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        BulkRetireInput body = ctx.bodyAsClass(BulkRetireInput.class);
        Set<Long> wanted = new java.util.LinkedHashSet<>(body == null || body.ids() == null ? List.of() : body.ids());
        wanted.remove(null);
        if (wanted.isEmpty()) {
            throw new BadRequestResponse("Select the people to retire");
        }
        String date = body.date() == null ? "" : body.date().trim();
        LocalDate givenFrom;
        try {
            givenFrom = date.isEmpty() ? null : LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The date must be yyyy-mm-dd");
        }
        if (RoleController.viewer(ctx)) {
            // a viewer's bulk change goes through with nothing done
            ctx.json(new BulkRetireResult(0, List.of()));
            return;
        }
        BulkRetireResult result = Database.transaction(c -> {
            List<Long> ordered = new ArrayList<>();
            for (Person p : people(c, sheet)) {
                if (wanted.contains(p.id())) {
                    ordered.add(p.id());
                }
            }
            if (ordered.size() != wanted.size()) {
                throw new NotFoundResponse("No such person");
            }
            LocalDate from = givenFrom != null ? givenFrom : SheetController.today(c, sheet);
            List<Person> changed = new ArrayList<>();
            for (long personId : ordered) {
                Rollup.Snapshot before = Rollup.before(c, sheet);
                Person current = person(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setDate(1, Date.valueOf(from));
                    ps.setLong(2, personId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Audit.change("PERSON_RETIRED", sheet, by, "name=" + current.name(), "from=" + from);
                before.audit(c, by);
                changed.add(person(c, sheet, personId));
            }
            return new BulkRetireResult(changed.size(), changed);
        });
        ctx.json(result);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire — retires the person from a date (blank: the
     * sheet's today). A person with a retirement date counts as retired at once, whatever the date.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        RetireInput body = ctx.bodyAsClass(RetireInput.class);
        String date = body == null || body.date() == null ? "" : body.date().trim();
        Person retired = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            LocalDate from;
            try {
                from = date.isEmpty() ? SheetController.today(c, sheet) : LocalDate.parse(date);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The date must be yyyy-mm-dd");
            }
            Person current = person(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.change("PERSON_RETIRED", sheet, by, "name=" + current.name(), "from=" + from);
            before.audit(c, by);
            return person(c, sheet, personId);
        });
        ctx.json(retired);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unretire — unretires a retired person on the sheet's
     * today: their retirement is kept as a past retirement, from its from-date to that day. Refused
     * (409) for anyone not retired.
     */
    public static void unretire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        Person unretired = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Person current = person(c, sheet, personId);
            if (current.retiredFrom() == null) {
                throw new ConflictResponse("The person is not retired");
            }
            LocalDate on = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_retirement (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setDate(3, Date.valueOf(LocalDate.parse(current.retiredFrom())));
                ps.setDate(4, Date.valueOf(on));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = NULL WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.change("PERSON_UNRETIRED", sheet, by, "name=" + current.name(), "on=" + on);
            before.audit(c, by);
            return person(c, sheet, personId);
        });
        ctx.json(unretired);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold — adds a hold to the person, from its from-date
     * (blank: the sheet's today) to its to-date (blank: open-ended). Refused (400) when a date is not
     * yyyy-mm-dd or the to-date is before the from-date.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        HoldInput body = ctx.bodyAsClass(HoldInput.class);
        LocalDate givenFrom = holdDate(body == null ? null : body.from(), "from-date");
        LocalDate to = holdDate(body == null ? null : body.to(), "to-date");
        Person saved = Database.transaction(c -> addHold(c, sheet, by, personId, givenFrom, to));
        ctx.json(saved);
    }

    /**
     * Adds a hold to the person, from {@code givenFrom} (null: the sheet's today) to {@code to}
     * (null: open-ended), with its PERSON_HELD and rollup lines; answers the person as stored now.
     */
    private static Person addHold(Connection c, String sheet, String by, long personId, LocalDate givenFrom, LocalDate to)
            throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Person current = person(c, sheet, personId);
        LocalDate from = givenFrom != null ? givenFrom : SheetController.today(c, sheet);
        if (to != null && to.isBefore(from)) {
            throw new BadRequestResponse("The to-date must not be before the from-date");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(from));
            ps.setDate(4, to == null ? null : Date.valueOf(to));
            ps.executeUpdate();
        }
        Audit.change("PERSON_HELD", sheet, by, "name=" + current.name(), "from=" + from);
        before.audit(c, by);
        return person(c, sheet, personId);
    }

    /** The body of a bulk hold: the selected people, the from-date (blank: the sheet's today) and the to-date (blank: open-ended). */
    public record BulkHoldInput(List<Long> ids, String from, String to) {
    }

    /** What a bulk hold did: how many people it held, and those people as stored now. */
    public record BulkHoldResult(int held, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people-bulk/hold — adds the hold to every selected person, each in list
     * order exactly as the row's hold would, with its own PERSON_HELD and rollup lines. Refused (400)
     * when no one is selected, a date is not yyyy-mm-dd or the to-date is before the from-date; 404
     * when a selected person is not on the sheet. A refusal stores nothing.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        BulkHoldInput body = ctx.bodyAsClass(BulkHoldInput.class);
        Set<Long> wanted = new java.util.LinkedHashSet<>(body == null || body.ids() == null ? List.of() : body.ids());
        wanted.remove(null);
        if (wanted.isEmpty()) {
            throw new BadRequestResponse("Select the people to hold");
        }
        LocalDate givenFrom = holdDate(body.from(), "from-date");
        LocalDate to = holdDate(body.to(), "to-date");
        if (RoleController.viewer(ctx)) {
            // a viewer's bulk change goes through with nothing done
            ctx.json(new BulkHoldResult(0, List.of()));
            return;
        }
        BulkHoldResult result = Database.transaction(c -> {
            List<Long> ordered = new ArrayList<>();
            for (Person p : people(c, sheet)) {
                if (wanted.contains(p.id())) {
                    ordered.add(p.id());
                }
            }
            if (ordered.size() != wanted.size()) {
                throw new NotFoundResponse("No such person");
            }
            List<Person> changed = new ArrayList<>();
            for (long personId : ordered) {
                changed.add(addHold(c, sheet, by, personId, givenFrom, to));
            }
            return new BulkHoldResult(changed.size(), changed);
        });
        ctx.json(result);
    }

    /** The body of a move: {@code up} or {@code down} the list. */
    public record MoveInput(String direction) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/move — swaps the person's place in the list with the
     * person above ({@code up}) or below ({@code down}); answers the sheet's people in list order.
     * Refused (409) for the top row moving up or the bottom row moving down.
     */
    public static void move(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        MoveInput body = ctx.bodyAsClass(MoveInput.class);
        String direction = body == null || body.direction() == null ? "" : body.direction().trim();
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("The direction must be up or down");
        }
        List<Person> moved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Person current = lockedPerson(c, sheet, personId);
            List<long[]> order = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, list_pos FROM person WHERE sheet_id = ? AND merged_into IS NULL"
                            + " AND transferred_to IS NULL ORDER BY list_pos, id FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        order.add(new long[] {rs.getLong(1), rs.getLong(2)});
                    }
                }
            }
            int at = 0;
            while (order.get(at)[0] != personId) {
                at++;
            }
            int to = direction.equals("up") ? at - 1 : at + 1;
            if (to < 0) {
                throw new ConflictResponse("The top row cannot move up");
            }
            if (to >= order.size()) {
                throw new ConflictResponse("The bottom row cannot move down");
            }
            // Positions are renumbered in list order, so two people never share one, then the two swap.
            try (PreparedStatement ps = c.prepareStatement("UPDATE person SET list_pos = ? WHERE id = ?")) {
                for (int i = 0; i < order.size(); i++) {
                    int place = i == at ? to : i == to ? at : i;
                    ps.setLong(1, place + 1);
                    ps.setLong(2, order.get(i)[0]);
                    ps.executeUpdate();
                }
            }
            Audit.change("PERSON_MOVED", sheet, by, "name=" + current.name(), "position=" + (to + 1));
            before.audit(c, by);
            return people(c, sheet);
        });
        ctx.json(moved);
    }

    /** A hold's date as sent: null when blank; 400 when not yyyy-mm-dd. */
    private static LocalDate holdDate(String value, String what) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + what + " must be yyyy-mm-dd");
        }
    }

    /** The past retirements of every person on the sheet who has any, by person id, in the order made. */
    static Map<Long, List<Retirement>> retirements(Connection c, String sheet) throws SQLException {
        Map<Long, List<Retirement>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_retirement WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Retirement(date(rs.getDate(2)), date(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /** The snapshot lines of every person on the sheet who has any, by person id, oldest first. */
    static Map<Long, List<SnapshotLine>> snapshots(Connection c, String sheet) throws SQLException {
        Map<Long, List<SnapshotLine>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, snap_day, due_total FROM person_snapshot WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new SnapshotLine(date(rs.getDate(2)), rs.getString(3)));
                }
            }
        }
        return out;
    }

    /** The holds of every person on the sheet who has any, by person id, in the order made. */
    static Map<Long, List<Hold>> holds(Connection c, String sheet) throws SQLException {
        Map<Long, List<Hold>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_hold WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Hold(rs.getDate(2).toLocalDate().toString(), date(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons — names another person on the sheet as one of
     * the person's patrons. Refused (409) when it is the person themself or already their patron; 404
     * when either person is not on the sheet.
     */
    public static void addPatron(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        PatronInput body = ctx.bodyAsClass(PatronInput.class);
        if (body == null || body.patron() == null) {
            throw new BadRequestResponse("Say who the patron is");
        }
        long patronId = body.patron();
        Person saved = Database.transaction(c -> {
            Person current = person(c, sheet, personId);
            if (patronId == personId) {
                throw new ConflictResponse("A person cannot be their own patron");
            }
            Person patron = lockedPerson(c, sheet, patronId);
            if (current.patrons().contains(patronId)) {
                throw new ConflictResponse(patron.name() + " is already a patron");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, patronId);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse(patron.name() + " is already a patron");
                    }
                    throw e;
                }
            }
            Audit.change("PATRON_ADDED", sheet, by, "name=" + current.name(), "patron=" + patron.name());
            return person(c, sheet, personId);
        });
        ctx.json(saved);
    }

    /** The body of an add-alias: the alias, trimmed before it is stored. */
    public record AliasInput(String alias) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/aliases — gives the person an alias. An alias shares the
     * names' uniqueness: refused (400) when blank, (409) when it equals, as names are compared, any
     * name or alias on the sheet; 404 when the person is not on the sheet.
     */
    public static void addAlias(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        AliasInput body = ctx.bodyAsClass(AliasInput.class);
        String alias = body == null || body.alias() == null ? "" : body.alias().trim();
        if (alias.isEmpty()) {
            throw new BadRequestResponse("An alias is required");
        }
        if (alias.length() > 500) {
            throw new BadRequestResponse("The alias is too long");
        }
        Person saved = Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when the sheet does not exist; locks it while the alias is checked
            Person current = person(c, sheet, personId);
            requireUniqueName(c, sheet, alias, null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setString(3, alias);
                executeUnique(ps);
            }
            Audit.change("PERSON_ALIAS_ADDED", sheet, by, "name=" + current.name(), "alias=" + alias);
            return person(c, sheet, personId);
        });
        ctx.json(saved);
    }

    /** The body of a merge: the id of the person the merged person is merged into. */
    public record MergeInput(Long into) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge — a steward merges the person into another on the
     * sheet. The merged person's claims move to the other (numbers and dates kept, listed after the
     * other's claims in the order they were added, each keeping any figure a statement bound); their
     * name and aliases become aliases of the other; their patrons are added to the other's (never the
     * other themself, no repeats); anyone naming them as patron names the other instead (no repeats);
     * their pool memberships move to the other (shares added where the other is already a member).
     * Their statements count with the other's (the other's last statement stays their last; having
     * none, the merged person's last becomes it). The figures fixed for them in closed and soft-closed
     * periods add to the other's. Their holds, watchers and contact are dropped, and
     * they leave the sheet. Refused
     * (409) for anyone but a steward, the same person, or when either of them is retired (or a pool
     * share would pass 100.00); 404 when either is not on the sheet. A refusal writes nothing.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        MergeInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(MergeInput.class);
        if (body == null || body.into() == null) {
            throw new BadRequestResponse("Choose the person to merge into");
        }
        long intoId = body.into();
        Person into = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ConflictResponse("Only a steward can merge people");
            }
            if (intoId == personId) {
                throw new ConflictResponse("A person cannot be merged into themself");
            }
            Person from = person(c, sheet, personId);
            Person other = person(c, sheet, intoId);
            if (from.retiredFrom() != null || other.retiredFrom() != null) {
                throw new ConflictResponse("A retired person cannot be merged");
            }
            // Pool memberships: shares added where the other is already a member (checked before any write).
            List<long[]> moves = new ArrayList<>();
            List<Object[]> adds = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT m.id, m.share, o.id, o.share FROM pool_member m"
                            + " LEFT JOIN pool_member o ON o.pool_id = m.pool_id AND o.person_id = ?"
                            + " WHERE m.person_id = ? ORDER BY m.id")) {
                ps.setLong(1, intoId);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long memberId = rs.getLong(1);
                        Object otherMember = rs.getObject(3);
                        if (otherMember == null) {
                            moves.add(new long[] {memberId});
                        } else {
                            BigDecimal sum = rs.getBigDecimal(2).add(rs.getBigDecimal(4)).setScale(2);
                            if (sum.compareTo(new BigDecimal("100.00")) > 0) {
                                throw new ConflictResponse("A pool share would be more than 100.00");
                            }
                            adds.add(new Object[] {memberId, rs.getLong(3), sum});
                        }
                    }
                }
            }
            for (long[] m : moves) {
                update(c, "UPDATE pool_member SET person_id = ? WHERE id = ?", intoId, m[0]);
            }
            for (Object[] a : adds) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE pool_member SET share = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, (BigDecimal) a[2]);
                    ps.setLong(2, (Long) a[1]);
                    ps.executeUpdate();
                }
                update(c, "DELETE FROM pool_member WHERE id = ?", a[0]);
            }
            CrewController.merge(c, personId, intoId);

            // Claims: listed after the other's, in the order they were added, keeping any figure a statement bound.
            List<Long> claimIds = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY listed")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        claimIds.add(rs.getLong(1));
                    }
                }
            }
            for (long claimId : claimIds) {
                update(c, "UPDATE claim SET person_id = ?,"
                        + " listed = (SELECT COALESCE(MAX(listed), 0) + 1 FROM claim WHERE sheet_id = ?)"
                        + " WHERE id = ?", intoId, sheet, claimId);
            }

            // The merge is recorded (with the claims and aliases that came from the merged person) so it can be undone.
            long mergeId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_merge (sheet_id, from_id, into_id, made_by, made_on) VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, intoId);
                ps.setString(4, by);
                ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    mergeId = keys.getLong(1);
                }
            }
            for (long claimId : claimIds) {
                update(c, "INSERT INTO person_merge_claim (merge_id, claim_id) VALUES (?, ?)", mergeId, claimId);
            }
            update(c, "INSERT INTO person_merge_alias (merge_id, alias_id) SELECT ?, id FROM person_alias"
                    + " WHERE person_id = ?", mergeId, personId);

            // Name and aliases become the other's aliases.
            update(c, "UPDATE person_alias SET person_id = ? WHERE person_id = ?", intoId, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, intoId);
                ps.setString(3, from.name());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    update(c, "UPDATE person_merge SET name_alias_id = ? WHERE id = ?", keys.getLong(1), mergeId);
                }
            }

            // Patrons: the merged person's are added to the other's; whoever named the merged person names the other.
            for (long patron : from.patrons()) {
                if (patron != intoId && !other.patrons().contains(patron)) {
                    update(c, "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)", sheet,
                            intoId, patron);
                }
            }
            update(c, "DELETE FROM person_patron WHERE person_id = ?", personId);
            update(c, "DELETE FROM person_patron WHERE patron_id = ? AND (person_id = ? OR person_id IN"
                    + " (SELECT person_id FROM person_patron WHERE patron_id = ?))", personId, intoId, intoId);
            update(c, "UPDATE person_patron SET patron_id = ? WHERE patron_id = ?", intoId, personId);

            // The figures fixed for them in closed and soft-closed periods add to the other's.
            update(c, "UPDATE period_person_due o SET"
                    + " due = o.due + (SELECT m.due FROM period_person_due m WHERE m.period_id = o.period_id AND m.person_id = ?),"
                    + " carried = CASE WHEN o.carried IS NULL AND (SELECT m.carried FROM period_person_due m"
                    + " WHERE m.period_id = o.period_id AND m.person_id = ?) IS NULL THEN NULL"
                    + " ELSE COALESCE(o.carried, 0) + COALESCE((SELECT m.carried FROM period_person_due m"
                    + " WHERE m.period_id = o.period_id AND m.person_id = ?), 0) END"
                    + " WHERE o.person_id = ? AND EXISTS (SELECT 1 FROM period_person_due m"
                    + " WHERE m.period_id = o.period_id AND m.person_id = ?)",
                    personId, personId, personId, intoId, personId);
            update(c, "UPDATE period_person_due m SET person_id = ? WHERE m.person_id = ? AND NOT EXISTS"
                    + " (SELECT 1 FROM period_person_due o WHERE o.period_id = m.period_id AND o.person_id = ?)",
                    intoId, personId, intoId);
            update(c, "DELETE FROM period_person_due WHERE person_id = ?", personId);

            // Statements join the other's (whose last stays last); holds, watchers and contact are dropped.
            StatementController.carry(c, sheet, personId, sheet, intoId);
            update(c, "DELETE FROM statement WHERE person_id = ?", personId);
            update(c, "DELETE FROM person_hold WHERE person_id = ?", personId);
            update(c, "DELETE FROM person_watch WHERE person_id = ?", personId);
            update(c, "UPDATE person SET contact = NULL, merged_into = ?, version = version + 1 WHERE id = ?",
                    intoId, personId);
            update(c, "UPDATE person SET version = version + 1 WHERE id = ?", intoId);

            Audit.change("PERSON_MERGED", sheet, by, "from=" + from.name(), "into=" + other.name());
            before.audit(c, by);
            return person(c, sheet, intoId);
        });
        ctx.json(into);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge/undo — undoes the last merge into the person: the
     * merged person is back on the sheet at the end of the list, with the claims that came from them
     * (as they are now) and their own aliases (which leave the other's; the alias their name became is
     * removed). Patron, pool, crew, period and statement changes the merge made stay. Writes
     * PERSON_MERGE_UNDONE then the rollup lines. Refused (409) when the person has no merge to undo
     * (none, or the last one is already undone) or the sheet's today is not the day it was made; (403)
     * for anyone but the steward who made it; 404 when the person is not on the sheet. A refusal writes
     * nothing.
     */
    public static void undoMerge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        Person restored = Audit.held(() -> Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Person into = person(c, sheet, personId);
            long mergeId;
            long fromId;
            String madeBy;
            LocalDate madeOn;
            boolean undone;
            Long nameAliasId;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, from_id, made_by, made_on, undone, name_alias_id FROM person_merge"
                            + " WHERE sheet_id = ? AND into_id = ? ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new ConflictResponse("There is no merge into this person to undo");
                    }
                    mergeId = rs.getLong(1);
                    fromId = rs.getLong(2);
                    madeBy = rs.getString(3);
                    madeOn = rs.getDate(4).toLocalDate();
                    undone = rs.getBoolean(5);
                    nameAliasId = (Long) rs.getObject(6, Long.class);
                }
            }
            if (undone) {
                throw new ConflictResponse("The last merge into this person is already undone");
            }
            if (!madeBy.equals(by) || !RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only the steward who made the merge may undo it");
            }
            if (!madeOn.equals(SheetController.today(c, sheet))) {
                throw new ConflictResponse("A merge can be undone only on the day it was made");
            }
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ? AND merged_into = ? AND transferred_to IS NULL")) {
                ps.setLong(1, fromId);
                ps.setString(2, sheet);
                ps.setLong(3, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new ConflictResponse("The merged person can no longer be restored");
                    }
                    name = rs.getString(1);
                }
            }
            if (nameAliasId != null) {
                update(c, "DELETE FROM person_alias WHERE id = ?", nameAliasId);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?)) AND id <> ?"
                            + " AND merged_into IS NULL AND transferred_to IS NULL"
                            + " UNION ALL SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(TRIM(?))")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setLong(3, fromId);
                ps.setString(4, sheet);
                ps.setString(5, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("The merged person's name is in use on the sheet");
                    }
                }
            }
            update(c, "UPDATE claim SET person_id = ? WHERE person_id = ? AND id IN"
                    + " (SELECT claim_id FROM person_merge_claim WHERE merge_id = ?)", fromId, personId, mergeId);
            update(c, "UPDATE person_alias SET person_id = ? WHERE person_id = ? AND id IN"
                    + " (SELECT alias_id FROM person_merge_alias WHERE merge_id = ?)", fromId, personId, mergeId);
            update(c, "UPDATE person SET merged_into = NULL, list_pos = NEXT VALUE FOR person_list_pos_seq,"
                    + " version = version + 1 WHERE id = ?", fromId);
            update(c, "UPDATE person SET version = version + 1 WHERE id = ?", personId);
            update(c, "UPDATE person_merge SET undone = TRUE WHERE id = ?", mergeId);

            Audit.change("PERSON_MERGE_UNDONE", sheet, by, "name=" + name, "from=" + into.name());
            before.audit(c, by);
            return person(c, sheet, fromId);
        }));
        ctx.json(restored);
    }

    /** Runs a statement with its parameters in order. */
    private static void update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    /**
     * Refuses (409) a claim dated after the person's retirement date; claims on or before it are
     * allowed. 404 when there is no such person.
     */
    static void requireNotRetiredOn(Connection c, String sheet, long personId, LocalDate claimDate)
            throws SQLException {
        String from = lockedPerson(c, sheet, personId).retiredFrom();
        if (from != null && claimDate.isAfter(LocalDate.parse(from))) {
            throw new ConflictResponse("The person is retired from " + from);
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT from_date, to_date FROM person_retirement"
                + " WHERE sheet_id = ? AND person_id = ? AND from_date < ? AND to_date > ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(claimDate));
            ps.setDate(4, Date.valueOf(claimDate));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("The person was retired from " + date(rs.getDate(1)) + " to "
                            + date(rs.getDate(2)));
                }
            }
        }
    }

    private static String date(java.sql.Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    /**
     * Adds a person with a valid, trimmed name and grade inside the caller's transaction, writing its
     * audit lines; 404 when the sheet does not exist, 409 when the name is in use.
     */
    static Person insert(Connection c, String sheet, String by, String name, String grade) throws SQLException {
        return insert(c, sheet, by, name, grade, null, null);
    }

    /** As {@link #insert(Connection, String, String, String, String)}, with the person's own terms (null: none). */
    static Person insert(Connection c, String sheet, String by, String name, String grade, Integer terms)
            throws SQLException {
        return insert(c, sheet, by, name, grade, terms, null);
    }

    /** As {@link #insert(Connection, String, String, String, String, Integer)}, with the person's contact
     *  (trimmed and lower-cased; null: none); 409 when another person on the sheet has it. */
    static Person insert(Connection c, String sheet, String by, String name, String grade, Integer terms,
            String contact) throws SQLException {
        return insert(c, sheet, by, name, grade, terms, contact, null);
    }

    /** As {@link #insert(Connection, String, String, String, String, Integer, String)}, with the person's
     *  tags (as {@link ClaimController#tags(String)} gives them; null: none). */
    static Person insert(Connection c, String sheet, String by, String name, String grade, Integer terms,
            String contact, String tags) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet); // 404 when the sheet does not exist
        requireUniqueName(c, sheet, name, null);
        requireUniqueContact(c, sheet, contact, null);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, terms_days, contact, tags) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setObject(3, terms, Types.INTEGER);
            ps.setString(4, contact);
            ps.setString(5, tags);
            executeUnique(ps);
            ClaimController.useTags(c, sheet, tags);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                // The first grade a person is given applies from the beginning of time.
                recordGrade(c, sheet, id, grade, null);
                Person p = new Person(id, name, 1, null, terms, contact).withTags(tags)
                        .withGrades(List.of(new GradeFrom(grade, null)), SheetController.today(c, sheet));
                List<String> extra = new ArrayList<>();
                if (terms != null) {
                    extra.add("terms=" + terms);
                }
                if (contact != null) {
                    extra.add("contact=" + contact);
                }
                audit("PERSON_ADDED", sheet, by, p, extra.toArray(String[]::new));
                before.audit(c, by);
                return p;
            }
        }
    }

    /** The person on the sheet with this name or alias (ignoring case and surrounding spaces), or null. */
    static Person byName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?)) AND merged_into IS NULL AND transferred_to IS NULL"
                        + " UNION ALL SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(TRIM(?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setString(3, sheet);
            ps.setString(4, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? person(c, sheet, rs.getLong(1)) : null;
            }
        }
    }

    /** The person as stored now, locked for this transaction; 404 when there is no such person. */
    static Person person(Connection c, String sheet, long personId) throws SQLException {
        return lockedPerson(c, sheet, personId)
                .withStatements(statements(c, sheet).getOrDefault(personId, Statements.NONE))
                .withPatrons(patrons(c, sheet).getOrDefault(personId, List.of()))
                .withHolds(holds(c, sheet).getOrDefault(personId, List.of()))
                .withRetirements(retirements(c, sheet).getOrDefault(personId, List.of()))
                .withSnapshots(snapshots(c, sheet).getOrDefault(personId, List.of()))
                .withAliases(aliases(c, sheet).getOrDefault(personId, List.of()))
                .withClashing(clashing(c, sheet).contains(personId));
    }

    /**
     * Records the person's grade from {@code from} (null: from the beginning of time), replacing the
     * grade already recorded for that from-date and keeping the others.
     */
    private static void recordGrade(Connection c, String sheet, long personId, String grade, LocalDate from)
            throws SQLException {
        GradeController.requireNotRetired(c, sheet, grade);
        Date d = from == null ? null : Date.valueOf(from);
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_grade WHERE sheet_id = ? AND person_id = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, d);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (sheet_id, person_id, grade, from_date) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, grade);
            ps.setDate(4, d);
            ps.executeUpdate();
        }
    }

    /** The grades recorded for every person on the sheet, by person id, earliest from-date first. */
    static Map<Long, List<GradeFrom>> grades(Connection c, String sheet) throws SQLException {
        Map<Long, List<GradeFrom>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, grade, from_date FROM person_grade WHERE sheet_id = ?"
                        + " ORDER BY person_id, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new GradeFrom(rs.getString(2), date(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /**
     * The grade in force on {@code date}: the one whose from-date is the latest on or before it (no
     * from-date: from the beginning of time); null when none is.
     */
    static String gradeOn(List<GradeFrom> grades, LocalDate date) {
        String best = null;
        String bestFrom = null;
        for (GradeFrom g : grades) {
            if (g.from() != null && LocalDate.parse(g.from()).isAfter(date)) {
                continue;
            }
            if (best == null || (g.from() != null && (bestFrom == null || g.from().compareTo(bestFrom) > 0))) {
                best = g.grade();
                bestFrom = g.from();
            }
        }
        return best;
    }

    /**
     * Records the person's own terms from {@code from} (null terms: none of their own from then),
     * replacing the terms already recorded for that from-date and keeping the others. True when this
     * changed what was stored.
     */
    private static boolean recordTerms(Connection c, String sheet, long personId, Integer terms, LocalDate from)
            throws SQLException {
        List<TermsFrom> had = datedTerms(c, sheet).getOrDefault(personId, List.of());
        boolean same = had.stream().anyMatch(t -> t.from().equals(from) && Objects.equals(t.terms(), terms));
        if (same) {
            return false;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_terms WHERE sheet_id = ? AND person_id = ? AND from_date = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_terms (sheet_id, person_id, from_date, terms_days) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(from));
            ps.setObject(4, terms, Types.INTEGER);
            ps.executeUpdate();
        }
        return true;
    }

    /** The person's own terms from the beginning of time, as stored (null: none). */
    private static Integer baseTerms(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms_days FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getObject(1, Integer.class) : null;
            }
        }
    }

    /** The dated terms recorded for every person on the sheet, by person id, earliest from-date first. */
    static Map<Long, List<TermsFrom>> datedTerms(Connection c, String sheet) throws SQLException {
        Map<Long, List<TermsFrom>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, terms_days FROM person_terms WHERE sheet_id = ? ORDER BY person_id, from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new TermsFrom(rs.getDate(2).toLocalDate(), rs.getObject(3, Integer.class)));
                }
            }
        }
        return out;
    }

    /**
     * A person's own terms in force on {@code date}: those of the latest from-date on or before it, else
     * {@code base} (from the beginning of time). Null: none of their own.
     */
    static Integer termsOn(Integer base, List<TermsFrom> dated, LocalDate date) {
        Integer in = base;
        for (TermsFrom t : dated) { // earliest first
            if (!t.from().isAfter(date)) {
                in = t.terms();
            }
        }
        return in;
    }

    private static Person lockedPerson(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, version, retired_from, terms_days, contact, transferred_from, tags FROM person WHERE id = ? AND sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                LocalDate today = SheetController.today(c, sheet);
                return new Person(rs.getLong(1), rs.getString(2), rs.getInt(3), date(rs.getDate(4)),
                        termsOn(rs.getObject(5, Integer.class), datedTerms(c, sheet).getOrDefault(personId, List.of()), today),
                        rs.getString(6))
                        .withOrigin(rs.getString(7))
                        .withTags(rs.getString(8))
                        .withGrades(grades(c, sheet).getOrDefault(personId, List.of()), today);
            }
        }
    }

    private static void audit(String event, String sheet, String by, Person p, String... extra) {
        String[] fields = new String[2 + extra.length];
        fields[0] = "name=" + p.name();
        fields[1] = "grade=" + p.grade();
        System.arraycopy(extra, 0, fields, 2, extra.length);
        Audit.change(event, sheet, by, fields);
    }

    private static PersonInput valid(PersonInput in) {
        String name = in == null || in.name() == null ? "" : in.name().trim();
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        String gradeFrom = in == null || in.gradeFrom() == null ? "" : in.gradeFrom().trim();
        String terms = in == null || in.terms() == null ? "" : in.terms().trim();
        String contact = in == null || in.contact() == null ? "" : in.contact().trim().toLowerCase(Locale.ROOT);
        if (contact.length() > 255) {
            throw new BadRequestResponse("The contact is too long");
        }
        if (name.isBlank()) {
            throw new BadRequestResponse("A name is required");
        }
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        if (!gradeFrom.isEmpty()) {
            try {
                LocalDate.parse(gradeFrom);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be yyyy-mm-dd");
            }
        }
        if (!terms.isEmpty() && !TERMS.matcher(terms).matches()) {
            throw new BadRequestResponse("The terms must be a whole number of days, 0 or more, or blank");
        }
        terms = terms.isEmpty() ? "" : Integer.toString(Integer.parseInt(terms));
        String tags = ClaimController.tags(in == null ? null : in.tags());
        String termsFrom = in == null || in.termsFrom() == null ? "" : in.termsFrom().trim();
        if (!termsFrom.isEmpty()) {
            try {
                LocalDate.parse(termsFrom);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The terms from-date must be yyyy-mm-dd");
            }
        }
        return new PersonInput(name, grade, gradeFrom, terms, contact, in == null ? null : in.version(), tags, termsFrom);
    }

    /** Refuses (409) a name already used on the sheet by someone other than {@code self}, ignoring case. */
    static void requireUniqueName(Connection c, String sheet, String name, Long self) throws SQLException {
        requireUniqueName(c, sheet, name, self, null);
    }

    /**
     * As {@link #requireUniqueName(Connection, String, String, Long)}, not counting the names and
     * aliases of the person {@code moving} (null: none) on the other sheets of the tree.
     */
    static void requireUniqueName(Connection c, String sheet, String name, Long self, Long moving)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?)) AND transferred_to IS NULL"
                        + (self == null ? "" : " AND id <> ?"))) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            if (self != null) {
                ps.setLong(3, self);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw nameInUse();
                }
            }
        }
        requireNotAlias(c, sheet, name);
        Set<String> keys = treeKeys(c, sheet, moving);
        if (!keys.isEmpty() && keys.contains(key(c, name))) {
            throw nameInUse();
        }
    }

    /**
     * The other sheets of the sheet's tree: its topmost ancestor and every descendant of that (the
     * sheet itself never).
     */
    static List<String> treeOthers(Connection c, String sheet) throws SQLException {
        List<String> ancestors = RateController.ancestors(c, sheet, Integer.MAX_VALUE);
        String root = ancestors.isEmpty() ? sheet : ancestors.get(ancestors.size() - 1);
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(sheet));
        if (seen.add(root)) {
            out.add(root);
        }
        for (String d : SheetController.descendants(c, root)) {
            if (seen.add(d)) {
                out.add(d);
            }
        }
        return out;
    }

    /** The names and aliases (as names are compared) used on the other sheets of the sheet's tree. */
    static Set<String> treeKeys(Connection c, String sheet) throws SQLException {
        return treeKeys(c, sheet, null);
    }

    /** As {@link #treeKeys(Connection, String)}, without those of the person {@code moving} (null: none). */
    static Set<String> treeKeys(Connection c, String sheet, Long moving) throws SQLException {
        Set<String> out = new HashSet<>();
        for (String other : treeOthers(c, sheet)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name_key FROM person WHERE sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL"
                            + " AND id <> ? UNION ALL SELECT alias_key FROM person_alias WHERE sheet_id = ? AND person_id <> ?")) {
                long except = moving == null ? -1L : moving;
                ps.setString(1, other);
                ps.setLong(2, except);
                ps.setString(3, other);
                ps.setLong(4, except);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(rs.getString(1));
                    }
                }
            }
        }
        return out;
    }

    /** The key a name is compared by, as the database computes it. */
    private static String key(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT LOWER(TRIM(?))")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    /** Refuses (409) a person any of whose aliases is used as a name or alias on another sheet of the tree. */
    static void requireAliasesNotInTree(Connection c, String sheet, long personId) throws SQLException {
        Set<String> keys = treeKeys(c, sheet);
        if (keys.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT alias_key FROM person_alias WHERE sheet_id = ? AND person_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (keys.contains(rs.getString(1))) {
                        throw nameInUse();
                    }
                }
            }
        }
    }

    /** The people on the sheet whose name or an alias is used on another sheet of its tree. */
    static Set<Long> clashing(Connection c, String sheet) throws SQLException {
        Set<String> keys = treeKeys(c, sheet);
        Set<Long> out = new HashSet<>();
        if (keys.isEmpty()) {
            return out;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name_key FROM person WHERE sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL"
                        + " UNION ALL SELECT person_id, alias_key FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (keys.contains(rs.getString(2))) {
                        out.add(rs.getLong(1));
                    }
                }
            }
        }
        return out;
    }

    /** Refuses (409) a name or alias equal, as names are compared, to an alias on the sheet. */
    private static void requireNotAlias(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(TRIM(?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw nameInUse();
                }
            }
        }
    }

    /** The aliases of every person on the sheet who has any, by person id, sorted as names are compared. */
    private static Map<Long, List<String>> aliases(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, alias FROM person_alias WHERE sheet_id = ? ORDER BY person_id, alias_key")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return out;
    }

    /** Refuses (409) a contact (null: none) already given to someone on the sheet other than {@code self}. */
    static void requireUniqueContact(Connection c, String sheet, String contact, Long self)
            throws SQLException {
        if (contact == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?" + (self == null ? "" : " AND id <> ?"))) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            if (self != null) {
                ps.setLong(3, self);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw contactInUse();
                }
            }
        }
    }

    private static ConflictResponse contactInUse() {
        return new ConflictResponse("That contact is already in use on this sheet");
    }

    /** Runs an insert or update, turning a clash on the unique name index (a concurrent save) into a 409. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                String m = String.valueOf(e.getMessage()).toUpperCase(Locale.ROOT);
                throw m.contains("PERSON_CONTACT_UNIQUE") ? contactInUse() : nameInUse();
            }
            throw e;
        }
    }

    private static ConflictResponse nameInUse() {
        return new ConflictResponse("That name is already in use on this sheet");
    }

    static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, version, retired_from, terms_days, contact, transferred_from, tags FROM person WHERE sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Person(rs.getLong(1), rs.getString(2), rs.getInt(3), date(rs.getDate(4)),
                            rs.getObject(5, Integer.class), rs.getString(6)).withOrigin(rs.getString(7))
                            .withTags(rs.getString(8)));
                }
            }
        }
        if (out.isEmpty()) {
            return out;
        }
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<GradeFrom>> grades = grades(c, sheet);
        out.replaceAll(p -> p.withGrades(grades.getOrDefault(p.id(), List.of()), today));
        Map<Long, List<TermsFrom>> dated = datedTerms(c, sheet);
        out.replaceAll(p -> p.withTerms(termsOn(p.terms(), dated.getOrDefault(p.id(), List.of()), today)));
        Map<Long, Statements> statements = statements(c, sheet);
        Map<Long, List<Long>> patrons = patrons(c, sheet);
        Map<Long, List<Hold>> holds = holds(c, sheet);
        Map<Long, List<String>> aliases = aliases(c, sheet);
        Map<Long, List<Retirement>> retirements = retirements(c, sheet);
        Map<Long, List<SnapshotLine>> snapshots = snapshots(c, sheet);
        out.replaceAll(p -> p.withStatements(statements.getOrDefault(p.id(), Statements.NONE))
                .withPatrons(patrons.getOrDefault(p.id(), List.of()))
                .withHolds(holds.getOrDefault(p.id(), List.of()))
                .withRetirements(retirements.getOrDefault(p.id(), List.of()))
                .withSnapshots(snapshots.getOrDefault(p.id(), List.of()))
                .withAliases(aliases.getOrDefault(p.id(), List.of())));
        Set<Long> clashing = clashing(c, sheet);
        out.replaceAll(p -> p.withClashing(clashing.contains(p.id())));
        return out;
    }

    /** The patrons of every person on the sheet who has any, by person id. */
    private static Map<Long, List<Long>> patrons(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY person_id, named_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return out;
    }

    /**
     * The statements of every person on the sheet who has any, by person id. Their last is the one
     * taken last (highest id); their lines run in the order taken.
     */
    private static Map<Long, Statements> statements(Connection c, String sheet) throws SQLException {
        Map<Long, Statements> out = new HashMap<>();
        Map<Long, List<String[]>> taken = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, due_total, taken_on FROM statement WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal total = rs.getBigDecimal(2);
                    String shown = total == null ? "n/a" : total.setScale(2).toPlainString();
                    String on = rs.getDate(3).toLocalDate().toString();
                    taken.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new String[] {on, shown});
                }
            }
        }
        taken.forEach((person, all) -> {
            String[] last = all.get(all.size() - 1);
            List<StatementLine> lines = all.stream()
                    .map(st -> new StatementLine(st[0], st[1]))
                    .toList();
            out.put(person, new Statements(all.size(), last[1], last[0], lines));
        });
        return out;
    }
}
