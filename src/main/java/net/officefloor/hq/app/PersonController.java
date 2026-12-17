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

/**
 * People on a sheet: each has a name (required, kept as typed) and a grade (A, B or C). They are
 * listed in the order they were added.
 */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    record Person(long id, String name, String grade) {
    }

    /** GET /api/sheets/{id}/people — every person on the sheet, in the order added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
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

    /** POST /api/sheets/{id}/people {name, grade} — add a person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        Fields f = fields(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // the sheet must exist
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, f.name());
                ps.setString(3, f.grade());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ctx.status(201).json(new Person(keys.getLong(1), f.name(), f.grade()));
                }
            }
        }
    }

    /** POST /api/sheets/{id}/people/{personId} {name, grade} — edit a person. */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Fields f = fields(ctx);
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, f.name());
            ps.setString(2, f.grade());
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("no such person on this sheet");
            }
        }
        ctx.json(new Person(personId, f.name(), f.grade()));
    }

    private record Fields(String name, String grade) {
    }

    private static Fields fields(Context ctx) {
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawName = body.get("name");
        String name = rawName == null ? "" : rawName.toString();
        if (name.isBlank()) {
            throw new BadRequestResponse("name is required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("name is too long");
        }
        Object rawGrade = body.get("grade");
        String grade = rawGrade == null ? "" : rawGrade.toString().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        return new Fields(name, grade);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
