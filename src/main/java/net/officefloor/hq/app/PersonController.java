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

/**
 * People on a sheet: each has a name (required, unique on the sheet regardless of case, stored
 * without surrounding spaces) and a grade (A, B or C).
 */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** A person as the screen shows it. */
    public record Person(long id, String name, String grade, long version) {
    }

    /**
     * Body of POST /api/sheets/{id}/people and PUT /api/sheets/{id}/people/{personId}; on a PUT,
     * {@code version} is the version of the person the editor loaded.
     */
    public record PersonRequest(String name, String grade, Long version) {
    }

    /** Body of a refused save of a person someone else saved since the editor loaded it. */
    public record StaleEdit(String error, Person current) {
    }

    /** GET /api/sheets/{id}/people — everyone on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<Person> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, name, grade, version FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4)));
                }
            }
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people — add a person. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        PersonRequest body = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // refuses an unknown sheet
            refuseNameInUse(c, sheet, body.name(), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, body.name());
                ps.setString(3, body.grade());
                insertOrUpdate(ps);
                long id;
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
                Audit.commitAndRecord(c, Audit.entry("PERSON_ADDED", sheet, user,
                        "name=" + body.name(), "grade=" + body.grade()));
                ctx.status(201).json(new Person(id, body.name(), body.grade(), 0));
            }
        }
    }

    /** PUT /api/sheets/{id}/people/{personId} — change a person's name and grade. */
    public static void update(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest body = valid(ctx.bodyAsClass(PersonRequest.class));
        if (body.version() == null) {
            throw new BadRequestResponse("The version of the person being edited is required");
        }
        long next;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Person current = lockPerson(c, sheet, id);
            if (current == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            if (current.version() != body.version()) {
                // someone else saved this person since the editor loaded it: refuse, store nothing
                c.rollback();
                ctx.status(412).json(new StaleEdit(
                        "Someone else has saved this person since you opened it", current));
                return;
            }
            try {
                refuseNameInUse(c, sheet, body.name(), id);
            } catch (ConflictResponse e) {
                c.rollback();
                throw e;
            }
            next = current.version() + 1;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, grade = ?, version = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, body.name());
                ps.setString(2, body.grade());
                ps.setLong(3, next);
                ps.setLong(4, id);
                ps.setString(5, sheet);
                insertOrUpdate(ps);
            }
            Audit.commitAndRecord(c, Audit.entry("PERSON_EDITED", sheet, user,
                    "name=" + body.name(), "grade=" + body.grade()));
        }
        ctx.json(new Person(id, body.name(), body.grade(), next));
    }

    /** The person as stored, locked for update until the transaction ends; null when there is none. */
    private static Person lockPerson(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4)) : null;
            }
        }
    }

    /** Refuses a name another person on the sheet (other than {@code exceptId}) already has. */
    private static void refuseNameInUse(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("That name is already in use on this sheet");
                }
            }
        }
    }

    /** Runs the write; a name taken concurrently (the unique constraint) is refused as a conflict. */
    private static int insertOrUpdate(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new ConflictResponse("That name is already in use on this sheet");
            }
            throw e;
        }
    }

    /** Checks the request, returning it with the name's surrounding spaces removed. */
    private static PersonRequest valid(PersonRequest body) {
        if (body == null || body.name() == null || body.name().isBlank()) {
            throw new BadRequestResponse("A name is required");
        }
        body = new PersonRequest(body.name().strip(), body.grade(), body.version());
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
