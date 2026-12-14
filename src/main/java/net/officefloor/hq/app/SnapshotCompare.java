package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Compare two snapshot dates: per person in list order, {@code <name> <then> <now>}, where {@code then} is the
 * due-total of the SNAPSHOT written when the sheet's today was changed away from the from-date (empty when there
 * is none) and {@code now} likewise for the to-date, or the person's due-total now when the to-date is blank.
 * Each line is trimmed. It reads; it records nothing.
 */
public final class SnapshotCompare {

    private SnapshotCompare() {
    }

    public static void compare(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        String fromParam = blankToNull(ctx.queryParam("from"));
        String toParam = blankToNull(ctx.queryParam("to"));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            LocalDate from = fromParam == null ? SheetController.today(c, sheet) : date(fromParam);
            LocalDate to = toParam == null ? null : date(toParam);
            Rollup.Snapshot current = Rollup.snapshot(c, sheet);
            Map<Long, String> then = onDay(c, sheet, from);
            Map<Long, String> now = to == null ? null : onDay(c, sheet, to);
            List<String> lines = new ArrayList<>();
            for (Map.Entry<Long, Rollup.Figures> e : current.people().entrySet()) {
                String a = then.getOrDefault(e.getKey(), "");
                String b = now == null ? money(e.getValue().dueTotal()) : now.getOrDefault(e.getKey(), "");
                lines.add((e.getValue().name() + " " + a + " " + b).trim().replaceAll(" +", " "));
            }
            ctx.json(lines);
        }
    }

    /** Each person's due-total in the latest snapshot written when today was left on {@code day}. */
    private static Map<Long, String> onDay(Connection c, String sheet, LocalDate day) throws SQLException {
        Map<Long, String> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, due_total FROM person_snapshot WHERE sheet_id = ? AND left_day = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), money(rs.getBigDecimal(2)));
                }
            }
        }
        return out;
    }

    private static LocalDate date(String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A date must be YYYY-MM-DD");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String money(BigDecimal value) {
        return value == null ? "n/a" : value.setScale(2).toPlainString();
    }
}
