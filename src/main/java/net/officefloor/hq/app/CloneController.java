package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * A steward's clone of the sheet to another id, one never used. The clone gets this sheet's today,
 * settings, roles, rates, holidays, void reasons, templates, people (grades, terms, contacts,
 * aliases, retirements, holds, patrons), pools, periods (all open: no closed figures) and claims
 * (status, frozen settled figures, dates, notes, tags, logs). Statements are not copied, so no claim
 * of the clone is bound by one. Each claim that had a number is numbered afresh by the clone's own
 * numbering, in the order the originals were opened: the sheet's today on each claim's first OPEN
 * log line, then the order the clone adds them (people in list order, each person's claims oldest
 * first); a correction or split names its claim by the new number. Delegations, watches, comments,
 * editor locks and the sheet's past copies are not carried.
 */
public final class CloneController {

    private CloneController() {
    }

    record CloneInput(String to) {
    }

    /** A claim of the clone that had a number: its new id, its number on this sheet and its due-by. */
    private record Numbered(long id, String number, Date dueBy, Date openedOn, long personPosition, long order) {
    }

    /**
     * POST /api/sheets/{id}/clone {to} -> {from, to}. Refused (400) for a blank id; (409, writing
     * nothing) for anyone but a steward, or a sheet id already used (this sheet's own included).
     * Writes SHEET_CLONE_MADE to=<id> on this sheet, then on the clone SHEET_CLONED from=<this sheet>
     * and a ROLLUP line for every person and its TOTALS.
     */
    public static void cloneSheet(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        CloneInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(CloneInput.class);
        String to = in == null || in.to() == null ? "" : in.to().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("enter the sheet id to clone to");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can clone the sheet");
                }
                if (sheetExists(c, to)) {
                    throw new ConflictResponse("the sheet " + to + " is already in use");
                }
                c.setAutoCommit(false);
                try {
                    copy(c, sheet, to, user);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("SHEET_CLONE_MADE sheet=" + sheet + " by=" + user + " to=" + to);
                Audit.record("SHEET_CLONED sheet=" + to + " by=" + user + " from=" + sheet);
                Rollup.Snapshot now = Rollup.snapshot(c, to);
                for (Rollup.Figures f : now.people().values()) {
                    Audit.record("ROLLUP sheet=" + to + " by=" + user + " person=" + f.name()
                            + " claimed=" + f.claimed() + " due-total=" + f.dueTotal()
                            + " overdue-total=" + f.overdueTotal());
                }
                Audit.record("TOTALS sheet=" + to + " by=" + user + " claimed-total=" + now.claimedTotal()
                        + " due-total=" + now.dueTotal() + " overdue-total=" + now.overdueTotal());
                Rollup.alerts(to, user, null, now);
            }
        }
        ctx.json(Map.of("from", sheet, "to", to));
    }

    /** Copies the sheet's rows to the new sheet within the caller's transaction. */
    private static void copy(Connection c, String sheet, String to, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet (id, created_by, today, last_claim_number, archived, last_settle_batch, cloned_from) "
                        + "SELECT ?, ?, today, 0, FALSE, last_settle_batch, ? FROM sheet WHERE id = ?")) {
            ps.setString(1, to);
            ps.setString(2, user);
            ps.setString(3, sheet);
            ps.setString(4, sheet);
            ps.executeUpdate();
        }
        UnaryOperator<Map<String, Object>> toSheet = row -> {
            row.put("SHEET_ID", to);
            return row;
        };
        for (String table : List.of("sheet_setting", "sheet_setting_dated", "policy_version", "sheet_role", "rate", "rate_version", "holiday",
                "void_reason", "grade_retired", "sheet_grade", "claim_template", "sheet_tag", "pool")) {
            rows(c, table, "SELECT * FROM " + table + " WHERE sheet_id = ?", sheet, toSheet, false);
        }
        // periods, all open
        rows(c, "period", "SELECT * FROM period WHERE sheet_id = ? ORDER BY id", sheet, row -> {
            row.put("SHEET_ID", to);
            row.put("CLOSED", false);
            row.put("SOFT_CLOSED", false);
            row.put("CLOSED_TOTAL", null);
            return row;
        }, true);

        // people, in list order
        Map<Long, Long> people = new LinkedHashMap<>();
        Map<Long, Long> positionOf = new HashMap<>();
        List<Long> oldPeople = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, position FROM person WHERE sheet_id = ? ORDER BY position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    oldPeople.add(rs.getLong(1));
                    positionOf.put(rs.getLong(1), rs.getLong(2));
                }
            }
        }
        for (long old : oldPeople) {
            List<Long> ids = rows(c, "person", "SELECT * FROM person WHERE id = ?", old, row -> {
                row.put("SHEET_ID", to);
                row.put("VERSION", 0);
                return row;
            }, true);
            people.put(old, ids.get(0));
        }
        UnaryOperator<Map<String, Object>> toPerson = row -> {
            row.put("PERSON_ID", people.get(((Number) row.get("PERSON_ID")).longValue()));
            return row;
        };
        for (long old : oldPeople) {
            rows(c, "person_grade", "SELECT * FROM person_grade WHERE person_id = ?", old, toPerson, false);
            rows(c, "person_terms", "SELECT * FROM person_terms WHERE person_id = ?", old, toPerson, false);
            rows(c, "person_hold", "SELECT * FROM person_hold WHERE person_id = ? ORDER BY id", old, toPerson, false);
            rows(c, "person_retirement", "SELECT * FROM person_retirement WHERE person_id = ? ORDER BY id", old,
                    toPerson, false);
            rows(c, "person_alias", "SELECT * FROM person_alias WHERE person_id = ? ORDER BY id", old, row -> {
                toPerson.apply(row);
                row.put("SHEET_ID", to);
                return row;
            }, false);
        }
        for (long old : oldPeople) {
            rows(c, "person_patron", "SELECT * FROM person_patron WHERE person_id = ? ORDER BY position", old, row -> {
                toPerson.apply(row);
                row.put("PATRON_ID", people.get(((Number) row.get("PATRON_ID")).longValue()));
                return row;
            }, false);
        }
        rows(c, "pool_member", "SELECT * FROM pool_member WHERE sheet_id = ? ORDER BY position", sheet, row -> {
            toPerson.apply(row);
            row.put("SHEET_ID", to);
            return row;
        }, false);
        rows(c, "pool_pool", "SELECT * FROM pool_pool WHERE sheet_id = ? ORDER BY position", sheet, toSheet, false);
        rows(c, "crew", "SELECT * FROM crew WHERE sheet_id = ? ORDER BY position", sheet, row -> {
            row.put("SHEET_ID", to);
            if (row.get("LEAD_ID") != null) { // none once the lead has left the sheet
                row.put("LEAD_ID", people.get(((Number) row.get("LEAD_ID")).longValue()));
            }
            return row;
        }, false);
        rows(c, "crew_member", "SELECT * FROM crew_member WHERE sheet_id = ? ORDER BY position", sheet, row -> {
            toPerson.apply(row);
            row.put("SHEET_ID", to);
            return row;
        }, false);

        // claims, in their list order (each copy takes the next list_order, keeping the order)
        List<Long> oldClaims = new ArrayList<>();
        Map<Long, Date> openedOn = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, COALESCE("
                        + "(SELECT l.on_date FROM claim_log l WHERE l.claim_id = cl.id AND l.status = 'OPEN'"
                        + " ORDER BY l.id LIMIT 1),"
                        + "(SELECT l.on_date FROM claim_log l WHERE l.claim_id = cl.id ORDER BY l.id LIMIT 1),"
                        + " cl.claim_date) FROM claim cl WHERE cl.sheet_id = ? ORDER BY cl.list_order, cl.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    oldClaims.add(rs.getLong(1));
                    openedOn.put(rs.getLong(1), rs.getDate(2));
                }
            }
        }
        Map<Long, Long> claims = new HashMap<>();
        List<Numbered> numbered = new ArrayList<>();
        for (long old : oldClaims) {
            Object[] kept = new Object[3];
            List<Long> ids = rows(c, "claim", "SELECT * FROM claim WHERE id = ?", old, row -> {
                kept[0] = row.get("CLAIM_NUMBER");
                kept[1] = row.get("DUE_BY");
                kept[2] = row.get("PERSON_ID");
                toPerson.apply(row);
                row.put("SHEET_ID", to);
                row.put("CLAIM_NUMBER", null);
                row.put("STATED", false);
                row.put("STATED_DUE", null);
                row.put("STATED_NA", false);
                row.put("LOCKED_BY", null);
                return row;
            }, true);
            long id = ids.get(0);
            claims.put(old, id);
            if (kept[0] != null) {
                long oldPerson = ((Number) kept[2]).longValue();
                numbered.add(new Numbered(id, (String) kept[0], (Date) kept[1], openedOn.get(old),
                        positionOf.get(oldPerson), old));
            }
            rows(c, "claim_log", "SELECT * FROM claim_log WHERE claim_id = ? ORDER BY id", old, row -> {
                row.put("SHEET_ID", to);
                row.put("CLAIM_ID", id);
                return row;
            }, false);
        }
        // numbers afresh: by the today each was opened, then the order the clone adds them
        numbered.sort(java.util.Comparator
                .comparing((Numbered n) -> n.openedOn(), java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))
                .thenComparingLong(Numbered::personPosition)
                .thenComparingLong(Numbered::order));
        Map<String, String> renumbered = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET claim_number = ? WHERE id = ?")) {
            for (Numbered n : numbered) {
                String number = ClaimController.nextNumber(c, to, n.dueBy().toLocalDate());
                renumbered.put(n.number(), number);
                ps.setString(1, number);
                ps.setLong(2, n.id());
                ps.executeUpdate();
            }
        }
        for (String column : List.of("corrects", "split_from")) {
            try (PreparedStatement read = c.prepareStatement(
                    "SELECT id, " + column + " FROM claim WHERE sheet_id = ? AND " + column + " IS NOT NULL");
                    PreparedStatement write = c.prepareStatement("UPDATE claim SET " + column + " = ? WHERE id = ?")) {
                read.setString(1, to);
                try (ResultSet rs = read.executeQuery()) {
                    while (rs.next()) {
                        write.setString(1, renumbered.get(rs.getString(2)));
                        write.setLong(2, rs.getLong(1));
                        write.executeUpdate();
                    }
                }
            }
        }
    }

    /**
     * Copies the rows a query selects (one parameter) into the same table, each adjusted first;
     * generated and identity columns take fresh values. Returns the new rows' generated ids when asked.
     */
    private static List<Long> rows(Connection c, String table, String select, Object param,
            UnaryOperator<Map<String, Object>> adjust, boolean keys) throws SQLException {
        List<String> columns = insertable(c, table);
        String sql = "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", java.util.Collections.nCopies(columns.size(), "?")) + ")";
        List<Map<String, Object>> found = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(select)) {
            ps.setObject(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new HashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        row.put(md.getColumnLabel(i).toUpperCase(), rs.getObject(i));
                    }
                    found.add(row);
                }
            }
        }
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = keys
                ? c.prepareStatement(sql, new String[] {"ID"}) : c.prepareStatement(sql)) {
            for (Map<String, Object> row : found) {
                Map<String, Object> r = adjust.apply(row);
                for (int i = 0; i < columns.size(); i++) {
                    ps.setObject(i + 1, r.get(columns.get(i)));
                }
                ps.executeUpdate();
                if (keys) {
                    try (ResultSet rs = ps.getGeneratedKeys()) {
                        rs.next();
                        ids.add(rs.getLong(1));
                    }
                }
            }
        }
        return ids;
    }

    private static final Map<String, List<String>> COLUMNS = new java.util.concurrent.ConcurrentHashMap<>();

    /** The table's columns a copy writes: all but the generated and identity ones (and list_order). */
    private static List<String> insertable(Connection c, String table) throws SQLException {
        List<String> cached = COLUMNS.get(table);
        if (cached != null) {
            return cached;
        }
        List<String> columns = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ?"
                        + " AND IS_GENERATED = 'NEVER' AND IS_IDENTITY = 'NO' ORDER BY ORDINAL_POSITION")) {
            ps.setString(1, table.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (!name.equals("LIST_ORDER")) {
                        columns.add(name);
                    }
                }
            }
        }
        COLUMNS.put(table, columns);
        return columns;
    }

    private static boolean sheetExists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
