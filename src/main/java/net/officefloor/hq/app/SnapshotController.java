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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Two snapshot dates compared: one line per person, in list order, "&lt;name&gt; &lt;then&gt;
 * &lt;now&gt;". {@code then} is the due-total of the SNAPSHOT written when the sheet's today was
 * changed away from the from-date (empty when there is none), {@code now} likewise for the to-date,
 * or the person's due-total now when the to-date is blank. A line is trimmed: an empty figure leaves
 * no trailing space (an empty then-figure leaves its column, two spaces, before the now-figure).
 */
public final class SnapshotController {

    private SnapshotController() {
    }

    /** GET /api/sheets/{id}/snapshots/compare?from=yyyy-MM-dd&amp;to=yyyy-MM-dd (to may be blank). */
    public static void compare(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        LocalDate from = date(ctx.queryParam("from"));
        LocalDate to = date(ctx.queryParam("to"));
        if (from == null) {
            throw new BadRequestResponse("A from-date is needed");
        }
        List<String> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            Rollup.Snapshot now = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            Map<Long, String> then = dueTotals(c, sheet, from);
            Map<Long, String> later = to == null ? null : dueTotals(c, sheet, to);
            for (Map.Entry<Long, Rollup.Figures> e : now.people().entrySet()) {
                String a = then.getOrDefault(e.getKey(), "");
                String b = later == null ? e.getValue().dueTotal() : later.getOrDefault(e.getKey(), "");
                lines.add((e.getValue().name() + " " + a + " " + b).stripTrailing());
            }
        }
        ctx.json(Map.of("lines", lines));
    }

    /** Each person's due-total in the latest SNAPSHOT written on leaving {@code day}, by person id. */
    private static Map<Long, String> dueTotals(Connection c, String sheet, LocalDate day) throws SQLException {
        Map<Long, String> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, due_total FROM person_snapshot WHERE sheet_id = ? AND left_date = ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getString(2)); // a later one replaces an earlier
                }
            }
        }
        return out;
    }

    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Type a date as yyyy-mm-dd");
        }
    }
}
