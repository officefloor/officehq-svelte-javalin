package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sheet comparison: the screen compares the loaded sheet's summary with another sheet's. It works
 * out the loaded sheet's figures itself; this gives the other sheet's part: per grade, the due-totals
 * of its people on that grade at its today (retired people left out), added up, as that sheet's
 * summary shows them. Reading it never starts the other sheet.
 */
final class CompareController {

    private CompareController() {
    }

    /** The other sheet's figures: whether it exists, and per grade its due-total (two decimals). */
    record Figures(boolean exists, Map<String, String> gradeDueTotals) {
    }

    /** GET /api/sheets/{id}/grade-dues — a sheet's summary due-total per grade, if the sheet exists. */
    static void gradeDues(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        Map<String, String> totals = new LinkedHashMap<>();
        try (Connection c = Database.dataSource().getConnection()) {
            if (!exists(c, sheet)) {
                ctx.json(new Figures(false, totals));
                return;
            }
            Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
            for (String g : ConsolidatedController.GRADES) {
                gradeDue.put(g, BigDecimal.ZERO.setScale(2));
            }
            ConsolidatedController.addGradeDues(c, sheet, Rollup.take(c, sheet), gradeDue);
            gradeDue.forEach((g, v) -> totals.put(g, v.toPlainString()));
        }
        ctx.json(new Figures(true, totals));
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
