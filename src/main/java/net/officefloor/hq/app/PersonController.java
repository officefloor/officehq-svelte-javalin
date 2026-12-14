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
 * The people on a sheet: each has a name (required, stored trimmed, unique on the sheet without
 * regard to case) and a grade, one of A, B or C.
 */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    record PersonInput(String name, String grade, Integer version) {
    }

    record Person(long id, String name, String grade, int version) {
    }

    /** The body of a refused edit of a person someone else saved since it was loaded. */
    record Stale(String error, Person current) {
    }

    /** GET /api/sheets/{id}/people -> [{id, name, grade, version}] in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Person> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, grade, version FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)));
                }
            }
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people {name, grade} -> {id, name, grade, version}. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PersonInput in = valid(ctx);
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, in.name());
            ps.setString(3, in.grade());
            long id;
            synchronized (Audit.class) {
                executeUnique(ps);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
                Audit.record("PERSON_ADDED sheet=" + sheet + " by=" + user
                        + " name=" + in.name() + " grade=" + in.grade());
            }
            ctx.status(201).json(new Person(id, in.name(), in.grade(), 0));
        }
    }

    /**
     * PUT /api/sheets/{id}/people/{personId} {name, grade, version} -> {id, name, grade, version}.
     * {@code version} is the version the editor loaded; when someone has saved the person since,
     * the edit is refused (409) with {error: "stale", current: {id, name, grade, version}}.
     */
    public static void update(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonInput in = valid(ctx);
        if (in.version() == null) {
            throw new BadRequestResponse("version is required");
        }
        int version = in.version();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
            ps.setString(1, in.name());
            ps.setString(2, in.grade());
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            ps.setInt(5, version);
            synchronized (Audit.class) {
                if (executeUnique(ps) == 0) {
                    Person current = find(c, sheet, personId);
                    if (current == null) {
                        throw new NotFoundResponse("no such person");
                    }
                    ctx.status(409).json(new Stale("stale", current));
                    return;
                }
                Audit.record("PERSON_EDITED sheet=" + sheet + " by=" + user
                        + " name=" + in.name() + " grade=" + in.grade());
            }
        }
        ctx.json(new Person(personId, in.name(), in.grade(), version + 1));
    }

    private static Person find(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)) : null;
            }
        }
    }

    private static PersonInput valid(Context ctx) {
        PersonInput in = ctx.bodyAsClass(PersonInput.class);
        String name = in == null ? null : in.name();
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        if (name == null || name.isBlank()) {
            throw new BadRequestResponse("name is required");
        }
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        return new PersonInput(name.trim(), grade, in.version());
    }

    /** Runs an insert or update of a person, refusing (409) a name already in use on the sheet. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new ConflictResponse("that name is already in use on this sheet");
            }
            throw e;
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
