package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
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

/** The people kept on a sheet: each has a name and a grade (A, B or C). */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    public record PersonInput(String name, String grade) {
    }

    public record Person(long id, String name, String grade) {
    }

    /** GET /api/sheets/{id}/people — every person on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(people(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people — adds a person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        PersonInput in = valid(ctx.bodyAsClass(PersonInput.class));
        Person added = Database.transaction(c -> {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            requireUniqueName(c, sheet, in.name(), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, in.name());
                ps.setString(3, in.grade());
                executeUnique(ps);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    Person p = new Person(keys.getLong(1), in.name(), in.grade());
                    audit("PERSON_ADDED", sheet, by, p);
                    return p;
                }
            }
        });
        ctx.status(201).json(added);
    }

    /** POST /api/sheets/{id}/people/{personId} — saves a person's name and grade. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        PersonInput in = valid(ctx.bodyAsClass(PersonInput.class));
        Person saved = Database.transaction(c -> {
            requireUniqueName(c, sheet, in.name(), personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, in.name());
                ps.setString(2, in.grade());
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                if (executeUnique(ps) == 0) {
                    throw new NotFoundResponse("No such person");
                }
            }
            Person p = new Person(personId, in.name(), in.grade());
            audit("PERSON_EDITED", sheet, by, p);
            return p;
        });
        ctx.json(saved);
    }

    private static void audit(String event, String sheet, String by, Person p) {
        Audit.change(event, sheet, by, "name=" + p.name(), "grade=" + p.grade());
    }

    private static PersonInput valid(PersonInput in) {
        String name = in == null || in.name() == null ? "" : in.name().trim();
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        if (name.isBlank()) {
            throw new BadRequestResponse("A name is required");
        }
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        return new PersonInput(name, grade);
    }

    /** Refuses (409) a name already used on the sheet by someone other than {@code self}, ignoring case. */
    private static void requireUniqueName(Connection c, String sheet, String name, Long self) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?))"
                        + (self == null ? "" : " AND id <> ?"))) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            if (self != null) {
                ps.setLong(3, self);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw nameInUse();
                }
            }
        }
    }

    /** Runs an insert or update, turning a clash on the unique name index (a concurrent save) into a 409. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw nameInUse();
            }
            throw e;
        }
    }

    private static ConflictResponse nameInUse() {
        return new ConflictResponse("That name is already in use on this sheet");
    }

    static List<Person> people(Connection c, String sheet) throws SQLException {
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
}
