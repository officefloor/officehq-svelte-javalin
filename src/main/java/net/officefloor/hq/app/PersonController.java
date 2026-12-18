package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * People on a sheet: each has a name and a grade (A, B, C or one added on the sheet). They are listed by their position
 * ({@code list_position}): a new person goes to the end, and moving a person up or down swaps them
 * with the one above or below ({@link #move}).
 *
 * <p>A person's grade is dated ({@code person_grade}): the first grade they were given applies from
 * the beginning of time, and each save records the form's grade from its from-date (the sheet's
 * today when blank), replacing one recorded from the same date and keeping the others — except
 * that a save leaving the grade as the row showed it (the grade in force on the sheet's today),
 * with the from-date blank, records nothing. The grade in force on a date is the one whose
 * from-date is the latest on or before it: a claim's rate is that of the grade in force on its
 * date; the list shows, and PERSON_EDITED carries, the one in force on the sheet's today. A name is required, stored without surrounding spaces, and unique on the sheet
 * compared without regard to case; adding or editing to a name already in use, as a name or as an
 * alias ({@link AliasController}), is refused (409).
 *
 * <p>A person may have terms of their own (a whole number of days; blank for none), dated: a save
 * with terms and a from-date records them from that date (replacing those recorded from the same
 * date, keeping the others); a save with no from-date records them, or clears them when blank, from
 * the beginning of time. A claim of theirs is due that many business days after its date, with the
 * terms in force on it (the latest from-date on or before it, else those from the beginning of
 * time), ahead of their grade's and the sheet's terms; none in force means the grade's or the
 * sheet's. The list shows, and PERSON_EDITED carries, the terms in force on the sheet's today.
 */
public final class PersonController {

    /** A grade as typed: one to three capital letters; whether it is one of the sheet's is checked when chosen. */
    private static final java.util.regex.Pattern GRADE = java.util.regex.Pattern.compile("[A-Z]{1,3}");

    private PersonController() {
    }

    /** A grade recorded for a person from a date; {@code from} is null when it applies from the start. */
    record DatedGrade(String from, String grade) {
    }

    /** A hold on a person from a date, to a date (inclusive; null: open-ended). */
    record Hold(String from, String to) {
    }

    /** A past retirement: from its retired-from date to the day the person was unretired. */
    record Retirement(String from, String to) {
    }

    /** A snapshot: the day being left when the sheet's today changed, and the person's due-total then. */
    record SnapshotLine(String day, String dueTotal) {
    }

    record Person(long id, String name, String grade, // the grade in force on the sheet's today
            List<DatedGrade> grades, // every grade recorded, by from-date (the first from the start)
            int version,
            int statementCount, // how many statements have been taken
            String statedTotal, // the last statement's due-total; null before the first
            String statementDate, // the sheet's today when the last statement was taken
            String retiredFrom, // the date the person is retired from; null while not retired
            List<Hold> holds, // their holds, by from-date: OPEN claims dated within one, and not
                              // bound by a statement, count in no live total
            Integer terms, // their own terms in days; null for none
            String contact, // their contact, trimmed and lower-cased; null for none
            boolean clashing, // their name or an alias is in use on another sheet of the tree
            String origin, // the sheet they were transferred from; null for anyone else
            List<Retirement> retirements, // their past retirements, oldest first
            String tags, // their tags, sorted and comma separated ("a,b"); null when they have none
            List<SnapshotLine> snapshots, // a line per SNAPSHOT written for them, oldest first
            List<StatementLine> statements, // a line per statement still standing, by date (then order taken)
            String flag, // a steward's flag reason while in force on the sheet's today; null otherwise
            String approver) { // the user who may approve or reject their PENDING claims; null for none

        /** Whether the person has any hold. */
        public boolean held() {
            return !holds.isEmpty();
        }

        /** Set, the person counts as retired at once, whatever the date. */
        public boolean retired() {
            return retiredFrom != null;
        }

        Person withGrades(List<DatedGrade> list) {
            return new Person(id, name, grade, list, version, statementCount, statedTotal, statementDate,
                    retiredFrom, holds, terms, contact, clashing, origin, retirements, tags, snapshots, statements, flag, approver);
        }

        Person withHolds(List<Hold> list) {
            return new Person(id, name, grade, grades, version, statementCount, statedTotal, statementDate,
                    retiredFrom, list, terms, contact, clashing, origin, retirements, tags, snapshots, statements, flag, approver);
        }

        Person withClashing(boolean value) {
            return new Person(id, name, grade, grades, version, statementCount, statedTotal, statementDate,
                    retiredFrom, holds, terms, contact, value, origin, retirements, tags, snapshots, statements, flag, approver);
        }

        Person withSnapshots(List<SnapshotLine> list) {
            return new Person(id, name, grade, grades, version, statementCount, statedTotal, statementDate,
                    retiredFrom, holds, terms, contact, clashing, origin, retirements, tags, list, statements, flag, approver);
        }

        Person withStatements(List<StatementLine> list) {
            return new Person(id, name, grade, grades, version, statementCount, statedTotal, statementDate,
                    retiredFrom, holds, terms, contact, clashing, origin, retirements, tags, snapshots, list, flag, approver);
        }

        Person withRetirements(List<Retirement> list) {
            return new Person(id, name, grade, grades, version, statementCount, statedTotal, statementDate,
                    retiredFrom, holds, terms, contact, clashing, origin, list, tags, snapshots, statements, flag, approver);
        }
    }

    /**
     * SQL true when the claim {@code claim} (its alias) belongs to a person whose retirement date has
     * been reached: the sheet's today is on or after it.
     */
    static String retiredReached(String claim) {
        return "EXISTS (SELECT 1 FROM person rp JOIN sheet rs ON rs.id = rp.sheet_id WHERE rp.id = " + claim
                + ".person_id AND rp.retired_from IS NOT NULL AND rp.retired_from <= rs.today)";
    }

    /**
     * SQL true when the claim {@code claim} (its alias) counts in the live totals: SETTLED, or open
     * (OPEN or PENDING) and either bound by a statement or its person's retirement date not yet reached
     * (a hold no longer takes a claim out of any total: it only affects pool cuts) ({@link #retiredReached});
     * and not deferred ({@link #deferred}).
     */
    static String countsLive(String claim) {
        return "((" + claim + ".status = 'SETTLED' OR (" + claim + ".status IN ('OPEN', 'PENDING') AND (("
                + claim + ".stated) OR (NOT " + retiredReached(claim) + "))))"
                + " AND NOT " + deferred(claim) + ")";
    }

    /**
     * SQL true when the claim {@code claim} (its alias) counts in claimed: as {@link #countsLive}.
     */
    static String countsClaimed(String claim) {
        return "((" + claim + ".status = 'SETTLED' OR (" + claim + ".status IN ('OPEN', 'PENDING') AND (("
                + claim + ".stated) OR (NOT " + retiredReached(claim) + "))))"
                + " AND NOT " + deferred(claim) + ")";
    }

    /**
     * SQL true when the claim {@code claim} (its alias) is deferred now: deferred to a date after the
     * sheet's today and not bound by a statement. It then counts in no total, is not overdue and is left
     * unbound by a statement. A claim deferred while a statement binds it keeps counting (and can be
     * settled) while bound; the deferral takes effect once the binding ends (the statement is cancelled,
     * or the next one leaves it unbound), whatever it became meanwhile (OPEN, PENDING or SETTLED).
     */
    static String deferred(String claim) {
        return "(" + claim + ".status IN ('OPEN', 'PENDING', 'SETTLED') AND NOT " + claim + ".stated AND "
                + claim + ".deferred_until IS NOT NULL AND " + claim
                + ".deferred_until > (SELECT s.today FROM sheet s WHERE s.id = " + claim + ".sheet_id))";
    }

    /** Every hold on the sheet's people, by person, each list by from-date. */
    static Map<Long, List<Hold>> holds(Connection c, String sheet) throws SQLException {
        Map<Long, List<Hold>> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.person_id, h.from_date, h.to_date FROM person_hold h JOIN person p ON p.id = h.person_id "
                        + "WHERE p.sheet_id = ? ORDER BY h.person_id, h.from_date, h.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date to = rs.getDate(3);
                    by.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Hold(
                            rs.getDate(2).toLocalDate().toString(), to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        return by;
    }

    /** Every snapshot of the sheet's people, by person, each list oldest first. */
    static Map<Long, List<SnapshotLine>> snapshots(Connection c, String sheet) throws SQLException {
        Map<Long, List<SnapshotLine>> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, snapshot_day, due_total FROM person_snapshot WHERE sheet_id = ? ORDER BY person_id, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(
                            new SnapshotLine(rs.getDate(2).toLocalDate().toString(), rs.getString(3)));
                }
            }
        }
        return by;
    }

    /** A statement still standing: its date and its due-total ('n/a' when it had none). */
    record StatementLine(String date, String dueTotal) {
    }

    /**
     * Every standing statement of the sheet's people, by person, each list in the order taken: by the day
     * it was taken, then in the order kept (so those a merge or transfer brought over fall in among them
     * by that day, and one taken as of an earlier date stays where it was taken).
     */
    static Map<Long, List<StatementLine>> statements(Connection c, String sheet) throws SQLException {
        Map<Long, List<StatementLine>> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, statement_date, due_total FROM statement WHERE sheet_id = ? "
                        + "ORDER BY person_id, taken_on, seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(
                            new StatementLine(rs.getDate(2).toLocalDate().toString(), rs.getString(3)));
                }
            }
        }
        return by;
    }

    /** Record a snapshot of the person's due-total on the day being left. */
    static void snapshot(Connection c, String sheet, long personId, LocalDate day, String dueTotal) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_snapshot (sheet_id, person_id, snapshot_day, due_total) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, java.sql.Date.valueOf(day));
            ps.setString(4, dueTotal);
            ps.executeUpdate();
        }
    }

    /** Every past retirement of the sheet's people, by person, each list oldest first. */
    static Map<Long, List<Retirement>> retirements(Connection c, String sheet) throws SQLException {
        Map<Long, List<Retirement>> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.person_id, r.from_date, r.to_date FROM person_retirement r JOIN person p ON p.id = r.person_id "
                        + "WHERE p.sheet_id = ? ORDER BY r.person_id, r.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Retirement(
                            rs.getDate(2).toLocalDate().toString(), rs.getDate(3).toLocalDate().toString()));
                }
            }
        }
        return by;
    }

    private static List<Retirement> retirements(Connection c, long personId) throws SQLException {
        List<Retirement> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_retirement WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Retirement(rs.getDate(1).toLocalDate().toString(),
                            rs.getDate(2).toLocalDate().toString()));
                }
            }
        }
        return list;
    }

    private static List<Hold> holds(Connection c, long personId) throws SQLException {
        List<Hold> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_hold WHERE person_id = ? ORDER BY from_date, id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date to = rs.getDate(2);
                    list.add(new Hold(rs.getDate(1).toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        return list;
    }

    /**
     * SQL for the grade in force on {@code date} for the person {@code personId} (both SQL
     * expressions): the one recorded with the latest from-date on or before it.
     */
    static String gradeOn(String personId, String date) {
        return "(SELECT g.grade FROM person_grade g WHERE g.person_id = " + personId
                + " AND g.from_key <= " + date + " ORDER BY g.from_key DESC FETCH FIRST 1 ROW ONLY)";
    }

    /** The grade in force on {@code date} for the person, read from the store; null when there is none. */
    static String gradeOn(Connection c, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + gradeOn("?", "?") + " FROM DUAL")) {
            ps.setLong(1, personId);
            ps.setDate(2, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The grade in force on {@code date} among a person's recorded grades; null when there are none. */
    static String gradeOn(List<DatedGrade> grades, LocalDate date) {
        DatedGrade best = null;
        LocalDate bestKey = null;
        for (DatedGrade g : grades) {
            LocalDate key = g.from() == null ? LocalDate.MIN : LocalDate.parse(g.from());
            if (key.isAfter(date)) {
                continue;
            }
            if (best == null || key.isAfter(bestKey)) {
                best = g;
                bestKey = key;
            }
        }
        return best == null ? null : best.grade();
    }

    /** Every grade recorded for the sheet's people, by person, each list by from-date. */
    static Map<Long, List<DatedGrade>> grades(Connection c, String sheet) throws SQLException {
        Map<Long, List<DatedGrade>> by = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.person_id, g.from_date, g.grade FROM person_grade g JOIN person p ON p.id = g.person_id "
                        + "WHERE p.sheet_id = ? ORDER BY g.person_id, g.from_key")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date from = rs.getDate(2);
                    by.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(
                            new DatedGrade(from == null ? null : from.toLocalDate().toString(), rs.getString(3)));
                }
            }
        }
        return by;
    }

    private static List<DatedGrade> grades(Connection c, long personId) throws SQLException {
        List<DatedGrade> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, grade FROM person_grade WHERE person_id = ? ORDER BY from_key")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date from = rs.getDate(1);
                    list.add(new DatedGrade(from == null ? null : from.toLocalDate().toString(), rs.getString(2)));
                }
            }
        }
        return list;
    }

    /** Record the person's grade from a date (null: from the start), replacing one from the same date. */
    private static void recordGrade(Connection c, long personId, LocalDate from, String grade) throws SQLException {
        java.sql.Date date = from == null ? null : java.sql.Date.valueOf(from);
        try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    History.grade(c, rs.getString(1), personId, date, grade);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_grade SET grade = ? WHERE person_id = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, grade);
            ps.setLong(2, personId);
            ps.setDate(3, date);
            if (ps.executeUpdate() > 0) {
                return;
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (person_id, from_date, grade) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, date);
            ps.setString(3, grade);
            ps.executeUpdate();
        }
    }

    private static final String COLUMNS =
            "id, name, " + gradeOn("person.id", "(SELECT s.today FROM sheet s WHERE s.id = person.sheet_id)")
            + ", version, statement_count, stated_total, statement_date, retired_from, "
            + termsOnSql("person", "(SELECT s.today FROM sheet s WHERE s.id = person.sheet_id)")
            + ", contact, origin_sheet, tags, "
            + "CASE WHEN flag_until >= (SELECT s.today FROM sheet s WHERE s.id = person.sheet_id) THEN flag_reason END, approver FROM person";

    /**
     * SQL for the person's own terms in force on {@code date} (an SQL expression): those of the
     * latest from-date on or before it, else those from the beginning of time; null for none.
     */
    static String termsOnSql(String person, String date) {
        return "CASE WHEN EXISTS (SELECT 1 FROM person_terms t WHERE t.person_id = " + person + ".id AND t.from_date <= "
                + date + ") THEN (SELECT t.terms FROM person_terms t WHERE t.person_id = " + person
                + ".id AND t.from_date <= " + date + " ORDER BY t.from_date DESC LIMIT 1) ELSE " + person + ".terms END";
    }

    /** The person's own terms in force on a date; null for none. */
    static Integer termsOn(Connection c, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + termsOnSql("person", "?") + " FROM person WHERE person.id = ?")) {
            ps.setDate(1, java.sql.Date.valueOf(date));
            ps.setDate(2, java.sql.Date.valueOf(date));
            ps.setLong(3, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? (Integer) rs.getObject(1) : null;
            }
        }
    }

    /** The terms recorded for the person from the beginning of time (null for none). */
    private static Integer baseTerms(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? (Integer) rs.getObject(1) : null;
            }
        }
    }

    /** The terms recorded for the person from a date: empty when none is recorded from it (the value may be null). */
    private static java.util.Optional<java.util.Optional<Integer>> datedTerms(Connection c, long personId, LocalDate from)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms FROM person_terms WHERE person_id = ? AND from_date = ?")) {
            ps.setLong(1, personId);
            ps.setDate(2, java.sql.Date.valueOf(from));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? java.util.Optional.of(java.util.Optional.ofNullable((Integer) rs.getObject(1)))
                        : java.util.Optional.empty();
            }
        }
    }

    /** Record the person's terms (null: none) from a date, replacing those recorded from it. */
    private static void recordTerms(Connection c, long personId, LocalDate from, Integer terms) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO person_terms (person_id, from_date, terms) KEY (person_id, from_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, java.sql.Date.valueOf(from));
            ps.setObject(3, terms, java.sql.Types.INTEGER);
            ps.executeUpdate();
        }
    }

    private static Person person(ResultSet rs) throws SQLException {
        java.sql.Date date = rs.getDate(7);
        java.sql.Date retired = rs.getDate(8);
        return new Person(rs.getLong(1), rs.getString(2), rs.getString(3), List.of(), rs.getInt(4), rs.getInt(5),
                rs.getString(6), date == null ? null : date.toLocalDate().toString(),
                retired == null ? null : retired.toLocalDate().toString(), List.of(), (Integer) rs.getObject(9),
                rs.getString(10), false, rs.getString(11), List.of(), rs.getString(12), List.of(), List.of(), rs.getString(13), rs.getString(14));
    }

    /** The person as the store holds them now; refused when there is no such person. */
    static Person find(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person on this sheet");
                }
                return person(rs).withGrades(grades(c, personId)).withHolds(holds(c, personId))
                        .withRetirements(retirements(c, personId))
                        .withSnapshots(snapshots(c, sheet).getOrDefault(personId, List.of()))
                        .withStatements(statements(c, sheet).getOrDefault(personId, List.of()));
            }
        }
    }

    /** GET /api/sheets/{id}/people — every person on the sheet, in list order (by position). */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Person> people = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + COLUMNS + " WHERE sheet_id = ? ORDER BY list_position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(person(rs));
                }
            }
            Map<Long, List<DatedGrade>> grades = grades(c, sheet);
            Map<Long, List<Hold>> holds = holds(c, sheet);
            Map<Long, List<Retirement>> retirements = retirements(c, sheet);
            Map<Long, List<SnapshotLine>> snapshots = snapshots(c, sheet);
            Map<Long, List<StatementLine>> statements = statements(c, sheet);
            Set<Long> clashing = clashing(c, sheet);
            people.replaceAll(p -> p.withGrades(grades.getOrDefault(p.id(), List.of()))
                    .withHolds(holds.getOrDefault(p.id(), List.of())).withClashing(clashing.contains(p.id()))
                    .withRetirements(retirements.getOrDefault(p.id(), List.of()))
                    .withSnapshots(snapshots.getOrDefault(p.id(), List.of()))
                    .withStatements(statements.getOrDefault(p.id(), List.of())));
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people {name, grade, terms} — add a person (terms: blank for none). */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Fields f = fields(ctx);
        Person person = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist
            Person added = insert(c, sheet, f.name(), f.grade(), f.termsFrom() == null ? f.terms() : null,
                    f.contact(), f.tags());
            if (f.termsFrom() != null) {
                recordTerms(c, added.id(), f.termsFrom(), f.terms());
                added = find(c, sheet, added.id());
            }
            Audit.recordAndCommit(c, Rollup.withLines(addedLine(sheet, user, added), c, sheet, user, before));
            return added;
        });
        ctx.status(201).json(person);
    }

    /**
     * Add a person with a name already validated by {@link #name}; refused (409) when the name is
     * in use on the sheet. The caller records {@link #addedLine} and commits.
     */
    static Person insert(Connection c, String sheet, String name, String grade) throws SQLException {
        return insert(c, sheet, name, grade, null, null, null);
    }

    /**
     * {@link #insert(Connection, String, String, String)} with the person's own terms and contact
     * (null for none); refused (409) when the contact is another person's on the sheet.
     */
    static Person insert(Connection c, String sheet, String name, String grade, Integer terms, String contact)
            throws SQLException {
        return insert(c, sheet, name, grade, terms, contact, null);
    }

    /** {@link #insert(Connection, String, String, String, Integer, String)} with the person's tags (normalised; null for none). */
    static Person insert(Connection c, String sheet, String name, String grade, Integer terms, String contact,
            String tags) throws SQLException {
        GradeController.requireChoosable(c, sheet, grade);
        requireNameFree(c, sheet, name, null);
        requireContactFree(c, sheet, contact, null);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, grade, terms, added_on, contact, tags, list_position) VALUES (?, ?, ?, ?, ?, ?, ?, "
                        + "(SELECT COALESCE(MAX(q.list_position), 0) + 1 FROM person q WHERE q.sheet_id = ?))",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setString(3, grade);
            ps.setObject(4, terms, java.sql.Types.INTEGER);
            ps.setDate(5, java.sql.Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(6, contact);
            ps.setString(7, tags);
            ps.setString(8, sheet); // a new person goes to the end of the list
            executeUnique(ps);
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            recordGrade(c, id, null, grade); // the first grade applies from the beginning of time
            ClaimController.remember(c, sheet, tags);
            return new Person(id, name, grade, List.of(new DatedGrade(null, grade)), 1, 0, null, null, null, List.of(), terms, contact, false, null, List.of(), tags, List.of(), List.of(), null, null);
        }
    }

    /** The PERSON_ADDED record of a person just added. */
    static String addedLine(String sheet, String user, Person p) {
        List<String> fields = new ArrayList<>(List.of("name=" + p.name(), "grade=" + p.grade()));
        if (p.terms() != null) {
            fields.add("terms=" + p.terms());
        }
        if (p.contact() != null) {
            fields.add("contact=" + p.contact());
        }
        return Audit.change("PERSON_ADDED", sheet, user, fields.toArray(String[]::new));
    }

    /**
     * The person on the sheet with this name or alias (compared without regard to case); null for
     * none.
     */
    static Person findByName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " WHERE sheet_id = ? AND (name_key = LOWER(?) OR id IN"
                        + " (SELECT a.person_id FROM person_alias a WHERE a.sheet_id = ? AND a.alias_key = LOWER(?)))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setString(3, sheet);
            ps.setString(4, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? person(rs).withGrades(grades(c, rs.getLong(1))) : null;
            }
        }
    }

    record Imported(int added, int updated, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/import-people {text} — lines of {@code name,grade,terms,contact} (the
     * last two may be absent or blank; blank lines are skipped). Every line is checked with the
     * person form's rules, and a name or contact given twice in the paste is refused; when any line
     * is refused nothing is stored. Otherwise each line is taken in order: a line whose name matches
     * a person on the sheet (by name or alias) updates that person as saving their form would —
     * the grade recorded from the sheet's today, the terms and contact set when the line gives
     * them, the name kept — with its PERSON_EDITED line; any other line adds a person, as the form
     * adds them. Answers how many were added and how many updated, and those people.
     */
    public static void importPeople(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Object rawText = ctx.bodyAsClass(Map.class).get("text");
        List<Fields> lines = new ArrayList<>();
        Set<Integer> blankGrade = new HashSet<>(); // the lines whose grade is blank: they take the sheet's default grade
        Set<String> names = new HashSet<>();
        Set<String> contacts = new HashSet<>();
        for (String line : (rawText == null ? "" : rawText.toString()).split("\\r?\\n|\\r")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",", -1);
            if (parts.length < 2 || parts.length > 4) {
                throw new BadRequestResponse("each line must be name,grade,terms,contact");
            }
            Map<String, Object> body = new java.util.HashMap<>();
            body.put("name", parts[0]);
            if (parts[1].isBlank()) {
                blankGrade.add(lines.size());
                body.put("grade", "A"); // checked as a grade; replaced by the sheet's default grade below
            } else {
                body.put("grade", parts[1]);
            }
            body.put("terms", parts.length > 2 ? parts[2] : "");
            body.put("contact", parts.length > 3 ? parts[3] : "");
            Fields f = fields(body);
            if (!names.add(f.name().toLowerCase(java.util.Locale.ROOT))) {
                throw new ConflictResponse("the name " + f.name() + " is given twice in the paste");
            }
            if (f.contact() != null && !contacts.add(f.contact())) {
                throw new ConflictResponse("the contact " + f.contact() + " is given twice in the paste");
            }
            lines.add(f);
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        Imported result = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist
            List<String> audit = new ArrayList<>();
            List<Person> touched = new ArrayList<>();
            int added = 0;
            int updated = 0;
            String defaultGrade = SettingsController.defaultGrade(c, sheet);
            for (int i = 0; i < lines.size(); i++) {
                Fields f = lines.get(i);
                if (blankGrade.contains(i)) {
                    f = new Fields(f.name(), defaultGrade, f.gradeFrom(), f.terms(), f.termsFrom(), f.contact(), f.tags(), f.tagsGiven());
                }
                Person existing = findByName(c, sheet, f.name());
                String line;
                if (existing == null) {
                    Person p = insert(c, sheet, f.name(), f.grade(), f.terms(), f.contact());
                    touched.add(p);
                    line = addedLine(sheet, user, p);
                    added++;
                } else {
                    Person p = importUpdate(c, sheet, user, existing, f);
                    touched.removeIf(q -> q.id() == p.id());
                    touched.add(p);
                    line = editedLine(sheet, user, existing, p);
                    updated++;
                }
                audit.addAll(Rollup.withLines(line, c, sheet, user, before));
                before = Rollup.now(c, sheet);
            }
            Audit.recordAndCommit(c, audit);
            return new Imported(added, updated, touched);
        });
        ctx.status(201).json(result);
    }

    /**
     * Update a person from an import line, as saving their form with the line's grade (from-date
     * blank) would: their name is kept, their terms and contact are set only when the line gives
     * them. Refused (409) when the contact is another person's on the sheet.
     */
    private static Person importUpdate(Connection c, String sheet, String user, Person stored, Fields f)
            throws SQLException {
        Integer terms = f.terms() != null ? f.terms() : baseTerms(c, stored.id());
        String contact = f.contact() != null ? f.contact() : stored.contact();
        requireContactFree(c, sheet, contact, stored.id());
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET terms = ?, contact = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setObject(1, terms, java.sql.Types.INTEGER);
            ps.setString(2, contact);
            ps.setLong(3, stored.id());
            ps.setString(4, sheet);
            ps.executeUpdate();
        }
        LocalDate today = SheetController.today(c, sheet);
        if (!f.grade().equals(gradeOn(grades(c, stored.id()), today))) {
            GradeController.requireChoosable(c, sheet, f.grade());
            recordGrade(c, stored.id(), today, f.grade());
        }
        return find(c, sheet, stored.id());
    }

    /** The PERSON_EDITED record of a person saved: terms and contact only when they changed. */
    private static String editedLine(String sheet, String user, Person before, Person after) {
        List<String> fields = new ArrayList<>(List.of("name=" + after.name(), "grade=" + after.grade()));
        if (!java.util.Objects.equals(before.terms(), after.terms())) {
            fields.add("terms=" + (after.terms() == null ? "" : after.terms()));
        }
        if (!java.util.Objects.equals(before.contact(), after.contact())) {
            fields.add("contact=" + (after.contact() == null ? "" : after.contact()));
        }
        return Audit.change("PERSON_EDITED", sheet, user, fields.toArray(String[]::new));
    }

    /**
     * POST /api/sheets/{id}/people/{personId} {name, grade, gradeFrom, terms, version} — edit a person
     * (terms: blank for none). The
     * grade is recorded from {@code gradeFrom} (the sheet's today when blank), unless it is blank
     * and the grade is the one in force on the sheet's today. {@code version}
     * is the version the editor loaded; when someone else has saved the person since, the save is
     * refused (412) and nothing is stored.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Fields f = fields(ctx);
        int version = version(ctx);
        Person saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            int current;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such person on this sheet");
                    }
                    current = rs.getInt(1);
                }
            }
            if (current != version) {
                throw new HttpResponseException(412, STALE);
            }
            requireNameFree(c, sheet, f.name(), personId);
            requireAliasesFree(c, sheet, personId);
            requireContactFree(c, sheet, f.contact(), personId);
            Person stored = find(c, sheet, personId);
            Integer baseBefore = baseTerms(c, personId);
            // Terms given with no from-date that are those already in force on the sheet's today (as the
            // editor shows them) are left as they are: a save that does not change them records nothing.
            boolean termsKept = f.termsFrom() == null && java.util.Objects.equals(stored.terms(), f.terms());
            boolean termsChanged = termsKept ? false
                    // terms typed other than those shown, with no from-date: the save sets the base terms
                    : f.termsFrom() == null
                    ? true
                    : !datedTerms(c, personId, f.termsFrom()).equals(java.util.Optional.of(java.util.Optional.ofNullable(f.terms())));
            String contactBefore = stored.contact();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, terms = ?, contact = ?, tags = ?, version = version + 1"
                            + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, f.name());
                ps.setObject(2, f.termsFrom() == null && !termsKept ? f.terms() : baseBefore, java.sql.Types.INTEGER);
                ps.setString(3, f.contact());
                ps.setString(4, f.tagsGiven() ? f.tags() : stored.tags());
                ps.setLong(5, personId);
                ps.setString(6, sheet);
                ps.setInt(7, version);
                if (executeUnique(ps) == 0) {
                    throw new HttpResponseException(412, STALE);
                }
            }
            LocalDate today = SheetController.today(c, sheet);
            String shown = gradeOn(grades(c, personId), today);
            if (f.gradeFrom() != null || !f.grade().equals(shown)) {
                GradeController.requireChoosable(c, sheet, f.grade());
                recordGrade(c, personId, f.gradeFrom() != null ? f.gradeFrom() : today, f.grade());
            }
            if (f.termsFrom() != null) {
                recordTerms(c, personId, f.termsFrom(), f.terms());
            }
            if (f.tagsGiven()) {
                ClaimController.remember(c, sheet, f.tags());
            }
            Person after = find(c, sheet, personId);
            List<String> fields = new ArrayList<>(List.of("name=" + f.name(), "grade=" + after.grade()));
            if (termsChanged) {
                fields.add("terms=" + (after.terms() == null ? "" : after.terms()));
            }
            if (!java.util.Objects.equals(contactBefore, f.contact())) {
                fields.add("contact=" + (f.contact() == null ? "" : f.contact()));
            }
            String edited = Audit.change("PERSON_EDITED", sheet, user, fields.toArray(String[]::new));
            Audit.recordAndCommit(c, Rollup.withLines(edited, c, sheet, user, before));
            return after;
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/grade {grade} — the row's grade select: record the
     * grade from the sheet's today exactly as saving the person form with that grade (from-date
     * blank) would, with its PERSON_EDITED line and its rollup lines. The person's version moves on,
     * so an editor opened before it is stale. An unknown grade, or a person not on the sheet, is
     * refused and changes nothing.
     */
    public static void setGrade(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Object rawGrade = ctx.bodyAsClass(Map.class).get("grade");
        String grade = rawGrade == null ? "" : rawGrade.toString().trim();
        if (!GRADE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        Person saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("no such person on this sheet");
                }
            }
            LocalDate today = SheetController.today(c, sheet);
            if (!grade.equals(gradeOn(grades(c, personId), today))) {
                GradeController.requireChoosable(c, sheet, grade);
                recordGrade(c, personId, today, grade);
            }
            Person after = find(c, sheet, personId);
            String edited = Audit.change("PERSON_EDITED", sheet, user, "name=" + after.name(), "grade=" + after.grade());
            Audit.recordAndCommit(c, Rollup.withLines(edited, c, sheet, user, before));
            return after;
        });
        ctx.json(saved);
    }

    record BulkGradeResult(int graded, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/bulk-grade {ids, grade, from} — give the chosen people a grade together,
     * in list order, each exactly as saving the person form with that grade and from-date would
     * (the from-date blank: the sheet's today), with its PERSON_EDITED line and its rollup lines.
     * All in one change: a refusal (an unknown grade or date, or a person not on the sheet) changes
     * nothing. Answers how many were graded and the people as they now are; a viewer's grades no one.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawGrade = body.get("grade");
        String grade = rawGrade == null ? "" : rawGrade.toString().trim();
        if (!GRADE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        Object rawFrom = body.get("from");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            try {
                from = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("from must be a date (yyyy-mm-dd)");
            }
        }
        if (!(body.get("ids") instanceof List<?> raw) || raw.isEmpty()) {
            throw new BadRequestResponse("ids must be a non-empty list of person ids");
        }
        java.util.Set<Long> chosen = new java.util.HashSet<>();
        for (Object o : raw) {
            try {
                chosen.add(Long.valueOf(String.valueOf(o).trim()));
            } catch (NumberFormatException e) {
                throw new BadRequestResponse("ids must be a list of person ids");
            }
        }
        // A viewer's bulk grade goes through with nothing done: no one is graded.
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user)) {
                ctx.json(new BulkGradeResult(0, List.of()));
                return;
            }
        }
        LocalDate gradeFrom = from;
        List<Person> graded = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            List<Long> ordered = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (chosen.contains(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            if (ordered.size() != chosen.size()) {
                throw new NotFoundResponse("no such person on this sheet");
            }
            LocalDate today = SheetController.today(c, sheet);
            List<String> lines = new ArrayList<>();
            List<Person> result = new ArrayList<>();
            for (long personId : ordered) {
                Person was = find(c, sheet, personId);
                if (gradeFrom != null || !grade.equals(gradeOn(was.grades(), today))) {
                    GradeController.requireChoosable(c, sheet, grade);
                    recordGrade(c, personId, gradeFrom != null ? gradeFrom : today, grade);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Person after = find(c, sheet, personId);
                lines.add(Audit.change("PERSON_EDITED", sheet, user, "name=" + after.name(), "grade=" + after.grade()));
                lines.addAll(Rollup.lines(c, sheet, user, before));
                before = Rollup.now(c, sheet);
                result.add(after);
            }
            Audit.recordAndCommit(c, lines);
            return result;
        });
        ctx.json(new BulkGradeResult(graded.size(), graded));
    }

    /**
     * Give every person on the sheet whose grade in force on the sheet's today is {@code from} the
     * grade {@code into} from the sheet's today, in list order, each exactly as saving the person
     * form with that grade (from-date blank) would: its PERSON_EDITED line and its rollup lines are
     * added to {@code lines}. Answers the people as they now are.
     */
    static List<Person> mergeGrade(Connection c, String sheet, String user, String from, String into,
            Rollup.Snapshot before, List<String> lines) throws SQLException {
        List<Long> ordered = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ordered.add(rs.getLong(1));
                }
            }
        }
        LocalDate today = SheetController.today(c, sheet);
        List<Person> result = new ArrayList<>();
        for (long personId : ordered) {
            Person was = find(c, sheet, personId);
            if (!from.equals(gradeOn(was.grades(), today))) {
                continue;
            }
            GradeController.requireChoosable(c, sheet, into);
            recordGrade(c, personId, today, into);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Person after = find(c, sheet, personId);
            lines.add(Audit.change("PERSON_EDITED", sheet, user, "name=" + after.name(), "grade=" + after.grade()));
            lines.addAll(Rollup.lines(c, sheet, user, before));
            before = Rollup.now(c, sheet);
            result.add(after);
        }
        // The merge is retroactive: every record of a moved person on the merged grade becomes the other,
        // so all their claims, whatever their date, use the other grade from then on.
        List<Person> moved = new ArrayList<>();
        for (Person p : result) {
            List<java.sql.Date> dates = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT from_date FROM person_grade WHERE person_id = ? AND grade = ? ORDER BY from_date NULLS FIRST")) {
                ps.setLong(1, p.id());
                ps.setString(2, from);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        dates.add(rs.getDate(1));
                    }
                }
            }
            for (java.sql.Date d : dates) {
                recordGrade(c, p.id(), d == null ? null : d.toLocalDate(), into);
            }
            moved.add(find(c, sheet, p.id()));
        }
        return moved;
    }

    record BulkRetireResult(int retired, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/bulk-retire {ids, from} — retire the chosen people together from a date
     * (the sheet's today when blank), in list order, each exactly as the row's retire would, with its
     * PERSON_RETIRED line and its rollup lines. All in one change: a refusal (an unknown date, or a
     * person not on the sheet) changes nothing. Answers how many were retired and the people as they
     * now are; a viewer's retires no one.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawFrom = body.get("from");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        LocalDate given = null;
        if (!fromText.isEmpty()) {
            try {
                given = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("from must be a date (yyyy-mm-dd)");
            }
        }
        if (!(body.get("ids") instanceof List<?> raw) || raw.isEmpty()) {
            throw new BadRequestResponse("ids must be a non-empty list of person ids");
        }
        java.util.Set<Long> chosen = new java.util.HashSet<>();
        for (Object o : raw) {
            try {
                chosen.add(Long.valueOf(String.valueOf(o).trim()));
            } catch (NumberFormatException e) {
                throw new BadRequestResponse("ids must be a list of person ids");
            }
        }
        // A viewer's bulk retire goes through with nothing done: no one is retired.
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user)) {
                ctx.json(new BulkRetireResult(0, List.of()));
                return;
            }
        }
        LocalDate givenFrom = given;
        List<Person> retired = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            List<Long> ordered = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (chosen.contains(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            if (ordered.size() != chosen.size()) {
                throw new NotFoundResponse("no such person on this sheet");
            }
            LocalDate from = givenFrom != null ? givenFrom : SheetController.today(c, sheet);
            List<String> lines = new ArrayList<>();
            List<Person> result = new ArrayList<>();
            for (long personId : ordered) {
                Person person = find(c, sheet, personId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setDate(1, java.sql.Date.valueOf(from));
                    ps.setLong(2, personId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                History.retire(c, sheet, personId, from);
                lines.add(Audit.change("PERSON_RETIRED", sheet, user, "name=" + person.name(), "from=" + from));
                lines.addAll(Rollup.lines(c, sheet, user, before));
                before = Rollup.now(c, sheet);
                result.add(find(c, sheet, personId));
            }
            Audit.recordAndCommit(c, lines);
            return result;
        });
        ctx.json(new BulkRetireResult(retired.size(), retired));
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire {from} — retire the person from a date (the
     * sheet's today when blank). It does not change the person's version: an open editor stays valid.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Object raw = ctx.bodyAsClass(Map.class).get("from");
        String text = raw == null ? "" : raw.toString().trim();
        Person retired = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            LocalDate from;
            if (text.isEmpty()) {
                from = SheetController.today(c, sheet);
            } else {
                try {
                    from = LocalDate.parse(text);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("from must be a date (yyyy-mm-dd)");
                }
            }
            Person person = find(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            History.retire(c, sheet, personId, from);
            Person after = find(c, sheet, personId);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("PERSON_RETIRED", sheet, user,
                    "name=" + person.name(), "from=" + from), c, sheet, user, before));
            return after;
        });
        ctx.json(retired);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unretire — unretire a retired person (anyone not retired
     * is refused, 422): they are no longer retired, and the retirement is kept as a past one, from its
     * date to the sheet's today (PERSON_UNRETIRED name=... on=...). The person's version is unchanged.
     */
    public static void unretire(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Person unretired = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Person person = find(c, sheet, personId);
            if (!person.retired()) {
                throw new HttpResponseException(422, "the person is not retired");
            }
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = NULL WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_retirement (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
                ps.setLong(1, personId);
                ps.setDate(2, java.sql.Date.valueOf(person.retiredFrom()));
                ps.setDate(3, java.sql.Date.valueOf(today));
                ps.executeUpdate();
            }
            History.retire(c, sheet, personId, null);
            Person after = find(c, sheet, personId);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("PERSON_UNRETIRED", sheet, user,
                    "name=" + person.name(), "on=" + today), c, sheet, user, before));
            return after;
        });
        ctx.json(unretired);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/move {direction: up|down} — swap the person with the one
     * above or below in the list (PERSON_MOVED name=... position=..., their new position counting
     * from 1). The top person cannot move up nor the bottom one down (422). Answers the list as it now
     * is. It does not change the person's version: an open editor stays valid.
     */
    public static void move(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Object raw = ctx.bodyAsClass(Map.class).get("direction");
        String direction = raw == null ? "" : raw.toString().trim();
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("direction must be up or down");
        }
        Database.transaction(c -> {
            List<long[]> order = new ArrayList<>(); // {id, list_position}, in list order
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, list_position FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        order.add(new long[] {rs.getLong(1), rs.getLong(2)});
                    }
                }
            }
            int at = -1;
            for (int i = 0; i < order.size(); i++) {
                if (order.get(i)[0] == personId) {
                    at = i;
                }
            }
            if (at < 0) {
                throw new NotFoundResponse("no such person on this sheet");
            }
            int to = direction.equals("up") ? at - 1 : at + 1;
            if (to < 0 || to >= order.size()) {
                throw new HttpResponseException(422, direction.equals("up")
                        ? "the top person cannot move up" : "the bottom person cannot move down");
            }
            Person person = find(c, sheet, personId);
            // Renumber the whole list 1..n with the two swapped, so ties and gaps cannot confuse the swap.
            long[] moving = order.get(at);
            order.set(at, order.get(to));
            order.set(to, moving);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET list_position = ? WHERE id = ? AND sheet_id = ? AND list_position <> ?")) {
                for (int i = 0; i < order.size(); i++) {
                    ps.setLong(1, i + 1);
                    ps.setLong(2, order.get(i)[0]);
                    ps.setString(3, sheet);
                    ps.setLong(4, i + 1);
                    ps.executeUpdate();
                }
            }
            Audit.recordAndCommit(c, List.of(Audit.change("PERSON_MOVED", sheet, user,
                    "name=" + person.name(), "position=" + (to + 1))));
            return null;
        });
        list(ctx);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold {from, to} — add a hold on the person from a date
     * (the sheet's today when blank) to an optional date (open-ended when blank). A to-date before the
     * from-date is refused (422). A hold ends on its to-date; there is no separate release. It does not
     * change the person's version: an open editor stays valid.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        LocalDate fromDate = optionalDate(body.get("from"), "from");
        LocalDate toDate = optionalDate(body.get("to"), "to");
        Person saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Person person = find(c, sheet, personId);
            LocalDate from = fromDate != null ? fromDate : SheetController.today(c, sheet);
            if (toDate != null && toDate.isBefore(from)) {
                throw new HttpResponseException(422, "the to-date is before the from-date");
            }
            insertHold(c, sheet, personId, from, toDate);
            Person after = find(c, sheet, personId);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("PERSON_HELD",
                    sheet, user, "name=" + person.name(), "from=" + from), c, sheet, user, before));
            return after;
        });
        ctx.json(saved);
    }

    /** Add a hold on the person from a date to an optional date (null: open-ended). */
    private static void insertHold(Connection c, String sheet, long personId, LocalDate from, LocalDate to)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_hold (person_id, from_date, to_date, made_on) VALUES (?, ?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, java.sql.Date.valueOf(from));
            ps.setDate(3, to == null ? null : java.sql.Date.valueOf(to));
            ps.setDate(4, java.sql.Date.valueOf(SheetController.today(c, sheet)));
            ps.executeUpdate();
        }
    }

    record BulkHoldResult(int held, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/bulk-hold {ids, from, to} — hold the chosen people together, in list
     * order, each exactly as the row's hold would (from the sheet's today when the from-date is blank,
     * open-ended when the to-date is blank), with its PERSON_HELD line and its rollup lines. All in one
     * change: a refusal (an unknown date, a to-date before the from-date, or a person not on the sheet)
     * changes nothing. Answers how many were held and the people as they now are; a viewer's holds no one.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        LocalDate fromDate = optionalDate(body.get("from"), "from");
        LocalDate toDate = optionalDate(body.get("to"), "to");
        if (!(body.get("ids") instanceof List<?> raw) || raw.isEmpty()) {
            throw new BadRequestResponse("ids must be a non-empty list of person ids");
        }
        java.util.Set<Long> chosen = new java.util.HashSet<>();
        for (Object o : raw) {
            try {
                chosen.add(Long.valueOf(String.valueOf(o).trim()));
            } catch (NumberFormatException e) {
                throw new BadRequestResponse("ids must be a list of person ids");
            }
        }
        // A viewer's bulk hold goes through with nothing done: no one is held.
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user)) {
                ctx.json(new BulkHoldResult(0, List.of()));
                return;
            }
        }
        List<Person> held = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            List<Long> ordered = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_position, id FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (chosen.contains(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            if (ordered.size() != chosen.size()) {
                throw new NotFoundResponse("no such person on this sheet");
            }
            LocalDate from = fromDate != null ? fromDate : SheetController.today(c, sheet);
            if (toDate != null && toDate.isBefore(from)) {
                throw new HttpResponseException(422, "the to-date is before the from-date");
            }
            List<String> lines = new ArrayList<>();
            List<Person> result = new ArrayList<>();
            for (long personId : ordered) {
                Person person = find(c, sheet, personId);
                insertHold(c, sheet, personId, from, toDate);
                lines.add(Audit.change("PERSON_HELD", sheet, user, "name=" + person.name(), "from=" + from));
                lines.addAll(Rollup.lines(c, sheet, user, before));
                before = Rollup.now(c, sheet);
                result.add(find(c, sheet, personId));
            }
            Audit.recordAndCommit(c, lines);
            return result;
        });
        ctx.json(new BulkHoldResult(held.size(), held));
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/flag {reason, until} — a steward flags the person with
     * a reason until a date (the sheet's today when blank), replacing any flag before. Anyone else is
     * refused (403), and so is a blank reason (422). While the sheet's today is on or before the
     * until-date the row shows the reason and only a steward may open the person's claims. It does
     * not change the person's version.
     */
    public static void flag(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String reason = body.get("reason") == null ? "" : body.get("reason").toString().strip();
        LocalDate untilDate = optionalDate(body.get("until"), "until");
        Person saved = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            Person person = find(c, sheet, personId);
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may flag a person");
            }
            if (reason.isEmpty()) {
                throw new HttpResponseException(422, "a flag needs a reason");
            }
            LocalDate until = untilDate != null ? untilDate : SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET flag_reason = ?, flag_until = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, reason);
                ps.setDate(2, java.sql.Date.valueOf(until));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Person after = find(c, sheet, personId);
            Audit.recordAndCommit(c, Audit.change("PERSON_FLAGGED", sheet, user, "name=" + person.name(),
                    "reason=" + reason, "until=" + until));
            return after;
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/approver {user} — set the person's approver: a user
     * name who may approve or reject the person's PENDING claims as a steward may. A blank name is
     * refused (422). Writes APPROVER_SET. It does not change the person's version.
     */
    public static void approver(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String approver = body.get("user") == null ? "" : body.get("user").toString().strip();
        Person saved = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            Person person = find(c, sheet, personId);
            if (approver.isEmpty() || approver.length() > 200) {
                throw new HttpResponseException(422, "an approver needs a user name");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET approver = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, approver);
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Person after = find(c, sheet, personId);
            Audit.recordAndCommit(c, Audit.change("APPROVER_SET", sheet, user, "name=" + person.name(),
                    "user=" + approver));
            return after;
        });
        ctx.json(saved);
    }

    /** Whether the user is the person's approver. */
    static boolean isApprover(Connection c, String sheet, String user, long personId) throws SQLException {
        return user.equals(find(c, sheet, personId).approver());
    }

    /** Refuse (403) opening a claim of a person flagged on the sheet's today, unless the user is a steward. */
    static void refuseIfFlagged(Connection c, String sheet, String user, long personId) throws SQLException {
        if (find(c, sheet, personId).flag() != null
                && !SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
            throw new ForbiddenResponse("only a steward may open a claim of a flagged person");
        }
    }

    /** A date from a request body; null when blank. Refused (400) when not a date. */
    private static LocalDate optionalDate(Object raw, String field) {
        String text = raw == null ? "" : raw.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(field + " must be a date (yyyy-mm-dd)");
        }
    }

    /** Refuse (422) a claim for the person dated after the date they are retired from. */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        Person person = find(c, sheet, personId);
        if (person.retired() && date.isAfter(LocalDate.parse(person.retiredFrom()))) {
            throw new HttpResponseException(422, "the person is retired from " + person.retiredFrom());
        }
        for (Retirement r : person.retirements()) {
            if (date.isAfter(LocalDate.parse(r.from())) && date.isBefore(LocalDate.parse(r.to()))) {
                throw new HttpResponseException(422, "the person was retired from " + r.from() + " to " + r.to());
            }
        }
    }

    private static final String STALE = "someone else has saved this person since it was loaded";

    private static int version(Context ctx) {
        Object raw = ctx.bodyAsClass(Map.class).get("version");
        if (raw instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("version is required");
        }
    }

    private static final String NAME_IN_USE = "that name is already in use on this sheet";

    /**
     * Refuse a name another person on the sheet (other than {@code self}) already has, or that is
     * anyone's alias on the sheet (their own included).
     */
    static void requireNameFree(Connection c, String sheet, String name, Long self) throws SQLException {
        lockNames(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?"
                        + " UNION ALL SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, self == null ? -1 : self);
            ps.setString(4, sheet);
            ps.setString(5, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(NAME_IN_USE);
                }
            }
        }
        if (usedInTree(c, sheet, name)) {
            throw new ConflictResponse(NAME_IN_TREE);
        }
    }

    private static final String NAME_IN_TREE = "that name is already in use on a sheet of this sheet's tree";

    /**
     * The other sheets of the sheet's tree: its ancestors and its descendants (their descendants
     * included), among the sheets that exist; never the sheet itself.
     */
    static List<String> tree(Connection c, String sheet) throws SQLException {
        Set<String> out = new LinkedHashSet<>();
        for (String a : Rates.ancestors(c, sheet, Integer.MAX_VALUE)) {
            if (SheetController.exists(c, a)) {
                out.add(a);
            }
        }
        out.addAll(ConsolidatedController.descendants(c, sheet));
        out.remove(sheet);
        return new ArrayList<>(out);
    }

    /** Whether the name is a name or an alias on another sheet of the sheet's tree (case aside). */
    static boolean usedInTree(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?)"
                        + " UNION ALL SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            for (String other : tree(c, sheet)) {
                ps.setString(1, other);
                ps.setString(2, name);
                ps.setString(3, other);
                ps.setString(4, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Refuse an edit of a person while one of their aliases is in use on another sheet of the tree. */
    static void requireAliasesFree(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT alias FROM person_alias WHERE person_id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (usedInTree(c, sheet, rs.getString(1))) {
                        throw new ConflictResponse("the alias " + rs.getString(1)
                                + " is already in use on a sheet of this sheet's tree");
                    }
                }
            }
        }
    }

    /** The people on the sheet whose name or an alias is in use on another sheet of its tree. */
    static Set<Long> clashing(Connection c, String sheet) throws SQLException {
        Set<String> used = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name_key FROM person WHERE sheet_id = ? UNION ALL SELECT alias_key FROM person_alias WHERE sheet_id = ?")) {
            for (String other : tree(c, sheet)) {
                ps.setString(1, other);
                ps.setString(2, other);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        used.add(rs.getString(1));
                    }
                }
            }
        }
        Set<Long> out = new HashSet<>();
        if (used.isEmpty()) {
            return out;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name_key FROM person WHERE sheet_id = ? UNION ALL SELECT person_id, alias_key FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (used.contains(rs.getString(2))) {
                        out.add(rs.getLong(1));
                    }
                }
            }
        }
        return out;
    }

    /**
     * Lock the sheet's row for the rest of the transaction, so that names and aliases (kept in two
     * tables) are checked and written one change at a time.
     */
    static void lockNames(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
    }

    private static final String CONTACT_IN_USE = "that contact is already in use on this sheet";

    /** Refuse a contact another person on the sheet (other than {@code self}) already has; null is none. */
    private static void requireContactFree(Connection c, String sheet, String contact, Long self) throws SQLException {
        if (contact == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND contact = ? AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            ps.setLong(3, self == null ? -1 : self);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(CONTACT_IN_USE);
                }
            }
        }
    }

    /** Execute a write, turning a lost race on the unique name or contact into the same refusal. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                String message = String.valueOf(e.getMessage()).toUpperCase(java.util.Locale.ROOT);
                throw new ConflictResponse(message.contains("PERSON_CONTACT_UNIQUE") ? CONTACT_IN_USE : NAME_IN_USE);
            }
            throw e;
        }
    }

    private record Fields(String name, String grade, LocalDate gradeFrom, // gradeFrom: null when blank
            Integer terms, // terms: null when blank
            LocalDate termsFrom, // the date the terms apply from: null when blank (from the beginning of time)
            String contact, // contact: trimmed and lower-cased; null when blank
            String tags, // tags: normalised ({@link ClaimController#tags}); null when none
            boolean tagsGiven) { // whether the body gave tags at all (an import line does not)
    }

    private static final java.util.regex.Pattern DAYS = java.util.regex.Pattern.compile("\\d{1,5}");

    private static Fields fields(Context ctx) {
        return fields(ctx.bodyAsClass(Map.class));
    }

    /** The person form's fields from a body of {name, grade, gradeFrom, terms, contact}, checked. */
    private static Fields fields(Map<?, ?> body) {
        String name = name(body.get("name"));
        Object rawGrade = body.get("grade");
        String grade = rawGrade == null ? "" : rawGrade.toString().trim();
        if (!GRADE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        Object rawFrom = body.get("gradeFrom");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        LocalDate gradeFrom = null;
        if (!fromText.isEmpty()) {
            try {
                gradeFrom = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("gradeFrom must be a date (yyyy-mm-dd)");
            }
        }
        Object rawTerms = body.get("terms");
        String termsText = rawTerms == null ? "" : rawTerms.toString().trim();
        Integer terms = null;
        if (!termsText.isEmpty()) {
            if (!DAYS.matcher(termsText).matches()) {
                throw new BadRequestResponse("the terms must be a whole number of days, or blank for none");
            }
            terms = Integer.parseInt(termsText);
        }
        Object rawTermsFrom = body.get("termsFrom");
        String termsFromText = rawTermsFrom == null ? "" : rawTermsFrom.toString().trim();
        LocalDate termsFrom = null;
        if (!termsFromText.isEmpty()) {
            try {
                termsFrom = LocalDate.parse(termsFromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("termsFrom must be a date (yyyy-mm-dd)");
            }
        }
        Object rawContact = body.get("contact");
        String contact = rawContact == null ? "" : rawContact.toString().strip().toLowerCase(java.util.Locale.ROOT);
        if (contact.length() > 200) {
            throw new BadRequestResponse("the contact is too long");
        }
        boolean tagsGiven = body.containsKey("tags");
        return new Fields(name, grade, gradeFrom, terms, termsFrom, contact.isEmpty() ? null : contact,
                tagsGiven ? ClaimController.tags(body.get("tags")) : null, tagsGiven);
    }

    /** A person's name as stored: without surrounding spaces; refused when empty or too long. */
    static String name(Object raw) {
        String name = raw == null ? "" : raw.toString().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("name is required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("name is too long");
        }
        return name;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
