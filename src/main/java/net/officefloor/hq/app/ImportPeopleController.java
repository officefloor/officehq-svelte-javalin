package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * The people import box: lines of {@code name,grade,terms,contact} (terms and contact may be absent
 * or blank; blank lines are skipped). A blank grade is the sheet's default grade (A while it is blank). Every line is checked first with the person form's rules, and a
 * name or contact given twice in the paste (regardless of case) is refused; if any line fails nothing
 * is stored and no audit record is written. A line whose name matches a person on the sheet (by name
 * or alias, regardless of case) updates that person as the person form would save them: the grade from
 * the sheet's today, and the terms and contact when the line gives them (PERSON_EDITED). Every other
 * line adds a person, as the person form adds them (PERSON_ADDED).
 */
public final class ImportPeopleController {

    private static final int MAX_LINES = 1000;

    private ImportPeopleController() {
    }

    /** Body of POST /api/sheets/{id}/import-people. */
    public record ImportRequest(String text) {
    }

    /**
     * An import done: how many people it added and how many it updated, and those people as they now
     * show, in the order of the lines.
     */
    public record Imported(int added, int updated, List<PersonController.Person> people) {
    }

    /** POST /api/sheets/{id}/import-people — add or update a person for every line, or none. */
    public static void importPeople(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        ImportRequest body = ctx.bodyAsClass(ImportRequest.class);
        List<Line> parsed = parse(body == null ? null : body.text());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                LocalDate today = SheetController.today(c, sheet); // refuses an unknown sheet
                String defaultGrade = SettingsController.defaultGrade(c, sheet);
                List<PersonController.PersonRequest> lines = new ArrayList<>();
                for (Line line : parsed) {
                    PersonController.PersonRequest r = line.request();
                    lines.add(line.blankGrade()
                            ? new PersonController.PersonRequest(r.name(), defaultGrade, r.version(), r.gradeFrom(),
                                    r.terms(), r.contact(), r.tags(), r.termsFrom())
                            : r);
                }
                // Each line's person on the sheet (by name or alias, as names are compared); null: a new person.
                List<PersonController.Person> matched = new ArrayList<>();
                Set<Long> seen = new HashSet<>();
                for (PersonController.PersonRequest line : lines) {
                    Long id = PersonController.findByNameOrAlias(c, sheet, line.name());
                    PersonController.Person current = id == null ? null : PersonController.lockPerson(c, sheet, id);
                    // a retired grade is refused, unless it is the grade an updated person already shows
                    if (current == null || !line.grade().equals(current.grade())) {
                        Grades.refuseRetired(c, sheet, line.grade());
                    }
                    if (current == null) {
                        PersonController.refuseNameInUse(c, sheet, line.name(), null);
                        PersonController.refuseContactInUse(c, sheet, line.contactKey(), null);
                    } else {
                        if (!seen.add(current.id())) {
                            throw new ConflictResponse("The person " + current.name() + " is given twice in the paste");
                        }
                        // as the person form refuses a save of a person whose name or alias clashes in the tree
                        PersonController.refuseNameInUse(c, sheet, current.name(), current.id());
                        for (String alias : current.aliases()) {
                            PersonController.refuseNameInTree(c, sheet, alias);
                        }
                        PersonController.refuseContactInUse(c, sheet, line.contactKey(), current.id());
                    }
                    matched.add(current);
                }
                List<String> audit = new ArrayList<>();
                List<PersonController.Person> people = new ArrayList<>();
                int added = 0;
                int updated = 0;
                for (int i = 0; i < lines.size(); i++) {
                    PersonController.PersonRequest line = lines.get(i);
                    PersonController.Person current = matched.get(i);
                    Rollup.Snapshot before = Rollup.take(c, sheet);
                    if (current == null) {
                        long id;
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO person (sheet_id, name, grade, terms, contact, list_pos) VALUES (?, ?, ?, ?, ?, "
                    + "(SELECT COALESCE(MAX(e.list_pos), 0) + 1 FROM person e WHERE e.sheet_id = ?))",
                                Statement.RETURN_GENERATED_KEYS)) {
                            ps.setString(1, sheet);
                            ps.setString(2, line.name());
                            ps.setString(3, line.grade());
                            ps.setObject(4, line.termsDays(), java.sql.Types.INTEGER);
                            ps.setString(5, line.contactKey());
                            ps.setString(6, sheet);
                            PersonController.insertOrUpdate(ps);
                            try (ResultSet keys = ps.getGeneratedKeys()) {
                                keys.next();
                                id = keys.getLong(1);
                            }
                        }
                        audit.add(PersonController.addedEntry(sheet, user, line));
                        audit.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                        people.add(new PersonController.Person(id, line.name(), line.grade(), 0, 0, null, null, null,
                                false, Grades.history(line.grade(), null), List.of(), line.termsDays(),
                                line.contactKey(), List.of(), false, null, List.of(), List.of(), List.of(), List.of(), null, null, null));
                        added++;
                    } else {
                        Integer firstTerms = PersonTerms.first(c, current.id());
                        Integer terms = line.termsDays() == null ? firstTerms : line.termsDays();
                        String contact = line.contactKey() == null ? current.contact() : line.contactKey();
                        try (PreparedStatement ps = c.prepareStatement(
                                "UPDATE person SET version = ?, terms = ?, contact = ? WHERE id = ? AND sheet_id = ?")) {
                            ps.setLong(1, current.version() + 1);
                            ps.setObject(2, terms, java.sql.Types.INTEGER);
                            ps.setString(3, contact);
                            ps.setLong(4, current.id());
                            ps.setString(5, sheet);
                            PersonController.insertOrUpdate(ps);
                        }
                        // as the person form with a blank from-date: a grade left as it shows records nothing
                        if (!line.grade().equals(current.grade())) {
                            Grades.record(c, current.id(), today, line.grade());
                        }
                        PersonController.Person saved = PersonController.lockPerson(c, sheet, current.id());
                        List<String> fields = new ArrayList<>(List.of("name=" + saved.name(), "grade=" + saved.grade()));
                        if (!Objects.equals(terms, firstTerms)) {
                            fields.add("terms=" + (saved.terms() == null ? "" : saved.terms()));
                        }
                        if (!Objects.equals(contact, current.contact())) {
                            fields.add("contact=" + (contact == null ? "" : contact));
                        }
                        audit.add(Audit.entry("PERSON_EDITED", sheet, user, fields.toArray(String[]::new)));
                        audit.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                        people.add(saved);
                        updated++;
                    }
                }
                Audit.commitAndRecord(c, audit);
                ctx.status(201).json(new Imported(added, updated, people));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** A pasted line as checked; {@code blankGrade} when it gave no grade (it takes the sheet's default). */
    private record Line(PersonController.PersonRequest request, boolean blankGrade) {
    }

    /**
     * The pasted lines, each checked with the person form's rules (a blank grade checked as A, and
     * marked to take the sheet's default grade); blank lines are skipped.
     */
    private static List<Line> parse(String text) {
        if (text == null || text.isBlank()) {
            throw new BadRequestResponse("Paste at least one line of name,grade,terms,contact");
        }
        List<Line> lines = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Set<String> contacts = new HashSet<>();
        int number = 0;
        for (String raw : text.split("\\r?\\n")) {
            number++;
            if (raw.isBlank()) {
                continue;
            }
            String[] f = raw.split(",", 4);
            if (f.length < 2) {
                throw new BadRequestResponse("Line " + number + " needs at least a name and a grade");
            }
            boolean blankGrade = f[1].isBlank();
            PersonController.PersonRequest line;
            try {
                line = PersonController.valid(new PersonController.PersonRequest(f[0], blankGrade ? "A" : f[1].trim(), null, null,
                        f.length > 2 ? f[2] : null, f.length > 3 ? f[3] : null));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("Line " + number + ": " + e.getMessage());
            }
            if (!names.add(line.name().toLowerCase(Locale.ROOT))) {
                throw new ConflictResponse("The name " + line.name() + " is given twice in the paste");
            }
            if (line.contactKey() != null && !contacts.add(line.contactKey())) {
                throw new ConflictResponse("The contact " + line.contactKey() + " is given twice in the paste");
            }
            lines.add(new Line(line, blankGrade));
            if (lines.size() > MAX_LINES) {
                throw new BadRequestResponse("At most " + MAX_LINES + " lines can be imported at once");
            }
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,grade,terms,contact");
        }
        return lines;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
