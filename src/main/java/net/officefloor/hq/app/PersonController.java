package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The people on a sheet: listed in the order they were added, added and edited through a form. */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** A person as typed in the form; on an edit, {@code version} is the version the editor loaded. */
    public record PersonForm(String name, String grade, Long version) {
    }

    public record Person(long id, String name, String grade, long version, List<ClaimController.Claim> claims) {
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
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            requireUniqueName(c, sheet, form.name(), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, form.name());
                ps.setString(3, form.grade());
                executeUnique(ps);
                long id;
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
                Audit.change("PERSON_ADDED", sheet, user, "name=" + form.name(), "grade=" + form.grade());
                ctx.status(201).json(new Person(id, form.name(), form.grade(), 0, List.of()));
            }
        });
    }

    public static void update(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        PersonForm form = validate(ctx.bodyAsClass(PersonForm.class));
        Database.inTransaction(c -> {
            Person current = person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (form.version() == null || form.version() != current.version()) {
                // Saved by someone else since the editor loaded it: refuse, and send what is stored now.
                ctx.status(HttpStatus.PRECONDITION_FAILED).json(current);
                return;
            }
            requireUniqueName(c, sheet, form.name(), id);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, grade = ?, version = version + 1"
                            + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, form.name());
                ps.setString(2, form.grade());
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.setLong(5, current.version());
                if (executeUnique(ps) == 0) {
                    // a save that raced past the check above
                    ctx.status(HttpStatus.PRECONDITION_FAILED).json(person(c, sheet, id));
                    return;
                }
                Audit.change("PERSON_EDITED", sheet, user, "name=" + form.name(), "grade=" + form.grade());
                ctx.json(new Person(id, form.name(), form.grade(), current.version() + 1,
                        ClaimController.bySheet(c, sheet).getOrDefault(id, List.of())));
            }
        });
    }

    /** One person as stored now, with their claims; null when not on the sheet. */
    private static Person person(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, grade, version FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new Person(id, rs.getString(1), rs.getString(2), rs.getLong(3),
                        ClaimController.bySheet(c, sheet).getOrDefault(id, List.of()));
            }
        }
    }

    private static PersonForm validate(PersonForm form) {
        String name = form == null || form.name() == null ? "" : form.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        String grade = form.grade() == null ? "" : form.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        return new PersonForm(name, grade, form.version());
    }

    /** Refuse a name already used on the sheet by another person (case-insensitive, trimmed). */
    private static void requireUniqueName(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw nameInUse();
                }
            }
        }
    }

    /** Run an insert or update; a race past {@link #requireUniqueName} is caught by the constraint. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException e) {
            throw nameInUse();
        }
    }

    private static ConflictResponse nameInUse() {
        return new ConflictResponse("That name is already in use on this sheet");
    }

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        var claims = ClaimController.bySheet(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    out.add(new Person(id, rs.getString(2), rs.getString(3), rs.getLong(4), claims.getOrDefault(id, List.of())));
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
