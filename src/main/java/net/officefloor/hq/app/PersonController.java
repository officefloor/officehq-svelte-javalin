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

/** The people on a sheet: listed in the order they were added, added and edited through a form. */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    public record PersonForm(String name, String grade) {
    }

    public record Person(long id, String name, String grade) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(people(c, sheet));
        }
    }

    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PersonForm form = validate(ctx.bodyAsClass(PersonForm.class));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, form.name());
                ps.setString(3, form.grade());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ctx.status(201).json(new Person(keys.getLong(1), form.name(), form.grade()));
                }
            }
        }
    }

    public static void update(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        PersonForm form = validate(ctx.bodyAsClass(PersonForm.class));
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, form.name());
            ps.setString(2, form.grade());
            ps.setLong(3, id);
            ps.setString(4, sheet);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            ctx.json(new Person(id, form.name(), form.grade()));
        }
    }

    private static PersonForm validate(PersonForm form) {
        String name = form == null || form.name() == null ? "" : form.name();
        if (name.isBlank()) {
            throw new BadRequestResponse("A name is required");
        }
        String grade = form.grade() == null ? "" : form.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        return new PersonForm(name, grade);
    }

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Person(rs.getLong(1), rs.getString(2), rs.getString(3)));
                }
            }
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
