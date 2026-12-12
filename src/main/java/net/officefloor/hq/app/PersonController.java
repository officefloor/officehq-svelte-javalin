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
                        "SELECT id, name, grade, version FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)));
                }
            }
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people {name, grade} — adds a person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        Fields f = fields(ctx);
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, f.name);
            ps.setString(3, f.grade);
            c.setAutoCommit(false);
            requireUniqueName(c, sheet, f.name, null);
            try {
                ps.executeUpdate();
            } catch (SQLException e) {
                throw failure(e, "Load the sheet first");
            }
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            // Written only once the change has been accepted; committed after the record is kept.
            Audit.change("PERSON_ADDED", sheet, user, "name=" + f.name, "grade=" + f.grade);
            c.commit();
            ctx.json(person(id, f.name, f.grade, 1));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId} {name, grade, version} — edits a person. The version is
     * the one the editor loaded; when someone else has saved the person since, the edit is refused
     * with 409 {error: "stale", person} carrying the person as stored now, and nothing is written.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        Fields f = fields(ctx);
        int version = version(ctx);
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
            ps.setString(1, f.name);
            ps.setString(2, f.grade);
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            ps.setInt(5, version);
            c.setAutoCommit(false);
            Map<String, Object> current = find(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("No such person");
            }
            if (((Integer) current.get("version")) != version) {
                c.rollback();
                stale(ctx, current);
                return;
            }
            requireUniqueName(c, sheet, f.name, personId);
            int updated;
            try {
                updated = ps.executeUpdate();
            } catch (SQLException e) {
                throw failure(e, "Could not save the person");
            }
            if (updated == 0) {
                // Saved by someone else between the read and the write.
                c.rollback();
                stale(ctx, find(c, sheet, personId));
                return;
            }
            Audit.change("PERSON_EDITED", sheet, user, "name=" + f.name, "grade=" + f.grade);
            c.commit();
        }
        ctx.json(person(personId, f.name, f.grade, version + 1));
    }

    private static void stale(Context ctx, Map<String, Object> current) {
        if (current == null) {
            throw new NotFoundResponse("No such person");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "stale");
        body.put("message", "Someone else has saved this person since it was opened");
        body.put("person", current);
        ctx.status(409).json(body);
    }

    /** The person as stored now, or null when there is no such person on the sheet. */
    private static Map<String, Object> find(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)) : null;
            }
        }
    }

    private static int version(Context ctx) {
        Object v = ctx.bodyAsClass(Map.class).get("version");
        try {
            return v instanceof Number n ? n.intValue() : Integer.parseInt(text(v));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("The version of the person being edited is required");
        }
    }

    private static final String NAME_IN_USE = "That name is already in use on this sheet";

    /** Refuses a name another person on the sheet already has, ignoring case (names are stored trimmed). */
    private static void requireUniqueName(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(NAME_IN_USE);
                }
            }
        }
    }

    /** A write refused by the store: a duplicate name (lost race) is a conflict, anything else a bad request. */
    private static RuntimeException failure(SQLException e, String otherwise) {
        if ("23505".equals(e.getSQLState())) {
            return new ConflictResponse(NAME_IN_USE);
        }
        return new BadRequestResponse(otherwise);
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

    private static Map<String, Object> person(long id, String name, String grade, int version) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        p.put("name", name);
        p.put("grade", grade);
        p.put("version", version);
        return p;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
