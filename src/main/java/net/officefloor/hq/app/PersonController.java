package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The people on a sheet: adding one and editing one's name and grade. A grade is dated: each save
 * records a grade from a from-date, and the first grade a person was given applies from the
 * beginning of time. A claim uses the grade in force on its date; the list the one on the sheet's
 * today.
 */
public final class PersonController {

    private static final java.util.regex.Pattern TERMS = java.util.regex.Pattern.compile("\\d{1,4}");

    private PersonController() {
    }

    /**
     * POST /api/sheets/{id}/people with body {"name", "grade"}: adds a person, returns them. Their
     * first grade applies from the beginning of time, whatever from-date the form carries.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        PersonRequest req = valid(sheet, ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            requireNameFree(c, sheet, req.name(), null);
            requireTreeFree(c, sheet, req.name());
            String contact = contact(req);
            requireContactFree(c, sheet, contact, null);
            GradeController.requireNotRetired(c, sheet, req.grade());
            long id = insert(c, sheet, req.name(), req.grade());
            Integer terms = terms(req);
            LocalDate termsFrom = termsFrom(req);
            if (termsFrom != null) {
                recordDatedTerms(c, sheet, id, terms, termsFrom);
            } else if (terms != null) {
                setTerms(c, sheet, id, terms);
            }
            if (contact != null) {
                setContact(c, sheet, id, contact);
            }
            String tags = ClaimController.normalTags(req.tags());
            setTags(c, sheet, id, tags);
            Person person = find(c, sheet, id);
            String line = Audit.line("PERSON_ADDED", sheet, user, "name", req.name(), "grade", req.grade());
            if (terms != null) {
                line = line + " terms=" + (person.terms() == null ? "" : person.terms().toString());
            }
            if (contact != null) {
                line = line + " contact=" + contact;
            }
            Audit.commit(c, sheet, user, before, line);
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/import with body {"text"}: lines of name,grade,terms,contact (the
     * last two may be absent or blank). Every line is checked first with the person form's rules, a
     * name or contact repeated within the paste refused too; if any fails nothing is added and
     * nothing is written. Otherwise, in order, a line whose name matches a person on the sheet (by
     * name or alias, as names are compared) updates them as the form's edit would (PERSON_EDITED),
     * and any other line adds a person as the form adds them (PERSON_ADDED). Returns {added,
     * updated, people}, people being everyone on the sheet as stored.
     */
    public static void importPeople(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        ImportRequest body = ctx.bodyAsClass(ImportRequest.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<PersonRequest> lines = new ArrayList<>();
        // A line with a blank grade takes the sheet's default grade.
        String defaultGrade;
        try (Connection c = Database.dataSource().getConnection()) {
            defaultGrade = SettingsController.defaultGrade(c, sheet);
        }
        int n = 0;
        for (String raw : text.split("\\r?\\n")) {
            n++;
            if (raw.isBlank()) {
                continue;
            }
            String[] parts = raw.split(",", -1);
            if (parts.length < 2 || parts.length > 4) {
                throw new BadRequestResponse("line " + n + ": give name,grade,terms,contact");
            }
            try {
                lines.add(valid(sheet, new PersonRequest(parts[0], parts[1].isBlank() ? defaultGrade : parts[1].strip(), null, null,
                        parts.length > 2 ? parts[2] : null, null, parts.length > 3 ? parts[3] : null, null)));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("line " + n + ": " + e.getMessage());
            }
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            List<Rollup.Snapshot> before = new ArrayList<>();
            List<String> entries = new ArrayList<>();
            List<Long> ids = new ArrayList<>();
            Set<String> names = new java.util.HashSet<>();
            Set<String> contacts = new java.util.HashSet<>();
            Set<Long> touched = new java.util.HashSet<>();
            int added = 0;
            int updated = 0;
            Rollup.take(c, sheet); // 404 when the sheet was never loaded
            LocalDate today = SheetController.today(c, sheet);
            try {
                for (PersonRequest req : lines) {
                    String contact = contact(req);
                    if (!names.add(nameKey(req.name())) || (contact != null && !contacts.add(contact))) {
                        throw new ConflictResponse("a name or contact is repeated in the paste");
                    }
                    Long match = matching(c, sheet, req.name());
                    if (match != null && !touched.add(match)) {
                        throw new ConflictResponse("a person is named twice in the paste");
                    }
                    before.add(Rollup.take(c, sheet));
                    Integer terms = terms(req);
                    if (match != null) {
                        entries.add(importUpdate(c, sheet, user, match, req.grade(), terms, contact, today));
                        updated++;
                        continue;
                    }
                    requireNameFree(c, sheet, req.name(), null);
                    requireTreeFree(c, sheet, req.name());
                    requireContactFree(c, sheet, contact, null);
                    GradeController.requireNotRetired(c, sheet, req.grade());
                    long id = insert(c, sheet, req.name(), req.grade());
                    if (terms != null) {
                        setTerms(c, sheet, id, terms);
                    }
                    if (contact != null) {
                        setContact(c, sheet, id, contact);
                    }
                    String line = Audit.line("PERSON_ADDED", sheet, user, "name", req.name(), "grade", req.grade());
                    if (terms != null) {
                        line = line + " terms=" + terms;
                    }
                    if (contact != null) {
                        line = line + " contact=" + contact;
                    }
                    entries.add(line);
                    ids.add(id);
                    added++;
                }
            } catch (RuntimeException e) {
                c.rollback();
                throw e;
            }
            Audit.commitSteps(c, sheet, user, before, entries);
            ctx.json(Map.of("added", added, "updated", updated, "people", list(c, sheet)));
        }
    }

    /** The id of the person on the sheet whose name or alias equals {@code name} as names are compared, or null. */
    private static Long matching(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String key = nameKey(name);
                while (rs.next()) {
                    if (nameKey(rs.getString(2)).equals(key)) {
                        return rs.getLong(1);
                    }
                }
            }
        }
        return aliasOwner(c, sheet, name);
    }

    /**
     * An import line's update of a person, as the person form saves it with a blank from-date: the
     * grade recorded from the sheet's today (nothing when it is the one in force then), the terms and
     * contact set when the line gives them. Returns its PERSON_EDITED line.
     */
    private static String importUpdate(Connection c, String sheet, String user, long personId, String grade,
            Integer terms, String contact, LocalDate today) throws SQLException {
        Person current = find(c, sheet, personId);
        requireContactFree(c, sheet, contact, personId);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET version = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, current.version() + 1);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        if (!grade.equals(current.grade())) {
            GradeController.requireNotRetired(c, sheet, grade);
            recordGrade(c, sheet, personId, grade, today);
        }
        boolean termsChanged = terms != null && !terms.equals(current.baseTerms());
        if (termsChanged) {
            setTerms(c, sheet, personId, terms);
        }
        boolean contactChanged = contact != null && !contact.equals(current.contact());
        if (contactChanged) {
            setContact(c, sheet, personId, contact);
        }
        Person saved = find(c, sheet, personId);
        String line = Audit.line("PERSON_EDITED", sheet, user, "name", saved.name(), "grade", saved.grade());
        if (termsChanged) {
            line = line + " terms=" + (saved.terms() == null ? "" : saved.terms().toString());
        }
        if (contactChanged) {
            line = line + " contact=" + contact;
        }
        return line;
    }

    /** Body of an import: the pasted lines. */
    public record ImportRequest(String text) {
    }

    /**
     * Adds a person with their first grade, from the beginning of time; returns their id. A 409
     * when the name is taken.
     */
    static long insert(Connection c, String sheet, String name, String grade) throws SQLException {
        requireNotAlias(c, sheet, name);
        requireTreeFree(c, sheet, name);
        long id;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, position) VALUES (?, ?, "
                        + "(SELECT COALESCE(MAX(position), 0) + 1 FROM person WHERE sheet_id = ?))", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setString(3, sheet);
            executeUnique(ps);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
        }
        recordGrade(c, sheet, id, grade, null);
        return id;
    }

    /** The person's own terms the form gave: null when blank (none). */
    private static Integer terms(PersonRequest req) {
        return req.terms() == null || req.terms().isBlank() ? null : Integer.valueOf(req.terms().trim());
    }

    /** The contact the form gave, trimmed and lower-cased: null when blank (none). */
    private static String contact(PersonRequest req) {
        return req.contact() == null || req.contact().isBlank() ? null : req.contact().strip().toLowerCase(Locale.ROOT);
    }

    /** Sets (null: clears) a person's contact. */
    private static void setContact(Connection c, String sheet, long personId, String contact) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE person SET contact = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, contact);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
    }

    /** Sets (null: clears) a person's tags, recording each as used on the sheet. */
    private static void setTags(Connection c, String sheet, long personId, String tags) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE person SET tags = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, tags);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        ClaimController.recordTags(c, sheet, tags);
    }

    /** Refuses (409) a contact another person on the sheet already has; none (null) is always free. */
    static void requireContactFree(Connection c, String sheet, String contact, Long exceptId)
            throws SQLException {
        if (contact == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND contact = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (exceptId == null || rs.getLong(1) != exceptId) {
                        throw new ConflictResponse("that contact is already in use");
                    }
                }
            }
        }
    }

    /** Sets (null: clears) a person's own terms. */
    private static void setTerms(Connection c, String sheet, long personId, Integer terms) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE person SET terms = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setObject(1, terms, java.sql.Types.INTEGER);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
    }

    /**
     * A person's own terms in days in force on {@code date}: those with the latest from-date on or
     * before it, or else those from the beginning of time; null when they have none then.
     */
    static Integer ownTerms(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        Integer base;
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                base = rs.next() ? (Integer) rs.getObject(1) : null;
            }
        }
        return termsOn(base, datedTerms(c, sheet, personId), date);
    }

    /** The terms in force on {@code date}, of {@code base} from the beginning of time and the dated ones. */
    static Integer termsOn(Integer base, List<DatedTerms> dated, LocalDate date) {
        String day = date.toString();
        Integer best = base;
        for (DatedTerms t : dated) { // by from-date
            if (t.from().compareTo(day) <= 0) {
                best = t.terms();
            }
        }
        return best;
    }

    /** A person's dated terms, by from-date. */
    static List<DatedTerms> datedTerms(Connection c, String sheet, long personId) throws SQLException {
        List<DatedTerms> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms, from_date FROM person_terms WHERE sheet_id = ? AND person_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new DatedTerms((Integer) rs.getObject(1), date(rs.getDate(2))));
                }
            }
        }
        return out;
    }

    /** Each person's dated terms on the sheet, by person id, by from-date. */
    static Map<Long, List<DatedTerms>> datedTermsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<DatedTerms>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, terms, from_date FROM person_terms WHERE sheet_id = ? ORDER BY person_id, from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new DatedTerms((Integer) rs.getObject(2), date(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /** Records a person's terms (null: none) from a from-date, replacing those already recorded from it. */
    static void recordDatedTerms(Connection c, String sheet, long personId, Integer terms, LocalDate from)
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
            ps.setObject(4, terms, java.sql.Types.INTEGER);
            ps.executeUpdate();
        }
    }

    /** The from-date of the terms the form gave: null when blank (the beginning of time). */
    private static LocalDate termsFrom(PersonRequest req) {
        return req.termsFrom() == null || req.termsFrom().isBlank() ? null : SheetController.parseDate(req.termsFrom().trim());
    }

    /**
     * Records a person's grade from a from-date (null: the beginning of time), replacing the grade
     * they already have from that date.
     */
    static void recordGrade(Connection c, String sheet, long personId, String grade, LocalDate from)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_grade WHERE sheet_id = ? AND person_id = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, from == null ? null : java.sql.Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (sheet_id, person_id, grade, from_date) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, grade);
            ps.setDate(4, from == null ? null : java.sql.Date.valueOf(from));
            ps.executeUpdate();
        }
    }

    /** Each person's dated grades on the sheet, by person id, the beginning of time first. */
    static Map<Long, List<DatedGrade>> gradesBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<DatedGrade>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, grade, from_date FROM person_grade WHERE sheet_id = ? "
                        + "ORDER BY person_id, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new DatedGrade(rs.getString(2), date(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /**
     * The grade in force on {@code date}: the one whose from-date is the latest on or before it (one
     * with no from-date applies from the beginning of time); null when none does.
     */
    static String gradeOn(List<DatedGrade> grades, LocalDate date) {
        String day = date.toString();
        String best = null;
        for (DatedGrade g : grades) { // the beginning of time first, then by from-date
            if (g.from() == null || g.from().compareTo(day) <= 0) {
                best = g.grade();
            }
        }
        return best;
    }

    /**
     * POST /api/sheets/{id}/people/{personId} with body {"name", "grade", "gradeFrom", "version"}:
     * saves a person's edit, refused (409, with the stored person) when someone saved them since.
     * Records the grade from the from-date (blank: the sheet's today), except that a grade left as
     * the row showed it (the one in force on the sheet's today) with a blank from-date records
     * nothing.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest req = valid(sheet, ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Person current = find(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            if (req.version() == null || req.version() != current.version()) {
                // Someone else saved this person since the form loaded it: refuse, send what is stored.
                ctx.status(409).json(new EditConflict("version", current));
                return;
            }
            requireNameFree(c, sheet, req.name(), personId);
            requireNotAlias(c, sheet, req.name());
            // Across the sheet's tree: the new name, and the aliases the person keeps, must be free.
            requireTreeFree(c, sheet, req.name());
            for (String alias : current.aliases()) {
                requireTreeFree(c, sheet, alias);
            }
            String contact = contact(req);
            requireContactFree(c, sheet, contact, personId);
            LocalDate today = SheetController.today(c, sheet);
            boolean blankFrom = req.gradeFrom() == null || req.gradeFrom().isBlank();
            LocalDate from = blankFrom ? today : SheetController.parseDate(req.gradeFrom());
            Rollup.Snapshot before = Rollup.take(c, sheet);
            long version = current.version() + 1;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, version = ? "
                            + "WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, req.name());
                ps.setLong(2, version);
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.setLong(5, current.version());
                if (executeUnique(ps) == 0) {
                    c.rollback();
                    ctx.status(409).json(new EditConflict("version", find(c, sheet, personId)));
                    return;
                }
            }
            if (!(blankFrom && req.grade().equals(current.grade()))) {
                if (GradeController.isRetired(c, sheet, req.grade())) {
                    c.rollback();
                    throw new BadRequestResponse("grade " + req.grade() + " is retired");
                }
                recordGrade(c, sheet, personId, req.grade(), from);
            }
            Integer terms = terms(req);
            LocalDate termsFrom = termsFrom(req);
            boolean termsChanged;
            if (termsFrom == null) {
                // Changed when the terms from the beginning of time move, or differ from those in force.
                boolean baseChanged = !java.util.Objects.equals(terms, current.baseTerms());
                termsChanged = baseChanged || !java.util.Objects.equals(terms, current.terms());
                if (baseChanged) {
                    setTerms(c, sheet, personId, terms);
                }
            } else {
                DatedTerms recorded = null;
                for (DatedTerms t : datedTerms(c, sheet, personId)) {
                    if (t.from().equals(termsFrom.toString())) {
                        recorded = t;
                    }
                }
                termsChanged = recorded == null || !java.util.Objects.equals(terms, recorded.terms());
                if (termsChanged) {
                    recordDatedTerms(c, sheet, personId, terms, termsFrom);
                }
            }
            boolean contactChanged = !java.util.Objects.equals(contact, current.contact());
            if (contactChanged) {
                setContact(c, sheet, personId, contact);
            }
            if (req.tags() != null) {
                setTags(c, sheet, personId, ClaimController.normalTags(req.tags()));
            }
            Person saved = find(c, sheet, personId);
            String line = Audit.line("PERSON_EDITED", sheet, user, "name", req.name(), "grade", saved.grade());
            if (termsChanged) {
                line = line + " terms=" + (saved.terms() == null ? "" : saved.terms().toString());
            }
            if (contactChanged) {
                line = line + " contact=" + (contact == null ? "" : contact);
            }
            Audit.commit(c, sheet, user, before, line);
            ctx.json(saved);
        }
    }

    /**
     * POST /api/sheets/{id}/people/bulk-grade with body {"ids", "grade", "from"}: gives each
     * selected person, in list order (the order they were added), the grade from the from-date
     * (blank: the sheet's today) exactly as the person form would, keeping their name and terms.
     * All in one change, with each person's PERSON_EDITED line followed by the ROLLUP and TOTALS
     * lines for the figures their regrade moved. Refused (400) with nothing selected, a bad grade
     * or date; refused (404) when a selected person is not on the sheet. Returns how many were
     * changed and the people as stored.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        BulkGradeRequest req = ctx.bodyAsClass(BulkGradeRequest.class);
        if (req == null || req.ids() == null || req.ids().isEmpty()) {
            throw new BadRequestResponse("select at least one person");
        }
        if (!GradeController.isGrade(sheet, req.grade())) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        boolean blankFrom = req.from() == null || req.from().isBlank();
        LocalDate given = blankFrom ? null : SheetController.parseDate(req.from());
        Set<Long> ids = new java.util.HashSet<>(req.ids());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet);
            LocalDate from = blankFrom ? today : given;
            List<Person> selected = new ArrayList<>();
            for (Person p : list(c, sheet)) {
                if (ids.contains(p.id())) {
                    selected.add(p);
                }
            }
            if (selected.size() != ids.size()) {
                c.rollback();
                throw new NotFoundResponse("no such person");
            }
            List<Rollup.Snapshot> befores = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            List<Person> saved = new ArrayList<>();
            for (Person current : selected) {
                befores.add(Rollup.take(c, sheet));
                Person after = regrade(c, sheet, current, req.grade(), blankFrom, from);
                saved.add(after);
                lines.add(Audit.line("PERSON_EDITED", sheet, user, "name", after.name(), "grade", after.grade()));
            }
            Audit.commitSteps(c, sheet, user, befores, lines);
            ctx.json(new BulkGraded(saved.size(), saved));
        }
    }

    /**
     * Gives a person the grade from the from-date as the person form's save would: their version
     * moves on (an editor opened on them before is refused), and a grade left as it is in force
     * with a blank from-date records nothing. Returns the person as stored.
     */
    static Person regrade(Connection c, String sheet, Person current, String grade,
            boolean blankFrom, LocalDate from) throws SQLException {
        if (!(blankFrom && grade.equals(current.grade())) && GradeController.isRetired(c, sheet, grade)) {
            c.rollback();
            throw new BadRequestResponse("grade " + grade + " is retired");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET version = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, current.version() + 1);
            ps.setLong(2, current.id());
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        if (!(blankFrom && grade.equals(current.grade()))) {
            recordGrade(c, sheet, current.id(), grade, from);
        }
        return find(c, sheet, current.id());
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/grade with body {"grade"}: the row's inline grade.
     * Records the grade from the sheet's today exactly as the person form would, keeping the
     * person's name, terms and contact, with the PERSON_EDITED line followed by the ROLLUP and
     * TOTALS lines for the figures it moved. Refused (400) for a grade not of the sheet, (404)
     * when the person is not on the sheet. Returns the person as stored.
     */
    public static void inlineGrade(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        InlineGradeRequest req = ctx.bodyAsClass(InlineGradeRequest.class);
        if (req == null || !GradeController.isGrade(sheet, req.grade())) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Person current = find(c, sheet, personId);
            if (current == null) {
                c.rollback();
                throw new NotFoundResponse("no such person");
            }
            LocalDate today = SheetController.today(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            Person saved = regrade(c, sheet, current, req.grade(), true, today);
            String line = Audit.line("PERSON_EDITED", sheet, user, "name", saved.name(), "grade", saved.grade());
            Audit.commit(c, sheet, user, before, line);
            ctx.json(saved);
        }
    }

    /** Body of a row's inline grade: the grade chosen. */
    public record InlineGradeRequest(String grade) {
    }

    /**
     * POST /api/sheets/{id}/people/bulk-retire with body {"ids", "date"}: retires each selected
     * person, in list order, from the date (blank: the sheet's today) as the row's retire does, a
     * person retired already taking the new date. All in one change, with each person's
     * PERSON_RETIRED line followed by the ROLLUP and TOTALS lines for the figures their retirement
     * moved. Refused (400) with nothing selected or a bad date; a selected person no longer on the
     * sheet is skipped. Returns how many were retired and the people as stored.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        BulkRetireRequest req = ctx.bodyAsClass(BulkRetireRequest.class);
        if (req == null || req.ids() == null || req.ids().isEmpty()) {
            throw new BadRequestResponse("select at least one person");
        }
        boolean blank = req.date() == null || req.date().isBlank();
        LocalDate given = blank ? null : SheetController.parseDate(req.date());
        Set<Long> ids = new java.util.HashSet<>(req.ids());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate from = blank ? SheetController.today(c, sheet) : given;
            List<Rollup.Snapshot> befores = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            List<Person> saved = new ArrayList<>();
            for (Person current : list(c, sheet)) {
                if (!ids.contains(current.id())) {
                    continue;
                }
                befores.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setDate(1, java.sql.Date.valueOf(from));
                    ps.setLong(2, current.id());
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Person after = find(c, sheet, current.id());
                saved.add(after);
                lines.add(Audit.line("PERSON_RETIRED", sheet, user, "name", after.name(), "from", from.toString()));
            }
            Audit.commitSteps(c, sheet, user, befores, lines);
            ctx.json(new BulkRetired(saved.size(), saved));
        }
    }

    /** Body of a bulk retire: the selected people's ids and the date (blank: today). */
    public record BulkRetireRequest(List<Long> ids, String date) {
    }

    /** The result of a bulk retire: how many people were retired, and those people as stored. */
    public record BulkRetired(int retired, List<Person> people) {
    }

    /** Body of a bulk grade: the selected people's ids, the grade and its from-date (blank: today). */
    public record BulkGradeRequest(List<Long> ids, String grade, String from) {
    }

    /** The result of a bulk grade: how many people were changed, and those people as stored. */
    public record BulkGraded(int changed, List<Person> people) {
    }

    /** One person on a sheet as the store holds them now, or null. */
    static Person find(Connection c, String sheet, long personId) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, version, statement_count, stated_total, statement_date, retired_from, terms, contact, origin_sheet, tags, flag_reason, flag_until, approver FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                List<DatedGrade> grades = gradesBySheet(c, sheet).getOrDefault(personId, List.of());
                return new Person(personId, rs.getString(1), gradeOn(grades, today), grades, rs.getLong(2),
                        rs.getInt(3), rs.getString(4), date(rs.getDate(5)), date(rs.getDate(6)),
                        holdsBySheet(c, sheet).getOrDefault(personId, List.of()),
                        ClaimController.bySheet(c, sheet).getOrDefault(personId, List.of()),
                        patronsBySheet(c, sheet).getOrDefault(personId, List.of()),
                        termsOn((Integer) rs.getObject(7), datedTerms(c, sheet, personId), today),
                        rs.getString(8), aliasesBySheet(c, sheet).getOrDefault(personId, List.of()),
                        clashes(treeKeys(c, sheet), rs.getString(1), aliasesBySheet(c, sheet).getOrDefault(personId, List.of())),
                        rs.getString(9), retirementsBySheet(c, sheet).getOrDefault(personId, List.of()),
                        rs.getString(10), snapshotsBySheet(c, sheet).getOrDefault(personId, List.of()),
                        statementsBySheet(c, sheet).getOrDefault(personId, List.of()),
                        (Integer) rs.getObject(7), datedTerms(c, sheet, personId),
                        flagShown(rs.getString(11), rs.getDate(12), today), rs.getString(13));
            }
        }
    }

    /** Body of a move: "up" or "down". */
    public record MoveRequest(String direction) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/move with body {"direction": "up"|"down"}: swaps the
     * person with the one above or below them in the list; returns everyone in the new order.
     * Refused (409) for the top row moving up or the bottom row moving down.
     */
    public static void move(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        MoveRequest req = ctx.bodyAsClass(MoveRequest.class);
        String direction = req == null || req.direction() == null ? "" : req.direction().trim();
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("move up or down");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            List<long[]> order = new ArrayList<>(); // id, position
            String name = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, position, name FROM person WHERE sheet_id = ? ORDER BY position, id FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        order.add(new long[] { rs.getLong(1), rs.getLong(2) });
                        if (rs.getLong(1) == personId) {
                            name = rs.getString(3);
                        }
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
                c.rollback();
                throw new NotFoundResponse("no such person");
            }
            int other = direction.equals("up") ? at - 1 : at + 1;
            if (other < 0 || other >= order.size()) {
                c.rollback();
                throw new ConflictResponse(direction.equals("up")
                        ? "the top person cannot move up" : "the bottom person cannot move down");
            }
            // Renumber everyone 1..n in the new order, so ties never leave the order to chance.
            java.util.Collections.swap(order, at, other);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET position = ? WHERE id = ? AND sheet_id = ?")) {
                for (int i = 0; i < order.size(); i++) {
                    ps.setLong(1, i + 1);
                    ps.setLong(2, order.get(i)[0]);
                    ps.setString(3, sheet);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            Audit.commit(c, sheet, user, before, Audit.line("PERSON_MOVED", sheet, user,
                    "name", name, "position", String.valueOf(other + 1)));
            ctx.json(list(c, sheet));
        }
    }

    /** Everyone on a sheet, in list order (their positions; new people go to the end). */
    public static List<Person> list(Connection c, String sheet) throws SQLException {
        List<Person> people = new ArrayList<>();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        Map<Long, List<Long>> patrons = patronsBySheet(c, sheet);
        Map<Long, List<DatedGrade>> gradesOf = gradesBySheet(c, sheet);
        Map<Long, List<Hold>> holds = holdsBySheet(c, sheet);
        Map<Long, List<Retirement>> retirements = retirementsBySheet(c, sheet);
        Map<Long, List<String>> snapshots = snapshotsBySheet(c, sheet);
        Map<Long, List<String>> statements = statementsBySheet(c, sheet);
        Map<Long, List<String>> aliases = aliasesBySheet(c, sheet);
        Map<Long, List<DatedTerms>> dated = datedTermsBySheet(c, sheet);
        Set<String> tree = treeKeys(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, version, statement_count, stated_total, statement_date, retired_from, terms, contact, origin_sheet, tags, flag_reason, flag_until, approver FROM person WHERE sheet_id = ? ORDER BY position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    List<DatedGrade> grades = gradesOf.getOrDefault(id, List.of());
                    people.add(new Person(id, rs.getString(2), gradeOn(grades, today), grades, rs.getLong(3),
                            rs.getInt(4), rs.getString(5), date(rs.getDate(6)), date(rs.getDate(7)),
                            holds.getOrDefault(id, List.of()), claims.getOrDefault(id, List.of()),
                            patrons.getOrDefault(id, List.of()),
                            termsOn((Integer) rs.getObject(8), dated.getOrDefault(id, List.of()), today),
                            rs.getString(9), aliases.getOrDefault(id, List.of()),
                            clashes(tree, rs.getString(2), aliases.getOrDefault(id, List.of())),
                            rs.getString(10), retirements.getOrDefault(id, List.of()), rs.getString(11),
                            snapshots.getOrDefault(id, List.of()), statements.getOrDefault(id, List.of()),
                            (Integer) rs.getObject(8), dated.getOrDefault(id, List.of()),
                            flagShown(rs.getString(12), rs.getDate(13), today), rs.getString(14)));
                }
            }
        }
        return people;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement with body {"asOf"} (blank: now): takes the
     * person's statement. Records their due-total, binds every claim of theirs that counts (OPEN or
     * SETTLED) to the due it shows and unbinds the rest. Taken as of a date on or before the sheet's
     * today, it binds the claims that counted at the end of that date to their figures as they stood
     * then (read from the sheet as it stood at the end of that date, see {@link AsOf}), records that
     * day's due-total and that date as the statement date, and writes asof=&lt;date&gt; at the end
     * of STATEMENT. Refused (409) for a date after the sheet's today, or one when the person was not
     * yet on the sheet. Returns the person as stored.
     */
    public static void statement(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        StatementRequest req = ctx.body().isBlank() ? null : ctx.bodyAsClass(StatementRequest.class);
        LocalDate asOf = req == null || req.asOf() == null || req.asOf().isBlank()
                ? null : SheetController.parseDate(req.asOf());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet);
            String name;
            // Lock the person's row so two statements of the same person run one after the other.
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such person");
                    }
                    name = rs.getString(1);
                }
            }
            if (asOf != null && asOf.isAfter(today)) {
                c.rollback();
                throw new ConflictResponse("a statement cannot be taken as of a date after the sheet's today");
            }
            Stating stating;
            if (asOf == null) {
                stating = stating(c, sheet, personId, false);
            } else if (asOf.equals(today)) {
                stating = stating(c, sheet, personId, true);
            } else {
                stating = AsOf.read(sheet, asOf, s -> stating(s, sheet, personId, true));
            }
            if (stating == null) {
                c.rollback();
                throw new ConflictResponse("the person was not on the sheet at the end of that date");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE person_id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = TRUE, stated_due = ? WHERE id = ? AND person_id = ? AND sheet_id = ?")) {
                for (Bound bound : stating.bound()) {
                    ps.setBigDecimal(1, bound.figure());
                    ps.setLong(2, bound.claimId());
                    ps.setLong(3, personId);
                    ps.setString(4, sheet);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count + 1, stated_total = ?, statement_date = ? "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, stating.dueTotal());
                ps.setDate(2, java.sql.Date.valueOf(asOf == null ? today : asOf));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO statement (sheet_id, person_id, seq, stated_total, statement_date) "
                            + "SELECT sheet_id, id, statement_count, stated_total, statement_date FROM person "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            List<String> fields = new ArrayList<>(List.of(
                    "name", name, "due-total", stating.dueTotal(), "claims", Integer.toString(stating.bound().size())));
            if (asOf != null) {
                fields.add("asof");
                fields.add(asOf.toString());
            }
            Audit.commit(c, sheet, user, before, Audit.line("STATEMENT", sheet, user, fields.toArray(String[]::new)));
            ctx.json(person);
        }
    }

    /**
     * What a statement of the person records, from the sheet {@code c} reads with its today: the
     * claims it binds with their figures, and its due-total. A statement now counts every SETTLED
     * claim and every OPEN or PENDING one neither deferred nor dated within a hold (a reached
     * retirement holding no claim a statement bound); one as of a date
     * counts the claims that counted in the totals then ({@link #countsLive}). Null when the
     * person is not on the sheet.
     */
    private static Stating stating(Connection c, String sheet, long personId, boolean asOf) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
            }
        }
        LocalDate today = SheetController.today(c, sheet);
        // A held person's (or held) claims count as any other; only a reached retirement leaves an
        // OPEN claim out of the live totals, so a statement neither counts nor binds it then.
        List<Hold> holds = countingHoldsBySheet(c, sheet).getOrDefault(personId, List.of());
        // A reached retirement leaves out no claim a statement bound (as in the live totals): a
        // stated claim is left out only by one of the person's own holds.
        List<Hold> ownHolds = holds.stream().filter(h -> h != RETIRED).toList();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        List<ClaimController.Claim> counted = claims
                .getOrDefault(personId, List.of()).stream()
                .filter(x -> asOf ? countsLive(x, holds) : (x.status().equals("SETTLED") && !x.deferred())
                        || (ClaimController.isOpen(x) && !x.deferred() && !withinHold(x, x.stated() ? ownHolds : holds))).toList();
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        boolean figured = false;
        // Shared claims count as in the live totals: the parts the person holds of others' claims
        // are added in, and the parts others hold of the person's own claims are left out.
        Rollup.Shared shared = Rollup.shared(c, sheet, claims, countingHoldsBySheet(c, sheet));
        BigDecimal parts = shared.held().get(personId);
        if (parts != null) {
            total = total.add(parts);
            figured = true;
        }
        List<Bound> bound = new ArrayList<>();
        for (ClaimController.Claim claim : counted) {
            // The total includes any late charge; the claim is bound to its due as shown, late
            // charge included (a bound claim's figure stays as it is while bound).
            BigDecimal due = ClaimController.dueNow(c, sheet, claim);
            if (due != null) {
                total = total.add(due.subtract(shared.given().getOrDefault(claim.id(), BigDecimal.ZERO)));
                figured = true;
            }
            bound.add(new Bound(claim.id(), due));
        }
        // n/a when the grade in force today has no rate today, unless a counted claim has a figure.
        String dueTotal = RateController.inForce(c, sheet, personId, today) == null && !figured
                ? "n/a" : SettingsController.capped(total, SettingsController.capFor(c, sheet, counted),
                        PoolController.personCutsNow(c, sheet).get(personId)).toPlainString();
        return new Stating(bound, dueTotal);
    }

    /** What a statement records: the claims it binds, each with its figure, and its due-total. */
    private record Stating(List<Bound> bound, String dueTotal) {
    }

    /** A claim a statement binds and the figure it binds it to (null: n/a). */
    private record Bound(long claimId, BigDecimal figure) {
    }

    /** Body of a statement: the date it is taken as of (blank: now). */
    public record StatementRequest(String asOf) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unstate: a steward cancels the person's last
     * statement. The claims it bound are live again (a figure an earlier statement bound is not
     * restored), the statement count goes down by one and the person shows the statement before it
     * (or none). Refused (403) for anyone but a steward, (409) when the person has no statement.
     * Writes STATEMENT_CANCELLED with the cancelled statement's due-total.
     */
    public static void unstate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            String name;
            int count;
            String cancelledTotal;
            // Lock the person's row so a cancel and a statement of the same person run one after the other.
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, statement_count, stated_total FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such person");
                    }
                    name = rs.getString(1);
                    count = rs.getInt(2);
                    cancelledTotal = rs.getString(3);
                }
            }
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new io.javalin.http.ForbiddenResponse("only a steward can cancel a statement");
            }
            if (count == 0) {
                c.rollback();
                throw new ConflictResponse("the person has no statement");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM statement WHERE person_id = ? AND sheet_id = ? AND seq = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.setInt(3, count);
                ps.executeUpdate();
            }
            String priorTotal = null;
            java.sql.Date priorDate = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT stated_total, statement_date FROM statement WHERE person_id = ? AND sheet_id = ? AND seq = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.setInt(3, count - 1);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        priorTotal = rs.getString(1);
                        priorDate = rs.getDate(2);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE person_id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = ?, stated_total = ?, statement_date = ? "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setInt(1, count - 1);
                ps.setString(2, priorTotal);
                ps.setDate(3, priorDate);
                ps.setLong(4, personId);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("STATEMENT_CANCELLED", sheet, user,
                    "name", name, "due-total", cancelledTotal));
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire with body {"date"}: retires the person from the
     * date (the sheet's today when blank). They count as retired at once, whatever the date; no
     * claim dated after it can be added. Refused (409) when they are retired already.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        RetireRequest req = ctx.bodyAsClass(RetireRequest.class);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            LocalDate from = req == null || req.date() == null || req.date().isBlank()
                    ? today : SheetController.parseDate(req.date());
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such person");
                    }
                    if (rs.getDate(2) != null) {
                        c.rollback();
                        throw new ConflictResponse("the person is retired already");
                    }
                    name = rs.getString(1);
                }
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("PERSON_RETIRED", sheet, user,
                    "name", name, "from", from.toString()));
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold with body {"from", "to"}: adds a hold to the
     * person from the from-date (blank: the sheet's today) to the optional to-date (blank: no end),
     * both inclusive. A person may have several holds over time; a hold ends on its to-date. Their
     * OPEN claims dated within a hold, and not bound by a statement, count in no live total.
     * Refused (400) for a to-date before the from-date.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        HoldRequest req = ctx.bodyAsClass(HoldRequest.class);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            LocalDate from = req == null || req.from() == null || req.from().isBlank()
                    ? today : SheetController.parseDate(req.from());
            LocalDate to = req == null || req.to() == null || req.to().isBlank()
                    ? null : SheetController.parseDate(req.to());
            if (to != null && to.isBefore(from)) {
                throw new BadRequestResponse("the to-date is before the from-date");
            }
            String name = lockName(c, sheet, personId);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setDate(3, java.sql.Date.valueOf(from));
                ps.setDate(4, to == null ? null : java.sql.Date.valueOf(to));
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("PERSON_HELD", sheet, user,
                    "name", name, "from", from.toString()));
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/bulk-hold with body {"ids", "from", "to"}: adds the hold from the
     * from-date (blank: the sheet's today) to the optional to-date (blank: no end) to each selected
     * person, in list order, exactly as the row's hold does. All in one change, with each person's
     * PERSON_HELD line followed by the ROLLUP and TOTALS lines for the figures their hold moved.
     * Refused (400) with nothing selected, a bad date or a to-date before the from-date; a selected
     * person no longer on the sheet is skipped. Returns how many were held and the people as stored.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        BulkHoldRequest req = ctx.bodyAsClass(BulkHoldRequest.class);
        if (req == null || req.ids() == null || req.ids().isEmpty()) {
            throw new BadRequestResponse("select at least one person");
        }
        boolean blankFrom = req.from() == null || req.from().isBlank();
        LocalDate given = blankFrom ? null : SheetController.parseDate(req.from());
        LocalDate to = req.to() == null || req.to().isBlank() ? null : SheetController.parseDate(req.to());
        Set<Long> ids = new java.util.HashSet<>(req.ids());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate from = blankFrom ? SheetController.today(c, sheet) : given;
            if (to != null && to.isBefore(from)) {
                throw new BadRequestResponse("the to-date is before the from-date");
            }
            List<Rollup.Snapshot> befores = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            List<Person> saved = new ArrayList<>();
            for (Person current : list(c, sheet)) {
                if (!ids.contains(current.id())) {
                    continue;
                }
                String name = lockName(c, sheet, current.id());
                befores.add(Rollup.take(c, sheet));
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, current.id());
                    ps.setDate(3, java.sql.Date.valueOf(from));
                    ps.setDate(4, to == null ? null : java.sql.Date.valueOf(to));
                    ps.executeUpdate();
                }
                saved.add(find(c, sheet, current.id()));
                lines.add(Audit.line("PERSON_HELD", sheet, user, "name", name, "from", from.toString()));
            }
            Audit.commitSteps(c, sheet, user, befores, lines);
            ctx.json(new BulkHeld(saved.size(), saved));
        }
    }

    /** Body of a bulk hold: the selected people's ids, the from-date (blank: today) and to-date (blank: no end). */
    public record BulkHoldRequest(List<Long> ids, String from, String to) {
    }

    /** The result of a bulk hold: how many people were held, and those people as stored. */
    public record BulkHeld(int held, List<Person> people) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons with body {"patronId"}: names another person
     * on the sheet as the person's patron. Refused (409) for the person themselves or a patron they
     * have already; 404 when either is not on the sheet. Returns the person as stored.
     */
    public static void addPatron(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PatronRequest req = ctx.bodyAsClass(PatronRequest.class);
        if (req == null || req.patronId() == null) {
            throw new BadRequestResponse("patronId is required");
        }
        long patronId = req.patronId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            String name = lockName(c, sheet, personId);
            String patron = lockName(c, sheet, patronId);
            if (personId == patronId) {
                c.rollback();
                throw new ConflictResponse("a person cannot be their own patron");
            }
            if (patronsBySheet(c, sheet).getOrDefault(personId, List.of()).contains(patronId)) {
                c.rollback();
                throw new ConflictResponse("that person is a patron already");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, patronId);
                try {
                    ps.executeUpdate();
                } catch (SQLIntegrityConstraintViolationException e) {
                    c.rollback();
                    throw new ConflictResponse("that person is a patron already");
                }
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("PATRON_ADDED", sheet, user,
                    "name", name, "patron", patron));
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/aliases with body {"alias"}: gives the person an alias
     * (stored with surrounding spaces removed). Refused (400) when blank, (409) when it equals, as
     * names are compared, any name or alias on the sheet; 404 when the person is not on the sheet.
     * Returns the person as stored.
     */
    public static void addAlias(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        AliasRequest req = ctx.bodyAsClass(AliasRequest.class);
        if (req == null || req.alias() == null || req.alias().isBlank()) {
            throw new BadRequestResponse("an alias is required");
        }
        String alias = req.alias().strip();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            String name = lockName(c, sheet, personId);
            try {
                requireNameFree(c, sheet, alias, null);
                requireNotAlias(c, sheet, alias);
                requireTreeFree(c, sheet, alias);
            } catch (ConflictResponse e) {
                c.rollback();
                throw e;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setString(3, alias);
                try {
                    ps.executeUpdate();
                } catch (SQLIntegrityConstraintViolationException e) {
                    c.rollback();
                    throw new ConflictResponse("that name is already in use");
                }
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("PERSON_ALIAS_ADDED", sheet, user,
                    "name", name, "alias", alias));
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge with body {"intoId"}: a steward merges the
     * person into another. The merged person's claims move to the other (numbers and dates kept,
     * listed after the other's claims in the order they were added, each keeping any figure a
     * statement bound); the other's statement count becomes their own plus the merged person's, their
     * last statement stays theirs (or, having none, becomes the merged person's), and the merged
     * person's statements go before theirs in the other's history; their name and aliases become aliases of the other; their patrons are
     * added to the other's (not the other themselves, no repeats); anyone naming them as patron
     * names the other instead (no repeats); their pool memberships move to the other (shares added
     * when the other is a member already). Their statements, holds, watchers, contact and grades
     * are dropped, and they leave the sheet. Refused (403) for anyone but a steward, (409) for the
     * same person, either of them retired, or pooled shares that would pass 100.00; 404 when
     * either is not on the sheet. Returns the sheet's people and pools as stored.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        MergeRequest req = ctx.bodyAsClass(MergeRequest.class);
        if (req == null || req.intoId() == null) {
            throw new BadRequestResponse("choose the person to merge into");
        }
        long intoId = req.intoId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new io.javalin.http.ForbiddenResponse("only a steward can merge people");
            }
            if (personId == intoId) {
                c.rollback();
                throw new ConflictResponse("a person cannot be merged into themselves");
            }
            String from = lockName(c, sheet, personId);
            String into = lockName(c, sheet, intoId);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM person WHERE sheet_id = ? AND id IN (?, ?) AND retired_from IS NOT NULL")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, intoId);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) > 0) {
                        c.rollback();
                        throw new ConflictResponse("a retired person cannot be merged");
                    }
                }
            }

            // Kept so the steward can undo the merge on the same sheet's today.
            long mergeId = keepMerge(c, sheet, user, personId, from, intoId);

            // Claims: moved in the order they were added, after the other's, keeping any figure a statement bound.
            List<Long> claimIds = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM claim WHERE sheet_id = ? AND person_id = ? ORDER BY listed, id")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        claimIds.add(rs.getLong(1));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET person_id = ?, listed = NEXT VALUE FOR claim_listed_seq "
                            + "WHERE id = ? AND sheet_id = ?")) {
                for (long id : claimIds) {
                    keepMergeClaim(c, mergeId, id);
                    ps.setLong(1, intoId);
                    ps.setLong(2, id);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }

            // Name and aliases: aliases of the other.
            List<String> aliases = new ArrayList<>();
            aliases.add(from);
            aliases.addAll(aliasesBySheet(c, sheet).getOrDefault(personId, List.of()));
            keepMergeAliases(c, mergeId, aliases);
            execute(c, "DELETE FROM person_alias WHERE sheet_id = ? AND person_id = ?", sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                for (String alias : aliases) {
                    ps.setString(1, sheet);
                    ps.setLong(2, intoId);
                    ps.setString(3, alias);
                    ps.executeUpdate();
                }
            }

            // Patrons: the merged person's added to the other's; those naming the merged person name the other.
            Map<Long, List<Long>> patrons = patronsBySheet(c, sheet);
            List<Long> intoPatrons = new ArrayList<>(patrons.getOrDefault(intoId, List.of()));
            execute(c, "DELETE FROM person_patron WHERE sheet_id = ? AND (person_id = ? OR patron_id = ?)",
                    sheet, personId, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                for (long patron : patrons.getOrDefault(personId, List.of())) {
                    if (patron != intoId && !intoPatrons.contains(patron)) {
                        intoPatrons.add(patron);
                        ps.setString(1, sheet);
                        ps.setLong(2, intoId);
                        ps.setLong(3, patron);
                        ps.executeUpdate();
                    }
                }
                for (Map.Entry<Long, List<Long>> e : patrons.entrySet()) {
                    long who = e.getKey();
                    if (who == personId || who == intoId || !e.getValue().contains(personId)
                            || e.getValue().contains(intoId)) {
                        continue;
                    }
                    ps.setString(1, sheet);
                    ps.setLong(2, who);
                    ps.setLong(3, intoId);
                    ps.executeUpdate();
                }
            }

            // Pool memberships: moved, shares added when the other is a member already.
            List<long[]> memberships = new ArrayList<>();
            List<BigDecimal> shares = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, pool_id, share FROM pool_member WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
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
                BigDecimal intoShare = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT share FROM pool_member WHERE pool_id = ? AND person_id = ?")) {
                    ps.setLong(1, poolId);
                    ps.setLong(2, intoId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            intoShare = rs.getBigDecimal(1);
                        }
                    }
                }
                if (intoShare == null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE pool_member SET person_id = ? WHERE id = ?")) {
                        ps.setLong(1, intoId);
                        ps.setLong(2, memberId);
                        ps.executeUpdate();
                    }
                    continue;
                }
                BigDecimal sum = intoShare.add(shares.get(i));
                if (sum.compareTo(new BigDecimal("100.00")) > 0) {
                    c.rollback();
                    throw new ConflictResponse("the pooled shares would pass 100.00");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE pool_member SET share = ? WHERE pool_id = ? AND person_id = ?")) {
                    ps.setBigDecimal(1, sum);
                    ps.setLong(2, poolId);
                    ps.setLong(3, intoId);
                    ps.executeUpdate();
                }
                execute(c, "DELETE FROM pool_member WHERE sheet_id = ? AND id = ?", sheet, memberId);
            }

            // Crews: led by the other in the merged person's place; memberships moved to the other.
            CrewController.merge(c, sheet, personId, intoId);

            // A closed period's recorded totals: the merged person's go to the other.
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO period_person_total t USING (SELECT period_id, total, carried FROM period_person_total WHERE person_id = ?) m "
                            + "ON t.period_id = m.period_id AND t.person_id = ? "
                            + "WHEN MATCHED THEN UPDATE SET t.total = t.total + m.total, t.carried = t.carried + m.carried "
                            + "WHEN NOT MATCHED THEN INSERT (period_id, person_id, total, carried) VALUES (m.period_id, ?, m.total, m.carried)")) {
                ps.setLong(1, personId);
                ps.setLong(2, intoId);
                ps.setLong(3, intoId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE person_id = ?")) {
                ps.setLong(1, personId);
                ps.executeUpdate();
            }

            // Opening balances: the merged person's go to the other.
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person_opening SET person_id = ? WHERE sheet_id = ? AND person_id = ?")) {
                ps.setLong(1, intoId);
                ps.setString(2, sheet);
                ps.setLong(3, personId);
                ps.executeUpdate();
            }

            // Plans: those of the other go on, as the merged person's.
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim_plan SET person_id = ? WHERE sheet_id = ? AND person_id = ?")) {
                ps.setLong(1, intoId);
                ps.setString(2, sheet);
                ps.setLong(3, personId);
                ps.executeUpdate();
            }

            // Statements: counted and kept by the other.
            takeStatements(c, sheet, personId, sheet, intoId);

            // Kept for an undo: the person and their own records, as they stand before they are dropped.
            keepMergeRows(c, mergeId, "person", "sheet_id = ? AND id = ?", sheet, personId);
            for (String table : MERGE_KEPT) {
                keepMergeRows(c, mergeId, table, "sheet_id = ? AND person_id = ?", sheet, personId);
            }

            // Dropped: holds, watchers, grades, contact; then the person.
            execute(c, "DELETE FROM statement WHERE sheet_id = ? AND person_id = ?", sheet, personId);
            execute(c, "DELETE FROM person_hold WHERE sheet_id = ? AND person_id = ?", sheet, personId);
            execute(c, "DELETE FROM person_retirement WHERE sheet_id = ? AND person_id = ?", sheet, personId);
            execute(c, "DELETE FROM person_snapshot WHERE sheet_id = ? AND person_id = ?", sheet, personId);
            execute(c, "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ?", sheet, personId);
            execute(c, "DELETE FROM person_grade WHERE sheet_id = ? AND person_id = ?", sheet, personId);
            execute(c, "DELETE FROM person_terms WHERE sheet_id = ? AND person_id = ?", sheet, personId);
            execute(c, "DELETE FROM person WHERE sheet_id = ? AND id = ?", sheet, personId);

            Audit.commit(c, sheet, user, before, Audit.line("PERSON_MERGED", sheet, user,
                    "from", from, "into", into));
            ctx.json(new Merged(list(c, sheet), PoolController.bySheet(c, sheet), CrewController.bySheet(c, sheet)));
        }
    }

    /**
     * The person {@code intoId} on {@code toSheet} takes in the statements of {@code fromId} on
     * {@code fromSheet}: their statement count becomes their own plus the other's, their last statement
     * stays theirs (or, having none, becomes the other's), and the other's statement history goes
     * before theirs (their own statements renumbered after it). The other's rows are left in place.
     */
    static void takeStatements(Connection c, String fromSheet, long fromId, String toSheet, long intoId)
            throws SQLException {
        int count;
        String total;
        java.sql.Date date;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT statement_count, stated_total, statement_date FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, fromId);
            ps.setString(2, fromSheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                count = rs.getInt(1);
                total = rs.getString(2);
                date = rs.getDate(3);
            }
        }
        if (count == 0) {
            return;
        }
        // The receiver's own history moves after the other's (in two steps, so no seq collides).
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE statement SET seq = -(seq + ?) WHERE person_id = ? AND sheet_id = ?")) {
            ps.setInt(1, count);
            ps.setLong(2, intoId);
            ps.setString(3, toSheet);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE statement SET seq = -seq WHERE person_id = ? AND sheet_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, toSheet);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO statement (sheet_id, person_id, seq, stated_total, statement_date) "
                        + "SELECT ?, ?, seq, stated_total, statement_date FROM statement "
                        + "WHERE person_id = ? AND sheet_id = ? ORDER BY seq")) {
            ps.setString(1, toSheet);
            ps.setLong(2, intoId);
            ps.setLong(3, fromId);
            ps.setString(4, fromSheet);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET "
                        + "stated_total = CASE WHEN statement_count = 0 THEN ? ELSE stated_total END, "
                        + "statement_date = CASE WHEN statement_count = 0 THEN ? ELSE statement_date END, "
                        + "statement_count = statement_count + ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, total);
            ps.setDate(2, date);
            ps.setInt(3, count);
            ps.setLong(4, intoId);
            ps.setString(5, toSheet);
            ps.executeUpdate();
        }
    }

    private static void execute(Connection c, String sql, String sheet, long... ids) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            for (int i = 0; i < ids.length; i++) {
                ps.setLong(i + 2, ids[i]);
            }
            ps.executeUpdate();
        }
    }

    /** The person's own records a merge drops and an undo puts back (besides the person row). */
    private static final List<String> MERGE_KEPT = List.of("person_grade", "person_terms", "statement",
            "person_hold", "person_retirement", "person_snapshot", "person_watch");

    /** Records a merge about to be made, for an undo: returns its id. */
    private static long keepMerge(Connection c, String sheet, String user, long fromId, String fromName, long intoId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge (sheet_id, from_id, from_name, into_id, by_user, made_on) VALUES (?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            ps.setString(3, fromName);
            ps.setLong(4, intoId);
            ps.setString(5, user);
            ps.setDate(6, java.sql.Date.valueOf(SheetController.today(c, sheet)));
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static void keepMergeClaim(Connection c, long mergeId, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge_claim (merge_id, claim_id) VALUES (?, ?)")) {
            ps.setLong(1, mergeId);
            ps.setLong(2, claimId);
            ps.executeUpdate();
        }
    }

    /** The merged person's name (first) and own aliases, as they become the other's aliases. */
    private static void keepMergeAliases(Connection c, long mergeId, List<String> aliases) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge_alias (merge_id, seq, alias, own) VALUES (?, ?, ?, ?)")) {
            for (int i = 0; i < aliases.size(); i++) {
                ps.setLong(1, mergeId);
                ps.setInt(2, i);
                ps.setString(3, aliases.get(i));
                ps.setBoolean(4, i > 0);
                ps.executeUpdate();
            }
        }
    }

    /** The stored (not generated) columns of a table, upper-cased. */
    private static Set<String> storedColumns(Connection c, String table) throws SQLException {
        Set<String> out = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = SCHEMA() "
                        + "AND TABLE_NAME = ? AND IS_GENERATED = 'NEVER'")) {
            ps.setString(1, table.toUpperCase(Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1).toUpperCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    /** Keeps, column by column, the rows of a table matching {@code where} (sheet, id). */
    private static void keepMergeRows(Connection c, long mergeId, String table, String where, String sheet, long id)
            throws SQLException {
        Set<String> stored = storedColumns(c, table);
        try (PreparedStatement sel = c.prepareStatement("SELECT * FROM " + table + " WHERE " + where + " ORDER BY id");
                PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO person_merge_value (merge_id, tbl, row_no, col, val) VALUES (?, ?, ?, ?, ?)")) {
            sel.setString(1, sheet);
            sel.setLong(2, id);
            try (ResultSet rs = sel.executeQuery()) {
                java.sql.ResultSetMetaData md = rs.getMetaData();
                int row = 0;
                while (rs.next()) {
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        String col = md.getColumnLabel(i).toUpperCase(Locale.ROOT);
                        if (!stored.contains(col)) {
                            continue;
                        }
                        ins.setLong(1, mergeId);
                        ins.setString(2, table);
                        ins.setInt(3, row);
                        ins.setString(4, col);
                        ins.setString(5, rs.getString(i));
                        ins.executeUpdate();
                    }
                    row++;
                }
            }
        }
    }

    /**
     * Puts back the kept rows of a table: the person row with its id (at {@code position}), the
     * others with new ids.
     */
    private static void restoreMergeRows(Connection c, long mergeId, String table, Long position) throws SQLException {
        Map<Integer, Map<String, String>> rows = new java.util.TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT row_no, col, val FROM person_merge_value WHERE merge_id = ? AND tbl = ? ORDER BY row_no")) {
            ps.setLong(1, mergeId);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.computeIfAbsent(rs.getInt(1), k -> new java.util.LinkedHashMap<>())
                            .put(rs.getString(2), rs.getString(3));
                }
            }
        }
        for (Map<String, String> row : rows.values()) {
            if (position == null) {
                row.remove("ID");
            } else {
                row.put("POSITION", String.valueOf(position));
            }
            List<String> cols = new ArrayList<>(row.keySet());
            String sql = "INSERT INTO " + table + " (" + String.join(", ", cols) + ") VALUES ("
                    + String.join(", ", java.util.Collections.nCopies(cols.size(), "?")) + ")";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < cols.size(); i++) {
                    ps.setString(i + 1, row.get(cols.get(i)));
                }
                ps.executeUpdate();
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge-undo: the steward who made the last merge into the
     * person undoes it on the same sheet's today. The merged person is back (with their id) at the end
     * of the list with the claims that came from them (as they are now), their own records and their
     * own aliases, which leave the other's along with their name; patron, pool and crew changes stay.
     * Refused (403) for anyone but a steward or another than the one who merged, (409) on a later day,
     * with no merge to undo, or when a name it gives back is in use; 404 when the person is not on the
     * sheet. Returns the sheet's people, pools and crews as stored.
     */
    public static void mergeUndo(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long intoId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can undo a merge");
            }
            String into = lockName(c, sheet, intoId);
            long mergeId;
            long fromId;
            String fromName;
            String by;
            LocalDate madeOn;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, from_id, from_name, by_user, made_on FROM person_merge "
                            + "WHERE sheet_id = ? AND into_id = ? ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setLong(2, intoId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("there is no merge to undo");
                    }
                    mergeId = rs.getLong(1);
                    fromId = rs.getLong(2);
                    fromName = rs.getString(3);
                    by = rs.getString(4);
                    madeOn = rs.getDate(5).toLocalDate();
                }
            }
            if (!by.equals(user)) {
                c.rollback();
                throw new ForbiddenResponse("only the steward who merged can undo the merge");
            }
            if (!madeOn.equals(SheetController.today(c, sheet))) {
                c.rollback();
                throw new ConflictResponse("a merge can be undone only on the day it was made");
            }

            // The names the merge gave the other leave their aliases.
            List<String> own = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT alias, own FROM person_merge_alias WHERE merge_id = ? ORDER BY seq");
                    PreparedStatement del = c.prepareStatement(
                            "DELETE FROM person_alias WHERE sheet_id = ? AND person_id = ? AND alias_key = LOWER(?)")) {
                ps.setLong(1, mergeId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getBoolean(2)) {
                            own.add(rs.getString(1));
                        }
                        del.setString(1, sheet);
                        del.setLong(2, intoId);
                        del.setString(3, rs.getString(1));
                        del.executeUpdate();
                    }
                }
            }

            // The person, at the end of the list, with their own records and aliases.
            long position;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COALESCE(MAX(position), 0) + 1 FROM person WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    position = rs.getLong(1);
                }
            }
            try {
                if (aliasOwner(c, sheet, fromName) != null) {
                    throw new SQLIntegrityConstraintViolationException("name in use as an alias");
                }
                restoreMergeRows(c, mergeId, "person", position);
                for (String table : MERGE_KEPT) {
                    restoreMergeRows(c, mergeId, table, null);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                    for (String alias : own) {
                        if (aliasOwner(c, sheet, alias) != null) {
                            throw new SQLIntegrityConstraintViolationException("alias in use");
                        }
                        ps.setString(1, sheet);
                        ps.setLong(2, fromId);
                        ps.setString(3, alias);
                        ps.executeUpdate();
                    }
                }
            } catch (SQLIntegrityConstraintViolationException e) {
                c.rollback();
                throw new ConflictResponse("a name the merge would give back is in use");
            }

            // The claims that came from them, as they are now.
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET person_id = ? WHERE sheet_id = ? AND person_id = ? "
                            + "AND id IN (SELECT claim_id FROM person_merge_claim WHERE merge_id = ?)")) {
                ps.setLong(1, fromId);
                ps.setString(2, sheet);
                ps.setLong(3, intoId);
                ps.setLong(4, mergeId);
                ps.executeUpdate();
            }

            try (PreparedStatement ps = c.prepareStatement("DELETE FROM person_merge WHERE id = ?")) {
                ps.setLong(1, mergeId);
                ps.executeUpdate();
            }

            Audit.commit(c, sheet, user, before, Audit.line("PERSON_MERGE_UNDONE", sheet, user,
                    "name", fromName, "from", into));
            ctx.json(new Merged(list(c, sheet), PoolController.bySheet(c, sheet), CrewController.bySheet(c, sheet)));
        }
    }

    /** Body of a merge: the id of the person merged into. */
    public record MergeRequest(Long intoId) {
    }

    /** The result of a merge: the sheet's people, pools and crews as stored. */
    public record Merged(List<Person> people, List<PoolController.Pool> pools, List<CrewController.Crew> crews) {
    }

    /** Body of an alias add: the alias. */
    public record AliasRequest(String alias) {
    }

    /** Refuses (409) a name that equals, as names are compared, an alias on the sheet. */
    static void requireNotAlias(Connection c, String sheet, String name) throws SQLException {
        if (aliasOwner(c, sheet, name) != null) {
            throw new ConflictResponse("that name is already in use");
        }
    }

    /** The id of the person on the sheet with an alias equal to {@code name} as names are compared, or null. */
    static Long aliasOwner(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, nameKey(name));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** Each person's aliases on the sheet, sorted as names are compared, by person id. */
    static Map<Long, List<String>> aliasesBySheet(Connection c, String sheet) throws SQLException {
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

    /** Body of a patron add: the id of the person named as patron. */
    public record PatronRequest(Long patronId) {
    }

    /** Locks a person's row and returns their name; a 404 (writing nothing) when not on the sheet. */
    private static String lockName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    c.rollback();
                    throw new NotFoundResponse("no such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** Each person's patron ids on the sheet, in the order they were named, by person id. */
    static Map<Long, List<Long>> patronsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** Body of a hold: its from-date (blank: the sheet's today) and to-date (blank: no end). */
    public record HoldRequest(String from, String to) {
    }

    /** A hold on a person from a from-date to a to-date (yyyy-MM-dd, both inclusive; null: no end). */
    public record Hold(String from, String to) {

        /** Whether {@code date} (yyyy-MM-dd) is within this hold. */
        boolean covers(String date) {
            return from.compareTo(date) <= 0 && (to == null || date.compareTo(to) <= 0);
        }
    }

    /**
     * Whether the claim is dated within one of the counting holds (see {@link #countingHoldsBySheet}:
     * only a reached retirement). A hold on the person or the claim itself no longer leaves a claim
     * out of any total; it only takes the person's cut from the pools.
     */
    static boolean withinHold(ClaimController.Claim claim, List<Hold> holds) {
        return holds.stream().anyMatch(h -> h.covers(claim.date()));
    }

    /**
     * Whether a claim counts in the live totals: SETTLED, or OPEN/PENDING unless its person's reached
     * retirement leaves it out and no statement bound it, or deferred (its deferred-until date after
     * the sheet's today). A hold (the person's or the claim's) leaves nothing out of the totals.
     */
    static boolean countsLive(ClaimController.Claim claim, List<Hold> holds) {
        return (claim.status().equals("SETTLED") && !claim.deferred())
                || (ClaimController.isOpen(claim) && !claim.deferred() && (claim.stated() || !withinHold(claim, holds)));
    }

    /**
     * Whether a claim counts in claimed (and the claimed-total): as {@link #countsLive}, but a hold
     * (the person's or the claim's own) does not leave it out; only the due figures leave the
     * totals while held. A reached retirement still leaves out a claim no statement bound.
     */
    static boolean countsClaimed(ClaimController.Claim claim, List<Hold> holds) {
        return (claim.status().equals("SETTLED") && !claim.deferred())
                || (ClaimController.isOpen(claim) && !claim.deferred() && (claim.stated() || holds.stream().noneMatch(h -> h == RETIRED)));
    }

    /**
     * Whether a person's claim counts in a period whose last day is {@code end}: by the status its
     * log records it had at the end of that day (none: it was added after, and does not count), with
     * the live rules for deferred and held claims as {@link #countsLive} (a hold leaves out only a
     * claim that is open now: one voided since counts by its status then).
     */
    static boolean countsAsOf(ClaimController.Claim claim, List<Hold> holds, LocalDate end) {
        String status = statusAsOf(claim, end);
        if (status == null) {
            return false;
        }
        boolean open = status.equals("OPEN") || status.equals("PENDING");
        // A hold leaves out only a claim that is open now (see the person_hold migration).
        return status.equals("SETTLED") || (open && !claim.deferred()
                && (claim.stated() || !ClaimController.isOpen(claim) || !withinHold(claim, holds)));
    }

    /** A claim's status at the end of {@code end} by its log; null when it had none yet. */
    static String statusAsOf(ClaimController.Claim claim, LocalDate end) {
        String status = null;
        for (String line : claim.log()) {
            int on = line.indexOf(" on ");
            LocalDate date = LocalDate.parse(line.substring(on + 4, on + 14));
            if (!date.isAfter(end)) {
                status = line.substring(0, line.indexOf(' '));
            }
        }
        return status;
    }

    /** Each person's holds on the sheet, by person id, in from-date order. */
    static Map<Long, List<Hold>> holdsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Hold>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_hold WHERE sheet_id = ? ORDER BY person_id, from_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Hold(date(rs.getDate(2)), date(rs.getDate(3))));
                }
            }
        }
        return out;
    }

    /**
     * The holds the live totals apply, by person id: for a person whose retirement date the sheet's
     * today has reached, a hold over every date (their own holds leave nothing out of any total) (their OPEN
     * and PENDING claims not bound by a statement leave the live totals, as a hold's would).
     */
    static Map<Long, List<Hold>> countingHoldsBySheet(Connection c, String sheet) throws SQLException {
        // A person's own holds (and a claim's) count in every total: only a reached retirement leaves claims out.
        Map<Long, List<Hold>> out = new java.util.HashMap<>();
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL AND retired_from <= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(RETIRED);
                }
            }
        }
        return out;
    }

    /** The hold a reached retirement counts as: over every date. */
    static final Hold RETIRED = new Hold("0000-01-01", null);

    /** A 409 (writing nothing) when the person is retired from a date before {@code date}. */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null && date.isAfter(rs.getDate(1).toLocalDate())) {
                    c.rollback();
                    throw new ConflictResponse("the claim is dated after the person's retirement");
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM person_retirement WHERE sheet_id = ? AND person_id = ? AND from_date < ? AND to_date > ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, java.sql.Date.valueOf(date));
            ps.setDate(4, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(1) > 0) {
                    c.rollback();
                    throw new ConflictResponse("the claim is dated within a past retirement of the person");
                }
            }
        }
    }

    /** A past retirement: from its from-date to the day the person was unretired (yyyy-MM-dd). */
    public record Retirement(String from, String to) {
    }

    /**
     * Each person's snapshot lines, oldest first, by person id: one per SNAPSHOT written for them,
     * as "&lt;the day being left&gt; &lt;due-total&gt;".
     */
    static Map<Long, List<String>> snapshotsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, left_date, due_total FROM person_snapshot WHERE sheet_id = ? ORDER BY person_id, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(date(rs.getDate(2)) + " " + rs.getString(3));
                }
            }
        }
        return out;
    }

    /**
     * Each person's statement lines, by person id: one per statement still standing (a cancelled
     * one is gone), in the order they were issued (a statement as of a past date among them), as
     * "&lt;statement date&gt; &lt;due-total&gt;". Statements a merge or transfer brought over are among them.
     */
    static Map<Long, List<String>> statementsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, statement_date, stated_total FROM statement WHERE sheet_id = ? "
                        + "ORDER BY person_id, seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String total = rs.getString(3);
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(date(rs.getDate(2)) + " " + (total == null ? "n/a" : total));
                }
            }
        }
        return out;
    }

    /** Each person's past retirements, oldest first, by person id. */
    static Map<Long, List<Retirement>> retirementsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Retirement>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_retirement WHERE sheet_id = ? ORDER BY person_id, id")) {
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

    /**
     * POST /api/sheets/{id}/people/{personId}/unretire: the person is no longer retired; their
     * retirement is kept as a past one, from its from-date to the sheet's today. Refused (409) for
     * anyone not retired. Returns the person as stored.
     */
    public static void unretire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            String name;
            java.sql.Date from;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such person");
                    }
                    from = rs.getDate(2);
                    if (from == null) {
                        c.rollback();
                        throw new ConflictResponse("the person is not retired");
                    }
                    name = rs.getString(1);
                }
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_retirement (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setDate(3, from);
                ps.setDate(4, java.sql.Date.valueOf(today));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = NULL WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("PERSON_UNRETIRED", sheet, user,
                    "name", name, "on", today.toString()));
            ctx.json(person);
        }
    }

    /** Body of a retire: the date they are retired from (blank: the sheet's today). */
    public record RetireRequest(String date) {
    }

    private static String date(java.sql.Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    /** Refuses (409) a name another person on the sheet already has, ignoring case. */
    static void requireNameFree(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String key = nameKey(name);
                while (rs.next()) {
                    if ((exceptId == null || rs.getLong(1) != exceptId) && nameKey(rs.getString(2)).equals(key)) {
                        throw new ConflictResponse("that name is already in use");
                    }
                }
            }
        }
    }

    /**
     * The other sheets of the sheet's tree, among the sheets that exist: its ancestors (its parent,
     * the parent's parent, ...) and its descendants (the sheets naming it as parent, theirs, ...).
     */
    static Set<String> treeSheets(Connection c, String sheet) throws SQLException {
        Set<String> out = new java.util.LinkedHashSet<>();
        Set<String> seen = new java.util.HashSet<>(Set.of(sheet));
        for (String at = SettingsController.parent(c, sheet); at != null && seen.add(at); at = SettingsController.parent(c, at)) {
            if (sheetExists(c, at)) {
                out.add(at);
            }
        }
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(List.of(sheet));
        Set<String> visited = new java.util.HashSet<>(Set.of(sheet));
        while (!queue.isEmpty()) {
            String at = queue.poll();
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
                ps.setString(1, at);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (visited.add(child)) {
                            out.add(child);
                            queue.add(child);
                        }
                    }
                }
            }
        }
        out.remove(sheet);
        return out;
    }

    private static boolean sheetExists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Every name and alias, as names are compared, used on the other sheets of the sheet's tree. */
    static Set<String> treeKeys(Connection c, String sheet) throws SQLException {
        return treeKeys(c, sheet, null);
    }

    /** As {@link #treeKeys(Connection, String)}, leaving out the sheet {@code except} (null: none). */
    static Set<String> treeKeys(Connection c, String sheet, String except) throws SQLException {
        Set<String> keys = new java.util.HashSet<>();
        for (String other : treeSheets(c, sheet)) {
            if (other.equals(except)) {
                continue;
            }
            for (String sql : List.of("SELECT name FROM person WHERE sheet_id = ?",
                    "SELECT alias FROM person_alias WHERE sheet_id = ?")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, other);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            keys.add(nameKey(rs.getString(1)));
                        }
                    }
                }
            }
        }
        return keys;
    }

    /** Refuses (409) a name or alias another sheet of the sheet's tree already uses as a name or alias. */
    static void requireTreeFree(Connection c, String sheet, String name) throws SQLException {
        if (treeKeys(c, sheet).contains(nameKey(name))) {
            throw new ConflictResponse("that name is already in use on a sheet of this tree");
        }
    }

    /** Whether the person's name or any alias of theirs is used on another sheet of the tree. */
    private static boolean clashes(Set<String> tree, String name, List<String> aliases) {
        if (tree.isEmpty()) {
            return false;
        }
        if (tree.contains(nameKey(name))) {
            return true;
        }
        for (String alias : aliases) {
            if (tree.contains(nameKey(alias))) {
                return true;
            }
        }
        return false;
    }

    /** Runs an insert or update, turning a clash on the unique name index into a 409. */
    static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new ConflictResponse("that name is already in use");
        }
    }

    static String nameKey(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    /** Checks the body, returning it with the name's surrounding spaces removed. */
    private static PersonRequest valid(String sheet, PersonRequest req) throws SQLException {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new BadRequestResponse("a name is required");
        }
        if (!GradeController.isGrade(sheet, req.grade())) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        if (req.terms() != null && !req.terms().isBlank() && !TERMS.matcher(req.terms().trim()).matches()) {
            throw new BadRequestResponse("terms must be a whole number of days, 0 or more, or blank");
        }
        if (req.termsFrom() != null && !req.termsFrom().isBlank()) {
            SheetController.parseDate(req.termsFrom().trim());
        }
        return new PersonRequest(req.name().strip(), req.grade(), req.gradeFrom(), req.version(), req.terms(), req.termsFrom(), req.contact(), req.tags());
    }

    /**
     * Body of an add or an edit; an edit carries the version its form loaded, and the from-date
     * (yyyy-MM-dd; blank: the sheet's today) of the grade it records. {@code termsFrom} is the
     * from-date (yyyy-MM-dd) of the terms it records; blank records them from the beginning of time.
     */
    public record PersonRequest(String name, String grade, String gradeFrom, Long version, String terms,
            String termsFrom, String contact, String tags) {
    }

    /** Terms (days; null: none) a person has from a from-date (yyyy-MM-dd). */
    public record DatedTerms(Integer terms, String from) {
    }

    /** A grade a person has from a from-date (yyyy-MM-dd; null: from the beginning of time). */
    public record DatedGrade(String grade, String from) {
    }

    /**
     * A person as the screen shows them, with their claims newest first: their statement count,
     * and the due-total and date (yyyy-MM-dd) of their last statement (null before the first), and
     * the date they are retired from (null when not retired), and their holds in from-date order
     * ({@code held}: whether they have any; their OPEN claims dated within one count in no live
     * total unless a statement bound them), and the ids of their patrons in the order named.
     * {@code grade} is the grade in force on the sheet's today (null when none is yet), and
     * {@code grades} all their dated grades, the beginning of time first. {@code terms} are their own
     * terms in days in force on the sheet's today (null: none), {@code baseTerms} those from the
     * beginning of time and {@code datedTerms} those recorded from a from-date, {@code contact} their contact (null: none),
     * {@code aliases} their aliases, sorted as names are compared, and {@code origin} the sheet they
     * were transferred from (null when they were not transferred here), and {@code tags} their
     * tags, sorted and joined by commas (null when none). {@code snapshots} are their snapshot
     * lines, oldest first: "&lt;the day being left&gt; &lt;due-total&gt;" per SNAPSHOT written for them;
     * {@code statements} their statement lines, oldest first: "&lt;statement date&gt; &lt;due-total&gt;".
     */
    public record Person(long id, String name, String grade, List<DatedGrade> grades, long version,
            int statementCount, String statedTotal, String statementDate, String retiredFrom,
            List<Hold> holds, List<ClaimController.Claim> claims, List<Long> patrons, Integer terms,
            String contact, List<String> aliases, boolean clashing, String origin,
            List<Retirement> retirements, String tags, List<String> snapshots, List<String> statements,
            Integer baseTerms, List<DatedTerms> datedTerms, String flag, String approver) {

        /** Whether the person has any hold. */
        @com.fasterxml.jackson.annotation.JsonProperty("held")
        public boolean held() {
            return !holds.isEmpty();
        }
    }

    /** The flag's reason while it is in force on {@code today} (on or before its until-date), else null. */
    static String flagShown(String reason, java.sql.Date until, LocalDate today) {
        return reason == null || until == null || today.isAfter(until.toLocalDate()) ? null : reason;
    }

    /** Whether the person carries a flag in force on the sheet's today. */
    static boolean flagged(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT flag_reason, flag_until FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && flagShown(rs.getString(1), rs.getDate(2), SheetController.today(c, sheet)) != null;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/flag with body {"reason", "until"}: a steward flags the
     * person with a reason until a date (blank: the sheet's today), replacing any flag before it.
     * While the sheet's today is on or before that date only a steward may open the person's
     * claims. Refused (403) for anyone else, (400) for a blank reason. Returns the person as stored.
     */
    public static void flag(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        FlagRequest req = ctx.bodyAsClass(FlagRequest.class);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward can flag a person");
            }
            String reason = req == null || req.reason() == null ? "" : req.reason().strip();
            if (reason.isEmpty()) {
                throw new BadRequestResponse("give a reason for the flag");
            }
            LocalDate until = req.until() == null || req.until().isBlank()
                    ? today : SheetController.parseDate(req.until());
            String name = lockName(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET flag_reason = ?, flag_until = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, reason);
                ps.setDate(2, java.sql.Date.valueOf(until));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, Audit.line("PERSON_FLAGGED", sheet, user,
                    "name", name, "reason", reason, "until", until.toString()));
            ctx.json(person);
        }
    }

    /** The person's approver (null: none), who may approve or reject their PENDING claims. */
    static String approver(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT approver FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/approver with body {"user"}: names the person's
     * approver (blank: none), who may then approve or reject the person's PENDING claims as a
     * steward may. Returns the person as stored.
     */
    public static void setApprover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        ApproverRequest req = ctx.bodyAsClass(ApproverRequest.class);
        String approver = req == null || req.user() == null ? "" : req.user().strip();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            String name = lockName(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET approver = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, approver.isEmpty() ? null : approver);
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, Audit.line("APPROVER_SET", sheet, user, "name", name, "user", approver));
            ctx.json(person);
        }
    }

    /** Body of an approver: the user name (blank: none). */
    public record ApproverRequest(String user) {
    }

    /** Body of a flag: its reason and until-date. */
    public record FlagRequest(String reason, String until) {
    }

    /** A refused edit (409): {@code conflict} is "version" and {@code current} what is stored now. */
    public record EditConflict(String conflict, Person current) {
    }
}
