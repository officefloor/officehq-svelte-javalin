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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The people kept on a sheet: each has a name and a grade (A, B or C). */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** GET /api/sheets/{id}/people — every person on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, grade FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(person(rs.getLong(1), rs.getString(2), rs.getString(3)));
                }
            }
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people {name, grade} — adds a person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        Fields f = fields(ctx);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, f.name);
            ps.setString(3, f.grade);
            try {
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new BadRequestResponse("Load the sheet first");
            }
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                ctx.json(person(keys.getLong(1), f.name, f.grade));
            }
        }
    }

    /** POST /api/sheets/{id}/people/{personId} {name, grade} — edits a person. */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        Fields f = fields(ctx);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, f.name);
            ps.setString(2, f.grade);
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("No such person");
            }
        }
        ctx.json(person(personId, f.name, f.grade));
    }

    private record Fields(String name, String grade) {
    }

    private static Fields fields(Context ctx) {
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String name = text(body.get("name"));
        String grade = text(body.get("grade"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        return new Fields(name, grade);
    }

    private static String sheet(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty() || text(ctx.header("X-User")).isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return sheet;
    }

    private static Map<String, Object> person(long id, String name, String grade) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        p.put("name", name);
        p.put("grade", grade);
        return p;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
