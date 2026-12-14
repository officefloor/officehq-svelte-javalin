package net.officefloor.hq.app;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Undoing the last merge into a person ({@link PersonMerge}): only the steward who made it may, on
 * the same sheet-today it was made. The merged person comes back, at the end of the list, with the
 * claims that came from them (still on the person merged into; their numbers and status as they are
 * now) and their own aliases, which leave the other's; the rows the merge dropped (grades, terms,
 * holds, watchers, retirements, snapshots) are put back. Patron, pool, crew, period, opening-balance
 * and statement changes stay.
 */
public final class MergeUndo {

    private MergeUndo() {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The merged person's rows the merge drops, the person's own row first. */
    private static final List<String> KEPT = List.of("person", "person_alias", "person_hold", "person_watch",
            "person_grade", "person_terms", "grade_history", "retire_history", "person_retirement",
            "person_snapshot");

    /** The merged person's rows, as JSON (table to rows of column to value), before the merge drops them. */
    static String keep(Connection c, String sheet, long id) throws SQLException {
        Map<String, List<Map<String, String>>> kept = new LinkedHashMap<>();
        for (String table : KEPT) {
            List<String> columns = storedColumns(c, table);
            String key = table.equals("person") ? "id" : "person_id";
            List<Map<String, String>> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT " + String.join(", ", columns) + " FROM " + table
                    + " WHERE sheet_id = ? AND " + key + " = ?" + (columns.contains("id") && !table.equals("person") ? " ORDER BY id" : ""))) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    while (rs.next()) {
                        Map<String, String> row = new LinkedHashMap<>();
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            row.put(columns.get(i - 1), rs.getString(i));
                        }
                        rows.add(row);
                    }
                }
            }
            kept.put(table, rows);
        }
        try {
            return JSON.writeValueAsString(kept);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Record the merge, so the last into a person can be undone. */
    static void record(Connection c, String sheet, long fromId, long intoId, String user, List<Long> claims,
            List<String> aliases, String kept) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO person_merge (sheet_id, from_id, into_id, made_by,"
                + " made_on, claim_ids, aliases, kept_rows) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.setString(4, user);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(6, claims.stream().map(String::valueOf).collect(Collectors.joining(",")));
            try {
                ps.setString(7, JSON.writeValueAsString(aliases));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
            ps.setString(8, kept);
            ps.executeUpdate();
        }
    }

    /**
     * Undo the last merge into the person: refused (403) for anyone but a steward, (404) for someone
     * not on the sheet, (422) when the person has no merge to undo, it was made by someone else or on
     * another day, or the merged person cannot come back as they were (their name or contact now
     * taken). Answers with the person restored.
     */
    public static void undo(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        long intoId = ctx.pathParamAsClass("personId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can undo a merge");
            }
            PersonController.Person into = PersonController.person(c, sheet, intoId);
            if (into == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            long mergeId;
            long fromId;
            String madeBy;
            LocalDate madeOn;
            String claimIds;
            List<String> aliases;
            Map<String, List<Map<String, String>>> kept;
            try (PreparedStatement ps = c.prepareStatement("SELECT id, from_id, made_by, made_on, claim_ids, aliases,"
                    + " kept_rows, undone FROM person_merge WHERE sheet_id = ? AND into_id = ? ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setLong(2, intoId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || rs.getBoolean(8)) {
                        throw new HttpResponseException(422, "This person has no merge to undo");
                    }
                    mergeId = rs.getLong(1);
                    fromId = rs.getLong(2);
                    madeBy = rs.getString(3);
                    madeOn = rs.getDate(4).toLocalDate();
                    claimIds = rs.getString(5);
                    try {
                        aliases = JSON.readValue(rs.getString(6), new TypeReference<List<String>>() { });
                        kept = JSON.readValue(rs.getString(7),
                                new TypeReference<Map<String, List<Map<String, String>>>>() { });
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
            if (!madeBy.equals(user)) {
                throw new HttpResponseException(422, "Only the steward who made the merge can undo it");
            }
            if (!madeOn.equals(SheetController.today(c, sheet))) {
                throw new HttpResponseException(422, "A merge can only be undone on the day it was made");
            }
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            // the aliases that came from the merged person leave the other's
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM person_alias WHERE sheet_id = ? AND person_id = ? AND alias_key = LOWER(?)")) {
                for (String alias : aliases) {
                    ps.setString(1, sheet);
                    ps.setLong(2, intoId);
                    ps.setString(3, alias);
                    ps.executeUpdate();
                }
            }
            try {
                for (String table : KEPT) {
                    for (Map<String, String> row : kept.getOrDefault(table, List.of())) {
                        Map<String, String> values = new LinkedHashMap<>(row);
                        if (table.equals("person")) {
                            // their statements stay with the other; they come back at the end of the list
                            values.put("statement_count", "0");
                            values.put("stated_total", null);
                            values.put("statement_date", null);
                            values.remove("list_pos");
                        }
                        insert(c, sheet, table, values);
                    }
                }
            } catch (SQLException e) {
                if (e.getSQLState() != null && e.getSQLState().startsWith("23")) {
                    throw new HttpResponseException(422, "The merged person's name or contact is now taken");
                }
                throw e;
            }
            if (!claimIds.isBlank()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim SET person_id = ? WHERE id = ? AND sheet_id = ? AND person_id = ?")) {
                    for (String claim : claimIds.split(",")) {
                        ps.setLong(1, fromId);
                        ps.setLong(2, Long.parseLong(claim));
                        ps.setString(3, sheet);
                        ps.setLong(4, intoId);
                        ps.executeUpdate();
                    }
                }
            }
            PersonMerge.execute(c, "UPDATE person_merge SET undone = TRUE WHERE id = ?", mergeId);
            PersonController.Person restored = PersonController.person(c, sheet, fromId);
            Audit.change("PERSON_MERGE_UNDONE", sheet, user, "name=" + restored.name(), "from=" + into.name());
            Rollup.audit(c, sheet, user, before);
            ctx.json(restored);
        });
    }

    /** Put a kept row back; a person goes at the end of the sheet's list. */
    private static void insert(Connection c, String sheet, String table, Map<String, String> values)
            throws SQLException {
        List<String> columns = new ArrayList<>(values.keySet());
        List<String> marks = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            marks.add("?");
        }
        if (table.equals("person")) {
            columns.add("list_pos");
            marks.add("(SELECT COALESCE(MAX(q.list_pos), 0) + 1 FROM person q WHERE q.sheet_id = ?)");
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + table + " (" + String.join(", ", columns)
                + ") VALUES (" + String.join(", ", marks) + ")")) {
            int i = 1;
            for (String value : values.values()) {
                ps.setString(i++, value);
            }
            if (table.equals("person")) {
                ps.setString(i, sheet);
            }
            ps.executeUpdate();
        }
    }

    /** The table's columns that hold stored values (not those worked out from others). */
    private static List<String> storedColumns(Connection c, String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS"
                + " WHERE TABLE_SCHEMA = SCHEMA() AND TABLE_NAME = ? AND IS_GENERATED = 'NEVER'"
                + " ORDER BY ORDINAL_POSITION")) {
            ps.setString(1, table.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    columns.add(rs.getString(1).toLowerCase());
                }
            }
        }
        if (columns.isEmpty()) {
            throw new IllegalStateException("No columns for " + table);
        }
        return columns;
    }
}
