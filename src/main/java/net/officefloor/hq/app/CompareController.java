package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Another sheet's figures for comparing with the active one: per grade, its summary due-total (the due-totals of
 * the people on the grade on that sheet's today, retired left out, n/a skipped).
 */
public final class CompareController {

    private CompareController() {
    }

    /** The other sheet's per-grade due-totals; {@code exists} is false (and the map empty) for a sheet never used. */
    record Other(boolean exists, Map<String, String> gradeDueTotals) {
    }

    /** GET /api/sheets/{sheet}/compare?other=id -> Other: the other sheet's figures as its summary shows them now. */
    public static void compare(Context ctx) throws SQLException {
        String other = ctx.queryParam("other");
        other = other == null ? "" : other.trim();
        boolean scratch = Database.usingScratch();
        Database.useScratch(false);
        try (Connection c = Database.store().getConnection()) {
            if (other.isEmpty() || !exists(c, other)) {
                ctx.json(new Other(false, Map.of()));
                return;
            }
            Map<String, String> due = new LinkedHashMap<>();
            for (Map.Entry<String, BigDecimal> e : Rollup.breakdown(c, other).gradeDue().entrySet()) {
                due.put(e.getKey(), ClaimController.money(e.getValue()));
            }
            ctx.json(new Other(true, due));
        } finally {
            Database.useScratch(scratch);
        }
    }

    private static boolean exists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
