package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The people on a sheet: each has a name (required, stored trimmed, unique on the sheet without
 * regard to case) and a grade, one of the sheet's grades (see GradeController). A person may be retired from a date
 * (retiredFrom): set at all, they count as retired at once, and a claim dated after it is refused.
 * A retired person may be unretired; the retirement is then kept as a past one (retirements), and a
 * claim dated after its from-date and before its to-date is refused in the same way.
 * A person may have their own terms (a whole number of days, 0 or more, or none): a claim's due-by
 * is fixed from them, ahead of their grade's and the sheet's terms (see SettingController.dueBy).
 * Their terms are dated (person_terms, person.terms being those from the beginning of time): a
 * claim takes the terms in force on the day it is created (the sheet's today), and the row shows those in force on the sheet's today.
 * A person may have aliases (stored trimmed): an alias shares the names' uniqueness, so no alias
 * equals, as names are compared, any name or alias on the sheet. Nor may a name or alias be given
 * that another sheet of the sheet's tree (its ancestors and its descendants, see {@link #tree})
 * already uses as a name or alias. People who already clash so are kept and show clashing; every
 * edit of them through the person form is refused until it renames them to a name that does not
 * clash (with no clashing alias left). The quick-add bar and the paste box
 * find a person by an alias as well as by the name.
 */
public final class PersonController {


    private PersonController() {
    }

    /** gradeFrom: the date the form's grade applies from; blank takes the sheet's today. */
    /** terms: the person's own terms in days, null for none. */
    /** contact: trimmed and lower-cased, null for none. */
    /** tags: comma separated text in; normalised (sorted, comma joined; null for none) once valid. */
    /** termsFrom: the date the form's terms apply from; blank records them from the beginning of time. */
    record PersonInput(String name, String grade, String gradeFrom, String terms, Integer version, String contact,
            String tags, String termsFrom) {
        PersonInput(String name, String grade, String gradeFrom, String terms, Integer version, String contact,
                String tags) {
            this(name, grade, gradeFrom, terms, version, contact, tags, null);
        }
    }

    /** A grade a person has from a date (null: from the beginning of time). */
    record GradeFrom(String grade, String from) {
    }

    /**
     * statementCount is how many statements the person has had; statedTotal and statementDate the
     * last one's due-total and the sheet's today when it was taken (null with none).
     */
    record Person(long id, String name, String grade, int version, int statementCount, String statedTotal,
            String statementDate, String retiredFrom, boolean held, List<Long> patronIds,
            List<GradeFrom> grades, List<Hold> holds, Integer terms, String contact,
            List<String> aliases, boolean clashing, String origin, List<Retirement> retirements,
            List<String> tags, List<SnapshotLine> snapshots, List<StatementLine> statements, String flag,
            String approver) {

        /** The person with clashing set from the names and aliases the rest of the sheet's tree uses. */
        Person clashing(Set<String> treeKeys) {
            boolean clash = treeKeys.contains(key(name)) || aliases.stream().anyMatch(a -> treeKeys.contains(key(a)));
            return new Person(id, name, grade, version, statementCount, statedTotal, statementDate, retiredFrom,
                    held, patronIds, grades, holds, terms, contact, aliases, clash, origin, retirements, tags, snapshots,
                    statements, flag, approver);
        }
    }

    /** A hold from a date to an optional to-date (null: no end), both inclusive. */
    record Hold(String from, String to) {
    }

    record HoldInput(String from, String to) {
    }

    /** A past retirement: from the date retired from to the sheet's today on which they were unretired. */
    record Retirement(String from, String to) {
    }

    /**
     * A statement line: the sheet's today it was taken and its due-total. A person's lines are their
     * standing statements oldest first, by date (those a merge brought over among their own).
     */
    record StatementLine(String date, String dueTotal) {
    }

    /** A snapshot line: the day the sheet's today left and the person's due-total as it stood on it. */
    record SnapshotLine(String day, String dueTotal) {
    }

    /**
     * SQL for the grade in force on a date for a person: the one with the latest from-date on or
     * before it (an undated grade applies from the beginning of time).
     */
    static String gradeOn(String personIdExpr, String dateExpr) {
        return "(SELECT g.grade FROM person_grade g WHERE g.person_id = " + personIdExpr
                + " AND (g.from_date IS NULL OR g.from_date <= " + dateExpr + ")"
                + " ORDER BY g.from_date DESC NULLS LAST LIMIT 1)";
    }

    /**
     * SQL for the person's own terms in force on a date: those with the latest from-date on or before
     * it, else their terms from the beginning of time (person.terms); NULL for none.
     */
    static String termsOn(String personIdExpr, String dateExpr) {
        String latest = " FROM person_terms t WHERE t.person_id = " + personIdExpr + " AND t.from_date <= " + dateExpr;
        return "(CASE WHEN EXISTS (SELECT 1" + latest + ") THEN (SELECT t.terms" + latest
                + " ORDER BY t.from_date DESC LIMIT 1) ELSE (SELECT pt.terms FROM person pt WHERE pt.id = "
                + personIdExpr + ") END)";
    }

    /** Records the person's terms (null: none) from a date, replacing those recorded from that date. */
    static void recordTerms(Connection c, long personId, LocalDate from, Integer terms) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO person_terms (person_id, from_date, terms) KEY (person_id, from_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, java.sql.Date.valueOf(from));
            ps.setObject(3, terms, java.sql.Types.INTEGER);
            ps.executeUpdate();
        }
    }

    /** The person's grade in force on a date; null for no such person. */
    static String gradeOn(Connection c, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + gradeOn("?", "CAST(? AS DATE)"))) {
            ps.setLong(1, personId);
            ps.setDate(2, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Records the person's grade from a date (null: the beginning of time), replacing one from that date. */
    static void recordGrade(Connection c, long personId, LocalDate from, String grade) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_grade WHERE person_id = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setLong(1, personId);
            ps.setDate(2, from == null ? null : java.sql.Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (person_id, from_date, grade) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, from == null ? null : java.sql.Date.valueOf(from));
            ps.setString(3, grade);
            ps.executeUpdate();
        }
    }

    record PatronInput(Long patronId) {
    }

    record AliasInput(String alias) {
    }

    /** Separates the aliases LISTAGG joins: a character no typed alias holds. */
    private static final String ALIAS_SEPARATOR = "\u001f";

    record RetireInput(String date) {
    }

    /** The columns of a Person, read by {@link #person(ResultSet)}, from person p. */
    private static final String PERSON_COLUMNS = "p.id, p.name, "
            + gradeOn("p.id", "(SELECT sh.today FROM sheet sh WHERE sh.id = p.sheet_id)") + ", p.version, "
            + "(SELECT COUNT(*) FROM statement s WHERE s.person_id = p.id), "
            + "(SELECT s.due_total FROM statement s WHERE s.person_id = p.id ORDER BY COALESCE(s.list_order, s.id) DESC LIMIT 1), "
            + "(SELECT s.taken_on FROM statement s WHERE s.person_id = p.id ORDER BY COALESCE(s.list_order, s.id) DESC LIMIT 1), "
            + "p.retired_from, EXISTS (SELECT 1 FROM person_hold h WHERE h.person_id = p.id), "
            + "(SELECT LISTAGG(CAST(pp.patron_id AS VARCHAR), ',') WITHIN GROUP (ORDER BY pp.position)"
            + " FROM person_patron pp WHERE pp.person_id = p.id), "
            + "(SELECT LISTAGG(COALESCE(CAST(g.from_date AS VARCHAR), '') || ':' || g.grade, ',')"
            + " WITHIN GROUP (ORDER BY g.from_date NULLS FIRST) FROM person_grade g WHERE g.person_id = p.id), "
            + "(SELECT LISTAGG(CAST(h.from_date AS VARCHAR) || ':' || COALESCE(CAST(h.to_date AS VARCHAR), ''), ',')"
            + " WITHIN GROUP (ORDER BY h.id) FROM person_hold h WHERE h.person_id = p.id), "
            + termsOn("p.id", "(SELECT sh.today FROM sheet sh WHERE sh.id = p.sheet_id)") + ", p.contact, "
            + "(SELECT LISTAGG(a.alias, CHAR(31)) WITHIN GROUP (ORDER BY a.alias_key, a.alias)"
            + " FROM person_alias a WHERE a.person_id = p.id), p.origin_sheet, "
            + "(SELECT LISTAGG(CAST(r.from_date AS VARCHAR) || ':' || CAST(r.to_date AS VARCHAR), ',')"
            + " WITHIN GROUP (ORDER BY r.id) FROM person_retirement r WHERE r.person_id = p.id), p.tags, "
            + "(SELECT LISTAGG(CAST(sn.snapshot_day AS VARCHAR) || ' ' || sn.due_total, ',')"
            + " WITHIN GROUP (ORDER BY sn.id) FROM person_snapshot sn WHERE sn.person_id = p.id), "
            + "(SELECT LISTAGG(CAST(st.taken_on AS VARCHAR) || ' ' || st.due_total, ',')"
            + " WITHIN GROUP (ORDER BY st.taken_on, COALESCE(st.list_order, st.id))"
            + " FROM statement st WHERE st.person_id = p.id), "
            + "CASE WHEN p.flag_until >= COALESCE((SELECT sh.today FROM sheet sh WHERE sh.id = p.sheet_id), CURRENT_DATE)"
            + " THEN p.flag_reason END, p.approver";

    private static Person person(ResultSet rs) throws SQLException {
        java.sql.Date taken = rs.getDate(7);
        java.sql.Date retired = rs.getDate(8);
        return new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                rs.getString(6), taken == null ? null : taken.toLocalDate().toString(),
                retired == null ? null : retired.toLocalDate().toString(), rs.getBoolean(9),
                patronIds(rs.getString(10)), grades(rs.getString(11)), holds(rs.getString(12)),
                rs.getObject(13) == null ? null : rs.getInt(13), rs.getString(14),
                rs.getString(15) == null ? List.of() : List.of(rs.getString(15).split(ALIAS_SEPARATOR)), false,
                rs.getString(16), retirements(rs.getString(17)), ClaimController.tagList(rs.getString(18)),
                snapshotLines(rs.getString(19)), statementLines(rs.getString(20)), rs.getString(21),
                rs.getString(22));
    }

    private static List<StatementLine> statementLines(String joined) {
        List<StatementLine> lines = new ArrayList<>();
        if (joined != null && !joined.isBlank()) {
            for (String entry : joined.split(",")) {
                int at = entry.indexOf(' ');
                lines.add(new StatementLine(entry.substring(0, at).trim(), entry.substring(at + 1).trim()));
            }
        }
        return lines;
    }

    private static List<SnapshotLine> snapshotLines(String joined) {
        List<SnapshotLine> lines = new ArrayList<>();
        if (joined != null && !joined.isBlank()) {
            for (String entry : joined.split(",")) {
                int at = entry.indexOf(' ');
                lines.add(new SnapshotLine(entry.substring(0, at).trim(), entry.substring(at + 1).trim()));
            }
        }
        return lines;
    }

    private static List<Retirement> retirements(String joined) {
        List<Retirement> retirements = new ArrayList<>();
        if (joined != null && !joined.isBlank()) {
            for (String entry : joined.split(",")) {
                int at = entry.indexOf(':');
                retirements.add(new Retirement(entry.substring(0, at).trim(), entry.substring(at + 1).trim()));
            }
        }
        return retirements;
    }

    private static List<Hold> holds(String joined) {
        List<Hold> holds = new ArrayList<>();
        if (joined != null && !joined.isBlank()) {
            for (String entry : joined.split(",")) {
                int at = entry.indexOf(':');
                String to = entry.substring(at + 1).trim();
                holds.add(new Hold(entry.substring(0, at).trim(), to.isEmpty() ? null : to));
            }
        }
        return holds;
    }

    private static List<GradeFrom> grades(String joined) {
        List<GradeFrom> grades = new ArrayList<>();
        if (joined != null && !joined.isBlank()) {
            for (String entry : joined.split(",")) {
                int at = entry.lastIndexOf(':');
                String from = entry.substring(0, at).trim();
                grades.add(new GradeFrom(entry.substring(at + 1).trim(), from.isEmpty() ? null : from));
            }
        }
        return grades;
    }

    private static List<Long> patronIds(String joined) {
        List<Long> ids = new ArrayList<>();
        if (joined != null && !joined.isBlank()) {
            for (String id : joined.split(",")) {
                ids.add(Long.parseLong(id.trim()));
            }
        }
        return ids;
    }

    /** The body of a refused edit of a person someone else saved since it was loaded. */
    record Stale(String error, Person current) {
    }

    /** GET /api/sheets/{id}/people -> [{id, name, grade, version}] in their list positions (a new person goes to the end). */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Person> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT " + PERSON_COLUMNS + " FROM person p WHERE p.sheet_id = ? ORDER BY p.position")) {
            ps.setString(1, sheet);
            Set<String> tree = treeKeys(sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(person(rs).clashing(tree));
                }
            }
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people {name, grade} -> {id, name, grade, version}. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PersonInput in = valid(ctx);
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            long id;
            synchronized (Audit.class) {
                GradeController.refuseIfRetired(c, sheet, in.grade());
                refuseIfAlias(c, sheet, in.name());
                refuseIfUsedInTree(sheet, in.name());
                id = insert(c, sheet, user, in);
            }
            ctx.status(201).json(find(c, sheet, id));
        }
    }

    /**
     * Adds a person as the person form does, once its input is valid and its name is clear of the
     * sheet's aliases and the tree: the person, their first grade, PERSON_ADDED and the rollup.
     * Called holding the Audit lock. Refuses (409) a name or contact already in use on the sheet.
     */
    private static long insert(Connection c, String sheet, String user, PersonInput in) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, terms, contact, tags) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, in.name());
            // terms given a from-date apply from it; before it the person has none of their own
            ps.setObject(3, in.termsFrom() == null ? termsValue(in) : null, java.sql.Types.INTEGER);
            ps.setString(4, in.contact());
            ps.setString(5, in.tags());
            long id;
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            c.setAutoCommit(false);
            try {
                executeUnique(ps);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
                // the first grade a person is given applies from the beginning of time
                recordGrade(c, id, null, in.grade());
                if (in.termsFrom() != null) {
                    recordTerms(c, id, SheetController.parseDate(in.termsFrom()), termsValue(in));
                }
                ClaimController.keepTags(c, sheet, ClaimController.tagList(in.tags()));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            Audit.record("PERSON_ADDED sheet=" + sheet + " by=" + user
                    + " name=" + in.name() + " grade=" + in.grade()
                    + (in.terms() == null ? "" : " terms=" + in.terms())
                    + (in.contact() == null ? "" : " contact=" + in.contact()));
            Rollup.record(c, sheet, user, before);
            return id;
        }
    }

    record ImportInput(String text) {
    }

    record ImportResult(int added, int updated, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people/import {text} -> {added, updated, people}. Each non-blank line is
     * name,grade[,terms[,contact]]; a blank grade takes the sheet's default grade (see
     * SettingController.defaultGrade). A line whose name matches a person on the sheet (by name or
     * alias, as names are compared) updates that person as the person form would save them with no
     * from-date, keeping their name: the grade recorded from the sheet's today (when it changes), the
     * terms and contact set when the line gives them, PERSON_EDITED and the rollup. Other lines add
     * exactly as the form adds. Every line is checked first with the form's rules (and the names and
     * contacts in use on the sheet and its tree; a name, person or contact repeated within the paste
     * is refused too): any line failing refuses the whole paste (400/409, naming the line), changing
     * nothing. Otherwise each line is applied in order.
     */
    public static void importPeople(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        ImportInput body = ctx.bodyAsClass(ImportInput.class);
        String text = body == null || body.text() == null ? "" : body.text();
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        List<PersonInput> inputs = new ArrayList<>();
        List<Integer> lineNumbers = new ArrayList<>();
        String defaultGrade;
        try (Connection c = Database.dataSource().getConnection()) {
            defaultGrade = SettingController.defaultGrade(c, sheet);
        }
        String[] lines = text.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].isBlank()) {
                continue;
            }
            String[] f = lines[i].split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("line " + (i + 1) + ": expected name,grade,terms,contact");
            }
            try {
                inputs.add(valid(new PersonInput(f[0], f[1].isBlank() ? defaultGrade : f[1], null, f.length > 2 ? f[2] : null, null,
                        f.length > 3 ? f[3] : null, null)));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("line " + (i + 1) + ": " + e.getMessage());
            }
            lineNumbers.add(i + 1);
        }
        if (inputs.isEmpty()) {
            throw new BadRequestResponse("paste at least one line of name,grade,terms,contact");
        }
        List<Person> changed = new ArrayList<>();
        int added = 0;
        int updated = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Set<String> names = new java.util.HashSet<>();
                Set<Long> matched = new java.util.HashSet<>();
                Set<String> contacts = new java.util.HashSet<>();
                List<Person> targets = new ArrayList<>(); // per line: the person it updates, null to add
                for (int i = 0; i < inputs.size(); i++) {
                    PersonInput in = inputs.get(i);
                    String at = "line " + lineNumbers.get(i) + ": ";
                    Long match = namedOrAliased(c, sheet, in.name());
                    if (!names.add(key(in.name())) || (match != null && !matched.add(match))) {
                        throw new ConflictResponse(at + "the name " + in.name() + " is given on another line");
                    }
                    Person target = match == null ? null : find(c, sheet, match);
                    // a retired grade is not chosen by a line leaving its person's grade as it is
                    if (target == null || !in.grade().equals(target.grade())) {
                        try {
                            GradeController.refuseIfRetired(c, sheet, in.grade());
                        } catch (ConflictResponse e) {
                            throw new ConflictResponse(at + e.getMessage());
                        }
                    }
                    try {
                        if (target == null) {
                            refuseIfUsedInTree(sheet, in.name());
                        } else {
                            // as the form: a person clashing with the tree is not saved under that name
                            refuseIfUsedInTree(sheet, target.name());
                            for (String alias : target.aliases()) {
                                refuseIfUsedInTree(sheet, alias);
                            }
                        }
                    } catch (ConflictResponse e) {
                        throw new ConflictResponse(at + e.getMessage());
                    }
                    if (in.contact() != null) {
                        Long holder = contactHolder(c, sheet, in.contact());
                        if (!contacts.add(in.contact()) || (holder != null && !holder.equals(match))) {
                            throw new ConflictResponse(at + "the contact " + in.contact() + " is already in use on this sheet");
                        }
                    }
                    targets.add(target);
                }
                for (int i = 0; i < inputs.size(); i++) {
                    PersonInput in = inputs.get(i);
                    Person target = targets.get(i);
                    if (target == null) {
                        changed.add(find(c, sheet, insert(c, sheet, user, in)));
                        added++;
                    } else {
                        changed.add(importUpdate(c, sheet, user, today, target, in));
                        updated++;
                    }
                }
            }
        }
        ctx.json(new ImportResult(added, updated, changed));
    }

    /**
     * Updates a person from an import line as the person form would save them with no from-date:
     * their name kept, their terms and contact kept where the line leaves them out. Called holding
     * the Audit lock, once the line has been checked.
     */
    private static Person importUpdate(Connection c, String sheet, String user, LocalDate today, Person was,
            PersonInput in) throws SQLException {
        Integer terms = in.terms() == null ? was.terms() : termsValue(in);
        // the terms from the beginning of time, kept when the line leaves the terms in force as they are
        Integer baseTerms = java.util.Objects.equals(terms, was.terms()) ? terms(c, was.id()) : terms;
        String contact = in.contact() == null ? was.contact() : in.contact();
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        c.setAutoCommit(false);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET terms = ?, contact = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setObject(1, baseTerms, java.sql.Types.INTEGER);
            ps.setString(2, contact);
            ps.setLong(3, was.id());
            ps.setString(4, sheet);
            executeUnique(ps);
            // as the person form: the grade unchanged with no from-date records no grade
            if (!in.grade().equals(was.grade())) {
                recordGrade(c, was.id(), today, in.grade());
            }
            c.commit();
        } catch (RuntimeException | SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(true);
        }
        Person now = find(c, sheet, was.id());
        Audit.record("PERSON_EDITED sheet=" + sheet + " by=" + user
                + " name=" + now.name() + " grade=" + now.grade()
                + (java.util.Objects.equals(terms, was.terms()) ? "" : " terms=" + (now.terms() == null ? "" : now.terms()))
                + (java.util.Objects.equals(contact, was.contact()) ? ""
                        : " contact=" + (contact == null ? "" : contact)));
        Rollup.record(c, sheet, user, before);
        return now;
    }

    /** The id of the sheet's person using this contact; null if none. */
    private static Long contactHolder(Connection c, String sheet, String contact) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND contact = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /**
     * PUT /api/sheets/{id}/people/{personId} {name, grade, version} -> {id, name, grade, version}.
     * {@code version} is the version the editor loaded; when someone has saved the person since,
     * the edit is refused (409) with {error: "stale", current: {id, name, grade, version}}.
     */
    public static void update(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonInput in = valid(ctx);
        if (in.version() == null) {
            throw new BadRequestResponse("version is required");
        }
        int version = in.version();
        LocalDate today = SheetController.today(sheet);
        LocalDate from = in.gradeFrom() == null ? null : SheetController.parseDate(in.gradeFrom());
        LocalDate termsFrom = in.termsFrom() == null ? null : SheetController.parseDate(in.termsFrom());
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, terms = ?, contact = ?, tags = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
            ps.setString(1, in.name());
            ps.setString(3, in.contact());
            ps.setString(4, in.tags());
            ps.setLong(5, personId);
            ps.setString(6, sheet);
            ps.setInt(7, version);
            synchronized (Audit.class) {
                Person was = find(c, sheet, personId);
                if (was == null) {
                    throw new NotFoundResponse("no such person");
                }
                // terms with no from-date are those from the beginning of time; a save leaving them as
                // the row showed them (in force on the sheet's today) records nothing
                boolean baseTerms = termsFrom == null && !java.util.Objects.equals(termsValue(in), was.terms());
                ps.setObject(2, baseTerms ? termsValue(in) : terms(c, personId), java.sql.Types.INTEGER);
                // a save leaving the grade as it was, with no from-date, does not choose it
                if (from != null || !in.grade().equals(was.grade())) {
                    GradeController.refuseIfRetired(c, sheet, in.grade());
                }
                refuseIfAlias(c, sheet, in.name());
                // a person clashing with the tree may only be saved renamed to a name that does not
                refuseIfUsedInTree(sheet, in.name());
                for (String alias : was.aliases()) {
                    refuseIfUsedInTree(sheet, alias);
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    if (executeUnique(ps) == 0) {
                        c.rollback();
                        ctx.status(409).json(new Stale("stale", find(c, sheet, personId)));
                        return;
                    }
                    // A save leaving the grade as the row showed it, with no from-date, records no grade.
                    if (from != null || !in.grade().equals(was.grade())) {
                        recordGrade(c, personId, from == null ? today : from, in.grade());
                    }
                    if (termsFrom != null) {
                        recordTerms(c, personId, termsFrom, termsValue(in));
                    }
                    ClaimController.keepTags(c, sheet, ClaimController.tagList(in.tags()));
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Person now = find(c, sheet, personId);
                Audit.record("PERSON_EDITED sheet=" + sheet + " by=" + user
                        + " name=" + in.name() + " grade=" + now.grade()
                        + (termsFrom == null && !baseTerms ? ""
                                : " terms=" + (now.terms() == null ? "" : now.terms()))
                        + (java.util.Objects.equals(in.contact(), was.contact()) ? ""
                                : " contact=" + (in.contact() == null ? "" : in.contact())));
                Rollup.record(c, sheet, user, before);
                ctx.json(now);
            }
        }
    }

    record BulkGradeInput(List<Long> ids, String grade, String from) {
    }

    record BulkGradeResult(int graded, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people/grade {ids, grade, from} -> {graded, people}. Gives each listed
     * person, in list order, the grade from the date (blank: the sheet's today) exactly as the person
     * form would, keeping their name and terms: a PERSON_EDITED line and the rollup per person.
     * A viewer's request, or one on an archived sheet, goes through with no one graded (0).
     * Refused (400/404), changing nothing, for no one selected, a bad grade or date, or a person not
     * on the sheet.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkGradeInput in = ctx.bodyAsClass(BulkGradeInput.class);
        if (in == null || in.ids() == null || in.ids().isEmpty()) {
            throw new BadRequestResponse("select the people to grade");
        }
        String grade = in.grade() == null ? "" : in.grade().trim();
        if (!GradeController.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        String fromText = in.from() == null ? "" : in.from().trim();
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            from = SheetController.parseDate(fromText);
            if (from == null) {
                throw new BadRequestResponse("the grade's from-date must be yyyy-mm-dd");
            }
        }
        LocalDate today = SheetController.today(sheet);
        if (RoleController.isViewer(sheet, user) || SheetController.isArchived(sheet)) {
            ctx.json(new BulkGradeResult(0, List.of())); // a viewer, or an archived sheet, changes nothing
            return;
        }
        Set<Long> selected = new java.util.HashSet<>(in.ids());
        selected.remove(null);
        List<Person> changed = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                List<Long> ids = inListOrder(c, sheet, selected);
                if (ids.size() < selected.size()) {
                    throw new NotFoundResponse("no such person");
                }
                List<Person> was = new ArrayList<>();
                for (long id : ids) {
                    Person p = find(c, sheet, id);
                    if (p == null) {
                        throw new NotFoundResponse("no such person");
                    }
                    was.add(p);
                    if (from != null || !grade.equals(p.grade())) {
                        GradeController.refuseIfRetired(c, sheet, grade);
                    }
                }
                for (Person p : was) {
                    changed.add(regrade(c, sheet, user, p, grade, from == null ? today : from, from != null));
                }
            }
        }
        ctx.json(new BulkGradeResult(changed.size(), changed));
    }

    /**
     * Gives the person the grade from the date exactly as the person form would, keeping their name
     * and terms: bumps their version, records the grade (unless it is unchanged and no from-date was
     * given), and writes PERSON_EDITED and the rollup. Call holding the Audit lock.
     */
    static Person regrade(Connection c, String sheet, String user, Person p, String grade,
            LocalDate from, boolean fromGiven) throws SQLException {
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        c.setAutoCommit(false);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, p.id());
            ps.setString(2, sheet);
            ps.executeUpdate();
            // as the person form: the grade unchanged with no from-date records no grade
            if (fromGiven || !grade.equals(p.grade())) {
                recordGrade(c, p.id(), from, grade);
            }
            c.commit();
        } catch (RuntimeException | SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(true);
        }
        Person now = find(c, sheet, p.id());
        Audit.record("PERSON_EDITED sheet=" + sheet + " by=" + user
                + " name=" + now.name() + " grade=" + now.grade());
        Rollup.record(c, sheet, user, before);
        return now;
    }

    record GradeInput(String grade) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/grade {grade} -> person. The row's inline grade: gives
     * the person the grade from the sheet's today exactly as the person form would (PERSON_EDITED and
     * the rollup). Refused (400/404), changing nothing, for a bad grade or a person not on the sheet;
     * a viewer's or an archived sheet's request is refused before it reaches here.
     */
    public static void grade(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        GradeInput in = ctx.bodyAsClass(GradeInput.class);
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        if (!GradeController.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        LocalDate today = SheetController.today(sheet);
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Person was = find(c, sheet, personId);
                if (was == null) {
                    throw new NotFoundResponse("no such person");
                }
                if (!grade.equals(was.grade())) {
                    GradeController.refuseIfRetired(c, sheet, grade);
                }
                ctx.json(regrade(c, sheet, user, was, grade, today, false));
            }
        }
    }

    /** The given people on the sheet, in their list positions (ids not on the sheet left out). */
    private static List<Long> inListOrder(Connection c, String sheet, Set<Long> selected) throws SQLException {
        List<Long> ordered = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (selected.contains(rs.getLong(1))) {
                        ordered.add(rs.getLong(1));
                    }
                }
            }
        }
        return ordered;
    }

    record MoveInput(String direction) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/move {direction: up|down} -> [people in list order].
     * Swaps the person's position with the neighbour's above (up) or below (down) and records
     * PERSON_MOVED with the person's new position counting from 1. The top person cannot move up nor
     * the bottom one down: refused (409), changing nothing.
     */
    public static void move(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        MoveInput in = ctx.bodyAsClass(MoveInput.class);
        String direction = in == null || in.direction() == null ? "" : in.direction().trim();
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("direction must be up or down");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                List<long[]> order = new ArrayList<>(); // {id, position}
                List<String> names = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, position, name FROM person WHERE sheet_id = ? ORDER BY position")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            order.add(new long[] {rs.getLong(1), rs.getLong(2)});
                            names.add(rs.getString(3));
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
                    throw new NotFoundResponse("no such person");
                }
                int to = direction.equals("up") ? at - 1 : at + 1;
                if (to < 0) {
                    throw new ConflictResponse("the first person cannot move up");
                }
                if (to >= order.size()) {
                    throw new ConflictResponse("the last person cannot move down");
                }
                long[] mover = order.get(at);
                long[] other = order.get(to);
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE person SET position = ? WHERE id = ?")) {
                        ps.setLong(1, other[1]);
                        ps.setLong(2, mover[0]);
                        ps.executeUpdate();
                        ps.setLong(1, mover[1]);
                        ps.setLong(2, other[0]);
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("PERSON_MOVED sheet=" + sheet + " by=" + user
                        + " name=" + names.get(at) + " position=" + (to + 1));
            }
        }
        list(ctx);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire {date} -> person. Retires the person from the
     * date (blank takes the sheet's today); they count as retired at once, whatever the date. From
     * the day the sheet's today reaches that date, their OPEN and PENDING claims no statement binds
     * leave the live totals (see {@link Rollup#COUNTS}), so it records the rollup.
     */
    public static void retire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        RetireInput in = ctx.bodyAsClass(RetireInput.class);
        String dateText = in == null || in.date() == null ? "" : in.date().trim();
        LocalDate date;
        if (dateText.isEmpty()) {
            date = SheetController.today(sheet);
        } else {
            date = SheetController.parseDate(dateText);
            if (date == null) {
                throw new BadRequestResponse("date must be yyyy-mm-dd");
            }
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setDate(1, java.sql.Date.valueOf(date));
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            synchronized (Audit.class) {
                Person p = find(c, sheet, personId);
                if (p == null) {
                    throw new NotFoundResponse("no such person");
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("no such person");
                }
                Audit.record("PERSON_RETIRED sheet=" + sheet + " by=" + user
                        + " name=" + p.name() + " from=" + date);
                // reaching the retirement date leaves the person's OPEN and PENDING claims out of the totals
                Rollup.record(c, sheet, user, before);
            }
            ctx.json(find(c, sheet, personId));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unretire -> person. Unretires a retired person on the
     * sheet's today: they are no longer retired, and the retirement is kept as a past one from its
     * date to that today (see {@link #refuseIfRetired}). Their claims count again, so it records the
     * rollup. Refused (409) for anyone not retired; (404) for a person not on the sheet.
     */
    public static void unretire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        LocalDate today = SheetController.today(sheet);
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Person p = find(c, sheet, personId);
                if (p == null) {
                    throw new NotFoundResponse("no such person");
                }
                if (p.retiredFrom() == null) {
                    throw new ConflictResponse("the person is not retired");
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO person_retirement (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
                        ps.setLong(1, personId);
                        ps.setDate(2, java.sql.Date.valueOf(p.retiredFrom()));
                        ps.setDate(3, java.sql.Date.valueOf(today));
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET retired_from = NULL, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, personId);
                        ps.setString(2, sheet);
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("PERSON_UNRETIRED sheet=" + sheet + " by=" + user
                        + " name=" + p.name() + " on=" + today);
                // their OPEN and PENDING claims count in the totals again
                Rollup.record(c, sheet, user, before);
            }
            ctx.json(find(c, sheet, personId));
        }
    }

    record BulkRetireInput(List<Long> ids, String date) {
    }

    record BulkRetireResult(int retired, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people/retire {ids, date} -> {retired, people}. Retires each listed
     * person, in list order, from the date (blank: the sheet's today) exactly as the row's retire
     * does: a PERSON_RETIRED line and the rollup per person. A viewer's request, or one on an
     * archived sheet, goes through with no one retired (0). Refused (400/404), changing nothing,
     * for no one selected, a bad date, or a person not on the sheet.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkRetireInput in = ctx.bodyAsClass(BulkRetireInput.class);
        if (in == null || in.ids() == null || in.ids().isEmpty()) {
            throw new BadRequestResponse("select the people to retire");
        }
        String dateText = in.date() == null ? "" : in.date().trim();
        LocalDate date;
        if (dateText.isEmpty()) {
            date = SheetController.today(sheet);
        } else {
            date = SheetController.parseDate(dateText);
            if (date == null) {
                throw new BadRequestResponse("date must be yyyy-mm-dd");
            }
        }
        if (RoleController.isViewer(sheet, user) || SheetController.isArchived(sheet)) {
            ctx.json(new BulkRetireResult(0, List.of())); // a viewer, or an archived sheet, changes nothing
            return;
        }
        Set<Long> selected = new java.util.HashSet<>(in.ids());
        selected.remove(null);
        List<Person> changed = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                List<Long> ids = inListOrder(c, sheet, selected);
                if (ids.size() < selected.size()) {
                    throw new NotFoundResponse("no such person");
                }
                List<Person> was = new ArrayList<>();
                for (long id : ids) {
                    Person p = find(c, sheet, id);
                    if (p == null) {
                        throw new NotFoundResponse("no such person");
                    }
                    was.add(p);
                }
                for (Person p : was) {
                    Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET retired_from = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                        ps.setDate(1, java.sql.Date.valueOf(date));
                        ps.setLong(2, p.id());
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                    Audit.record("PERSON_RETIRED sheet=" + sheet + " by=" + user
                            + " name=" + p.name() + " from=" + date);
                    Rollup.record(c, sheet, user, before);
                    changed.add(find(c, sheet, p.id()));
                }
            }
        }
        ctx.json(new BulkRetireResult(changed.size(), changed));
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold {from, to} -> person. Adds a hold to the person
     * from a date (blank takes the sheet's today) to an optional to-date (blank: no end), both
     * inclusive; refused (400) for a bad date or a to-date before the from-date. A held person's
     * claims still count in every total; a hold in force only takes them out of the pool cuts (see
     * PoolController). A hold ends on its to-date: there is no release.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        HoldInput in = ctx.bodyAsClass(HoldInput.class);
        String fromText = in == null || in.from() == null ? "" : in.from().trim();
        String toText = in == null || in.to() == null ? "" : in.to().trim();
        LocalDate from = holdFrom(sheet, fromText);
        LocalDate to = holdTo(toText, from);
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Person p = find(c, sheet, personId);
                if (p == null) {
                    throw new NotFoundResponse("no such person");
                }
                addHold(c, sheet, user, p, from, to);
            }
            ctx.json(find(c, sheet, personId));
        }
    }

    /** Parses a hold's from-date (blank: the sheet's today); refused (400) for a bad date. */
    private static LocalDate holdFrom(String sheet, String fromText) throws SQLException {
        LocalDate from = fromText.isEmpty() ? SheetController.today(sheet) : SheetController.parseDate(fromText);
        if (from == null) {
            throw new BadRequestResponse("from must be yyyy-mm-dd");
        }
        return from;
    }

    /** Parses a hold's to-date (blank: no end); refused (400) for a bad date or one before from. */
    private static LocalDate holdTo(String toText, LocalDate from) {
        if (toText.isEmpty()) {
            return null;
        }
        LocalDate to = SheetController.parseDate(toText);
        if (to == null) {
            throw new BadRequestResponse("to must be yyyy-mm-dd");
        }
        if (to.isBefore(from)) {
            throw new BadRequestResponse("to must not be before from");
        }
        return to;
    }

    /**
     * Adds a hold to the person, as the row's hold does: the hold, a PERSON_HELD line and the
     * rollup. Called holding the Audit lock.
     */
    private static void addHold(Connection c, String sheet, String user, Person p, LocalDate from, LocalDate to)
            throws SQLException {
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_hold (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, p.id());
            ps.setDate(2, java.sql.Date.valueOf(from));
            ps.setDate(3, to == null ? null : java.sql.Date.valueOf(to));
            ps.executeUpdate();
        }
        try (PreparedStatement v = c.prepareStatement(
                "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            v.setLong(1, p.id());
            v.setString(2, sheet);
            v.executeUpdate();
        }
        Audit.record("PERSON_HELD sheet=" + sheet + " by=" + user
                + " name=" + p.name() + " from=" + from);
        Rollup.record(c, sheet, user, before);
    }

    record BulkHoldInput(List<Long> ids, String from, String to) {
    }

    record BulkHoldResult(int held, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people/hold {ids, from, to} -> {held, people}. Holds each listed person,
     * in list order, from a date (blank: the sheet's today) to an optional to-date exactly as the
     * row's hold does: a PERSON_HELD line and the rollup per person. A viewer's request, or one on an
     * archived sheet, goes through with no one held (0). Refused (400/404), changing nothing, for no
     * one selected, a bad date, a to-date before the from-date, or a person not on the sheet.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        BulkHoldInput in = ctx.bodyAsClass(BulkHoldInput.class);
        if (in == null || in.ids() == null || in.ids().isEmpty()) {
            throw new BadRequestResponse("select the people to hold");
        }
        LocalDate from = holdFrom(sheet, in.from() == null ? "" : in.from().trim());
        LocalDate to = holdTo(in.to() == null ? "" : in.to().trim(), from);
        if (RoleController.isViewer(sheet, user) || SheetController.isArchived(sheet)) {
            ctx.json(new BulkHoldResult(0, List.of())); // a viewer, or an archived sheet, changes nothing
            return;
        }
        Set<Long> selected = new java.util.HashSet<>(in.ids());
        selected.remove(null);
        List<Person> changed = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                List<Long> ids = inListOrder(c, sheet, selected);
                if (ids.size() < selected.size()) {
                    throw new NotFoundResponse("no such person");
                }
                List<Person> was = new ArrayList<>();
                for (long id : ids) {
                    Person p = find(c, sheet, id);
                    if (p == null) {
                        throw new NotFoundResponse("no such person");
                    }
                    was.add(p);
                }
                for (Person p : was) {
                    addHold(c, sheet, user, p, from, to);
                    changed.add(find(c, sheet, p.id()));
                }
            }
        }
        ctx.json(new BulkHoldResult(changed.size(), changed));
    }

    record FlagInput(String reason, String until) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/flag {reason, until} -> person. A steward flags the
     * person with a reason (trimmed, required) until a date (blank takes the sheet's today), replacing
     * any flag before; PERSON_FLAGGED. While the sheet's today is on or before the until-date the flag
     * is in force (the person's flag is its reason): only a steward may open the person's claims.
     * Refused (writing nothing) for a blank reason or bad date (400), or anyone but a steward (409).
     */
    public static void flag(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        FlagInput in = ctx.bodyAsClass(FlagInput.class);
        String reason = in == null || in.reason() == null ? "" : in.reason().trim();
        String untilText = in == null || in.until() == null ? "" : in.until().trim();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("a flag needs a reason");
        }
        LocalDate until = untilText.isEmpty() ? SheetController.today(sheet) : SheetController.parseDate(untilText);
        if (until == null) {
            throw new BadRequestResponse("until must be yyyy-mm-dd");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Person p = find(c, sheet, personId);
                if (p == null) {
                    throw new NotFoundResponse("no such person");
                }
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can flag a person");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET flag_reason = ?, flag_until = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, reason);
                    ps.setDate(2, java.sql.Date.valueOf(until));
                    ps.setLong(3, personId);
                    ps.setString(4, sheet);
                    ps.executeUpdate();
                }
                Audit.record("PERSON_FLAGGED sheet=" + sheet + " by=" + user
                        + " name=" + p.name() + " reason=" + reason + " until=" + until);
            }
            ctx.json(find(c, sheet, personId));
        }
    }

    record ApproverInput(String user) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/approver {user} -> person. Sets the person's approver (a
     * user name, trimmed; blank clears it); APPROVER_SET. The approver may approve or reject the
     * person's PENDING claims as a steward may.
     */
    public static void approver(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        ApproverInput in = ctx.bodyAsClass(ApproverInput.class);
        String approver = in == null || in.user() == null ? "" : in.user().trim();
        if (approver.contains(" ")) {
            throw new BadRequestResponse("an approver is a single user name");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Person p = find(c, sheet, personId);
                if (p == null) {
                    throw new NotFoundResponse("no such person");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET approver = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, approver.isEmpty() ? null : approver);
                    ps.setLong(2, personId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Audit.record("APPROVER_SET sheet=" + sheet + " by=" + user + " name=" + p.name() + " user=" + approver);
            }
            ctx.json(find(c, sheet, personId));
        }
    }

    /** Whether the user is the person's approver. */
    static boolean isApprover(Connection c, String sheet, String user, long personId) throws SQLException {
        Person p = find(c, sheet, personId);
        return p != null && user.equals(p.approver());
    }

    /**
     * Refuses (409) opening a claim of a person whose flag is in force, for anyone but a steward.
     */
    static void refuseIfFlagged(Connection c, String sheet, String user, long personId) throws SQLException {
        Person p = find(c, sheet, personId);
        if (p != null && p.flag() != null
                && !RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
            throw new ConflictResponse(p.name() + " is flagged (" + p.flag() + "): only a steward can open their claims");
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons {patronId} -> person. Names another person on
     * the sheet as the person's patron; refused for the person themselves (400), a person not on
     * the sheet (404), or one already their patron (409).
     */
    public static void addPatron(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PatronInput in = ctx.bodyAsClass(PatronInput.class);
        if (in == null || in.patronId() == null) {
            throw new BadRequestResponse("patronId is required");
        }
        long patronId = in.patronId();
        if (patronId == personId) {
            throw new BadRequestResponse("a person cannot be their own patron");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_patron (person_id, patron_id) VALUES (?, ?)")) {
            synchronized (Audit.class) {
                Person p = find(c, sheet, personId);
                Person patron = find(c, sheet, patronId);
                if (p == null || patron == null) {
                    throw new NotFoundResponse("no such person");
                }
                if (p.patronIds().contains(patronId)) {
                    throw new ConflictResponse("that person is already a patron");
                }
                ps.setLong(1, personId);
                ps.setLong(2, patronId);
                ps.executeUpdate();
                Audit.record("PATRON_ADDED sheet=" + sheet + " by=" + user
                        + " name=" + p.name() + " patron=" + patron.name());
            }
            ctx.json(find(c, sheet, personId));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/aliases {alias} -> person. Gives the person an alias
     * (trimmed); refused for a blank alias (400), a person not on the sheet (404), or one equal, as
     * names are compared, to any name or alias on the sheet (409).
     */
    public static void addAlias(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        AliasInput in = ctx.bodyAsClass(AliasInput.class);
        String alias = in == null || in.alias() == null ? "" : in.alias().trim();
        if (alias.isEmpty()) {
            throw new BadRequestResponse("alias is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Person p = find(c, sheet, personId);
                if (p == null) {
                    throw new NotFoundResponse("no such person");
                }
                if (namedOrAliased(c, sheet, alias) != null) {
                    throw new ConflictResponse("that name is already in use on this sheet");
                }
                refuseIfUsedInTree(sheet, alias);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (person_id, sheet_id, alias) VALUES (?, ?, ?)")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    ps.setString(3, alias);
                    executeUnique(ps);
                }
                try (PreparedStatement v = c.prepareStatement(
                        "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    v.setLong(1, personId);
                    v.setString(2, sheet);
                    v.executeUpdate();
                }
                Audit.record("PERSON_ALIAS_ADDED sheet=" + sheet + " by=" + user
                        + " name=" + p.name() + " alias=" + alias);
            }
            ctx.json(find(c, sheet, personId));
        }
    }

    record MergeInput(Long intoId) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge {intoId} -> the person merged into. A steward
     * merges the person into another on the sheet: the merged person's claims move to the other
     * (numbers and dates kept, listed after the other's claims in the order they were added, each
     * keeping any figure a statement bound); the merged person's statements join the other's (the
     * count is the sum; the other's last statement stays theirs, or, having none, becomes the merged
     * person's); the merged name and aliases become the other's aliases;
     * the merged person's patrons are added to the other's (never the other themselves, no repeats);
     * anyone naming the merged person as patron names the other instead (no repeats, never
     * themselves); the merged person's pool memberships move to the other (shares added, at most
     * 100.00, when the other is already a member); their fixed figures for closed or soft-closed
     * periods (due-total and carried) add to the other's. Their holds, watchers, grades and contact
     * are dropped with them. Refused (409, writing nothing) for anyone but a
     * steward, the same person, or either of them retired; (404) for a person not on the sheet.
     * Writes PERSON_MERGED from=<name> into=<name> and the ROLLUP/TOTALS lines that follow.
     */
    public static void merge(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long fromId = ctx.pathParamAsClass("personId", Long.class).get();
        MergeInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(MergeInput.class);
        if (in == null || in.intoId() == null) {
            throw new BadRequestResponse("pick the person to merge into");
        }
        long intoId = in.intoId();
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can merge people");
                }
                Person from = find(c, sheet, fromId);
                Person into = find(c, sheet, intoId);
                if (from == null || into == null) {
                    throw new NotFoundResponse("no such person");
                }
                if (fromId == intoId) {
                    throw new ConflictResponse("a person cannot be merged into themselves");
                }
                if (from.retiredFrom() != null || into.retiredFrom() != null) {
                    throw new ConflictResponse("a retired person cannot be merged");
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    long mergeId = keepMerge(c, sheet, user, fromId, intoId, from.name());
                    mergeRows(c, sheet, fromId, intoId, from.name());
                    keepNameAlias(c, mergeId, intoId, from.name());
                    update(c, "UPDATE person SET version = version + 1 WHERE id = ?", intoId);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("PERSON_MERGED sheet=" + sheet + " by=" + user
                        + " from=" + from.name() + " into=" + into.name());
                Rollup.record(c, sheet, user, before);
            }
            ctx.json(find(c, sheet, intoId));
        }
    }

    /**
     * Keeps, before a merge, what an undo needs: the merged person's row, grades and terms, the claims
     * that will move (with their places) and the aliases that will move (not those the other already
     * has). Returns the merge's id.
     */
    private static long keepMerge(Connection c, String sheet, String user, long fromId, long intoId, String fromName)
            throws SQLException {
        long mergeId;
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO person_merge (sheet_id, into_id, from_id,"
                + " merged_on, merged_by, name, version, retired_from, terms, contact, origin_sheet, tags,"
                + " origin_on, flag_reason, flag_until, approver) SELECT ?, ?, id, ?, ?, name, version,"
                + " retired_from, terms, contact, origin_sheet, tags, origin_on, flag_reason, flag_until, approver"
                + " FROM person WHERE id = ?", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setObject(3, SheetController.today(sheet));
            ps.setString(4, user);
            ps.setLong(5, fromId);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                mergeId = rs.getLong(1);
            }
        }
        update(c, "INSERT INTO person_merge_grade (merge_id, from_date, grade) SELECT ?, from_date, grade"
                + " FROM person_grade WHERE person_id = ?", mergeId, fromId);
        update(c, "INSERT INTO person_merge_terms (merge_id, from_date, terms) SELECT ?, from_date, terms"
                + " FROM person_terms WHERE person_id = ?", mergeId, fromId);
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO person_merge_claim (merge_id, claim_id,"
                + " list_order) SELECT ?, id, list_order FROM claim WHERE sheet_id = ? AND person_id = ?")) {
            ps.setLong(1, mergeId);
            ps.setString(2, sheet);
            ps.setLong(3, fromId);
            ps.executeUpdate();
        }
        update(c, "INSERT INTO person_merge_alias (merge_id, alias_id) SELECT ?, a.id FROM person_alias a"
                + " WHERE a.person_id = ? AND NOT EXISTS (SELECT 1 FROM person_alias o WHERE o.person_id = ?"
                + " AND o.alias = a.alias)", mergeId, fromId, intoId);
        // the merged name becomes an alias only when the other does not have it already
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_alias WHERE person_id = ? AND alias = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, fromName);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    update(c, "UPDATE person_merge SET name_alias_id = -1 WHERE id = ?", mergeId);
                }
            }
        }
        return mergeId;
    }

    /** Records, after a merge, the alias the merged name became (unless the other had it already). */
    private static void keepNameAlias(Connection c, long mergeId, long intoId, String fromName) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE person_merge SET name_alias_id ="
                + " (SELECT id FROM person_alias WHERE person_id = ? AND alias = ?)"
                + " WHERE id = ? AND name_alias_id IS NULL")) {
            ps.setLong(1, intoId);
            ps.setString(2, fromName);
            ps.setLong(3, mergeId);
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge-undo -> the person restored. The steward who made
     * the last merge into the person undoes it on the same sheet-today: the merged person is back (their
     * id, fields, grades and terms) at the end of the list, with the claims that came from them (in their
     * places, numbers and status as they are now) and their own aliases, which leave the other's (as
     * does the alias their name became). Patron, pool and other changes stay. Refused (409, writing
     * nothing) for a person with no merge to undo, a later sheet-today, or anyone else; (404) for a
     * person not on the sheet. Writes PERSON_MERGE_UNDONE name=<restored> from=<other> and the rollup.
     */
    public static void mergeUndo(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long intoId = ctx.pathParamAsClass("personId", Long.class).get();
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        long fromId;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can undo a merge");
                }
                Person into = find(c, sheet, intoId);
                if (into == null) {
                    throw new NotFoundResponse("no such person");
                }
                long mergeId;
                String name;
                Long nameAliasId;
                try (PreparedStatement ps = c.prepareStatement("SELECT id, from_id, merged_on, merged_by, undone,"
                        + " name, name_alias_id FROM person_merge WHERE sheet_id = ? AND into_id = ?"
                        + " ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, intoId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getBoolean(5)) {
                            throw new ConflictResponse("the person has no merge to undo");
                        }
                        if (!today.equals(rs.getDate(3).toLocalDate())) {
                            throw new ConflictResponse("a merge can only be undone on the day it was made");
                        }
                        if (!user.equals(rs.getString(4))) {
                            throw new ConflictResponse("only the steward who made the merge can undo it");
                        }
                        mergeId = rs.getLong(1);
                        fromId = rs.getLong(2);
                        name = rs.getString(6);
                        nameAliasId = (Long) rs.getObject(7, Long.class);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ?"
                        + " OR (sheet_id = ? AND name_key = LOWER(?))")) {
                    ps.setLong(1, fromId);
                    ps.setString(2, sheet);
                    ps.setString(3, name.trim());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("the merged person's name is in use again");
                        }
                    }
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    if (nameAliasId != null) {
                        update(c, "DELETE FROM person_alias WHERE id = ? AND person_id = ?", nameAliasId, intoId);
                    }
                    update(c, "INSERT INTO person (id, sheet_id, name, version, retired_from, terms, contact,"
                            + " origin_sheet, tags, origin_on, flag_reason, flag_until, approver)"
                            + " SELECT from_id, sheet_id, name, version + 1, retired_from, terms, contact, origin_sheet,"
                            + " tags, origin_on, flag_reason, flag_until, approver FROM person_merge WHERE id = ?", mergeId);
                    update(c, "INSERT INTO person_grade (person_id, from_date, grade) SELECT ?, from_date, grade"
                            + " FROM person_merge_grade WHERE merge_id = ?", fromId, mergeId);
                    update(c, "INSERT INTO person_terms (person_id, from_date, terms) SELECT ?, from_date, terms"
                            + " FROM person_merge_terms WHERE merge_id = ?", fromId, mergeId);
                    update(c, "UPDATE claim k SET person_id = ?, list_order = (SELECT m.list_order FROM"
                            + " person_merge_claim m WHERE m.merge_id = ? AND m.claim_id = k.id) WHERE k.person_id = ?"
                            + " AND k.id IN (SELECT m.claim_id FROM person_merge_claim m WHERE m.merge_id = ?)",
                            fromId, mergeId, intoId, mergeId);
                    update(c, "UPDATE person_alias SET person_id = ? WHERE person_id = ? AND id IN"
                            + " (SELECT m.alias_id FROM person_merge_alias m WHERE m.merge_id = ?)", fromId, intoId, mergeId);
                    update(c, "UPDATE person_merge SET undone = TRUE WHERE id = ?", mergeId);
                    update(c, "UPDATE person SET version = version + 1 WHERE id = ?", intoId);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("PERSON_MERGE_UNDONE sheet=" + sheet + " by=" + user
                        + " name=" + name + " from=" + into.name());
                Rollup.record(c, sheet, user, before);
            }
            ctx.json(find(c, sheet, fromId));
        }
    }

    /**
     * Merges one person into another on the sheet within the caller's transaction, as {@link #merge}
     * describes (the caller has made its checks and writes the audit lines): the merged person's claims
     * (those on this sheet) move to the other, listed after theirs and keeping any figure a statement
     * bound; their statements join the other's, before the other's own; their name and aliases join the other's aliases; patrons and pool memberships follow; the
     * rest is dropped with the merged person.
     */
    static void mergeRows(Connection c, String sheet, long fromId, long intoId, String fromName) throws SQLException {
        // claims: in the order they were added, each listed as the other's newest
        List<Long> claimIds = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY list_order")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claimIds.add(rs.getLong(1));
                }
            }
        }
        // a claim a statement bound with no figure (n/a) keeps n/a: it is not worked out afresh
        // under the other's grades
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET stated_na = TRUE WHERE sheet_id = ?"
                + " AND person_id = ? AND stated AND stated_due IS NULL AND settled_due IS NULL")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, "
                        + "list_order = NEXT VALUE FOR claim_list_order WHERE id = ? AND sheet_id = ?")) {
            for (long claimId : claimIds) {
                ps.setLong(1, intoId);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
        }
        // aliases move (one the other already has, as typed, is not repeated); the merged name is
        // added as an alias once the person is gone
        update(c, "DELETE FROM person_alias a WHERE a.person_id = ? AND EXISTS (SELECT 1 FROM person_alias o"
                + " WHERE o.person_id = ? AND o.alias = a.alias)", fromId, intoId);
        update(c, "UPDATE person_alias SET person_id = ? WHERE person_id = ?", intoId, fromId);
        // the merged person's patrons become the other's
        update(c, "INSERT INTO person_patron (person_id, patron_id) SELECT ?, pp.patron_id FROM person_patron pp"
                + " WHERE pp.person_id = ? AND pp.patron_id <> ? AND pp.patron_id NOT IN"
                + " (SELECT x.patron_id FROM person_patron x WHERE x.person_id = ?) ORDER BY pp.position", intoId, fromId, intoId, intoId);
        // anyone naming the merged person names the other instead
        update(c, "INSERT INTO person_patron (person_id, patron_id, position) SELECT pp.person_id, ?, pp.position FROM person_patron pp"
                + " WHERE pp.patron_id = ? AND pp.person_id NOT IN (?, ?) AND pp.person_id NOT IN"
                + " (SELECT x.person_id FROM person_patron x WHERE x.patron_id = ?)", intoId, fromId, intoId, fromId, intoId);
        update(c, "DELETE FROM person_patron WHERE person_id = ? OR patron_id = ?", fromId, fromId);
        // pool memberships: shares added where the other is already a member
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE pool_member m SET share = LEAST(100, share + (SELECT f.share FROM pool_member f"
                        + " WHERE f.sheet_id = m.sheet_id AND f.pool_name = m.pool_name AND f.person_id = ?))"
                        + " WHERE m.sheet_id = ? AND m.person_id = ? AND EXISTS (SELECT 1 FROM pool_member f"
                        + " WHERE f.sheet_id = m.sheet_id AND f.pool_name = m.pool_name AND f.person_id = ?)")) {
            ps.setLong(1, fromId);
            ps.setString(2, sheet);
            ps.setLong(3, intoId);
            ps.setLong(4, fromId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM pool_member m WHERE m.sheet_id = ? AND m.person_id = ? AND EXISTS (SELECT 1"
                        + " FROM pool_member o WHERE o.sheet_id = m.sheet_id AND o.pool_name = m.pool_name"
                        + " AND o.person_id = ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        update(c, "UPDATE pool_member SET person_id = ? WHERE person_id = ?", intoId, fromId);
        // crews: the other leads what the merged person led; a membership the other already has, or
        // of a crew the other leads, is dropped
        update(c, "UPDATE crew SET lead_id = ? WHERE lead_id = ?", intoId, fromId);
        update(c, "DELETE FROM crew_member m WHERE m.person_id = ? AND (EXISTS (SELECT 1 FROM crew_member o"
                + " WHERE o.sheet_id = m.sheet_id AND o.crew_name = m.crew_name AND o.person_id = ?) OR EXISTS"
                + " (SELECT 1 FROM crew w WHERE w.sheet_id = m.sheet_id AND w.name = m.crew_name AND w.lead_id = ?))",
                fromId, intoId, intoId);
        update(c, "UPDATE crew_member SET person_id = ? WHERE person_id = ?", intoId, fromId);
        update(c, "DELETE FROM crew_member m WHERE EXISTS (SELECT 1 FROM crew w WHERE w.sheet_id = m.sheet_id"
                + " AND w.name = m.crew_name AND w.lead_id = m.person_id)");
        // statements move, placed before the other's own (in their order), so the other's last
        // statement stays theirs, or becomes the merged person's when they had none
        long offset = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT (SELECT MAX(COALESCE(f.list_order, f.id)) FROM statement f WHERE f.person_id = ?)"
                        + " - (SELECT MIN(COALESCE(o.list_order, o.id)) FROM statement o WHERE o.person_id = ?) + 1")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    offset = Math.max(0, rs.getLong(1)); // 0 (null) when either has none
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE statement SET list_order = COALESCE(list_order, id) - ?, person_id = ?, sheet_id = ?"
                        + " WHERE person_id = ?")) {
            ps.setLong(1, offset);
            ps.setLong(2, intoId);
            ps.setString(3, sheet);
            ps.setLong(4, fromId);
            ps.executeUpdate();
        }
        // claim shares: the merged person's go to the other (added to one the other already holds on
        // the same claim); a share the other would hold on a claim of their own is dropped
        update(c, "UPDATE claim_share s SET share = s.share + (SELECT f.share FROM claim_share f"
                + " WHERE f.claim_id = s.claim_id AND f.person_id = ?) WHERE s.person_id = ? AND EXISTS"
                + " (SELECT 1 FROM claim_share f WHERE f.claim_id = s.claim_id AND f.person_id = ?)", fromId, intoId, fromId);
        update(c, "DELETE FROM claim_share s WHERE s.person_id = ? AND EXISTS (SELECT 1 FROM claim_share o"
                + " WHERE o.claim_id = s.claim_id AND o.person_id = ?)", fromId, intoId);
        update(c, "UPDATE claim_share SET person_id = ? WHERE person_id = ?", intoId, fromId);
        update(c, "DELETE FROM claim_share s WHERE s.person_id = (SELECT k.person_id FROM claim k WHERE k.id = s.claim_id)");
        // dropped with the merged person
        update(c, "DELETE FROM person_hold WHERE person_id = ?", fromId);
        update(c, "DELETE FROM person_retirement WHERE person_id = ?", fromId);
        update(c, "DELETE FROM person_snapshot WHERE person_id = ?", fromId);
        update(c, "DELETE FROM person_watch WHERE person_id = ?", fromId);
        update(c, "DELETE FROM person_grade WHERE person_id = ?", fromId);
        update(c, "DELETE FROM person_terms WHERE person_id = ?", fromId);
        // the merged person's fixed figures for closed or soft-closed periods add to the other's
        update(c, "UPDATE period_person_total t SET"
                + " total = total + (SELECT f.total FROM period_person_total f WHERE f.period_id = t.period_id AND f.person_id = ?),"
                + " carried = carried + (SELECT f.carried FROM period_person_total f WHERE f.period_id = t.period_id AND f.person_id = ?)"
                + " WHERE t.person_id = ? AND EXISTS (SELECT 1 FROM period_person_total f"
                + " WHERE f.period_id = t.period_id AND f.person_id = ?)", fromId, fromId, intoId, fromId);
        update(c, "UPDATE period_person_total t SET person_id = ? WHERE t.person_id = ? AND NOT EXISTS"
                + " (SELECT 1 FROM period_person_total o WHERE o.period_id = t.period_id AND o.person_id = ?)",
                intoId, fromId, intoId);
        update(c, "DELETE FROM period_person_total WHERE person_id = ?", fromId);
        // the merged person's opening balances add to the receiving person's
        update(c, "UPDATE opening_balance SET person_id = ? WHERE person_id = ?", intoId, fromId);
        update(c, "DELETE FROM person WHERE id = ?", fromId);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (person_id, sheet_id, alias) SELECT ?, ?, ? FROM DUAL WHERE NOT EXISTS"
                        + " (SELECT 1 FROM person_alias o WHERE o.person_id = ? AND o.alias = ?)")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setString(3, fromName);
            ps.setLong(4, intoId);
            ps.setString(5, fromName);
            ps.executeUpdate();
        }
    }

    /** Runs an update whose parameters are all ids. */
    private static void update(Connection c, String sql, long... ids) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < ids.length; i++) {
                ps.setLong(i + 1, ids[i]);
            }
            ps.executeUpdate();
        }
    }

    /**
     * The id of the sheet's person with this name or alias, compared as the store compares names
     * (trimmed, without regard to case); null if none.
     */
    static Long namedOrAliased(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)"
                        + " UNION ALL SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            ps.setString(3, sheet);
            ps.setString(4, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** A name or alias in the form names are compared in (trimmed, without regard to case). */
    static String key(String name) {
        return name.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * The other sheets of the sheet's tree, among the sheets that exist: its ancestors (every level
     * up) and its descendants (every level down), read live.
     */
    static Set<String> tree(Connection live, String sheet) throws SQLException {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (String s : RateController.ancestors(live, sheet, Integer.MAX_VALUE)) {
            try (PreparedStatement ps = live.prepareStatement("SELECT 1 FROM PUBLIC.sheet WHERE id = ?")) {
                ps.setString(1, s);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        out.add(s);
                    }
                }
            }
        }
        out.addAll(ConsolidatedController.descendants(live, sheet));
        out.remove(sheet);
        return out;
    }

    /** The names and aliases (compared form) the other sheets of the sheet's tree use. */
    static Set<String> treeKeys(String sheet) throws SQLException {
        return treeKeys(sheet, null);
    }

    /** As {@link #treeKeys(String)}, leaving out one sheet of the tree (null: none). */
    static Set<String> treeKeys(String sheet, String except) throws SQLException {
        Set<String> keys = new java.util.HashSet<>();
        try (Connection live = Database.live().getConnection()) {
            for (String s : tree(live, sheet)) {
                if (s.equals(except)) {
                    continue;
                }
                try (PreparedStatement ps = live.prepareStatement(
                        "SELECT name_key FROM PUBLIC.person WHERE sheet_id = ?"
                                + " UNION ALL SELECT alias_key FROM PUBLIC.person_alias WHERE sheet_id = ?")) {
                    ps.setString(1, s);
                    ps.setString(2, s);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            keys.add(rs.getString(1));
                        }
                    }
                }
            }
        }
        return keys;
    }

    /** Refuses (409) a name or alias another sheet of the sheet's tree already uses as a name or alias. */
    static void refuseIfUsedInTree(String sheet, String name) throws SQLException {
        if (treeKeys(sheet).contains(key(name))) {
            throw new ConflictResponse("the name " + name.trim() + " is already in use on a sheet of this sheet's tree");
        }
    }

    /** Refuses (409) a name equal, as names are compared, to an alias on the sheet. */
    private static void refuseIfAlias(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("that name is already in use on this sheet");
                }
            }
        }
    }

    /**
     * Refuses (409) a claim dated after the person's retirement date. Claims dated on or before it
     * are allowed, even when added after the person was retired.
     */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate claimDate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    java.sql.Date retired = rs.getDate(1);
                    if (retired != null && claimDate.isAfter(retired.toLocalDate())) {
                        throw new ConflictResponse("the person is retired from " + retired.toLocalDate()
                                + "; a claim cannot be dated after that");
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.from_date, r.to_date FROM person_retirement r JOIN person p ON p.id = r.person_id"
                        + " WHERE r.person_id = ? AND p.sheet_id = ? AND r.from_date < ? AND r.to_date > ?"
                        + " ORDER BY r.id LIMIT 1")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, java.sql.Date.valueOf(claimDate));
            ps.setDate(4, java.sql.Date.valueOf(claimDate));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("the person was retired from " + rs.getDate(1).toLocalDate()
                            + " to " + rs.getDate(2).toLocalDate() + "; a claim cannot be dated within that");
                }
            }
        }
    }

    static Person find(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + PERSON_COLUMNS + " FROM person p WHERE p.id = ? AND p.sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? person(rs).clashing(treeKeys(sheet)) : null;
            }
        }
    }

    private static PersonInput valid(Context ctx) {
        return valid(ctx.bodyAsClass(PersonInput.class));
    }

    /** The person form's rules for its fields: refuses (400) a bad one, else the input normalised. */
    static PersonInput valid(PersonInput in) {
        String name = in == null ? null : in.name();
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        if (name == null || name.isBlank()) {
            throw new BadRequestResponse("name is required");
        }
        if (!GradeController.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        String gradeFrom = in.gradeFrom() == null ? "" : in.gradeFrom().trim();
        if (!gradeFrom.isEmpty() && SheetController.parseDate(gradeFrom) == null) {
            throw new BadRequestResponse("the grade's from-date must be yyyy-mm-dd");
        }
        String termsFrom = in.termsFrom() == null ? "" : in.termsFrom().trim();
        if (!termsFrom.isEmpty() && SheetController.parseDate(termsFrom) == null) {
            throw new BadRequestResponse("the terms' from-date must be yyyy-mm-dd");
        }
        String terms = in.terms() == null ? "" : in.terms().trim();
        if (!terms.isEmpty() && !terms.matches("\\d{1,6}")) {
            throw new BadRequestResponse("terms must be a whole number of days, 0 or more, or blank for none");
        }
        String contact = in.contact() == null ? "" : in.contact().trim().toLowerCase(java.util.Locale.ROOT);
        List<String> tags = ClaimController.tagList(in.tags());
        for (String t : tags) {
            if (t.length() > 600) {
                throw new BadRequestResponse("a tag is at most 600 characters");
            }
        }
        String tagsText = ClaimController.tagsText(tags);
        if (tagsText != null && tagsText.length() > 2000) {
            throw new BadRequestResponse("the tags are at most 2000 characters together");
        }
        return new PersonInput(name.trim(), grade, gradeFrom.isEmpty() ? null : gradeFrom,
                terms.isEmpty() ? null : String.valueOf(Integer.parseInt(terms)), in.version(),
                contact.isEmpty() ? null : contact, tagsText, termsFrom.isEmpty() ? null : termsFrom);
    }

    private static Integer termsValue(PersonInput in) {
        return in.terms() == null ? null : Integer.valueOf(in.terms());
    }

    /** The person's own terms in force on a date; null for none (or no such person). */
    static Integer termsOn(Connection c, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person_terms WHERE person_id = ?"
                + " AND from_date <= ? ORDER BY from_date DESC LIMIT 1")) {
            ps.setLong(1, personId);
            ps.setDate(2, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getObject(1) == null ? null : rs.getInt(1);
                }
            }
        }
        return terms(c, personId);
    }

    /** The person's own terms from the beginning of time; null for none (or no such person). */
    static Integer terms(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getObject(1) != null ? rs.getInt(1) : null;
            }
        }
    }

    /** Runs an insert or update of a person, refusing (409) a name already in use on the sheet. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState()) && String.valueOf(e.getMessage()).toUpperCase().contains("PERSON_SHEET_CONTACT")) {
                throw new ConflictResponse("that contact is already in use on this sheet");
            }
            if ("23505".equals(e.getSQLState())) {
                throw new ConflictResponse("that name is already in use on this sheet");
            }
            throw e;
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
