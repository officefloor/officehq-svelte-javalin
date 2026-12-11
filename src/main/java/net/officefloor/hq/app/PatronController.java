package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * A person's patrons: other people on the same sheet the person names, one at a time, never
 * themselves and never the same person twice, listed in the order named. That order gives each
 * patron their share (100.00 split equally, the remainder to the first named), and the screen
 * derives each person's backing from the patrons' figures weighted by those shares.
 */
public final class PatronController {

    private PatronController() {
    }

    /** One person naming another as their patron. */
    public record Patron(long personId, long patronId) {
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/patrons. */
    public record PatronRequest(Long patronId) {
    }

    /** GET /api/sheets/{id}/patrons — every patron named on the sheet, in the order named. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<Patron> patrons = new ArrayList<>();
        try (Connection c = AsOf.connection(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    patrons.add(new Patron(rs.getLong(1), rs.getLong(2)));
                }
            }
        }
        ctx.json(patrons);
    }

    /** POST /api/sheets/{id}/people/{personId}/patrons — name another person as the person's patron. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        PatronRequest body = ctx.bodyAsClass(PatronRequest.class);
        if (body == null || body.patronId() == null) {
            throw new BadRequestResponse("A patron is required");
        }
        long patronId = body.patronId();
        if (patronId == id) {
            throw new ConflictResponse("A person cannot be their own patron");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            String name = nameOf(c, sheet, id);
            String patron = nameOf(c, sheet, patronId);
            if (name == null || patron == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM person_patron WHERE person_id = ? AND patron_id = ?")) {
                ps.setLong(1, id);
                ps.setLong(2, patronId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("That person is already a patron");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setLong(3, patronId);
                ps.executeUpdate();
            } catch (SQLException e) {
                c.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictResponse("That person is already a patron");
                }
                throw e;
            }
            Audit.commitAndRecord(c, Audit.entry("PATRON_ADDED", sheet, user,
                    "name=" + name, "patron=" + patron));
            ctx.status(201).json(new Patron(id, patronId));
        }
    }

    /** The name of the person on the sheet; null when there is none. */
    private static String nameOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
