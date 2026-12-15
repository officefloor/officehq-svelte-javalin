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

/** The people on a sheet: adding one and editing one's name and grade. */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** POST /api/sheets/{id}/people with body {"name", "grade"}: adds a person, returns them. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        PersonRequest req = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, req.name());
                ps.setString(3, req.grade());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ctx.json(new Person(keys.getLong(1), req.name(), req.grade()));
                }
            }
        }
    }

    /** POST /api/sheets/{id}/people/{personId} with body {"name", "grade"}: saves a person's edit. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest req = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, req.name());
            ps.setString(2, req.grade());
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("no such person");
            }
        }
        ctx.json(new Person(personId, req.name(), req.grade()));
    }

    /** Everyone on a sheet, in the order they were added. */
    public static List<Person> list(Connection c, String sheet) throws SQLException {
        List<Person> people = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(new Person(rs.getLong(1), rs.getString(2), rs.getString(3)));
                }
            }
        }
        return people;
    }

    private static PersonRequest valid(PersonRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new BadRequestResponse("a name is required");
        }
        if (req.grade() == null || !GRADES.contains(req.grade())) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        return req;
    }

    /** Body of an add or an edit. */
    public record PersonRequest(String name, String grade) {
    }

    /** A person as the screen shows them. */
    public record Person(long id, String name, String grade) {
    }
}
