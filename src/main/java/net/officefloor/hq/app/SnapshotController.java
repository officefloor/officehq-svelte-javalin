package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Comparing the SNAPSHOT lines kept for two of a sheet's days. */
public final class SnapshotController {

    private SnapshotController() {
    }

    /**
     * GET /api/sheets/{id}/snapshot-compare?from=yyyy-mm-dd&amp;to=yyyy-mm-dd — one line per person in
     * list order, "name then now": {@code then} is the due-total of the (latest) SNAPSHOT kept for the
     * from-date, empty when there is none; {@code now} likewise for the to-date, or the person's
     * due-total now when the to-date is blank (with a preview date, as it would be on that date). Each line is trimmed.
     */
    public static void compare(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        LocalDate from = date(ctx.queryParam("from"));
        LocalDate to = date(ctx.queryParam("to"));
        if (from == null) {
            throw new BadRequestResponse("A from-date is needed.");
        }
        List<String> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            Map<Long, String> thenDue = on(c, sheet, from);
            Map<Long, String> nowDue = to == null ? null : on(c, sheet, to);
            for (Rollup.PersonDue p : AsOf.previewing(ctx, c, sheet, x -> Rollup.personDues(x, sheet))) {
                String then = thenDue.getOrDefault(p.id(), "");
                String now = nowDue == null ? show(p.due()) : nowDue.getOrDefault(p.id(), "");
                lines.add((p.name() + " " + then + " " + now).trim());
            }
        }
        ctx.json(Map.of("lines", lines));
    }

    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date: " + value);
        }
    }

    /** Each person's due-total in the latest snapshot kept for {@code day}. */
    private static Map<Long, String> on(Connection c, String sheet, LocalDate day) throws SQLException {
        Map<Long, String> dues = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, due_total FROM person_snapshot WHERE sheet_id = ? AND on_date = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dues.put(rs.getLong(1), show(rs.getBigDecimal(2)));
                }
            }
        }
        return dues;
    }

    private static String show(BigDecimal value) {
        return value == null ? "n/a" : value.setScale(2).toPlainString();
    }
}
