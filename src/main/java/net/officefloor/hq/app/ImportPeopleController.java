package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The people import box: lines of {@code name,grade,terms,contact} (terms and contact may be absent
 * or blank; blank lines are skipped). Every line is checked first with the person form's rules, and a
 * name or contact given twice in the paste (regardless of case) is refused; if any line fails nothing
 * is stored and no audit record is written. Otherwise each person is added in order, as the person
 * form adds them, with a PERSON_ADDED record each.
 */
public final class ImportPeopleController {

    private static final int MAX_LINES = 1000;

    private ImportPeopleController() {
    }

    /** Body of POST /api/sheets/{id}/import-people. */
    public record ImportRequest(String text) {
    }

    /** An import done: the people it added, in the order of the lines. */
    public record Imported(int added, List<PersonController.Person> people) {
    }

    /** POST /api/sheets/{id}/import-people — add a person for every line, or none. */
    public static void importPeople(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        ImportRequest body = ctx.bodyAsClass(ImportRequest.class);
        List<PersonController.PersonRequest> lines = parse(body == null ? null : body.text());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                SheetController.today(c, sheet); // refuses an unknown sheet
                for (PersonController.PersonRequest line : lines) {
                    PersonController.refuseNameInUse(c, sheet, line.name(), null);
                    PersonController.refuseContactInUse(c, sheet, line.contactKey(), null);
                }
                List<String> audit = new ArrayList<>();
                List<PersonController.Person> added = new ArrayList<>();
                for (PersonController.PersonRequest line : lines) {
                    Rollup.Snapshot before = Rollup.take(c, sheet);
                    long id;
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO person (sheet_id, name, grade, terms, contact) VALUES (?, ?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, sheet);
                        ps.setString(2, line.name());
                        ps.setString(3, line.grade());
                        ps.setObject(4, line.termsDays(), java.sql.Types.INTEGER);
                        ps.setString(5, line.contactKey());
                        PersonController.insertOrUpdate(ps);
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            id = keys.getLong(1);
                        }
                    }
                    audit.add(PersonController.addedEntry(sheet, user, line));
                    audit.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                    added.add(new PersonController.Person(id, line.name(), line.grade(), 0, 0, null, null, null,
                            false, Grades.history(line.grade(), null), List.of(), line.termsDays(),
                            line.contactKey(), List.of(), false));
                }
                Audit.commitAndRecord(c, audit);
                ctx.status(201).json(new Imported(added.size(), added));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The pasted lines, each checked with the person form's rules; blank lines are skipped. */
    private static List<PersonController.PersonRequest> parse(String text) {
        if (text == null || text.isBlank()) {
            throw new BadRequestResponse("Paste at least one line of name,grade,terms,contact");
        }
        List<PersonController.PersonRequest> lines = new ArrayList<>();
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
            PersonController.PersonRequest line;
            try {
                line = PersonController.valid(new PersonController.PersonRequest(f[0], f[1].trim(), null, null,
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
            lines.add(line);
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
