package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Comparing two snapshot dates: per person in list order, {@code <name> <then> <now>}. {@code then}
 * is the due-total of the SNAPSHOT written when the sheet's today was changed away from the
 * from-date (the latest one, when it was left more than once), empty when there is none; {@code now}
 * likewise for the to-date, or the person's due-total now when the to-date is blank. A blank
 * from-date is the sheet's today. Each line is trimmed: an empty figure leaves no trailing space.
 */
public final class SnapshotCompareController {

    private SnapshotCompareController() {
    }

    /** GET /api/sheets/{id}/snapshot-compare?from=yyyy-mm-dd&to=yyyy-mm-dd -> ["<name> <then> <now>", ...]. */
    public static void compare(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        LocalDate from = date(ctx.queryParam("from"), "from");
        if (from == null) {
            from = SheetController.today(sheet);
        }
        LocalDate to = date(ctx.queryParam("to"), "to");
        List<String> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            Rollup.Snapshot now = Rollup.snapshot(c, sheet);
            Map<Long, String> then = dueTotals(c, sheet, from);
            Map<Long, String> later = to == null ? null : dueTotals(c, sheet, to);
            for (Map.Entry<Long, Rollup.Figures> e : now.people().entrySet()) {
                String a = then.getOrDefault(e.getKey(), "");
                String b = later == null ? e.getValue().dueTotal() : later.getOrDefault(e.getKey(), "");
                out.add((e.getValue().name() + " " + a + " " + b).trim().replaceAll(" +", " "));
            }
        }
        ctx.json(out);
    }

    /** Each person's due-total in the latest SNAPSHOT written for them on leaving the day. */
    private static Map<Long, String> dueTotals(Connection c, String sheet, LocalDate day) throws SQLException {
        Map<Long, String> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, due_total FROM person_snapshot WHERE sheet_id = ? AND snapshot_day = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getString(2)); // a later one supersedes an earlier
                }
            }
        }
        return out;
    }

    private static LocalDate date(String text, String field) {
        if (text == null || text.isBlank()) {
            return null;
        }
        LocalDate d = SheetController.parseDate(text);
        if (d == null) {
            throw new BadRequestResponse(field + " must be a date yyyy-mm-dd");
        }
        return d;
    }
}
