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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * People on a sheet: each has a name (required, stored trimmed, unique on the sheet without regard
 * to case), a grade (A, B or C) and optionally their own terms in days, listed with their claims.
 */
public final class PersonController {

    private static final java.util.regex.Pattern TERMS = java.util.regex.Pattern.compile("\\d{1,5}");

    private PersonController() {
    }

    /** GET /api/sheets/{id}/people — the sheet's people in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(people(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people — body {@code {"name": ..., "grade": ...}} adds a person. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        PersonRequest body = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            GradeController.refuseRetired(c, sheet, body.grade());
            refuseTakenContact(c, sheet, contactOf(body), null);
            refuseIfAlias(c, sheet, body.name());
            refuseIfUsedInTree(sheet, body.name());
            long id = insert(c, sheet, Audit.user(ctx), body);
            ctx.status(201).json(person(c, sheet, id));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId} — replaces the person's name and records the form's
     * grade from its {@code gradeFrom} (blank: the sheet's today), keeping the grades already
     * recorded; a grade left as the one in force on the sheet's today, with the from-date blank,
     * records nothing. The body's {@code version} is the version the editor loaded; the save is
     * refused (409) when someone else has saved the person since.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest raw = ctx.bodyAsClass(PersonRequest.class);
        PersonRequest body = valid(raw);
        if (raw.version() == null) {
            throw new BadRequestResponse("Missing the version of the person being edited.");
        }
        int version = raw.version();
        LocalDate gradeFrom = body.gradeFrom() == null || body.gradeFrom().isEmpty()
                ? null : LocalDate.parse(body.gradeFrom());
        LocalDate termsFrom = body.termsFrom() == null || body.termsFrom().isEmpty()
                ? null : LocalDate.parse(body.termsFrom());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Person out;
            String shownGrade;
            Integer terms = termsOf(body);
            Integer baseTerms;
            boolean termsChanged;
            Integer shownTerms;
            String contact = contactOf(body);
            String contactBefore;
            try {
                LocalDate today = SheetController.today(c, sheet);
                if (gradeFrom != null || !body.grade().equals(gradeOn(c, personId, today))) {
                    GradeController.refuseRetired(c, sheet, body.grade());
                }
                Integer baseBefore = baseTermsOf(c, sheet, personId);
                if (termsFrom == null && java.util.Objects.equals(terms, termsOn(c, personId, today))) {
                    // The terms the editor showed (those in force today), left as they were: any
                    // dated terms are kept, not flattened into terms from the beginning of time.
                    baseTerms = baseBefore;
                    termsChanged = false;
                } else if (termsFrom == null) {
                    // Terms other than those the editor showed (in force today): an edit of the terms.
                    baseTerms = terms;
                    termsChanged = true;
                } else {
                    baseTerms = baseBefore;
                    termsChanged = recordTerms(c, personId, terms, termsFrom);
                }
                contactBefore = contactOf(c, sheet, personId);
                refuseTakenContact(c, sheet, contact, personId);
                refuseIfAlias(c, sheet, body.name());
                // The person must not clash once saved: neither the name nor any alias of theirs is
                // used on another sheet of the tree.
                Set<String> treeKeys = treeKeys(sheet, null);
                if (treeKeys.contains(key(body.name()))
                        || aliasesOf(c, personId).stream().anyMatch(a -> treeKeys.contains(key(a)))) {
                    throw new ConflictResponse(TREE_TAKEN);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, terms = ?, contact = ?, tags = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
                    ps.setString(1, body.name());
                    ps.setObject(2, baseTerms, java.sql.Types.INTEGER);
                    ps.setString(3, contact);
                    ps.setString(4, body.tags());
                    ps.setLong(5, personId);
                    ps.setString(6, sheet);
                    ps.setInt(7, version);
                    if (executeUnique(ps) == 0) {
                        if (exists(c, sheet, personId)) {
                            throw new ConflictResponse(
                                    "Someone else has saved this person since you opened it. The form now shows the current values.");
                        }
                        throw new NotFoundResponse("No such person");
                    }
                }
                ClaimController.recordTags(c, sheet, body.tags());
                if (gradeFrom != null || !body.grade().equals(gradeOn(c, personId, today))) {
                    recordGrade(c, personId, body.grade(), gradeFrom == null ? today : gradeFrom);
                }
                shownGrade = gradeOn(c, personId, today);
                shownTerms = termsOn(c, personId, today);
                out = person(c, sheet, personId);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            List<String> fields = new ArrayList<>(List.of("name=" + body.name(), "grade=" + shownGrade));
            if (termsChanged) {
                fields.add("terms=" + (shownTerms == null ? "" : shownTerms));
            }
            if (!java.util.Objects.equals(contact, contactBefore)) {
                fields.add("contact=" + (contact == null ? "" : contact));
            }
            Audit.change("PERSON_EDITED", sheet, Audit.user(ctx), fields.toArray(String[]::new));
            ctx.json(out);
        }
    }

    /**
     * POST /api/sheets/{id}/people/grade — body {@code {"personIds": [...], "grade": ..., "gradeFrom": ...}}:
     * gives each selected person, in list order, the grade from the from-date (blank: the sheet's
     * today) exactly as the person form would, keeping their name and terms. Each is its own change,
     * followed by the figures it moved. A grade or from-date the form would refuse refuses the whole
     * request (400); a viewer's, or an archived sheet's, changes no one. Answers how many were changed.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        BulkGradeRequest body = ctx.bodyAsClass(BulkGradeRequest.class);
        java.util.Set<Long> selected = new java.util.HashSet<>(
                body == null || body.personIds() == null ? List.of() : body.personIds());
        if (selected.isEmpty()) {
            throw new BadRequestResponse("Tick the people to grade.");
        }
        PersonRequest form = valid(new PersonRequest("-", body.grade(), null, body.gradeFrom(), "", null, null, null));
        LocalDate gradeFrom = form.gradeFrom().isEmpty() ? null : LocalDate.parse(form.gradeFrom());
        int graded;
        if (Viewer.is(ctx) || Archive.is(ctx)) {
            ctx.json(Map.of("graded", 0)); // a viewer's, or an archived sheet's, bulk action does nothing
            return;
        }
        // Its own lock and snapshots (not Rollup.tracked), so each person's figures follow them.
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                GradeController.refuseUnknown(c, sheet, form.grade());
                if (GradeController.isRetired(c, sheet, form.grade())) {
                    LocalDate today = SheetController.today(c, sheet);
                    for (long personId : selected) {
                        if (exists(c, sheet, personId)
                                && (gradeFrom != null || !form.grade().equals(gradeOn(c, personId, today)))) {
                            GradeController.refuseRetired(c, sheet, form.grade());
                        }
                    }
                }
            }
            List<Long> ordered = new ArrayList<>();
            try (Connection c = Database.dataSource().getConnection();
                 PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY COALESCE(list_pos, id)")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (selected.contains(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            graded = gradeEach(ctx, sheet, user, ordered, form.grade(), gradeFrom);
        }
        ctx.json(Map.of("graded", graded));
    }

    /**
     * Gives each person, in the order given, the grade from the from-date (null: the sheet's today)
     * exactly as the person form would, keeping their name and terms: each is its own change
     * (PERSON_EDITED), followed by the figures it moved. The caller holds the sheet's lock and has
     * already checked the grade. Answers how many were changed.
     */
    static int gradeEach(Context ctx, String sheet, String user, List<Long> ordered, String grade, LocalDate gradeFrom)
            throws SQLException {
        int graded = 0;
        for (long personId : ordered) {
            Rollup.Snapshot before = Rollup.snapshot(sheet);
            String name;
            String shownGrade;
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    LocalDate today = SheetController.today(c, sheet);
                    try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, personId);
                        ps.setString(2, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                c.rollback();
                                continue;
                            }
                            name = rs.getString(1);
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, personId);
                        ps.setString(2, sheet);
                        ps.executeUpdate();
                    }
                    if (gradeFrom != null || !grade.equals(gradeOn(c, personId, today))) {
                        recordGrade(c, personId, grade, gradeFrom == null ? today : gradeFrom);
                    }
                    shownGrade = gradeOn(c, personId, today);
                    c.commit();
                    graded++;
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            }
            Audit.change("PERSON_EDITED", sheet, user, "name=" + name, "grade=" + shownGrade);
            Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
        }
        return graded;
    }

    /**
     * Rewrites every grade record of the person on {@code from} — their first grade and each dated
     * grade — to {@code into}, so the person is on {@code into} for all dates on which they were on
     * {@code from}. Frozen figures and figures bound by a statement are kept as they were.
     */
    static void regradeAll(String sheet, long personId, String from, String into) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET grade = ? WHERE id = ? AND sheet_id = ? AND grade = ?")) {
                    ps.setString(1, into);
                    ps.setLong(2, personId);
                    ps.setString(3, sheet);
                    ps.setString(4, from);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person_grade SET grade = ? WHERE person_id = ? AND grade = ?")) {
                    ps.setString(1, into);
                    ps.setLong(2, personId);
                    ps.setString(3, from);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The ids of the sheet's people, in list order, whose grade in force on the date is the grade. */
    static List<Long> onGrade(Connection c, String sheet, String grade, LocalDate on) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY COALESCE(list_pos, id)")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        List<Long> matching = new ArrayList<>();
        for (long id : out) {
            if (grade.equals(gradeOn(c, id, on))) {
                matching.add(id);
            }
        }
        return matching;
    }

    /**
     * POST /api/sheets/{id}/people/import — body {@code {"text": ...}}: lines of
     * {@code name,grade,terms,contact} (the last two may be absent or blank; a blank grade is the sheet's default grade; blank lines skipped).
     * Every line is checked first with the person form's rules, and a name or contact repeated within
     * the paste is refused too; one failing line refuses the whole import, which then adds and writes
     * nothing. A line whose name matches a person on the sheet (by name or alias) updates them as the
     * form would; the others add a person as the form would; each in order, followed by the figures it
     * moved. Answers {@code {"added": n, "updated": m}}.
     */
    public static void importPeople(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        ImportRequest body = ctx.bodyAsClass(ImportRequest.class);
        String text = body == null || body.text() == null ? "" : body.text();
        synchronized (Rollup.lock(sheet)) {
            List<PersonRequest> lines = new ArrayList<>();
            List<Long> matched = new ArrayList<>(); // per line: the person it updates, null when it adds
            try (Connection c = Database.dataSource().getConnection()) {
                SheetController.today(c, sheet); // 404 when the sheet does not exist
                String defaultGrade = SettingsController.defaultGrade(c, sheet);
                Set<String> names = new java.util.HashSet<>();
                Set<Long> updating = new java.util.HashSet<>();
                Set<String> contacts = new java.util.HashSet<>();
                Set<String> treeKeys = treeKeys(sheet, null);
                String[] raw = text.split("\\r?\\n", -1);
                for (int i = 0; i < raw.length; i++) {
                    if (raw[i].isBlank()) {
                        continue;
                    }
                    try {
                        String[] parts = raw[i].split(",", 4);
                        if (parts.length < 2) {
                            throw new BadRequestResponse("Enter the line as name,grade,terms,contact.");
                        }
                        String grade = parts[1].isBlank() ? defaultGrade : parts[1];
                        PersonRequest p = valid(new PersonRequest(parts[0], grade, null, "",
                                parts.length > 2 ? parts[2] : "", parts.length > 3 ? parts[3] : "", null, null));
                        Object[] found = findByNameOrAlias(c, sheet, p.name());
                        Long personId = found == null ? null : (Long) found[0];
                        if (personId == null || !p.grade().equals(gradeOn(c, personId, SheetController.today(c, sheet)))) {
                            GradeController.refuseRetired(c, sheet, p.grade());
                        }
                        if (!names.add(key(p.name())) || (personId != null && !updating.add(personId))) {
                            throw new BadRequestResponse("The name " + p.name() + " is given twice in the import.");
                        }
                        String contact = contactOf(p);
                        if (contact != null && !contacts.add(contact)) {
                            throw new BadRequestResponse("The contact " + contact + " is given twice in the import.");
                        }
                        refuseTakenContact(c, sheet, contact, personId);
                        if (personId == null) {
                            refuseIfAlias(c, sheet, p.name());
                            if (treeKeys.contains(key(p.name()))) {
                                throw new ConflictResponse(TREE_TAKEN);
                            }
                        } else {
                            // Updated as the form saves them: keeping their own name, which with their
                            // aliases must not be used on another sheet of the tree.
                            String stored = (String) found[1];
                            if (treeKeys.contains(key(stored))
                                    || aliasesOf(c, personId).stream().anyMatch(a -> treeKeys.contains(key(a)))) {
                                throw new ConflictResponse(TREE_TAKEN);
                            }
                            p = new PersonRequest(stored, p.grade(), null, "", p.terms(), p.contact(), p.tags(), null);
                        }
                        lines.add(p);
                        matched.add(personId);
                    } catch (io.javalin.http.HttpResponseException e) {
                        throw new BadRequestResponse("Line " + (i + 1) + ": " + e.getMessage());
                    }
                }
            }
            if (lines.isEmpty()) {
                throw new BadRequestResponse("Paste at least one line of name,grade,terms,contact.");
            }
            int added = 0;
            int updated = 0;
            for (int i = 0; i < lines.size(); i++) {
                PersonRequest p = lines.get(i);
                Long personId = matched.get(i);
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                try (Connection c = Database.dataSource().getConnection()) {
                    if (personId == null) {
                        insert(c, sheet, user, p);
                        added++;
                    } else {
                        importUpdate(c, sheet, user, personId, p);
                        updated++;
                    }
                }
                Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
            }
            ctx.status(201).json(Map.of("added", added, "updated", updated));
        }
    }

    /**
     * Updates the person from an import line as the form would save them: their grade recorded from
     * the sheet's today (nothing when it is already the grade in force), their terms and contact set
     * when the line gives them; writes PERSON_EDITED as the form does.
     */
    private static void importUpdate(Connection c, String sheet, String user, long personId, PersonRequest p)
            throws SQLException {
        String shownGrade;
        Integer termsBefore;
        String contactBefore;
        Integer terms;
        String contact;
        c.setAutoCommit(false);
        try {
            LocalDate today = SheetController.today(c, sheet);
            termsBefore = baseTermsOf(c, sheet, personId);
            contactBefore = contactOf(c, sheet, personId);
            terms = termsOf(p) == null ? termsBefore : termsOf(p);
            contact = contactOf(p) == null ? contactBefore : contactOf(p);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET terms = ?, contact = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                ps.setObject(1, terms, java.sql.Types.INTEGER);
                ps.setString(2, contact);
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                executeUnique(ps);
            }
            if (!p.grade().equals(gradeOn(c, personId, today))) {
                recordGrade(c, personId, p.grade(), today);
            }
            shownGrade = gradeOn(c, personId, today);
            c.commit();
        } catch (RuntimeException | SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(true);
        }
        List<String> fields = new ArrayList<>(List.of("name=" + p.name(), "grade=" + shownGrade));
        if (!java.util.Objects.equals(terms, termsBefore)) {
            fields.add("terms=" + terms);
        }
        if (!java.util.Objects.equals(contact, contactBefore)) {
            fields.add("contact=" + contact);
        }
        Audit.change("PERSON_EDITED", sheet, user, fields.toArray(String[]::new));
    }

    public record ImportRequest(String text) {
    }

    /** Refuses (409) a name (trimmed) already used, without regard to case, by a person on the sheet. */
    private static void refuseTakenName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("That name is already in use on this sheet.");
                }
            }
        }
    }

    /** Adds the checked person as the form does, writing PERSON_ADDED; answers their id. */
    private static long insert(Connection c, String sheet, String user, PersonRequest body) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, grade, terms, contact, tags) VALUES (?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, body.name());
            ps.setString(3, body.grade());
            boolean dated = body.termsFrom() != null && !body.termsFrom().isEmpty();
            ps.setObject(4, dated ? null : termsOf(body), java.sql.Types.INTEGER);
            ps.setString(5, contactOf(body));
            ps.setString(6, body.tags());
            executeUnique(ps);
            long newId;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getLong(1);
            }
            if (dated) {
                recordTerms(c, newId, termsOf(body), LocalDate.parse(body.termsFrom()));
            }
            ClaimController.recordTags(c, sheet, body.tags());
            List<String> fields = new ArrayList<>(List.of("name=" + body.name(), "grade=" + body.grade()));
            if (termsOf(body) != null) {
                fields.add("terms=" + termsOf(body));
            }
            if (contactOf(body) != null) {
                fields.add("contact=" + contactOf(body));
            }
            Audit.change("PERSON_ADDED", sheet, user, fields.toArray(String[]::new));
            return newId;
        }
    }

    public record BulkGradeRequest(List<Long> personIds, String grade, String gradeFrom) {
    }

    /** The terms the form gave, in days; null when left blank. */
    private static Integer termsOf(PersonRequest body) {
        return body.terms() == null || body.terms().isEmpty() ? null : Integer.parseInt(body.terms());
    }

    /** The contact the form gave; null when left blank. */
    private static String contactOf(PersonRequest body) {
        return body.contact() == null || body.contact().isEmpty() ? null : body.contact();
    }

    /** The person's stored contact; null when they have none. */
    private static String contactOf(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT contact FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** Refuses (409) a contact another person on the sheet already has; {@code personId} null on an add. */
    private static void refuseTakenContact(Connection c, String sheet, String contact, Long personId) throws SQLException {
        if (contact == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND contact = ? AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, contact);
            ps.setLong(3, personId == null ? -1 : personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(CONTACT_TAKEN);
                }
            }
        }
    }

    private static final String CONTACT_TAKEN = "That contact is already in use on this sheet.";

    /** The person's own terms in force on the sheet's today, in days; null when they have none then. */
    static Integer termsOf(Connection c, String sheet, long personId) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        baseTermsOf(c, sheet, personId); // 404 when no such person on the sheet
        return termsOn(c, personId, today);
    }

    /**
     * The SQL for the person {@code p}'s own terms in force on a date: those recorded with the latest
     * from-date on or before it (NULL when cleared then), else the terms from the beginning of time.
     */
    static String termsOnSql(String date) {
        return "CASE WHEN EXISTS (SELECT 1 FROM person_terms pt WHERE pt.person_id = p.id AND pt.from_date <= " + date
                + ") THEN (SELECT pt.terms FROM person_terms pt WHERE pt.person_id = p.id AND pt.from_date <= " + date
                + " ORDER BY pt.from_date DESC LIMIT 1) ELSE p.terms END";
    }

    /** The person's own terms in force on the date; null when none are. */
    static Integer termsOn(Connection c, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + termsOnSql("?") + " FROM person p WHERE p.id = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setDate(2, Date.valueOf(date));
            ps.setLong(3, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /**
     * Records the person's own terms (null: none) from the date, replacing any recorded from that
     * date; answers whether that changed what was recorded.
     */
    private static boolean recordTerms(Connection c, long personId, Integer terms, LocalDate from) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms FROM person_terms WHERE person_id = ? AND from_date = ?")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int v = rs.getInt(1);
                    Integer was = rs.wasNull() ? null : v;
                    if (java.util.Objects.equals(was, terms)) {
                        return false;
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO person_terms (person_id, from_date, terms) KEY (person_id, from_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setObject(3, terms, java.sql.Types.INTEGER);
            ps.executeUpdate();
        }
        return true;
    }

    /** The person's own terms from the beginning of time, in days; null when they have none. */
    private static Integer baseTermsOf(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                int v = rs.getInt(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** Records the person's grade from the date, replacing any grade recorded from that date. */
    private static void recordGrade(Connection c, long personId, String grade, LocalDate from) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO person_grade (person_id, from_date, grade) KEY (person_id, from_date) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(from));
            ps.setString(3, grade);
            ps.executeUpdate();
        }
    }

    /**
     * The SQL for the grade in force on a date of the person {@code p}: the recorded grade with the
     * latest from-date on or before the date, else the first grade the person was given.
     */
    static String gradeOnSql(String date) {
        return "COALESCE((SELECT g.grade FROM person_grade g WHERE g.person_id = p.id AND g.from_date <= " + date
                + " ORDER BY g.from_date DESC LIMIT 1), p.grade)";
    }

    /** The person's grade in force on the date. */
    static String gradeOn(Connection c, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + gradeOnSql("?") + " FROM person p WHERE p.id = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** Each person's recorded grades on the sheet, by person id, in from-date order. */
    private static Map<Long, List<DatedGrade>> gradesBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<DatedGrade>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.person_id, g.grade, g.from_date FROM person_grade g JOIN person p ON p.id = g.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY g.from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new DatedGrade(rs.getString(2), rs.getDate(3).toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    private static boolean exists(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Runs the write, refusing it when the name is already in use on the sheet. */
    static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                if (String.valueOf(e.getMessage()).toUpperCase().contains("PERSON_SHEET_CONTACT")) {
                    throw new ConflictResponse(CONTACT_TAKEN);
                }
                throw new ConflictResponse("That name is already in use on this sheet.");
            }
            throw e;
        }
    }

    static PersonRequest valid(PersonRequest body) {
        String name = body == null || body.name() == null ? "" : body.name().trim();
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter a name.");
        }
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("Choose a grade.");
        }
        String from = body == null || body.gradeFrom() == null ? "" : body.gradeFrom().trim();
        if (!from.isEmpty()) {
            try {
                from = LocalDate.parse(from).toString();
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("Enter the grade's from-date as YYYY-MM-DD.");
            }
        }
        String terms = body.terms() == null ? "" : body.terms().trim();
        if (!terms.isEmpty() && !TERMS.matcher(terms).matches()) {
            throw new BadRequestResponse("Enter the terms as a whole number of days, 0 or more, or leave them blank.");
        }
        String contact = body.contact() == null ? "" : body.contact().trim().toLowerCase(java.util.Locale.ROOT);
        String tags = ClaimController.normalTags(body.tags());
        if (tags != null && tags.length() > 2000) {
            throw new BadRequestResponse("Enter tags of up to 2000 characters in all.");
        }
        String termsFrom = body.termsFrom() == null ? "" : body.termsFrom().trim();
        if (!termsFrom.isEmpty()) {
            try {
                termsFrom = LocalDate.parse(termsFrom).toString();
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("Enter the terms' from-date as YYYY-MM-DD.");
            }
        }
        return new PersonRequest(name, grade, body.version(), from, terms.isEmpty() ? "" : String.valueOf(Integer.parseInt(terms)),
                contact, tags, termsFrom);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement — takes the person's statement: records
     * their due-total now, and binds each of their counting claims to the figure it has now (a
     * claim that does not count is unbound, live again). The statement is dated the sheet's today.
     * With body {@code {"asOf": "YYYY-MM-DD"}} (on or before the sheet's today; blank: now) it is
     * taken as of the end of that date instead: the claims that counted then are bound to their
     * figures as they stood then, from the sheet as it stood at the end of that date ({@link
     * Snapshot}), with that date standing in for the sheet's today, and the statement is dated it.
     * A date after the sheet's today is refused (400); so is one when the person was not yet on the
     * sheet (409).
     */
    public static void statement(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String user = Audit.user(ctx);
        StatementRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(StatementRequest.class);
        String rawAsOf = body == null || body.asOf() == null ? "" : body.asOf().trim();
        LocalDate asOf = rawAsOf.isEmpty() ? null : parseDate(rawAsOf, "Enter the statement's date as YYYY-MM-DD.");
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate today = SheetController.today(c, sheet);
                if (asOf != null && asOf.isAfter(today)) {
                    throw new BadRequestResponse("A statement cannot be taken as of a date after the sheet's today (" + today + ").");
                }
                String name;
                // The person's row stays locked until commit, so two statements of the same
                // person at once are taken one after the other.
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person");
                        }
                        name = rs.getString(1);
                    }
                }
                LocalDate dated = asOf == null ? today : asOf;
                Stated stated;
                if (dated.equals(today)) {
                    stated = stated(c, sheet, personId, today);
                } else {
                    String schema = Snapshot.asOf(c, sheet, dated);
                    stated = null;
                    if (schema != null) {
                        Connection then = Snapshot.open(schema, sheet, dated);
                        try {
                            if (exists(then, sheet, personId)) {
                                stated = stated(then, sheet, personId, dated);
                            }
                        } finally {
                            Snapshot.close(then);
                        }
                    }
                    if (stated == null) {
                        throw new ConflictResponse(name + " was not on the sheet on " + dated + ".");
                    }
                }
                List<ClaimController.Claim> claims =
                        ClaimController.claimsBySheet(c, sheet).getOrDefault(personId, List.of());
                try (PreparedStatement bind = c.prepareStatement(
                        "UPDATE claim SET stated = ?, stated_due = ? WHERE id = ?")) {
                    for (ClaimController.Claim claim : claims) {
                        boolean counts = stated.figures().containsKey(claim.id());
                        bind.setBoolean(1, counts);
                        bind.setBigDecimal(2, counts ? stated.figures().get(claim.id()) : null);
                        bind.setLong(3, claim.id());
                        bind.executeUpdate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET statement_count = statement_count + 1, stated_total = ?,"
                                + " statement_date = ? WHERE id = ?")) {
                    ps.setString(1, stated.shown());
                    ps.setDate(2, Date.valueOf(dated));
                    ps.setLong(3, personId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_statement (person_id, seq, stated_total, statement_date)"
                                + " SELECT id, statement_count, stated_total, statement_date FROM person WHERE id = ?")) {
                    ps.setLong(1, personId);
                    ps.executeUpdate();
                }
                Person out = person(c, sheet, personId);
                c.commit();
                List<String> fields = new ArrayList<>(List.of(
                        "name=" + name, "due-total=" + stated.shown(), "claims=" + stated.figures().size()));
                if (asOf != null) {
                    fields.add("asof=" + asOf);
                }
                Audit.change("STATEMENT", sheet, user, fields.toArray(String[]::new));
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * What a statement of the person taken on {@code today} (the sheet's today on the connection)
     * states, written nowhere: each counting claim's figure by claim id (null: it has none, n/a),
     * and the due-total as the screen shows it.
     */
    private static Stated stated(Connection c, String sheet, long personId, LocalDate today) throws SQLException {
        String grade = gradeOn(c, personId, today);
        List<Hold> holds = countingHoldsBySheet(c, sheet, today).getOrDefault(personId, List.of());
        List<ClaimController.Claim> claims =
                ClaimController.claimsBySheet(c, sheet).getOrDefault(personId, List.of());
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        boolean fixed = false;
        Map<Long, BigDecimal> figures = new java.util.LinkedHashMap<>();
        ClaimController.Late late = ClaimController.late(c, sheet);
        Map<Long, List<ShareController.Share>> shares = ShareController.bySheet(c, sheet);
        // The cap is the one in force on the date of their latest claim that counts.
        java.time.LocalDate latest = null;
        for (ClaimController.Claim claim : claims) {
            if (!ClaimController.counts(claim, holds)) {
                continue;
            }
            java.time.LocalDate dated = java.time.LocalDate.parse(claim.date());
            if (latest == null || dated.isAfter(latest)) {
                latest = dated;
            }
            BigDecimal figure;
            if (claim.due() != null) {
                figure = new BigDecimal(claim.due());
            } else if (ClaimController.bound(claim)) {
                figure = claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
            } else {
                figure = ClaimController.currentDue(c, sheet, claim.id());
            }
            // The statement binds the due as shown, late charge and floor included (a figure an
            // earlier statement bound stays as it is): it no longer follows the sheet's today.
            figure = ClaimController.withLate(figure, late, claim);
            if (figure != null) {
                // As the rollup counts it: the figure less the parts others hold of it.
                BigDecimal own = figure;
                for (ShareController.Share share : shares.getOrDefault(claim.id(), List.of())) {
                    BigDecimal part = share.personId() == personId ? null
                            : ShareController.part(c, sheet, claim, figure, share);
                    if (part != null) {
                        own = own.subtract(part);
                    }
                }
                total = total.add(own);
                fixed = true;
            }
            figures.put(claim.id(), figure);
        }
        // Their parts of other people's counting claims shared with them, as the rollup counts them.
        Map<Long, List<Hold>> allHolds = countingHoldsBySheet(c, sheet, today);
        for (Map.Entry<Long, List<ClaimController.Claim>> e : ClaimController.claimsBySheet(c, sheet).entrySet()) {
            if (e.getKey() == personId) {
                continue;
            }
            for (ClaimController.Claim claim : e.getValue()) {
                List<ShareController.Share> held = shares.getOrDefault(claim.id(), List.of());
                if (held.stream().noneMatch(sh -> sh.personId() == personId)
                        || !ClaimController.counts(claim, allHolds.getOrDefault(e.getKey(), List.of()))) {
                    continue;
                }
                BigDecimal figure;
                if (claim.due() != null) {
                    figure = new BigDecimal(claim.due());
                } else if (ClaimController.bound(claim)) {
                    figure = claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
                } else {
                    figure = ClaimController.currentDue(c, sheet, claim.id());
                }
                figure = ClaimController.withLate(figure, late, claim);
                if (figure == null) {
                    continue;
                }
                for (ShareController.Share share : held) {
                    BigDecimal part = share.personId() == personId
                            ? ShareController.part(c, sheet, claim, figure, share) : null;
                    if (part != null) {
                        total = total.add(part);
                        fixed = true;
                    }
                }
            }
        }
        // As the screen shows it: n/a when the grade in force today has no rate today and no
        // counting claim has a figure.
        String shown = !fixed && !RateController.hasRate(c, sheet, grade, today)
                ? "n/a" : ClaimController.money(SettingsController.capped(total, SettingsController.capOn(c, sheet,
                        latest == null ? today : latest)));
        return new Stated(shown, figures);
    }

    /** A statement's figures: see {@link #stated}. */
    private record Stated(String shown, Map<Long, BigDecimal> figures) {
    }

    public record StatementRequest(String asOf) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unstate — cancels the person's last statement: the
     * claims it bound are live again (a figure an earlier statement bound is not restored), the
     * statement count goes down by one and the person shows the statement before it, or none. Only
     * a steward may cancel (403 otherwise); a person with no statement is refused (409).
     */
    public static void unstate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String name;
                int count;
                String cancelled;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, statement_count, stated_total FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person");
                        }
                        name = rs.getString(1);
                        count = rs.getInt(2);
                        cancelled = rs.getString(3);
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can cancel a statement.");
                }
                if (count == 0) {
                    throw new ConflictResponse(name + " has no statement to cancel.");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE person_id = ? AND stated")) {
                    ps.setLong(1, personId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM person_statement WHERE person_id = ? AND seq >= ?")) {
                    ps.setLong(1, personId);
                    ps.setInt(2, count);
                    ps.executeUpdate();
                }
                String before = null;
                Date beforeDate = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT stated_total, statement_date FROM person_statement WHERE person_id = ? AND seq = ?")) {
                    ps.setLong(1, personId);
                    ps.setInt(2, count - 1);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            before = rs.getString(1);
                            beforeDate = rs.getDate(2);
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET statement_count = ?, stated_total = ?, statement_date = ? WHERE id = ?")) {
                    ps.setInt(1, count - 1);
                    ps.setString(2, before);
                    ps.setDate(3, beforeDate);
                    ps.setLong(4, personId);
                    ps.executeUpdate();
                }
                Person out = person(c, sheet, personId);
                c.commit();
                Audit.change("STATEMENT_CANCELLED", sheet, user, "name=" + name, "due-total=" + cancelled);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire — body {@code {"date": ...}} retires the person
     * from that date (blank takes the sheet's today). A retired person keeps their claims, which
     * keep counting; a claim dated after the date is refused from now on.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        RetireRequest body = ctx.bodyAsClass(RetireRequest.class);
        String raw = body == null || body.date() == null ? "" : body.date().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate from;
            if (raw.isEmpty()) {
                from = SheetController.today(c, sheet);
            } else {
                try {
                    from = LocalDate.parse(raw);
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BadRequestResponse("Enter the retirement date as YYYY-MM-DD.");
                }
            }
            String name;
            try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person");
                    }
                    name = rs.getString(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ?, retired_on = (SELECT s.today FROM sheet s WHERE s.id = person.sheet_id) WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.change("PERSON_RETIRED", sheet, Audit.user(ctx), "name=" + name, "from=" + from);
            ctx.json(person(c, sheet, personId));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unretire — unretires a retired person on the sheet's
     * today: they are no longer retired, and the retirement is kept as a past one, from its date to
     * that day. Anyone not retired is refused (409) and nothing is written.
     */
    public static void unretire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate on = SheetController.today(c, sheet);
                String name;
                Date from;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2);
                    }
                }
                if (from == null) {
                    throw new ConflictResponse("This person is not retired.");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_retirement (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
                    ps.setLong(1, personId);
                    ps.setDate(2, from);
                    ps.setDate(3, Date.valueOf(on));
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = NULL, retired_on = NULL WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Person out = person(c, sheet, personId);
                c.commit();
                Audit.change("PERSON_UNRETIRED", sheet, Audit.user(ctx), "name=" + name, "on=" + on);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** Each person's past retirements on the sheet, by person id, in the order they ended. */
    private static Map<Long, List<Retirement>> retirementsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Retirement>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.person_id, r.from_date, r.to_date FROM person_retirement r JOIN person p ON p.id = r.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY r.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Retirement(
                            rs.getDate(2).toLocalDate().toString(), rs.getDate(3).toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** Each person's snapshot lines on the sheet, by person id, oldest first: "<day> <due-total>". */
    private static Map<Long, List<String>> snapshotLinesBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.person_id, s.left_day, s.due FROM person_snapshot_line s JOIN person p ON p.id = s.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY s.id")) {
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

    /**
     * Each person's statement lines on the sheet, by person id: one per statement still standing,
     * in the order they stand in the person's history (the order taken), "<date> <due-total>".
     */
    private static Map<Long, List<String>> statementLinesBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.person_id, s.statement_date, s.stated_total FROM person_statement s"
                        + " JOIN person p ON p.id = s.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY s.person_id, s.seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date d = rs.getDate(2);
                    String total = rs.getString(3);
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add((d == null ? "" : d.toLocalDate().toString()) + " " + (total == null ? "n/a" : total));
                }
            }
        }
        return out;
    }

    /** Records a snapshot line for the person: the day being left and their due-total then. */
    static void addSnapshotLine(Connection c, long personId, LocalDate day, String due) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_snapshot_line (person_id, left_day, due) VALUES (?, ?, ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(day));
            ps.setString(3, due);
            ps.executeUpdate();
        }
    }

    /** The body of a bulk retire: the ticked people and the date they are retired from (blank: today). */
    public record BulkRetireRequest(List<Long> personIds, String date) {
    }

    /**
     * POST /api/sheets/{id}/people/retire — body {@code {"personIds": [...], "date": ...}}: retires
     * each selected person, in list order, from the date (blank: the sheet's today) exactly as the
     * row's retire would. Each is its own change, followed by the figures it moved. A date the row
     * would refuse refuses the whole request (400); a viewer's, or an archived sheet's, retires no
     * one. Answers how many were retired.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        BulkRetireRequest body = ctx.bodyAsClass(BulkRetireRequest.class);
        java.util.Set<Long> selected = new java.util.HashSet<>(
                body == null || body.personIds() == null ? List.of() : body.personIds());
        if (selected.isEmpty()) {
            throw new BadRequestResponse("Tick the people to retire.");
        }
        String raw = body.date() == null ? "" : body.date().trim();
        LocalDate given = null;
        if (!raw.isEmpty()) {
            try {
                given = LocalDate.parse(raw);
            } catch (java.time.format.DateTimeParseException e) {
                throw new BadRequestResponse("Enter the retirement date as YYYY-MM-DD.");
            }
        }
        if (Viewer.is(ctx) || Archive.is(ctx)) {
            ctx.json(Map.of("retired", 0)); // a viewer's, or an archived sheet's, bulk action does nothing
            return;
        }
        int retired = 0;
        // Its own lock and snapshots (not Rollup.tracked), so each person's figures follow them.
        synchronized (Rollup.lock(sheet)) {
            List<Long> ordered = new ArrayList<>();
            try (Connection c = Database.dataSource().getConnection();
                 PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY COALESCE(list_pos, id)")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (selected.contains(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            for (long personId : ordered) {
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                String name;
                LocalDate from;
                try (Connection c = Database.dataSource().getConnection()) {
                    from = given != null ? given : SheetController.today(c, sheet);
                    try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, personId);
                        ps.setString(2, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                continue;
                            }
                            name = rs.getString(1);
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET retired_from = ?, retired_on = (SELECT s.today FROM sheet s WHERE s.id = person.sheet_id) WHERE id = ? AND sheet_id = ?")) {
                        ps.setDate(1, Date.valueOf(from));
                        ps.setLong(2, personId);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                }
                retired++;
                Audit.change("PERSON_RETIRED", sheet, user, "name=" + name, "from=" + from);
                Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
            }
        }
        ctx.json(Map.of("retired", retired));
    }

    /** The body of a bulk hold: the ticked people, the from-date (blank: today) and to-date (blank: open-ended). */
    public record BulkHoldRequest(List<Long> personIds, String from, String to) {
    }

    /**
     * POST /api/sheets/{id}/people/hold — body {@code {"personIds": [...], "from": ..., "to": ...}}:
     * gives each selected person, in list order, a hold from the from-date (blank: the sheet's
     * today) to the to-date (blank: open-ended) exactly as the row's hold would. Each is its own
     * change, followed by the figures it moved. Dates the row would refuse refuse the whole request
     * (400); a viewer's, or an archived sheet's, holds no one. Answers how many were held.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        BulkHoldRequest body = ctx.bodyAsClass(BulkHoldRequest.class);
        java.util.Set<Long> selected = new java.util.HashSet<>(
                body == null || body.personIds() == null ? List.of() : body.personIds());
        if (selected.isEmpty()) {
            throw new BadRequestResponse("Tick the people to hold.");
        }
        String rawFrom = body.from() == null ? "" : body.from().trim();
        String rawTo = body.to() == null ? "" : body.to().trim();
        LocalDate givenFrom = rawFrom.isEmpty() ? null : parseDate(rawFrom, "Enter the hold's from-date as YYYY-MM-DD.");
        LocalDate to = rawTo.isEmpty() ? null : parseDate(rawTo, "Enter the hold's to-date as YYYY-MM-DD.");
        LocalDate from;
        try (Connection c = Database.dataSource().getConnection()) {
            from = givenFrom != null ? givenFrom : SheetController.today(c, sheet);
        }
        if (to != null && to.isBefore(from)) {
            throw new BadRequestResponse("The hold's to-date cannot be before its from-date.");
        }
        if (Viewer.is(ctx) || Archive.is(ctx)) {
            ctx.json(Map.of("held", 0)); // a viewer's, or an archived sheet's, bulk action does nothing
            return;
        }
        int held = 0;
        // Its own lock and snapshots (not Rollup.tracked), so each person's figures follow them.
        synchronized (Rollup.lock(sheet)) {
            List<Long> ordered = new ArrayList<>();
            try (Connection c = Database.dataSource().getConnection();
                 PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY COALESCE(list_pos, id)")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (selected.contains(rs.getLong(1))) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
            }
            for (long personId : ordered) {
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                String name;
                try (Connection c = Database.dataSource().getConnection()) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, personId);
                        ps.setString(2, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                continue;
                            }
                            name = rs.getString(1);
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO person_hold (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
                        ps.setLong(1, personId);
                        ps.setDate(2, Date.valueOf(from));
                        ps.setDate(3, to == null ? null : Date.valueOf(to));
                        ps.executeUpdate();
                    }
                }
                held++;
                Audit.change("PERSON_HELD", sheet, user, "name=" + name, "from=" + from);
                Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
            }
        }
        ctx.json(Map.of("held", held));
    }

    /** The body of a move: {@code "up"} or {@code "down"}. */
    public record MoveRequest(String direction) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/move — body {@code {"direction": "up"|"down"}} swaps the
     * person's place in the list with the one above or below. Refused (400) for the top row moving up,
     * the bottom row moving down, or any other direction. Answers the sheet's people in their new order.
     */
    public static void move(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        MoveRequest body = ctx.bodyAsClass(MoveRequest.class);
        String direction = body == null || body.direction() == null ? "" : body.direction().trim();
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("Move the person up or down.");
        }
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                List<long[]> places = new ArrayList<>(); // {id, place}
                List<String> names = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, COALESCE(list_pos, id), name FROM person WHERE sheet_id = ? ORDER BY COALESCE(list_pos, id)")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            places.add(new long[] {rs.getLong(1), rs.getLong(2)});
                            names.add(rs.getString(3));
                        }
                    }
                }
                int at = -1;
                for (int i = 0; i < places.size(); i++) {
                    if (places.get(i)[0] == personId) {
                        at = i;
                    }
                }
                if (at < 0) {
                    throw new NotFoundResponse("No such person");
                }
                int to = direction.equals("up") ? at - 1 : at + 1;
                if (to < 0) {
                    throw new BadRequestResponse("The top row cannot move up.");
                }
                if (to >= places.size()) {
                    throw new BadRequestResponse("The bottom row cannot move down.");
                }
                c.setAutoCommit(false);
                try (PreparedStatement ps = c.prepareStatement("UPDATE person SET list_pos = ? WHERE id = ?")) {
                    ps.setLong(1, places.get(to)[1]);
                    ps.setLong(2, places.get(at)[0]);
                    ps.addBatch();
                    ps.setLong(1, places.get(at)[1]);
                    ps.setLong(2, places.get(to)[0]);
                    ps.addBatch();
                    ps.executeBatch();
                    c.commit();
                } catch (SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.change("PERSON_MOVED", sheet, Audit.user(ctx), "name=" + names.get(at), "position=" + (to + 1));
                ctx.json(people(c, sheet));
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold — body {@code {"from": ..., "to": ...}} adds a
     * hold to the person from the from-date (blank: the sheet's today) to the optional to-date
     * (blank: open-ended). Refused (400) for a date not YYYY-MM-DD or a to-date before the from-date.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        HoldRequest body = ctx.bodyAsClass(HoldRequest.class);
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            String name = nameOf(c, sheet, personId);
            LocalDate from = rawFrom.isEmpty() ? SheetController.today(c, sheet) : parseDate(rawFrom, "Enter the hold's from-date as YYYY-MM-DD.");
            LocalDate to = rawTo.isEmpty() ? null : parseDate(rawTo, "Enter the hold's to-date as YYYY-MM-DD.");
            if (to != null && to.isBefore(from)) {
                throw new BadRequestResponse("The hold's to-date cannot be before its from-date.");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_hold (person_id, from_date, to_date) VALUES (?, ?, ?)")) {
                ps.setLong(1, personId);
                ps.setDate(2, Date.valueOf(from));
                ps.setDate(3, to == null ? null : Date.valueOf(to));
                ps.executeUpdate();
            }
            Audit.change("PERSON_HELD", sheet, Audit.user(ctx), "name=" + name, "from=" + from);
            ctx.json(person(c, sheet, personId));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/flag — body {@code {"reason": ..., "until": ...}}: a
     * steward flags the person with a reason until a date (blank: the sheet's today), replacing any
     * flag before. While the sheet's today is on or before that date the flag is in force: the row
     * shows its reason and only a steward may open the person's claims. Anyone but a steward is
     * refused (409), a blank reason or a date not YYYY-MM-DD (400); a refusal writes nothing.
     */
    public static void flag(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        FlagRequest body = ctx.bodyAsClass(FlagRequest.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        String rawUntil = body == null || body.until() == null ? "" : body.until().trim();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            String name = nameOf(c, sheet, personId);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ConflictResponse("Only a steward can flag a person.");
            }
            if (reason.isEmpty()) {
                throw new BadRequestResponse("Enter the reason for the flag.");
            }
            LocalDate until = rawUntil.isEmpty() ? SheetController.today(c, sheet)
                    : parseDate(rawUntil, "Enter the flag's until-date as YYYY-MM-DD.");
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET flag_reason = ?, flag_until = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, reason);
                ps.setDate(2, Date.valueOf(until));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Audit.change("PERSON_FLAGGED", sheet, user, "name=" + name, "reason=" + reason, "until=" + until);
            ctx.json(person(c, sheet, personId));
        }
    }

    /** The reason of the person's flag while it is in force on the sheet's today; null when none is. */
    static String flagInForce(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.flag_reason FROM person p JOIN sheet s ON s.id = p.sheet_id"
                        + " WHERE p.id = ? AND p.sheet_id = ? AND p.flag_until IS NOT NULL AND p.flag_until >= s.today")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public record FlagRequest(String reason, String until) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/approver — body {@code {"user": ...}} names the user who
     * may approve or reject the person's PENDING claims as a steward may (the opener and the last
     * editor still may not approve their own); blank clears it.
     */
    public static void setApprover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        ApproverRequest body = ctx.bodyAsClass(ApproverRequest.class);
        String approver = body == null || body.user() == null ? "" : body.user().trim();
        if (approver.length() > 100) {
            throw new BadRequestResponse("An approver's user name is at most 100 characters.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            String name = nameOf(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET approver = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, approver.isEmpty() ? null : approver);
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.change("APPROVER_SET", sheet, Audit.user(ctx), "name=" + name, "user=" + approver);
            ctx.json(person(c, sheet, personId));
        }
    }

    /** The user named as the person's approver; null when none is. */
    static String approverOf(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT approver FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public record ApproverRequest(String user) {
    }

    private static LocalDate parseDate(String raw, String message) {
        try {
            return LocalDate.parse(raw);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse(message);
        }
    }

    /** Each person's holds on the sheet, by person id, in the order they were added. */
    static Map<Long, List<Hold>> holdsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Hold>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.person_id, h.from_date, h.to_date FROM person_hold h JOIN person p ON p.id = h.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY h.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date to = rs.getDate(3);
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Hold(
                            rs.getDate(2).toLocalDate().toString(), to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** The person's holds. */
    static List<Hold> holdsOf(Connection c, String sheet, long personId) throws SQLException {
        return holdsBySheet(c, sheet).getOrDefault(personId, List.of());
    }

    /** A hold covering every date: what retirement is to the totals once its date is reached. */
    static final Hold RETIRED = new Hold("0000-01-01", null);

    /**
     * The holds that take claims out of the live totals, by person id: each person's holds, and for
     * a person whose retirement date the sheet's today has reached, a hold covering every date.
     */
    static Map<Long, List<Hold>> countingHoldsBySheet(Connection c, String sheet, LocalDate today) throws SQLException {
        Map<Long, List<Hold>> out = holdsBySheet(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL AND retired_from <= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(RETIRED);
                }
            }
        }
        return out;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons — body {@code {"patronId": ...}} names another
     * person on the sheet as the person's patron. Refused when it is the person themselves (400) or
     * already one of their patrons (409).
     */
    public static void addPatron(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PatronRequest body = ctx.bodyAsClass(PatronRequest.class);
        if (body == null || body.patronId() == null) {
            throw new BadRequestResponse("Choose a patron.");
        }
        long patronId = body.patronId();
        if (patronId == personId) {
            throw new BadRequestResponse("A person cannot be their own patron.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            String name = nameOf(c, sheet, personId);
            String patron = nameOf(c, sheet, patronId);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (person_id, patron_id) VALUES (?, ?)")) {
                ps.setLong(1, personId);
                ps.setLong(2, patronId);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictResponse(patron + " is already a patron of " + name + ".");
                }
                throw e;
            }
            Audit.change("PATRON_ADDED", sheet, Audit.user(ctx), "name=" + name, "patron=" + patron);
            ctx.json(person(c, sheet, personId));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/watch — the signed-in user starts watching the person,
     * or stops when they already watch them. Each user's watching is their own.
     */
    public static void watch(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String user = Audit.user(ctx);
        if (user.isEmpty()) {
            throw new BadRequestResponse("Sign in to watch a person.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            String name = nameOf(c, sheet, personId);
            int removed;
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM person_watch WHERE person_id = ? AND user_name = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, user);
                removed = ps.executeUpdate();
            }
            if (removed == 0) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_watch (person_id, user_name) VALUES (?, ?)")) {
                    ps.setLong(1, personId);
                    ps.setString(2, user);
                    ps.executeUpdate();
                }
            }
            Audit.change(removed == 0 ? "PERSON_WATCHED" : "PERSON_UNWATCHED", sheet, user, "name=" + name);
            ctx.json(person(c, sheet, personId));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/aliases — body {@code {"alias": ...}} gives the person
     * another name they are found by (stored trimmed). An alias shares the names' uniqueness: it must
     * not equal, without regard to case, any name or alias on the sheet.
     */
    public static void addAlias(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        AliasRequest body = ctx.bodyAsClass(AliasRequest.class);
        String alias = body == null || body.alias() == null ? "" : body.alias().trim();
        if (alias.isEmpty()) {
            throw new BadRequestResponse("Enter an alias.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            String name = nameOf(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, sheet);
                ps.setString(2, alias);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse(ALIAS_TAKEN);
                    }
                }
            }
            refuseIfAlias(c, sheet, alias);
            refuseIfUsedInTree(sheet, alias);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setString(3, alias);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse(ALIAS_TAKEN);
                    }
                    throw e;
                }
            }
            Audit.change("PERSON_ALIAS_ADDED", sheet, Audit.user(ctx), "name=" + name, "alias=" + alias);
            ctx.json(person(c, sheet, personId));
        }
    }

    private static final String ALIAS_TAKEN = "That name is already in use on this sheet.";

    /**
     * POST /api/sheets/{id}/people/{personId}/merge — body {@code {"intoId": n}} merges the person
     * into another on the sheet. Only a steward may merge (403); merging a person into themselves,
     * or when either is retired, is refused (409). The merged person's claims move to the other,
     * numbers and dates kept, listed after the other's claims in the order they were listed, each
     * keeping any figure a statement bound it to; the other's statement count becomes their own plus
     * the merged person's, their last statement staying theirs (or, having none, the merged person's); their name and aliases become the other's aliases; their patrons
     * are added to the other's (not the other themselves, no repeats); anyone naming them as patron
     * names the other instead (no repeats); their pool memberships move to the other (shares added
     * when the other is already a member) and their closed periods' totals are added to the other's.
     * Their holds, grades, watchers and contact are dropped, and they leave the sheet.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String user = Audit.user(ctx);
        MergeRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(MergeRequest.class);
        if (body == null || body.intoId() == null) {
            throw new BadRequestResponse("Choose the person to merge into.");
        }
        long intoId = body.intoId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can merge people.");
                }
                lockedName(c, sheet, personId);
                MergeController.Kept kept = MergeController.keep(c, personId);
                String[] names = mergeRows(c, sheet, personId, intoId);
                String from = names[0];
                String into = names[1];
                MergeController.record(c, sheet, personId, intoId, from, user, kept);
                Person out = person(c, sheet, intoId);
                c.commit();
                Audit.change("PERSON_MERGED", sheet, user, "from=" + from, "into=" + into);
                ctx.json(out);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * Merges the person into the other on the sheet, as {@link #merge} describes, in the caller's
     * transaction; refuses (409) merging a person into themselves or when either is retired.
     * Returns the merged person's name and the other's.
     */
    static String[] mergeRows(Connection c, String sheet, long personId, long intoId) throws SQLException {
        return mergeRows(c, sheet, sheet, personId, intoId);
    }

    /**
     * As {@link #mergeRows(Connection, String, long, long)}, the person (on {@code fromSheet}) merged
     * into the other on {@code sheet}: a transfer merges the arriving person this way.
     */
    static String[] mergeRows(Connection c, String fromSheet, String sheet, long personId, long intoId)
            throws SQLException {
        String from = lockedName(c, fromSheet, personId);
        String into = lockedName(c, sheet, intoId);
        if (personId == intoId) {
            throw new ConflictResponse("A person cannot be merged into themselves.");
        }
        if (isRetired(c, personId) || isRetired(c, intoId)) {
            throw new ConflictResponse("A retired person cannot be merged, nor merged into.");
        }
        // Claims: listed after the other's, in the order they were listed, keeping any figure a
        // statement bound them to.
        List<Long> claimIds = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE person_id = ? ORDER BY listed, id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claimIds.add(rs.getLong(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?,"
                        + " listed = NEXT VALUE FOR claim_listed_seq WHERE id = ?")) {
            for (long claimId : claimIds) {
                ps.setLong(1, intoId);
                ps.setLong(2, claimId);
                ps.executeUpdate();
            }
        }
        // Name and aliases become the other's aliases.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_alias SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setString(3, from);
            ps.executeUpdate();
        }
        // Patrons: the merged person's are added to the other's.
        List<Long> patrons = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT patron_id FROM person_patron WHERE person_id = ? ORDER BY seq")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    patrons.add(rs.getLong(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_patron WHERE person_id = ?")) {
            ps.setLong(1, personId);
            ps.executeUpdate();
        }
        for (long patronId : patrons) {
            if (patronId != intoId) {
                addPatronOnce(c, intoId, patronId);
            }
        }
        // Anyone naming the merged person as patron names the other instead.
        List<Long> naming = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id FROM person_patron WHERE patron_id = ? ORDER BY seq")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    naming.add(rs.getLong(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_patron WHERE patron_id = ?")) {
            ps.setLong(1, personId);
            ps.executeUpdate();
        }
        for (long namer : naming) {
            if (namer != intoId) {
                addPatronOnce(c, namer, intoId);
            }
        }
        // Pool memberships move; shares are added where the other is already a member.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE pool_member m SET share = share + (SELECT x.share FROM pool_member x"
                        + " WHERE x.pool_id = m.pool_id AND x.person_id = ?)"
                        + " WHERE m.person_id = ? AND EXISTS (SELECT 1 FROM pool_member x"
                        + " WHERE x.pool_id = m.pool_id AND x.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.setLong(3, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM pool_member m WHERE m.person_id = ? AND EXISTS (SELECT 1 FROM pool_member x"
                        + " WHERE x.pool_id = m.pool_id AND x.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE pool_member SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        // Crews follow: the other leads the crews the merged person led, and takes their memberships,
        // except where the other is already in the crew or leads it.
        try (PreparedStatement ps = c.prepareStatement("UPDATE crew SET lead_id = ? WHERE lead_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM crew_member m WHERE (m.person_id = ? OR m.person_id = ?)"
                        + " AND EXISTS (SELECT 1 FROM crew k WHERE k.id = m.crew_id AND k.lead_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM crew_member m WHERE m.person_id = ? AND EXISTS (SELECT 1 FROM crew_member x"
                        + " WHERE x.crew_id = m.crew_id AND x.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE crew_member SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        // Closed periods' totals follow the claims.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_total t SET total = total + (SELECT x.total FROM period_person_total x"
                        + " WHERE x.period_id = t.period_id AND x.person_id = ?),"
                        + " carried = carried + (SELECT x.carried FROM period_person_total x"
                        + " WHERE x.period_id = t.period_id AND x.person_id = ?)"
                        + " WHERE t.person_id = ? AND EXISTS (SELECT 1 FROM period_person_total x"
                        + " WHERE x.period_id = t.period_id AND x.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.setLong(4, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM period_person_total t WHERE t.person_id = ? AND EXISTS (SELECT 1 FROM"
                        + " period_person_total x WHERE x.period_id = t.period_id AND x.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_total SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        // Opening balances follow the claims.
        try (PreparedStatement ps = c.prepareStatement("UPDATE period_opening SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        mergeStatements(c, personId, intoId);
        // Shares held follow the person, except on a claim that is now the other's own or that the
        // other already holds a share of.
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM claim_share s WHERE s.person_id = ? AND (EXISTS (SELECT 1 FROM claim k"
                        + " WHERE k.id = s.claim_id AND k.person_id = ?) OR EXISTS (SELECT 1 FROM claim_share x"
                        + " WHERE x.claim_id = s.claim_id AND x.person_id = ?))")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim_share SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM claim_share s WHERE EXISTS (SELECT 1 FROM claim k WHERE k.id = s.claim_id AND k.person_id = s.person_id)")) {
            ps.executeUpdate();
        }
        // Dropped with the person.
        for (String table : List.of("person_statement", "person_hold", "person_retirement", "person_watch", "person_grade", "person_terms",
                "person_snapshot_line")) {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + table + " WHERE person_id = ?")) {
                ps.setLong(1, personId);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, fromSheet);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET version = version + 1 WHERE id = ?")) {
            ps.setLong(1, intoId);
            ps.executeUpdate();
        }
        return new String[] {from, into};
    }

    /**
     * The merged person's statements join the other's: the other's count becomes their own plus the
     * merged person's, the merged person's statements taking the earlier places in the history so the
     * other's last statement stays theirs (or, having none, becomes the merged person's).
     */
    private static void mergeStatements(Connection c, long personId, long intoId) throws SQLException {
        int moved;
        String movedTotal;
        Date movedDate;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT statement_count, stated_total, statement_date FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                moved = rs.getInt(1);
                movedTotal = rs.getString(2);
                movedDate = rs.getDate(3);
            }
        }
        if (moved == 0) {
            return;
        }
        // Shift the other's history up (highest first, so no key clashes), then take the merged
        // person's statements into the places freed.
        List<Integer> seqs = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT seq FROM person_statement WHERE person_id = ? ORDER BY seq DESC")) {
            ps.setLong(1, intoId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    seqs.add(rs.getInt(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_statement SET seq = ? WHERE person_id = ? AND seq = ?")) {
            for (int seq : seqs) {
                ps.setInt(1, seq + moved);
                ps.setLong(2, intoId);
                ps.setInt(3, seq);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_statement SET person_id = ? WHERE person_id = ? AND seq <= ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.setInt(3, moved);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET statement_count = statement_count + ?,"
                        + " stated_total = CASE WHEN statement_count = 0 THEN ? ELSE stated_total END,"
                        + " statement_date = CASE WHEN statement_count = 0 THEN ? ELSE statement_date END"
                        + " WHERE id = ?")) {
            ps.setInt(1, moved);
            ps.setString(2, movedTotal);
            ps.setDate(3, movedDate);
            ps.setLong(4, intoId);
            ps.executeUpdate();
        }
    }

    /** Names the patron as the person's, unless already named. */
    private static void addPatronOnce(Connection c, long personId, long patronId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_patron (person_id, patron_id) SELECT ?, ? FROM DUAL WHERE NOT EXISTS"
                        + " (SELECT 1 FROM person_patron WHERE person_id = ? AND patron_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, patronId);
            ps.setLong(3, personId);
            ps.setLong(4, patronId);
            ps.executeUpdate();
        }
    }

    private static String lockedName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }

    private static boolean isRetired(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT retired_from FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null;
            }
        }
    }

    public record MergeRequest(Long intoId) {
    }

    private static final String TREE_TAKEN = "That name is already in use on a sheet of this sheet's tree.";

    /**
     * The other sheets of the sheet's tree, as they are now: its ancestors (its parent, the parent's
     * parent and so on) and its descendants (the sheets naming it as parent, theirs and so on).
     */
    static Set<String> treeOf(String sheet) throws SQLException {
        Set<String> out = new java.util.LinkedHashSet<>();
        try (Connection p = Database.primary().getConnection()) {
            for (String at = SettingsController.parent(p, sheet); at != null && !at.equals(sheet) && out.add(at);
                    at = SettingsController.parent(p, at)) {
                // walks up
            }
            Set<String> seen = new java.util.HashSet<>(out);
            seen.add(sheet);
            java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(List.of(sheet));
            try (PreparedStatement ps = p.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
                while (!queue.isEmpty()) {
                    ps.setString(1, queue.poll());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String child = rs.getString(1);
                            if (seen.add(child)) {
                                out.add(child);
                                queue.add(child);
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * The names and aliases (trimmed, lower-cased) used on the other sheets of the sheet's tree, as
     * they are now, leaving out those of {@code exceptPerson} (null: no one).
     */
    static Set<String> treeKeys(String sheet, Long exceptPerson) throws SQLException {
        Set<String> out = new java.util.HashSet<>();
        Set<String> tree = treeOf(sheet);
        if (tree.isEmpty()) {
            return out;
        }
        long except = exceptPerson == null ? -1 : exceptPerson;
        try (Connection p = Database.primary().getConnection();
                PreparedStatement ps = p.prepareStatement(
                        "SELECT name_key FROM person WHERE sheet_id = ? AND id <> ?"
                                + " UNION ALL SELECT alias_key FROM person_alias WHERE sheet_id = ? AND person_id <> ?")) {
            for (String other : tree) {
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

    /** The key a name or alias is compared by: trimmed, without regard to case. */
    static String key(String name) {
        return name.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** Refuses (409) a name or alias already used, as a name or alias, on another sheet of the sheet's tree. */
    static void refuseIfUsedInTree(String sheet, String name) throws SQLException {
        if (treeKeys(sheet, null).contains(key(name))) {
            throw new ConflictResponse(TREE_TAKEN);
        }
    }

    /** The person's aliases, in the order they were given. */
    private static List<String> aliasesOf(Connection c, long personId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT alias FROM person_alias WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** Refuses a name (trimmed) that equals, without regard to case, an alias on the sheet. */
    static void refuseIfAlias(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(TRIM(?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(ALIAS_TAKEN);
                }
            }
        }
    }

    /**
     * The id and name of the person on the sheet named by the text (trimmed), matched as names
     * are, by their name or else one of their aliases; null when no one is.
     */
    static Object[] findByNameOrAlias(Connection c, String sheet, String text) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?))"
                        + " UNION ALL SELECT p.id, p.name FROM person_alias a JOIN person p ON p.id = a.person_id"
                        + " WHERE a.sheet_id = ? AND a.alias_key = LOWER(TRIM(?))")) {
            ps.setString(1, sheet);
            ps.setString(2, text);
            ps.setString(3, sheet);
            ps.setString(4, text);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Object[] {rs.getLong(1), rs.getString(2)} : null;
            }
        }
    }

    /** Each person's aliases on the sheet, by person id, sorted as names are compared. */
    private static Map<Long, List<String>> aliasesBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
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

    /** The users watching the person, in the order they started watching. */
    static List<String> watchersOf(Connection c, long personId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE person_id = ? ORDER BY seq")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /**
     * Records that a watched person's claim was settled, approved or re-settled: one NOTIFY line per
     * watching user, in the order they started watching.
     */
    static void notifyWatchers(Connection c, String sheet, String user, long personId, String name, String number)
            throws SQLException {
        for (String watcher : watchersOf(c, personId)) {
            Audit.change("NOTIFY", sheet, user, "user=" + watcher, "person=" + name, "number=" + number);
        }
    }

    /** Each person's watchers on the sheet, by person id, in the order they started watching. */
    private static Map<Long, List<String>> watchersBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT w.person_id, w.user_name FROM person_watch w JOIN person p ON p.id = w.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY w.seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return out;
    }

    private static String nameOf(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** Refuses a claim of the person dated after the date they are retired from, or after the from and
     *  before the to of one of their past retirements. */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Date retired = rs.getDate(1);
                    if (retired != null && day.isAfter(retired.toLocalDate())) {
                        throw new ConflictResponse("This person is retired from " + retired.toLocalDate()
                                + "; a claim cannot be dated after that.");
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_retirement WHERE person_id = ? AND from_date < ? AND to_date > ?"
                        + " ORDER BY id")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(day));
            ps.setDate(3, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("This person was retired from " + rs.getDate(1).toLocalDate() + " to "
                            + rs.getDate(2).toLocalDate() + "; a claim cannot be dated between those days.");
                }
            }
        }
    }

    private static final String COLUMNS =
            "SELECT id, name, grade, version, statement_count, stated_total, statement_date, retired_from, "
                    + termsOnSql("(SELECT s.today FROM sheet s WHERE s.id = p.sheet_id)")
                    + ", contact, origin_sheet, tags,"
                    + " CASE WHEN flag_until >= (SELECT s.today FROM sheet s WHERE s.id = p.sheet_id) THEN flag_reason END,"
                    + " approver, retired_on"
                    + " FROM person p";

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsBySheet(c, sheet);
        Map<Long, List<Long>> patrons = patronsBySheet(c, sheet);
        Map<Long, List<DatedGrade>> grades = gradesBySheet(c, sheet);
        Map<Long, List<Hold>> holds = holdsBySheet(c, sheet);
        Map<Long, List<String>> watchers = watchersBySheet(c, sheet);
        Map<Long, List<String>> aliases = aliasesBySheet(c, sheet);
        Map<Long, List<Retirement>> retirements = retirementsBySheet(c, sheet);
        Map<Long, List<String>> snapshotLines = snapshotLinesBySheet(c, sheet);
        Map<Long, List<String>> statementLines = statementLinesBySheet(c, sheet);
        Set<String> treeKeys = treeKeys(sheet, null);
        try (PreparedStatement ps = c.prepareStatement(COLUMNS + " WHERE sheet_id = ? ORDER BY COALESCE(list_pos, id)")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(person(rs, claims, patrons, grades, holds, watchers, aliases, retirements, snapshotLines, statementLines, treeKeys));
                }
            }
        }
        return out;
    }

    static Person person(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(COLUMNS + " WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return person(rs, ClaimController.claimsBySheet(c, sheet), patronsBySheet(c, sheet), gradesBySheet(c, sheet), holdsBySheet(c, sheet), watchersBySheet(c, sheet), aliasesBySheet(c, sheet), retirementsBySheet(c, sheet), snapshotLinesBySheet(c, sheet), statementLinesBySheet(c, sheet), treeKeys(sheet, null));
            }
        }
    }

    /** Each person's patrons on the sheet, by person id: the patrons' ids in the order they were named. */
    private static Map<Long, List<Long>> patronsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pp.person_id, pp.patron_id FROM person_patron pp JOIN person p ON p.id = pp.person_id"
                        + " WHERE p.sheet_id = ? ORDER BY pp.seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return out;
    }

    private static Person person(ResultSet rs, Map<Long, List<ClaimController.Claim>> claims,
            Map<Long, List<Long>> patrons, Map<Long, List<DatedGrade>> grades, Map<Long, List<Hold>> holds,
            Map<Long, List<String>> watchers, Map<Long, List<String>> aliases,
            Map<Long, List<Retirement>> retirements, Map<Long, List<String>> snapshotLines,
            Map<Long, List<String>> statementLines, Set<String> treeKeys)
            throws SQLException {
        long id = rs.getLong(1);
        Date date = rs.getDate(7);
        Date retired = rs.getDate(8);
        Date retiredOn = rs.getDate(15);
        int t = rs.getInt(9);
        Integer terms = rs.wasNull() ? null : t;
        return new Person(id, rs.getString(2), rs.getString(3), rs.getInt(4), claims.getOrDefault(id, List.of()),
                rs.getInt(5), rs.getString(6), date == null ? null : date.toLocalDate().toString(),
                retired == null ? null : retired.toLocalDate().toString(), !holds.getOrDefault(id, List.of()).isEmpty(),
                holds.getOrDefault(id, List.of()), patrons.getOrDefault(id, List.of()), grades.getOrDefault(id, List.of()),
                watchers.getOrDefault(id, List.of()), terms, rs.getString(10),
                aliases.getOrDefault(id, List.of()),
                treeKeys.contains(key(rs.getString(2)))
                        || aliases.getOrDefault(id, List.of()).stream().anyMatch(a -> treeKeys.contains(key(a))),
                rs.getString(11), retirements.getOrDefault(id, List.of()), ClaimController.tagList(rs.getString(12)),
                snapshotLines.getOrDefault(id, List.of()), statementLines.getOrDefault(id, List.of()),
                rs.getString(13), rs.getString(14), retiredOn == null ? null : retiredOn.toLocalDate().toString());
    }

    /** {@code tags}: as typed (comma separated); once checked, as stored (sorted, comma separated; null: none). */
    public record PersonRequest(String name, String grade, Integer version, String gradeFrom, String terms,
            String contact, String tags, String termsFrom) {
    }

    /** A grade recorded for the person from a date. */
    public record DatedGrade(String grade, String from) {
    }

    public record RetireRequest(String date) {
    }

    /** A past retirement: from the date the person was retired from to the day they were unretired. */
    public record Retirement(String from, String to) {
    }

    public record HoldRequest(String from, String to) {
    }

    /** A hold: from its from-date to its to-date, both inclusive; {@code to} null: open-ended. */
    public record Hold(String from, String to) {
        /** Whether the date (YYYY-MM-DD) falls within the hold. */
        boolean covers(String date) {
            return from.compareTo(date) <= 0 && (to == null || date.compareTo(to) <= 0);
        }
    }

    public record PatronRequest(Long patronId) {
    }

    /**
     * {@code statedTotal} and {@code statementDate} are the last statement's; null before the first.
     * {@code retiredFrom} is the date the person is retired from; null while they are not retired.
     * {@code held}: whether the person has any hold; {@code holds} their holds, in the order they were
     * added. Their OPEN and PENDING claims dated within a hold and not bound by a statement count in no total.
     * {@code patrons}: the ids of the other people on the sheet the person has named as patrons.
     * {@code grade} is the first grade the person was given, in force from the beginning of time;
     * {@code grades} the grades recorded since, each in force from its from-date, in from-date order.
     * {@code watchers}: the users watching the person, in the order they started watching.
     * {@code terms}: the person's own terms in days, used in place of their grade's and the sheet's
     * when a claim's due-by is fixed; null when they have none.
     * {@code contact}: the person's contact, trimmed and lower-cased, unique on the sheet; null when none.
     * {@code aliases}: the other names the person is found by, sorted as names are compared.
     * {@code clashing}: whether their name or an alias is used, as a name or alias, on another sheet
     * of the sheet's tree (its ancestors and descendants, as they are now).
     * {@code origin}: the sheet the person was transferred from; null when they were not transferred.
     * {@code retirements}: the person's past retirements, in the order they were unretired.
     * {@code tags}: the person's tags, sorted; empty for none. A claim counts for a tag in the tag
     * totals when it or its person carries the tag.
     * {@code snapshotLines}: one per SNAPSHOT written for the person, oldest first, as
     * "<the day being left> <due-total>".
     * {@code statementLines}: one per statement still standing (a cancelled one is gone), including
     * those a merge or transfer brought over, in the order taken, as "<statement date> <due-total>".
     * {@code flag}: the reason of the person's flag while it is in force on the sheet's today; null otherwise.
     * {@code retiredOn}: the sheet's today the retirement was recorded on; null while not retired (or not recorded).
     * {@code approver}: the user who may approve or reject the person's PENDING claims as a steward may; null for none.
     */
    public record Person(long id, String name, String grade, int version, List<ClaimController.Claim> claims,
            int statementCount, String statedTotal, String statementDate, String retiredFrom, boolean held,
            List<Hold> holds, List<Long> patrons, List<DatedGrade> grades, List<String> watchers,
            Integer terms, String contact, List<String> aliases, boolean clashing, String origin,
            List<Retirement> retirements, List<String> tags, List<String> snapshotLines,
            List<String> statementLines, String flag, String approver, String retiredOn) {
    }

    public record AliasRequest(String alias) {
    }
}
