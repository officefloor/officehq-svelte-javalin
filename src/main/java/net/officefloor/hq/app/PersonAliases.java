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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A person's aliases: other names they are known by. Aliases share the names' uniqueness: compared
 * as names are (trimmed, without regard to case), no alias equals any name or alias on the sheet.
 * The quick-add bar and the paste box find a person by an alias as well as by their name.
 */
public final class PersonAliases {

    private PersonAliases() {
    }

    /** The alias form: the alias as typed. */
    public record AliasForm(String alias) {
    }

    /**
     * Give the person an alias: refused (400) when blank, (409) when it equals a name or an alias on
     * the sheet, (404) for a person not on the sheet. Answers with the person as stored now.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        AliasForm form = ctx.bodyAsClass(AliasForm.class);
        String alias = form == null || form.alias() == null ? "" : form.alias().trim();
        if (alias.isEmpty()) {
            throw new BadRequestResponse("An alias is required");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            PersonController.Person current = PersonController.person(c, sheet, id);
            if (current == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            if (nameOrAliasInUse(c, sheet, alias, null)) {
                throw inUse();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_alias (sheet_id, person_id, alias) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setString(3, alias);
                ps.executeUpdate();
            } catch (SQLIntegrityConstraintViolationException e) {
                throw inUse();
            }
            Audit.change("PERSON_ALIAS_ADDED", sheet, user, "name=" + current.name(), "alias=" + alias);
            ctx.json(PersonController.person(c, sheet, id));
        });
    }

    private static ConflictResponse inUse() {
        return new ConflictResponse("That name is already in use on this sheet");
    }

    /**
     * Whether the text equals, as names are compared, an alias on the sheet or the name of a person
     * other than {@code exceptPersonId} (null: any person).
     */
    static boolean nameOrAliasInUse(Connection c, String sheet, String text, Long exceptPersonId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?"
                        + " UNION ALL SELECT 1 FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, text.trim());
            ps.setLong(3, exceptPersonId == null ? -1 : exceptPersonId);
            ps.setString(4, sheet);
            ps.setString(5, text.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The id of the person on the sheet with this alias (compared as names are), or null. */
    static Long personIdByAlias(Connection c, String sheet, String alias) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id FROM person_alias WHERE sheet_id = ? AND alias_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, alias.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** Every person's aliases on the sheet, by person id, sorted as names are compared. */
    static Map<Long, List<String>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, alias FROM person_alias WHERE sheet_id = ? ORDER BY person_id, alias_key, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return out;
    }

    /** One person's aliases, sorted as names are compared. */
    static List<String> of(Connection c, String sheet, long personId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT alias FROM person_alias WHERE sheet_id = ? AND person_id = ? ORDER BY alias_key, id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }
}
