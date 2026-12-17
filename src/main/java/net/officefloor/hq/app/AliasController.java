package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A person's aliases: other names they go by, added one at a time. An alias is stored without
 * surrounding spaces and is required (400). Aliases share the names' uniqueness: an alias equal, as
 * names are compared (without regard to case), to any name or alias on the sheet is refused (409).
 * The quick-add bar and the paste box find a person by an alias as well as by the name.
 */
public final class AliasController {

    private static final String IN_USE = "that name is already in use on this sheet";

    private AliasController() {
    }

    record Alias(long personId, String alias) {
    }

    /** GET /api/sheets/{id}/aliases — every alias on the sheet, by person, each person's sorted as names are compared. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Alias> aliases = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT person_id, alias FROM person_alias WHERE sheet_id = ? ORDER BY person_id, alias_key, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.add(new Alias(rs.getLong(1), rs.getString(2)));
                }
            }
        }
        ctx.json(aliases);
    }

    /** POST /api/sheets/{id}/people/{personId}/aliases {alias} — add an alias of the person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Object raw = ctx.bodyAsClass(Map.class).get("alias");
        String alias = raw == null ? "" : raw.toString().strip();
        if (alias.isEmpty()) {
            throw new BadRequestResponse("alias is required");
        }
        if (alias.length() > 200) {
            throw new BadRequestResponse("alias is too long");
        }
        Alias added = Database.transaction(c -> {
            PersonController.Person person = PersonController.find(c, sheet, personId);
            PersonController.requireNameFree(c, sheet, alias, null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setString(3, alias);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse(IN_USE);
                    }
                    throw e;
                }
            }
            Audit.recordAndCommit(c, Audit.change("PERSON_ALIAS_ADDED", sheet, user,
                    "name=" + person.name(), "alias=" + alias));
            return new Alias(personId, alias);
        });
        ctx.status(201).json(added);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
