package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Cloning a sheet: a steward copies the sheet to another id that was never used. The clone gets the
 * sheet's today, settings, roles, rates, holidays, void reasons, templates, tags, people (with their
 * grades, terms, contacts, aliases, holds, retirements and patrons), pools, crews, periods (every one
 * open) and claims (status, frozen figures, dates, notes, lines and logs). A claim that had a number is
 * numbered afresh by the clone's own numbering, in the order the claims were opened (by the sheet's
 * today when each was opened, then by the order they were added to the clone). Statements, their
 * bindings and closed periods' fixed figures are not copied; nor are snapshots, delegations,
 * watches or comments.
 */
public final class CloneController {

    private CloneController() {
    }

    /** POST /api/sheets/{id}/clone — body {@code {"to": "<sheet id>"}}. */
    public static void cloneSheet(Context ctx) throws SQLException {
        String source = ctx.pathParam("id").trim();
        CloneRequest body = ctx.bodyAsClass(CloneRequest.class);
        String target = body == null || body.to() == null ? "" : body.to().trim();
        String user = Audit.user(ctx);
        if (target.isEmpty()) {
            throw new BadRequestResponse("Enter the id of the sheet to clone to.");
        }
        if (target.equals(source)) {
            throw new ConflictResponse("A sheet cannot be cloned to itself.");
        }
        // Both sheets' locks, always taken in the same order.
        String first = source.compareTo(target) < 0 ? source : target;
        String second = first.equals(source) ? target : source;
        synchronized (Rollup.lock(first)) {
            synchronized (Rollup.lock(second)) {
                try (Connection c = Database.dataSource().getConnection()) {
                    SheetController.today(c, source); // 404 when the sheet does not exist
                    if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, source, user))) {
                        throw new ForbiddenResponse("Only a steward can clone the sheet.");
                    }
                    if (used(c, target)) {
                        throw new ConflictResponse("Sheet " + target + " is already in use: a sheet is cloned only to a new id.");
                    }
                    c.setAutoCommit(false);
                    try {
                        copy(c, source, target);
                        c.commit();
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                }
                Audit.change("SHEET_CLONE_MADE", source, user, "to=" + target);
                Audit.change("SHEET_CLONED", target, user, "from=" + source);
                Rollup.Snapshot figures = Rollup.snapshot(target);
                for (Rollup.Figures f : figures.people().values()) {
                    Audit.change("ROLLUP", target, user, "person=" + f.name(),
                            "claimed=" + ClaimController.money(f.claimed()), "due-total=" + f.due(),
                            "overdue-total=" + ClaimController.money(f.overdue()));
                }
                Audit.change("TOTALS", target, user, "claimed-total=" + ClaimController.money(figures.claimedTotal()),
                        "due-total=" + ClaimController.money(figures.dueTotal()),
                        "overdue-total=" + ClaimController.money(figures.overdueTotal()));
            }
        }
        ctx.json(Map.of("clonedTo", target));
    }

    /**
     * Whether the sheet id was ever used: anything is kept for it, its sheet row differs from the one
     * a first load makes, or the audit file has a record of it. Merely loading an id does not use it.
     */
    private static boolean used(Connection c, String sheet) throws SQLException {
        for (String[] t : Snapshot.tables(c)) {
            if (!"SHEET_ID".equals(t[1])) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + t[0] + " WHERE sheet_id = ? LIMIT 1")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ? AND (today <> CURRENT_DATE"
                + " OR last_claim_number <> 0 OR clerk_limit IS NOT NULL OR floor <> 1.00 OR terms <> 14"
                + " OR late_pct <> 0.00 OR policy_date IS NOT NULL OR period_numbering_from IS NOT NULL"
                + " OR cap IS NOT NULL OR grace_days IS NOT NULL OR archived OR entry_date IS NOT NULL"
                + " OR pot IS NOT NULL OR alert_threshold IS NOT NULL OR escalate_after IS NOT NULL OR score_mid IS NOT NULL OR max_open IS NOT NULL OR score_high IS NOT NULL OR score_log OR review_sla IS NOT NULL OR pending_sla IS NOT NULL OR proof_kinds IS NOT NULL OR default_grade IS NOT NULL OR parent_id IS NOT NULL OR cloned_from IS NOT NULL OR fiscal_start_month <> 1)")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return true;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE parent_id = ? LIMIT 1")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return true;
                }
            }
        }
        String mark = " sheet=" + sheet + " ";
        for (String line : Audit.lines()) {
            if ((line + " ").contains(mark)) {
                return true;
            }
        }
        return false;
    }

    /** Copies the sheet's rows to the target id (in the caller's transaction). */
    private static void copy(Connection c, String source, String target) throws SQLException {
        // The sheet row: a first load may have made it empty; it is made again from the source.
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM sheet WHERE id = ?")) {
            ps.setString(1, target);
            ps.executeUpdate();
        }
        copyRows(c, "sheet", "id = ?", source, "", Map.of(
                "ID", r -> target,
                "ARCHIVED", r -> false,
                "LAST_CLAIM_NUMBER", r -> 0,
                "CLONED_FROM", r -> source), Set.of("CREATED_AT"));

        Map<String, Function<Map<String, Object>, Object>> onTarget = Map.of("SHEET_ID", r -> target);
        for (String table : List.of("setting_dated", "policy_version", "sheet_role", "sheet_permission", "sheet_grade", "sheet_grade_terms",
                "rate", "rate_version", "sheet_holiday", "sheet_grade_retired", "sheet_void_reason", "claim_template", "sheet_tag")) {
            copyRows(c, table, "sheet_id = ?", source, "ORDER BY 1", onTarget, Set.of());
        }

        // People, in the order they are listed; the clone lists them in the same order by id.
        Map<Long, Long> people = copyRows(c, "person", "sheet_id = ?", source, "ORDER BY COALESCE(list_pos, id)", Map.of(
                "SHEET_ID", r -> target,
                "LIST_POS", r -> null,
                "VERSION", r -> 0,
                "STATEMENT_COUNT", r -> 0,
                "STATED_TOTAL", r -> null,
                "STATEMENT_DATE", r -> null), Set.of());
        Function<Map<String, Object>, Object> person = r -> people.get(asLong(r.get("PERSON_ID")));
        String ofPeople = "person_id IN (SELECT id FROM person WHERE sheet_id = ?)";
        for (String table : List.of("person_grade", "person_terms", "person_hold", "person_retirement")) {
            copyRows(c, table, ofPeople, source, "ORDER BY id", Map.of("PERSON_ID", person), Set.of());
        }
        copyRows(c, "person_alias", "sheet_id = ?", source, "ORDER BY id",
                Map.of("SHEET_ID", r -> target, "PERSON_ID", person), Set.of());
        copyRows(c, "person_patron", ofPeople, source, "ORDER BY seq", Map.of(
                "PERSON_ID", person,
                "PATRON_ID", r -> people.get(asLong(r.get("PATRON_ID")))), Set.of());

        // Periods, every one open.
        Map<Long, Long> periods = copyRows(c, "period", "sheet_id = ?", source, "ORDER BY id", Map.of(
                "SHEET_ID", r -> target,
                "CLOSED", r -> false,
                "CLOSED_TOTAL", r -> null,
                "SOFT", r -> false), Set.of());
        // Opening balances, of the people copied.
        copyRows(c, "period_opening", "sheet_id = ?",
                source, "ORDER BY id", Map.of(
                "SHEET_ID", r -> target,
                "PERIOD_ID", r -> periods.get(asLong(r.get("PERIOD_ID"))),
                "PERSON_ID", r -> people.get(asLong(r.get("PERSON_ID")))), Set.of());

        // Pools, then their members (people or other pools).
        Map<Long, Long> pools = copyRows(c, "pool", "sheet_id = ?", source, "ORDER BY id", onTarget, Set.of());
        copyRows(c, "pool_member", "sheet_id = ?", source, "ORDER BY id", Map.of(
                "SHEET_ID", r -> target,
                "POOL_ID", r -> pools.get(asLong(r.get("POOL_ID"))),
                "PERSON_ID", r -> r.get("PERSON_ID") == null ? null : people.get(asLong(r.get("PERSON_ID"))),
                "MEMBER_POOL_ID", r -> r.get("MEMBER_POOL_ID") == null ? null : pools.get(asLong(r.get("MEMBER_POOL_ID")))),
                Set.of());

        // Crews, then their members.
        Map<Long, Long> crews = copyRows(c, "crew", "sheet_id = ?", source, "ORDER BY id", Map.of(
                "SHEET_ID", r -> target,
                "LEAD_ID", r -> people.get(asLong(r.get("LEAD_ID")))), Set.of());
        copyRows(c, "crew_member", "sheet_id = ?", source, "ORDER BY id", Map.of(
                "SHEET_ID", r -> target,
                "CREW_ID", r -> crews.get(asLong(r.get("CREW_ID"))),
                "PERSON_ID", r -> people.get(asLong(r.get("PERSON_ID")))), Set.of());

        // Claims, person by person in the clone's order, each person's in the order they are listed
        // (oldest first, so each takes its place in the list again). Numbers are given afresh below.
        Map<Long, String> oldNumber = new HashMap<>();
        Map<Long, String> oldCorrects = new HashMap<>();
        Map<Long, String> oldSplitFrom = new HashMap<>();
        Map<Long, Long> claims = new LinkedHashMap<>();
        for (Map.Entry<Long, Long> p : people.entrySet()) {
            Map<Long, Long> copied = copyRows(c, "claim", "person_id = ?", p.getKey(), "ORDER BY listed, id", Map.of(
                            "SHEET_ID", r -> target,
                            "PERSON_ID", r -> p.getValue(),
                            "NUMBER", r -> {
                                oldNumber.put(asLong(r.get("ID")), (String) r.get("NUMBER"));
                                return null;
                            },
                            "CORRECTS", r -> {
                                oldCorrects.put(asLong(r.get("ID")), (String) r.get("CORRECTS"));
                                return null;
                            },
                            "SPLIT_FROM", r -> {
                                oldSplitFrom.put(asLong(r.get("ID")), (String) r.get("SPLIT_FROM"));
                                return null;
                            },
                            "STATED", r -> false,
                            "STATED_DUE", r -> null,
                            "LOCKED_BY", r -> null), Set.of("LISTED"));
            claims.putAll(copied);
        }
        copyRows(c, "claim_log", "sheet_id = ?", source, "ORDER BY id", Map.of(
                "SHEET_ID", r -> target,
                "CLAIM_ID", r -> claims.get(asLong(r.get("CLAIM_ID")))), Set.of());
        copyRows(c, "claim_line", "sheet_id = ?", source, "ORDER BY id", Map.of(
                "SHEET_ID", r -> target,
                "CLAIM_ID", r -> claims.get(asLong(r.get("CLAIM_ID")))), Set.of());

        renumber(c, source, target, claims, oldNumber, oldCorrects, oldSplitFrom);
    }

    /**
     * Gives the clone's claims that had a number a new one, by the clone's own numbering, in the
     * order they were opened: the sheet's today when each was opened, then the order they were
     * added to the clone. The numbers a correction or a split claim names follow them.
     */
    private static void renumber(Connection c, String source, String target, Map<Long, Long> claims,
            Map<Long, String> oldNumber, Map<Long, String> oldCorrects, Map<Long, String> oldSplitFrom)
            throws SQLException {
        Map<Long, LocalDate> opened = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, MIN(log_date) FROM claim_log WHERE sheet_id = ? AND status = 'OPEN' GROUP BY claim_id")) {
            ps.setString(1, source);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    opened.put(rs.getLong(1), rs.getDate(2).toLocalDate());
                }
            }
        }
        LocalDate today = SheetController.today(c, target);
        List<Long> numbered = new ArrayList<>();
        for (Long old : claims.keySet()) {
            if (oldNumber.get(old) != null) {
                numbered.add(old);
            }
        }
        numbered.sort(Comparator.comparing((Long old) -> opened.getOrDefault(old, today))
                .thenComparing(claims::get));
        Map<String, String> numbers = new HashMap<>();
        for (Long old : numbered) {
            long id = claims.get(old);
            LocalDate dueBy;
            try (PreparedStatement ps = c.prepareStatement("SELECT due_by FROM claim WHERE id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    dueBy = rs.getDate(1).toLocalDate();
                }
            }
            String number = ClaimController.nextNumber(c, target, dueBy);
            numbers.put(oldNumber.get(old), number);
            try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET number = ? WHERE id = ?")) {
                ps.setString(1, number);
                ps.setLong(2, id);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET corrects = ?, split_from = ? WHERE id = ?")) {
            for (Map.Entry<Long, Long> e : claims.entrySet()) {
                String corrects = oldCorrects.get(e.getKey());
                String splitFrom = oldSplitFrom.get(e.getKey());
                if (corrects == null && splitFrom == null) {
                    continue;
                }
                ps.setString(1, corrects == null ? null : numbers.getOrDefault(corrects, corrects));
                ps.setString(2, splitFrom == null ? null : numbers.getOrDefault(splitFrom, splitFrom));
                ps.setLong(3, e.getValue());
                ps.executeUpdate();
            }
        }
    }

    /**
     * Copies the rows of {@code table} matching {@code where} (one parameter) in the order given,
     * each with the overridden columns' values worked out from the row as read, and without the
     * skipped columns, its generated columns and its identity column (which the copy takes afresh).
     * Answers each copied row's id with the copy's, in the order copied (empty for a table without
     * an identity column).
     */
    private static Map<Long, Long> copyRows(Connection c, String table, String where, Object param, String order,
            Map<String, Function<Map<String, Object>, Object>> overrides, Set<String> skip) throws SQLException {
        Set<String> leftOut = new HashSet<>(skip);
        String identity = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT COLUMN_NAME, IS_GENERATED, IS_IDENTITY"
                + " FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ?")) {
            ps.setString(1, table.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if ("ALWAYS".equals(rs.getString(2))) {
                        leftOut.add(rs.getString(1));
                    }
                    if ("YES".equals(rs.getString(3))) {
                        identity = rs.getString(1);
                        leftOut.add(identity);
                    }
                }
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> columns = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + table + " WHERE " + where + " " + order)) {
            ps.setObject(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    String name = md.getColumnName(i).toUpperCase();
                    if (!leftOut.contains(name)) {
                        columns.add(name);
                    }
                }
                while (rs.next()) {
                    Map<String, Object> row = new HashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        row.put(md.getColumnName(i).toUpperCase(), rs.getObject(i));
                    }
                    rows.add(row);
                }
            }
        }
        Map<Long, Long> ids = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            return ids;
        }
        String sql = "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", columns.stream().map(k -> "?").toList()) + ")";
        try (PreparedStatement ps = identity == null ? c.prepareStatement(sql)
                : c.prepareStatement(sql, new String[] {identity})) {
            for (Map<String, Object> row : rows) {
                for (int i = 0; i < columns.size(); i++) {
                    String col = columns.get(i);
                    Function<Map<String, Object>, Object> f = overrides.get(col);
                    ps.setObject(i + 1, f == null ? row.get(col) : f.apply(row));
                }
                ps.executeUpdate();
                if (identity != null) {
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        ids.put(asLong(row.get(identity)), keys.getLong(1));
                    }
                }
            }
        }
        return ids;
    }

    private static Long asLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    public record CloneRequest(String to) {
    }
}
