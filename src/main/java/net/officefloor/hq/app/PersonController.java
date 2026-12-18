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
 * People on a sheet: each has a name (required) and a grade (A, B or C), listed in the order added,
 * each with their claims (newest first).
 */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** A person as the front end sees it. */
    public record Person(long id, String name, String grade, List<ClaimController.Claim> claims) {
    }

    /** The request body of an add or an edit. */
    public record PersonBody(String name, String grade) {
    }

    /** GET /api/sheets/{id}/people — everyone on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(people(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people — add a person. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        PersonBody body = valid(ctx.bodyAsClass(PersonBody.class));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            requireUniqueName(c, sheet, body.name(), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, body.name());
                ps.setString(3, body.grade());
                executeUnique(ps);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    audit("PERSON_ADDED", sheet, user, body);
                    ctx.status(201).json(new Person(keys.getLong(1), body.name(), body.grade(), List.of()));
                }
            }
        }
    }

    /** POST /api/sheets/{id}/people/{personId} — edit a person. */
    public static void update(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonBody body = valid(ctx.bodyAsClass(PersonBody.class));
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setString(1, body.name());
            ps.setString(2, body.grade());
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            requireUniqueName(c, sheet, body.name(), personId);
            if (executeUnique(ps) == 0) {
                throw new NotFoundResponse("no such person");
            }
            audit("PERSON_EDITED", sheet, user, body);
            ctx.json(new Person(personId, body.name(), body.grade(),
                    ClaimController.claimsByPerson(c, sheet).getOrDefault(personId, List.of())));
        }
    }

    /** Records a person change, once it is written: the event, sheet, user, then name, grade. */
    private static void audit(String event, String sheet, String user, PersonBody body) {
        Audit.record(event + " sheet=" + sheet + " by=" + user + " name=" + body.name() + " grade=" + body.grade());
    }

    private static PersonBody valid(PersonBody body) {
        if (body == null || body.name() == null || body.name().isBlank()) {
            throw new BadRequestResponse("a name is required");
        }
        String grade = body.grade() == null ? "" : body.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("the grade must be A, B or C");
        }
        return new PersonBody(body.name().trim(), grade);
    }

    /** Refuses a name already used on the sheet by someone else (case-insensitive, trimmed). */
    private static void requireUniqueName(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("the name is already in use on this sheet");
                }
            }
        }
    }

    /** Runs an insert or update, turning a clash on the unique name index into a refusal. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) { // unique index violation: a concurrent same name
                throw new ConflictResponse("the name is already in use on this sheet");
            }
            throw e;
        }
    }

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsByPerson(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    out.add(new Person(id, rs.getString(2), rs.getString(3), claims.getOrDefault(id, List.of())));
                }
            }
        }
        return out;
    }
}
