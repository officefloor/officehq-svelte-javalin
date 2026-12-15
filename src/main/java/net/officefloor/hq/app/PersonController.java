package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The people on a sheet: each has a name (required) and a grade (A, B or C). */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    record Person(long id, String name, String grade) {
    }

    record SavePerson(String sheet, String user, String name, String grade) {
    }

    /** GET /api/sheets/{sheet}/people -> [{id, name, grade}] in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Person> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, grade FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(new Person(rs.getLong(1), rs.getString(2), rs.getString(3)));
                }
            }
        }
        ctx.json(people);
    }

    /** POST /api/people {sheet, user, name, grade} -> {id, name, grade}. */
    public static void add(Context ctx) throws SQLException {
        SavePerson body = valid(ctx.bodyAsClass(SavePerson.class));
        SheetController.today(body.sheet()); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, body.sheet());
            ps.setString(2, body.name());
            ps.setString(3, body.grade());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                ctx.json(new Person(keys.getLong(1), body.name(), body.grade()));
            }
        }
    }

    /** POST /api/people/{id} {sheet, user, name, grade} -> {id, name, grade}. */
    public static void update(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        SavePerson body = valid(ctx.bodyAsClass(SavePerson.class));
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, body.name());
            ps.setString(2, body.grade());
            ps.setLong(3, id);
            ps.setString(4, body.sheet());
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("No such person on this sheet");
            }
        }
        ctx.json(new Person(id, body.name(), body.grade()));
    }

    /** The request with its sheet and user trimmed, refused when a required value is missing. */
    private static SavePerson valid(SavePerson body) {
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = body.name() == null ? "" : body.name();
        if (name.isBlank()) {
            throw new BadRequestResponse("A name is required");
        }
        String grade = trimmed(body.grade());
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        return new SavePerson(sheet, user, name, grade);
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
