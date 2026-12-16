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
import java.util.Map;
import java.util.Set;

/**
 * People on a sheet: each has a name (required, stored trimmed, unique on the sheet without regard
 * to case) and a grade (A, B or C), listed with their claims.
 */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** GET /api/sheets/{id}/people — the sheet's people in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(people(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people — body {@code {"name": ..., "grade": ...}} adds a person. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        PersonRequest body = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, body.name());
                ps.setString(3, body.grade());
                executeUnique(ps);
                Audit.change("PERSON_ADDED", sheet, Audit.user(ctx),
                        "name=" + body.name(), "grade=" + body.grade());
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ctx.status(201).json(new Person(keys.getLong(1), body.name(), body.grade(), 0, List.of()));
                }
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId} — replaces the person's name and grade. The body's
     * {@code version} is the version the editor loaded; the save is refused (409) when someone else
     * has saved the person since.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest raw = ctx.bodyAsClass(PersonRequest.class);
        PersonRequest body = valid(raw);
        if (raw.version() == null) {
            throw new BadRequestResponse("Missing the version of the person being edited.");
        }
        int version = raw.version();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
            ps.setString(1, body.name());
            ps.setString(2, body.grade());
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            ps.setInt(5, version);
            if (executeUnique(ps) == 0) {
                if (exists(c, sheet, personId)) {
                    throw new ConflictResponse(
                            "Someone else has saved this person since you opened it. The form now shows the current values.");
                }
                throw new NotFoundResponse("No such person");
            }
            Audit.change("PERSON_EDITED", sheet, Audit.user(ctx),
                    "name=" + body.name(), "grade=" + body.grade());
            ctx.json(new Person(personId, body.name(), body.grade(), version + 1,
                    ClaimController.claimsBySheet(c, sheet).getOrDefault(personId, List.of())));
        }
    }

    private static boolean exists(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Runs the write, refusing it when the name is already in use on the sheet. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new ConflictResponse("That name is already in use on this sheet.");
            }
            throw e;
        }
    }

    private static PersonRequest valid(PersonRequest body) {
        String name = body == null || body.name() == null ? "" : body.name().trim();
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter a name.");
        }
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("Choose a grade: A, B or C.");
        }
        return new PersonRequest(name, grade, body.version());
    }

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsBySheet(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    out.add(new Person(id, rs.getString(2), rs.getString(3), rs.getInt(4), claims.getOrDefault(id, List.of())));
                }
            }
        }
        return out;
    }

    public record PersonRequest(String name, String grade, Integer version) {
    }

    public record Person(long id, String name, String grade, int version, List<ClaimController.Claim> claims) {
    }
}
