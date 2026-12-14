package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Cloning a sheet to another id; only a steward may, and only to an id never used. The clone gets
 * the sheet's today, settings, roles, rates, holidays, void reasons, templates, people (with their
 * grades, terms, contacts, aliases, holds, retirements and patrons), pools, crews, periods (all open) and
 * claims (with their status, frozen figures, dates, notes, tags and logs). Each claim that had a
 * number is given the clone's next number, in the order the claims were opened (by the sheet's
 * today each was opened on, then by the order they were added to the clone). Statements, and the
 * figures they bound, are not copied; nor are watches, delegations, comments or closed-period figures.
 */
public final class SheetClone {

    private SheetClone() {
    }

    /** The clone form: the id of the sheet to clone to. */
    public record CloneForm(String to) {
    }

    /** Turns a stored value of a column into the value the clone stores. */
    @FunctionalInterface
    private interface Remap {
        Object value(String column, Object stored) throws SQLException;
    }

    /**
     * Clone the sheet: refused (400) for no id, (403) for anyone but a steward, (409) when the other
     * id was used before. Answers with the id cloned to.
     */
    public static void cloneSheet(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        CloneForm form = ctx.body().isBlank() ? null : ctx.bodyAsClass(CloneForm.class);
        String to = form == null || form.to() == null ? "" : form.to().trim();
        if (to.isEmpty()) {
            throw new BadRequestResponse("Enter the id of the sheet to clone to");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can clone the sheet");
            }
            if (SheetController.exists(c, to)) {
                throw new ConflictResponse("That sheet is already in use");
            }
            copy(c, sheet, to, user);
            Audit.change("SHEET_CLONE_MADE", sheet, user, "to=" + to);
            Audit.change("SHEET_CLONED", to, user, "from=" + sheet);
            Rollup.auditAll(c, to, user);
            AsOf.keep(c, to);
            ctx.json(Map.of("from", sheet, "to", to));
        });
    }

    private static void copy(Connection c, String sheet, String to, String user) throws SQLException {
        // the sheet row: its today and settings; numbering starts afresh, never archived
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        rows(c, "sheet", "id = ?", "", sheet, (col, v) -> switch (col) {
            case "ID" -> to;
            case "CREATED_BY" -> user;
            case "CREATED_AT" -> now;
            case "LAST_CLAIM_NUMBER" -> 0;
            case "ARCHIVED" -> false;
            case "CLONED_FROM" -> sheet;
            default -> v;
        });
        AsOf.started(c, to);
        Remap toSheet = (col, v) -> col.equals("SHEET_ID") ? to : v;

        // the sheet's own lists
        for (String table : List.of("sheet_role", "setting_value", "setting_history", "policy_version", "sheet_permission",
                "grade_rate", "grade_rate_version", "rate_history", "holiday", "sheet_tag", "added_grade")) {
            rows(c, table, "sheet_id = ?", "", sheet, toSheet);
        }
        for (String table : List.of("void_reason", "claim_template", "pool")) {
            rows(c, table, "sheet_id = ?", "x.seq", sheet, toSheet);
        }

        // people, in list order, and what hangs off them; statements are not copied
        Map<Long, Long> people = rows(c, "person", "sheet_id = ?", "x.list_pos, x.id", sheet, (col, v) -> switch (col) {
            case "SHEET_ID" -> to;
            case "STATEMENT_COUNT" -> 0;
            case "STATED_TOTAL", "STATEMENT_DATE" -> null;
            default -> v;
        });
        Remap personal = (col, v) -> switch (col) {
            case "SHEET_ID" -> to;
            case "PERSON_ID", "PATRON_ID" -> v == null ? null : people.get(((Number) v).longValue());
            default -> v;
        };
        for (String table : List.of("person_grade", "person_terms", "grade_history", "person_hold", "person_alias",
                "retire_history", "person_retirement")) {
            rows(c, table, "sheet_id = ?", "", sheet, personal);
        }
        rows(c, "person_patron", "sheet_id = ?", "x.named_seq", sheet, personal);
        rows(c, "pool_member", "sheet_id = ?", "x.seq", sheet, personal);
        rows(c, "crew", "sheet_id = ?", "x.seq", sheet, (col, v) -> switch (col) {
            case "SHEET_ID" -> to;
            case "LEAD_ID" -> people.get(((Number) v).longValue());
            default -> v;
        });
        rows(c, "crew_member", "sheet_id = ?", "x.seq", sheet, personal);

        // periods, all open
        rows(c, "period", "sheet_id = ?", "x.from_date, x.id", sheet, (col, v) -> switch (col) {
            case "SHEET_ID" -> to;
            case "CLOSED", "SOFT", "LOCKED" -> false;
            case "CLOSED_TOTAL", "POOL_CUTS" -> null;
            default -> v;
        });

        // claims, person by person in list order and each person's in the order they were added
        Map<Long, String> oldNumbers = new HashMap<>();
        Map<Long, Long> claims = rows(c, "claim", "sheet_id = ?",
                "(SELECT p.list_pos FROM person p WHERE p.id = x.person_id),"
                        + " x.person_id, x.list_seq, x.id", sheet, (col, v) -> switch (col) {
            case "SHEET_ID" -> to;
            case "PERSON_ID" -> people.get(((Number) v).longValue());
            case "NUMBER", "LOCKED_BY", "STATED_DUE" -> null;
            case "STATED" -> false;
            default -> v;
        }, oldNumbers);
        rows(c, "claim_log", "sheet_id = ?", "x.id", sheet, (col, v) -> switch (col) {
            case "SHEET_ID" -> to;
            case "CLAIM_ID" -> claims.get(((Number) v).longValue());
            default -> v;
        });
        renumber(c, to, oldNumbers);
    }

    /** A copied claim that had a number. */
    private record Numbered(long id, String old, LocalDate openedOn, LocalDate dueBy) {
    }

    /** Give each claim that had a number the clone's next one, in the order they were opened. */
    private static void renumber(Connection c, String to, Map<Long, String> oldNumbers) throws SQLException {
        List<Numbered> numbered = new ArrayList<>();
        for (Map.Entry<Long, String> e : oldNumbers.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT (SELECT MIN(l.on_date) FROM claim_log l WHERE l.claim_id = cl.id AND l.status = 'OPEN'),"
                            + " cl.claim_date, cl.due_by FROM claim cl WHERE cl.id = ?")) {
                ps.setLong(1, e.getKey());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    Date opened = rs.getDate(1) != null ? rs.getDate(1) : rs.getDate(2);
                    numbered.add(new Numbered(e.getKey(), e.getValue(), opened.toLocalDate(),
                            rs.getDate(3).toLocalDate()));
                }
            }
        }
        numbered.sort((a, b) -> a.openedOn().equals(b.openedOn()) ? Long.compare(a.id(), b.id())
                : a.openedOn().compareTo(b.openedOn()));
        Map<String, String> renumbered = new HashMap<>();
        for (Numbered n : numbered) {
            String number = ClaimController.nextNumber(c, to, n.dueBy());
            renumbered.put(n.old(), number);
            execute(c, "UPDATE claim SET number = ? WHERE id = ?", number, n.id());
        }
        // a correction or split names the number its claim was given in the clone
        for (long id : oldNumbers.keySet()) {
            for (String col : List.of("corrects", "split_from")) {
                String named;
                try (PreparedStatement ps = c.prepareStatement("SELECT " + col + " FROM claim WHERE id = ?")) {
                    ps.setLong(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        named = rs.getString(1);
                    }
                }
                if (named != null && renumbered.containsKey(named)) {
                    execute(c, "UPDATE claim SET " + col + " = ? WHERE id = ?", renumbered.get(named), id);
                }
            }
        }
    }

    private static Map<Long, Long> rows(Connection c, String table, String where, String order, String sheet,
            Remap remap) throws SQLException {
        return rows(c, table, where, order, sheet, remap, null);
    }

    /**
     * Copy the table's rows picked by {@code where} (one parameter: the sheet id), in {@code order},
     * each column's value passed through {@code remap}. Generated and identity columns are left to
     * the database. Answers, for a table with an identity id, each old id with its copy's id; and
     * fills {@code numbers}, when given, with each copy's id and its old NUMBER.
     */
    private static Map<Long, Long> rows(Connection c, String table, String where, String order, String sheet,
            Remap remap, Map<Long, String> numbers) throws SQLException {
        List<String> cols = new ArrayList<>();
        String identity = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT COLUMN_NAME, IS_IDENTITY, IS_GENERATED"
                + " FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ?"
                + " ORDER BY ORDINAL_POSITION")) {
            ps.setString(1, table.toUpperCase());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if ("YES".equals(rs.getString(2))) {
                        identity = rs.getString(1);
                    } else if (!"ALWAYS".equals(rs.getString(3))) {
                        cols.add(rs.getString(1));
                    }
                }
            }
        }
        String select = "SELECT " + (identity == null ? "" : "x." + q(identity) + ", ")
                + String.join(", ", cols.stream().map(col -> "x." + q(col)).toList())
                + " FROM PUBLIC." + q(table.toUpperCase()) + " x WHERE x." + where
                + (order.isEmpty() ? "" : " ORDER BY " + order);
        String insert = "INSERT INTO PUBLIC." + q(table.toUpperCase()) + " ("
                + String.join(", ", cols.stream().map(SheetClone::q).toList()) + ") VALUES ("
                + String.join(", ", cols.stream().map(col -> "?").toList()) + ")";
        Map<Long, Long> ids = new HashMap<>();
        List<Object[]> read = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(select)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                int offset = identity == null ? 0 : 1;
                while (rs.next()) {
                    Object[] row = new Object[cols.size() + 1];
                    row[0] = identity == null ? null : rs.getLong(1);
                    for (int i = 0; i < cols.size(); i++) {
                        row[i + 1] = rs.getObject(i + 1 + offset);
                    }
                    read.add(row);
                }
            }
        }
        for (Object[] row : read) {
            String number = null;
            try (PreparedStatement ps = identity == null ? c.prepareStatement(insert)
                    : c.prepareStatement(insert, new String[] {identity})) {
                for (int i = 0; i < cols.size(); i++) {
                    if (cols.get(i).equals("NUMBER")) {
                        number = (String) row[i + 1];
                    }
                    ps.setObject(i + 1, remap.value(cols.get(i), row[i + 1]));
                }
                ps.executeUpdate();
                if (identity != null) {
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        long id = keys.getLong(1);
                        ids.put((Long) row[0], id);
                        if (numbers != null) {
                            numbers.put(id, number);
                        }
                    }
                }
            }
        }
        return ids;
    }

    private static String q(String name) {
        return '"' + name + '"';
    }

    private static void execute(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }
}
