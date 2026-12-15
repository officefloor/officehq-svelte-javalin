package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The people on a sheet: each has a name (required) and a grade (one of the sheet's grades). */
public final class PersonController {


    private PersonController() {
    }

    /** A past retirement: retired from {@code from}, unretired on {@code to}. */
    record Retirement(String from, String to) {
    }

    /** A person as the screen shows them, with a summary of their statements; {@code retiredFrom} is
     *  the date they are retired from, null when they are not retired; {@code held} whether they have
     *  any hold; {@code terms} their own terms in days, null when they have none; {@code holds} their holds, in the order they were added (their OPEN claims dated within one
     *  count in no live total, unless a statement binds them). */
    record Person(long id, String name, String grade, int version, StatementController.Summary statements,
            String retiredFrom, boolean held, List<Long> patrons, List<Grades.Shown> grades, List<Holds.Shown> holds,
            boolean watched, String terms, String contact, List<String> aliases, boolean clashing, String origin,
            List<Retirement> retirements, String tags, List<String> snapshots, String flag, String approver, List<String> timeline) {
        Person(long id, String name, String grade, int version, StatementController.Summary statements,
                String retiredFrom, boolean held, List<Long> patrons, List<Grades.Shown> grades, List<Holds.Shown> holds) {
            this(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, false, null, null, List.of(), false, null, List.of(), null, List.of(), "", "", List.of());
        }

        /** The person with the sheet they were transferred from ({@code null}: none). */
        Person withOrigin(String o) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, aliases, clashing, o, retirements, tags, snapshots, flag, approver, timeline);
        }

        /** The person with their aliases, sorted as names are compared. */
        Person withAliases(List<String> a) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, a, clashing, origin, retirements, tags, snapshots, flag, approver, timeline);
        }

        /** The person flagged as clashing: their name or an alias is used on another sheet of their sheet's tree. */
        Person withClashing(boolean x) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, aliases, x, origin, retirements, tags, snapshots, flag, approver, timeline);
        }

        Person withWatched(boolean w) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, w, terms, contact, aliases, clashing, origin, retirements, tags, snapshots, flag, approver, timeline);
        }

        /** The person with their contact ({@code null}: none). */
        Person withContact(String k) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, k, aliases, clashing, origin, retirements, tags, snapshots, flag, approver, timeline);
        }

        /** The person with their own terms in days ({@code null}: none). */
        Person withTerms(Integer t) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched,
                    t == null ? null : String.valueOf(t), contact, aliases, clashing, origin, retirements, tags, snapshots, flag, approver, timeline);
        }

        /** The person with their tags, sorted and comma separated ("" for none). */
        Person withTags(String t) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, aliases, clashing, origin, retirements, t == null ? "" : t, snapshots, flag, approver, timeline);
        }

        /** The person with their past retirements, oldest first. */
        Person withRetirements(List<Retirement> r) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, aliases, clashing, origin, r, tags, snapshots, flag, approver, timeline);
        }

        /** The person with their snapshot lines, oldest first: the day being left and their due-total then. */
        Person withSnapshots(List<String> l) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, aliases, clashing, origin, retirements, tags, l, flag, approver, timeline);
        }

        /** The person with the reason of their flag in force by the sheet's today ("" for none). */
        Person withFlag(String f) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, aliases, clashing, origin, retirements, tags, snapshots, f == null ? "" : f, approver, timeline);
        }

        /** The person with the user who may approve or reject their PENDING claims ("" for none). */
        Person withApprover(String a) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, aliases, clashing, origin, retirements, tags, snapshots, flag, a == null ? "" : a, timeline);
        }

        /** The person with their timeline lines: one per dated thing about them, in date order. */
        Person withTimeline(List<String> t) {
            return new Person(id, name, grade, version, statements, retiredFrom, held, patrons, grades, holds, watched, terms, contact, aliases, clashing, origin, retirements, tags, snapshots, flag, approver, t);
        }

        Person(long id, String name, String grade, int version, StatementController.Summary statements,
                String retiredFrom, Holds holds, List<Long> patrons, List<Grades.Shown> grades) {
            this(id, name, grade, version, statements, retiredFrom, holds.any(), patrons, grades, holds.shown());
        }
    }

    record Watch(String sheet, String user, Boolean on) {
    }

    record Move(String sheet, String user, String direction) {
    }

    record AddPatron(String sheet, String user, Long patron) {
    }

    /** {@code from} blank is the sheet's today; {@code to} blank is open-ended. */
    record Hold(String sheet, String user, String from, String to) {
    }

    record Retire(String sheet, String user, String date) {
    }

    /** {@code gradeFrom} (an edit only): the date the grade is recorded from; blank is the sheet's today. */
    /** {@code contact}: trimmed and lower-cased; blank is none. */
    /** {@code termsFrom}: the date the terms are recorded from; blank records them from the beginning of time. */
    record SavePerson(String sheet, String user, String name, String grade, Integer version, String gradeFrom, String terms,
            String contact, String tags, String termsFrom) {
        /** The date the terms are recorded from; null for the beginning of time. */
        LocalDate termsFromDate() {
            return termsFrom == null || termsFrom.isEmpty() ? null : LocalDate.parse(termsFrom);
        }

        /** The person's own terms in days; null when the form left them blank. */
        Integer termsDays() {
            return terms == null || terms.isEmpty() ? null : Integer.valueOf(terms);
        }

        /** The person's contact; null when the form left it blank. */
        String contactOrNull() {
            return contact == null || contact.isEmpty() ? null : contact;
        }
    }

    /** GET /api/sheets/{sheet}/people?user=<user> -> [{id, name, grade, version, statements: {count, dueTotal, date}, ..., grades, watched}]
     *  in the order they were added; {@code grade} is the grade in force on the sheet's today; {@code watched}
     *  whether the user (the query's {@code user}) watches them. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        LocalDate today;
        try (Connection c = Database.dataSource().getConnection()) {
            today = Rollup.Late.of(c, sheet).today();
        }
        List<Person> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, grade, version, retired_from, terms, contact, origin_sheet, tags, flag_reason, flag_until, approver FROM person WHERE sheet_id = ? ORDER BY list_position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date retired = rs.getDate(5);
                    people.add(new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), null,
                            retired == null ? null : retired.toLocalDate().toString(), Holds.NONE, null, null)
                            .withTerms(rs.getObject(6, Integer.class)).withContact(rs.getString(7)).withOrigin(rs.getString(8)).withTags(rs.getString(9))
                            .withFlag(flagShown(rs.getString(10), rs.getDate(11), today)).withApprover(rs.getString(12)));
                }
            }
        }
        List<Person> shown = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            Map<Long, Grades> grades = Grades.ofSheet(c, sheet);
            Map<Long, java.util.TreeMap<LocalDate, Integer>> datedTerms = datedTermsOfSheet(c, sheet);
            Map<Long, Holds> holds = Holds.ofSheet(c, sheet);
            Set<Long> watched = Watches.byUser(c, sheet, ctx.queryParam("user"));
            Map<Long, List<String>> aliases = aliasesOfSheet(c, sheet);
            Map<Long, List<Retirement>> retirements = retirementsOfSheet(c, sheet);
            Map<Long, List<String>> snapshots = snapshotsOfSheet(c, sheet);
            Map<Long, List<String>> timelines = timelinesOfSheet(c, sheet);
            Set<String> inTree = keysInTree(c, sheet, null);
            for (Person p : people) {
                List<String> own = aliases.getOrDefault(p.id(), List.of());
                Grades g = grades.getOrDefault(p.id(), new Grades(p.grade(), List.of()));
                shown.add(new Person(p.id(), p.name(), g.on(today), p.version(), StatementController.summary(sheet, p.id()),
                        p.retiredFrom(), holds.getOrDefault(p.id(), Holds.NONE), patrons(c, p.id()), g.shown())
                        .withWatched(watched.contains(p.id())).withTerms(termsOn(p.terms() == null ? null : Integer.valueOf(p.terms()),
                                datedTerms.get(p.id()), today))
                        .withContact(p.contact()).withAliases(own).withClashing(clashes(inTree, p.name(), own)).withOrigin(p.origin())
                        .withRetirements(retirements.getOrDefault(p.id(), List.of())).withTags(p.tags())
                        .withSnapshots(snapshots.getOrDefault(p.id(), List.of())).withFlag(p.flag()).withApprover(p.approver())
                        .withTimeline(timelines.getOrDefault(p.id(), List.of())));
            }
        }
        ctx.json(shown);
    }

    /** POST /api/people {sheet, user, name, grade} -> {id, name, grade}. */
    public static void add(Context ctx) throws SQLException {
        SavePerson body = valid(ctx.bodyAsClass(SavePerson.class));
        SheetController.today(body.sheet()); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, body.sheet());
            GradeController.refuseRetired(c, body.sheet(), body.grade());
            refuseNameInUse(c, body, null);
            if (usedInTree(c, body.sheet(), body.name(), null)) {
                throw new ConflictResponse(NAME_IN_TREE);
            }
            refuseContactInUse(c, body, null);
            try {
                long id = insert(c, body);
                rollup.audit(c, body.sheet(), body.user());
                c.commit();
                ctx.json(new Person(id, body.name(), body.grade(), 0, new StatementController.Summary(0, null, null), null, Holds.NONE, List.of(),
                        List.of(new Grades.Shown(body.grade(), null))).withTerms(termsOn(c, id, body.sheet(), Rollup.Late.of(c, body.sheet()).today())).withContact(body.contactOrNull()).withTags(body.tags()));
            } catch (SQLException e) {
                throw nameInUseOr(e);
            }
        }
    }

    /** Store a new person the checks have passed, and record PERSON_ADDED; returns their id. */
    private static long insert(Connection c, SavePerson body) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade, terms, added_on, contact, tags) VALUES (?, ?, ?, ?, (SELECT s.today FROM sheet s WHERE s.id = ?), ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, body.sheet());
            ps.setString(2, body.name());
            ps.setString(3, body.grade());
            ps.setObject(4, body.termsDays(), java.sql.Types.INTEGER);
            ps.setString(5, body.sheet());
            ps.setString(6, body.contactOrNull());
            ps.setString(7, body.tags() == null || body.tags().isEmpty() ? null : body.tags());
            ps.executeUpdate();
            ClaimController.useTags(c, body.sheet(), body.tags());
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            Integer shownTerms = body.termsDays();
            if (body.termsFromDate() != null) {
                // terms dated from a day are recorded from it; before it the person has none of their own
                try (PreparedStatement up = c.prepareStatement("UPDATE person SET terms = NULL WHERE id = ?")) {
                    up.setLong(1, id);
                    up.executeUpdate();
                }
                recordTerms(c, id, body.termsFromDate(), body.termsDays());
                shownTerms = termsOn(c, id, body.sheet(), Rollup.Late.of(c, body.sheet()).today());
            }
            audit("PERSON_ADDED", body, body.grade(), (shownTerms == null ? "" : " terms=" + shownTerms)
                    + (body.contactOrNull() == null ? "" : " contact=" + body.contactOrNull()));
            return id;
        }
    }

    record ImportPeople(String sheet, String user, String text) {
    }

    /**
     * POST /api/people/import {sheet, user, text} -> {added, updated}. Each non-blank line is
     * name,grade[,terms[,contact]]; a blank grade is the sheet's default grade. Every line is checked first with the person form's rules (and a name or
     * contact repeated within the paste, or two lines naming the same person, is refused); when any fails
     * nothing is stored. Otherwise, in order, a line whose name is (as names are compared) the name or an
     * alias of someone on the sheet updates them as a save of the person form would: the grade recorded from
     * the sheet's today, the terms and contact set when the line gives them, audited PERSON_EDITED. Any
     * other line is added as the form would.
     */
    public static void importPeople(Context ctx) throws SQLException {
        ImportPeople body = ctx.bodyAsClass(ImportPeople.class);
        String text = body.text() == null ? "" : body.text();
        List<SavePerson> people = new ArrayList<>();
        List<Integer> lineNos = new ArrayList<>();
        Set<String> names = new java.util.HashSet<>();
        Set<String> contacts = new java.util.HashSet<>();
        String[] lines = text.split("\\r?\\n", -1);
        String defaultGrade = null; // the sheet's default grade, read for the first line with a blank grade
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("Line " + (i + 1) + ": expected name,grade[,terms[,contact]]");
            }
            if (f[1].isBlank()) {
                if (defaultGrade == null) {
                    try (Connection c = Database.dataSource().getConnection()) {
                        defaultGrade = SettingsController.defaultGrade(c, trimmed(body.sheet()));
                    }
                }
                f[1] = defaultGrade;
            }
            SavePerson p;
            try {
                p = valid(new SavePerson(body.sheet(), body.user(), f[0], f[1], null, null,
                        f.length > 2 ? f[2] : "", f.length > 3 ? f[3] : "", null, null));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("Line " + (i + 1) + ": " + e.getMessage());
            }
            if (!names.add(key(p.name()))) {
                throw new BadRequestResponse("Line " + (i + 1) + ": that name is repeated in the paste");
            }
            if (p.contactOrNull() != null && !contacts.add(p.contactOrNull())) {
                throw new BadRequestResponse("Line " + (i + 1) + ": that contact is repeated in the paste");
            }
            people.add(p);
            lineNos.add(i + 1);
        }
        if (people.isEmpty()) {
            throw new BadRequestResponse("Paste at least one person");
        }
        String sheet = people.get(0).sheet();
        String user = people.get(0).user();
        SheetController.today(sheet); // the sheet must exist
        int added = 0;
        int updated = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // takes the sheet's lock
                LocalDate today = SheetController.today(sheet); // read under the sheet's lock
                // each line's match on the sheet (null: a new person), checked before anything is written
                List<Long> matches = new ArrayList<>();
                Set<Long> seen = new java.util.HashSet<>();
                for (int i = 0; i < people.size(); i++) {
                    SavePerson p = people.get(i);
                    Long id = findByNameOrAlias(c, sheet, p.name());
                    if (id == null) {
                        GradeController.refuseRetired(c, sheet, p.grade());
                        refuseNameInUse(c, p, null);
                        if (usedInTree(c, sheet, p.name(), null)) {
                            throw new ConflictResponse(NAME_IN_TREE);
                        }
                        refuseContactInUse(c, p, null);
                    } else {
                        if (!seen.add(id)) {
                            throw new BadRequestResponse("Line " + lineNos.get(i) + ": that person is repeated in the paste");
                        }
                        String stored = nameOf(c, id, sheet);
                        if (clashes(keysInTree(c, sheet, null), stored, aliasesOf(c, id))) {
                            throw new ConflictResponse(NAME_IN_TREE);
                        }
                        refuseContactInUse(c, p, id);
                        GradeController.refuseChoice(c, sheet, id, p.grade(), null, today);
                    }
                    matches.add(id);
                }
                for (int i = 0; i < people.size(); i++) {
                    SavePerson p = people.get(i);
                    Long id = matches.get(i);
                    Rollup rollup = Rollup.of(c, sheet);
                    if (id == null) {
                        insert(c, p);
                        added++;
                    } else {
                        importEdit(c, id, p, today);
                        updated++;
                    }
                    rollup.audit(c, sheet, user);
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw nameInUseOr(e);
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("added", added, "updated", updated));
    }

    /**
     * Update the person {@code id} from an import line as a save of the person form would: their name kept,
     * the line's grade recorded from today (nothing when it is already their grade today), their terms and
     * contact set when the line gives them; audited PERSON_EDITED with the terms and contact when changed.
     */
    private static void importEdit(Connection c, long id, SavePerson line, LocalDate today) throws SQLException {
        String sheet = line.sheet();
        String name = nameOf(c, id, sheet);
        Integer termsBefore = termsOf(c, id, sheet);
        String contactBefore = contactOf(c, id, sheet);
        Integer terms = line.termsDays() != null ? line.termsDays() : termsBefore;
        String contact = line.contactOrNull() != null ? line.contactOrNull() : contactBefore;
        Grades before = Grades.of(c, id, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET terms = ?, contact = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setObject(1, terms, java.sql.Types.INTEGER);
            ps.setString(2, contact);
            ps.setLong(3, id);
            ps.setString(4, sheet);
            ps.executeUpdate();
        }
        if (!line.grade().equals(before.on(today))) {
            Grades.record(c, id, today, line.grade());
        }
        Grades after = Grades.of(c, id, sheet);
        boolean termsChanged = !java.util.Objects.equals(termsBefore, terms);
        boolean contactChanged = !java.util.Objects.equals(contactBefore, contact);
        Audit.record("PERSON_EDITED sheet=" + sheet + " by=" + line.user() + " name=" + name + " grade=" + after.on(today)
                + (termsChanged ? " terms=" + (terms == null ? "" : terms) : "")
                + (contactChanged ? " contact=" + (contact == null ? "" : contact) : ""));
    }

    /**
     * POST /api/people/{id} {sheet, user, name, grade, version} -> {id, name, grade, version}. The
     * version is the one the editor loaded: when someone else has saved the person since, the save
     * is refused with 412 and nothing is stored.
     */
    public static void update(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        SavePerson body = valid(ctx.bodyAsClass(SavePerson.class));
        String fromText = trimmed(body.gradeFrom());
        LocalDate gradeFrom = null;
        if (!fromText.isEmpty()) {
            try {
                gradeFrom = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be YYYY-MM-DD");
            }
        }
        LocalDate today;
        Grades after;
        String tags;
        Integer shownTerms;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, body.sheet());
            today = SheetController.today(body.sheet()); // read under the sheet's lock
            refuseNameInUse(c, body, id);
            Grades before = Grades.of(c, id, body.sheet());
            if (before == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            GradeController.refuseChoice(c, body.sheet(), id, body.grade(), gradeFrom, today);
            // a stale editor is refused as stale (so it re-reads the person) before its contact is judged
            refuseIfStale(c, id, body);
            // a person whose name or an alias is used elsewhere in the sheet's tree may only be saved
            // renamed to a name that is not, and with no alias that is
            if (clashes(keysInTree(c, body.sheet(), null), body.name(), aliasesOf(c, id))) {
                throw new ConflictResponse(NAME_IN_TREE);
            }
            refuseContactInUse(c, body, id);
            Integer termsBefore = termsOf(c, id, body.sheet());
            Integer shownBefore = termsOn(c, id, body.sheet(), today);
            // Terms with a from-date are recorded from it, keeping the base terms; terms with none replace
            // the base terms, except a save that leaves the terms as the row showed them while dated terms
            // are in force, which records nothing.
            LocalDate termsFrom = body.termsFromDate();
            boolean hasDated = hasDatedTerms(c, id);
            Integer baseTerms = termsFrom != null || (hasDated && java.util.Objects.equals(shownBefore, body.termsDays()))
                    ? termsBefore : body.termsDays();
            String contactBefore = contactOf(c, id, body.sheet());
            tags = body.tags() != null ? body.tags() : tagsOf(c, id, body.sheet());
            try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, terms = ?, contact = ?, tags = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, body.name());
                ps.setObject(2, baseTerms, java.sql.Types.INTEGER);
                ps.setString(3, body.contactOrNull());
                ps.setString(4, tags.isEmpty() ? null : tags);
                ps.setLong(5, id);
                ps.setString(6, body.sheet());
                ps.setInt(7, body.version());
                if (ps.executeUpdate() == 0) {
                    if (exists(c, id, body.sheet())) {
                        throw new HttpResponseException(HttpStatus.PRECONDITION_FAILED.getCode(),
                                "Someone else has saved this person since it was loaded");
                    }
                    throw new NotFoundResponse("No such person on this sheet");
                }
                // Each save records the form's grade from its from-date (blank: today), except a save
                // that leaves the grade as the row showed it with no from-date, which records nothing.
                if (gradeFrom != null || !body.grade().equals(before.on(today))) {
                    Grades.record(c, id, gradeFrom != null ? gradeFrom : today, body.grade());
                }
                ClaimController.useTags(c, body.sheet(), tags);
                after = Grades.of(c, id, body.sheet());
                if (termsFrom != null) {
                    recordTerms(c, id, termsFrom, body.termsDays());
                }
                shownTerms = termsOn(c, id, body.sheet(), today);
                // The terms are audited, as in force on the sheet's today, only when the save recorded
                // terms (a save that changes the terms the row showed while dated terms are in force records
                // them as the base terms); cleared terms show as the empty value.
                boolean termsChanged = termsFrom != null || !java.util.Objects.equals(termsBefore, baseTerms)
                        || (hasDated && !java.util.Objects.equals(shownBefore, body.termsDays()));
                // Likewise the contact: audited only when changed, a cleared contact as the empty value.
                boolean contactChanged = !java.util.Objects.equals(contactBefore, body.contactOrNull());
                audit("PERSON_EDITED", body, after.on(today),
                        (termsChanged ? " terms=" + (shownTerms == null ? "" : shownTerms) : "")
                                + (contactChanged ? " contact=" + (body.contactOrNull() == null ? "" : body.contactOrNull()) : ""));
                rollup.audit(c, body.sheet(), body.user());
                c.commit();
            } catch (SQLException e) {
                throw nameInUseOr(e);
            }
        }
        LocalDate retired;
        Holds held;
        List<Long> patrons;
        try (Connection c = Database.dataSource().getConnection()) {
            retired = retiredFrom(c, id, body.sheet());
            held = Holds.of(c, id);
            patrons = patrons(c, id);
        }
        boolean watched;
        List<String> aliases;
        String origin;
        List<Retirement> retirements;
        List<String> snapshots;
        String flag;
        String approver;
        try (Connection c = Database.dataSource().getConnection()) {
            watched = Watches.watches(c, id, body.user());
            aliases = aliasesOf(c, id);
            origin = originOf(c, id);
            retirements = retirementsOf(c, id);
            snapshots = snapshotsOf(c, id);
            flag = flagOf(c, id, today);
            approver = approverOf(c, id);
        }
        ctx.json(new Person(id, body.name(), after.on(today), body.version() + 1,
                StatementController.summary(body.sheet(), id), retired == null ? null : retired.toString(), held, patrons,
                after.shown()).withWatched(watched).withTerms(shownTerms).withContact(body.contactOrNull()).withAliases(aliases).withOrigin(origin)
                .withRetirements(retirements).withTags(tags).withSnapshots(snapshots).withFlag(flag).withApprover(approver));
    }

    /** The sheet the person was transferred from; null when they were never transferred. */
    static String originOf(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT origin_sheet FROM person WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The grade chosen on a person's row. */
    record RowGrade(String sheet, String user, String grade) {
    }

    /**
     * POST /api/people/{id}/grade {sheet, user, grade} -> {grade}. The person's row grade save: the
     * person is given {@code grade} from the sheet's today exactly as a save of the person form would:
     * PERSON_EDITED, then the figures that save moved. A bad grade or an unknown person is refused and
     * nothing is stored (a viewer, or an archived sheet, is refused before this runs).
     */
    public static void rowGrade(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        RowGrade body = ctx.bodyAsClass(RowGrade.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String grade = trimmed(body.grade());
        GradeController.refuseUnknown(sheet, grade);
        String shown;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, sheet); // takes the sheet's lock
                LocalDate today = SheetController.today(sheet);
                String name = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            name = rs.getString(1);
                        }
                    }
                }
                if (name == null) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                GradeController.refuseChoice(c, sheet, id, grade, null, today);
                shown = gradeFromToday(c, rollup, sheet, user, id, name, grade, null, today);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("grade", shown));
    }

    /**
     * Gives the person {@code grade} from {@code from} (null: today) as a save of the person form would:
     * a new version, the grade recorded (unless it is already theirs today with no from-date),
     * PERSON_EDITED, then the figures {@code rollup} (taken before) sees moved. Returns the grade today.
     */
    private static String gradeFromToday(Connection c, Rollup rollup, String sheet, String user, long id, String name,
            String grade, LocalDate from, LocalDate today) throws SQLException {
        Grades before = Grades.of(c, id, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
        // as the person form: a grade from its from-date (blank: today), except the grade
        // the person already has today with no from-date, which records nothing
        if (from != null || !grade.equals(before.on(today))) {
            Grades.record(c, id, from != null ? from : today, grade);
        }
        Grades after = Grades.of(c, id, sheet);
        Audit.record("PERSON_EDITED sheet=" + sheet + " by=" + user + " name=" + name + " grade=" + after.on(today));
        rollup.audit(c, sheet, user);
        return after.on(today);
    }

    /** {@code ids} the selected people; {@code from} blank is the sheet's today. */
    record BulkGrade(String sheet, String user, List<Long> ids, String grade, String from) {
    }

    /**
     * POST /api/people/bulk-grade {sheet, user, ids, grade, from} -> {graded}. Each selected person, in
     * list order, is given {@code grade} from {@code from} (blank: the sheet's today) exactly as a save of
     * the person form would: PERSON_EDITED, then the figures that save moved. All or none: an unknown
     * person, a bad grade or a malformed date is refused and nothing is stored.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        BulkGrade body = ctx.bodyAsClass(BulkGrade.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String grade = trimmed(body.grade());
        GradeController.refuseUnknown(sheet, grade);
        if (body.ids() == null || body.ids().isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        LocalDate from = date(body.from(), "from-date");
        Set<Long> selected = new java.util.HashSet<>(body.ids());
        int graded = 0;
        if (SettingsController.isViewer(sheet, user) || SheetController.archived(sheet)) {
            // a viewer, or anyone on an archived sheet, changes nothing: every selected person is refused
            ctx.json(Map.of("graded", 0));
            return;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // takes the sheet's lock
                LocalDate today = SheetController.today(sheet);
                // the selected people in list order, each with their name; an unknown one refuses them all
                List<Long> order = new ArrayList<>();
                List<String> names = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (selected.contains(rs.getLong(1))) {
                                order.add(rs.getLong(1));
                                names.add(rs.getString(2));
                            }
                        }
                    }
                }
                if (order.size() != selected.size()) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                for (long id : order) {
                    GradeController.refuseChoice(c, sheet, id, grade, from, today);
                }
                for (int i = 0; i < order.size(); i++) {
                    long id = order.get(i);
                    gradeFromToday(c, Rollup.of(c, sheet), sheet, user, id, names.get(i), grade, from, today);
                    graded++;
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("graded", graded));
    }

    /** A grade merged into another. */
    record MergeGrade(String sheet, String user, String from, String into) {
    }

    /**
     * POST /api/grades/merge {sheet, user, from, into} -> {merged}. A steward merges grade {@code from}
     * into {@code into}: audited GRADE_MERGED, then every person whose grade in force on the sheet's today
     * is {@code from}, in list order, is given {@code into} from the sheet's today exactly as a save of the
     * person form would (PERSON_EDITED, then the figures that save moved); then, retroactively, every grade
     * record of each such person on {@code from} (their first grade included) becomes {@code into}, so all
     * their claims, whatever their date, use {@code into}; then the figures the whole merge moved (frozen
     * figures and figures bound by a statement are unchanged). Refused, storing nothing, for
     * anyone but a steward, the same grade twice, a bad grade, or a retired {@code into}.
     */
    public static void mergeGrade(Context ctx) throws SQLException {
        MergeGrade body = ctx.bodyAsClass(MergeGrade.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String from = trimmed(body.from());
        String into = trimmed(body.into());
        GradeController.refuseUnknown(sheet, from);
        GradeController.refuseUnknown(sheet, into);
        if (from.equals(into)) {
            throw new BadRequestResponse("A grade cannot be merged into itself");
        }
        int merged = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup whole = Rollup.of(c, sheet); // takes the sheet's lock; the figures before the merge
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward may merge grades");
                }
                LocalDate today = SheetController.today(sheet);
                List<Long> order = new ArrayList<>();
                List<String> names = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            order.add(rs.getLong(1));
                            names.add(rs.getString(2));
                        }
                    }
                }
                List<Integer> chosen = new ArrayList<>();
                for (int i = 0; i < order.size(); i++) {
                    Grades g = Grades.of(c, order.get(i), sheet);
                    if (g != null && from.equals(g.on(today))) {
                        GradeController.refuseChoice(c, sheet, order.get(i), into, null, today);
                        chosen.add(i);
                    }
                }
                Audit.record("GRADE_MERGED sheet=" + sheet + " by=" + user + " from=" + from + " into=" + into);
                for (int i : chosen) {
                    gradeFromToday(c, Rollup.of(c, sheet), sheet, user, order.get(i), names.get(i), into, null, today);
                    merged++;
                }
                // retroactive: every grade record of a moved person on the merged grade becomes the other
                for (int i : chosen) {
                    Grades.regrade(c, order.get(i), sheet, from, into);
                }
                // then the figures the merge as a whole moved, since before it
                whole.audit(c, sheet, user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("merged", merged));
    }

    /** {@code ids} the selected people; {@code date} blank is the sheet's today. */
    record BulkRetire(String sheet, String user, List<Long> ids, String date) {
    }

    /**
     * POST /api/people/bulk-retire {sheet, user, ids, date} -> {retired}. Each selected person, in list
     * order, is retired from {@code date} (blank: the sheet's today) as the row's retire does:
     * PERSON_RETIRED, then the figures it moved. A person already retired is given the new date. All or
     * none: an unknown person or a malformed date is refused and nothing is stored; a viewer, or anyone on
     * an archived sheet, retires nobody.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        BulkRetire body = ctx.bodyAsClass(BulkRetire.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (body.ids() == null || body.ids().isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        LocalDate given = date(body.date(), "date");
        Set<Long> selected = new java.util.HashSet<>(body.ids());
        if (SettingsController.isViewer(sheet, user) || SheetController.archived(sheet)) {
            ctx.json(Map.of("retired", 0));
            return;
        }
        int retired = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // takes the sheet's lock
                LocalDate date = given != null ? given : SheetController.today(sheet);
                List<Long> order = new ArrayList<>();
                List<String> names = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (selected.contains(rs.getLong(1))) {
                                order.add(rs.getLong(1));
                                names.add(rs.getString(2));
                            }
                        }
                    }
                }
                if (order.size() != selected.size()) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                for (int i = 0; i < order.size(); i++) {
                    Rollup rollup = Rollup.of(c, sheet);
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET retired_from = ?, retired_on = (SELECT s.today FROM sheet s WHERE s.id = sheet_id) WHERE id = ? AND sheet_id = ?")) {
                        ps.setDate(1, java.sql.Date.valueOf(date));
                        ps.setLong(2, order.get(i));
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                    Audit.record("PERSON_RETIRED sheet=" + sheet + " by=" + user + " name=" + names.get(i) + " from=" + date);
                    rollup.audit(c, sheet, user);
                    retired++;
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("retired", retired));
    }

    /** {@code ids} the selected people; {@code from} blank is the sheet's today, {@code to} blank open-ended. */
    record BulkHold(String sheet, String user, List<Long> ids, String from, String to) {
    }

    /**
     * POST /api/people/bulk-hold {sheet, user, ids, from, to} -> {held}. Each selected person, in list
     * order, gets a hold from {@code from} (blank: the sheet's today) to {@code to} (blank: open-ended) as
     * the row's hold does: PERSON_HELD, then the figures it moved. All or none: an unknown person, a
     * malformed date or a to-date before the from-date is refused and nothing is stored; a viewer, or
     * anyone on an archived sheet, holds nobody.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        BulkHold body = ctx.bodyAsClass(BulkHold.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (body.ids() == null || body.ids().isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        LocalDate givenFrom = date(body.from(), "from-date");
        LocalDate to = date(body.to(), "to-date");
        Set<Long> selected = new java.util.HashSet<>(body.ids());
        if (SettingsController.isViewer(sheet, user) || SheetController.archived(sheet)) {
            ctx.json(Map.of("held", 0));
            return;
        }
        int held = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // takes the sheet's lock
                LocalDate from = givenFrom != null ? givenFrom : Rollup.Late.of(c, sheet).today();
                if (from == null) {
                    throw new NotFoundResponse("No such sheet");
                }
                if (to != null && to.isBefore(from)) {
                    throw new BadRequestResponse("The to-date cannot be before the from-date");
                }
                List<Long> order = new ArrayList<>();
                List<String> names = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (selected.contains(rs.getLong(1))) {
                                order.add(rs.getLong(1));
                                names.add(rs.getString(2));
                            }
                        }
                    }
                }
                if (order.size() != selected.size()) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                for (int i = 0; i < order.size(); i++) {
                    Rollup rollup = Rollup.of(c, sheet);
                    Holds.add(c, order.get(i), from, to);
                    Audit.record("PERSON_HELD sheet=" + sheet + " by=" + user + " name=" + names.get(i) + " from=" + from);
                    rollup.audit(c, sheet, user);
                    held++;
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("held", held));
    }

    /**
     * POST /api/people/{id}/retire {sheet, user, date} -> {retiredFrom}. A blank date is the sheet's
     * today. A person already retired is refused with 409 and nothing is stored.
     */
    public static void retire(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Retire body = ctx.bodyAsClass(Retire.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String dateText = trimmed(body.date());
        LocalDate date;
        if (dateText.isEmpty()) {
            date = SheetController.today(sheet);
        } else {
            try {
                date = LocalDate.parse(dateText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The date must be YYYY-MM-DD");
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person on this sheet");
                    }
                    if (rs.getDate(2) != null) {
                        c.rollback();
                        throw new ConflictResponse("This person is already retired");
                    }
                    name = rs.getString(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ?, retired_on = (SELECT s.today FROM sheet s WHERE s.id = sheet_id) WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, java.sql.Date.valueOf(date));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.record("PERSON_RETIRED sheet=" + sheet + " by=" + user + " name=" + name + " from=" + date);
            // from the day the sheet's today reaches the date, the person's open claims leave the live totals
            rollup.audit(c, sheet, user);
            c.commit();
        }
        ctx.json(Map.of("retiredFrom", date.toString()));
    }

    /**
     * POST /api/people/{id}/unretire {sheet, user} -> {retirements}. The person is no longer retired;
     * their retirement is kept as a past one, from its date to the sheet's today. Audited as
     * PERSON_UNRETIRED, then the figures it moved. Anyone not retired is refused with 409 and nothing
     * is stored.
     */
    public static void unretire(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Retire body = ctx.bodyAsClass(Retire.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate today = SheetController.today(sheet);
        List<Retirement> retirements;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            String name;
            java.sql.Date from;
            java.sql.Date retiredOn;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, retired_from, retired_on FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person on this sheet");
                    }
                    if (rs.getDate(2) == null) {
                        c.rollback();
                        throw new ConflictResponse("This person is not retired");
                    }
                    name = rs.getString(1);
                    from = rs.getDate(2);
                    retiredOn = rs.getDate(3);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_retirement (person_id, from_date, to_date, retired_on) VALUES (?, ?, ?, ?)")) {
                ps.setLong(1, id);
                ps.setDate(2, from);
                ps.setDate(3, java.sql.Date.valueOf(today));
                ps.setDate(4, retiredOn);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = NULL, retired_on = NULL WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.record("PERSON_UNRETIRED sheet=" + sheet + " by=" + user + " name=" + name + " on=" + today);
            // the person's open claims are back in the live totals
            rollup.audit(c, sheet, user);
            retirements = retirementsOf(c, id);
            c.commit();
        }
        ctx.json(Map.of("retirements", retirements));
    }

    /**
     * POST /api/people/{id}/hold {sheet, user, from, to} -> {held, holds}. Adds a hold from {@code from}
     * (blank: the sheet's today) to {@code to} (blank: open-ended); a hold ends on its to-date, there is
     * no release. Audited as PERSON_HELD, then the figures it moved. A malformed date, or a to-date
     * before the from-date, is refused with 400 and nothing is stored.
     */
    public static void hold(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Hold body = ctx.bodyAsClass(Hold.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate from = date(body.from(), "from-date");
        LocalDate to = date(body.to(), "to-date");
        Holds holds;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup rollup = Rollup.of(c, sheet);
            if (from == null) {
                from = Rollup.Late.of(c, sheet).today();
                if (from == null) {
                    c.rollback();
                    throw new NotFoundResponse("No such sheet");
                }
            }
            if (to != null && to.isBefore(from)) {
                c.rollback();
                throw new BadRequestResponse("The to-date cannot be before the from-date");
            }
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such person on this sheet");
                    }
                    name = rs.getString(1);
                }
            }
            Holds.add(c, id, from, to);
            Audit.record("PERSON_HELD sheet=" + sheet + " by=" + user + " name=" + name + " from=" + from);
            rollup.audit(c, sheet, user);
            holds = Holds.of(c, id);
            c.commit();
        }
        ctx.json(Map.of("held", holds.any(), "holds", holds.shown()));
    }

    record Flag(String sheet, String user, String reason, String until) {
    }

    /** The reason a flag shows by the sheet's {@code today}: its reason while today is on or before its until date, else "". */
    static String flagShown(String reason, java.sql.Date until, LocalDate today) {
        if (reason == null || until == null || today == null || today.isAfter(until.toLocalDate())) {
            return "";
        }
        return reason;
    }

    /** The reason of the person's flag in force by the sheet's {@code today} ("" for none). */
    static String flagOf(Connection c, long id, LocalDate today) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT flag_reason, flag_until FROM person WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? flagShown(rs.getString(1), rs.getDate(2), today) : "";
            }
        }
    }

    /** Whether the person has a flag in force by the sheet's today. */
    static boolean flagged(Connection c, long id, String sheet) throws SQLException {
        return !flagOf(c, id, Rollup.Late.of(c, sheet).today()).isEmpty();
    }

    /**
     * POST /api/people/{id}/flag {sheet, user, reason, until} -> {flag}. Only a steward flags a person with a
     * reason and an until date (blank: the sheet's today); a new flag replaces the old. While the sheet's today
     * is on or before the until date only a steward may open a claim of the person. Audited as PERSON_FLAGGED.
     * Refused (409, nothing written) for anyone but a steward; a blank reason or a malformed date with 400.
     */
    public static void flag(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Flag body = ctx.bodyAsClass(Flag.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String reason = trimmed(body.reason());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate until = date(body.until(), "until date");
        String shown;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward can flag a person");
                }
                if (reason.isEmpty()) {
                    throw new BadRequestResponse("A flag needs a reason");
                }
                LocalDate today = Rollup.Late.of(c, sheet).today();
                if (until == null) {
                    until = today;
                    if (until == null) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person on this sheet");
                        }
                        name = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET flag_reason = ?, flag_until = ? WHERE id = ?")) {
                    ps.setString(1, reason);
                    ps.setDate(2, java.sql.Date.valueOf(until));
                    ps.setLong(3, id);
                    ps.executeUpdate();
                }
                Audit.record("PERSON_FLAGGED sheet=" + sheet + " by=" + user + " name=" + name
                        + " reason=" + reason + " until=" + until);
                shown = flagOf(c, id, today);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("flag", shown));
    }

    record Approver(String sheet, String user, String approver) {
    }

    /** The user who may approve or reject the person's PENDING claims ("" for none). */
    static String approverOf(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT approver FROM person WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                String a = rs.next() ? rs.getString(1) : null;
                return a == null ? "" : a;
            }
        }
    }

    /**
     * POST /api/people/{id}/approver {sheet, user, approver} -> {approver}. Sets the user (trimmed; blank: none)
     * who may approve or reject the person's PENDING claims as a steward may. Audited as APPROVER_SET.
     */
    public static void setApprover(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Approver body = ctx.bodyAsClass(Approver.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String approver = trimmed(body.approver());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (approver.chars().anyMatch(Character::isWhitespace)) {
            throw new BadRequestResponse("An approver is a single user name");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person on this sheet");
                        }
                        name = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE person SET approver = ? WHERE id = ?")) {
                    ps.setString(1, approver.isEmpty() ? null : approver);
                    ps.setLong(2, id);
                    ps.executeUpdate();
                }
                Audit.record("APPROVER_SET sheet=" + sheet + " by=" + user + " name=" + name + " user=" + approver);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("approver", approver));
    }

    /** A date field: null when blank; refused (400) when not YYYY-MM-DD. */
    private static LocalDate date(String text, String what) {
        String t = trimmed(text);
        if (t.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + what + " must be YYYY-MM-DD");
        }
    }

    /**
     * POST /api/people/{id}/patrons {sheet, user, patron} -> {patrons}. Names another person on the
     * sheet as the person's patron. Refused (409, nothing stored) when the patron is the person
     * themselves or is already one of their patrons.
     */
    public static void addPatron(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        AddPatron body = ctx.bodyAsClass(AddPatron.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (body.patron() == null) {
            throw new BadRequestResponse("A patron is required");
        }
        long patron = body.patron();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            String name = nameOf(c, id, sheet);
            String patronName = nameOf(c, patron, sheet);
            if (name == null || patronName == null) {
                c.rollback();
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (patron == id) {
                c.rollback();
                throw new ConflictResponse("A person cannot be their own patron");
            }
            if (patrons(c, id).contains(patron)) {
                c.rollback();
                throw new ConflictResponse("That person is already a patron");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (person_id, patron_id) VALUES (?, ?)")) {
                ps.setLong(1, id);
                ps.setLong(2, patron);
                ps.executeUpdate();
            } catch (SQLException e) {
                c.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictResponse("That person is already a patron");
                }
                throw e;
            }
            Audit.record("PATRON_ADDED sheet=" + sheet + " by=" + user + " name=" + name + " patron=" + patronName);
            c.commit();
            ctx.json(Map.of("patrons", patrons(c, id)));
        }
    }

    /**
     * POST /api/people/{id}/watch {sheet, user, on} -> {watched}. Starts or stops the signed-in user
     * watching the person (audited PERSON_WATCHED / PERSON_UNWATCHED). Watching a person already
     * watched, or unwatching one not watched, is refused with 409 and nothing is stored.
     */
    public static void watch(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Watch body = ctx.bodyAsClass(Watch.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (body.on() == null) {
            throw new BadRequestResponse("Whether to watch is required");
        }
        boolean on = body.on();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such person on this sheet");
                    }
                    name = rs.getString(1);
                }
            }
            if (Watches.watches(c, id, user) == on) {
                c.rollback();
                throw new ConflictResponse(on ? "You already watch this person" : "You do not watch this person");
            }
            Watches.set(c, id, user, on);
            Audit.record((on ? "PERSON_WATCHED" : "PERSON_UNWATCHED") + " sheet=" + sheet + " by=" + user + " name=" + name);
            c.commit();
        }
        ctx.json(Map.of("watched", on));
    }

    /**
     * POST /api/people/{id}/move {sheet, user, direction: up|down} -> {position}. Swaps the person's place
     * in the list with the one above (up) or below (down); audited PERSON_MOVED with the person's new
     * position, counting from 1. The top person cannot move up nor the bottom one down (409), and nothing
     * is stored.
     */
    public static void move(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Move body = ctx.bodyAsClass(Move.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String direction = trimmed(body.direction());
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("The direction must be up or down");
        }
        int at;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.of(c, sheet); // takes the sheet's lock
            List<Long> ids = new ArrayList<>();
            List<Long> positions = new ArrayList<>();
            List<String> names = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, list_position, name FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                        positions.add(rs.getLong(2));
                        names.add(rs.getString(3));
                    }
                }
            }
            int i = ids.indexOf(id);
            if (i < 0) {
                c.rollback();
                throw new NotFoundResponse("No such person on this sheet");
            }
            int j = direction.equals("up") ? i - 1 : i + 1;
            if (j < 0 || j >= ids.size()) {
                c.rollback();
                throw new ConflictResponse(direction.equals("up") ? "The top person cannot move up" : "The bottom person cannot move down");
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE person SET list_position = ? WHERE id = ?")) {
                ps.setLong(1, positions.get(j));
                ps.setLong(2, id);
                ps.executeUpdate();
                ps.setLong(1, positions.get(i));
                ps.setLong(2, ids.get(j));
                ps.executeUpdate();
            }
            at = j + 1;
            Audit.record("PERSON_MOVED sheet=" + sheet + " by=" + user + " name=" + names.get(i) + " position=" + at);
            c.commit();
        }
        ctx.json(Map.of("position", at));
    }

    /** The ids of the person's patrons, in the order they were named. */
    static List<Long> patrons(Connection c, long id) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pp.patron_id FROM person_patron pp WHERE pp.person_id = ? ORDER BY pp.named_seq, pp.patron_id")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /** The person's name; null when there is no such person on the sheet. */
    private static String nameOf(Connection c, long id, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The date the person is retired from; null when they are not retired. */
    static LocalDate retiredFrom(Connection c, long id, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getDate(1) == null) {
                    return null;
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /** Refuse (409, rolled back) a claim dated after its person's retirement date. */
    static void refuseIfRetired(Connection c, long id, String sheet, LocalDate date) throws SQLException {
        LocalDate retired = retiredFrom(c, id, sheet);
        if (retired != null && date.isAfter(retired)) {
            // no rollback here: the caller undoes its work (a plan generator only to its savepoint)
            throw new ConflictResponse("The person is retired from " + retired + "; a claim cannot be dated after it");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.from_date, r.to_date FROM person_retirement r JOIN person p ON p.id = r.person_id"
                        + " WHERE r.person_id = ? AND p.sheet_id = ? AND r.from_date < ? AND r.to_date > ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            ps.setDate(3, java.sql.Date.valueOf(date));
            ps.setDate(4, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    LocalDate from = rs.getDate(1).toLocalDate();
                    LocalDate to = rs.getDate(2).toLocalDate();
                    throw new ConflictResponse("The person was retired from " + from + " to " + to + "; a claim cannot be dated within it");
                }
            }
        }
    }

    /** The person's past retirements, oldest first. */
    static List<Retirement> retirementsOf(Connection c, long id) throws SQLException {
        List<Retirement> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_retirement WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Retirement(rs.getDate(1).toLocalDate().toString(), rs.getDate(2).toLocalDate().toString()));
                }
            }
        }
        return list;
    }

    /** The person's snapshot lines, oldest first: "<day left> <due-total>". */
    static List<String> snapshotsOf(Connection c, long id) throws SQLException {
        List<String> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT snapshot_day, due_total FROM person_snapshot WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(rs.getDate(1).toLocalDate() + " " + StatementController.shown(rs.getBigDecimal(2)));
                }
            }
        }
        return list;
    }

    /** The snapshot lines of everyone on the sheet, by person, oldest first: "<day left> <due-total>". */
    /** One dated thing on a person's timeline: its date, its kind's rank within a date, the order it was recorded in. */
    private record TimelineEntry(LocalDate date, int rank, long seq, String line) {
    }

    /**
     * Each person's timeline on the sheet: one line per dated thing about them, in date order, and on one
     * date their grade changes, then claims, then holds, then retirements, then unretirements (each kind
     * ordered by its line's text, then the order it was recorded in): "<date> grade <grade>", "<date> claim <amount> <status>",
     * "<date> hold [to <date>]", "<date> retired", "<date> unretired".
     */
    static Map<Long, List<String>> timelinesOfSheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<TimelineEntry>> entries = new java.util.HashMap<>();
        java.util.function.BiConsumer<Long, TimelineEntry> add = (person, e) ->
                entries.computeIfAbsent(person, k -> new ArrayList<>()).add(e);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.person_id, g.from_date, g.grade FROM person_grade g JOIN person p ON p.id = g.person_id WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate d = rs.getDate(2).toLocalDate();
                    add.accept(rs.getLong(1), new TimelineEntry(d, 0, 0, d + " grade " + rs.getString(3)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, id, claim_date, amount, status FROM claim WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate d = rs.getDate(3).toLocalDate();
                    add.accept(rs.getLong(1), new TimelineEntry(d, 1, rs.getLong(2),
                            d + " claim " + StatementController.shown(rs.getBigDecimal(4)) + " " + rs.getString(5)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.person_id, h.id, h.from_date, h.to_date FROM person_hold h JOIN person p ON p.id = h.person_id WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate d = rs.getDate(3).toLocalDate();
                    java.sql.Date to = rs.getDate(4);
                    add.accept(rs.getLong(1), new TimelineEntry(d, 2, rs.getLong(2),
                            d + " hold" + (to == null ? "" : " to " + to.toLocalDate())));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.person_id, r.id, r.from_date, r.to_date FROM person_retirement r JOIN person p ON p.id = r.person_id WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate from = rs.getDate(3).toLocalDate();
                    LocalDate to = rs.getDate(4).toLocalDate();
                    add.accept(rs.getLong(1), new TimelineEntry(from, 3, rs.getLong(2), from + " retired"));
                    add.accept(rs.getLong(1), new TimelineEntry(to, 4, rs.getLong(2), to + " unretired"));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, retired_from FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate d = rs.getDate(2).toLocalDate();
                    // the current retirement was recorded after every past one
                    add.accept(rs.getLong(1), new TimelineEntry(d, 3, Long.MAX_VALUE, d + " retired"));
                }
            }
        }
        Map<Long, List<String>> map = new java.util.HashMap<>();
        java.util.Comparator<TimelineEntry> order = java.util.Comparator.comparing(TimelineEntry::date)
                .thenComparingInt(TimelineEntry::rank).thenComparing(TimelineEntry::line).thenComparingLong(TimelineEntry::seq);
        entries.forEach((person, list) -> map.put(person, list.stream().sorted(order).map(TimelineEntry::line).toList()));
        return map;
    }

    static Map<Long, List<String>> snapshotsOfSheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> map = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.person_id, s.snapshot_day, s.due_total FROM person_snapshot s JOIN person p ON p.id = s.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY s.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(rs.getDate(2).toLocalDate() + " " + StatementController.shown(rs.getBigDecimal(3)));
                }
            }
        }
        return map;
    }

    /** The past retirements of everyone on the sheet, by person, oldest first. */
    static Map<Long, List<Retirement>> retirementsOfSheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Retirement>> map = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.person_id, r.from_date, r.to_date FROM person_retirement r JOIN person p ON p.id = r.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY r.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Retirement(rs.getDate(2).toLocalDate().toString(), rs.getDate(3).toLocalDate().toString()));
                }
            }
        }
        return map;
    }

    private static boolean exists(Connection c, long id, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Record a saved person in the audit file; called just before the write is committed. */
    private static void audit(String event, SavePerson body, String grade, String terms) {
        Audit.record(event + " sheet=" + body.sheet() + " by=" + body.user()
                + " name=" + body.name() + " grade=" + grade + terms);
    }

    /** The person's own terms in force on {@code date}: the dated terms with the latest from-date on or before it, else their base terms. */
    static Integer termsOn(Connection c, long id, String sheet, LocalDate date) throws SQLException {
        java.util.TreeMap<LocalDate, Integer> dated = new java.util.TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT from_date, days FROM person_terms WHERE person_id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dated.put(rs.getDate(1).toLocalDate(), rs.getObject(2, Integer.class));
                }
            }
        }
        return termsOn(termsOf(c, id, sheet), dated, date);
    }

    /** The terms in force on {@code date} from the base terms and the dated ones (from-date to days, null days: none). */
    static Integer termsOn(Integer base, java.util.TreeMap<LocalDate, Integer> dated, LocalDate date) {
        Map.Entry<LocalDate, Integer> e = dated == null || date == null ? null : dated.floorEntry(date);
        return e == null ? base : e.getValue();
    }

    /** Each person's dated terms on the sheet, by person id. */
    static Map<Long, java.util.TreeMap<LocalDate, Integer>> datedTermsOfSheet(Connection c, String sheet) throws SQLException {
        Map<Long, java.util.TreeMap<LocalDate, Integer>> all = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT t.person_id, t.from_date, t.days FROM person_terms t"
                + " JOIN person p ON p.id = t.person_id WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    all.computeIfAbsent(rs.getLong(1), k -> new java.util.TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getObject(3, Integer.class));
                }
            }
        }
        return all;
    }

    /** Whether the person has any dated terms. */
    private static boolean hasDatedTerms(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person_terms WHERE person_id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Record the person's terms (null: none) from {@code from}, replacing any recorded from that date. */
    static void recordTerms(Connection c, long id, LocalDate from, Integer days) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO person_terms (person_id, from_date, days) KEY (person_id, from_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, id);
            ps.setDate(2, java.sql.Date.valueOf(from));
            ps.setObject(3, days, java.sql.Types.INTEGER);
            ps.executeUpdate();
        }
    }

    /** The person's own base terms in days (from the beginning of time); null when they have none (or there is no such person). */
    static Integer termsOf(Connection c, long id, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getObject(1, Integer.class) : null;
            }
        }
    }

    /** Refuses (412, nothing stored) a save from a version someone else has saved since. */
    private static void refuseIfStale(Connection c, long id, SavePerson body) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT version FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, body.sheet());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getInt(1) != body.version()) {
                    throw new HttpResponseException(HttpStatus.PRECONDITION_FAILED.getCode(),
                            "Someone else has saved this person since it was loaded");
                }
            }
        }
    }

    /** The person's tags, sorted and comma separated; "" when they have none (or there is no such person). */
    static String tagsOf(Connection c, long id, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT tags FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String t = rs.next() ? rs.getString(1) : null;
                return t == null ? "" : t;
            }
        }
    }

    /** The person's contact; null when they have none (or there is no such person). */
    static String contactOf(Connection c, long id, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT contact FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The request with its sheet, user and name trimmed, refused when a required value is missing. */
    private static SavePerson valid(SavePerson body) throws SQLException {
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        String grade = trimmed(body.grade());
        GradeController.refuseUnknown(sheet, grade);
        String terms = trimmed(body.terms());
        if (!terms.isEmpty() && !terms.matches("\\d{1,5}")) {
            throw new BadRequestResponse("The terms must be a whole number of days, 0 or more, or blank");
        }
        if (!terms.isEmpty()) {
            terms = String.valueOf(Integer.parseInt(terms));
        }
        String contact = trimmed(body.contact()).toLowerCase(java.util.Locale.ROOT);
        String tags = body.tags() == null ? null : ClaimController.normalTags(body.tags());
        if (tags != null && tags.length() > 1000) {
            throw new BadRequestResponse("The tags must be at most 1000 characters");
        }
        String termsFrom = trimmed(body.termsFrom());
        if (!termsFrom.isEmpty()) {
            try {
                termsFrom = LocalDate.parse(termsFrom).toString();
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The terms from-date must be YYYY-MM-DD");
            }
        }
        return new SavePerson(sheet, user, name, grade, body.version() == null ? 0 : body.version(), body.gradeFrom(), terms,
                contact, tags, termsFrom);
    }

    private static final String NAME_IN_USE = "That name is already in use on this sheet";

    /** Refuse a name another person on the sheet (other than {@code self}) already has. */
    private static void refuseNameInUse(Connection c, SavePerson body, Long self) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, body.sheet());
            ps.setString(2, body.name());
            ps.setLong(3, self == null ? -1 : self);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(NAME_IN_USE);
                }
            }
        }
        if (aliasInUse(c, body.sheet(), body.name())) {
            throw new ConflictResponse(NAME_IN_USE);
        }
    }

    private static final String NAME_IN_TREE = "That name is already in use on a sheet of this sheet's tree";

    /**
     * The sheet's tree: its ancestors (its parent, the parent's parent and so on) and its descendants (at
     * any depth), among the sheets that exist, each once; never the sheet itself.
     */
    static List<String> treeOf(Connection c, String sheet) throws SQLException {
        java.util.LinkedHashSet<String> tree = new java.util.LinkedHashSet<>();
        String at = Rollup.parentOf(c, sheet);
        while (at != null && !at.equals(sheet) && tree.add(at)) {
            at = Rollup.parentOf(c, at);
        }
        tree.addAll(Rollup.descendants(c, sheet));
        tree.remove(sheet);
        return new ArrayList<>(tree);
    }

    /**
     * Every name and alias, in its comparison form, used on a sheet of the sheet's tree (not the sheet itself);
     * those of the person {@code except} (null: none) left out.
     */
    static Set<String> keysInTree(Connection c, String sheet, Long except) throws SQLException {
        Set<String> keys = new java.util.HashSet<>();
        long skip = except == null ? -1 : except;
        for (String other : treeOf(c, sheet)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name_key FROM person WHERE sheet_id = ? AND id <> ?"
                            + " UNION SELECT alias_key FROM person_alias WHERE sheet_id = ? AND person_id <> ?")) {
                ps.setString(1, other);
                ps.setLong(2, skip);
                ps.setString(3, other);
                ps.setLong(4, skip);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        keys.add(rs.getString(1));
                    }
                }
            }
        }
        return keys;
    }

    /** Whether {@code text} is, as names are compared, a name or alias on another sheet of the sheet's tree. */
    static boolean usedInTree(Connection c, String sheet, String text, Long except) throws SQLException {
        return keysInTree(c, sheet, except).contains(key(text));
    }

    /** Whether the name, or any of the aliases, is among {@code keys} (comparison forms). */
    private static boolean clashes(Set<String> keys, String name, List<String> aliases) {
        if (keys.contains(key(name))) {
            return true;
        }
        for (String a : aliases) {
            if (keys.contains(key(a))) {
                return true;
            }
        }
        return false;
    }

    /** The comparison form of a name or alias, as the store's {@code LOWER} makes it. */
    private static String key(String text) {
        return text.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** Whether {@code text} equals, as names are compared, an alias of anyone on the sheet. */
    private static boolean aliasInUse(Connection c, String sheet, String text) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, text);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The id of the person on the sheet whose name or alias is {@code text} (compared as names are); null when none. */
    static Long findByNameOrAlias(Connection c, String sheet, String text) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)"
                        + " UNION SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, text);
            ps.setString(3, sheet);
            ps.setString(4, text);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** The person's aliases, sorted as names are compared. */
    static List<String> aliasesOf(Connection c, long id) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT alias FROM person_alias WHERE person_id = ? ORDER BY alias_key, alias")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** The aliases of everyone on the sheet by person id, each sorted as names are compared. */
    private static Map<Long, List<String>> aliasesOfSheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, alias FROM person_alias WHERE sheet_id = ? ORDER BY alias_key, alias")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return out;
    }

    record AddAlias(String sheet, String user, String alias) {
    }

    /**
     * POST /api/people/{id}/aliases {sheet, user, alias} -> {aliases}. Adds an alias (trimmed) to the person,
     * audited PERSON_ALIAS_ADDED. A blank alias is refused (400); one equal, as names are compared, to any
     * name or alias on the sheet is refused (409); nothing is stored.
     */
    public static void addAlias(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        AddAlias body = ctx.bodyAsClass(AddAlias.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String alias = trimmed(body.alias());
        if (alias.isEmpty()) {
            throw new BadRequestResponse("An alias is required");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String name = nameOf(c, id, sheet);
                if (name == null) {
                    c.rollback();
                    throw new NotFoundResponse("No such person on this sheet");
                }
                if (findByNameOrAlias(c, sheet, alias) != null) {
                    c.rollback();
                    throw new ConflictResponse(NAME_IN_USE);
                }
                if (usedInTree(c, sheet, alias, null)) {
                    c.rollback();
                    throw new ConflictResponse(NAME_IN_TREE);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, id);
                    ps.setString(3, alias);
                    ps.executeUpdate();
                }
                List<String> aliases = aliasesOf(c, id);
                Audit.record("PERSON_ALIAS_ADDED sheet=" + sheet + " by=" + user + " name=" + name + " alias=" + alias);
                c.commit();
                ctx.json(Map.of("aliases", aliases));
            } catch (SQLException e) {
                c.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictResponse(NAME_IN_USE);
                }
                throw e;
            }
        }
    }

    record Merge(String sheet, String user, Long into) {
    }

    /**
     * POST /api/people/{id}/merge {sheet, user, into} -> {}. Only a steward merges the person into another on the
     * sheet: the merged person's claims move to the other (numbers and dates kept, listed after the other's claims
     * in the order they were added, each keeping any figure a statement bound); their name and aliases become
     * aliases of the other; their patrons are added to the other's (not the other themselves, no repeats); anyone
     * naming them as patron names the other instead (no repeats); their pool memberships move to the other (shares
     * added when the other is already a member). Their statements are carried to the other (the count adds up; the other's
     * last statement stays theirs or, having none, becomes the merged person's); their holds, watchers and contact
     * are dropped and they leave the sheet. Audited PERSON_MERGED, then the figures it moved. Merging into the same person, or when
     * either is retired, or by anyone but a steward, is refused (409) and writes nothing.
     */
    public static void merge(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Merge body = ctx.bodyAsClass(Merge.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty() || body.into() == null) {
            throw new BadRequestResponse("A sheet id, a signed-in user and the person to merge into are required");
        }
        long into = body.into();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, sheet);
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward can merge people");
                }
                String fromName = nameOf(c, id, sheet);
                String intoName = nameOf(c, into, sheet);
                if (fromName == null || intoName == null) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                if (id == into) {
                    throw new ConflictResponse("A person cannot be merged into themselves");
                }
                if (retiredFrom(c, id, sheet) != null || retiredFrom(c, into, sheet) != null) {
                    throw new ConflictResponse("A retired person cannot be merged");
                }
                // the merge is logged, so its steward can undo it the same sheet-today
                long mergeId = logMerge(c, sheet, user, id, into);
                // claims, in the order they were added, listed after the other's
                List<Long> claimIds = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            claimIds.add(rs.getLong(1));
                        }
                    }
                }
                for (long claimId : claimIds) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE claim SET person_id = ?,"
                                    + " listed = NEXT VALUE FOR claim_listed_seq WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, into);
                        ps.setLong(2, claimId);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                    ClaimLog.version(c, sheet, claimId);
                }
                // the name and aliases become the other's aliases
                update(c, "UPDATE person_alias SET person_id = ? WHERE person_id = ?", into, id);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)",
                        java.sql.Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, into);
                    ps.setString(3, fromName);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        if (keys.next()) {
                            update(c, "UPDATE person_merge SET name_alias = ? WHERE id = ?", keys.getLong(1), mergeId);
                        }
                    }
                }
                // patrons: the merged person's own are added to the other's
                List<Long> intoPatrons = patrons(c, into);
                for (long patron : patrons(c, id)) {
                    if (patron != into && !intoPatrons.contains(patron)) {
                        update(c, "INSERT INTO person_patron (person_id, patron_id) VALUES (?, ?)", into, patron);
                        intoPatrons.add(patron);
                    }
                }
                update(c, "DELETE FROM person_patron WHERE person_id = ?", id);
                // anyone naming the merged person as patron names the other instead
                // (in the merged person's place in their naming order)
                List<long[]> naming = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, named_seq FROM person_patron WHERE patron_id = ?")) {
                    ps.setLong(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            naming.add(new long[] { rs.getLong(1), rs.getLong(2) });
                        }
                    }
                }
                update(c, "DELETE FROM person_patron WHERE patron_id = ?", id);
                for (long[] named : naming) {
                    long person = named[0];
                    if (person != into && !patrons(c, person).contains(into)) {
                        update(c, "INSERT INTO person_patron (person_id, patron_id, named_seq) VALUES (?, ?, ?)",
                                person, into, named[1]);
                    }
                }
                // pool memberships move; shares are added where the other is already a member
                mergePools(c, sheet, id, into);
                // crews they lead are led by the other; memberships move
                CrewController.merge(c, id, into);
                // closed periods' figures follow the claims
                mergePeriodTotals(c, id, into);
                update(c, "UPDATE opening_balance SET person_id = ? WHERE person_id = ?", into, id);
                // plans move with the claims they made
                update(c, "UPDATE plan SET person_id = ? WHERE person_id = ?", into, id);
                // the rest of the merged person goes
                // their statements are carried to the other
                StatementController.carry(c, id, into, sheet);
                // the shares they hold pass to the other
                ClaimShareController.merge(c, id, into);
                update(c, "DELETE FROM person_hold WHERE person_id = ?", id);
                update(c, "DELETE FROM person_watch WHERE person_id = ?", id);
                update(c, "DELETE FROM person_grade WHERE person_id = ?", id);
                update(c, "DELETE FROM person_terms WHERE person_id = ?", id);
                update(c, "DELETE FROM grade_log WHERE person_id = ?", id);
                update(c, "DELETE FROM person WHERE id = ?", id);
                update(c, "UPDATE person SET version = version + 1 WHERE id = ?", into);
                Audit.record("PERSON_MERGED sheet=" + sheet + " by=" + user + " from=" + fromName + " into=" + intoName);
                rollup.audit(c, sheet, user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of());
    }

    /**
     * Logs the merge of person {@code from} into {@code into} before anything of it is written, so it can be undone:
     * the merged person's row, their claims (with where each is listed), their own aliases and their dated grades,
     * grade log and terms. The id of the merge log.
     */
    private static long logMerge(Connection c, String sheet, String user, long from, long into) throws SQLException {
        long mergeId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge (sheet_id, into_id, from_id, merged_by, merged_on, name, grade, terms, origin_sheet,"
                        + " approver, added_on, tags, contact, arrived_on, flag_reason, flag_until, version)"
                        + " SELECT sheet_id, ?, id, ?, ?, name, grade, terms, origin_sheet, approver, added_on, tags, contact,"
                        + " arrived_on, flag_reason, flag_until, version FROM person WHERE id = ? AND sheet_id = ?",
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, into);
            ps.setString(2, user);
            ps.setDate(3, java.sql.Date.valueOf(DatedSettings.of(c, sheet).today()));
            ps.setLong(4, from);
            ps.setString(5, sheet);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                mergeId = keys.getLong(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge_claim (merge_id, claim_id, listed)"
                        + " SELECT ?, id, listed FROM claim WHERE sheet_id = ? AND person_id = ?")) {
            ps.setLong(1, mergeId);
            ps.setString(2, sheet);
            ps.setLong(3, from);
            ps.executeUpdate();
        }
        update(c, "INSERT INTO person_merge_alias (merge_id, alias_id) SELECT ?, id FROM person_alias WHERE person_id = ?",
                mergeId, from);
        update(c, "INSERT INTO person_merge_grade (merge_id, from_date, grade) SELECT ?, from_date, grade"
                + " FROM person_grade WHERE person_id = ?", mergeId, from);
        update(c, "INSERT INTO person_merge_grade_log (merge_id, log_id, from_date, grade, made_on)"
                + " SELECT ?, id, from_date, grade, made_on FROM grade_log WHERE person_id = ?", mergeId, from);
        update(c, "INSERT INTO person_merge_terms (merge_id, from_date, days) SELECT ?, from_date, days"
                + " FROM person_terms WHERE person_id = ?", mergeId, from);
        return mergeId;
    }

    record MergeUndo(String sheet, String user) {
    }

    /**
     * POST /api/people/{id}/merge-undo {sheet, user} -> {}. The steward who made the last merge into the person
     * undoes it on the same sheet-today it was made: the merged person is back (their id, name, grades and terms)
     * at the end of the list, with the claims that came from them (their numbers and status as they are now,
     * listed where they were) and their own aliases, which leave the other's along with the alias their name
     * became; patron, pool and every other change the merge made stays. Audited PERSON_MERGE_UNDONE
     * name=&lt;the person restored&gt; from=&lt;the person merged into&gt;, then the figures it moved. Refused
     * (409, nothing written) on any later day, for anyone else, for a person whose last merge is undone already
     * or who has none, or when the merged person's name is now someone else's name or alias.
     */
    public static void mergeUndo(Context ctx) throws SQLException {
        long into = ctx.pathParamAsClass("id", Long.class).get();
        MergeUndo body = ctx.bodyAsClass(MergeUndo.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, sheet);
                String intoName = nameOf(c, into, sheet);
                if (intoName == null) {
                    throw new NotFoundResponse("No such person on this sheet");
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward can undo a merge");
                }
                long mergeId;
                long from;
                String name;
                String contact;
                Long nameAlias;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, from_id, merged_by, merged_on, undone, name, contact, name_alias FROM person_merge"
                                + " WHERE sheet_id = ? AND into_id = ? ORDER BY id DESC LIMIT 1 FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, into);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getBoolean(5)) {
                            throw new ConflictResponse("The person has no merge to undo");
                        }
                        if (!user.equals(rs.getString(3))) {
                            throw new ConflictResponse("Only the steward who made the merge can undo it");
                        }
                        if (!rs.getDate(4).toLocalDate().equals(DatedSettings.of(c, sheet).today())) {
                            throw new ConflictResponse("A merge can be undone only on the day it was made");
                        }
                        mergeId = rs.getLong(1);
                        from = rs.getLong(2);
                        name = rs.getString(6);
                        contact = rs.getString(7);
                        long a = rs.getLong(8);
                        nameAlias = rs.wasNull() ? null : a;
                    }
                }
                // the alias the merged person's name became goes; then the name must be no one else's
                if (nameAlias != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM person_alias WHERE id = ? AND person_id = ?")) {
                        ps.setLong(1, nameAlias);
                        ps.setLong(2, into);
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?)"
                                + " UNION SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setString(3, sheet);
                    ps.setString(4, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse(NAME_IN_USE);
                        }
                    }
                }
                // their contact comes back unless someone on the sheet has it now
                if (contact != null) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, contact);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                contact = null;
                            }
                        }
                    }
                }
                // the person is back, at the end of the list
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person (id, sheet_id, name, grade, terms, origin_sheet, approver, added_on, tags, contact,"
                                + " arrived_on, flag_reason, flag_until, version)"
                                + " SELECT from_id, sheet_id, name, grade, terms, origin_sheet, approver, added_on, tags, ?,"
                                + " arrived_on, flag_reason, flag_until, version + 1 FROM person_merge WHERE id = ?")) {
                    ps.setString(1, contact);
                    ps.setLong(2, mergeId);
                    ps.executeUpdate();
                } catch (SQLException e) {
                    throw nameInUseOr(e);
                }
                update(c, "INSERT INTO person_grade (person_id, from_date, grade) SELECT ?, from_date, grade"
                        + " FROM person_merge_grade WHERE merge_id = ?", from, mergeId);
                update(c, "INSERT INTO grade_log (id, person_id, from_date, grade, made_on) SELECT log_id, ?, from_date, grade,"
                        + " made_on FROM person_merge_grade_log WHERE merge_id = ? ORDER BY log_id", from, mergeId);
                update(c, "INSERT INTO person_terms (person_id, from_date, days) SELECT ?, from_date, days"
                        + " FROM person_merge_terms WHERE merge_id = ?", from, mergeId);
                // their own aliases leave the other's
                update(c, "UPDATE person_alias SET person_id = ? WHERE person_id = ? AND id IN"
                        + " (SELECT alias_id FROM person_merge_alias WHERE merge_id = ?)", from, into, mergeId);
                // the claims that came from them, as they are now, listed where they were
                List<long[]> claims = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT claim_id, listed FROM person_merge_claim WHERE merge_id = ? ORDER BY claim_id")) {
                    ps.setLong(1, mergeId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            claims.add(new long[] { rs.getLong(1), rs.getLong(2) });
                        }
                    }
                }
                for (long[] claim : claims) {
                    int moved;
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE claim SET person_id = ?, listed = ? WHERE id = ? AND sheet_id = ? AND person_id = ?")) {
                        ps.setLong(1, from);
                        ps.setLong(2, claim[1]);
                        ps.setLong(3, claim[0]);
                        ps.setString(4, sheet);
                        ps.setLong(5, into);
                        moved = ps.executeUpdate();
                    }
                    if (moved > 0) {
                        ClaimLog.version(c, sheet, claim[0]);
                    }
                }
                update(c, "UPDATE person_merge SET undone = TRUE WHERE id = ?", mergeId);
                update(c, "UPDATE person SET version = version + 1 WHERE id = ?", into);
                Audit.record("PERSON_MERGE_UNDONE sheet=" + sheet + " by=" + user + " name=" + name + " from=" + intoName);
                rollup.audit(c, sheet, user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of());
    }

    record Transfer(String sheet, String user, String to) {
    }

    /**
     * POST /api/people/{id}/transfer {sheet, user, to} -> {}. Only a steward transfers a person to another
     * sheet, by id: the person arrives there with every grade they were given (with its from-date), their
     * terms, contact, aliases and their claims (status, dates, notes, tags, frozen figures and logs). Each
     * claim that had a number takes the other sheet's next number, in the order the claims were opened (the
     * sheet's today when each was opened, then the order they were added); figures a statement bound are
     * kept and statements are carried (as a merge carries them), but references are not. The person leaves
     * this sheet entirely: their patron links (both ways), pool memberships, holds, watches and closed
     * periods' figures are dropped. Audited PERSON_TRANSFERRED on each sheet, each followed by the figures
     * it moved there. Refused (409, nothing written) for anyone but a steward, a retired person, this
     * sheet's own id, an archived sheet, when the person's contact is already on the other sheet, or when their
     * name or an alias is (as names are compared) on another sheet of the other sheet's tree. When their name or
     * an alias is already on the other sheet, the arriving person is merged into that person, as a merge does
     * (claims listed after theirs, name and aliases joined to theirs, grades and contact lost, bound figures and statements kept),
     * audited PERSON_MERGED after PERSON_TRANSFERRED there; refused when that person is retired or the names
     * belong to more than one person there. A sheet id never used starts an empty sheet, as loading it would.
     */
    public static void transfer(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Transfer body = ctx.bodyAsClass(Transfer.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String to = trimmed(body.to());
        if (sheet.isEmpty() || user.isEmpty() || to.isEmpty()) {
            throw new BadRequestResponse("A sheet id, a signed-in user and the sheet to transfer to are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                move(c, id, sheet, user, to);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        // the other sheet's change is kept as a snapshot too (this sheet's is kept after the handler)
        AsOfView.snapshot(to);
        ctx.json(Map.of());
    }

    /** The transfer itself, within the caller's transaction (see {@link #transfer(Context)}); the caller commits. */
    static void move(Connection c, long id, String sheet, String user, String to) throws SQLException {
        if (to.equals(sheet)) {
            throw new ConflictResponse("A person cannot be transferred to their own sheet");
        }
        // a sheet id never used starts an empty sheet, as loading it would
        if (!sheetExists(c, to)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet (id, created_by) SELECT ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
                ps.setString(1, to);
                ps.setString(2, user);
                ps.setString(3, to);
                ps.executeUpdate();
            }
        }
        // both sheets are locked, always in the same order, before their figures are taken
        Rollup fromRollup;
        Rollup toRollup;
        if (sheet.compareTo(to) < 0) {
            fromRollup = Rollup.of(c, sheet);
            toRollup = Rollup.of(c, to);
        } else {
            toRollup = Rollup.of(c, to);
            fromRollup = Rollup.of(c, sheet);
        }
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ConflictResponse("Only a steward can transfer a person");
        }
        String name = nameOf(c, id, sheet);
        if (name == null) {
            throw new NotFoundResponse("No such person on this sheet");
        }
        if (retiredFrom(c, id, sheet) != null) {
            throw new ConflictResponse("A retired person cannot be transferred");
        }
        if (SheetController.archived(c, to)) {
            throw new ConflictResponse("The other sheet is archived");
        }
        // the name, aliases and contact must all be free on the other sheet
        // a name or alias already on the other sheet names the one person the arriving one merges into
        List<String> names = new ArrayList<>();
        names.add(name);
        names.addAll(aliasesOf(c, id));
        Long into = null;
        for (String n : names) {
            Long hit = findByNameOrAlias(c, to, n);
            if (hit != null) {
                if (into != null && !into.equals(hit)) {
                    throw new ConflictResponse("The names are in use by more than one person on the other sheet");
                }
                into = hit;
            }
            // nor used on another sheet of the other sheet's tree (the person themselves, leaving, aside)
            if (usedInTree(c, to, n, id)) {
                throw new ConflictResponse("The name " + n + " is already in use in the other sheet's tree");
            }
        }
        String intoName = into == null ? null : nameOf(c, into, to);
        if (into != null && retiredFrom(c, into, to) != null) {
            throw new ConflictResponse("A retired person cannot be merged");
        }
        // a merge drops the arriving person's contact, so only a person arriving on their own needs it free
        String contact = into == null ? contactOf(c, id, sheet) : null;
        if (contact != null) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?")) {
                ps.setString(1, to);
                ps.setString(2, contact);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("The contact is already in use on the other sheet");
                    }
                }
            }
        }
        // the claims, numbered ones in the order they were opened, then the order they were added
        List<Long> claimIds = new ArrayList<>();
        List<Long> numbered = new ArrayList<>();
        Map<Long, LocalDate> dueBys = new java.util.HashMap<>();
        List<String> tags = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.id, c.claim_number, c.due_by, c.tags FROM claim c WHERE c.sheet_id = ? AND c.person_id = ?"
                        + " ORDER BY COALESCE((SELECT MIN(l.log_date) FROM claim_log l WHERE l.claim_id = c.id"
                        + " AND l.status = 'OPEN'), c.claim_date), c.id FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long claimId = rs.getLong(1);
                    claimIds.add(claimId);
                    if (rs.getString(2) != null) {
                        numbered.add(claimId);
                    }
                    dueBys.put(claimId, rs.getDate(3).toLocalDate());
                    String t = rs.getString(4);
                    if (t != null && !t.isEmpty()) {
                        tags.add(t);
                    }
                }
            }
        }
        if (into == null) {
            String own = tagsOf(c, id, sheet);
            if (!own.isEmpty()) {
                tags.add(own);
            }
            // the person moves, with their grades (kept by person) and aliases
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET sheet_id = ?, origin_sheet = ?, arrived_on = (SELECT s.today FROM sheet s WHERE s.id = ?),"
                        + " version = version + 1, list_position = NEXT VALUE FOR person_position_seq WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, to);
                ps.setString(2, sheet);
                ps.setString(3, to);
                ps.setLong(4, id);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE person_alias SET sheet_id = ? WHERE person_id = ?")) {
                ps.setString(1, to);
                ps.setLong(2, id);
                ps.executeUpdate();
            }
        } else {
            // merged, as a merge does: their name and aliases become the other's aliases
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person_alias SET sheet_id = ?, person_id = ? WHERE person_id = ?")) {
                ps.setString(1, to);
                ps.setLong(2, into);
                ps.setLong(3, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                ps.setString(1, to);
                ps.setLong(2, into);
                ps.setString(3, name);
                ps.executeUpdate();
            }
        }
        // the shares they hold here, and those on their claims, stay behind and go
        ClaimShareController.dropPerson(c, id);
        // the claims move, keeping any figure a statement bound: no reference, no settle batch of this sheet's
        for (long claimId : claimIds) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET sheet_id = ?, ext_ref = NULL, settle_batch = NULL"
                            + " WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, to);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim_log SET sheet_id = ? WHERE claim_id = ?")) {
                ps.setString(1, to);
                ps.setLong(2, claimId);
                ps.executeUpdate();
            }
        }
        for (long claimId : numbered) {
            String number = ClaimController.nextNumber(c, to, dueBys.get(claimId));
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET claim_number = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, number);
                ps.setLong(2, claimId);
                ps.setString(3, to);
                ps.executeUpdate();
            }
        }
        if (into != null) {
            // the merges into the other before this one can no longer be undone
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person_merge SET undone = TRUE WHERE sheet_id = ? AND into_id = ?")) {
                ps.setString(1, to);
                ps.setLong(2, into);
                ps.executeUpdate();
            }
            // their claims, in the order they were added, are listed after the other's
            List<Long> added = new ArrayList<>(claimIds);
            java.util.Collections.sort(added);
            for (long claimId : added) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET person_id = ?, listed = NEXT VALUE FOR claim_listed_seq WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, into);
                    ps.setLong(2, claimId);
                    ps.setString(3, to);
                    ps.executeUpdate();
                }
            }
        }
        for (long claimId : claimIds) {
            ClaimLog.version(c, to, claimId);
        }
        try (PreparedStatement ps = c.prepareStatement("MERGE INTO sheet_tag (sheet_id, tag) KEY (sheet_id, tag) VALUES (?, ?)")) {
            for (String t : tags) {
                for (String tag : t.split(",")) {
                    ps.setString(1, to);
                    ps.setString(2, tag);
                    ps.executeUpdate();
                }
            }
        }
        // what belonged to this sheet is dropped
        update(c, "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?", id, id);
        update(c, "DELETE FROM pool_member WHERE person_id = ?", id);
        CrewController.drop(c, id);
        update(c, "DELETE FROM person_watch WHERE person_id = ?", id);
        update(c, "DELETE FROM person_hold WHERE person_id = ?", id);
        // their statements go with them (to the person they merge into, if any)
        StatementController.carry(c, id, into == null ? id : into, to);
        update(c, "DELETE FROM plan_claim WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)", id);
        update(c, "DELETE FROM plan_pause WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)", id);
        update(c, "DELETE FROM plan_change WHERE plan_id IN (SELECT id FROM plan WHERE person_id = ?)", id);
        update(c, "DELETE FROM plan WHERE person_id = ?", id);
        update(c, "DELETE FROM period_person_total WHERE person_id = ?", id);
        update(c, "DELETE FROM opening_balance WHERE person_id = ?", id);
        if (into != null) {
            // the rest of the merged person goes
            update(c, "DELETE FROM person_grade WHERE person_id = ?", id);
            update(c, "DELETE FROM person_terms WHERE person_id = ?", id);
            update(c, "DELETE FROM grade_log WHERE person_id = ?", id);
            update(c, "DELETE FROM person WHERE id = ?", id);
            update(c, "UPDATE person SET version = version + 1 WHERE id = ?", into);
        }
        Audit.record("PERSON_TRANSFERRED sheet=" + sheet + " by=" + user + " name=" + name + " to=" + to);
        fromRollup.audit(c, sheet, user);
        Audit.record("PERSON_TRANSFERRED sheet=" + to + " by=" + user + " name=" + name + " from=" + sheet);
        if (into != null) {
            Audit.record("PERSON_MERGED sheet=" + to + " by=" + user + " from=" + name + " into=" + intoName);
        }
        toRollup.audit(c, to, user);
    }

    record TransferUndo(String sheet, String user) {
    }

    /**
     * POST /api/people/{id}/transfer-undo {sheet, user} -> {}. A steward of the sheet a transfer brought the person
     * to undoes it on the same sheet-today they arrived: the person is transferred back to the sheet they came from
     * by exactly the transfer's rules and lines, then this sheet audits PERSON_TRANSFER_UNDONE name=&lt;name&gt;
     * to=&lt;sheet id&gt; followed by the figures it moved. Refused (409, nothing written) for anyone but a steward,
     * a person who did not arrive by transfer, on any later day, or whenever the transfer back is refused.
     */
    public static void transferUndo(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        TransferUndo body = ctx.bodyAsClass(TransferUndo.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String to;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String origin = null;
                LocalDate arrived = null;
                try (PreparedStatement ps = c.prepareStatement("SELECT origin_sheet, arrived_on FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person on this sheet");
                        }
                        origin = rs.getString(1);
                        arrived = rs.getDate(2) == null ? null : rs.getDate(2).toLocalDate();
                    }
                }
                if (origin == null || arrived == null) {
                    throw new ConflictResponse("The person did not arrive by transfer");
                }
                to = origin;
                // both sheets are locked, always in the same order, before their figures are taken
                Rollup here;
                if (sheet.compareTo(to) < 0) {
                    here = Rollup.of(c, sheet);
                    Rollup.of(c, to);
                } else {
                    Rollup.of(c, to);
                    here = Rollup.of(c, sheet);
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward can undo a transfer");
                }
                if (!arrived.equals(DatedSettings.of(c, sheet).today())) {
                    throw new ConflictResponse("A transfer can be undone only on the day the person arrived");
                }
                String name = nameOf(c, id, sheet);
                move(c, id, sheet, user, to);
                Audit.record("PERSON_TRANSFER_UNDONE sheet=" + sheet + " by=" + user + " name=" + name + " to=" + to);
                here.audit(c, sheet, user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        AsOfView.snapshot(to);
        ctx.json(Map.of());
    }

    private static boolean sheetExists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void mergePools(Connection c, String sheet, long from, long into) throws SQLException {
        List<String> pools = new ArrayList<>();
        List<java.math.BigDecimal> shares = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool, share FROM pool_member WHERE sheet_id = ? AND person_id = ? ORDER BY added_seq")) {
            ps.setString(1, sheet);
            ps.setLong(2, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pools.add(rs.getString(1));
                    shares.add(rs.getBigDecimal(2));
                }
            }
        }
        for (int i = 0; i < pools.size(); i++) {
            java.math.BigDecimal existing = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT share FROM pool_member WHERE sheet_id = ? AND pool = ? AND person_id = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, pools.get(i));
                ps.setLong(3, into);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        existing = rs.getBigDecimal(1);
                    }
                }
            }
            if (existing == null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE pool_member SET person_id = ? WHERE sheet_id = ? AND pool = ? AND person_id = ?")) {
                    ps.setLong(1, into);
                    ps.setString(2, sheet);
                    ps.setString(3, pools.get(i));
                    ps.setLong(4, from);
                    ps.executeUpdate();
                }
                continue;
            }
            java.math.BigDecimal sum = existing.add(shares.get(i));
            if (sum.compareTo(new java.math.BigDecimal("100")) > 0) {
                throw new ConflictResponse("The merged share in pool " + pools.get(i) + " would be more than 100.00");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE pool_member SET share = ? WHERE sheet_id = ? AND pool = ? AND person_id = ?")) {
                ps.setBigDecimal(1, sum);
                ps.setString(2, sheet);
                ps.setString(3, pools.get(i));
                ps.setLong(4, into);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM pool_member WHERE sheet_id = ? AND pool = ? AND person_id = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, pools.get(i));
                ps.setLong(3, from);
                ps.executeUpdate();
            }
        }
    }

    /** A closed period's figures (due-total and carried) for the merged person are added to the other's. */
    private static void mergePeriodTotals(Connection c, long from, long into) throws SQLException {
        update(c, "UPDATE period_person_total t SET total = total + (SELECT f.total FROM period_person_total f"
                + " WHERE f.period_id = t.period_id AND f.person_id = ?), carried = carried + (SELECT f.carried FROM period_person_total f"
                + " WHERE f.period_id = t.period_id AND f.person_id = ?) WHERE t.person_id = ? AND EXISTS (SELECT 1 FROM"
                + " period_person_total f WHERE f.period_id = t.period_id AND f.person_id = ?)", from, from, into, from);
        update(c, "DELETE FROM period_person_total f WHERE f.person_id = ? AND EXISTS (SELECT 1 FROM period_person_total t"
                + " WHERE t.period_id = f.period_id AND t.person_id = ?)", from, into);
        update(c, "UPDATE period_person_total SET person_id = ? WHERE person_id = ?", into, from);
    }

    private static void update(Connection c, String sql, long... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setLong(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private static final String CONTACT_IN_USE = "That contact is already in use on this sheet";

    /** Refuses (409, nothing stored) a contact another person on the sheet already has; a blank contact is none. */
    private static void refuseContactInUse(Connection c, SavePerson body, Long self) throws SQLException {
        if (body.contactOrNull() == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND contact = ? AND id <> ?")) {
            ps.setString(1, body.sheet());
            ps.setString(2, body.contactOrNull());
            ps.setLong(3, self == null ? -1 : self);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(CONTACT_IN_USE);
                }
            }
        }
    }

    /** A unique-index violation (a concurrent save of the same name or contact) is a refusal, not a failure. */
    private static RuntimeException nameInUseOr(SQLException e) {
        if ("23505".equals(e.getSQLState())) {
            String m = e.getMessage() == null ? "" : e.getMessage().toUpperCase(java.util.Locale.ROOT);
            return new ConflictResponse(m.contains("PERSON_SHEET_CONTACT") ? CONTACT_IN_USE : NAME_IN_USE);
        }
        return new RuntimeException(e);
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
