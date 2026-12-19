package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Comparing two snapshot dates: each person's due-total snapshotted on one date against another. */
public final class SnapshotController {

    private SnapshotController() {
    }

    /** One person's line of a comparison: {@code then}/{@code now} are "" when there is no figure. */
    public record Line(long personId, String name, String then, String now) {
    }

    /**
     * GET /api/sheets/{id}/snapshots/compare?from=&to= — per person in list order, the due-total of
     * the SNAPSHOT written when the sheet's today was changed away from the from-date ("" when there
     * is none) and likewise for the to-date, or the person's due-total now when the to-date is blank.
     * When several snapshots were taken leaving the same date, the latest is used.
     */
    public static void compare(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String id = SheetController.sheetId(ctx);
        LocalDate from = date(ctx.queryParam("from"), "from");
        LocalDate to = date(ctx.queryParam("to"), "to");
        try (Connection c = SheetController.reading(ctx, id)) {
            Rollup.Snapshot current = Rollup.snapshot(c, id);
            Map<Long, String> thenFigures = from == null ? Map.of() : taken(c, id, from);
            Map<Long, String> nowFigures = to == null ? null : taken(c, id, to);
            List<Line> lines = new ArrayList<>();
            for (Map.Entry<Long, Rollup.Figures> e : current.people().entrySet()) {
                long personId = e.getKey();
                String then = thenFigures.getOrDefault(personId, "");
                String now = nowFigures == null ? e.getValue().dueTotal() : nowFigures.getOrDefault(personId, "");
                lines.add(new Line(personId, e.getValue().name(), then, now));
            }
            ctx.json(lines);
        }
    }

    private static LocalDate date(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(field + " must be a date (YYYY-MM-DD)");
        }
    }

    /** Each person's due-total in the latest snapshot taken leaving a date. */
    private static Map<Long, String> taken(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<Long, String> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, due_total FROM person_snapshot WHERE sheet_id = ? AND snapshot_date = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getString(2));
                }
            }
        }
        return out;
    }
}
