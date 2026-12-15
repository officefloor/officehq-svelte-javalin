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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Cloning a sheet to another id: a steward copies the sheet into a sheet id never used before.
 *
 * <p>The clone gets the sheet's today, settings, roles, rates, holidays, void reasons, templates, people
 * (with their grades, terms, contacts, aliases, holds, retirements and patrons), pools, periods (all open)
 * and claims (with their status, frozen figures, dates, notes and logs). Statements are not copied, so no
 * claim of the clone is bound by one. The claims that carry a number are numbered afresh by the clone's own
 * numbering, in the order the originals were opened (by the sheet's today when each was opened, then by the
 * order they were added: person by person, each person's claims in the order they were added).
 */
public final class SheetCloneController {

    private SheetCloneController() {
    }

    record Clone(String id, String user, String to) {
    }

    /** POST /api/sheets/clone {id, user, to} -> {id, to}. Refused (409) unless by a steward, to a sheet never used. */
    public static void cloneSheet(Context ctx) throws SQLException {
        Clone body = ctx.bodyAsClass(Clone.class);
        String sheet = trimmed(body.id());
        String user = trimmed(body.user());
        String to = trimmed(body.to());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (to.isEmpty()) {
            throw new BadRequestResponse("The id of the sheet to clone to is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward may clone the sheet");
                }
                if (to.equals(sheet) || exists(c, to)) {
                    throw new ConflictResponse("The sheet to clone to must be one never used");
                }
                copy(c, sheet, to, user);
                Audit.record("SHEET_CLONE_MADE sheet=" + sheet + " by=" + user + " to=" + to);
                Audit.record("SHEET_CLONED sheet=" + to + " by=" + user + " from=" + sheet);
                Rollup.auditAll(c, to, user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                if (e instanceof SQLException && exists(c, to)) {
                    // another clone or load of the same id got there first
                    throw new ConflictResponse("The sheet to clone to must be one never used");
                }
                throw e;
            }
        }
        // the clone is kept as a snapshot too (this sheet's is kept after the handler)
        AsOfView.snapshot(to);
        ctx.json(Map.of("id", sheet, "to", to));
    }

    private static void copy(Connection c, String from, String to, String user) throws SQLException {
        // the sheet itself: its today and settings; a fresh numbering, not archived
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO sheet (id, created_by) VALUES (?, ?)")) {
            ps.setString(1, to);
            ps.setString(2, user);
            ps.executeUpdate();
        }
        Map<String, Object> sheetRow = rows(c, "sheet", "id = ?", List.of(from), "id").get(0);
        List<String> sheetCols = new ArrayList<>();
        for (String col : columns(c, "SHEET")) {
            if (!Set.of("ID", "CREATED_BY", "CREATED_AT", "LAST_CLAIM_NUMBER", "ARCHIVED").contains(col)) {
                sheetCols.add(col);
            }
        }
        StringBuilder set = new StringBuilder();
        for (String col : sheetCols) {
            set.append(set.isEmpty() ? "" : ", ").append('"').append(col).append("\" = ?");
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + set + " WHERE id = ?")) {
            int i = 1;
            for (String col : sheetCols) {
                ps.setObject(i++, sheetRow.get(col));
            }
            ps.setString(i, to);
            ps.executeUpdate();
        }
        // the clone takes the rates of the sheet it was copied from when neither it nor its parents have one
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET cloned_from = ? WHERE id = ?")) {
            ps.setString(1, from);
            ps.setString(2, to);
            ps.executeUpdate();
        }

        Map<String, Function<Map<String, Object>, Object>> sheetOnly = Map.of("SHEET_ID", r -> to);
        // what is kept by sheet alone
        for (String[] t : new String[][] {
                {"rate", "from_key, grade"}, {"rate_version", "from_key, grade, version"}, {"rate_log", "id"}, {"grade_terms", "grade"}, {"grade", "id"}, {"setting_value", "setting_key, from_date"},
                {"setting_log", "id"}, {"sheet_role", "user_name"}, {"sheet_permission", "action"},
                {"sheet_delegation", "id"}, {"holiday", "holiday_date"}, {"void_reason", "added_seq"},
                {"claim_template", "added_seq"}, {"pool", "added_seq"}, {"sheet_tag", "tag"}}) {
            insertAll(c, t[0], rows(c, t[0], "sheet_id = ?", List.of(from), t[1]), Set.of("ID", "ADDED_SEQ"), sheetOnly, false);
        }

        // people, in the order they were added; their place in the list is kept
        List<Map<String, Object>> people = rows(c, "person", "sheet_id = ?", List.of(from), "id");
        Map<Long, Long> personIds = new HashMap<>();
        List<Long> made = insertAll(c, "person", people, Set.of("ID", "LIST_POSITION"), sheetOnly, true);
        List<Long> positions = new ArrayList<>();
        for (int i = 0; i < people.size(); i++) {
            personIds.put(((Number) people.get(i).get("ID")).longValue(), made.get(i));
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT list_position FROM person WHERE sheet_id = ? ORDER BY list_position")) {
            ps.setString(1, to);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    positions.add(rs.getLong(1));
                }
            }
        }
        List<Map<String, Object>> byPosition = new ArrayList<>(people);
        byPosition.sort((a, b) -> Long.compare(((Number) a.get("LIST_POSITION")).longValue(), ((Number) b.get("LIST_POSITION")).longValue()));
        try (PreparedStatement ps = c.prepareStatement("UPDATE person SET list_position = ? WHERE id = ?")) {
            for (int i = 0; i < byPosition.size(); i++) {
                ps.setLong(1, positions.get(i));
                ps.setLong(2, personIds.get(((Number) byPosition.get(i).get("ID")).longValue()));
                ps.executeUpdate();
            }
        }
        Function<Map<String, Object>, Object> person = r -> personIds.get(((Number) r.get("PERSON_ID")).longValue());
        String ofPeople = "person_id IN (SELECT id FROM person WHERE sheet_id = ?)";
        insertAll(c, "person_grade", rows(c, "person_grade", ofPeople, List.of(from), "person_id, from_date"), Set.of(),
                Map.of("PERSON_ID", person), false);
        insertAll(c, "person_terms", rows(c, "person_terms", ofPeople, List.of(from), "person_id, from_date"), Set.of(),
                Map.of("PERSON_ID", person), false);
        insertAll(c, "grade_log", rows(c, "grade_log", ofPeople, List.of(from), "id"), Set.of("ID"), Map.of("PERSON_ID", person), false);
        insertAll(c, "person_hold", rows(c, "person_hold", ofPeople, List.of(from), "id"), Set.of("ID"), Map.of("PERSON_ID", person), false);
        insertAll(c, "person_retirement", rows(c, "person_retirement", ofPeople, List.of(from), "id"), Set.of("ID"),
                Map.of("PERSON_ID", person), false);
        insertAll(c, "person_alias", rows(c, "person_alias", "sheet_id = ?", List.of(from), "id"), Set.of("ID"),
                Map.of("SHEET_ID", r -> to, "PERSON_ID", person), false);
        insertAll(c, "person_patron", rows(c, "person_patron", ofPeople, List.of(from), "named_seq"), Set.of("NAMED_SEQ"),
                Map.of("PERSON_ID", person, "PATRON_ID", r -> personIds.get(((Number) r.get("PATRON_ID")).longValue())), false);
        insertAll(c, "crew", rows(c, "crew", "sheet_id = ?", List.of(from), "added_seq"), Set.of("ADDED_SEQ"),
                Map.of("SHEET_ID", r -> to, "LEAD_ID", r -> personIds.get(((Number) r.get("LEAD_ID")).longValue())), false);
        insertAll(c, "crew_member", rows(c, "crew_member", "sheet_id = ?", List.of(from), "added_seq"), Set.of("ADDED_SEQ"),
                Map.of("SHEET_ID", r -> to, "PERSON_ID", person), false);
        insertAll(c, "pool_member", rows(c, "pool_member", "sheet_id = ?", List.of(from), "added_seq"), Set.of("ADDED_SEQ"),
                Map.of("SHEET_ID", r -> to, "PERSON_ID", r -> r.get("PERSON_ID") == null ? null : person.apply(r)), false);

        // periods, all open
        insertAll(c, "period", rows(c, "period", "sheet_id = ?", List.of(from), "id"), Set.of("ID"),
                Map.of("SHEET_ID", r -> to, "CLOSED", r -> false, "SOFT", r -> false, "CLOSED_TOTAL", r -> null), true);

        // claims, in the order they are listed; numbered afresh below, bound by no statement, locked by no editor
        List<Map<String, Object>> claims = rows(c, "claim", "sheet_id = ?", List.of(from), "listed, id");
        Map<String, Function<Map<String, Object>, Object>> claimSet = new HashMap<>();
        claimSet.put("SHEET_ID", r -> to);
        claimSet.put("PERSON_ID", person);
        claimSet.put("CLAIM_NUMBER", r -> null);
        claimSet.put("CORRECTS", r -> null);
        claimSet.put("SPLIT_FROM", r -> null);
        claimSet.put("STATED", r -> false);
        claimSet.put("STATED_DUE", r -> null);
        claimSet.put("LOCKED_BY", r -> null);
        List<Long> madeClaims = insertAll(c, "claim", claims, Set.of("ID", "LISTED"), claimSet, true);
        Map<Long, Long> claimIds = new HashMap<>();
        for (int i = 0; i < claims.size(); i++) {
            claimIds.put(((Number) claims.get(i).get("ID")).longValue(), madeClaims.get(i));
        }
        forwardRates(c, to, claimIds);
        Function<Map<String, Object>, Object> claim = r -> claimIds.get(((Number) r.get("CLAIM_ID")).longValue());
        String ofClaims = "claim_id IN (SELECT id FROM claim WHERE sheet_id = ?)";
        insertAll(c, "claim_log", rows(c, "claim_log", "sheet_id = ?", List.of(from), "id"), Set.of("ID"),
                Map.of("SHEET_ID", r -> to, "CLAIM_ID", claim), false);
        insertAll(c, "claim_version", rows(c, "claim_version", ofClaims, List.of(from), "id"), Set.of("ID"),
                Map.of("CLAIM_ID", claim, "PERSON_ID", r -> personIds.getOrDefault(((Number) r.get("PERSON_ID")).longValue(),
                        ((Number) r.get("PERSON_ID")).longValue())), false);

        // the numbered claims, numbered afresh in the order they were opened, then the order they were added
        Map<String, String> numbers = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.id, c.claim_number, c.due_by FROM claim c WHERE c.sheet_id = ? AND c.claim_number IS NOT NULL"
                        + " ORDER BY COALESCE((SELECT MIN(l.log_date) FROM claim_log l WHERE l.claim_id = c.id"
                        + " AND l.status = 'OPEN'), c.claim_date), c.person_id, c.id")) {
            ps.setString(1, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String number = ClaimController.nextNumber(c, to, rs.getDate(3).toLocalDate());
                    numbers.put(rs.getString(2), number);
                    try (PreparedStatement up = c.prepareStatement("UPDATE claim SET claim_number = ? WHERE id = ?")) {
                        up.setString(1, number);
                        up.setLong(2, claimIds.get(rs.getLong(1)));
                        up.executeUpdate();
                    }
                }
            }
        }
        // what a claim names by number names the clone's number for the same claim
        try (PreparedStatement up = c.prepareStatement("UPDATE claim SET corrects = ?, split_from = ? WHERE id = ?")) {
            for (Map<String, Object> r : claims) {
                Object corrects = r.get("CORRECTS");
                Object splitFrom = r.get("SPLIT_FROM");
                if (corrects == null && splitFrom == null) {
                    continue;
                }
                up.setString(1, corrects == null ? null : numbers.getOrDefault(corrects.toString(), corrects.toString()));
                up.setString(2, splitFrom == null ? null : numbers.getOrDefault(splitFrom.toString(), splitFrom.toString()));
                up.setLong(3, claimIds.get(((Number) r.get("ID")).longValue()));
                up.executeUpdate();
            }
        }
    }

    /**
     * A forward-only rate names the highest claim id when it was saved; on the clone it names the highest new id of
     * the claims that were on the sheet then, so the cloned claims it left be still are (none then: below them all).
     */
    private static void forwardRates(Connection c, String to, Map<Long, Long> claimIds) throws SQLException {
        long below;
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(id), 0) FROM claim");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            below = rs.getLong(1);
        }
        for (long made : claimIds.values()) {
            below = Math.min(below, made - 1);
        }
        for (String table : List.of("rate", "rate_version", "rate_log")) {
            Map<Long, Long> remap = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT DISTINCT forward_after FROM " + table + " WHERE sheet_id = ? AND forward_after IS NOT NULL")) {
                ps.setString(1, to);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long old = rs.getLong(1);
                        long now = below;
                        for (Map.Entry<Long, Long> e : claimIds.entrySet()) {
                            if (e.getKey() <= old) {
                                now = Math.max(now, e.getValue());
                            }
                        }
                        remap.put(old, now);
                    }
                }
            }
            try (PreparedStatement up = c.prepareStatement(
                    "UPDATE " + table + " SET forward_after = ? WHERE sheet_id = ? AND forward_after = ?")) {
                // set negated first, so a new value equal to an old one still to be remapped is not remapped again
                for (long old : remap.keySet()) {
                    up.setLong(1, -1 - remap.get(old));
                    up.setString(2, to);
                    up.setLong(3, old);
                    up.executeUpdate();
                }
            }
            try (PreparedStatement up = c.prepareStatement(
                    "UPDATE " + table + " SET forward_after = -1 - forward_after WHERE sheet_id = ? AND forward_after < 0")) {
                up.setString(1, to);
                up.executeUpdate();
            }
        }
    }

    /** Whether a sheet with this id was ever used (loaded, transferred to or cloned to). */
    private static boolean exists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The table's stored (not generated) columns, upper case, in their order. */
    private static List<String> columns(Connection c, String table) throws SQLException {
        List<String> cols = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT COLUMN_NAME, GENERATION_EXPRESSION FROM INFORMATION_SCHEMA.COLUMNS"
                + " WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION")) {
            ps.setString(1, table.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(2) == null) {
                        cols.add(rs.getString(1).toUpperCase());
                    }
                }
            }
        }
        return cols;
    }

    /** The table's rows matching {@code where}, each a map of its stored columns (upper case) to values. */
    private static List<Map<String, Object>> rows(Connection c, String table, String where, List<Object> params, String order)
            throws SQLException {
        List<String> cols = columns(c, table);
        List<Map<String, Object>> rows = new ArrayList<>();
        StringBuilder select = new StringBuilder();
        for (String col : cols) {
            select.append(select.isEmpty() ? "" : ", ").append('"').append(col).append('"');
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT " + select + " FROM " + table + " WHERE " + where + " ORDER BY " + order)) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 0; i < cols.size(); i++) {
                        row.put(cols.get(i), rs.getObject(i + 1));
                    }
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /**
     * Inserts the rows into the table, in order: the columns in {@code skip} take their defaults, those in
     * {@code set} the value worked out from the original row. Gives the new rows' ids when {@code ids}.
     */
    private static List<Long> insertAll(Connection c, String table, List<Map<String, Object>> rows, Set<String> skip,
            Map<String, Function<Map<String, Object>, Object>> set, boolean ids) throws SQLException {
        List<Long> made = new ArrayList<>();
        if (rows.isEmpty()) {
            return made;
        }
        List<String> cols = new ArrayList<>();
        for (String col : rows.get(0).keySet()) {
            if (!skip.contains(col)) {
                cols.add(col);
            }
        }
        StringBuilder names = new StringBuilder();
        StringBuilder marks = new StringBuilder();
        for (String col : cols) {
            names.append(names.isEmpty() ? "" : ", ").append('"').append(col).append('"');
            marks.append(marks.isEmpty() ? "?" : ", ?");
        }
        String sql = "INSERT INTO " + table + " (" + names + ") VALUES (" + marks + ")";
        try (PreparedStatement ps = ids ? c.prepareStatement(sql, new String[] {"ID"}) : c.prepareStatement(sql)) {
            for (Map<String, Object> row : rows) {
                for (int i = 0; i < cols.size(); i++) {
                    String col = cols.get(i);
                    ps.setObject(i + 1, set.containsKey(col) ? set.get(col).apply(row) : row.get(col));
                }
                ps.executeUpdate();
                if (ids) {
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        made.add(keys.getLong(1));
                    }
                }
            }
        }
        return made;
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
