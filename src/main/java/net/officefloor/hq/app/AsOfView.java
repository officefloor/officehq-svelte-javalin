package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The as-of view: a signed-in user's screen may show the sheet as it stood at the end of a date, sent
 * by the screen in the {@code X-As-Of} header on every request. Every change made while the sheet's
 * today was on or before that date counts, every later change does not, and the date stands in for the
 * sheet's today. Each read does so by rewinding the sheet, inside a transaction it then rolls back,
 * with the {@link UndoTrigger} records, so every read shows the sheet as it stood with the same code
 * that shows it now. While the as-of date is set every change is refused (409) before its handler.
 */
final class AsOfView {

    static final String HEADER = "X-As-Of";

    private AsOfView() {
    }

    /** The as-of date the screen sent; null when none. Refused (400) when not a date. */
    static LocalDate date(Context ctx) {
        String raw = ctx.header(HEADER);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the as-of date must be a date (yyyy-mm-dd)");
        }
    }

    /** Before every change to a sheet (any POST under /api/sheets/{id}/ but the load and the user's locale): refuse (409) one made from an as-of view. */
    static void refuseChanges(Context ctx) {
        if (!ctx.method().name().equals("POST") || ctx.path().endsWith("/load") || ctx.path().endsWith("/locale")) {
            return;
        }
        if (date(ctx) != null) {
            throw new ConflictResponse("the sheet is shown as of a date: nothing can be changed");
        }
    }

    /**
     * Undo, on this connection (in a transaction the caller rolls back), every change to the sheet made
     * while its today was after the date, newest first; then the date becomes the sheet's today.
     */
    static void rewind(Connection c, String sheet, LocalDate date) throws SQLException {
        UndoTrigger.REWINDING.set(true);
        try {
            // The statement history refers to the rows being undone; it plays no part in a read.
            exec(c, "DELETE FROM claim_history WHERE sheet_id = ?", sheet);
            exec(c, "DELETE FROM person_grade_history WHERE person_id IN (SELECT id FROM person WHERE sheet_id = ?)", sheet);
            exec(c, "DELETE FROM person_retire_history WHERE person_id IN (SELECT id FROM person WHERE sheet_id = ?)", sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT table_name, op, old_row, new_row FROM undo_log WHERE sheet_id = ? AND made_on > ? ORDER BY id DESC")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        UndoTrigger.Table t = UndoTrigger.table(c, rs.getString(1));
                        byte[] oldBytes = rs.getBytes(3);
                        byte[] newBytes = rs.getBytes(4);
                        undo(c, t, rs.getString(2), oldBytes == null ? null : UndoTrigger.read(oldBytes),
                                newBytes == null ? null : UndoTrigger.read(newBytes));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
        } finally {
            UndoTrigger.REWINDING.set(false);
        }
    }

    private static void undo(Connection c, UndoTrigger.Table t, String op, Object[] oldRow, Object[] newRow)
            throws SQLException {
        String where = t.key().stream().map(i -> t.columns().get(i) + " = ?").collect(Collectors.joining(" AND "));
        switch (op) {
            case "I" -> {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + t.name() + " WHERE " + where)) {
                    bind(ps, 1, t.key(), newRow);
                    ps.executeUpdate();
                }
            }
            case "D" -> {
                String cols = t.writable().stream().map(i -> t.columns().get(i)).collect(Collectors.joining(", "));
                String marks = t.writable().stream().map(i -> "?").collect(Collectors.joining(", "));
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO " + t.name() + " (" + cols + ") VALUES (" + marks + ")")) {
                    bind(ps, 1, t.writable(), oldRow);
                    ps.executeUpdate();
                }
            }
            default -> {
                List<Integer> set = t.writable().stream().filter(i -> !t.identity().contains(i)).toList();
                String assign = set.stream().map(i -> t.columns().get(i) + " = ?").collect(Collectors.joining(", "));
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE " + t.name() + " SET " + assign + " WHERE " + where)) {
                    int next = bind(ps, 1, set, oldRow);
                    bind(ps, next, t.key(), newRow);
                    ps.executeUpdate();
                }
            }
        }
    }

    private static int bind(PreparedStatement ps, int from, List<Integer> columns, Object[] row) throws SQLException {
        int i = from;
        for (int col : columns) {
            ps.setObject(i++, row[col]);
        }
        return i;
    }

    private static void exec(Connection c, String sql, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            ps.executeUpdate();
        }
    }
}
