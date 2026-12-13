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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The people kept on a sheet: each has a name and a dated grade (A, B or C). The grade in force on a
 * date is the one recorded with the latest from-date on or before it; the first grade a person was
 * given applies from the beginning of time.
 */
public final class PersonController {

    /** A grade has the form of one; whether it is one of the sheet's grades is checked against the store. */
    private static final java.util.function.Predicate<String> IS_GRADE = GradeController::isCode;

    private PersonController() {
    }

    /** How people are ordered in the sheet's list: by their place, which a move swaps. */
    static final String LIST_ORDER = "list_pos, id";

    /** The place after every person on the sheet given as the statement's last parameter. */
    private static final String NEXT_POS = "(SELECT COALESCE(MAX(p.list_pos), 0) + 1 FROM person p WHERE p.sheet_id = ?)";

    /** GET /api/sheets/{id}/people — every person on the sheet, in list order. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT " + COLUMNS + " FROM person WHERE sheet_id = ? ORDER BY " + LIST_ORDER)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(person(rs));
                }
            }
            Map<Long, List<Long>> patrons = patronsOn(c, sheet);
            Map<Long, List<String>> aliases = aliasesOn(c, sheet, null);
            Map<Long, List<Dated>> grades = gradesOn(c, sheet);
            Map<Long, List<Map<String, Object>>> holds = holdsOn(c, sheet, null);
            Map<Long, List<Map<String, Object>>> retirements = retirementsOn(c, sheet, null);
            Map<Long, List<String>> snapshots = Rollup.snapshotLines(c, sheet, null);
            Map<Long, List<String>> statements = statementLines(c, sheet, null);
            LocalDate today = SheetController.today(c, sheet);
            Set<Long> watched = watchedBy(c, sheet, text(ctx.queryParam("user")));
            Set<String> tree = treeNames(c, sheet);
            for (Map<String, Object> p : people) {
                p.put("watched", watched.contains((Long) p.get("id")));
                p.put("holds", holds.getOrDefault((Long) p.get("id"), List.of()));
                p.put("retirements", retirements.getOrDefault((Long) p.get("id"), List.of()));
                p.put("patrons", patrons.getOrDefault((Long) p.get("id"), List.of()));
                p.put("aliases", aliases.getOrDefault((Long) p.get("id"), List.of()));
                p.put("clashing", clashes(tree, p));
                p.put("snapshots", snapshots.getOrDefault((Long) p.get("id"), List.of()));
                p.put("statements", statements.getOrDefault((Long) p.get("id"), List.of()));
                putGrades(p, grades.getOrDefault((Long) p.get("id"), List.of()), today);
            }
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people {name, grade} — adds a person, with the grade from the beginning of time. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        Fields f = fields(ctx);
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Map<String, Object> person = insert(c, sheet, user, f.name, f.grade, f.terms, f.contact);
            String tags = ClaimController.tags(ctx.bodyAsClass(Map.class));
            if (tags != null) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE person SET tags = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, tags);
                    ps.setLong(2, (Long) person.get("id"));
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                ClaimController.useTags(c, sheet, tags);
                person.put("tags", List.of(tags.split(",")));
            }
            Rollup.audit(c, sheet, user, before);
            c.commit();
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/import {text} — lines of {@code name,grade,terms,contact} (the last
     * two may be absent or blank). Every line is checked by the person form's rules, and a name or
     * contact given twice in the paste is refused, before anything is written; then, in order, a line
     * whose name matches a person on the sheet (by name or alias) updates them as the form would, and
     * any other line adds a person as the form adds them. One bad line refuses the whole paste.
     * Answers {added, updated}.
     */
    public static void importPeople(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        Object pastedValue = ctx.bodyAsClass(Map.class).get("text");
        String pasted = pastedValue == null ? "" : pastedValue.toString();
        List<Fields> lines = new ArrayList<>();
        java.util.Set<String> names = new java.util.HashSet<>();
        java.util.Set<String> contacts = new java.util.HashSet<>();
        int n = 0;
        for (String l : pasted.split("\\r?\\n|\\r")) {
            n++;
            if (l.isBlank()) {
                continue;
            }
            String[] parts = l.split(",", 4);
            if (parts.length < 2) {
                throw new BadRequestResponse("Line " + n + ": give name,grade,terms,contact");
            }
            Map<String, Object> input = new HashMap<>();
            input.put("name", parts[0]);
            // A blank grade is the sheet's default grade for a person added, and keeps a matched person's.
            boolean blankGrade = parts[1].isBlank();
            input.put("grade", blankGrade ? "A" : parts[1]);
            input.put("terms", parts.length > 2 ? parts[2] : "");
            input.put("contact", parts.length > 3 ? parts[3] : "");
            Fields f;
            try {
                f = fields(input);
                if (blankGrade) {
                    f = new Fields(f.name(), null, f.terms(), f.contact());
                }
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("Line " + n + ": " + e.getMessage());
            }
            if (!names.add(f.name().toLowerCase(java.util.Locale.ROOT))) {
                throw new BadRequestResponse("Line " + n + ": the name " + f.name() + " is given twice");
            }
            if (f.contact() != null && !contacts.add(f.contact())) {
                throw new BadRequestResponse("Line " + n + ": the contact " + f.contact() + " is given twice");
            }
            lines.add(f);
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Audit.hold();
            try {
                // Each line is matched against the sheet as it stands before the import.
                List<Long> matches = new ArrayList<>();
                java.util.Set<Long> matched = new java.util.HashSet<>();
                n = 0;
                for (Fields f : lines) {
                    n++;
                    Map<String, Object> existing = findByName(c, sheet, f.name());
                    Long id = existing == null ? null : (Long) existing.get("id");
                    if (id != null && !matched.add(id)) {
                        throw new BadRequestResponse("Line " + n + ": " + existing.get("name") + " is given twice");
                    }
                    matches.add(id);
                }
                int added = 0;
                int updated = 0;
                for (int i = 0; i < lines.size(); i++) {
                    Fields f = lines.get(i);
                    Long id = matches.get(i);
                    Rollup.Snapshot before = Rollup.before(c, sheet);
                    if (id == null) {
                        String grade = f.grade() != null ? f.grade() : SettingsController.defaultGrade(c, sheet);
                        insert(c, sheet, user, f.name(), grade, f.terms(), f.contact());
                        added++;
                    } else {
                        importUpdate(c, sheet, user, id, f);
                        updated++;
                    }
                    Rollup.audit(c, sheet, user, before);
                }
                c.commit();
                Audit.release();
                ctx.json(Map.of("added", added, "updated", updated));
            } catch (RuntimeException | SQLException e) {
                Audit.discard();
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Updates a matched person from an import line inside the caller's transaction, as the person
     * form saves them: the name is kept, the grade is recorded from the sheet's today when it differs
     * from the one in force, and the terms and contact are set only when the line gives them. Writes
     * PERSON_EDITED as the form does (the caller follows it with the rollup).
     */
    private static void importUpdate(Connection c, String sheet, String user, long personId, Fields f)
            throws SQLException {
        Map<String, Object> current = find(c, sheet, personId);
        Integer terms = f.terms() != null ? f.terms() : termsOf(c, personId);
        String contact = f.contact() != null ? f.contact() : (String) current.get("contact");
        @SuppressWarnings("unchecked")
        List<String> ownAliases = (List<String>) current.get("aliases");
        for (String alias : ownAliases) {
            requireNotInTree(c, sheet, alias, personId);
        }
        requireUniqueContact(c, sheet, contact, personId);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET terms = ?, contact = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setObject(1, terms, java.sql.Types.INTEGER);
            ps.setString(2, contact);
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            try {
                ps.executeUpdate();
            } catch (SQLException e) {
                throw failure(e, "Could not save the person");
            }
        }
        if (f.grade() != null && !f.grade().equals(current.get("grade"))) {
            recordGrade(c, sheet, personId, SheetController.today(c, sheet), f.grade());
        }
        Map<String, Object> saved = find(c, sheet, personId);
        List<String> fields = new ArrayList<>(List.of("name=" + current.get("name"), "grade=" + saved.get("grade")));
        if (f.terms() != null && !java.util.Objects.equals(f.terms(), current.get("terms"))) {
            Object termsNow = saved.get("terms");
            fields.add("terms=" + (termsNow == null ? "" : termsNow));
        }
        if (!java.util.Objects.equals(contact, current.get("contact"))) {
            fields.add("contact=" + (contact == null ? "" : contact));
        }
        Audit.change("PERSON_EDITED", sheet, user, fields.toArray(String[]::new));
    }

    /**
     * Adds a person inside the caller's transaction and writes its PERSON_ADDED line (the caller
     * follows it with the rollup); refuses a name already in use on the sheet.
     */
    static Map<String, Object> insert(Connection c, String sheet, String user, String name, String grade)
            throws SQLException {
        return insert(c, sheet, user, name, grade, null);
    }

    /** As {@link #insert(Connection, String, String, String, String)}, with the person's own terms (null: none). */
    static Map<String, Object> insert(Connection c, String sheet, String user, String name, String grade,
            Integer terms) throws SQLException {
        return insert(c, sheet, user, name, grade, terms, null);
    }

    /** As {@link #insert(Connection, String, String, String, String, Integer)}, with the person's contact (null: none). */
    static Map<String, Object> insert(Connection c, String sheet, String user, String name, String grade,
            Integer terms, String contact) throws SQLException {
        requireUniqueName(c, sheet, name, null);
        requireUniqueContact(c, sheet, contact, null);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, terms, contact, list_pos) VALUES (?, ?, ?, ?, " + NEXT_POS + ")",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setObject(3, terms, java.sql.Types.INTEGER);
            ps.setString(4, contact);
            ps.setString(5, sheet);
            try {
                ps.executeUpdate();
            } catch (SQLException e) {
                throw failure(e, "Load the sheet first");
            }
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            recordGrade(c, sheet, id, null, grade);
            // Written only once the change has been accepted; committed after the record is kept.
            List<String> fields = new ArrayList<>(List.of("name=" + name, "grade=" + grade));
            if (terms != null) {
                fields.add("terms=" + terms);
            }
            if (contact != null) {
                fields.add("contact=" + contact);
            }
            Audit.change("PERSON_ADDED", sheet, user, fields.toArray(String[]::new));
            Map<String, Object> p = person(id, name, 1, 0, null, null);
            p.put("terms", terms);
            p.put("contact", contact);
            putGrades(p, List.of(new Dated(null, grade)), SheetController.today(c, sheet));
            return p;
        }
    }

    /** The person on the sheet with this name, ignoring case and surrounding spaces; null if none. */
    static Map<String, Object> findByName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return withGrades(c, sheet, withPatrons(c, sheet, person(rs)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? find(c, sheet, rs.getLong(1)) : null;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId} {name, grade, gradeFrom, version} — edits a person. The
     * grade is recorded from the from-date (blank: the sheet's today), replacing one already recorded
     * from that date and keeping the others; a save that leaves the grade as it is in force today, with
     * the from-date blank, records nothing. PERSON_EDITED carries the grade in force on the sheet's
     * today after the save. The version is
     * the one the editor loaded; when someone else has saved the person since, the edit is refused
     * with 409 {error: "stale", person} carrying the person as stored now, and nothing is written.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        Fields f = fields(ctx);
        String fromText = text(ctx.bodyAsClass(Map.class).get("gradeFrom"));
        LocalDate gradeFrom;
        try {
            gradeFrom = fromText.isEmpty() ? null : LocalDate.parse(fromText);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("Type the from-date as yyyy-mm-dd");
        }
        String termsFromText = text(ctx.bodyAsClass(Map.class).get("termsFrom"));
        LocalDate termsFrom;
        try {
            termsFrom = termsFromText.isEmpty() ? null : LocalDate.parse(termsFromText);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("Type the terms from-date as yyyy-mm-dd");
        }
        int version = version(ctx);
        String tags = ClaimController.tags(ctx.bodyAsClass(Map.class));
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, terms = CASE WHEN CAST(? AS BOOLEAN) THEN CAST(? AS INT) ELSE terms END, contact = ?, tags = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
            ps.setString(1, f.name);
            ps.setObject(3, f.terms, java.sql.Types.INTEGER);
            ps.setString(4, f.contact);
            ps.setString(5, tags);
            ps.setLong(6, personId);
            ps.setString(7, sheet);
            ps.setInt(8, version);
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Map<String, Object> current = find(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("No such person");
            }
            if (((Integer) current.get("version")) != version) {
                c.rollback();
                stale(ctx, current);
                return;
            }
            // Undated terms are those from the beginning of time; they are written only when the save
            // changes the terms shown (those in force on the sheet's today).
            boolean termsChanged = !java.util.Objects.equals(f.terms, current.get("terms"));
            ps.setBoolean(2, termsFrom == null && termsChanged);
            requireUniqueName(c, sheet, f.name, personId);
            // A person who clashes with the tree is saved only once the save leaves them clashing nowhere.
            @SuppressWarnings("unchecked")
            List<String> ownAliases = (List<String>) current.get("aliases");
            for (String alias : ownAliases) {
                requireNotInTree(c, sheet, alias, personId);
            }
            requireUniqueContact(c, sheet, f.contact, personId);
            int updated;
            try {
                updated = ps.executeUpdate();
            } catch (SQLException e) {
                throw failure(e, "Could not save the person");
            }
            if (updated == 0) {
                // Saved by someone else between the read and the write.
                c.rollback();
                stale(ctx, find(c, sheet, personId));
                return;
            }
            ClaimController.useTags(c, sheet, tags);
            LocalDate today = SheetController.today(c, sheet);
            if (termsFrom != null) {
                recordTerms(c, sheet, personId, termsFrom, f.terms);
            }
            if (gradeFrom != null || !f.grade.equals(current.get("grade"))) {
                recordGrade(c, sheet, personId, gradeFrom == null ? today : gradeFrom, f.grade);
            }
            Map<String, Object> saved = find(c, sheet, personId);
            List<String> fields = new ArrayList<>(List.of("name=" + f.name, "grade=" + saved.get("grade")));
            Object termsNow = saved.get("terms");
            if (termsChanged || !java.util.Objects.equals(termsNow, current.get("terms"))) {
                fields.add("terms=" + (termsNow == null ? "" : termsNow));
            }
            if (!java.util.Objects.equals(f.contact, current.get("contact"))) {
                fields.add("contact=" + (f.contact == null ? "" : f.contact));
            }
            Audit.change("PERSON_EDITED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            c.commit();
            ctx.json(saved);
        }
    }

    /**
     * Gives one person the grade from the date inside the caller's transaction, as the person form
     * would: the version raised, the grade recorded, PERSON_EDITED and the rollup lines. Answers the
     * person as saved.
     */
    static Map<String, Object> gradeOne(Connection c, String sheet, String user, long personId,
            LocalDate from, String grade) throws SQLException {
        return gradeOne(c, sheet, user, personId, from, grade, true);
    }

    /**
     * As {@link #gradeOne(Connection, String, String, long, LocalDate, String)}; {@code always}: false
     * records the grade only when it differs from the person's current one, as the person form does
     * when no from-date is given.
     */
    private static Map<String, Object> gradeOne(Connection c, String sheet, String user, long personId,
            LocalDate from, String grade, boolean always) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Map<String, Object> current = find(c, sheet, personId);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
        if (always || !grade.equals(current.get("grade"))) {
            recordGrade(c, sheet, personId, from, grade);
        }
        Map<String, Object> saved = find(c, sheet, personId);
        Audit.change("PERSON_EDITED", sheet, user, "name=" + current.get("name"),
                "grade=" + saved.get("grade"));
        Rollup.audit(c, sheet, user, before);
        return saved;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/grade {grade} — the row's own grade select: gives the
     * person the grade from the sheet's today exactly as the person form would (the version raised,
     * PERSON_EDITED and the rollup lines). A bad grade or an unknown person is refused and nothing is
     * written; a viewer is refused before this runs. Answers the person as saved.
     */
    public static void inlineGrade(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        String grade = text(ctx.bodyAsClass(Map.class).get("grade"));
        if (!IS_GRADE.test(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (find(c, sheet, personId) == null) {
                    throw new NotFoundResponse("No such person");
                }
                Map<String, Object> saved = gradeOne(c, sheet, user, personId, SheetController.today(c, sheet), grade, false);
                c.commit();
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/grade {ids, grade, gradeFrom} — gives the selected people the grade
     * from the from-date (blank: the sheet's today) together. Each, in list order, is given it exactly
     * as the person form would (the grade recorded from the date, the version raised, PERSON_EDITED and
     * the rollup lines). An empty selection, an unknown person, a bad grade or a bad date refuses the
     * whole change before anything is written. Answers {graded}, the number of people changed.
     */
    public static void bulkGrade(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String grade = text(body.get("grade"));
        if (!IS_GRADE.test(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        String fromText = text(body.get("gradeFrom"));
        LocalDate gradeFrom;
        try {
            gradeFrom = fromText.isEmpty() ? null : LocalDate.parse(fromText);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("Type the from-date as yyyy-mm-dd");
        }
        java.util.TreeSet<Long> ids = new java.util.TreeSet<>();
        if (body.get("ids") instanceof List<?> list) {
            for (Object o : list) {
                try {
                    ids.add(o instanceof Number n ? n.longValue() : Long.parseLong(text(o)));
                } catch (NumberFormatException e) {
                    throw new BadRequestResponse("No such person");
                }
            }
        }
        if (ids.isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Everything is checked before the first line is written: a refusal changes nothing.
                for (long personId : ids) {
                    if (find(c, sheet, personId) == null) {
                        throw new NotFoundResponse("No such person");
                    }
                }
                // A viewer may change nothing: every selected person is refused, and nothing is written.
                if (SettingsController.isViewer(c, sheet, user)) {
                    c.rollback();
                    ctx.json(Map.of("graded", 0));
                    return;
                }
                LocalDate from = gradeFrom == null ? SheetController.today(c, sheet) : gradeFrom;
                // Each is given the grade in the order the people are listed.
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY " + LIST_ORDER)) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (ids.contains(rs.getLong(1))) {
                                ordered.add(rs.getLong(1));
                            }
                        }
                    }
                }
                // A retired grade cannot be chosen; a person already on it with no from-date keeps it.
                for (long personId : ordered) {
                    if (gradeFrom != null || !grade.equals(find(c, sheet, personId).get("grade"))) {
                        GradeController.refuseIfRetired(c, sheet, grade);
                    }
                }
                // As the person form: with no from-date, a person already on the grade records nothing.
                for (long personId : ordered) {
                    gradeOne(c, sheet, user, personId, from, grade, gradeFrom != null);
                }
                c.commit();
                ctx.json(Map.of("graded", ids.size()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement {asOf?} — takes the person's statement: records
     * their due-total, binds each of their claims that counts (OPEN, PENDING or SETTLED) to the figure it
     * has, and unbinds the others. With no as-of date it is taken now. With one (on or before the
     * sheet's today) it is taken as the sheet stood at the end of that date — every change made while
     * the sheet's today was on or before it counts, every later change does not (see {@link History}) —
     * and that date stands in for the sheet's today in every figure and is the statement's date. A
     * date after the sheet's today, or one before the person was added, is refused (409). Answers
     * {person, claims} with the person's claims newest first.
     */
    public static void statement(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        String asOfText = ctx.body().isBlank() ? "" : text(ctx.bodyAsClass(Map.class).get("asOf"));
        LocalDate asOf = asOfText.isEmpty() ? null : date(asOfText);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.Snapshot before = Rollup.before(c, sheet);
                String name;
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
                LocalDate today = SheetController.today(c, sheet);
                if (asOf != null && asOf.isAfter(today)) {
                    throw new ConflictResponse("A statement cannot be taken as of a date after the sheet's today",
                            Map.of("reason", "AFTER_TODAY"));
                }
                Stated stated = asOf == null ? statedNow(c, sheet, personId, today) : statedAsOf(c, sheet, personId, asOf);
                LocalDate date = asOf == null ? today : asOf;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET stated = ?, stated_due = ? WHERE id = ? AND sheet_id = ?")) {
                    for (Map.Entry<Long, BigDecimal> e : stated.bound().entrySet()) {
                        ps.setBoolean(1, true);
                        ps.setBigDecimal(2, e.getValue());
                        ps.setLong(3, e.getKey());
                        ps.setString(4, sheet);
                        ps.addBatch();
                    }
                    for (Long id : stated.unbound()) {
                        ps.setBoolean(1, false);
                        ps.setBigDecimal(2, null);
                        ps.setLong(3, id);
                        ps.setString(4, sheet);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET statement_count = statement_count + 1, stated_total = ?, statement_date = ? "
                                + "WHERE id = ? AND sheet_id = ?")) {
                    ps.setBigDecimal(1, stated.total());
                    ps.setDate(2, Date.valueOf(date));
                    ps.setLong(3, personId);
                    ps.setString(4, sheet);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO statement (person_id, seq, stated_total, statement_date) "
                                + "SELECT id, statement_count, ?, ? FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setBigDecimal(1, stated.total());
                    ps.setDate(2, Date.valueOf(date));
                    ps.setLong(3, personId);
                    ps.setString(4, sheet);
                    ps.executeUpdate();
                }
                Map<String, Object> person = find(c, sheet, personId);
                List<Map<String, Object>> claims = claimsOf(c, sheet, personId);
                List<String> fields = new ArrayList<>(List.of("name=" + name,
                        "due-total=" + (stated.total() == null ? "n/a" : stated.total().toPlainString()),
                        "claims=" + stated.counted()));
                if (asOf != null) {
                    fields.add("asof=" + asOf);
                }
                Audit.change("STATEMENT", sheet, user, fields.toArray(String[]::new));
                Rollup.audit(c, sheet, user, before);
                c.commit();
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("person", person);
                body.put("claims", claims);
                ctx.json(body);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * What a statement takes: the due-total (null when n/a, under the cap), how many claims it counted,
     * the figure each counted claim is bound to, and the person's other claims, which it unbinds.
     */
    private record Stated(BigDecimal total, int counted, Map<Long, BigDecimal> bound, List<Long> unbound) {
    }

    /** The person's statement taken now, from the claims and figures the store holds. */
    private static Stated statedNow(Connection c, String sheet, long personId, LocalDate today) throws SQLException {
        List<Dated> grades = gradesOf(c, personId);
        Map<Long, List<long[]>> shares = Rollup.shares(c, sheet);
        List<Rollup.Rate> rates = Rollup.rates(c, sheet);
        java.util.Set<Long> onSheet = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    onSheet.add(rs.getLong(1));
                }
            }
        }
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        boolean anyFixed = false;
        int counted = 0;
        ClaimController.Late late = ClaimController.Late.of(c, sheet);
        // The cap is the one in force on the date of the person's latest claim that counts.
        LocalDate latest = null;
        Map<Long, BigDecimal> bound = new LinkedHashMap<>();
        List<Long> unbound = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.amount, cl.claim_date, cl.status, cl.due, cl.stated, cl.stated_due, "
                        + ClaimController.ROUND_DATE + ", cl.due_by, " + Rollup.COUNTS + ", cl.waived FROM claim cl "
                        + "WHERE cl.person_id = ? AND cl.sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    String status = rs.getString(4);
                    // A claim that counts in no total (one dated within a hold, say) is not bound.
                    if (!rs.getBoolean(10)) {
                        unbound.add(id);
                        continue;
                    }
                    BigDecimal due = rs.getBigDecimal(5);
                    boolean stated = rs.getBoolean(6);
                    String grade = gradeOn(grades, rs.getDate(3).toLocalDate());
                    BigDecimal figure = due != null ? due
                            : stated ? rs.getBigDecimal(7)
                            : ClaimController.liveDue(c, sheet, grade, rs.getBigDecimal(2),
                                    rs.getDate(3).toLocalDate(), rs.getDate(8).toLocalDate(), id);
                    // A claim dated under another grade than today's keeps its live figure too.
                    boolean otherGrade = !java.util.Objects.equals(grade, gradeOn(grades, today));
                    // So does one dated on or before today under a rate that has since ended.
                    boolean past = !rs.getDate(3).toLocalDate().isAfter(today);
                    anyFixed |= figure != null && (due != null || stated || otherGrade || past);
                    counted++;
                    if (latest == null || rs.getDate(3).toLocalDate().isAfter(latest)) {
                        latest = rs.getDate(3).toLocalDate();
                    }
                    // The statement binds the due as shown, late charge and floor included (a figure
                    // already bound stays as it is).
                    BigDecimal shown = due != null ? due
                            : stated ? figure
                            : ClaimController.dueOf(figure, rs.getBigDecimal(2), ClaimController.lateStatus(status, rs.getBoolean(11)), rs.getDate(3).toLocalDate(),
                                    late.lateFrom(grade, rs.getDate(3).toLocalDate(), rs.getDate(9).toLocalDate()),
                                    rs.getDate(8).toLocalDate(), late);
                    bound.put(id, shown);
                    if (shown != null) {
                        // A shared claim's holders each take their part of its due; the person keeps the rest.
                        BigDecimal own = shown;
                        LocalDate date = rs.getDate(3).toLocalDate();
                        for (long[] h : shares.getOrDefault(id, List.of())) {
                            if (onSheet.contains(h[0])) {
                                BigDecimal part = Rollup.holderPart(shown, due, rs.getBigDecimal(2), BigDecimal.valueOf(h[1], 2),
                                        Rollup.pct(rates, gradeOn(gradesOf(c, h[0]), date), date, id),
                                        late.rounding(rs.getDate(8).toLocalDate()));
                                if (part != null) {
                                    own = own.subtract(part);
                                }
                            }
                        }
                        total = total.add(own);
                    }
                }
            }
        }
        // The person's part of the other people's claims they hold a share of, as the due-total shows it.
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.amount, cl.claim_date, cl.status, cl.due, cl.stated, cl.stated_due, "
                        + ClaimController.ROUND_DATE + ", cl.due_by, " + Rollup.COUNTS + ", cl.waived, cl.person_id FROM claim cl "
                        + "JOIN person p ON p.id = cl.person_id "
                        + "WHERE cl.sheet_id = ? AND cl.person_id <> ? AND cl.id IN (SELECT claim_id FROM claim_share WHERE person_id = ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (!rs.getBoolean(10)) {
                        continue;
                    }
                    long id = rs.getLong(1);
                    BigDecimal due = rs.getBigDecimal(5);
                    boolean stated = rs.getBoolean(6);
                    String grade = gradeOn(gradesOf(c, rs.getLong(12)), rs.getDate(3).toLocalDate());
                    BigDecimal figure = due != null ? due
                            : stated ? rs.getBigDecimal(7)
                            : ClaimController.liveDue(c, sheet, grade, rs.getBigDecimal(2),
                                    rs.getDate(3).toLocalDate(), rs.getDate(8).toLocalDate(), id);
                    BigDecimal shown = due != null ? due
                            : stated ? figure
                            : ClaimController.dueOf(figure, rs.getBigDecimal(2), ClaimController.lateStatus(rs.getString(4), rs.getBoolean(11)), rs.getDate(3).toLocalDate(),
                                    late.lateFrom(grade, rs.getDate(3).toLocalDate(), rs.getDate(9).toLocalDate()),
                                    rs.getDate(8).toLocalDate(), late);
                    if (shown == null) {
                        continue;
                    }
                    LocalDate date = rs.getDate(3).toLocalDate();
                    for (long[] h : shares.getOrDefault(id, List.of())) {
                        if (h[0] == personId) {
                            BigDecimal part = Rollup.holderPart(shown, due, rs.getBigDecimal(2), BigDecimal.valueOf(h[1], 2),
                                    Rollup.pct(rates, gradeOn(grades, date), date, id),
                                    late.rounding(rs.getDate(8).toLocalDate()));
                            if (part != null) {
                                total = total.add(part);
                                anyFixed = true;
                            }
                        }
                    }
                }
            }
        }
        // As the due-total is shown: n/a when the grade in force today has no rate today and no claim
        // keeps a figure (settled, stated, dated under another grade, or dated on or before today).
        if (ClaimController.pct(c, sheet, gradeOn(grades, today), today) == null && !anyFixed) {
            total = null;
        }
        return new Stated(SettingsController.capped(total, late.settings().cap(latest != null ? latest : today)), counted, bound, unbound);
    }

    /**
     * The person's statement as the sheet stood at the end of {@code date}: their claims, their
     * retirement, holds and grades, the rates and the settings as {@link History} has them then, under
     * the same rules as {@link #statedNow} with that date standing in for the sheet's today. A claim
     * the person has now that was not theirs then (added later, or someone else's) is unbound.
     */
    private static Stated statedAsOf(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        History.Person then = History.personAsOf(c, sheet, personId, date);
        if (then == null) {
            throw new ConflictResponse("The person had not been added by that date", Map.of("reason", "NOT_YET_ADDED"));
        }
        Map<Long, History.Claim> claimsThen = History.claimsAsOf(c, sheet, date);
        List<Rollup.Rate> rates = Rollup.withAncestors(c, sheet, History.ratesAsOf(c, sheet, date), date);
        History.Settings settings = History.settingsAsOf(c, sheet, date);
        LocalDate policy = settings.policyDateSet() != null ? settings.policyDateSet() : date;
        ClaimController.Late late = new ClaimController.Late(date, settings.dated(), policy);
        boolean retired = then.retiredFrom() != null && !then.retiredFrom().isAfter(date);
        LocalDate latest = null;
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        boolean anyFixed = false;
        int counted = 0;
        Map<Long, BigDecimal> bound = new LinkedHashMap<>();
        List<Long> unbound = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE person_id = ? AND sheet_id = ? ORDER BY id FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    History.Claim cl = claimsThen.get(id);
                    if (cl == null || cl.personId() != personId || !countsAsOf(cl, date, retired)) {
                        unbound.add(id);
                        continue;
                    }
                    BigDecimal due = cl.due();
                    boolean stated = cl.stated();
                    String grade = gradeOn(then.grades(), cl.date());
                    BigDecimal figure = due != null ? due
                            : stated ? cl.statedDue()
                            : ClaimController.liveDue(Rollup.pct(rates, grade, cl.date(), id), cl.amount(),
                                    late.rounding(cl.roundDate()));
                    boolean otherGrade = !java.util.Objects.equals(grade, gradeOn(then.grades(), date));
                    boolean past = !cl.date().isAfter(date);
                    anyFixed |= figure != null && (due != null || stated || otherGrade || past);
                    counted++;
                    if (latest == null || cl.date().isAfter(latest)) {
                        latest = cl.date();
                    }
                    BigDecimal shown = due != null ? due
                            : stated ? figure
                            : ClaimController.dueOf(figure, cl.amount(), ClaimController.lateStatus(cl.status(), cl.waived()), cl.date(),
                                    late.lateFrom(grade, cl.date(), cl.dueBy()), cl.roundDate(), late);
                    bound.put(id, shown);
                    if (shown != null) {
                        total = total.add(shown);
                    }
                }
            }
        }
        if (Rollup.pct(rates, gradeOn(then.grades(), date), date) == null && !anyFixed) {
            total = null;
        }
        return new Stated(SettingsController.capped(total, settings.dated().cap(latest != null ? latest : date)), counted, bound, unbound);
    }

    /**
     * Whether a claim as it stood counted at the end of {@code date}, as {@link Rollup#COUNTS} decides
     * it with that date for the sheet's today: never while deferred past it (and not bound by a statement); SETTLED, OPEN or PENDING bound by a
     * statement, and other OPEN or PENDING ones not of a retired person (a hold leaves it counting).
     */
    private static boolean countsAsOf(History.Claim cl, LocalDate date, boolean retired) {
        String status = cl.status();
        if (("OPEN".equals(status) || "SETTLED".equals(status)) && !cl.stated() && cl.deferredUntil() != null
                && cl.deferredUntil().isAfter(date)) {
            return false;
        }
        if ("SETTLED".equals(status) || (("OPEN".equals(status) || "PENDING".equals(status)) && cl.stated())) {
            return true;
        }
        if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
            return false;
        }
        return !retired;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unstate — a steward cancels the person's last statement:
     * the claims it bound become live again (a figure bound by an earlier statement is not restored),
     * the statement count goes down by one and the person shows the statement before it (or none).
     * Anyone else (403), or a person with no statement (409), is refused. Answers {person, claims}.
     */
    public static void unstate(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ForbiddenResponse("Only a steward can cancel a statement", Map.of("reason", "NOT_STEWARD"));
            }
            Rollup.Snapshot before = Rollup.before(c, sheet);
            String name;
            int count;
            BigDecimal cancelled;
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
                    cancelled = rs.getBigDecimal(3);
                }
            }
            if (count == 0) {
                throw new ConflictResponse("The person has no statement", Map.of("reason", "NO_STATEMENT"));
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE person_id = ? AND seq >= ?")) {
                ps.setLong(1, personId);
                ps.setInt(2, count);
                ps.executeUpdate();
            }
            BigDecimal previousTotal = null;
            LocalDate previousDate = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT stated_total, statement_date FROM statement WHERE person_id = ? AND seq = ?")) {
                ps.setLong(1, personId);
                ps.setInt(2, count - 1);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        previousTotal = rs.getBigDecimal(1);
                        previousDate = rs.getDate(2).toLocalDate();
                    }
                }
            }
            // Only the last statement binds claims (each statement unbinds the ones it does not bind).
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE person_id = ? AND sheet_id = ? AND stated")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count - 1, stated_total = ?, statement_date = ? "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, previousTotal);
                ps.setDate(2, previousDate == null ? null : Date.valueOf(previousDate));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Map<String, Object> person = find(c, sheet, personId);
            List<Map<String, Object>> claims = claimsOf(c, sheet, personId);
            Audit.change("STATEMENT_CANCELLED", sheet, user, "name=" + name,
                    "due-total=" + (cancelled == null ? "n/a" : cancelled.setScale(2).toPlainString()));
            Rollup.audit(c, sheet, user, before);
            c.commit();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("person", person);
            body.put("claims", claims);
            ctx.json(body);
        }
    }

    /** The person's claims, newest first, with their logs. */
    private static List<Map<String, Object>> claimsOf(Connection c, String sheet, long personId) throws SQLException {
        List<Map<String, Object>> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + ClaimController.COLUMNS + " FROM claim WHERE person_id = ? AND sheet_id = ? ORDER BY list_seq DESC")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(ClaimController.claim(rs));
                }
            }
        }
        ClaimController.withLogs(c, sheet, claims);
        return claims;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/move {direction} — swaps the person's place in the list
     * with the person above ({@code up}) or below ({@code down}). The top person cannot move up nor
     * the bottom one down. Answers the ids of the sheet's people in their new list order.
     */
    public static void move(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        String direction = text(ctx.bodyAsClass(Map.class).get("direction"));
        if (!direction.equals("up") && !direction.equals("down")) {
            throw new BadRequestResponse("Move the person up or down");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                List<Long> ids = new ArrayList<>();
                List<Long> places = new ArrayList<>();
                List<String> names = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, list_pos, name FROM person WHERE sheet_id = ? ORDER BY " + LIST_ORDER + " FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ids.add(rs.getLong(1));
                            places.add(rs.getLong(2));
                            names.add(rs.getString(3));
                        }
                    }
                }
                int at = ids.indexOf(personId);
                if (at < 0) {
                    throw new NotFoundResponse("No such person");
                }
                int other = direction.equals("up") ? at - 1 : at + 1;
                if (other < 0) {
                    throw new BadRequestResponse(names.get(at) + " is already at the top of the list");
                }
                if (other >= ids.size()) {
                    throw new BadRequestResponse(names.get(at) + " is already at the bottom of the list");
                }
                // Places may repeat (none should): the two swap the places their order gives them.
                long mine = places.get(at);
                long theirs = places.get(other);
                if (mine == theirs) {
                    mine = direction.equals("up") ? theirs + 1 : theirs - 1;
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE person SET list_pos = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, theirs);
                    ps.setLong(2, personId);
                    ps.setString(3, sheet);
                    ps.addBatch();
                    ps.setLong(1, mine);
                    ps.setLong(2, ids.get(other));
                    ps.setString(3, sheet);
                    ps.addBatch();
                    ps.executeBatch();
                }
                ids.set(at, ids.get(other));
                ids.set(other, personId);
                Audit.change("PERSON_MOVED", sheet, user, "name=" + names.get(at), "position=" + (other + 1));
                c.commit();
                ctx.json(Map.of("order", ids));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/retire {ids, date} — retires the selected people together from the
     * date (blank: the sheet's today). Each, in list order, is retired exactly as the row's retire
     * does (the retirement date set, the version raised, PERSON_RETIRED and the rollup lines). An empty
     * selection, an unknown person or a bad date refuses the whole change before anything is written;
     * a viewer's is refused for every person. Answers {retired}, the number of people retired.
     */
    public static void bulkRetire(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String dateText = text(body.get("date"));
        LocalDate date;
        try {
            date = dateText.isEmpty() ? null : LocalDate.parse(dateText);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("Type the date as yyyy-mm-dd");
        }
        java.util.TreeSet<Long> ids = new java.util.TreeSet<>();
        if (body.get("ids") instanceof List<?> list) {
            for (Object o : list) {
                try {
                    ids.add(o instanceof Number n ? n.longValue() : Long.parseLong(text(o)));
                } catch (NumberFormatException e) {
                    throw new BadRequestResponse("No such person");
                }
            }
        }
        if (ids.isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                for (long personId : ids) {
                    if (find(c, sheet, personId) == null) {
                        throw new NotFoundResponse("No such person");
                    }
                }
                // A viewer may change nothing: every selected person is refused, and nothing is written.
                if (SettingsController.isViewer(c, sheet, user)) {
                    c.rollback();
                    ctx.json(Map.of("retired", 0));
                    return;
                }
                LocalDate from = date == null ? SheetController.today(c, sheet) : date;
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY " + LIST_ORDER)) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (ids.contains(rs.getLong(1))) {
                                ordered.add(rs.getLong(1));
                            }
                        }
                    }
                }
                for (long personId : ordered) {
                    Rollup.Snapshot before = Rollup.before(c, sheet);
                    Map<String, Object> current = find(c, sheet, personId);
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET retired_from = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                        ps.setDate(1, Date.valueOf(from));
                        ps.setLong(2, personId);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                    Audit.change("PERSON_RETIRED", sheet, user, "name=" + current.get("name"), "from=" + from);
                    Rollup.audit(c, sheet, user, before);
                }
                c.commit();
                ctx.json(Map.of("retired", ordered.size()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire {date} — retires the person from the date (a
     * blank date is the sheet's today). A person with a retirement date counts as retired at once.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        String dateText = text(ctx.bodyAsClass(Map.class).get("date"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                LocalDate from;
                // Retiring from a date already reached moves the person's figures: they are told.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                if (dateText.isEmpty()) {
                    from = SheetController.today(c, sheet);
                } else {
                    try {
                        from = LocalDate.parse(dateText);
                    } catch (java.time.format.DateTimeParseException e) {
                        throw new BadRequestResponse("Type the date as yyyy-mm-dd");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setDate(1, Date.valueOf(from));
                    ps.setLong(2, personId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Map<String, Object> saved = find(c, sheet, personId);
                Audit.change("PERSON_RETIRED", sheet, user, "name=" + current.get("name"), "from=" + from);
                Rollup.audit(c, sheet, user, before);
                c.commit();
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/flag {reason, until} — a steward flags the person with a
     * reason until a date (inclusive), replacing any flag before. Anyone else (403) or a blank reason
     * or bad date (400) is refused.
     */
    public static void flag(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String reason = text(body.get("reason"));
        String untilText = text(body.get("until"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can flag a person", Map.of("reason", "NOT_STEWARD"));
                }
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                if (reason.isEmpty()) {
                    throw new BadRequestResponse("A reason is required");
                }
                LocalDate until;
                if (untilText.isEmpty()) {
                    until = SheetController.today(c, sheet);
                } else {
                    try {
                        until = LocalDate.parse(untilText);
                    } catch (java.time.format.DateTimeParseException e) {
                        throw new BadRequestResponse("Type the date as yyyy-mm-dd");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET flag_reason = ?, flag_until = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, reason);
                    ps.setDate(2, Date.valueOf(until));
                    ps.setLong(3, personId);
                    ps.setString(4, sheet);
                    ps.executeUpdate();
                }
                Map<String, Object> saved = find(c, sheet, personId);
                Audit.change("PERSON_FLAGGED", sheet, user, "name=" + current.get("name"), "reason=" + reason,
                        "until=" + until);
                c.commit();
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/approver {user} — sets the person's approver (blank: none),
     * who may approve or reject the person's PENDING claims as a steward may. A viewer is refused (403).
     */
    public static void approver(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String approver = text(body.get("user"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                SettingsController.refuseViewer(c, sheet, user);
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET approver = ?, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setString(1, approver.isEmpty() ? null : approver);
                    ps.setLong(2, personId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Map<String, Object> saved = find(c, sheet, personId);
                Audit.change("APPROVER_SET", sheet, user, "name=" + current.get("name"), "user=" + approver);
                c.commit();
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Whether the user is the person's approver. */
    static boolean isApprover(Connection c, String sheet, String user, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT approver FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && user != null && !user.isEmpty() && user.equals(rs.getString(1));
            }
        }
    }

    /** Refuses (403) opening a claim of a person flagged on the sheet's today, unless the user is a steward. */
    static void refuseIfFlagged(Connection c, String sheet, String user, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + FLAG_TODAY + " FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getString(1) == null) {
                    return;
                }
            }
        }
        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
            throw new ForbiddenResponse("Only a steward can open a claim of a flagged person",
                    Map.of("reason", "PERSON_FLAGGED"));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/unretire — unretires a retired person on the sheet's
     * today: their retirement is kept as a past one, from its date to today, and they are no longer
     * retired. Anyone not retired is refused (409, reason NOT_RETIRED).
     */
    public static void unretire(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                Object retiredFrom = current.get("retiredFrom");
                if (retiredFrom == null) {
                    throw new ConflictResponse("The person is not retired", Map.of("reason", "NOT_RETIRED"));
                }
                LocalDate from = LocalDate.parse(retiredFrom.toString());
                LocalDate on = SheetController.today(c, sheet);
                // Unretiring a person whose retirement was reached moves their figures: they are told.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_retirement (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(on));
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET retired_from = NULL, version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Map<String, Object> saved = find(c, sheet, personId);
                Audit.change("PERSON_UNRETIRED", sheet, user, "name=" + current.get("name"), "on=" + on);
                Rollup.audit(c, sheet, user, before);
                c.commit();
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The past retirements of each person on the sheet ({from, to}), earliest from-date first. */
    private static Map<Long, List<Map<String, Object>>> retirementsOn(Connection c, String sheet, Long personId)
            throws SQLException {
        Map<Long, List<Map<String, Object>>> retirements = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_retirement WHERE sheet_id = ?"
                        + (personId == null ? "" : " AND person_id = ?") + " ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            if (personId != null) {
                ps.setLong(2, personId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("from", rs.getDate(2).toLocalDate().toString());
                    r.put("to", rs.getDate(3).toLocalDate().toString());
                    retirements.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(r);
                }
            }
        }
        return retirements;
    }

    /**
     * POST /api/sheets/{id}/people/hold {ids, from, to} — holds the selected people together from the
     * from-date (blank: the sheet's today) to the optional to-date. Each, in list order, is held exactly
     * as the row's hold does (the hold added, PERSON_HELD and the rollup lines). An empty selection, an
     * unknown person, a bad date or a to-date before the from-date refuses the whole change before
     * anything is written; a viewer's is refused for every person. Answers {held}, the number held.
     */
    public static void bulkHold(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String fromText = text(body.get("from"));
        String toText = text(body.get("to"));
        LocalDate fromDate = fromText.isEmpty() ? null : date(fromText);
        LocalDate to = toText.isEmpty() ? null : date(toText);
        java.util.TreeSet<Long> ids = new java.util.TreeSet<>();
        if (body.get("ids") instanceof List<?> list) {
            for (Object o : list) {
                try {
                    ids.add(o instanceof Number n ? n.longValue() : Long.parseLong(text(o)));
                } catch (NumberFormatException e) {
                    throw new BadRequestResponse("No such person");
                }
            }
        }
        if (ids.isEmpty()) {
            throw new BadRequestResponse("Select at least one person");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                for (long personId : ids) {
                    if (find(c, sheet, personId) == null) {
                        throw new NotFoundResponse("No such person");
                    }
                }
                LocalDate from = fromDate == null ? SheetController.today(c, sheet) : fromDate;
                if (to != null && to.isBefore(from)) {
                    throw new BadRequestResponse("A hold cannot end before it starts");
                }
                // A viewer may change nothing: every selected person is refused, and nothing is written.
                if (SettingsController.isViewer(c, sheet, user)) {
                    c.rollback();
                    ctx.json(Map.of("held", 0));
                    return;
                }
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY " + LIST_ORDER)) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (ids.contains(rs.getLong(1))) {
                                ordered.add(rs.getLong(1));
                            }
                        }
                    }
                }
                for (long personId : ordered) {
                    Rollup.Snapshot before = Rollup.before(c, sheet);
                    Map<String, Object> current = find(c, sheet, personId);
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, personId);
                        ps.setDate(3, Date.valueOf(from));
                        ps.setDate(4, to == null ? null : Date.valueOf(to));
                        ps.executeUpdate();
                    }
                    Audit.change("PERSON_HELD", sheet, user, "name=" + current.get("name"), "from=" + from);
                    Rollup.audit(c, sheet, user, before);
                }
                c.commit();
                ctx.json(Map.of("held", ordered.size()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold {from, to} — adds a hold to the person from the
     * from-date (blank: the sheet's today) to the optional to-date, both inclusive. Their OPEN claims
     * dated within it, unless bound by a statement, count in no live total. A to-date before the
     * from-date is refused. A hold ends on its to-date; there is no release.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String fromText = text(body.get("from"));
        String toText = text(body.get("to"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.Snapshot before = Rollup.before(c, sheet);
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                LocalDate from = fromText.isEmpty() ? SheetController.today(c, sheet) : date(fromText);
                LocalDate to = toText.isEmpty() ? null : date(toText);
                if (to != null && to.isBefore(from)) {
                    throw new BadRequestResponse("A hold cannot end before it starts");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_hold (sheet_id, person_id, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, to == null ? null : Date.valueOf(to));
                    ps.executeUpdate();
                }
                Audit.change("PERSON_HELD", sheet, user, "name=" + current.get("name"), "from=" + from);
                Rollup.audit(c, sheet, user, before);
                Map<String, Object> saved = find(c, sheet, personId);
                c.commit();
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private static LocalDate date(String text) {
        try {
            return LocalDate.parse(text);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("Type the date as yyyy-mm-dd");
        }
    }

    /** The holds of each person on the sheet ({from, to}), earliest from-date first. */
    private static Map<Long, List<Map<String, Object>>> holdsOn(Connection c, String sheet, Long personId)
            throws SQLException {
        Map<Long, List<Map<String, Object>>> holds = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, to_date FROM person_hold WHERE sheet_id = ?"
                        + (personId == null ? "" : " AND person_id = ?") + " ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            if (personId != null) {
                ps.setLong(2, personId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> h = new LinkedHashMap<>();
                    h.put("from", rs.getDate(2).toLocalDate().toString());
                    Date to = rs.getDate(3);
                    h.put("to", to == null ? null : to.toLocalDate().toString());
                    holds.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(h);
                }
            }
        }
        return holds;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons {patronId} — names another person on the sheet
     * as the person's patron. Refuses the person themselves (400) and a patron already named (409).
     */
    public static void addPatron(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        long patronId;
        try {
            patronId = Long.parseLong(text(ctx.bodyAsClass(Map.class).get("patronId")));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("Choose a patron");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                Map<String, Object> patron = find(c, sheet, patronId);
                if (patron == null) {
                    throw new BadRequestResponse("No such patron on the sheet");
                }
                if (patronId == personId) {
                    throw new BadRequestResponse("A person cannot be their own patron");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setLong(3, patronId);
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse("That patron is already named");
                    }
                    throw e;
                }
                Map<String, Object> saved = find(c, sheet, personId);
                Audit.change("PATRON_ADDED", sheet, user, "name=" + current.get("name"), "patron=" + patron.get("name"));
                c.commit();
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge {intoId} — a steward merges the person into another.
     * The person's claims move to the other (numbers and dates kept), listed after the other's in the
     * order they were added, each keeping any figure a statement bound; their name and aliases become
     * aliases of the other; their patrons are added to the other's (not the other, no repeats); anyone
     * naming them as patron names the other instead (no repeats); their pool memberships move to the
     * other (shares added where the other is already a member). The other's statement count becomes their
     * own plus the person's, and their last statement stays theirs (or, having none, becomes the person's).
     * Their holds, watchers and contact are dropped and the person is removed. Anyone else (403), the same person (400), or either
     * of them retired (409) is refused.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        long intoId;
        try {
            intoId = Long.parseLong(text(ctx.bodyAsClass(Map.class).get("intoId")));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("Choose the person to merge into");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can merge people", Map.of("reason", "NOT_STEWARD"));
                }
                Rollup.Snapshot before = Rollup.before(c, sheet);
                Map<String, Object> from = find(c, sheet, personId);
                if (from == null) {
                    throw new NotFoundResponse("No such person");
                }
                Map<String, Object> into = find(c, sheet, intoId);
                if (into == null) {
                    throw new BadRequestResponse("No such person on the sheet to merge into");
                }
                if (intoId == personId) {
                    throw new BadRequestResponse("A person cannot be merged into themselves");
                }
                if (from.get("retiredFrom") != null || into.get("retiredFrom") != null) {
                    throw new ConflictResponse("A retired person cannot be merged", Map.of("reason", "PERSON_RETIRED"));
                }
                Map<String, Object> kept = mergeKeep(c, sheet, personId, intoId);
                absorb(c, sheet, personId, intoId, (String) from.get("name"));
                mergeRecord(c, sheet, personId, intoId, user, (String) from.get("name"), kept);
                Audit.change("PERSON_MERGED", sheet, user, "from=" + from.get("name"), "into=" + into.get("name"));
                Rollup.audit(c, sheet, user, before);
                Map<String, Object> saved = find(c, sheet, intoId);
                c.commit();
                saved.put("watched", watchedBy(c, sheet, user).contains(intoId));
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The tables whose rows for a person go with them when they are merged away, and come back
     *  with them when the merge is undone (patrons stay as the merge left them). */
    private static final List<String> MERGE_KEPT = List.of("PERSON_GRADE", "PERSON_HOLD", "PERSON_RETIREMENT",
            "PERSON_WATCH", "PERSON_TERMS");

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /** Before a merge: the person's own row and kept rows, the claims and aliases that will move, and
     *  the other's aliases (so the alias the merged name becomes can be told apart). */
    private static Map<String, Object> mergeKeep(Connection c, String sheet, long personId, long intoId)
            throws SQLException {
        Map<String, Object> kept = new LinkedHashMap<>();
        Map<String, Object> rows = new LinkedHashMap<>();
        rows.put("PERSON", rowsOf(c, "PERSON", "id = ? AND sheet_id = ?", personId, sheet));
        for (String t : MERGE_KEPT) {
            rows.put(t, rowsOf(c, t, "person_id = ?", personId, null));
        }
        kept.put("rows", rows);
        kept.put("claims", ids(c, "SELECT id FROM claim WHERE person_id = ? AND sheet_id = ? ORDER BY list_seq", personId, sheet));
        kept.put("aliases", ids(c, "SELECT id FROM person_alias WHERE person_id = ? AND sheet_id = ? ORDER BY id", personId, sheet));
        kept.put("intoAliases", ids(c, "SELECT id FROM person_alias WHERE person_id = ? AND sheet_id = ? ORDER BY id", intoId, sheet));
        return kept;
    }

    /** After a merge: keeps it, with what {@link #mergeKeep} found and the alias the name became. */
    @SuppressWarnings("unchecked")
    private static void mergeRecord(Connection c, String sheet, long personId, long intoId, String user,
            String fromName, Map<String, Object> kept) throws SQLException {
        List<Long> before = (List<Long>) kept.remove("intoAliases");
        Long nameAlias = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person_alias WHERE person_id = ? AND sheet_id = ? AND alias = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setString(3, fromName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    if (!before.contains(id) && !((List<Long>) kept.get("aliases")).contains(id)) {
                        nameAlias = id;
                    }
                }
            }
        }
        kept.put("nameAlias", nameAlias);
        String snapshot;
        try {
            snapshot = JSON.writeValueAsString(kept);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge (sheet_id, person_id, into_id, merged_by, merged_on, snapshot) "
                        + "VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(6, snapshot);
            ps.executeUpdate();
        }
    }

    private static List<Long> ids(Connection c, String sql, long id, String sheet) throws SQLException {
        List<Long> found = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    found.add(rs.getLong(1));
                }
            }
        }
        return found;
    }

    /** The table's stored (not generated) columns. */
    private static List<String> storedColumns(Connection c, String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT column_name FROM information_schema.columns WHERE table_schema = 'PUBLIC' "
                        + "AND table_name = ? AND is_generated = 'NEVER' ORDER BY ordinal_position")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    columns.add(rs.getString(1));
                }
            }
        }
        return columns;
    }

    /** The table's rows matching {@code where}, each as its stored columns' values in text. */
    private static List<Map<String, String>> rowsOf(Connection c, String table, String where, long id, String sheet)
            throws SQLException {
        List<String> columns = storedColumns(c, table);
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < columns.size(); i++) {
            sql.append(i == 0 ? "" : ", ").append('"').append(columns.get(i)).append('"');
        }
        sql.append(" FROM \"").append(table).append("\" WHERE ").append(where).append(" ORDER BY 1");
        List<Map<String, String>> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            ps.setLong(1, id);
            if (sheet != null) {
                ps.setString(2, sheet);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    for (int i = 0; i < columns.size(); i++) {
                        row.put(columns.get(i), rs.getString(i + 1));
                    }
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /** Puts the kept rows back into the table as they were. */
    private static void restoreRows(Connection c, String table, List<Map<String, String>> rows) throws SQLException {
        for (Map<String, String> row : rows) {
            List<String> columns = new ArrayList<>(row.keySet());
            StringBuilder sql = new StringBuilder("INSERT INTO \"").append(table).append("\" (");
            for (int i = 0; i < columns.size(); i++) {
                sql.append(i == 0 ? "" : ", ").append('"').append(columns.get(i)).append('"');
            }
            sql.append(") VALUES (").append("?, ".repeat(columns.size() - 1)).append("?)");
            try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
                for (int i = 0; i < columns.size(); i++) {
                    String v = row.get(columns.get(i));
                    if (v == null) {
                        ps.setNull(i + 1, java.sql.Types.NULL);
                    } else {
                        ps.setString(i + 1, v);
                    }
                }
                ps.executeUpdate();
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge-undo — the steward who made the last merge into the
     * person undoes it on the same sheet-today it was made: the merged person is back at the end of the
     * list (with their grades, holds, retirements, watchers and terms), with the claims that came from
     * them (numbers and status as they are now) and their own aliases, which leave the other's; patron,
     * pool, crew, period and statement changes stay. Writes PERSON_MERGE_UNDONE, then the rollup lines.
     * Anyone else (403), a person with no merge to undo (409), a later day (409) or a name or contact
     * taken since (409) is refused.
     */
    @SuppressWarnings("unchecked")
    public static void mergeUndo(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long intoId;
        try {
            intoId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Audit.hold();
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can undo a merge", Map.of("reason", "NOT_STEWARD"));
                }
                Map<String, Object> into = find(c, sheet, intoId);
                if (into == null) {
                    throw new NotFoundResponse("No such person");
                }
                long mergeId;
                long personId;
                String mergedBy;
                LocalDate mergedOn;
                String snapshot;
                boolean undone;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, merged_by, merged_on, snapshot, undone FROM person_merge "
                                + "WHERE sheet_id = ? AND into_id = ? ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, intoId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("There is no merge into this person to undo",
                                    Map.of("reason", "NOT_MERGED"));
                        }
                        mergeId = rs.getLong(1);
                        personId = rs.getLong(2);
                        mergedBy = rs.getString(3);
                        mergedOn = rs.getDate(4).toLocalDate();
                        snapshot = rs.getString(5);
                        undone = rs.getBoolean(6);
                    }
                }
                if (undone) {
                    throw new ConflictResponse("There is no merge into this person to undo", Map.of("reason", "NOT_MERGED"));
                }
                if (!user.equals(mergedBy)) {
                    throw new ForbiddenResponse("Only the steward who made the merge can undo it",
                            Map.of("reason", "NOT_MERGER"));
                }
                if (!mergedOn.equals(SheetController.today(c, sheet))) {
                    throw new ConflictResponse("A merge can only be undone on the day it was made",
                            Map.of("reason", "TOO_LATE"));
                }
                Map<String, Object> kept;
                try {
                    kept = JSON.readValue(snapshot, Map.class);
                } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                    throw new IllegalStateException(e);
                }
                Map<String, List<Map<String, String>>> rows = (Map<String, List<Map<String, String>>>) kept.get("rows");
                Map<String, String> person = new LinkedHashMap<>(rows.get("PERSON").get(0));
                String name = person.get("NAME");
                Rollup.Snapshot before = Rollup.before(c, sheet);
                // The alias their name became, and their own aliases, leave the other.
                Object nameAlias = kept.get("nameAlias");
                if (nameAlias != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM person_alias WHERE id = ? AND person_id = ? AND sheet_id = ?")) {
                        ps.setLong(1, ((Number) nameAlias).longValue());
                        ps.setLong(2, intoId);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) "
                                + "UNION ALL SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setString(3, sheet);
                    ps.setString(4, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("The name " + name + " is taken on the sheet now",
                                    Map.of("reason", "NAME_TAKEN"));
                        }
                    }
                }
                String contact = person.get("CONTACT");
                if (contact != null) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE sheet_id = ? AND contact = ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, contact);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                throw new ConflictResponse("The contact " + contact + " is taken on the sheet now",
                                        Map.of("reason", "CONTACT_TAKEN"));
                            }
                        }
                    }
                }
                // Back at the end of the list; their statements stay with the other.
                long pos;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COALESCE(MAX(list_pos), 0) + 1 FROM person WHERE sheet_id = ?")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        pos = rs.getLong(1);
                    }
                }
                person.put("LIST_POS", Long.toString(pos));
                if (person.containsKey("STATEMENT_COUNT")) {
                    person.put("STATEMENT_COUNT", "0");
                    person.put("STATED_TOTAL", null);
                    person.put("STATEMENT_DATE", null);
                }
                restoreRows(c, "PERSON", List.of(person));
                for (String t : MERGE_KEPT) {
                    List<Map<String, String>> list = rows.get(t);
                    if (list != null) {
                        restoreRows(c, t, list);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person_alias SET person_id = ? WHERE id = ? AND person_id = ? AND sheet_id = ?")) {
                    for (Object id : (List<Object>) kept.get("aliases")) {
                        ps.setLong(1, personId);
                        ps.setLong(2, ((Number) id).longValue());
                        ps.setLong(3, intoId);
                        ps.setString(4, sheet);
                        ps.executeUpdate();
                    }
                }
                // The claims that came from them, as they are now, in the order they are listed.
                List<Long> claims = new ArrayList<>();
                for (Object id : (List<Object>) kept.get("claims")) {
                    claims.add(((Number) id).longValue());
                }
                List<Long> back = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM claim WHERE person_id = ? AND sheet_id = ? ORDER BY list_seq FOR UPDATE")) {
                    ps.setLong(1, intoId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (claims.contains(rs.getLong(1))) {
                                back.add(rs.getLong(1));
                            }
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET person_id = ?, list_seq = NEXT VALUE FOR claim_list_seq WHERE id = ? AND sheet_id = ?")) {
                    for (long id : back) {
                        ps.setLong(1, personId);
                        ps.setLong(2, id);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, intoId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE person_merge SET undone = TRUE WHERE id = ?")) {
                    ps.setLong(1, mergeId);
                    ps.executeUpdate();
                }
                Audit.change("PERSON_MERGE_UNDONE", sheet, user, "name=" + name, "from=" + into.get("name"));
                Rollup.audit(c, sheet, user, before);
                c.commit();
                Audit.release();
                ctx.json(Map.of("id", personId, "fromId", intoId));
            } catch (RuntimeException | SQLException e) {
                Audit.discard();
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Merges the person into the other on the sheet: their claims move after the other's (keeping any
     * figure a statement bound), their statements are counted to the other, their aliases and then their name become the other's aliases, patrons, pool
     * memberships and closed-period figures go to the other, and the person is removed.
     */
    private static void absorb(Connection c, String sheet, long personId, long intoId, String fromName)
            throws SQLException {
        // Claims: moved in the order they were added, after the other's, keeping any figure a statement bound.
        List<Long> moved = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE person_id = ? AND sheet_id = ? ORDER BY list_seq FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    moved.add(rs.getLong(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, "
                        + "list_seq = NEXT VALUE FOR claim_list_seq WHERE id = ? AND sheet_id = ?")) {
            for (long id : moved) {
                ps.setLong(1, intoId);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
        }
        // Aliases: the merged person's become the other's, followed by the merged name.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person_alias SET person_id = ? WHERE person_id = ? AND sheet_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        // Patrons: the merged person's added to the other's (not the other, no repeats).
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_patron (sheet_id, person_id, patron_id) "
                        + "SELECT sheet_id, ?, patron_id FROM person_patron p WHERE p.person_id = ? AND p.patron_id <> ? "
                        + "AND NOT EXISTS (SELECT 1 FROM person_patron q WHERE q.person_id = ? AND q.patron_id = p.patron_id) ORDER BY p.seq")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.setLong(4, intoId);
            ps.executeUpdate();
        }
        // Anyone naming the merged person names the other instead (not themselves, no repeats), in the
        // merged person's place in their naming order.
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_patron (sheet_id, person_id, patron_id, seq) "
                        + "SELECT sheet_id, person_id, ?, seq FROM person_patron p WHERE p.patron_id = ? AND p.person_id <> ? "
                        + "AND p.person_id <> ? "
                        + "AND NOT EXISTS (SELECT 1 FROM person_patron q WHERE q.person_id = p.person_id AND q.patron_id = ?)")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.setLong(4, personId);
            ps.setLong(5, intoId);
            ps.executeUpdate();
        }
        // Pool memberships: shares added where the other is already a member, moved otherwise.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE pool_member m SET share = share + (SELECT f.share FROM pool_member f "
                        + "WHERE f.pool_id = m.pool_id AND f.person_id = ?) WHERE m.person_id = ? AND m.sheet_id = ? "
                        + "AND EXISTS (SELECT 1 FROM pool_member f WHERE f.pool_id = m.pool_id AND f.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.setString(3, sheet);
            ps.setLong(4, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM pool_member f WHERE f.person_id = ? AND f.sheet_id = ? "
                        + "AND EXISTS (SELECT 1 FROM pool_member m WHERE m.pool_id = f.pool_id AND m.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE pool_member SET person_id = ? WHERE person_id = ? AND sheet_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        // Crews: the merged person's leads and memberships become the other's (no repeats, and never a
        // member of a crew they lead).
        try (PreparedStatement ps = c.prepareStatement("UPDATE crew SET lead_id = ? WHERE lead_id = ? AND sheet_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM crew_member f WHERE f.person_id = ? AND f.sheet_id = ? "
                        + "AND EXISTS (SELECT 1 FROM crew_member m WHERE m.crew_id = f.crew_id AND m.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE crew_member SET person_id = ? WHERE person_id = ? AND sheet_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.setString(3, sheet);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM crew_member m WHERE m.sheet_id = ? "
                        + "AND EXISTS (SELECT 1 FROM crew k WHERE k.id = m.crew_id AND k.lead_id = m.person_id)")) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
        // A closed period's figure for the merged person is the other's from now on.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_person_total t SET due = due + (SELECT f.due FROM period_person_total f "
                        + "WHERE f.period_id = t.period_id AND f.person_id = ?), "
                        + "carried = COALESCE(carried, 0) + COALESCE((SELECT f.carried FROM period_person_total f "
                        + "WHERE f.period_id = t.period_id AND f.person_id = ?), 0) WHERE t.person_id = ? "
                        + "AND EXISTS (SELECT 1 FROM period_person_total f WHERE f.period_id = t.period_id AND f.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.setLong(4, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM period_person_total f WHERE f.person_id = ? "
                        + "AND EXISTS (SELECT 1 FROM period_person_total t WHERE t.period_id = f.period_id AND t.person_id = ?)")) {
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
        // Opening balances: the merged person's are added to the other's.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_opening t SET amount = amount + (SELECT f.amount FROM period_opening f "
                        + "WHERE f.period_id = t.period_id AND f.person_id = ?) WHERE t.person_id = ? "
                        + "AND EXISTS (SELECT 1 FROM period_opening f WHERE f.period_id = t.period_id AND f.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.setLong(3, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM period_opening f WHERE f.person_id = ? "
                        + "AND EXISTS (SELECT 1 FROM period_opening t WHERE t.period_id = f.period_id AND t.person_id = ?)")) {
            ps.setLong(1, personId);
            ps.setLong(2, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_opening SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        // Statements: the other's count becomes their own plus the merged person's; their last statement
        // stays theirs (or, having none, becomes the merged person's). The merged person's statements
        // are kept in their history before the other's own, so the last one is still the other's.
        int fromCount;
        BigDecimal fromTotal;
        Date fromDate;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT statement_count, stated_total, statement_date FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                fromCount = rs.getInt(1);
                fromTotal = rs.getBigDecimal(2);
                fromDate = rs.getDate(3);
            }
        }
        if (fromCount > 0) {
            for (String sql : List.of("UPDATE statement SET seq = -(seq + ?) WHERE person_id = ?",
                    "UPDATE statement SET seq = -seq WHERE person_id = ? AND seq < 0")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    if (sql.contains("+")) {
                        ps.setInt(1, fromCount);
                        ps.setLong(2, intoId);
                    } else {
                        ps.setLong(1, intoId);
                    }
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE statement SET person_id = ? WHERE person_id = ?")) {
                ps.setLong(1, intoId);
                ps.setLong(2, personId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET stated_total = CASE WHEN statement_count = 0 THEN ? ELSE stated_total END, "
                            + "statement_date = CASE WHEN statement_count = 0 THEN ? ELSE statement_date END, "
                            + "statement_count = statement_count + ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, fromTotal);
                ps.setDate(2, fromDate);
                ps.setInt(3, fromCount);
                ps.setLong(4, intoId);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
        }
        // Shares they held pass to the person they were merged into, except where that person owns the
        // claim or already holds a share of it.
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM claim_share s WHERE s.sheet_id = ? AND s.person_id IN (?, ?) "
                        + "AND EXISTS (SELECT 1 FROM claim cl WHERE cl.id = s.claim_id AND cl.person_id = ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.setLong(4, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM claim_share s WHERE s.sheet_id = ? AND s.person_id = ? "
                        + "AND EXISTS (SELECT 1 FROM claim_share o WHERE o.claim_id = s.claim_id AND o.person_id = ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim_share SET person_id = ? WHERE sheet_id = ? AND person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.executeUpdate();
        }
        // Holds, grades, watchers and patron links go with the person.
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM statement WHERE person_id = ?")) {
            ps.setLong(1, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
        addAliasOnce(c, sheet, intoId, fromName);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
    }

    /** Gives the person the alias unless they already have exactly that name or alias. */
    private static void addAliasOnce(Connection c, String sheet, long personId, String alias) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_alias (sheet_id, person_id, alias) SELECT ?, ?, ? FROM DUAL "
                        + "WHERE NOT EXISTS (SELECT 1 FROM person_alias WHERE sheet_id = ? AND person_id = ? AND alias = ?) "
                        + "AND NOT EXISTS (SELECT 1 FROM person WHERE id = ? AND name = ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, alias);
            ps.setString(4, sheet);
            ps.setLong(5, personId);
            ps.setString(6, alias);
            ps.setLong(7, personId);
            ps.setString(8, alias);
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer {toSheet} — a steward moves the person to another
     * sheet. They arrive there with every grade they were given (with its from-date), their terms,
     * contact and aliases, and their claims with status, dates, note, tags, frozen figures, logs and
     * comments; a claim that had a number takes the other sheet's next one, in the order the claims were
     * opened (the sheet's today when each was opened, then the order they were added). Figures a
     * statement bound are kept, as are their statements (count, last one and history); references are not carried. The
     * person then leaves this sheet with everything kept for them here. Anyone else (403), a retired
     * person (409), this sheet's own id (400), an archived other sheet (409) or a contact already on the
     * other sheet (409) is refused. When a person there has the same name or alias (as names are compared)
     * the arriving person is merged into them as a merge does (claims after theirs, aliases joined, bound
     * figures kept, statement counts added); names matching more than one person there (409) or a retired one (409) are refused.
     */
    public static void transfer(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        String to = text(ctx.bodyAsClass(Map.class).get("toSheet"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Audit.hold();
            try {
                long toId = moveToSheet(c, sheet, personId, user, to);
                c.commit();
                Audit.release();
                ctx.json(Map.of("id", personId, "toSheet", to, "toId", toId));
            } catch (RuntimeException | SQLException e) {
                Audit.discard();
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/transfer-undo — on the sheet a transfer brought the person
     * to, a steward undoes it on the same sheet-today they arrived: the person is transferred back to the
     * sheet they came from by exactly the transfer's rules and lines, then PERSON_TRANSFER_UNDONE is
     * written here. Anyone else (403), a person who did not arrive by transfer (409) or a later day (409)
     * is refused.
     */
    public static void transferUndo(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Audit.hold();
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can undo a transfer", Map.of("reason", "NOT_STEWARD"));
                }
                String from;
                LocalDate arrived;
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT transferred_from, transferred_on, name FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person");
                        }
                        from = rs.getString(1);
                        arrived = rs.getDate(2) == null ? null : rs.getDate(2).toLocalDate();
                        name = rs.getString(3);
                    }
                }
                if (from == null || arrived == null) {
                    throw new ConflictResponse("This person did not arrive by transfer", Map.of("reason", "NOT_TRANSFERRED"));
                }
                // Both sheets are locked in one order, as a transfer locks them.
                for (String id : sheet.compareTo(from) < 0 ? List.of(sheet, from) : List.of(from, sheet)) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                        ps.setString(1, id);
                        ps.executeQuery().close();
                    }
                }
                if (!arrived.equals(SheetController.today(c, sheet))) {
                    throw new ConflictResponse("A transfer can only be undone on the day the person arrived",
                            Map.of("reason", "TOO_LATE"));
                }
                Rollup.Snapshot before = Rollup.before(c, sheet);
                long toId = moveToSheet(c, sheet, personId, user, from);
                Audit.change("PERSON_TRANSFER_UNDONE", sheet, user, "name=" + name, "to=" + from);
                Rollup.audit(c, sheet, user, before);
                c.commit();
                Audit.release();
                ctx.json(Map.of("id", personId, "toSheet", from, "toId", toId));
            } catch (RuntimeException | SQLException e) {
                Audit.discard();
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Moves the person to sheet {@code to} as a transfer does, inside the caller's transaction, writing
     * the transfer's audit lines; returns the id of the person they became there.
     */
    private static long moveToSheet(Connection c, String sheet, long personId, String user, String to)
            throws SQLException {
        {
            {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can transfer a person", Map.of("reason", "NOT_STEWARD"));
                }
                if (to.isEmpty()) {
                    throw new BadRequestResponse("Type the id of the sheet to transfer to");
                }
                if (to.length() > 200) {
                    throw new BadRequestResponse("The sheet id is too long");
                }
                if (to.equals(sheet)) {
                    throw new BadRequestResponse("A person cannot be transferred to their own sheet");
                }
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                if (current.get("retiredFrom") != null) {
                    throw new ConflictResponse("A retired person cannot be transferred", Map.of("reason", "PERSON_RETIRED"));
                }
                // The other sheet is started when its id was never used.
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO sheet (id, created_by) KEY (id) "
                                + "SELECT ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
                    ps.setString(1, to);
                    ps.setString(2, user);
                    ps.setString(3, to);
                    ps.executeUpdate();
                }
                // Both sheets are locked in one order, so two transfers between them do not wait on each other.
                for (String id : sheet.compareTo(to) < 0 ? List.of(sheet, to) : List.of(to, sheet)) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                        ps.setString(1, id);
                        ps.executeQuery().close();
                    }
                }
                if (SheetController.isArchived(c, to)) {
                    throw new ConflictResponse("The other sheet is archived", Map.of("reason", "ARCHIVED"));
                }
                String name = (String) current.get("name");
                String contact = (String) current.get("contact");
                List<String> aliases = aliasesOn(c, sheet, personId).getOrDefault(personId, List.of());
                // A person there with the same name or alias takes the arriving person in, as a merge does.
                List<String> names = new ArrayList<>();
                names.add(name);
                names.addAll(aliases);
                Set<Long> matches = new java.util.LinkedHashSet<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?) "
                                + "UNION SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
                    for (String n : names) {
                        ps.setString(1, to);
                        ps.setString(2, n);
                        ps.setString(3, to);
                        ps.setString(4, n);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                matches.add(rs.getLong(1));
                            }
                        }
                    }
                }
                if (matches.size() > 1) {
                    throw new ConflictResponse(NAME_IN_USE);
                }
                Long intoId = matches.isEmpty() ? null : matches.iterator().next();
                Map<String, Object> into = intoId == null ? null : find(c, to, intoId);
                if (into != null && into.get("retiredFrom") != null) {
                    throw new ConflictResponse("A retired person cannot be merged", Map.of("reason", "PERSON_RETIRED"));
                }
                // The person leaves this sheet: their own names here do not count against the other's tree.
                for (String n : names) {
                    requireNotInTree(c, to, n, personId);
                }
                if (into == null) {
                    requireUniqueName(c, to, name, personId);
                    for (String alias : aliases) {
                        requireUniqueName(c, to, alias, personId);
                    }
                    requireUniqueContact(c, to, contact, null);
                }

                Rollup.Snapshot beforeHere = Rollup.before(c, sheet);
                Rollup.Snapshot beforeThere = Rollup.before(c, to);

                // The person, with their terms and contact, and every grade they were given.
                long newId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person (sheet_id, name, terms, contact, transferred_from, tags, "
                                + "statement_count, stated_total, statement_date, list_pos, transferred_on) "
                                + "SELECT ?, ?, ?, ?, ?, ?, statement_count, stated_total, statement_date, " + NEXT_POS
                                + ", ? FROM person WHERE id = ?",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, to);
                    // Arriving to be merged, they hold a name of their own there only until the merge.
                    ps.setString(2, into == null ? name : "\u0000transfer-" + personId);
                    ps.setObject(3, termsOf(c, personId));
                    ps.setString(4, into == null ? contact : null);
                    ps.setString(5, sheet);
                    @SuppressWarnings("unchecked")
                    List<String> personTags = (List<String>) current.get("tags");
                    String tagText = personTags.isEmpty() ? null : String.join(",", personTags);
                    ps.setString(6, tagText);
                    ps.setString(7, to);
                    ps.setDate(8, Date.valueOf(SheetController.today(c, to)));
                    ps.setLong(9, personId);
                    ps.executeUpdate();
                    ClaimController.useTags(c, to, tagText);
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        newId = keys.getLong(1);
                    }
                } catch (SQLException e) {
                    throw failure(e, "Could not transfer the person");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_grade (sheet_id, person_id, from_date, grade) "
                                + "SELECT ?, ?, from_date, grade FROM person_grade WHERE person_id = ? ORDER BY id")) {
                    ps.setString(1, to);
                    ps.setLong(2, newId);
                    ps.setLong(3, personId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_terms (sheet_id, person_id, from_date, terms) "
                                + "SELECT ?, ?, from_date, terms FROM person_terms WHERE person_id = ? ORDER BY id")) {
                    ps.setString(1, to);
                    ps.setLong(2, newId);
                    ps.setLong(3, personId);
                    ps.executeUpdate();
                }
                // Their statements come along: the count, the last one and the history kept of them.
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO statement (person_id, seq, stated_total, statement_date) "
                                + "SELECT ?, seq, stated_total, statement_date FROM statement WHERE person_id = ? ORDER BY seq")) {
                    ps.setLong(1, newId);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                    for (String alias : into == null ? aliases : List.<String>of()) {
                        ps.setString(1, to);
                        ps.setLong(2, newId);
                        ps.setString(3, alias);
                        ps.executeUpdate();
                    }
                } catch (SQLException e) {
                    throw failure(e, "Could not transfer the person");
                }

                // The claims, in the order they are listed (oldest first), so they list the same way there.
                record Moved(long id, boolean numbered, LocalDate openedOn) {
                }
                List<Moved> claims = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT cl.id, cl.number IS NOT NULL, "
                                + "(SELECT l.on_date FROM claim_log l WHERE l.claim_id = cl.id AND l.sheet_id = cl.sheet_id "
                                + "AND l.status = 'OPEN' ORDER BY l.id LIMIT 1), "
                                + "(SELECT l.on_date FROM claim_log l WHERE l.claim_id = cl.id AND l.sheet_id = cl.sheet_id "
                                + "ORDER BY l.id LIMIT 1), cl.claim_date "
                                + "FROM claim cl WHERE cl.person_id = ? AND cl.sheet_id = ? ORDER BY cl.list_seq FOR UPDATE")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            Date opened = rs.getDate(3);
                            if (opened == null) {
                                opened = rs.getDate(4) != null ? rs.getDate(4) : rs.getDate(5);
                            }
                            claims.add(new Moved(rs.getLong(1), rs.getBoolean(2), opened.toLocalDate()));
                        }
                    }
                }
                Map<Long, Long> newIds = new LinkedHashMap<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, status, opened_by, due_by, due, "
                                + "deferred_until, proofs, late_entry, reminded_on, tags, void_reason, edited_by, terms, "
                                + "corrects, split_from, stated, stated_due, escalated, waived, proof_photos, held, due_by_set) "
                                + "SELECT ?, ?, amount, claim_date, note, status, opened_by, due_by, due, deferred_until, proofs, "
                                + "late_entry, reminded_on, tags, void_reason, edited_by, terms, corrects, split_from, "
                                + "stated, stated_due, escalated, waived, proof_photos, held, due_by_set "
                                + "FROM claim WHERE id = ?",
                        Statement.RETURN_GENERATED_KEYS)) {
                    for (Moved m : claims) {
                        ps.setString(1, to);
                        ps.setLong(2, newId);
                        ps.setLong(3, m.id());
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            newIds.put(m.id(), keys.getLong(1));
                        }
                    }
                }
                // Numbers: the other sheet's next, in the order the claims were opened.
                List<Moved> numbered = new ArrayList<>(claims.stream().filter(Moved::numbered).toList());
                numbered.sort(java.util.Comparator.comparing(Moved::openedOn).thenComparingLong(Moved::id));
                Map<String, String> renumbered = new java.util.HashMap<>();
                for (Moved m : numbered) {
                    String oldNumber;
                    LocalDate dueBy;
                    try (PreparedStatement ps = c.prepareStatement("SELECT number, due_by FROM claim WHERE id = ?")) {
                        ps.setLong(1, m.id());
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            oldNumber = rs.getString(1);
                            dueBy = rs.getDate(2).toLocalDate();
                        }
                    }
                    String number = ClaimController.nextNumber(c, to, dueBy);
                    renumbered.put(oldNumber, number);
                    try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET number = ? WHERE id = ?")) {
                        ps.setString(1, number);
                        ps.setLong(2, newIds.get(m.id()));
                        ps.executeUpdate();
                    }
                }
                // A correction or split names a claim by number: the new number when it came along, none otherwise.
                for (String column : List.of("corrects", "split_from")) {
                    for (long id : newIds.values()) {
                        String named;
                        try (PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM claim WHERE id = ?")) {
                            ps.setLong(1, id);
                            try (ResultSet rs = ps.executeQuery()) {
                                rs.next();
                                named = rs.getString(1);
                            }
                        }
                        if (named != null) {
                            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET " + column + " = ? WHERE id = ?")) {
                                ps.setString(1, renumbered.get(named));
                                ps.setLong(2, id);
                                ps.executeUpdate();
                            }
                        }
                    }
                }
                // Logs, comments, lines and tags go with the claims.
                for (Map.Entry<Long, Long> e : newIds.entrySet()) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO claim_log (sheet_id, claim_id, status, by_user, on_date, due) "
                                    + "SELECT ?, ?, status, by_user, on_date, due FROM claim_log WHERE claim_id = ? AND sheet_id = ? ORDER BY id")) {
                        ps.setString(1, to);
                        ps.setLong(2, e.getValue());
                        ps.setLong(3, e.getKey());
                        ps.setString(4, sheet);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO claim_comment (sheet_id, claim_id, by_user, on_date, text) "
                                    + "SELECT ?, ?, by_user, on_date, text FROM claim_comment WHERE claim_id = ? AND sheet_id = ? ORDER BY id")) {
                        ps.setString(1, to);
                        ps.setLong(2, e.getValue());
                        ps.setLong(3, e.getKey());
                        ps.setString(4, sheet);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) "
                                    + "SELECT ?, ?, label, qty, unit FROM claim_line WHERE claim_id = ? AND sheet_id = ? ORDER BY id")) {
                        ps.setString(1, to);
                        ps.setLong(2, e.getValue());
                        ps.setLong(3, e.getKey());
                        ps.setString(4, sheet);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement("SELECT tags FROM claim WHERE id = ?")) {
                        ps.setLong(1, e.getValue());
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            ClaimController.useTags(c, to, rs.getString(1));
                        }
                    }
                }

                // The person leaves this sheet entirely.
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM claim_log WHERE sheet_id = ? AND claim_id IN (SELECT id FROM claim WHERE person_id = ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM claim_comment WHERE sheet_id = ? AND claim_id IN (SELECT id FROM claim WHERE person_id = ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM claim_line WHERE sheet_id = ? AND claim_id IN (SELECT id FROM claim WHERE person_id = ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
                for (String sql : List.of(
                        "DELETE FROM claim_share WHERE person_id = ?",
                        "DELETE FROM claim_share WHERE claim_id IN (SELECT id FROM claim WHERE person_id = ?)",
                        "DELETE FROM claim WHERE person_id = ?",
                        "DELETE FROM pool_member WHERE person_id = ?",
                        "DELETE FROM crew_member WHERE person_id = ?",
                        // A crew they lead stays, without a lead.
                        "UPDATE crew SET lead_id = NULL WHERE lead_id = ?",
                        "DELETE FROM period_person_total WHERE person_id = ?",
                        "DELETE FROM period_opening WHERE person_id = ?",
                        "DELETE FROM statement WHERE person_id = ?",
                        "DELETE FROM person WHERE id = ?")) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setLong(1, personId);
                        ps.executeUpdate();
                    }
                }

                Audit.change("PERSON_TRANSFERRED", sheet, user, "name=" + name, "to=" + to);
                Rollup.audit(c, sheet, user, beforeHere);
                Audit.change("PERSON_TRANSFERRED", to, user, "name=" + name, "from=" + sheet);
                if (into != null) {
                    for (String alias : aliases) {
                        addAliasOnce(c, to, intoId, alias);
                    }
                    absorb(c, to, newId, intoId, name);
                    Audit.change("PERSON_MERGED", to, user, "from=" + name, "into=" + into.get("name"));
                }
                Rollup.audit(c, to, user, beforeThere);
                return into == null ? newId : intoId;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/watch — the signed-in user starts watching the person,
     * or stops when they already watch them. Answers the person with {@code watched} for that user.
     */
    public static void watch(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                int removed;
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM person_watch WHERE sheet_id = ? AND person_id = ? AND user_name = ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, user);
                    removed = ps.executeUpdate();
                }
                if (removed == 0) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO person_watch (sheet_id, person_id, user_name) VALUES (?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setLong(2, personId);
                        ps.setString(3, user);
                        ps.executeUpdate();
                    }
                }
                boolean watched = removed == 0;
                Audit.change(watched ? "PERSON_WATCHED" : "PERSON_UNWATCHED", sheet, user,
                        "name=" + current.get("name"));
                c.commit();
                current.put("watched", watched);
                ctx.json(current);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The ids of the people on the sheet the user watches. */
    private static Set<Long> watchedBy(Connection c, String sheet, String user) throws SQLException {
        Set<Long> ids = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id FROM person_watch WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /**
     * Writes one NOTIFY line per user watching the person, in the order they started watching, for
     * their claim numbered {@code number} that was just settled, approved or re-settled.
     */
    static void notifyWatchers(Connection c, String sheet, String user, long personId, String personName,
            String number) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_name FROM person_watch WHERE sheet_id = ? AND person_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Audit.change("NOTIFY", sheet, user, "user=" + rs.getString(1), "person=" + personName,
                            "number=" + number);
                }
            }
        }
    }

    /** The person with the ids of their patrons put in. */
    private static Map<String, Object> withPatrons(Connection c, String sheet, Map<String, Object> person)
            throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT patron_id FROM person_patron WHERE sheet_id = ? AND person_id = ? ORDER BY seq, patron_id")) {
            ps.setString(1, sheet);
            ps.setLong(2, (Long) person.get("id"));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        person.put("patrons", ids);
        return person;
    }

    /** The patron ids of each person on the sheet. */
    private static Map<Long, List<Long>> patronsOn(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> patrons = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY person_id, seq, patron_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    patrons.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return patrons;
    }

    /**
     * Refuses (409, reason PERSON_RETIRED) a claim dated after the person's retirement date, or after
     * the from-date and before the to-date of one of their past retirements.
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
                        throw new ConflictResponse("The person is retired from " + retired.toLocalDate(),
                                Map.of("reason", "PERSON_RETIRED"));
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_retirement WHERE person_id = ? AND sheet_id = ? "
                        + "AND from_date < ? AND to_date > ? ORDER BY from_date, id")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(date));
            ps.setDate(4, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("The person was retired from " + rs.getDate(1).toLocalDate()
                            + " to " + rs.getDate(2).toLocalDate(), Map.of("reason", "PERSON_RETIRED"));
                }
            }
        }
    }

    private static void stale(Context ctx, Map<String, Object> current) {
        if (current == null) {
            throw new NotFoundResponse("No such person");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "stale");
        body.put("message", "Someone else has saved this person since it was opened");
        body.put("person", current);
        ctx.status(409).json(body);
    }

    /** The person as stored now, or null when there is no such person on the sheet. */
    private static Map<String, Object> find(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? withGrades(c, sheet, withPatrons(c, sheet, person(rs))) : null;
            }
        }
    }

    private static int version(Context ctx) {
        Object v = ctx.bodyAsClass(Map.class).get("version");
        try {
            return v instanceof Number n ? n.intValue() : Integer.parseInt(text(v));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("The version of the person being edited is required");
        }
    }

    private static final String NAME_IN_USE = "That name is already in use on this sheet";

    /** Refuses a name another person on the sheet already has, ignoring case (names are stored trimmed). */
    private static void requireUniqueName(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(NAME_IN_USE);
                }
            }
        }
        requireNoAlias(c, sheet, name);
        requireNotInTree(c, sheet, name, exceptId);
    }

    /** Refuses a name or alias used, as names are compared, as a name or alias on any other sheet of the sheet's tree. */
    private static void requireNotInTree(Connection c, String sheet, String name, Long exceptId) throws SQLException {
        if (treeNames(c, sheet, exceptId == null ? -1 : exceptId).contains(name.trim().toLowerCase(java.util.Locale.ROOT))) {
            throw new ConflictResponse("That name is already in use on a sheet of this sheet's tree");
        }
    }

    /** Whether the person's name or one of their aliases is used on another sheet of the tree. */
    @SuppressWarnings("unchecked")
    private static boolean clashes(Set<String> treeNames, Map<String, Object> p) {
        if (treeNames.isEmpty()) {
            return false;
        }
        if (treeNames.contains(String.valueOf(p.get("name")).toLowerCase(java.util.Locale.ROOT))) {
            return true;
        }
        for (String alias : (List<String>) p.get("aliases")) {
            if (treeNames.contains(alias.toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The names and aliases (lower-cased) used on the other sheets of the sheet's tree: its ancestors
     * and its descendants, among the sheets that exist. The tree is read from the store itself, so an
     * as-of screen (whose copy holds only this sheet) sees it too.
     */
    static Set<String> treeNames(Connection c, String sheet) throws SQLException {
        return treeNames(c, sheet, -1);
    }

    /** As {@link #treeNames(Connection, String)}, leaving out the names of the one person (-1: none). */
    private static Set<String> treeNames(Connection c, String sheet, long exceptId) throws SQLException {
        if (Database.dataSource() == Database.store()) {
            return treeNamesIn(c, sheet, exceptId);
        }
        try (Connection live = Database.store().getConnection()) {
            return treeNamesIn(live, sheet, exceptId);
        }
    }

    private static Set<String> treeNamesIn(Connection c, String sheet, long exceptId) throws SQLException {
        Set<String> tree = new java.util.LinkedHashSet<>();
        Set<String> seen = new java.util.HashSet<>(List.of(sheet));
        for (String at = RateController.parentOf(c, sheet); at != null && seen.add(at); at = RateController.parentOf(c, at)) {
            tree.add(at);
        }
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        Set<String> visited = new java.util.HashSet<>(List.of(sheet));
        while (!todo.isEmpty()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
                ps.setString(1, todo.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (visited.add(child)) {
                            tree.add(child);
                            todo.add(child);
                        }
                    }
                }
            }
        }
        tree.remove(sheet);
        Set<String> names = new java.util.HashSet<>();
        for (String other : tree) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name_key FROM person WHERE sheet_id = ? AND id <> ?"
                            + " UNION SELECT alias_key FROM person_alias WHERE sheet_id = ? AND person_id <> ?")) {
                ps.setString(1, other);
                ps.setLong(2, exceptId);
                ps.setString(3, other);
                ps.setLong(4, exceptId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        names.add(rs.getString(1));
                    }
                }
            }
        }
        return names;
    }

    /** Refuses a name or alias equal, as names are compared, to an alias any person on the sheet has. */
    private static void requireNoAlias(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(NAME_IN_USE);
                }
            }
        }
    }

    /** The aliases of each person on the sheet (or of the one person), sorted as names are compared. */
    private static Map<Long, List<String>> aliasesOn(Connection c, String sheet, Long personId) throws SQLException {
        Map<Long, List<String>> aliases = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, alias FROM person_alias WHERE sheet_id = ?"
                        + (personId == null ? "" : " AND person_id = ?") + " ORDER BY alias_key, alias")) {
            ps.setString(1, sheet);
            if (personId != null) {
                ps.setLong(2, personId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return aliases;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/aliases {alias} — gives the person another name they go
     * by. Refuses a blank alias (400) and one equal, as names are compared, to any name or alias on the
     * sheet (409).
     */
    public static void addAlias(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String user = text(ctx.header("X-User"));
        String alias = text(ctx.bodyAsClass(Map.class).get("alias"));
        if (alias.isEmpty()) {
            throw new BadRequestResponse("An alias is required");
        }
        if (alias.length() > 200) {
            throw new BadRequestResponse("The alias is too long");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Map<String, Object> current = find(c, sheet, personId);
                if (current == null) {
                    throw new NotFoundResponse("No such person");
                }
                requireUniqueName(c, sheet, alias, null);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, alias);
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse(NAME_IN_USE);
                    }
                    throw e;
                }
                Map<String, Object> saved = find(c, sheet, personId);
                Audit.change("PERSON_ALIAS_ADDED", sheet, user, "name=" + current.get("name"), "alias=" + alias);
                c.commit();
                saved.put("watched", watchedBy(c, sheet, user).contains(personId));
                ctx.json(saved);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private static final String CONTACT_IN_USE = "That contact is already in use on this sheet";

    /** Refuses a contact (as stored: trimmed, lower-cased) another person on the sheet already has; null is none. */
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

    /** A write refused by the store: a duplicate name or contact (lost race) is a conflict, anything else a bad request. */
    private static RuntimeException failure(SQLException e, String otherwise) {
        if ("23505".equals(e.getSQLState())) {
            String m = String.valueOf(e.getMessage()).toUpperCase();
            return new ConflictResponse(m.contains("PERSON_SHEET_CONTACT") ? CONTACT_IN_USE : NAME_IN_USE);
        }
        return new BadRequestResponse(otherwise);
    }

    private record Fields(String name, String grade, Integer terms, String contact) {
    }

    private static Fields fields(Context ctx) {
        return fields(ctx.bodyAsClass(Map.class));
    }

    /** The person form's fields read from a body by the form's rules. */
    private static Fields fields(Map<?, ?> body) {
        String name = text(body.get("name"));
        String grade = text(body.get("grade"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        if (!IS_GRADE.test(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        String termsText = text(body.get("terms"));
        Integer terms = null;
        if (!termsText.isEmpty()) {
            try {
                terms = Integer.parseInt(termsText);
            } catch (NumberFormatException e) {
                terms = -1;
            }
            if (terms < 0) {
                throw new BadRequestResponse("The terms must be a whole number of days, 0 or more");
            }
        }
        String contact = text(body.get("contact")).toLowerCase(java.util.Locale.ROOT);
        if (contact.length() > 200) {
            throw new BadRequestResponse("The contact is too long");
        }
        return new Fields(name, grade, terms, contact.isEmpty() ? null : contact);
    }

    private static String sheet(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty() || text(ctx.header("X-User")).isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return sheet;
    }

    /** The person's own terms in force on the sheet's today: the latest dated ones on or before it, else their terms from the beginning of time. */
    private static final String TERMS_TODAY =
            "CASE WHEN EXISTS (SELECT 1 FROM person_terms t WHERE t.person_id = person.id AND t.from_date <= "
                    + "(SELECT COALESCE(s.today, CURRENT_DATE) FROM sheet s WHERE s.id = person.sheet_id)) "
                    + "THEN (SELECT t.terms FROM person_terms t WHERE t.person_id = person.id AND t.from_date <= "
                    + "(SELECT COALESCE(s.today, CURRENT_DATE) FROM sheet s WHERE s.id = person.sheet_id) "
                    + "ORDER BY t.from_date DESC LIMIT 1) ELSE person.terms END";

    /** The person's flag reason while in force on the sheet's today (null otherwise). */
    private static final String FLAG_TODAY =
            "CASE WHEN person.flag_until >= (SELECT COALESCE(s.today, CURRENT_DATE) FROM sheet s WHERE s.id = person.sheet_id) "
                    + "THEN person.flag_reason END";

    private static final String COLUMNS =
            "id, name, version, statement_count, stated_total, statement_date, retired_from, " + TERMS_TODAY
                    + ", contact, transferred_from, tags, " + FLAG_TODAY + ", approver";


    /** A person read from a row of {@link #COLUMNS}; their grades are put in by the caller. */
    private static Map<String, Object> person(ResultSet rs) throws SQLException {
        Date date = rs.getDate(6);
        Date retired = rs.getDate(7);
        Map<String, Object> p = person(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4),
                rs.getBigDecimal(5), date == null ? null : date.toLocalDate());
        p.put("retiredFrom", retired == null ? null : retired.toLocalDate().toString());
        p.put("terms", (Integer) rs.getObject(8));
        p.put("contact", rs.getString(9));
        p.put("transferredFrom", rs.getString(10));
        String tags = rs.getString(11);
        p.put("tags", tags == null ? List.of() : List.of(tags.split(",")));
        p.put("flag", rs.getString(12));
        p.put("approver", rs.getString(13));
        return p;
    }

    /** A grade recorded for a person from a date; a null from-date is the beginning of time. */
    record Dated(LocalDate from, String grade) {
    }

    /** Records the person's grade from the date (null: the beginning of time), replacing one recorded from it. */
    private static void recordGrade(Connection c, String sheet, long personId, LocalDate from, String grade)
            throws SQLException {
        // Recording a grade is choosing it: a retired grade cannot be chosen.
        GradeController.refuseIfRetired(c, sheet, grade);
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_grade WHERE person_id = ? AND sheet_id = ? AND "
                        + (from == null ? "from_date IS NULL" : "from_date = ?"))) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            if (from != null) {
                ps.setDate(3, Date.valueOf(from));
            }
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_grade (sheet_id, person_id, from_date, grade) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, from == null ? null : Date.valueOf(from));
            ps.setString(4, grade);
            ps.executeUpdate();
        }
    }

    private static final String GRADE_ORDER = " ORDER BY from_date NULLS FIRST";

    /** The grades recorded for each person on the sheet, earliest from-date first. */
    static Map<Long, List<Dated>> gradesOn(Connection c, String sheet) throws SQLException {
        Map<Long, List<Dated>> grades = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, from_date, grade FROM person_grade WHERE sheet_id = ?" + GRADE_ORDER)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(2);
                    grades.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Dated(from == null ? null : from.toLocalDate(), rs.getString(3)));
                }
            }
        }
        return grades;
    }

    /** The grades recorded for the person, earliest from-date first. */
    static List<Dated> gradesOf(Connection c, long personId) throws SQLException {
        List<Dated> grades = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, grade FROM person_grade WHERE person_id = ?" + GRADE_ORDER)) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(1);
                    grades.add(new Dated(from == null ? null : from.toLocalDate(), rs.getString(2)));
                }
            }
        }
        return grades;
    }

    /** The grade in force on the date among grades listed earliest first; null when none is. */
    static String gradeOn(List<Dated> grades, LocalDate date) {
        String found = null;
        for (Dated d : grades) {
            if (d.from() == null || !d.from().isAfter(date)) {
                found = d.grade();
            }
        }
        return found;
    }

    /** The person's own terms in force on the date: the latest dated ones on or before it, else their terms from the beginning of time. */
    static Integer termsOn(Connection c, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT terms FROM person_terms WHERE person_id = ? AND from_date <= ? ORDER BY from_date DESC LIMIT 1")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return (Integer) rs.getObject(1);
                }
            }
        }
        return termsOf(c, personId);
    }

    /** Records the person's own terms from the date (null terms: none), replacing those recorded from it. */
    private static void recordTerms(Connection c, String sheet, long personId, LocalDate from, Integer terms)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM person_terms WHERE person_id = ? AND sheet_id = ? AND from_date = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_terms (sheet_id, person_id, from_date, terms) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(from));
            ps.setObject(4, terms, java.sql.Types.INTEGER);
            ps.executeUpdate();
        }
    }

    /** The person's own terms from the beginning of time in days, or null when they have none. */
    static Integer termsOf(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? (Integer) rs.getObject(1) : null;
            }
        }
    }

    /**
     * The terms a claim of the person created now is due by: those in force on the day it is created
     * (the sheet's today) — the person's own, else those of the grade they have that day, else the
     * sheet's, each looked up on that day.
     */
    static int claimTerms(Connection c, String sheet, long personId) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Integer own = termsOn(c, personId, today);
        return own != null ? own : SettingsController.termsOf(c, sheet, gradeOn(c, personId, today), today);
    }

    /** The person's grade in force on the date. */
    static String gradeOn(Connection c, long personId, LocalDate date) throws SQLException {
        return gradeOn(gradesOf(c, personId), date);
    }

    /** Puts in the person's grade in force today and their recorded grades ({grade, from}). */
    private static void putGrades(Map<String, Object> p, List<Dated> grades, LocalDate today) {
        p.put("grade", gradeOn(grades, today));
        List<Map<String, Object>> list = new ArrayList<>();
        for (Dated d : grades) {
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("grade", d.grade());
            g.put("from", d.from() == null ? null : d.from().toString());
            list.add(g);
        }
        p.put("grades", list);
    }

    private static Map<String, Object> withGrades(Connection c, String sheet, Map<String, Object> p)
            throws SQLException {
        putGrades(p, gradesOf(c, (Long) p.get("id")), SheetController.today(c, sheet));
        p.put("holds", holdsOn(c, sheet, (Long) p.get("id")).getOrDefault((Long) p.get("id"), List.of()));
        p.put("retirements", retirementsOn(c, sheet, (Long) p.get("id")).getOrDefault((Long) p.get("id"), List.of()));
        p.put("aliases", aliasesOn(c, sheet, (Long) p.get("id")).getOrDefault((Long) p.get("id"), List.of()));
        p.put("clashing", clashes(treeNames(c, sheet), p));
        p.put("snapshots", Rollup.snapshotLines(c, sheet, (Long) p.get("id")).getOrDefault((Long) p.get("id"), List.of()));
        p.put("statements", statementLines(c, sheet, (Long) p.get("id")).getOrDefault((Long) p.get("id"), List.of()));
        return p;
    }

    /**
     * Each person's statement lines, one per statement still standing (a cancelled one is deleted),
     * oldest first by date (then in the order kept), as {@code <date> <due-total>}; statements brought
     * over by a merge or a transfer sort among them by date.
     */
    private static Map<Long, List<String>> statementLines(Connection c, String sheet, Long personId)
            throws SQLException {
        Map<Long, List<String>> lines = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.person_id, s.statement_date, s.stated_total FROM statement s "
                        + "JOIN person p ON p.id = s.person_id WHERE p.sheet_id = ?"
                        + (personId == null ? "" : " AND p.id = ?")
                        + " ORDER BY s.person_id, s.seq")) {
            ps.setString(1, sheet);
            if (personId != null) {
                ps.setLong(2, personId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal total = rs.getBigDecimal(3);
                    lines.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getDate(2).toLocalDate()
                            + " " + (total == null ? "n/a" : total.setScale(2).toPlainString()));
                }
            }
        }
        return lines;
    }

    /** A person; the stated total and date are those of their last statement (null before the first). */
    private static Map<String, Object> person(long id, String name, int version, int statementCount,
            BigDecimal statedTotal, LocalDate statementDate) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        p.put("name", name);
        p.put("grade", null);
        p.put("grades", List.of());
        p.put("version", version);
        p.put("statementCount", statementCount);
        p.put("statedTotal", statedTotal == null ? null : statedTotal.setScale(2).toPlainString());
        p.put("statementDate", statementDate == null ? null : statementDate.toString());
        p.put("retiredFrom", null);
        p.put("terms", null);
        p.put("contact", null);
        p.put("transferredFrom", null);
        p.put("tags", List.of());
        p.put("flag", null);
        p.put("approver", null);
        p.put("holds", List.of());
        p.put("retirements", List.of());
        p.put("patrons", List.of());
        p.put("aliases", List.of());
        p.put("clashing", false);
        p.put("snapshots", List.of());
        return p;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
