package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The people on a sheet: adding one and editing one's name and grade. */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** POST /api/sheets/{id}/people with body {"name", "grade"}: adds a person, returns them. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        PersonRequest req = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            requireNameFree(c, sheet, req.name(), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, req.name());
                ps.setString(3, req.grade());
                executeUnique(ps);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    long id = keys.getLong(1);
                    Audit.commit(c, Audit.line("PERSON_ADDED", sheet, user,
                            "name", req.name(), "grade", req.grade()));
                    ctx.json(new Person(id, req.name(), req.grade(), List.of()));
                }
            }
        }
    }

    /** POST /api/sheets/{id}/people/{personId} with body {"name", "grade"}: saves a person's edit. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest req = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            requireNameFree(c, sheet, req.name(), personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, req.name());
                ps.setString(2, req.grade());
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                if (executeUnique(ps) == 0) {
                    throw new NotFoundResponse("no such person");
                }
            }
            Audit.commit(c, Audit.line("PERSON_EDITED", sheet, user,
                    "name", req.name(), "grade", req.grade()));
            ctx.json(new Person(personId, req.name(), req.grade(),
                    ClaimController.bySheet(c, sheet).getOrDefault(personId, List.of())));
        }
    }

    /** Everyone on a sheet, in the order they were added. */
    public static List<Person> list(Connection c, String sheet) throws SQLException {
        List<Person> people = new ArrayList<>();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    people.add(new Person(id, rs.getString(2), rs.getString(3), claims.getOrDefault(id, List.of())));
                }
            }
        }
        return people;
    }

    /** Refuses (409) a name another person on the sheet already has, ignoring case. */
    private static void requireNameFree(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String key = nameKey(name);
                while (rs.next()) {
                    if ((exceptId == null || rs.getLong(1) != exceptId) && nameKey(rs.getString(2)).equals(key)) {
                        throw new ConflictResponse("that name is already in use");
                    }
                }
            }
        }
    }

    /** Runs an insert or update, turning a clash on the unique name index into a 409. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new ConflictResponse("that name is already in use");
        }
    }

    private static String nameKey(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    /** Checks the body, returning it with the name's surrounding spaces removed. */
    private static PersonRequest valid(PersonRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new BadRequestResponse("a name is required");
        }
        if (req.grade() == null || !GRADES.contains(req.grade())) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        return new PersonRequest(req.name().strip(), req.grade());
    }

    /** Body of an add or an edit. */
    public record PersonRequest(String name, String grade) {
    }

    /** A person as the screen shows them, with their claims newest first. */
    public record Person(long id, String name, String grade, List<ClaimController.Claim> claims) {
    }
}
