package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.time.LocalDate;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * People on a sheet: each has a name (required, unique on the sheet regardless of case, stored
 * without surrounding spaces) and a grade (A, B or C).
 */
public final class PersonController {

    private static final java.util.regex.Pattern TERMS = java.util.regex.Pattern.compile("\\d{1,4}");

    private PersonController() {
    }

    /**
     * A person as the screen shows it, with how many statements were taken for them and, from the
     * last one, its due-total ("n/a" when there was none) and its date; both null before the first.
     * {@code grade} is the grade in force on the sheet's today; {@code grades} every grade they
     * were given, the first (from the beginning of time, {@code from} null) first, then by from-date.
     * {@code holds} are the person's holds by from-date; {@code held} is whether they have any.
     * {@code terms} are the person's own terms in days in force on the sheet's today (see {@link PersonTerms}); null when they have none then.
     * {@code contact} is the person's contact, stripped and lower-cased; null when they have none.
     * {@code aliases} are the other names the person goes by, sorted as names are compared.
     * {@code origin} is the sheet a transferred person came from; null for anyone else.
     * {@code tags} are the person's tags, sorted; empty for none.
     */
    public record Person(long id, String name, String grade, long version, long statementCount,
            String statedTotal, String statementDate, String retiredFrom, boolean held,
            List<Grades.GradeFrom> grades, List<Holds.Hold> holds, Integer terms, String contact,
            List<String> aliases, boolean clashing, String origin, List<Retirement> retirements, List<String> tags,
            List<String> snapshots, List<String> statementLines, String flagReason, String flagUntil, String approver) {

        /**
     * A person with a retirement date set is retired at once, whatever the date; from the day it is
     * reached their OPEN and PENDING claims leave the live totals, as a hold's would.
     */
        public boolean retired() {
            return retiredFrom != null;
        }

        /** This person with {@code clashing} worked out from their sheet's tree. */
        Person withClashing(Connection c) throws SQLException {
            String sheet;
            try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id FROM person WHERE id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    sheet = rs.next() ? rs.getString(1) : null;
                }
            }
            boolean clash = sheet != null && PersonController.clashing(c, sheet, name, aliases);
            return new Person(id, name, grade, version, statementCount, statedTotal, statementDate, retiredFrom,
                    held, grades, holds, terms, contact, aliases, clash, origin, retirements, tags, snapshots, statementLines,
                    flagReason, flagUntil, approver);
        }
    }

    /** A past retirement of a person: from its from-date to the day they were unretired. */
    public record Retirement(String from, String to) {
    }

    /** The person's snapshot lines, oldest first: the day being left and their due-total then ("n/a" for none). */
    static List<String> snapshotsOf(Connection c, long personId) throws SQLException {
        List<String> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT taken_for, due_total FROM person_snapshot WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal due = rs.getBigDecimal(2);
                    list.add(rs.getDate(1).toLocalDate() + " " + (due == null ? "n/a" : due.toPlainString()));
                }
            }
        }
        return list;
    }

    /**
     * The person's statements still standing (a cancelled one is removed), in the order taken (by
     * id; one taken as of an earlier date comes where it was taken): the date each carries and its
     * due-total ("n/a" for none). Statements a merge or a transfer brought over come where it put them.
     */
    static List<String> statementLinesOf(Connection c, long personId) throws SQLException {
        List<String> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT taken_on, due_total FROM statement WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal due = rs.getBigDecimal(2);
                    list.add(rs.getDate(1).toLocalDate() + " " + (due == null ? "n/a" : due.toPlainString()));
                }
            }
        }
        return list;
    }

    /** The person's past retirements, oldest first. */
    static List<Retirement> retirementsOf(Connection c, long personId) throws SQLException {
        List<Retirement> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_retirement WHERE person_id = ? ORDER BY from_date, id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Retirement(rs.getDate(1).toLocalDate().toString(), rs.getDate(2).toLocalDate().toString()));
                }
            }
        }
        return list;
    }

    /** Selects a person's columns as {@link #personOf} reads them; the caller adds the WHERE clause. */
    static final String PERSON_SELECT =
            "SELECT p.id, p.name, " + Grades.todaySql("p") + ", p.version, "
                    + "(SELECT COUNT(*) FROM statement s WHERE s.person_id = p.id), "
                    + "last.due_total, last.taken_on, p.retired_from, NULL, p.grade, " + PersonTerms.todaySql("p") + ", p.contact, p.origin, p.tags, p.flag_reason, p.flag_until, p.approver FROM person p LEFT JOIN statement last ON last.id = "
                    + "(SELECT MAX(s.id) FROM statement s WHERE s.person_id = p.id) ";

    static Person personOf(Connection c, ResultSet rs) throws SQLException {
        long count = rs.getLong(5);
        BigDecimal total = rs.getBigDecimal(6);
        java.sql.Date on = rs.getDate(7);
        java.sql.Date retired = rs.getDate(8);
        List<Holds.Hold> holds = Holds.of(c, rs.getLong(1));
        return new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), count,
                count == 0 ? null : total == null ? "n/a" : total.toPlainString(),
                on == null ? null : on.toLocalDate().toString(),
                retired == null ? null : retired.toLocalDate().toString(), !holds.isEmpty(),
                Grades.history(c, rs.getLong(1), rs.getString(10)), holds, rs.getObject(11, Integer.class), rs.getString(12),
                aliasesOf(c, rs.getLong(1)), false, rs.getString(13), retirementsOf(c, rs.getLong(1)),
                ClaimController.tagList(rs.getString(14)), snapshotsOf(c, rs.getLong(1)),
                statementLinesOf(c, rs.getLong(1)), rs.getString(15),
                rs.getDate(16) == null ? null : rs.getDate(16).toLocalDate().toString(), rs.getString(17)).withClashing(c);
    }

    /**
     * Body of POST /api/sheets/{id}/people and PUT /api/sheets/{id}/people/{personId}; on a PUT,
     * {@code version} is the version of the person the editor loaded.
     */
    public record PersonRequest(String name, String grade, Long version, String gradeFrom, String terms, String contact,
            String tags, String termsFrom) {

        /** A request without a terms from-date. */
        public PersonRequest(String name, String grade, Long version, String gradeFrom, String terms, String contact,
                String tags) {
            this(name, grade, version, gradeFrom, terms, contact, tags, null);
        }

        /** A request without tags. */
        public PersonRequest(String name, String grade, Long version, String gradeFrom, String terms, String contact) {
            this(name, grade, version, gradeFrom, terms, contact, null);
        }

        /** The tags the request gives: trimmed, lower-cased, without repeats, sorted; empty for none. */
        List<String> tagList() {
            return ClaimController.parseTags(tags);
        }

        /** The contact the request gives, stripped and lower-cased; null when blank. */
        String contactKey() {
            return contact == null || contact.isBlank() ? null : contact.strip().toLowerCase(java.util.Locale.ROOT);
        }

        /** The person's own terms the request gives; null when blank. */
        Integer termsDays() {
            return terms == null || terms.isBlank() ? null : Integer.valueOf(terms.trim());
        }
    }

    /** Body of a refused save of a person someone else saved since the editor loaded it. */
    public record StaleEdit(String error, Person current) {
    }

    /** GET /api/sheets/{id}/people — everyone on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<Person> people = new ArrayList<>();
        try (Connection c = AsOf.connection(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     PERSON_SELECT + "WHERE p.sheet_id = ? ORDER BY p.list_pos, p.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(personOf(c, rs));
                }
            }
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people — add a person. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        PersonRequest body = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            SheetController.today(c, sheet); // refuses an unknown sheet
            try {
                Grades.refuseRetired(c, sheet, body.grade());
            } catch (ConflictResponse e) {
                c.rollback();
                throw e;
            }
            refuseNameInUse(c, sheet, body.name(), null);
            refuseContactInUse(c, sheet, body.contactKey(), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade, terms, contact, tags, list_pos) VALUES (?, ?, ?, ?, ?, ?, "
                    + "(SELECT COALESCE(MAX(e.list_pos), 0) + 1 FROM person e WHERE e.sheet_id = ?))",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, body.name());
                ps.setString(3, body.grade());
                LocalDate termsFrom = termsFrom(body);
                ps.setObject(4, termsFrom == null ? body.termsDays() : null, java.sql.Types.INTEGER);
                ps.setString(5, body.contactKey());
                ps.setString(6, ClaimController.tagText(body.tagList()));
                ps.setString(7, sheet);
                insertOrUpdate(ps);
                long id;
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
                if (termsFrom != null) {
                    PersonTerms.record(c, id, termsFrom, body.termsDays());
                }
                ClaimController.recordTags(c, sheet, body.tagList());
                Person added = lockPerson(c, sheet, id);
                Audit.commitAndRecord(c, addedEntry(sheet, user, body),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                ctx.status(201).json(added);
            }
        }
    }

    /** The PERSON_ADDED audit record for a person added from this (checked) request. */
    static String addedEntry(String sheet, String user, PersonRequest body) {
        List<String> fields = new ArrayList<>(List.of("name=" + body.name(), "grade=" + body.grade()));
        if (body.termsDays() != null) {
            fields.add("terms=" + body.termsDays());
        }
        if (body.contactKey() != null) {
            fields.add("contact=" + body.contactKey());
        }
        if (body.termsDays() != null && termsFrom(body) != null) {
            fields.add("terms-from=" + termsFrom(body));
        }
        return Audit.entry("PERSON_ADDED", sheet, user, fields.toArray(String[]::new));
    }

    /** PUT /api/sheets/{id}/people/{personId} — change a person's name and grade. */
    public static void update(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest body = valid(ctx.bodyAsClass(PersonRequest.class));
        if (body.version() == null) {
            throw new BadRequestResponse("The version of the person being edited is required");
        }
        long next;
        Person current;
        Person saved;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            current = lockPerson(c, sheet, id);
            if (current == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            if (current.version() != body.version()) {
                // someone else saved this person since the editor loaded it: refuse, store nothing
                c.rollback();
                ctx.status(412).json(new StaleEdit(
                        "Someone else has saved this person since you opened it", current));
                return;
            }
            try {
                // a grade left as the row showed it, with no from-date given, is not a choice of it
                if (gradeFrom(body) != null || !body.grade().equals(current.grade())) {
                    Grades.refuseRetired(c, sheet, body.grade());
                }
                refuseNameInUse(c, sheet, body.name(), id);
                for (String alias : current.aliases()) {
                    if (usedInTree(c, sheet, alias)) {
                        throw new ConflictResponse("The person's alias " + alias + " is in use on a sheet of this sheet's tree");
                    }
                }
                refuseContactInUse(c, sheet, body.contactKey(), id);
            } catch (ConflictResponse e) {
                c.rollback();
                throw e;
            }
            next = current.version() + 1;
            // Terms with a from-date are recorded from it, keeping the others; without one they
            // are the person's terms from the beginning of time.
            LocalDate termsFrom = termsFrom(body);
            Integer firstTerms = PersonTerms.first(c, id);
            boolean termsChanged;
            if (body.terms() == null) {
                // a save that does not give the terms (the inline grade) leaves them as they are
                termsFrom = null;
                termsChanged = false;
                body = new PersonRequest(body.name(), body.grade(), body.version(), body.gradeFrom(),
                        firstTerms == null ? "" : firstTerms.toString(), body.contact(), body.tags(), null);
            } else if (termsFrom != null) {
                termsChanged = !PersonTerms.recorded(c, id, termsFrom, body.termsDays());
                PersonTerms.record(c, id, termsFrom, body.termsDays());
            } else {
                // changed from the terms from the beginning of time, or from those in force (as the
                // editor showed them)
                termsChanged = !java.util.Objects.equals(body.termsDays(), firstTerms)
                        || !java.util.Objects.equals(body.termsDays(), current.terms());
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, version = ?, terms = ?, contact = ?, tags = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, body.name());
                ps.setLong(2, next);
                ps.setObject(3, termsFrom == null ? body.termsDays() : firstTerms, java.sql.Types.INTEGER);
                ps.setString(4, body.contactKey());
                ps.setString(5, ClaimController.tagText(body.tagList()));
                ps.setLong(6, id);
                ps.setString(7, sheet);
                insertOrUpdate(ps);
            }
            ClaimController.recordTags(c, sheet, body.tagList());
            // The form's grade is recorded from its from-date (blank: the sheet's today), unless
            // the save leaves the grade as the row showed it with no from-date given.
            LocalDate from = gradeFrom(body);
            if (from != null || !body.grade().equals(current.grade())) {
                Grades.record(c, id, from == null ? SheetController.today(c, sheet) : from, body.grade());
            }
            saved = lockPerson(c, sheet, id);
            List<String> fields = new ArrayList<>(List.of("name=" + body.name(), "grade=" + saved.grade()));
            if (termsChanged) {
                fields.add("terms=" + (saved.terms() == null ? "" : saved.terms()));
            }
            if (!java.util.Objects.equals(body.contactKey(), current.contact())) {
                fields.add("contact=" + (body.contactKey() == null ? "" : body.contactKey()));
            }
            if (termsChanged && termsFrom != null) {
                fields.add("terms-from=" + termsFrom);
            }
            Audit.commitAndRecord(c, Audit.entry("PERSON_EDITED", sheet, user, fields.toArray(String[]::new)),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
        }
        ctx.json(saved);
    }

    /** Body of POST /api/sheets/{id}/people/grade: the people to grade, the grade, and its from-date (blank: today). */
    public record BulkGradeRequest(List<Long> ids, String grade, String from) {
    }

    /** What a bulk grade returns: how many people were changed, and each as they now show, in list order. */
    public record BulkGraded(int changed, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people/grade — give each selected person, in list order, the grade from
     * the from-date (blank: the sheet's today), exactly as the person form would save it with their
     * name and terms unchanged: each is a PERSON_EDITED record followed by its rollup lines. All or
     * nothing: an unknown person, a bad grade or a bad date refuses the lot.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        BulkGradeRequest body = ctx.bodyAsClass(BulkGradeRequest.class);
        if (body == null || body.ids() == null || body.ids().isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        if (body.grade() == null || !Grades.isCode(body.grade())) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        LocalDate given = gradeFrom(new PersonRequest("-", body.grade(), null, body.from(), null, null));
        List<Long> ids = new ArrayList<>(new java.util.TreeSet<>(body.ids()));
        List<Person> people = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        // A viewer, anyone on an archived sheet, or a screen shown as of a date changes nothing: the
        // bulk goes through with no one changed (as a bulk open or settle does).
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.of(ctx) != null) {
                ctx.json(new BulkGraded(0, List.of()));
                return;
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            LocalDate from = given == null ? SheetController.today(c, sheet) : given;
            ids = inListOrder(c, sheet, ids);
            for (long id : ids) {
                Rollup.Snapshot before = Rollup.take(c, sheet);
                Person current = lockPerson(c, sheet, id);
                if (current == null) {
                    c.rollback();
                    throw new NotFoundResponse("No such person");
                }
                if (!Grades.exists(c, sheet, body.grade())) {
                    c.rollback();
                    throw new BadRequestResponse("The grade " + body.grade() + " is not a grade of the sheet");
                }
                if ((given != null || !body.grade().equals(current.grade()))
                        && Grades.isRetired(c, sheet, body.grade())) {
                    c.rollback();
                    throw new ConflictResponse("The grade " + body.grade() + " is retired");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET version = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, current.version() + 1);
                    ps.setLong(2, id);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                // As the person form: a grade left as the row showed it, with no from-date given, records nothing.
                if (given != null || !body.grade().equals(current.grade())) {
                    Grades.record(c, id, from, body.grade());
                }
                Person saved = lockPerson(c, sheet, id);
                people.add(saved);
                lines.add(Audit.entry("PERSON_EDITED", sheet, user, "name=" + saved.name(), "grade=" + saved.grade()));
                lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            }
            Audit.commitAndRecord(c, lines);
        }
        ctx.json(new BulkGraded(people.size(), people));
    }

    /** A statement taken: the person as they now show, and their claims as they now are, newest first. */
    public record StatementTaken(Person person, List<ClaimController.Claim> claims) {
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/statement; a blank or absent {@code asOf} takes it now. */
    public record StatementRequest(String asOf) {
    }

    /**
     * What a statement works out: the claims that count (by id) with the due each is bound to, as
     * shown then, late charge included (null: none), how many counted, and the due-total (null: n/a).
     */
    private record Stated(Map<Long, BigDecimal> figures, int counted, BigDecimal dueTotal) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement — take a statement for the person: record
     * their due-total now, bind each of their claims that counts (SETTLED, or OPEN unless dated within
     * one of their holds and not bound by a statement) to the due it shows now, late charge
     * included (a claim already bound keeps its bound due), and unbind the rest.
     *
     * <p>Given {@code asOf} (on or before the sheet's today; a later date is refused), the statement
     * is taken as the sheet stood at the end of that date ({@link History}): every change made while
     * the sheet's today was on or before it counts and that date stands in for the sheet's today in
     * every figure. The claims of theirs that counted then are bound to their figures then, the rest
     * are unbound, and the statement carries that date and that day's due-total. A person who was not
     * on the sheet then is refused.
     */
    public static void statement(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        String asOfText = null;
        if (!ctx.body().isBlank()) {
            StatementRequest body = ctx.bodyAsClass(StatementRequest.class);
            asOfText = body == null || body.asOf() == null || body.asOf().isBlank() ? null : body.asOf().trim();
        }
        LocalDate asOf = null;
        if (asOfText != null) {
            try {
                asOf = LocalDate.parse(asOfText);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("A statement date is a date as YYYY-MM-DD");
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            if (asOf != null && asOf.isAfter(today)) {
                c.rollback();
                throw new BadRequestResponse("A statement may not be taken as of a date after the sheet's today");
            }
            Person person = lockPerson(c, sheet, id);
            if (person == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            List<ClaimController.Claim> claims = claimsOf(c, sheet, id, true);
            Stated stated;
            if (asOf == null) {
                stated = stated(c, sheet, person, claims, today);
            } else {
                java.sql.Savepoint savepoint = c.setSavepoint();
                try {
                    History.restore(c, sheet, asOf);
                    Person then = lockPerson(c, sheet, id);
                    stated = then == null ? null : stated(c, sheet, then, claimsOf(c, sheet, id, false), asOf);
                } finally {
                    c.rollback(savepoint);
                }
                if (stated == null) {
                    c.rollback();
                    throw new ConflictResponse("The person was not on the sheet then");
                }
            }
            List<ClaimController.Claim> bound = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = ?, stated_due = ? WHERE id = ? AND sheet_id = ?")) {
                for (ClaimController.Claim claim : claims) {
                    boolean counts = stated.figures().containsKey(claim.id());
                    BigDecimal figure = stated.figures().get(claim.id());
                    ps.setBoolean(1, counts);
                    ps.setBigDecimal(2, figure);
                    ps.setLong(3, claim.id());
                    ps.setString(4, sheet);
                    ps.addBatch();
                    bound.add(new ClaimController.Claim(claim.id(), claim.personId(), claim.amount(), claim.date(),
                            claim.note(), claim.status(), claim.number(), claim.settledDue(), claim.openedBy(),
                            counts, ClaimController.plain(figure), claim.corrects(), claim.dueBy(),
                            ClaimLog.of(c, claim.id()), claim.deferredUntil(), claim.proofs(), claim.splitFrom())
                            .withReminded(claim.reminded()).withRef(claim.ref()).withTags(claim.tags()).withEditedBy(claim.editedBy()).withBatch(claim.batch()).withLines(claim.lines()).withWaived(claim.waived()).withPhotoProofs(claim.photoProofs()).withHeld(claim.held()));
                }
                ps.executeBatch();
            }
            BigDecimal dueTotal = stated.dueTotal();
            LocalDate takenOn = asOf == null ? today : asOf;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (sheet_id, person_id, due_total, claims, taken_on, taken_by) "
                            + "VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setBigDecimal(3, dueTotal);
                ps.setInt(4, stated.counted());
                ps.setDate(5, Date.valueOf(takenOn));
                ps.setString(6, user);
                ps.executeUpdate();
            }
            Person now = new Person(person.id(), person.name(), person.grade(), person.version(),
                    person.statementCount() + 1, dueTotal == null ? "n/a" : dueTotal.toPlainString(),
                    takenOn.toString(), person.retiredFrom(), person.held(), person.grades(),
                    person.holds(), person.terms(), person.contact(), person.aliases(), person.clashing(), person.origin(),
                    person.retirements(), person.tags(), person.snapshots(), statementLinesOf(c, person.id()),
                    person.flagReason(), person.flagUntil(), person.approver());
            List<String> fields = new ArrayList<>(List.of("name=" + person.name(),
                    "due-total=" + (dueTotal == null ? "n/a" : dueTotal.toPlainString()),
                    "claims=" + stated.counted()));
            if (asOf != null) {
                fields.add("asof=" + asOf);
            }
            Audit.commitAndRecord(c, Audit.entry("STATEMENT", sheet, user, fields.toArray(String[]::new)),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(new StatementTaken(now, bound));
        }
    }

    /** The person's claims on the sheet, newest first; locked for the transaction when asked. */
    private static List<ClaimController.Claim> claimsOf(Connection c, String sheet, long id, boolean lock)
            throws SQLException {
        List<ClaimController.Claim> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + ClaimController.CLAIM_COLUMNS
                + " FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_seq DESC" + (lock ? " FOR UPDATE" : ""))) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(ClaimController.claimOf(rs));
                }
            }
        }
        return claims;
    }

    /**
     * Works out a statement of the person's claims as the store (and this transaction) holds them,
     * with {@code today} as the sheet's today: which claims count and the figure each is bound to,
     * and the due-total.
     */
    private static Stated stated(Connection c, String sheet, Person person, List<ClaimController.Claim> claims,
            LocalDate today) throws SQLException {
        Late late = Late.of(c, sheet);
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        boolean anyFigure = false;
        int counted = 0;
        LocalDate latest = null; // the date of the person's latest claim that counts
        Map<Long, BigDecimal> figures = new LinkedHashMap<>();
        List<Holds.Hold> holds = person.holds();
        for (ClaimController.Claim claim : claims) {
            // as the totals count them: OPEN, PENDING and SETTLED, but not the unbound open
            // claims of a person whose retirement date has been reached
            boolean counts = Rollup.countsLive(claim, holds,
                    person.retiredFrom() == null ? null : LocalDate.parse(person.retiredFrom()), today);
            if (!counts) {
                continue;
            }
            counted++;
            LocalDate claimDate = LocalDate.parse(claim.date());
            if (latest == null || claimDate.isAfter(latest)) {
                latest = claimDate;
            }
            BigDecimal figure = figureOf(c, sheet, claim, late.rounding());
            // the statement binds the due as shown: a settled claim's frozen due, else its figure
            // (or the due an earlier statement bound) with the late charge on it now and the floor
            BigDecimal due = claim.status().equals("SETTLED") && claim.settledDue() != null
                    ? figure : late.liveDue(claim, figure);
            figures.put(claim.id(), due);
            if (due != null) {
                sum = sum.add(due);
                anyFigure = true;
            }
        }
        // the parts of shared claims, as the totals count them: what the person gives up of their
        // own claims shared with others, and what they take of the claims shared with them
        Rollup.Shared shared = Rollup.shared(c, sheet);
        for (Long claimId : figures.keySet()) {
            BigDecimal out = shared.out().get(claimId);
            if (out != null && figures.get(claimId) != null) {
                sum = sum.subtract(out);
            }
        }
        BigDecimal taken = shared.in().get(person.id());
        if (taken != null) {
            sum = sum.add(taken);
            anyFigure = true;
        }
        // n/a when the grade has no rate today and no claim keeps a figure (as the screen totals it)
        BigDecimal dueTotal = anyFigure
                || ClaimController.dueNow(c, sheet, person.id(), null, BigDecimal.ZERO, today, java.math.RoundingMode.HALF_EVEN) != null ? sum : null;
        BigDecimal cap = late.settings().capOfLatest(latest, today);
        BigDecimal cut = cap == null ? null
                : Rollup.cutTotals(c, sheet).getOrDefault(person.id(), BigDecimal.ZERO.setScale(2));
        return new Stated(figures, counted, Rollup.capped(dueTotal, cap, cut));
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement/cancel — a steward cancels the person's last
     * statement: it is removed, and the claims it bound are live again (a figure an earlier statement
     * bound is not restored). Anyone else is refused (403), as is a person with no statement (409).
     */
    public static void cancelStatement(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new io.javalin.http.ForbiddenResponse("Only a steward can cancel a statement");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Person person = lockPerson(c, sheet, id);
            if (person == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            long statementId;
            BigDecimal dueTotal;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, due_total FROM statement WHERE sheet_id = ? AND person_id = ? "
                            + "ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new io.javalin.http.ConflictResponse("The person has no statement");
                    }
                    statementId = rs.getLong(1);
                    dueTotal = rs.getBigDecimal(2);
                }
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE id = ?")) {
                ps.setLong(1, statementId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE sheet_id = ? AND person_id = ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.executeUpdate();
            }
            List<ClaimController.Claim> claims = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT " + ClaimController.CLAIM_COLUMNS
                    + " FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_seq DESC")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        claims.add(ClaimController.claimOf(rs));
                    }
                }
            }
            List<ClaimController.Claim> withLogs = new ArrayList<>();
            for (ClaimController.Claim claim : claims) {
                withLogs.add(claim.withLog(ClaimLog.of(c, claim.id())));
            }
            Person now = lockPerson(c, sheet, id);
            Audit.commitAndRecord(c, Audit.entry("STATEMENT_CANCELLED", sheet, user, "name=" + person.name(),
                    "due-total=" + (dueTotal == null ? "n/a" : dueTotal.setScale(2).toPlainString())),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(new StatementTaken(now, withLogs));
        }
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/flag; a blank until-date is the sheet's today. */
    public record FlagRequest(String reason, String until) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/flag — a steward flags the person with a reason until a
     * date (default: the sheet's today), replacing any flag they had. While the sheet's today is on or
     * before that date only a steward may open a claim of theirs. Anyone else, or a blank reason, is
     * refused, writing nothing.
     */
    public static void flag(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        FlagRequest body = ctx.bodyAsClass(FlagRequest.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("A flag needs a reason");
        }
        LocalDate until = null;
        if (body.until() != null && !body.until().isBlank()) {
            try {
                until = LocalDate.parse(body.until().trim());
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("A date is YYYY-MM-DD");
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new io.javalin.http.ForbiddenResponse("Only a steward can flag a person");
            }
            if (until == null) {
                until = SheetController.today(c, sheet);
            }
            Person person = lockPerson(c, sheet, id);
            if (person == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET flag_reason = ?, flag_until = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, reason);
                ps.setDate(2, Date.valueOf(until));
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Person now = lockPerson(c, sheet, id);
            Audit.commitAndRecord(c, List.of(Audit.entry("PERSON_FLAGGED", sheet, user,
                    "name=" + person.name(), "reason=" + reason, "until=" + until)));
            ctx.json(now);
        }
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/approver; a blank user clears it. */
    public record ApproverRequest(String user) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/approver — sets the person's approver, a user name who
     * may approve or reject the person's PENDING claims as a steward may (APPROVER_SET); a blank
     * name clears it. An unknown person is refused, writing nothing.
     */
    public static void setApprover(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        ApproverRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ApproverRequest.class);
        String approver = body == null || body.user() == null ? "" : body.user().trim();
        if (approver.length() > 100) {
            throw new BadRequestResponse("An approver's name is at most 100 characters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Person person = lockPerson(c, sheet, id);
            if (person == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET approver = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, approver.isEmpty() ? null : approver);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Person now = lockPerson(c, sheet, id);
            Audit.commitAndRecord(c, List.of(Audit.entry("APPROVER_SET", sheet, user,
                    "name=" + person.name(), "user=" + approver)));
            ctx.json(now);
        }
    }

    /** Whether the user name is the person's approver on the sheet. */
    static boolean isApprover(Connection c, String sheet, String user, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT approver FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && user.equals(rs.getString(1));
            }
        }
    }

    /**
     * Refuses (403) opening a claim of the person while a flag on them is in force (the sheet's today
     * on or before its until-date) unless the user is a steward; the transaction is rolled back.
     */
    static void refuseIfFlagged(Connection c, String sheet, String user, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT flag_reason, flag_until FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getString(1) == null || rs.getDate(2) == null) {
                    return;
                }
                LocalDate until = rs.getDate(2).toLocalDate();
                if (SheetController.today(c, sheet).isAfter(until)
                        || SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    return;
                }
                String reason = rs.getString(1);
                c.rollback();
                throw new io.javalin.http.ForbiddenResponse("This person is flagged (" + reason
                        + ") until " + until + ": only a steward may open their claims");
            }
        }
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/retire; a blank date is the sheet's today. */
    public record RetireRequest(String from) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire — retire the person from a date (default: the
     * sheet's today). No claim of theirs may be dated after it; from the day it is reached, their OPEN
     * and PENDING claims count in no live total unless a statement binds them (their SETTLED ones still count).
     */
    public static void retire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        RetireRequest body = ctx.bodyAsClass(RetireRequest.class);
        LocalDate from = null;
        if (body != null && body.from() != null && !body.from().isBlank()) {
            try {
                from = LocalDate.parse(body.from().trim());
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("A date is YYYY-MM-DD");
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            if (from == null) {
                from = today;
            }
            Person person = lockPerson(c, sheet, id);
            if (person == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(from));
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("PERSON_RETIRED", sheet, user,
                    "name=" + person.name(), "from=" + from),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(new Person(person.id(), person.name(), person.grade(), person.version(),
                    person.statementCount(), person.statedTotal(), person.statementDate(), from.toString(),
                    person.held(), person.grades(), person.holds(), person.terms(), person.contact(), person.aliases(), person.clashing(), person.origin(),
                    person.retirements(), person.tags(), person.snapshots(), person.statementLines(),
                    person.flagReason(), person.flagUntil(), person.approver()));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unretire — unretire a retired person on the sheet's
     * today: they are no longer retired, and the retirement is kept as a past one, from its from-date
     * to today. Anyone not retired is refused, writing nothing.
     */
    public static void unretire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            Person person = lockPerson(c, sheet, id);
            if (person == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            if (!person.retired()) {
                c.rollback();
                throw new ConflictResponse("This person is not retired");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_retirement (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
                ps.setLong(1, id);
                ps.setDate(2, Date.valueOf(LocalDate.parse(person.retiredFrom())));
                ps.setDate(3, Date.valueOf(today));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = NULL WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Person now = lockPerson(c, sheet, id);
            Audit.commitAndRecord(c, Audit.entry("PERSON_UNRETIRED", sheet, user,
                    "name=" + person.name(), "on=" + today),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(now);
        }
    }

    /** Body of POST /api/sheets/{id}/people/retire: the people to retire and the from-date (blank: today). */
    public record BulkRetireRequest(List<Long> ids, String from) {
    }

    /** What a bulk retire returns: how many people were retired, and each as they now show, in list order. */
    public record BulkRetired(int retired, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people/retire — retire each selected person, in list order, from the
     * from-date (blank: the sheet's today), exactly as the row's retire does: each is a PERSON_RETIRED
     * record followed by its rollup lines. All or nothing: an unknown person or a bad date refuses
     * the lot. A viewer, anyone on an archived sheet, or a screen shown as of a date retires no one.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        BulkRetireRequest body = ctx.bodyAsClass(BulkRetireRequest.class);
        if (body == null || body.ids() == null || body.ids().isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        LocalDate given = null;
        if (body.from() != null && !body.from().isBlank()) {
            try {
                given = LocalDate.parse(body.from().trim());
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("A date is YYYY-MM-DD");
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.of(ctx) != null) {
                ctx.json(new BulkRetired(0, List.of()));
                return;
            }
        }
        List<Person> people = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            LocalDate from = given == null ? SheetController.today(c, sheet) : given;
            List<Long> ids = inListOrder(c, sheet, new ArrayList<>(new java.util.TreeSet<>(body.ids())));
            for (long id : ids) {
                Rollup.Snapshot before = Rollup.take(c, sheet);
                Person person = lockPerson(c, sheet, id);
                if (person == null) {
                    c.rollback();
                    throw new NotFoundResponse("No such person");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setDate(1, Date.valueOf(from));
                    ps.setLong(2, id);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                people.add(lockPerson(c, sheet, id));
                lines.add(Audit.entry("PERSON_RETIRED", sheet, user, "name=" + person.name(), "from=" + from));
                lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            }
            Audit.commitAndRecord(c, lines);
        }
        ctx.json(new BulkRetired(people.size(), people));
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/move: {@code up} or {@code down}. */
    public record MoveRequest(String direction) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/move — swap the person with the one above ({@code up})
     * or below ({@code down}) them in the list. The top person cannot move up nor the bottom one
     * down. Answers everyone on the sheet in their new order.
     */
    public static void move(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        MoveRequest body = ctx.bodyAsClass(MoveRequest.class);
        String direction = body == null ? null : body.direction();
        if (!"up".equals(direction) && !"down".equals(direction)) {
            throw new BadRequestResponse("A person moves up or down");
        }
        boolean up = direction.equals("up");
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            List<long[]> order = new ArrayList<>(); // id, list_pos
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
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            int other = up ? at - 1 : at + 1;
            if (other < 0 || other >= order.size()) {
                c.rollback();
                throw new BadRequestResponse(up ? "The top person cannot move up" : "The bottom person cannot move down");
            }
            // positions may repeat (they never should): renumber the list, then swap the two
            try (PreparedStatement ps = c.prepareStatement("UPDATE person SET list_pos = ? WHERE id = ?")) {
                java.util.Collections.swap(order, at, other);
                for (int i = 0; i < order.size(); i++) {
                    if (order.get(i)[1] != i + 1) {
                        ps.setLong(1, i + 1);
                        ps.setLong(2, order.get(i)[0]);
                        ps.addBatch();
                    }
                }
                ps.executeBatch();
            }
            String name;
            try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    name = rs.getString(1);
                }
            }
            Audit.commitAndRecord(c, Audit.entry("PERSON_MOVED", sheet, user,
                    "name=" + name, "position=" + (other + 1)));
        }
        list(ctx);
    }

    /**
     * Body of POST /api/sheets/{id}/people/{personId}/hold: the hold's from-date (blank: the sheet's
     * today) and to-date (blank: no end), YYYY-MM-DD.
     */
    public record HoldRequest(String from, String to) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold — add a hold for the person from a from-date to an
     * optional to-date, both inclusive. Their OPEN claims dated within it count in no live total,
     * unless a statement binds them; their other claims still count. A person may have several
     * holds; one ends on its to-date. Refuses a to-date before the from-date.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        HoldRequest body = ctx.bodyAsClass(HoldRequest.class);
        LocalDate from = body == null ? null : date(body.from());
        LocalDate to = body == null ? null : date(body.to());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            if (from == null) {
                from = SheetController.today(c, sheet);
            }
            if (to != null && to.isBefore(from)) {
                c.rollback();
                throw new BadRequestResponse("A hold's to-date is on or after its from-date");
            }
            Person person = lockPerson(c, sheet, id);
            if (person == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            Holds.add(c, id, from, to);
            Person saved = lockPerson(c, sheet, id);
            Audit.commitAndRecord(c, Audit.entry("PERSON_HELD", sheet, user,
                    "name=" + person.name(), "from=" + from),
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(saved);
        }
    }

    /** Body of POST /api/sheets/{id}/people/hold: the people to hold, the from-date (blank: today) and to-date (blank: no end). */
    public record BulkHoldRequest(List<Long> ids, String from, String to) {
    }

    /** What a bulk hold returns: how many people were held, and each as they now show, in list order. */
    public record BulkHeld(int held, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people/hold — add the hold to each selected person, in list order, from
     * the from-date (blank: the sheet's today) to the optional to-date, exactly as the row's hold
     * does: each is a PERSON_HELD record followed by its rollup lines. All or nothing: an unknown
     * person, a bad date or a to-date before the from-date refuses the lot. A viewer, anyone on an
     * archived sheet, or a screen shown as of a date holds no one.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        BulkHoldRequest body = ctx.bodyAsClass(BulkHoldRequest.class);
        if (body == null || body.ids() == null || body.ids().isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        LocalDate given = date(body.from());
        LocalDate to = date(body.to());
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user) || SheetController.isArchived(c, sheet)
                    || AsOf.of(ctx) != null) {
                ctx.json(new BulkHeld(0, List.of()));
                return;
            }
        }
        List<Person> people = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            LocalDate from = given == null ? SheetController.today(c, sheet) : given;
            if (to != null && to.isBefore(from)) {
                c.rollback();
                throw new BadRequestResponse("A hold's to-date is on or after its from-date");
            }
            List<Long> ids = inListOrder(c, sheet, new ArrayList<>(new java.util.TreeSet<>(body.ids())));
            for (long id : ids) {
                Rollup.Snapshot before = Rollup.take(c, sheet);
                Person person = lockPerson(c, sheet, id);
                if (person == null) {
                    c.rollback();
                    throw new NotFoundResponse("No such person");
                }
                Holds.add(c, id, from, to);
                people.add(lockPerson(c, sheet, id));
                lines.add(Audit.entry("PERSON_HELD", sheet, user, "name=" + person.name(), "from=" + from));
                lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            }
            Audit.commitAndRecord(c, lines);
        }
        ctx.json(new BulkHeld(people.size(), people));
    }

    /** A date the request gives; null when blank. A bad date is refused. */
    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("A date is YYYY-MM-DD");
        }
    }

    /**
     * Refuses a claim of the person dated after their retirement date (a retired person's claims
     * may be dated on or before it).
     */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Date retired = rs.getDate(1);
                    if (retired != null && date.isAfter(retired.toLocalDate())) {
                        c.rollback();
                        throw new ConflictResponse("This person is retired from " + retired.toLocalDate()
                                + "; no claim of theirs may be dated after it");
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_retirement WHERE person_id = ? AND from_date < ? AND to_date > ? "
                        + "ORDER BY from_date, id")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    c.rollback();
                    throw new ConflictResponse("This person was retired from " + rs.getDate(1).toLocalDate()
                            + " to " + rs.getDate(2).toLocalDate() + "; no claim of theirs may be dated between");
                }
            }
        }
    }

    /**
     * A counting claim's figure as the screen shows it now: a settled claim's fixed due; else the
     * figure its last statement bound it to; else its amount at its person's grade's rate in force
     * on its date. Null when it has none (n/a).
     */
    private static BigDecimal figureOf(Connection c, String sheet, ClaimController.Claim claim, Rounding rounding)
            throws SQLException {
        if (claim.status().equals("SETTLED") && claim.settledDue() != null) {
            return new BigDecimal(claim.settledDue());
        }
        if (Rollup.boundByStatement(claim)) {
            return claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
        }
        return ClaimController.dueNow(c, sheet, claim.personId(), claim.id(), new BigDecimal(claim.amount()),
                LocalDate.parse(claim.date()), rounding.modeOf(claim));
    }

    /** The person as stored, locked for update until the transaction ends; null when there is none. */
    static Person lockPerson(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(PERSON_SELECT + "WHERE p.id = ? AND p.sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? personOf(c, rs) : null;
            }
        }
    }

    /**
     * Refuses a name another person on the sheet (other than {@code exceptId}) already has, or that
     * any alias on the sheet equals (names and aliases share one uniqueness), or that any person on
     * another sheet of the sheet's tree (other than {@code exceptId}) has as a name or alias.
     */
    static void refuseNameInUse(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ? "
                        + "UNION ALL SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            ps.setString(4, sheet);
            ps.setString(5, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("That name is already in use on this sheet");
                }
            }
        }
        if (usedOn(c, Parents.tree(c, sheet), name, exceptId)) {
            throw new ConflictResponse("That name is already in use on a sheet of this sheet's tree");
        }
    }

    /** Whether any other sheet of the sheet's tree (see {@link Parents#tree}) uses this name as a name or alias. */
    static boolean usedInTree(Connection c, String sheet, String name) throws SQLException {
        return usedOn(c, Parents.tree(c, sheet), name, null);
    }

    /** Whether any person on these sheets (other than {@code exceptId}) has this name or alias. */
    private static boolean usedOn(Connection c, List<String> sheets, String name, Long exceptId) throws SQLException {
        if (sheets.isEmpty()) {
            return false;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ? "
                        + "UNION ALL SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?) AND person_id <> ?")) {
            for (String other : sheets) {
                ps.setString(1, other);
                ps.setString(2, name.strip());
                ps.setLong(3, exceptId == null ? -1 : exceptId);
                ps.setString(4, other);
                ps.setString(5, name.strip());
                ps.setLong(6, exceptId == null ? -1 : exceptId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Refuses a name or alias any other sheet of the sheet's tree already uses as a name or alias. */
    static void refuseNameInTree(Connection c, String sheet, String name) throws SQLException {
        if (usedInTree(c, sheet, name)) {
            throw new ConflictResponse("That name is already in use on a sheet of this sheet's tree");
        }
    }

    /** Whether the person's name or one of their aliases is used by another sheet of their sheet's tree. */
    static boolean clashing(Connection c, String sheet, String name, List<String> aliases) throws SQLException {
        List<String> tree = Parents.tree(c, sheet);
        if (usedOn(c, tree, name, null)) {
            return true;
        }
        for (String alias : aliases) {
            if (usedOn(c, tree, alias, null)) {
                return true;
            }
        }
        return false;
    }

    /** The person's aliases, sorted as names are compared (regardless of case). */
    static List<String> aliasesOf(Connection c, long personId) throws SQLException {
        List<String> aliases = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT alias FROM person_alias WHERE person_id = ? ORDER BY alias_key, alias")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.add(rs.getString(1));
                }
            }
        }
        return aliases;
    }

    /**
     * The id of the person on the sheet whose name or one of whose aliases is {@code name}
     * (regardless of case); null when none.
     */
    static Long findByNameOrAlias(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?) "
                        + "UNION ALL SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.strip());
            ps.setString(3, sheet);
            ps.setString(4, name.strip());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/aliases. */
    public record AliasRequest(String alias) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/aliases — give the person another name they go by.
     * A blank alias is refused, as is one equal (regardless of case) to any name or alias on the sheet.
     */
    public static void addAlias(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        AliasRequest body = ctx.bodyAsClass(AliasRequest.class);
        if (body == null || body.alias() == null || body.alias().isBlank()) {
            throw new BadRequestResponse("An alias is required");
        }
        String alias = body.alias().strip();
        if (alias.length() > 200) {
            throw new BadRequestResponse("An alias is at most 200 characters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                Person person = lockPerson(c, sheet, id);
                if (person == null) {
                    throw new NotFoundResponse("No such person");
                }
                refuseNameInUse(c, sheet, alias, null);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, id);
                    ps.setString(3, alias);
                    insertOrUpdate(ps);
                }
                Person saved = lockPerson(c, sheet, id);
                Audit.commitAndRecord(c, Audit.entry("PERSON_ALIAS_ADDED", sheet, user,
                        "name=" + person.name(), "alias=" + alias));
                ctx.status(201).json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The ids in the sheet's list order (by place in the list); ids not on the sheet keep their order, last. */
    static List<Long> inListOrder(Connection c, String sheet, List<Long> ids) throws SQLException {
        java.util.Map<Long, Long> pos = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, list_pos FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pos.put(rs.getLong(1), rs.getLong(2));
                }
            }
        }
        List<Long> sorted = new ArrayList<>(ids);
        sorted.sort(java.util.Comparator.comparingLong((Long id) -> pos.getOrDefault(id, Long.MAX_VALUE)));
        return sorted;
    }

    /** Refuses a contact another person on the sheet (other than {@code exceptId}) already has; none is never refused. */
    static void refuseContactInUse(Connection c, String sheet, String contact, Long exceptId)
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

    /** Runs the write; a name taken concurrently (the unique constraint) is refused as a conflict. */
    static int insertOrUpdate(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new ConflictResponse("That name or contact is already in use on this sheet");
            }
            throw e;
        }
    }

    /** Checks the request, returning it with the name's surrounding spaces removed. */
    static PersonRequest valid(PersonRequest body) {
        if (body == null || body.name() == null || body.name().isBlank()) {
            throw new BadRequestResponse("A name is required");
        }
        body = new PersonRequest(body.name().strip(), body.grade(), body.version(), body.gradeFrom(), body.terms(), body.contact(), body.tags(), body.termsFrom());
        body.tagList(); // refuses an over-long tag
        if (body.name().length() > 200) {
            throw new BadRequestResponse("A name is at most 200 characters");
        }
        if (body.grade() == null || !Grades.isCode(body.grade())) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        gradeFrom(body);
        termsFrom(body);
        if (body.contactKey() != null && body.contactKey().length() > 320) {
            throw new BadRequestResponse("A contact is at most 320 characters");
        }
        if (body.terms() != null && !body.terms().isBlank() && !TERMS.matcher(body.terms().trim()).matches()) {
            throw new BadRequestResponse("Terms are a whole number of days, 0 or more");
        }
        return body;
    }

    /** The from-date the request gives its grade; null when blank. A bad date is refused. */
    static LocalDate gradeFrom(PersonRequest body) {
        if (body.gradeFrom() == null || body.gradeFrom().isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(body.gradeFrom().trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("A from-date is YYYY-MM-DD");
        }
    }

    /** The from-date the request gives its terms; null when blank. A bad date is refused. */
    static LocalDate termsFrom(PersonRequest body) {
        if (body.termsFrom() == null || body.termsFrom().isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(body.termsFrom().trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("A terms from-date is YYYY-MM-DD");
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
