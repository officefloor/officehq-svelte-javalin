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
import java.util.Set;

/** People on a sheet: each has a name (required) and a grade (A, B or C). */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** A person as the screen shows it. */
    public record Person(long id, String name, String grade) {
    }

    /** Body of POST /api/sheets/{id}/people and PUT /api/sheets/{id}/people/{personId}. */
    public record PersonRequest(String name, String grade) {
    }

    /** GET /api/sheets/{id}/people — everyone on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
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

    /** POST /api/sheets/{id}/people — add a person. */
    public static void add(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        PersonRequest body = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses an unknown sheet
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, body.name());
                ps.setString(3, body.grade());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ctx.status(201).json(new Person(keys.getLong(1), body.name(), body.grade()));
                }
            }
        }
    }

    /** PUT /api/sheets/{id}/people/{personId} — change a person's name and grade. */
    public static void update(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest body = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, body.name());
            ps.setString(2, body.grade());
            ps.setLong(3, id);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("No such person");
            }
        }
        ctx.json(new Person(id, body.name(), body.grade()));
    }

    private static PersonRequest valid(PersonRequest body) {
        if (body == null || body.name() == null || body.name().isBlank()) {
            throw new BadRequestResponse("A name is required");
        }
        if (body.name().length() > 200) {
            throw new BadRequestResponse("A name is at most 200 characters");
        }
        if (body.grade() == null || !GRADES.contains(body.grade())) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        return body;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
