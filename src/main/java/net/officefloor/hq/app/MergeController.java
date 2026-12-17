package net.officefloor.hq.app;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Undoing a merge of one person into another on the sheet. Each merge is kept (in
 * {@code person_merge}) with the merged person's own rows as they stood, the aliases that were
 * theirs and the claims that came from them. Only the last merge into a person can be undone, by
 * the steward who made it, on the sheet's today it was made, and only once.
 */
public final class MergeController {

    private MergeController() {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The merged person's own rows, kept and put back: the person first, then what is theirs alone. */
    private static final List<String> OWN_TABLES = List.of("person_grade", "person_terms", "person_hold",
            "person_retirement", "person_watch", "person_snapshot_line");

    /** What a merge keeps, taken before the merged person's rows are moved or dropped. */
    record Kept(Map<String, List<Map<String, String>>> rows, List<Long> aliases, List<long[]> claims) {
    }

    /** Takes what the merge of the person will need to be undone, in the caller's transaction. */
    static Kept keep(Connection c, long personId) throws SQLException {
        Map<String, List<Map<String, String>>> rows = new LinkedHashMap<>();
        rows.put("person", rows(c, "person", "id", personId));
        for (String table : OWN_TABLES) {
            rows.put(table, rows(c, table, "person_id", personId));
        }
        List<Long> aliases = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person_alias WHERE person_id = ? ORDER BY id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.add(rs.getLong(1));
                }
            }
        }
        List<long[]> claims = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, listed FROM claim WHERE person_id = ? ORDER BY listed, id")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(new long[] {rs.getLong(1), rs.getLong(2)});
                }
            }
        }
        return new Kept(rows, aliases, claims);
    }

    /** Records the merge, made by the user on the sheet's today, with what was kept. */
    static void record(Connection c, String sheet, long personId, long intoId, String name, String user, Kept kept)
            throws SQLException {
        String saved;
        try {
            saved = JSON.writeValueAsString(Map.of("rows", kept.rows(), "aliases", kept.aliases(), "claims", kept.claims()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person_merge (sheet_id, person_id, into_id, name, by_user, merged_on, saved)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.setString(4, name);
            ps.setString(5, user);
            ps.setDate(6, java.sql.Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(7, saved);
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/merge-undo — undoes the last merge into the person:
     * only by the steward who made it (403) and on the sheet's today it was made (409); a person
     * with no merge to undo is refused (409). The merged person is back, at the end of the list,
     * with their own grades, terms, holds, watchers and contact, the claims that came from them (as
     * they are now) and their own aliases, which leave the other's; patron, pool and crew changes
     * stay. Records {@code PERSON_MERGE_UNDONE name=<restored> from=<the other>}.
     */
    public static void undo(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long intoId = ctx.pathParamAsClass("personId", Long.class).get();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String into;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, intoId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such person");
                        }
                        into = rs.getString(1);
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can undo a merge.");
                }
                long mergeId;
                long personId;
                String name;
                String byUser;
                java.time.LocalDate mergedOn;
                String saved;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, name, by_user, merged_on, undone, saved FROM person_merge"
                                + " WHERE sheet_id = ? AND into_id = ? ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, intoId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getBoolean(6)) {
                            throw new ConflictResponse("This person has no merge to undo.");
                        }
                        mergeId = rs.getLong(1);
                        personId = rs.getLong(2);
                        name = rs.getString(3);
                        byUser = rs.getString(4);
                        mergedOn = rs.getDate(5).toLocalDate();
                        saved = rs.getString(7);
                    }
                }
                if (!byUser.equals(user)) {
                    throw new ForbiddenResponse("Only the steward who made the merge can undo it.");
                }
                if (!mergedOn.equals(SheetController.today(c, sheet))) {
                    throw new ConflictResponse("A merge can only be undone on the day it was made.");
                }
                restore(c, sheet, personId, intoId, name, saved);
                try (PreparedStatement ps = c.prepareStatement("UPDATE person_merge SET undone = TRUE WHERE id = ?")) {
                    ps.setLong(1, mergeId);
                    ps.executeUpdate();
                }
                c.commit();
                Audit.change("PERSON_MERGE_UNDONE", sheet, user, "name=" + name, "from=" + into);
                ctx.json(Map.of("name", name, "from", into));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private static void restore(Connection c, String sheet, long personId, long intoId, String name, String saved)
            throws SQLException {
        Map<String, Object> kept;
        try {
            kept = JSON.readValue(saved, new TypeReference<Map<String, Object>>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        @SuppressWarnings("unchecked")
        Map<String, List<Map<String, String>>> rows = (Map<String, List<Map<String, String>>>) kept.get("rows");
        @SuppressWarnings("unchecked")
        List<Number> aliases = (List<Number>) kept.get("aliases");
        @SuppressWarnings("unchecked")
        List<List<Number>> claims = (List<List<Number>>) kept.get("claims");
        try {
            // The person, back at the end of the list; the statements they brought stay the other's.
            insert(c, "person", rows.get("person"));
            for (String table : OWN_TABLES) {
                insert(c, table, rows.getOrDefault(table, List.of()));
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE person SET statement_count = 0, stated_total = NULL,"
                    + " statement_date = NULL, version = version + 1 WHERE id = ?")) {
                ps.setLong(1, personId);
                ps.executeUpdate();
            }
            toEnd(c, sheet, personId);
            // Their aliases leave the other's, as does their name.
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM person_alias WHERE sheet_id = ? AND person_id = ? AND alias_key = ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, intoId);
                ps.setString(3, PersonController.key(name));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person_alias SET person_id = ? WHERE id = ? AND person_id = ?")) {
                for (Number alias : aliases) {
                    ps.setLong(1, personId);
                    ps.setLong(2, alias.longValue());
                    ps.setLong(3, intoId);
                    ps.executeUpdate();
                }
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new ConflictResponse("The merged person's name or contact is now in use on this sheet.");
            }
            throw e;
        }
        // The claims that came from them, as they are now, in the places they were listed.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET person_id = ?, listed = ? WHERE id = ? AND person_id = ?")) {
            for (List<Number> claim : claims) {
                ps.setLong(1, personId);
                ps.setLong(2, claim.get(1).longValue());
                ps.setLong(3, claim.get(0).longValue());
                ps.setLong(4, intoId);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE person SET version = version + 1 WHERE id = ?")) {
            ps.setLong(1, intoId);
            ps.executeUpdate();
        }
    }

    /**
     * Places the person last in the sheet's list. Every person is given their place in order
     * (1, 2, ...), the person after them all, so no person added later can be listed before them.
     */
    private static void toEnd(Connection c, String sheet, long personId) throws SQLException {
        List<Long> order = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND id <> ? ORDER BY COALESCE(list_pos, id), id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    order.add(rs.getLong(1));
                }
            }
        }
        order.add(personId);
        try (PreparedStatement ps = c.prepareStatement("UPDATE person SET list_pos = ? WHERE id = ?")) {
            for (int i = 0; i < order.size(); i++) {
                ps.setLong(1, i + 1);
                ps.setLong(2, order.get(i));
                ps.executeUpdate();
            }
        }
    }

    /** The table's rows matching the key, each column (but generated ones) as text. */
    private static List<Map<String, String>> rows(Connection c, String table, String column, long id) throws SQLException {
        Set<String> generated = generated(c, table);
        List<Map<String, String>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + table + " WHERE " + column + " = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        String name = md.getColumnName(i);
                        if (!generated.contains(name)) {
                            row.put(name, rs.getString(i));
                        }
                    }
                    out.add(row);
                }
            }
        }
        return out;
    }

    private static void insert(Connection c, String table, List<Map<String, String>> rows) throws SQLException {
        for (Map<String, String> row : rows) {
            List<String> columns = new ArrayList<>(row.keySet());
            String sql = "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                    + String.join(", ", java.util.Collections.nCopies(columns.size(), "?")) + ")";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < columns.size(); i++) {
                    ps.setObject(i + 1, row.get(columns.get(i)));
                }
                ps.executeUpdate();
            }
        }
    }

    private static Set<String> generated(Connection c, String table) throws SQLException {
        Set<String> out = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS"
                + " WHERE TABLE_NAME = ? AND IS_GENERATED = 'ALWAYS'")) {
            ps.setString(1, table.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }
}
