package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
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
import java.util.NavigableMap;
import java.util.Set;

/**
 * People on a sheet: each has a name (required) and a grade (one of the sheet's), listed by their position
 * (a new person goes to the end; see {@link #move}), each with their claims (newest first).
 */
public final class PersonController {


    private PersonController() {
    }

    /**
     * A person as the front end sees it, with their statement count and the last statement's due-total
     * (two decimals, or n/a) and date; both null before their first statement.
     */
    public record Person(long id, String name, String grade, long version, List<ClaimController.Claim> claims,
            long statementCount, String statedTotal, String statementDate, String retiredFrom, boolean held,
            List<Long> patrons, List<GradeFrom> grades, List<Hold> holds, List<String> watchers, Integer terms,
            String contact, List<String> aliases, boolean clashing, String origin, List<Retirement> retirements,
            String tags, List<String> snapshots, List<StatementController.Line> statementLines, String flagReason,
            String flagUntil, String approver) {

        /**
         * The person with their grade history; their grade is the one in force on {@code today}. Clashing:
         * their name or an alias is already a name or alias on another sheet of the sheet's tree.
         */
        Person(long id, String name, List<GradeFrom> grades, LocalDate today, long version,
                List<ClaimController.Claim> claims, StatementController.Summary s, String retiredFrom, List<Hold> holds,
                List<Long> patrons, List<String> watchers, Integer terms, String contact, List<String> aliases,
                boolean clashing, String origin, List<Retirement> retirements, String tags, List<String> snapshots,
                String flagReason, String flagUntil, String approver) {
            this(id, name, gradeOn(grades, today), version, claims, s.count(), s.statedTotal(), s.date(), retiredFrom,
                    !holds.isEmpty(), patrons, grades, holds, watchers, terms, contact, aliases, clashing, origin,
                    retirements, tags, snapshots, s.lines(), flagReason, flagUntil, approver);
        }
    }

    /** A hold of a person: from a date (YYYY-MM-DD) to an optional to-date (inclusive; null: open-ended). */
    public record Hold(String from, String to) {

        /** Whether a date (YYYY-MM-DD) falls within the hold. */
        boolean covers(String date) {
            return date.compareTo(from) >= 0 && (to == null || date.compareTo(to) <= 0);
        }
    }

    /** A past retirement of a person: from the date retired from to the sheet's today when unretired (YYYY-MM-DD). */
    public record Retirement(String from, String to) {
    }

    /** A grade a person has from a date on (YYYY-MM-DD; null: from the beginning of time). */
    public record GradeFrom(String grade, String from) {
    }

    /** The request body of a retirement: the date retired from (blank for the sheet's today). */
    public record RetireBody(String from) {
    }

    /**
     * The request body of an add or an edit; an edit carries the version of the person it loaded. The
     * terms are the person's own, whole days (blank for none). The contact is stored trimmed and
     * lower-cased; blank for none. The tags are comma separated; each is stored trimmed and lower-cased,
     * blanks and repeats dropped, sorted. An edit's terms from-date (blank: none) records the terms
     * from that date on, keeping those already recorded; without one, the terms are the person's from
     * the beginning of time.
     */
    public record PersonBody(String name, String grade, Long version, String gradeFrom, String terms,
            String contact, String tags, String termsFrom) {

        PersonBody(String name, String grade, Long version, String gradeFrom, String terms, String contact,
                String tags) {
            this(name, grade, version, gradeFrom, terms, contact, tags, null);
        }

        PersonBody(String name, String grade, Long version, String gradeFrom, String terms) {
            this(name, grade, version, gradeFrom, terms, null, null);
        }

        PersonBody(String name, String grade, Long version, String gradeFrom, String terms, String contact) {
            this(name, grade, version, gradeFrom, terms, contact, null);
        }
    }

    /** GET /api/sheets/{id}/people — everyone on the sheet, in list order (by position). */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(people(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people — add a person. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        PersonBody body = valid(ctx.bodyAsClass(PersonBody.class));
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
            GradeController.requireActive(c, sheet, body.grade());
            requireUniqueName(c, sheet, body.name(), null);
            requireFreeInTree(c, sheet, List.of(body.name()), null);
            String contact = contactOf(body);
            requireUniqueContact(c, sheet, contact, null);
            long id = insert(c, sheet, body);
            ClaimController.recordTags(c, sheet, body.tags());
            Audit.record(addedLine(sheet, user, body));
            ctx.status(201).json(new Person(id, body.name(), List.of(new GradeFrom(body.grade(), null)), today,
                    1, List.of(), StatementController.Summary.NONE, null, List.of(), List.of(), List.of(),
                    termsOf(body), contact, List.of(), false, null, List.of(), body.tags(), List.of(), null, null, null));
        }
    }

    /** The request body of a move: up or down. */
    public record MoveBody(String direction) {
    }

    /** The ids of everyone on the sheet in list order: by position, the first first. */
    static List<Long> listOrder(Connection c, String sheet) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/move — swaps the person with the one above (up) or below
     * (down) them in the list, and answers everyone in the new order. Refused (422) for the top person
     * moving up or the bottom one moving down. Writes PERSON_MOVED with the person's new position,
     * counting from 1.
     */
    public static void move(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        MoveBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(MoveBody.class);
        String direction = body == null || body.direction() == null ? "" : body.direction().trim();
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("the direction must be up or down");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            c.setAutoCommit(false);
            try {
                List<Long> order = listOrder(c, sheet);
                int at = order.indexOf(personId);
                int to = direction.equals("up") ? at - 1 : at + 1;
                if (to < 0 || to >= order.size()) {
                    throw new HttpResponseException(422, direction.equals("up")
                            ? "the first person cannot move up" : "the last person cannot move down");
                }
                long other = order.get(to);
                long mine = listOrderOf(c, personId);
                long theirs = listOrderOf(c, other);
                setListOrder(c, personId, theirs == mine ? mine + (to < at ? -1 : 1) : theirs);
                setListOrder(c, other, mine);
                c.commit();
                Audit.record("PERSON_MOVED sheet=" + sheet + " by=" + user + " name=" + current.name()
                        + " position=" + (to + 1));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(people(c, sheet));
        }
    }

    private static long listOrderOf(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT list_order FROM person WHERE id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static void setListOrder(Connection c, long personId, long value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE person SET list_order = ? WHERE id = ?")) {
            ps.setLong(1, value);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
    }

    /** The request body of an import: lines of name,grade,terms,contact (the last two may be absent or blank;
     *  a blank grade is the sheet's default grade). */
    public record ImportBody(String text) {
    }

    /** How an import went: how many people it added and how many it updated. */
    public record Imported(int added, int updated) {
    }

    /**
     * POST /api/sheets/{id}/import-people — a line of name,grade,terms,contact whose name matches a person
     * on the sheet (by name or alias, compared as names are) updates that person as the edit form would:
     * their grade is recorded from the sheet's today (unless it is the one in force), their terms and
     * contact are set when the line gives them, and a PERSON_EDITED line is written. Every other line
     * adds a person as the form adds them. Every line is checked first by exactly the rules of the person
     * form (and a name, compared as names are, a person, or a contact repeated within the paste is
     * refused); if any line fails, nothing is written. Blank lines are skipped; a paste with no lines is
     * refused. Each change is written in order, followed by its rollup lines. Holds the sheet's rollup
     * lock itself (registered untracked).
     */
    public static void importPeople(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        ImportBody raw = ctx.bodyAsClass(ImportBody.class);
        String text = raw == null || raw.text() == null ? "" : raw.text();
        List<PersonBody> bodies = new ArrayList<>();
        String defaultGrade = null; // read once, when a line leaves its grade blank
        for (String line : text.split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("each line must be name,grade,terms,contact");
            }
            if (f[1].isBlank() && defaultGrade == null) {
                try (Connection c = Database.dataSource().getConnection()) {
                    defaultGrade = SettingsController.defaultGrade(c, sheet);
                }
            }
            bodies.add(valid(new PersonBody(f[0], f[1].isBlank() ? defaultGrade : f[1], null, null, f.length > 2 ? f[2] : "",
                    f.length > 3 ? f[3] : "")));
        }
        if (bodies.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        java.util.Set<String> names = new java.util.HashSet<>();
        java.util.Set<String> contacts = new java.util.HashSet<>();
        for (PersonBody b : bodies) {
            if (!names.add(key(b.name()))) {
                throw new ConflictResponse("the name " + b.name() + " is repeated in the paste");
            }
            String contact = contactOf(b);
            if (contact != null && !contacts.add(contact)) {
                throw new ConflictResponse("the contact " + contact + " is repeated in the paste");
            }
        }
        int added = 0;
        int updated = 0;
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
                // The person each line updates (null: the line adds a person).
                List<Person> matches = new ArrayList<>();
                java.util.Set<Long> matched = new java.util.HashSet<>();
                for (PersonBody b : bodies) {
                    Long id = personNamed(c, sheet, b.name());
                    if (id == null) {
                        GradeController.requireActive(c, sheet, b.grade());
                        requireUniqueName(c, sheet, b.name(), null);
                        requireFreeInTree(c, sheet, List.of(b.name()), null);
                        requireUniqueContact(c, sheet, contactOf(b), null);
                        matches.add(null);
                        continue;
                    }
                    if (!matched.add(id)) {
                        throw new ConflictResponse("the person " + b.name() + " is repeated in the paste");
                    }
                    Person current = person(c, sheet, id);
                    // as the edit form with a blank from-date: keeping a retired grade is not a choice of it
                    if (!b.grade().equals(current.grade())) {
                        GradeController.requireActive(c, sheet, b.grade());
                    }
                    // as the edit form: a person who clashes is refused every edit
                    List<String> own = new ArrayList<>();
                    own.add(current.name());
                    own.addAll(current.aliases());
                    requireFreeInTree(c, sheet, own, null);
                    requireUniqueContact(c, sheet, contactOf(b), id);
                    matches.add(current);
                }
                List<String> lines = new ArrayList<>();
                c.setAutoCommit(false);
                try {
                    for (int i = 0; i < bodies.size(); i++) {
                        PersonBody b = bodies.get(i);
                        Person current = matches.get(i);
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        if (current == null) {
                            insert(c, sheet, b);
                            lines.add(addedLine(sheet, user, b));
                            added++;
                        } else {
                            lines.add(importUpdate(c, sheet, user, today, current, b));
                            updated++;
                        }
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                lines.forEach(Audit::record);
            }
        }
        ctx.json(new Imported(added, updated));
    }

    /** The id of the person on the sheet with the name or alias (compared as names are), or null. */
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
        return personAliased(c, sheet, name);
    }

    /**
     * Updates a person from an import line as the edit form would with a blank from-date: the terms and
     * contact are set when the line gives them (else kept), the version moves on and the grade is recorded
     * from today unless it is the one in force. Answers the PERSON_EDITED line.
     */
    private static String importUpdate(Connection c, String sheet, String user, LocalDate today, Person current,
            PersonBody b) throws SQLException {
        Integer terms = termsOf(b) != null ? termsOf(b) : current.terms();
        // the line's terms are the person's from the beginning of time when they differ from those in force
        boolean termsChanged = !java.util.Objects.equals(terms, current.terms());
        String contact = contactOf(b) != null ? contactOf(b) : current.contact();
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET terms = CASE WHEN ? THEN ? ELSE terms END, contact = ?, version = version + 1"
                        + " WHERE id = ? AND sheet_id = ?")) {
            ps.setBoolean(1, termsChanged);
            if (terms == null) {
                ps.setNull(2, java.sql.Types.INTEGER);
            } else {
                ps.setInt(2, terms);
            }
            ps.setString(3, contact);
            ps.setLong(4, current.id());
            ps.setString(5, sheet);
            executeUnique(ps);
        }
        if (!b.grade().equals(current.grade())) {
            recordGrade(c, sheet, current.id(), b.grade(), today);
        }
        Person saved = person(c, sheet, current.id());
        String termsChange = !termsChanged ? ""
                : " terms=" + (saved.terms() == null ? "" : saved.terms());
        String contactChange = java.util.Objects.equals(contact, current.contact()) ? ""
                : " contact=" + (contact == null ? "" : contact);
        return auditLine("PERSON_EDITED", sheet, user,
                new PersonBody(saved.name(), saved.grade(), saved.version(), null, null)) + termsChange
                + contactChange;
    }

    /** Inserts a valid person body with their first grade; answers the new person's id. */
    private static long insert(Connection c, String sheet, PersonBody body) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, grade, terms, contact, tags) VALUES (?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, body.name());
            ps.setString(3, body.grade());
            Integer terms = termsOf(body);
            if (terms == null) {
                ps.setNull(4, java.sql.Types.INTEGER);
            } else {
                ps.setInt(4, terms);
            }
            ps.setString(5, contactOf(body));
            ps.setString(6, body.tags());
            executeUnique(ps);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                recordGrade(c, sheet, id, body.grade(), null);
                return id;
            }
        }
    }

    /** The PERSON_ADDED line of a valid person body. */
    private static String addedLine(String sheet, String user, PersonBody body) {
        Integer terms = termsOf(body);
        String contact = contactOf(body);
        return auditLine("PERSON_ADDED", sheet, user, body)
                + (terms == null ? "" : " terms=" + terms)
                + (contact == null ? "" : " contact=" + contact);
    }

    /**
     * POST /api/sheets/{id}/people/{personId} — edit a person. The edit is refused (412, with the person
     * as stored now) when the version it names is not the stored one: someone else saved it since.
     */
    public static void update(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonBody body = valid(ctx.bodyAsClass(PersonBody.class));
        if (body.version() == null) {
            throw new BadRequestResponse("the version of the person being edited is required");
        }
        String rawFrom = body.gradeFrom() == null ? "" : body.gradeFrom().trim();
        LocalDate gradeFrom = null;
        if (!rawFrom.isEmpty()) {
            try {
                gradeFrom = LocalDate.parse(rawFrom);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("the grade's from-date must be a date (YYYY-MM-DD)");
            }
        }
        String rawTermsFrom = body.termsFrom() == null ? "" : body.termsFrom().trim();
        LocalDate termsFrom = null;
        if (!rawTermsFrom.isEmpty()) {
            try {
                termsFrom = LocalDate.parse(rawTermsFrom);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("the terms' from-date must be a date (YYYY-MM-DD)");
            }
        }
        Integer terms = termsOf(body);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, terms = CASE WHEN ? THEN ? ELSE terms END, contact = ?, tags = ?,"
                                + " version = version + 1 WHERE id = ? AND sheet_id = ? AND version = ?")) {
            String contact = contactOf(body);
            LocalDate today = SheetController.today(c, sheet);
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            if (current.version() != body.version()) {
                ctx.status(412).json(current);
                return;
            }
            // Without a from-date, the form's terms are the person's from the beginning of time, unless
            // they leave the terms as the row showed them (those in force on the sheet's today).
            boolean termsChanged = !java.util.Objects.equals(terms, current.terms());
            ps.setString(1, body.name());
            ps.setBoolean(2, termsFrom == null && termsChanged);
            if (terms == null) {
                ps.setNull(3, java.sql.Types.INTEGER);
            } else {
                ps.setInt(3, terms);
            }
            ps.setString(4, contact);
            ps.setString(5, body.tags());
            ps.setLong(6, personId);
            ps.setString(7, sheet);
            ps.setLong(8, body.version());
            // a retired grade cannot be chosen; leaving it as the row showed it, with no from-date, is not a choice of it
            if (gradeFrom != null || !body.grade().equals(current.grade())) {
                GradeController.requireActive(c, sheet, body.grade());
            }
            requireUniqueName(c, sheet, body.name(), personId);
            // a person who clashes is refused every edit until it leaves them clashing with nobody
            List<String> names = new ArrayList<>();
            names.add(body.name());
            names.addAll(current.aliases());
            requireFreeInTree(c, sheet, names, null);
            requireUniqueContact(c, sheet, contact, personId);
            c.setAutoCommit(false);
            Person saved;
            try {
                if (executeUnique(ps) == 0) { // saved by someone else between the read and the write
                    c.rollback();
                    Person now = person(c, sheet, personId);
                    if (now == null) {
                        throw new NotFoundResponse("no such person");
                    }
                    ctx.status(412).json(now);
                    return;
                }
                // The form's grade is recorded from its from-date (the sheet's today when blank), unless
                // it leaves the grade as the row showed it with the from-date blank.
                if (gradeFrom != null || !body.grade().equals(current.grade())) {
                    recordGrade(c, sheet, personId, body.grade(), gradeFrom != null ? gradeFrom : today);
                }
                if (termsFrom != null) {
                    recordTerms(c, sheet, personId, terms, termsFrom);
                }
                ClaimController.recordTags(c, sheet, body.tags());
                saved = person(c, sheet, personId);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            // the terms are recorded when the save gives them a from-date or they differ from those the
            // row showed before the save: as the terms in force on the sheet's today after it
            String termsChange = termsFrom == null && !termsChanged ? ""
                    : " terms=" + (saved.terms() == null ? "" : saved.terms());
            // the contact is recorded when it differs from the one stored before the save
            String contactChange = java.util.Objects.equals(contact, current.contact()) ? ""
                    : " contact=" + (contact == null ? "" : contact);
            Audit.record(auditLine("PERSON_EDITED", sheet, user,
                    new PersonBody(saved.name(), saved.grade(), saved.version(), null, null)) + termsChange
                    + contactChange);
            ctx.json(saved);
        }
    }

    /** The request body of a bulk grade: the people selected, the grade, and its from-date (blank: today). */
    public record BulkGradeBody(List<Long> personIds, String grade, String from) {
    }

    /** How a bulk grade went: how many people were given the grade. */
    public record BulkGraded(int changed) {
    }

    /**
     * POST /api/sheets/{id}/bulk-grade — gives each selected person, in list order, the grade from the
     * from-date (the sheet's today when blank), exactly as an edit of the person would: their version
     * moves on and each is its own change, with its PERSON_EDITED line followed by its rollup lines.
     * As an edit, the grade is not recorded for a person who has it in force when no from-date was typed.
     * Holds the sheet's rollup lock itself (registered untracked). Ids not on the sheet are skipped;
     * a viewer's bulk grade changes nobody.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        BulkGradeBody body = ctx.bodyAsClass(BulkGradeBody.class);
        if (body == null) {
            throw new BadRequestResponse("a grade is required");
        }
        String grade = body.grade() == null ? "" : body.grade().trim();
        GradeController.requireCode(grade);
        String rawFrom = body.from() == null ? "" : body.from().trim();
        LocalDate from = null;
        if (!rawFrom.isEmpty()) {
            try {
                from = LocalDate.parse(rawFrom);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("the grade's from-date must be a date (YYYY-MM-DD)");
            }
        }
        List<Long> selected = body.personIds() == null ? List.of() : body.personIds();
        synchronized (Rollup.lock(sheet)) {
            int changed = 0;
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate today = SheetController.today(c, sheet);
                LocalDate gradeFrom = from != null ? from : today;
                // A viewer may change nothing: the bulk grade goes through, refusing every person.
                boolean viewer = SettingsController.isViewer(c, sheet, user);
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (!viewer && selected.contains(rs.getLong(1))) {
                                ordered.add(rs.getLong(1));
                            }
                        }
                    }
                }
                GradeController.requireGrade(c, sheet, grade);
                boolean retiredGrade = GradeController.isRetired(c, sheet, grade);
                for (long personId : ordered) {
                    // a retired grade cannot be chosen: a person is refused it unless, with no from-date,
                    // it is the one they keep
                    if (retiredGrade && (from != null || !grade.equals(person(c, sheet, personId).grade()))) {
                        continue;
                    }
                    c.setAutoCommit(false);
                    try {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        try (PreparedStatement ps = c.prepareStatement(
                                "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                            ps.setLong(1, personId);
                            ps.setString(2, sheet);
                            ps.executeUpdate();
                        }
                        // As an edit: the grade is recorded unless it is the one in force and no from-date was typed.
                        if (from != null || !grade.equals(person(c, sheet, personId).grade())) {
                            recordGrade(c, sheet, personId, grade, gradeFrom);
                        }
                        Person saved = person(c, sheet, personId);
                        List<String> lines = new ArrayList<>();
                        lines.add(auditLine("PERSON_EDITED", sheet, user,
                                new PersonBody(saved.name(), saved.grade(), saved.version(), null, null)));
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                        c.commit();
                        lines.forEach(Audit::record);
                        changed++;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
            }
            ctx.json(new BulkGraded(changed));
        }
    }

    /** The request body of a bulk retire: the selected people's ids and the from-date (blank for the sheet's today). */
    public record BulkRetireBody(List<Long> personIds, String from) {
    }

    /** How a bulk retire went: how many people were retired. */
    public record BulkRetired(int retired) {
    }

    /**
     * POST /api/sheets/{id}/bulk-retire — retires each selected person, in list order, from the
     * from-date (the sheet's today when blank), exactly as the row's retire does: each is its own
     * change, with its PERSON_RETIRED line followed by its rollup lines. Holds the sheet's rollup lock
     * itself (registered untracked). Ids not on the sheet are skipped; a viewer's bulk retire retires
     * nobody.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        BulkRetireBody body = ctx.bodyAsClass(BulkRetireBody.class);
        String raw = body == null || body.from() == null ? "" : body.from().trim();
        LocalDate typed = null;
        if (!raw.isEmpty()) {
            try {
                typed = LocalDate.parse(raw);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("the date must be a date (YYYY-MM-DD)");
            }
        }
        List<Long> selected = body == null || body.personIds() == null ? List.of() : body.personIds();
        synchronized (Rollup.lock(sheet)) {
            int retired = 0;
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate from = typed != null ? typed : SheetController.today(c, sheet);
                boolean viewer = SettingsController.isViewer(c, sheet, user);
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (!viewer && selected.contains(rs.getLong(1))) {
                                ordered.add(rs.getLong(1));
                            }
                        }
                    }
                }
                for (long personId : ordered) {
                    c.setAutoCommit(false);
                    try {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        Person current = person(c, sheet, personId);
                        try (PreparedStatement ps = c.prepareStatement(
                                "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                            ps.setDate(1, Date.valueOf(from));
                            ps.setLong(2, personId);
                            ps.setString(3, sheet);
                            ps.executeUpdate();
                        }
                        List<String> lines = new ArrayList<>();
                        lines.add("PERSON_RETIRED sheet=" + sheet + " by=" + user + " name=" + current.name()
                                + " from=" + from);
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                        c.commit();
                        lines.forEach(Audit::record);
                        retired++;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
            }
            ctx.json(new BulkRetired(retired));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire — retire a person from a date (the sheet's today
     * when blank). Retiring again moves the date. From the day the date is reached (the sheet's today on
     * or after it) their OPEN and PENDING claims leave the live totals, as a hold's do, unless a
     * statement binds them; their SETTLED claims keep counting. A claim
     * dated after the date is refused.
     */
    public static void retire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        RetireBody body = ctx.bodyAsClass(RetireBody.class);
        String raw = body == null || body.from() == null ? "" : body.from().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate from;
            if (raw.isEmpty()) {
                from = SheetController.today(c, sheet);
            } else {
                try {
                    from = LocalDate.parse(raw);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("the date must be a date (YYYY-MM-DD)");
                }
            }
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.record("PERSON_RETIRED sheet=" + sheet + " by=" + user + " name=" + current.name()
                    + " from=" + from);
            ctx.json(person(c, sheet, personId));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unretire — unretire a retired person on the sheet's today:
     * they are no longer retired, and the retirement is kept as a past one, from its date to today.
     * Refused (422) for anyone not retired.
     */
    public static void unretire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            if (current.retiredFrom() == null) {
                throw new HttpResponseException(422, "the person is not retired");
            }
            LocalDate today = SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_retirement (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setDate(3, Date.valueOf(current.retiredFrom()));
                    ps.setDate(4, Date.valueOf(today));
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = NULL WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            Audit.record("PERSON_UNRETIRED sheet=" + sheet + " by=" + user + " name=" + current.name()
                    + " on=" + today);
            ctx.json(person(c, sheet, personId));
        }
    }

    /** Each person's past retirements on the sheet, by person id, in the order they ended. */
    static Map<Long, List<Retirement>> retirementsByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<Retirement>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_retirement WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Retirement(dateText(rs.getDate(2)), dateText(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /** The request body of a hold: its from-date (blank for the sheet's today) and optional to-date. */
    public record HoldBody(String from, String to) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold — add a hold to a person, from a date (the sheet's
     * today when blank) to an optional to-date (inclusive). A person may have several holds; a hold ends
     * on its to-date. Their claims still count in every total; while a hold
     * is in force on the sheet's today the person gets no cut of the pools (see PoolController). Refused (400) for a to-date before the from-date.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        HoldBody body = ctx.bodyAsClass(HoldBody.class);
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate from;
            LocalDate to;
            try {
                from = rawFrom.isEmpty() ? SheetController.today(c, sheet) : LocalDate.parse(rawFrom);
                to = rawTo.isEmpty() ? null : LocalDate.parse(rawTo);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("the dates must be dates (YYYY-MM-DD)");
            }
            if (to != null && to.isBefore(from)) {
                throw new BadRequestResponse("the to-date must not be before the from-date");
            }
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, to == null ? null : Date.valueOf(to));
                ps.executeUpdate();
            }
            Audit.record("PERSON_HELD sheet=" + sheet + " by=" + user + " name=" + current.name() + " from=" + from);
            ctx.json(person(c, sheet, personId));
        }
    }

    /** The request body of a bulk hold: the selected people's ids, the from-date (blank for the sheet's today) and optional to-date. */
    public record BulkHoldBody(List<Long> personIds, String from, String to) {
    }

    /** How a bulk hold went: how many people were held. */
    public record BulkHeld(int held) {
    }

    /**
     * POST /api/sheets/{id}/bulk-hold — adds a hold to each selected person, in list order, from the
     * from-date (the sheet's today when blank) to an optional to-date, exactly as the row's hold does:
     * each is its own change, with its PERSON_HELD line followed by its rollup lines. Refused (400),
     * holding nobody, for a to-date before the from-date. Holds the sheet's rollup lock itself
     * (registered untracked). Ids not on the sheet are skipped; a viewer's bulk hold holds nobody.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        BulkHoldBody body = ctx.bodyAsClass(BulkHoldBody.class);
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        List<Long> selected = body == null || body.personIds() == null ? List.of() : body.personIds();
        synchronized (Rollup.lock(sheet)) {
            int held = 0;
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate from;
                LocalDate to;
                try {
                    from = rawFrom.isEmpty() ? SheetController.today(c, sheet) : LocalDate.parse(rawFrom);
                    to = rawTo.isEmpty() ? null : LocalDate.parse(rawTo);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("the dates must be dates (YYYY-MM-DD)");
                }
                if (to != null && to.isBefore(from)) {
                    throw new BadRequestResponse("the to-date must not be before the from-date");
                }
                boolean viewer = SettingsController.isViewer(c, sheet, user);
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (!viewer && selected.contains(rs.getLong(1))) {
                                ordered.add(rs.getLong(1));
                            }
                        }
                    }
                }
                for (long personId : ordered) {
                    c.setAutoCommit(false);
                    try {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        Person current = person(c, sheet, personId);
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                            ps.setString(1, sheet);
                            ps.setLong(2, personId);
                            ps.setDate(3, Date.valueOf(from));
                            ps.setDate(4, to == null ? null : Date.valueOf(to));
                            ps.executeUpdate();
                        }
                        List<String> lines = new ArrayList<>();
                        lines.add("PERSON_HELD sheet=" + sheet + " by=" + user + " name=" + current.name()
                                + " from=" + from);
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                        c.commit();
                        lines.forEach(Audit::record);
                        held++;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
            }
            ctx.json(new BulkHeld(held));
        }
    }

    /** The request body of a flag: the reason, and the date it is in force until (blank: the sheet's today). */
    public record FlagBody(String reason, String until) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/flag — a steward flags a person with a reason until a
     * date (inclusive; blank for the sheet's today), replacing any flag they had. While the sheet's
     * today is on or before that date, only a steward may open a claim of the person (see
     * {@link ClaimController}); after it the flag has no effect. Refused, writing nothing: by anyone
     * but a steward (403); a blank reason or a date that is not one (400).
     */
    public static void flag(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        FlagBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(FlagBody.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim().replaceAll("\\s+", " ");
        String rawUntil = body == null || body.until() == null ? "" : body.until().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new io.javalin.http.ForbiddenResponse("only a steward can flag a person");
            }
            if (reason.isEmpty()) {
                throw new BadRequestResponse("a flag must give a reason");
            }
            LocalDate until;
            try {
                until = rawUntil.isEmpty() ? SheetController.today(c, sheet) : LocalDate.parse(rawUntil);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("the until date must be a date (YYYY-MM-DD)");
            }
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET flag_reason = ?, flag_until = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, reason);
                ps.setDate(2, Date.valueOf(until));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Audit.record("PERSON_FLAGGED sheet=" + sheet + " by=" + user + " name=" + current.name()
                    + " reason=" + reason + " until=" + until);
            ctx.json(person(c, sheet, personId));
        }
    }

    /** The request body of setting an approver: the user name (blank: no approver). */
    public record ApproverBody(String user) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/approver — sets the person's approver, a user name who may
     * approve or reject the person's PENDING claims as a steward may (see {@link ClaimController}); a
     * blank name clears it. Refused, writing nothing: an unknown person (404).
     */
    public static void setApprover(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        ApproverBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ApproverBody.class);
        String approver = body == null || body.user() == null ? "" : body.user().trim();
        if (approver.matches(".*\\s.*")) {
            throw new BadRequestResponse("an approver is a single user name");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET approver = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, approver.isEmpty() ? null : approver);
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.record("APPROVER_SET sheet=" + sheet + " by=" + user + " name=" + current.name()
                    + " user=" + approver);
            ctx.json(person(c, sheet, personId));
        }
    }

    /** Whether the user is the person's approver. */
    static boolean isApprover(Connection c, String sheet, long personId, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT approver FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && user.equals(rs.getString(1));
            }
        }
    }

    /** Whether the person is flagged on the sheet's today (today on or before the flag's until date). */
    static boolean flaggedNow(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT flag_until FROM person WHERE id = ? AND sheet_id = ? AND flag_reason IS NOT NULL")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null
                        && !SheetController.today(c, sheet).isAfter(rs.getDate(1).toLocalDate());
            }
        }
    }

    /** The request body of a watch: true to start watching, false to stop. */
    public record WatchBody(Boolean on) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/watch — the signed-in user starts (on) or stops watching
     * a person. Watching is per user; a person's watchers are kept in the order they started watching.
     * Asking for the state already held changes nothing and writes nothing.
     */
    public static void watch(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        WatchBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(WatchBody.class);
        if (body == null || body.on() == null) {
            throw new BadRequestResponse("say whether to watch");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            boolean watching = current.watchers().contains(user);
            if (body.on() && !watching) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_watch (sheet_id, person_id, user_name) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, user);
                    ps.executeUpdate();
                }
                Audit.record("PERSON_WATCHED sheet=" + sheet + " by=" + user + " name=" + current.name());
            } else if (!body.on() && watching) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ? AND user_name = ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, user);
                    ps.executeUpdate();
                }
                Audit.record("PERSON_UNWATCHED sheet=" + sheet + " by=" + user + " name=" + current.name());
            }
            ctx.json(person(c, sheet, personId));
        }
    }

    /** The users watching a person, in the order they started watching. */
    static List<String> watchers(Connection c, String sheet, long personId) throws SQLException {
        return watchersByPerson(c, sheet).getOrDefault(personId, List.of());
    }

    /** Each person's watchers on the sheet, by person id, in the order they started watching. */
    static Map<Long, List<String>> watchersByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, user_name FROM person_watch WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return out;
    }

    /** Each person's holds on the sheet, by person id, by from-date; a person with none is absent. */
    static Map<Long, List<Hold>> holdsByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<Hold>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_hold WHERE sheet_id = ? ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Hold(dateText(rs.getDate(2)), dateText(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /** The request body of adding a patron: the id of the person named as patron. */
    public record PatronBody(Long patronId) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons — name another person on the sheet as the person's
     * patron. Refused (422) for the person themselves, (409) for someone already their patron.
     */
    public static void addPatron(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PatronBody body = ctx.bodyAsClass(PatronBody.class);
        if (body == null || body.patronId() == null) {
            throw new BadRequestResponse("the patron is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            Person current = person(c, sheet, personId);
            Person patron = person(c, sheet, body.patronId());
            if (current == null || patron == null) {
                throw new NotFoundResponse("no such person");
            }
            if (current.id() == patron.id()) {
                throw new HttpResponseException(422, "a person cannot be their own patron");
            }
            if (current.patrons().contains(patron.id())) {
                throw new ConflictResponse("already a patron of this person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, patron.id());
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) { // added concurrently
                    throw new ConflictResponse("already a patron of this person");
                }
                throw e;
            }
            Audit.record("PATRON_ADDED sheet=" + sheet + " by=" + user + " name=" + current.name()
                    + " patron=" + patron.name());
            ctx.json(person(c, sheet, personId));
        }
    }

    /** Each person's patrons (person ids) in the order they were named, by person id. */
    static Map<Long, List<Long>> patronsByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY seq, patron_id")) {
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
     * Records a person's grade from a date (null: from the beginning of time), replacing the grade
     * they had from that same date.
     */
    static void recordGrade(Connection c, String sheet, long personId, String grade, LocalDate from)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_grade WHERE sheet_id = ? AND person_id = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, from == null ? null : Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (sheet_id, person_id, grade, from_date) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, grade);
            ps.setDate(4, from == null ? null : Date.valueOf(from));
            ps.executeUpdate();
        }
    }

    /** Each person's grades on the sheet, by person id, by from-date (the one with none first). */
    static Map<Long, List<GradeFrom>> gradesByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<GradeFrom>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, grade, from_date FROM person_grade WHERE sheet_id = ? "
                        + "ORDER BY person_id, from_date IS NOT NULL, from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new GradeFrom(rs.getString(2), dateText(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /** A person's grades, by from-date (see {@link #gradesByPerson}). */
    static List<GradeFrom> grades(Connection c, String sheet, long personId) throws SQLException {
        return gradesByPerson(c, sheet).getOrDefault(personId, List.of());
    }

    /**
     * The grade in force on a date: the one with the latest from-date on or before it; the first grade
     * (no from-date) applies from the beginning of time. Null when none does.
     */
    static String gradeOn(List<GradeFrom> grades, LocalDate date) {
        GradeFrom best = null;
        for (GradeFrom g : grades) {
            if (g.from() != null && LocalDate.parse(g.from()).isAfter(date)) {
                continue;
            }
            if (best == null || best.from() == null
                    || (g.from() != null && g.from().compareTo(best.from()) > 0)) {
                best = g;
            }
        }
        return best == null ? null : best.grade();
    }

    /** Whether a claim of a person counts in the live totals: OPEN, PENDING and SETTLED claims do, but an
     *  OPEN or PENDING claim of a retired person does not, unless a statement binds it, and a deferred claim
     *  does not at all. A hold (the person's or the claim's) no longer takes a claim out of any total: it
     *  only takes the person's cut of the pools (see PoolController). The holds are kept in the signature
     *  for the callers. */
    static boolean countsLive(ClaimController.Claim claim, List<Hold> holds, boolean retired) {
        if (claim.deferred()) {
            return false;
        }
        if (claim.status().equals("SETTLED")) {
            return true;
        }
        if (!claim.status().equals("OPEN") && !claim.status().equals("PENDING")) {
            return false;
        }
        return claim.stated() || !retired;
    }

    /** Whether a claim of a person counts toward claimed: as {@link #countsLive}, except that a hold
     *  (the person's or the claim's) does not take it out. */
    static boolean countsClaimed(ClaimController.Claim claim, boolean retired) {
        if (claim.deferred()) {
            return false;
        }
        if (claim.status().equals("SETTLED")) {
            return true;
        }
        if (!claim.status().equals("OPEN") && !claim.status().equals("PENDING")) {
            return false;
        }
        return claim.stated() || !retired;
    }

    /**
     * Each person on the sheet whose retirement date the sheet's today has reached (today on or after
     * it): their OPEN and PENDING claims not bound by a statement leave the live totals, as a hold's do.
     */
    static java.util.Set<Long> retiredOn(Connection c, String sheet, LocalDate today) throws SQLException {
        java.util.Set<Long> out = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL AND retired_from <= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    /** The people on a sheet with a retirement date set (whether or not today has reached it). */
    static java.util.Set<Long> retired(Connection c, String sheet) throws SQLException {
        java.util.Set<Long> out = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    /** The date a person is retired from, or null when they are not retired. */
    static LocalDate retiredFrom(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** Refuses (422) a claim dated after the person's retirement date. */
    static void requireNotRetiredOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        LocalDate from = retiredFrom(c, sheet, personId);
        if (from != null && date.isAfter(from)) {
            throw new HttpResponseException(422, "the person is retired from " + from);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_retirement WHERE sheet_id = ? AND person_id = ? "
                        + "AND from_date < ? AND to_date > ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(date));
            ps.setDate(4, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new HttpResponseException(422, "the person was retired from " + rs.getDate(1)
                            + " to " + rs.getDate(2));
                }
            }
        }
    }

    private static String dateText(java.sql.Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    /** The person as stored now, or null when there is no such person on the sheet. */
    static Person person(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, grade, version, retired_from, terms, contact, origin_sheet, tags, flag_reason, flag_until, approver FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                List<String> aliases = aliasesByPerson(c, sheet).getOrDefault(personId, List.of());
                return new Person(personId, rs.getString(1),
                        gradesByPerson(c, sheet).getOrDefault(personId, List.of()), SheetController.today(c, sheet),
                        rs.getLong(3),
                        ClaimController.claimsByPerson(c, sheet).getOrDefault(personId, List.of()),
                        StatementController.summaries(c, sheet).getOrDefault(personId, StatementController.Summary.NONE),
                        dateText(rs.getDate(4)), holdsByPerson(c, sheet).getOrDefault(personId, List.of()),
                        patronsByPerson(c, sheet).getOrDefault(personId, List.of()),
                        watchers(c, sheet, personId),
                        termsOn(datedTermsByPerson(c, sheet).get(personId), rs.getObject(5, Integer.class),
                                SheetController.today(c, sheet)),
                        rs.getString(6),
                        aliases, clashes(treeKeys(c, sheet, null), rs.getString(1), aliases), rs.getString(7),
                        retirementsByPerson(c, sheet).getOrDefault(personId, List.of()), rs.getString(8),
                        snapshotsByPerson(c, sheet).getOrDefault(personId, List.of()),
                        rs.getString(9), dateText(rs.getDate(10)), rs.getString(11));
            }
        }
    }

    static String auditLine(String event, String sheet, String user, PersonBody body) {
        return event + " sheet=" + sheet + " by=" + user + " name=" + body.name() + " grade=" + body.grade();
    }

    static PersonBody valid(PersonBody body) {
        if (body == null || body.name() == null || body.name().isBlank()) {
            throw new BadRequestResponse("a name is required");
        }
        String grade = body.grade() == null ? "" : body.grade().trim();
        GradeController.requireCode(grade);
        String terms = body.terms() == null ? "" : body.terms().trim();
        if (!terms.isEmpty()) {
            if (!terms.matches("\\d{1,6}")) {
                throw new BadRequestResponse("the terms must be a whole number of days, 0 or more");
            }
            terms = String.valueOf(Integer.parseInt(terms));
        }
        String contact = body.contact() == null ? "" : body.contact().trim().toLowerCase(java.util.Locale.ROOT);
        return new PersonBody(body.name().trim(), grade, body.version(), body.gradeFrom(), terms, contact,
                ClaimController.normalTags(body.tags()), body.termsFrom());
    }

    /** The contact a valid body gives; null for none. */
    private static String contactOf(PersonBody body) {
        return body.contact() == null || body.contact().isEmpty() ? null : body.contact();
    }

    /** Refuses (409) a contact another person on the sheet already has. */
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
                    throw new ConflictResponse(CONTACT_IN_USE);
                }
            }
        }
    }

    static final String CONTACT_IN_USE = "the contact is already in use on this sheet";

    /** The person's own terms a valid body gives, in days; null for none. */
    private static Integer termsOf(PersonBody body) {
        return body.terms() == null || body.terms().isEmpty() ? null : Integer.valueOf(body.terms());
    }

    /**
     * A person's own terms in force on a date, in days, or null when they have none then: those of their
     * latest dated terms on or before it, else their terms from the beginning of time.
     */
    static Integer termsOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return termsOn(datedTermsByPerson(c, sheet).get(personId), terms(c, sheet, personId), date);
    }

    /** The terms in force on a date from a person's dated terms (may be null) and their undated ones. */
    static Integer termsOn(NavigableMap<LocalDate, Integer> dated, Integer undated, LocalDate date) {
        if (dated != null) {
            Map.Entry<LocalDate, Integer> e = dated.floorEntry(date);
            if (e != null) {
                return e.getValue();
            }
        }
        return undated;
    }

    /** Each person's dated terms on the sheet, by from-date (a null value: none from that date). */
    static Map<Long, NavigableMap<LocalDate, Integer>> datedTermsByPerson(Connection c, String sheet)
            throws SQLException {
        Map<Long, NavigableMap<LocalDate, Integer>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, terms FROM person_terms WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new java.util.TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getObject(3, Integer.class));
                }
            }
        }
        return out;
    }

    /** Records a person's terms (null: none) from a date on, replacing any already from that date. */
    private static void recordTerms(Connection c, String sheet, long personId, Integer terms, LocalDate from)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_terms WHERE sheet_id = ? AND person_id = ? AND from_date = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, java.sql.Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_terms (sheet_id, person_id, from_date, terms) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, java.sql.Date.valueOf(from));
            if (terms == null) {
                ps.setNull(4, java.sql.Types.INTEGER);
            } else {
                ps.setInt(4, terms);
            }
            ps.executeUpdate();
        }
    }

    /** A person's own terms from the beginning of time in days, or null when they have none. */
    static Integer terms(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int t = rs.getInt(1);
                return rs.wasNull() ? null : t;
            }
        }
    }

    /** Refuses a name already used on the sheet by someone else (case-insensitive, trimmed). */
    private static void requireUniqueName(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("the name is already in use on this sheet");
                }
            }
        }
        if (aliasTaken(c, sheet, name)) {
            throw new ConflictResponse("the name is already in use on this sheet as an alias");
        }
    }

    /** Whether any person on the sheet has the alias (compared as names are: trimmed, ignoring case). */
    static boolean aliasTaken(Connection c, String sheet, String alias) throws SQLException {
        return personAliased(c, sheet, alias) != null;
    }

    /** The id of the person on the sheet with that alias (trimmed, ignoring case), or null. */
    static Long personAliased(Connection c, String sheet, String alias) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, alias.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** Each person's aliases on the sheet, by person id, sorted as names are compared (ignoring case). */
    static Map<Long, List<String>> aliasesByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, alias FROM person_alias WHERE sheet_id = ? ORDER BY alias_key, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return out;
    }

    /** The request body of adding an alias. */
    public record AliasBody(String alias) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/aliases — give a person an alias. Refused (400) for a blank
     * alias, (409) for one equal, as names are compared, to any name or alias on the sheet.
     */
    public static void addAlias(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        AliasBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(AliasBody.class);
        String alias = body == null || body.alias() == null ? "" : body.alias().trim();
        if (alias.isEmpty()) {
            throw new BadRequestResponse("an alias is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, sheet);
                ps.setString(2, alias);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("the alias is already in use on this sheet as a name");
                    }
                }
            }
            if (aliasTaken(c, sheet, alias)) {
                throw new ConflictResponse("the alias is already in use on this sheet");
            }
            requireFreeInTree(c, sheet, List.of(alias), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setString(3, alias);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) { // added concurrently
                    throw new ConflictResponse("the alias is already in use on this sheet");
                }
                throw e;
            }
            Audit.record("PERSON_ALIAS_ADDED sheet=" + sheet + " by=" + user + " name=" + current.name()
                    + " alias=" + alias);
            ctx.json(person(c, sheet, personId));
        }
    }

    /** The request body of a merge: the id of the person the merged person goes into. */
    public record MergeBody(Long intoId) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge — a steward merges a person into another. The merged
     * person's claims move to the other (numbers and dates kept, listed after the other's claims in the
     * order they were added, each keeping any figure a statement bound it to); their name and aliases become
     * aliases of the other; their patrons are added to the other's (not the other themselves, no
     * repeats), anyone naming them as patron names the other instead (no repeats), and their pool
     * memberships move to the other (shares added when the other is already a member). Their
     * statements move to the other, whose statement count becomes their own plus the merged person's;
     * the other's last statement stays theirs (or, having none, becomes the merged person's last). Their
     * holds, watchers and contact are dropped, and they leave the sheet. Refused, writing
     * nothing: by anyone but a steward (403); the same person (400); either of them retired (422); pool
     * shares that would add up to more than 100 (409). Answers everyone on the sheet as they now are.
     */
    public static void merge(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long fromId = ctx.pathParamAsClass("personId", Long.class).get();
        MergeBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(MergeBody.class);
        if (body == null || body.intoId() == null) {
            throw new BadRequestResponse("choose the person to merge into");
        }
        long intoId = body.intoId();
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new io.javalin.http.ForbiddenResponse("only a steward may merge people");
            }
            if (fromId == intoId) {
                throw new BadRequestResponse("a person cannot be merged into themselves");
            }
            c.setAutoCommit(false);
            try {
                Person from = person(c, sheet, fromId);
                Person into = person(c, sheet, intoId);
                if (from == null || into == null) {
                    throw new NotFoundResponse("no such person");
                }
                if (from.retiredFrom() != null || into.retiredFrom() != null) {
                    throw new HttpResponseException(422, "a retired person cannot be merged");
                }
                long mergeId = recordMerge(c, sheet, user, fromId, intoId);
                moveClaims(c, sheet, fromId, intoId);
                moveAliases(c, sheet, from, intoId);
                recordNameAlias(c, sheet, mergeId, from.name(), intoId);
                movePatrons(c, sheet, fromId, intoId);
                movePools(c, sheet, fromId, intoId);
                CrewController.movePerson(c, sheet, fromId, intoId);
                PlanController.movePlans(c, sheet, fromId, intoId);
                movePeriodTotals(c, fromId, intoId);
                moveStatements(c, sheet, fromId, intoId);
                for (String sql : List.of(
                        "DELETE FROM person_hold WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_snapshot WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_retirement WHERE sheet_id = ? AND person_id = ?",
                        "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ?",
                        "DELETE FROM person_grade WHERE sheet_id = ? AND person_id = ?",
                        "DELETE FROM person_terms WHERE sheet_id = ? AND person_id = ?",
                        "DELETE FROM person WHERE sheet_id = ? AND id = ?")) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setString(1, sheet);
                        ps.setLong(2, fromId);
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, intoId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                c.commit();
                Audit.record("PERSON_MERGED sheet=" + sheet + " by=" + user + " from=" + from.name()
                        + " into=" + into.name());
                ctx.json(people(c, sheet));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The tables of a merged person's own rows a merge removes and an undo puts back. */
    private static final List<String> MERGE_ROW_TABLES = List.of("person", "person_grade", "person_terms");

    /**
     * Keeps what a merge needs to be undone, before it changes anything: the merged person's own row,
     * grades and terms (column by column), the claims they had (with their place in the list) and the
     * aliases they had. Answers the id of the merge kept.
     */
    private static long recordMerge(Connection c, String sheet, String user, long fromId, long intoId)
            throws SQLException {
        long mergeId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge (sheet_id, from_id, into_id, made_by, made_on) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                mergeId = keys.getLong(1);
            }
        }
        for (String table : MERGE_ROW_TABLES) {
            Set<String> skipped = generatedColumns(c, table);
            String where = table.equals("person") ? "id" : "person_id";
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT * FROM " + table + " WHERE sheet_id = ? AND " + where + " = ? ORDER BY id");
                    PreparedStatement ins = c.prepareStatement("INSERT INTO person_merge_row "
                            + "(merge_id, table_name, row_no, column_name, column_value) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, fromId);
                try (ResultSet rs = ps.executeQuery()) {
                    java.sql.ResultSetMetaData md = rs.getMetaData();
                    int rowNo = 0;
                    while (rs.next()) {
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            String column = md.getColumnName(i).toUpperCase(java.util.Locale.ROOT);
                            if (skipped.contains(column) || (!table.equals("person") && column.equals("ID"))
                                    || (table.equals("person") && column.equals("LIST_ORDER"))) {
                                continue;
                            }
                            ins.setLong(1, mergeId);
                            ins.setString(2, table);
                            ins.setInt(3, rowNo);
                            ins.setString(4, column);
                            ins.setString(5, rs.getString(i));
                            ins.executeUpdate();
                        }
                        rowNo++;
                    }
                }
            }
        }
        for (String sql : List.of(
                "INSERT INTO person_merge_claim (merge_id, claim_id, list_order) "
                        + "SELECT ?, id, list_order FROM claim WHERE sheet_id = ? AND person_id = ?",
                "INSERT INTO person_merge_alias (merge_id, alias_id) "
                        + "SELECT ?, id FROM person_alias WHERE sheet_id = ? AND person_id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, mergeId);
                ps.setString(2, sheet);
                ps.setLong(3, fromId);
                ps.executeUpdate();
            }
        }
        return mergeId;
    }

    /** Notes on the kept merge which alias of the other is the merged person's name. */
    private static void recordNameAlias(Connection c, String sheet, long mergeId, String name, long intoId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE person_merge SET name_alias_id = (SELECT MAX(id) "
                + "FROM person_alias WHERE sheet_id = ? AND person_id = ? AND alias_key = LOWER(?)) WHERE id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setString(3, name);
            ps.setLong(4, mergeId);
            ps.executeUpdate();
        }
    }

    /** The table's computed columns (upper case), which are never written. */
    private static Set<String> generatedColumns(Connection c, String table) throws SQLException {
        Set<String> out = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS "
                + "WHERE TABLE_NAME = ? AND IS_GENERATED = 'ALWAYS'")) {
            ps.setString(1, table.toUpperCase(java.util.Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1).toUpperCase(java.util.Locale.ROOT));
                }
            }
        }
        return out;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge-undo — the steward who made the last merge (not yet
     * undone) into the person undoes it, on the sheet-today it was made. The merged person is back, at
     * the end of the list, as they were stored (grades and terms too), with the claims that came from
     * them and are still the other's (their numbers and status as they are now, in their old place among
     * the merged person's), and their own aliases, which leave the other's (as does their name). Patron,
     * pool and every other change of the merge stays. Writes PERSON_MERGE_UNDONE name=&lt;the person
     * restored&gt; from=&lt;the person merged into&gt;. Refused, writing nothing: by anyone but a steward,
     * or by anyone but the one who made the merge (403); a person with no merge to undo, or on a later
     * sheet-today (422); a name already in use again on the sheet (409). Answers everyone on the sheet.
     */
    public static void mergeUndo(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long intoId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new io.javalin.http.ForbiddenResponse("only a steward may undo a merge");
            }
            c.setAutoCommit(false);
            try {
                Person into = person(c, sheet, intoId);
                if (into == null) {
                    throw new NotFoundResponse("no such person");
                }
                long mergeId;
                long fromId;
                Long nameAliasId;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, from_id, made_by, made_on, name_alias_id FROM person_merge "
                                + "WHERE sheet_id = ? AND into_id = ? AND NOT undone ORDER BY id DESC LIMIT 1 FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, intoId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new HttpResponseException(422, "this person has no merge to undo");
                        }
                        mergeId = rs.getLong(1);
                        fromId = rs.getLong(2);
                        if (!user.equals(rs.getString(3))) {
                            throw new io.javalin.http.ForbiddenResponse("only the steward who made the merge may undo it");
                        }
                        if (!rs.getDate(4).toLocalDate().equals(SheetController.today(c, sheet))) {
                            throw new HttpResponseException(422, "a merge can only be undone on the day it was made");
                        }
                        long v = rs.getLong(5);
                        nameAliasId = rs.wasNull() ? null : v;
                    }
                }
                Map<String, List<Map<String, String>>> rows = mergeRows(c, mergeId);
                List<Map<String, String>> personRows = rows.getOrDefault("person", List.of());
                if (personRows.isEmpty()) {
                    throw new HttpResponseException(422, "this merge cannot be undone");
                }
                String name = personRows.get(0).get("NAME");
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM person WHERE sheet_id = ? AND (id = ? OR name_key = LOWER(?)) UNION ALL "
                                + "SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?) AND id <> ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, fromId);
                    ps.setString(3, name);
                    ps.setString(4, sheet);
                    ps.setString(5, name);
                    ps.setLong(6, nameAliasId == null ? -1 : nameAliasId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("the merged person's name is in use on this sheet");
                        }
                    }
                }
                if (nameAliasId != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM person_alias WHERE id = ? AND sheet_id = ? AND person_id = ?")) {
                        ps.setLong(1, nameAliasId);
                        ps.setString(2, sheet);
                        ps.setLong(3, intoId);
                        ps.executeUpdate();
                    }
                }
                for (String table : MERGE_ROW_TABLES) {
                    for (Map<String, String> row : rows.getOrDefault(table, List.of())) {
                        List<String> columns = new ArrayList<>(row.keySet());
                        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + table + " ("
                                + String.join(", ", columns) + ") VALUES ("
                                + String.join(", ", java.util.Collections.nCopies(columns.size(), "?")) + ")")) {
                            for (int i = 0; i < columns.size(); i++) {
                                ps.setString(i + 1, row.get(columns.get(i)));
                            }
                            ps.executeUpdate();
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET person_id = ?, list_order = ("
                        + "SELECT m.list_order FROM person_merge_claim m WHERE m.merge_id = ? AND m.claim_id = claim.id) "
                        + "WHERE sheet_id = ? AND person_id = ? AND id IN "
                        + "(SELECT claim_id FROM person_merge_claim WHERE merge_id = ?)")) {
                    ps.setLong(1, fromId);
                    ps.setLong(2, mergeId);
                    ps.setString(3, sheet);
                    ps.setLong(4, intoId);
                    ps.setLong(5, mergeId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE person_alias SET person_id = ? "
                        + "WHERE sheet_id = ? AND person_id = ? AND id IN "
                        + "(SELECT alias_id FROM person_merge_alias WHERE merge_id = ?)")) {
                    ps.setLong(1, fromId);
                    ps.setString(2, sheet);
                    ps.setLong(3, intoId);
                    ps.setLong(4, mergeId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE person_merge SET undone = TRUE WHERE id = ?")) {
                    ps.setLong(1, mergeId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, intoId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                c.commit();
                Audit.record("PERSON_MERGE_UNDONE sheet=" + sheet + " by=" + user + " name=" + name
                        + " from=" + into.name());
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(people(c, sheet));
        }
    }

    /** The rows a kept merge removed, by table, each in order as column to stored text. */
    private static Map<String, List<Map<String, String>>> mergeRows(Connection c, long mergeId) throws SQLException {
        Map<String, java.util.TreeMap<Integer, Map<String, String>>> byTable = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT table_name, row_no, column_name, column_value "
                + "FROM person_merge_row WHERE merge_id = ? ORDER BY table_name, row_no")) {
            ps.setLong(1, mergeId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byTable.computeIfAbsent(rs.getString(1), k -> new java.util.TreeMap<>())
                            .computeIfAbsent(rs.getInt(2), k -> new java.util.LinkedHashMap<>())
                            .put(rs.getString(3), rs.getString(4));
                }
            }
        }
        Map<String, List<Map<String, String>>> out = new java.util.HashMap<>();
        byTable.forEach((table, rows) -> out.put(table, new ArrayList<>(rows.values())));
        return out;
    }

    /** The request body of a transfer: the id of the sheet the person goes to. */
    public record TransferBody(String to) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer — a steward transfers a person to another sheet
     * (loaded empty when it never was). The person arrives there with every grade they were given (and
     * its from-date), their terms, contact and aliases, and their claims with their status, dates,
     * notes, tags, frozen figures, logs and comments; each claim that had a number takes the other
     * sheet's next number, in the order the claims were opened (by the sheet's today when each was
     * opened, then by the order they were added). Figures a statement bound are kept, and their
     * statements are carried (in order); references are not. The person leaves this sheet entirely: patron links (either way),
     * pool memberships, holds, watches and closed-period figures are dropped. Refused, writing
     * nothing: by anyone but a steward (403); this sheet's own id or none (400); a retired person
     * (422); an archived other sheet (409); a contact already on the other sheet (409). When their name
     * or an alias equals (as names are compared) the name or an alias of one person on the other sheet,
     * they are merged into that person there, exactly as a merge does (refused, 422, when that person
     * is retired; 409 when the names match more than one person there), and the other sheet's
     * PERSON_TRANSFERRED line is followed by its PERSON_MERGED line.
     * Registered untracked: it holds both sheets' rollup locks (in id order) and writes each sheet's
     * PERSON_TRANSFERRED line followed by that sheet's rollup lines once it commits. Answers everyone
     * left on this sheet.
     */
    public static void transfer(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        TransferBody body = ctx.body().isBlank() ? null : ctx.bodyAsClass(TransferBody.class);
        String to = body == null || body.to() == null ? "" : body.to().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("type the id of the sheet to transfer to");
        }
        if (to.equals(sheet)) {
            throw new BadRequestResponse("a person cannot be transferred to their own sheet");
        }
        ctx.json(moveToSheet(user, sheet, personId, to, false));
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer-undo — on the sheet a transfer brought a person
     * to, a steward undoes it on the same sheet-today they arrived: the person is transferred back to
     * the sheet they came from by exactly the transfer rules and lines, then this sheet writes
     * PERSON_TRANSFER_UNDONE followed by its rollup lines for the whole undo. Refused, writing nothing:
     * by anyone but a steward (403); a person not brought here by a transfer, or on a later day (422).
     * Registered untracked, as a transfer is. Answers everyone left on this sheet.
     */
    public static void transferUndo(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String to;
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new io.javalin.http.ForbiddenResponse("only a steward may undo a transfer");
            }
            Person p = person(c, sheet, personId);
            if (p == null) {
                throw new NotFoundResponse("no such person");
            }
            to = p.origin();
        }
        if (to == null || to.equals(sheet)) {
            throw new HttpResponseException(422, "this person was not brought here by a transfer");
        }
        ctx.json(moveToSheet(user, sheet, personId, to, true));
    }

    /** The day the person arrived on the sheet by a transfer; null for one who did not. */
    private static LocalDate arrivedOn(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT arrived_on FROM person WHERE sheet_id = ? AND id = ? AND origin_sheet IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                Date d = rs.next() ? rs.getDate(1) : null;
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /**
     * Transfers the person to the other sheet under both sheets' rollup locks, in one transaction,
     * writing the audit lines once it commits; an undo also checks the person arrived by a transfer
     * from that sheet on this sheet's today and writes PERSON_TRANSFER_UNDONE after the transfer's lines.
     */
    private static List<Person> moveToSheet(String user, String sheet, long personId, String to, boolean undo)
            throws SQLException {
        Object first = Rollup.lock(sheet.compareTo(to) < 0 ? sheet : to);
        Object second = Rollup.lock(sheet.compareTo(to) < 0 ? to : sheet);
        synchronized (first) {
            synchronized (second) {
                List<String> lines = new ArrayList<>();
                List<Person> left;
                try (Connection c = Database.dataSource().getConnection()) {
                    if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                        throw new io.javalin.http.ForbiddenResponse("only a steward may transfer people");
                    }
                    c.setAutoCommit(false);
                    try {
                        Person p = person(c, sheet, personId);
                        if (p == null) {
                            throw new NotFoundResponse("no such person");
                        }
                        Rollup.Snapshot undoBefore = null;
                        if (undo) {
                            if (!to.equals(p.origin())) {
                                throw new HttpResponseException(422, "this person was not brought here by a transfer");
                            }
                            LocalDate arrived = arrivedOn(c, sheet, personId);
                            if (arrived == null || !arrived.equals(SheetController.today(c, sheet))) {
                                throw new HttpResponseException(422, "a transfer may only be undone on the day the person arrived");
                            }
                            undoBefore = Rollup.snapshot(c, sheet);
                        }
                        if (p.retiredFrom() != null) {
                            throw new HttpResponseException(422, "a retired person cannot be transferred");
                        }
                        try (PreparedStatement ps = c.prepareStatement(
                                "MERGE INTO sheet (id, created_by, today) KEY (id) "
                                        + "SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
                            ps.setString(1, to);
                            ps.setString(2, user);
                            ps.setDate(3, Date.valueOf(LocalDate.now()));
                            ps.setString(4, to);
                            ps.executeUpdate();
                        }
                        if (SheetController.archived(c, to)) {
                            throw new ConflictResponse("the other sheet is archived: it may not be changed");
                        }
                        Person into = matchOn(c, to, p);
                        if (into == null) {
                            requireFreeOn(c, to, p);
                        } else if (into.retiredFrom() != null) {
                            throw new HttpResponseException(422, "a retired person cannot be merged");
                        }
                        List<String> names = new ArrayList<>();
                        names.add(p.name());
                        names.addAll(p.aliases());
                        requireFreeInTree(c, to, names, personId); // the person leaves this sheet
                        Rollup.Snapshot fromBefore = Rollup.snapshot(c, sheet);
                        Rollup.Snapshot toBefore = Rollup.snapshot(c, to);
                        long arrived = copyPerson(c, sheet, to, p, into != null);
                        removePerson(c, sheet, personId);
                        lines.add("PERSON_TRANSFERRED sheet=" + sheet + " by=" + user + " name=" + p.name() + " to=" + to);
                        lines.addAll(Rollup.lines(sheet, user, fromBefore, Rollup.snapshot(c, sheet)));
                        lines.add("PERSON_TRANSFERRED sheet=" + to + " by=" + user + " name=" + p.name() + " from=" + sheet);
                        if (into != null) {
                            mergeArrived(c, to, arrived, p.name(), into.id());
                            lines.add("PERSON_MERGED sheet=" + to + " by=" + user + " from=" + p.name()
                                    + " into=" + into.name());
                        }
                        lines.addAll(Rollup.lines(to, user, toBefore, Rollup.snapshot(c, to)));
                        if (undo) {
                            lines.add("PERSON_TRANSFER_UNDONE sheet=" + sheet + " by=" + user + " name=" + p.name()
                                    + " to=" + to);
                            lines.addAll(Rollup.lines(sheet, user, undoBefore, Rollup.snapshot(c, sheet)));
                        }
                        left = people(c, sheet);
                        c.commit();
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
                lines.forEach(Audit::record);
                return left;
            }
        }
    }

    /** Refuses (409) a transfer when the person's name, an alias or their contact is already on the other sheet. */
    private static void requireFreeOn(Connection c, String to, Person p) throws SQLException {
        List<String> names = new ArrayList<>();
        names.add(p.name());
        names.addAll(p.aliases());
        for (String name : names) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, to);
                ps.setString(2, name.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("the name " + name + " is already in use on the other sheet");
                    }
                }
            }
            if (aliasTaken(c, to, name)) {
                throw new ConflictResponse("the name " + name + " is already in use on the other sheet as an alias");
            }
        }
        requireUniqueContact(c, to, p.contact(), null);
    }

    /**
     * The person on the other sheet whose name or an alias equals, as names are compared, the
     * person's name or one of their aliases; null when none. Refused (409) when they match more than
     * one person there.
     */
    private static Person matchOn(Connection c, String to, Person p) throws SQLException {
        List<String> names = new ArrayList<>();
        names.add(p.name());
        names.addAll(p.aliases());
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>();
        for (String name : names) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?) "
                            + "UNION SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
                ps.setString(1, to);
                ps.setString(2, name.trim());
                ps.setString(3, to);
                ps.setString(4, name.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                    }
                }
            }
        }
        if (ids.size() > 1) {
            throw new ConflictResponse("the person's names are in use by more than one person on the other sheet");
        }
        return ids.isEmpty() ? null : person(c, to, ids.iterator().next());
    }

    /**
     * Merges the person who just arrived on the sheet into the one already there of the same name or
     * alias, exactly as a merge does: their claims after the other's (each keeping any bound figure),
     * their statements and plans moved to the other, their aliases and name joined to the other's; they
     * arrive with no holds, watchers, patrons or pools, so there are none of those to move.
     */
    private static void mergeArrived(Connection c, String sheet, long arrivedId, String name, long intoId)
            throws SQLException {
        moveClaims(c, sheet, arrivedId, intoId);
        PlanController.movePlans(c, sheet, arrivedId, intoId);
        moveStatements(c, sheet, arrivedId, intoId);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_alias SET person_id = ? WHERE sheet_id = ? AND person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setLong(3, arrivedId);
            ps.executeUpdate();
        }
        for (String sql : List.of(
                "DELETE FROM person_grade WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_terms WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person WHERE sheet_id = ? AND id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, sheet);
                ps.setLong(2, arrivedId);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setString(3, name);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
    }

    /**
     * Writes the person, their grades, aliases and claims (with logs, comments and new numbers) onto the
     * other sheet, answering their id there. One who is to be merged there arrives under a placeholder
     * name and without a contact, so as not to clash with the person they merge into.
     */
    private static long copyPerson(Connection c, String sheet, String to, Person p, boolean merging)
            throws SQLException {
        long newId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, grade, terms, contact, origin_sheet, tags) "
                        + "SELECT ?, COALESCE(?, name), grade, terms, CASE WHEN ? THEN NULL ELSE contact END, ?, tags "
                        + "FROM person WHERE id = ? AND sheet_id = ?",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, to);
            ps.setString(2, merging ? "merging-" + java.util.UUID.randomUUID() : null);
            ps.setBoolean(3, merging);
            ps.setString(4, sheet);
            ps.setLong(5, p.id());
            ps.setString(6, sheet);
            executeUnique(ps);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
        }
        if (!merging) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET arrived_on = ? WHERE sheet_id = ? AND id = ?")) {
                ps.setDate(1, Date.valueOf(SheetController.today(c, to)));
                ps.setString(2, to);
                ps.setLong(3, newId);
                ps.executeUpdate();
            }
        }
        ClaimController.recordTags(c, to, p.tags());
        for (String sql : List.of(
                "INSERT INTO person_grade (sheet_id, person_id, grade, from_date) "
                        + "SELECT ?, ?, grade, from_date FROM person_grade WHERE sheet_id = ? AND person_id = ? ORDER BY id",
                "INSERT INTO person_terms (sheet_id, person_id, from_date, terms) "
                        + "SELECT ?, ?, from_date, terms FROM person_terms WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, to);
                ps.setLong(2, newId);
                ps.setString(3, sheet);
                ps.setLong(4, p.id());
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) "
                        + "SELECT ?, ?, alias FROM person_alias WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, to);
            ps.setLong(2, newId);
            ps.setString(3, sheet);
            ps.setLong(4, p.id());
            ps.executeUpdate();
        }
        // Their statements, in order, so their last stays their last there.
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO statement (sheet_id, person_id, due_total, claim_count, statement_date, taken_by, seq) "
                        + "SELECT ?, ?, due_total, claim_count, statement_date, taken_by, seq FROM statement "
                        + "WHERE sheet_id = ? AND person_id = ? ORDER BY seq, id")) {
            ps.setString(1, to);
            ps.setLong(2, newId);
            ps.setString(3, sheet);
            ps.setLong(4, p.id());
            ps.executeUpdate();
        }
        // The claims, in the order they are listed (oldest first), so they keep their order there.
        List<Long> claimIds = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_order, id")) {
            ps.setString(1, sheet);
            ps.setLong(2, p.id());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claimIds.add(rs.getLong(1));
                }
            }
        }
        Map<Long, Long> newIds = new java.util.HashMap<>();
        for (long claimId : claimIds) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, settled_due, opened_by, "
                            + "due_by, due_by_set, deferred_until, proofs, photo_proofs, late_entry, reminded_on, escalated, review_on, pending_on, waived, held, tags, void_reason, edited_by, terms, "
                            + "stated, stated_due) "
                            + "SELECT ?, ?, amount, claim_date, note, status, settled_due, opened_by, "
                            + "due_by, due_by_set, deferred_until, proofs, photo_proofs, late_entry, reminded_on, escalated, review_on, pending_on, waived, held, tags, void_reason, edited_by, terms, "
                            + "stated, stated_due "
                            + "FROM claim WHERE id = ? AND sheet_id = ?",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, to);
                ps.setLong(2, newId);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    newIds.put(claimId, keys.getLong(1));
                }
            }
            for (String sql : List.of(
                    "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, log_date, due) "
                            + "SELECT ?, ?, status, by_user, log_date, due FROM claim_log "
                            + "WHERE sheet_id = ? AND claim_id = ? ORDER BY id",
                    "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text) "
                            + "SELECT ?, ?, by_user, comment_date, text FROM claim_comment "
                            + "WHERE sheet_id = ? AND claim_id = ? ORDER BY id",
                    "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit_amount) "
                            + "SELECT ?, ?, label, qty, unit_amount FROM claim_line "
                            + "WHERE sheet_id = ? AND claim_id = ? ORDER BY id")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, to);
                    ps.setLong(2, newIds.get(claimId));
                    ps.setString(3, sheet);
                    ps.setLong(4, claimId);
                    ps.executeUpdate();
                }
            }
        }
        for (ClaimController.Claim claim : p.claims()) {
            ClaimController.recordTags(c, to, claim.tags());
        }
        // Each claim that had a number takes the other sheet's next, in the order the claims were opened.
        Map<String, String> numbers = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.id, k.claim_number, k.due_by FROM claim k WHERE k.sheet_id = ? AND k.person_id = ? "
                        + "AND k.claim_number IS NOT NULL ORDER BY COALESCE((SELECT MIN(l.log_date) FROM claim_log l "
                        + "WHERE l.sheet_id = k.sheet_id AND l.claim_id = k.id AND l.status = 'OPEN'), k.claim_date), k.id")) {
            ps.setString(1, sheet);
            ps.setLong(2, p.id());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long claimId = rs.getLong(1);
                    String number = ClaimController.nextNumber(c, to, rs.getDate(3).toLocalDate());
                    numbers.put(rs.getString(2), number);
                    try (PreparedStatement up = c.prepareStatement(
                            "UPDATE claim SET claim_number = ? WHERE id = ? AND sheet_id = ?")) {
                        up.setString(1, number);
                        up.setLong(2, newIds.get(claimId));
                        up.setString(3, to);
                        up.executeUpdate();
                    }
                }
            }
        }
        // A correction, or a claim split from another, names its claim by its number there.
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, corrects, split_from FROM claim WHERE sheet_id = ? AND person_id = ? "
                        + "AND (corrects IS NOT NULL OR split_from IS NOT NULL)")) {
            ps.setString(1, sheet);
            ps.setLong(2, p.id());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try (PreparedStatement up = c.prepareStatement(
                            "UPDATE claim SET corrects = ?, split_from = ? WHERE id = ? AND sheet_id = ?")) {
                        up.setString(1, rs.getString(2) == null ? null : numbers.get(rs.getString(2)));
                        up.setString(2, rs.getString(3) == null ? null : numbers.get(rs.getString(3)));
                        up.setLong(3, newIds.get(rs.getLong(1)));
                        up.setString(4, to);
                        up.executeUpdate();
                    }
                }
            }
        }
        return newId;
    }

    /** Removes the person and everything of theirs from the sheet. */
    private static void removePerson(Connection c, String sheet, long personId) throws SQLException {
        PlanController.removePlans(c, sheet, personId);
        CrewController.removePerson(c, sheet, personId);
        for (String sql : List.of(
                "DELETE FROM claim_log WHERE sheet_id = ? AND claim_id IN (SELECT id FROM claim WHERE person_id = ?)",
                "DELETE FROM claim_comment WHERE sheet_id = ? AND claim_id IN (SELECT id FROM claim WHERE person_id = ?)",
                "DELETE FROM claim_line WHERE sheet_id = ? AND claim_id IN (SELECT id FROM claim WHERE person_id = ?)",
                "DELETE FROM claim WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM statement WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_hold WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_snapshot WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_retirement WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_grade WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_terms WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_alias WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM pool_member WHERE sheet_id = ? AND person_id = ?",
                "DELETE FROM person_patron WHERE sheet_id = ? AND ? IN (person_id, patron_id)",
                "DELETE FROM period_person_total WHERE period_id IN (SELECT id FROM period WHERE sheet_id = ?) AND person_id = ?",
                "DELETE FROM period_opening WHERE period_id IN (SELECT id FROM period WHERE sheet_id = ?) AND person_id = ?",
                "DELETE FROM person WHERE sheet_id = ? AND id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.executeUpdate();
            }
        }
    }

    /** Moves the merged person's claims, in the order they were added, after the other's. */
    private static void moveClaims(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_order, id")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, "
                        + "list_order = NEXT VALUE FOR claim_list_order_seq WHERE id = ? AND sheet_id = ?")) {
            for (long id : ids) {
                ps.setLong(1, intoId);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
        }
    }

    /**
     * The merged person's statements become the other's, so the other's count is their own plus the
     * merged person's. When the other has statements of their own, the moved ones are placed before
     * them (a lower seq), so the other's last statement stays theirs; else the merged person's last
     * becomes the other's last.
     */
    private static void moveStatements(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        Long minSeq = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT MIN(seq) FROM statement WHERE sheet_id = ? AND person_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    long v = rs.getLong(1);
                    minSeq = rs.wasNull() ? null : v;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(minSeq == null
                ? "UPDATE statement SET person_id = ? WHERE sheet_id = ? AND person_id = ?"
                : "UPDATE statement SET person_id = ?, seq = ? WHERE sheet_id = ? AND person_id = ?")) {
            int i = 1;
            ps.setLong(i++, intoId);
            if (minSeq != null) {
                ps.setLong(i++, minSeq - 1);
            }
            ps.setString(i++, sheet);
            ps.setLong(i, fromId);
            ps.executeUpdate();
        }
    }

    /** The merged person's aliases, then their name, become the other's aliases. */
    private static void moveAliases(Connection c, String sheet, Person from, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_alias SET person_id = ? WHERE sheet_id = ? AND person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setLong(3, from.id());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setString(3, from.name());
            ps.executeUpdate();
        }
    }

    /**
     * The merged person's patrons are added to the other's (not the other themselves, no repeats);
     * anyone naming the merged person as patron names the other instead (no repeats).
     */
    private static void movePatrons(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        Map<Long, List<Long>> patrons = patronsByPerson(c, sheet);
        // Anyone naming the merged person names the other instead, keeping their place in the order.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_patron SET patron_id = ? WHERE sheet_id = ? AND patron_id = ? AND person_id = ?")) {
            for (Map.Entry<Long, List<Long>> e : patrons.entrySet()) {
                long person = e.getKey();
                if (person != fromId && person != intoId && e.getValue().contains(fromId)
                        && !e.getValue().contains(intoId)) {
                    ps.setLong(1, intoId);
                    ps.setString(2, sheet);
                    ps.setLong(3, fromId);
                    ps.setLong(4, person);
                    ps.executeUpdate();
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_patron WHERE sheet_id = ? AND (person_id = ? OR patron_id = ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            ps.setLong(3, fromId);
            ps.executeUpdate();
        }
        // The merged person's patrons are named after the other's own, in their order.
        List<Long> into = patrons.getOrDefault(intoId, List.of());
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
            for (long patron : patrons.getOrDefault(fromId, List.of())) {
                if (patron == intoId || patron == fromId || into.contains(patron)) {
                    continue;
                }
                ps.setString(1, sheet);
                ps.setLong(2, intoId);
                ps.setLong(3, patron);
                ps.executeUpdate();
            }
        }
    }

    /** The merged person's pool memberships move to the other, shares added where already a member. */
    private static void movePools(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        List<long[]> memberships = new ArrayList<>();
        List<java.math.BigDecimal> shares = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, pool_id, share FROM pool_member WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    memberships.add(new long[] {rs.getLong(1), rs.getLong(2)});
                    shares.add(rs.getBigDecimal(3));
                }
            }
        }
        for (int i = 0; i < memberships.size(); i++) {
            long memberId = memberships.get(i)[0];
            long poolId = memberships.get(i)[1];
            Long existing = null;
            java.math.BigDecimal existingShare = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, share FROM pool_member WHERE pool_id = ? AND person_id = ?")) {
                ps.setLong(1, poolId);
                ps.setLong(2, intoId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        existing = rs.getLong(1);
                        existingShare = rs.getBigDecimal(2);
                    }
                }
            }
            if (existing == null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE pool_member SET person_id = ? WHERE id = ?")) {
                    ps.setLong(1, intoId);
                    ps.setLong(2, memberId);
                    ps.executeUpdate();
                }
                continue;
            }
            java.math.BigDecimal sum = existingShare.add(shares.get(i));
            if (sum.compareTo(new java.math.BigDecimal("100")) > 0) {
                throw new ConflictResponse("the pool shares would add up to more than 100");
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE pool_member SET share = ? WHERE id = ?")) {
                ps.setBigDecimal(1, sum);
                ps.setLong(2, existing);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM pool_member WHERE id = ?")) {
                ps.setLong(1, memberId);
                ps.executeUpdate();
            }
        }
    }

    /** A closed period's total and carried figure for the merged person are added to the other's. */
    private static void movePeriodTotals(Connection c, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO period_person_total t USING (SELECT period_id, total, carried FROM period_person_total "
                        + "WHERE person_id = ?) s ON t.period_id = s.period_id AND t.person_id = ? "
                        + "WHEN MATCHED THEN UPDATE SET t.total = t.total + s.total, t.carried = t.carried + s.carried "
                        + "WHEN NOT MATCHED THEN INSERT (period_id, person_id, total, carried) VALUES (s.period_id, ?, s.total, s.carried)")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE person_id = ?")) {
            ps.setLong(1, fromId);
            ps.executeUpdate();
        }
        // Opening balances for the merged person are added to the other's.
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO period_opening t USING (SELECT period_id, amount FROM period_opening "
                        + "WHERE person_id = ?) s ON t.period_id = s.period_id AND t.person_id = ? "
                        + "WHEN MATCHED THEN UPDATE SET t.amount = t.amount + s.amount "
                        + "WHEN NOT MATCHED THEN INSERT (period_id, person_id, amount) VALUES (s.period_id, ?, s.amount)")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_opening WHERE person_id = ?")) {
            ps.setLong(1, fromId);
            ps.executeUpdate();
        }
    }

    /** Runs an insert or update, turning a clash on the unique name index into a refusal. */
    static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) { // unique index violation: a concurrent same name or contact
                throw new ConflictResponse(e.getMessage() != null && e.getMessage().toUpperCase().contains("PERSON_SHEET_CONTACT")
                        ? CONTACT_IN_USE : "the name is already in use on this sheet");
            }
            throw e;
        }
    }

    /**
     * The other sheets of the sheet's tree, among those that exist: its ancestors (its parent, their
     * parent and so on) and its descendants (its children, their children and so on). Never the sheet
     * itself; a loop of parents stops where it comes back round.
     */
    static java.util.Set<String> treeSheets(Connection c, String sheet) throws SQLException {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        String at = sheet;
        while (true) {
            at = SettingsController.parent(c, at);
            if (at == null || at.equals(sheet) || !out.add(at)) {
                break;
            }
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add(sheet);
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(sheet);
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ? ORDER BY id")) {
            while (!queue.isEmpty()) {
                ps.setString(1, queue.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (seen.add(child)) {
                            queue.add(child);
                            out.add(child);
                        }
                    }
                }
            }
        }
        out.remove(sheet);
        out.removeIf(id -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return !rs.next();
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });
        return out;
    }

    /**
     * Every name and alias on the other sheets of the sheet's tree, in the form names are compared
     * (trimmed, lower-cased); a person of {@code exceptPersonId} (or none, when null) is left out.
     */
    static java.util.Set<String> treeKeys(Connection c, String sheet, Long exceptPersonId) throws SQLException {
        java.util.Set<String> keys = new java.util.HashSet<>();
        long except = exceptPersonId == null ? -1 : exceptPersonId;
        for (String other : treeSheets(c, sheet)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name_key FROM person WHERE sheet_id = ? AND id <> ? "
                            + "UNION ALL SELECT alias_key FROM person_alias WHERE sheet_id = ? AND person_id <> ?")) {
                ps.setString(1, other);
                ps.setLong(2, except);
                ps.setString(3, other);
                ps.setLong(4, except);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        keys.add(rs.getString(1).trim());
                    }
                }
            }
        }
        return keys;
    }

    private static String key(String name) {
        return name.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** Whether the name or one of the aliases is among the tree's names and aliases. */
    static boolean clashes(java.util.Set<String> tree, String name, List<String> aliases) {
        if (tree.contains(key(name))) {
            return true;
        }
        for (String alias : aliases) {
            if (tree.contains(key(alias))) {
                return true;
            }
        }
        return false;
    }

    /** Refuses (409) any of the names already a name or alias on another sheet of the sheet's tree. */
    static void requireFreeInTree(Connection c, String sheet, List<String> names, Long exceptPersonId)
            throws SQLException {
        java.util.Set<String> tree = treeKeys(c, sheet, exceptPersonId);
        for (String name : names) {
            if (tree.contains(key(name))) {
                throw new ConflictResponse("the name " + name.trim() + " is already in use on a sheet of this sheet's tree");
            }
        }
    }

    /** Each person's snapshot lines, oldest first: the day being left, then their due-total on it. */
    static Map<Long, List<String>> snapshotsByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, snapshot_date, due_total FROM person_snapshot WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(rs.getDate(2).toLocalDate() + " " + rs.getString(3));
                }
            }
        }
        return out;
    }

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsByPerson(c, sheet);
        Map<Long, StatementController.Summary> statements = StatementController.summaries(c, sheet);
        Map<Long, List<Long>> patrons = patronsByPerson(c, sheet);
        Map<Long, List<GradeFrom>> grades = gradesByPerson(c, sheet);
        Map<Long, List<Hold>> holds = holdsByPerson(c, sheet);
        Map<Long, List<String>> watchers = watchersByPerson(c, sheet);
        Map<Long, List<String>> aliases = aliasesByPerson(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        java.util.Set<String> tree = treeKeys(c, sheet, null);
        Map<Long, List<Retirement>> retirements = retirementsByPerson(c, sheet);
        Map<Long, List<String>> snapshots = snapshotsByPerson(c, sheet);
        Map<Long, NavigableMap<LocalDate, Integer>> datedTerms = datedTermsByPerson(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version, retired_from, terms, contact, origin_sheet, tags, flag_reason, flag_until, approver FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    out.add(new Person(id, rs.getString(2), grades.getOrDefault(id, List.of()), today, rs.getLong(4),
                            claims.getOrDefault(id, List.of()),
                            statements.getOrDefault(id, StatementController.Summary.NONE),
                            dateText(rs.getDate(5)), holds.getOrDefault(id, List.of()), patrons.getOrDefault(id, List.of()),
                            watchers.getOrDefault(id, List.of()),
                            termsOn(datedTerms.get(id), rs.getObject(6, Integer.class), today), rs.getString(7),
                            aliases.getOrDefault(id, List.of()),
                            clashes(tree, rs.getString(2), aliases.getOrDefault(id, List.of())), rs.getString(8),
                            retirements.getOrDefault(id, List.of()), rs.getString(9),
                            snapshots.getOrDefault(id, List.of()), rs.getString(10), dateText(rs.getDate(11)), rs.getString(12)));
                }
            }
        }
        return out;
    }
}
