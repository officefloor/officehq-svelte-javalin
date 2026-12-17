package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A person's patrons: other people on the same sheet, named one at a time. A person may not be their
 * own patron (422), nor name the same patron twice (409).
 */
public final class PatronController {

    private PatronController() {
    }

    record Patron(long personId, long patronId) {
    }

    /** GET /api/sheets/{id}/patrons — every patron link on the sheet, each person's in the order named. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Patron> links = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY person_id, named_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    links.add(new Patron(rs.getLong(1), rs.getLong(2)));
                }
            }
        }
        ctx.json(links);
    }

    /** POST /api/sheets/{id}/people/{personId}/patrons {patronId} — name a patron of the person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        long patronId = patronId(ctx);
        Patron added = Database.transaction(c -> {
            PersonController.Person person = PersonController.find(c, sheet, personId);
            PersonController.Person patron = PersonController.find(c, sheet, patronId);
            if (person.id() == patron.id()) {
                throw new HttpResponseException(422, "a person cannot be their own patron");
            }
            if (exists(c, personId, patronId)) {
                throw new ConflictResponse("that patron is already named");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, patronId);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse("that patron is already named");
                    }
                    throw e;
                }
            }
            Audit.recordAndCommit(c, Audit.change("PATRON_ADDED", sheet, user,
                    "name=" + person.name(), "patron=" + patron.name()));
            return new Patron(personId, patronId);
        });
        ctx.status(201).json(added);
    }

    private static boolean exists(Connection c, long personId, long patronId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_patron WHERE person_id = ? AND patron_id = ?")) {
            ps.setLong(1, personId);
            ps.setLong(2, patronId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static long patronId(Context ctx) {
        Object raw = ctx.bodyAsClass(Map.class).get("patronId");
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("patronId is required");
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
