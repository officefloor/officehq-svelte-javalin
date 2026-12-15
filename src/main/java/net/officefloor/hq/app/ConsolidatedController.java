package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;

/**
 * The consolidated figures of a sheet's descendants: its children (the sheets naming it as their parent), their
 * children and so on. The screen adds its own sheet's figures to these, so a sheet with no children shows its own.
 */
public final class ConsolidatedController {

    private ConsolidatedController() {
    }

    /** The descendants' figures added up: how many sheets, people, and their due-totals and overdue-totals. */
    record Descendants(int sheets, int people, String dueTotal, String overdueTotal,
            java.util.Map<String, String> gradeDueTotals, java.util.Map<String, Integer> statusCounts) {
    }

    /**
     * GET /api/sheets/{sheet}/descendants -> Descendants: each descendant's figures as that sheet shows them, added
     * up. The tree is the one the sheets name now (a parent is not dated); with an as-of date, each descendant is
     * taken as it stood at the end of that day, with that date as its today.
     */
    public static void descendants(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        LocalDate asof = AsOfView.of(ctx);
        boolean scratch = Database.usingScratch();
        Database.useScratch(false);
        try {
            java.util.List<String> sheets;
            try (Connection c = Database.store().getConnection()) {
                sheets = Rollup.descendants(c, sheet);
            }
            int people = 0;
            BigDecimal due = BigDecimal.ZERO.setScale(2);
            BigDecimal overdue = BigDecimal.ZERO.setScale(2);
            java.util.Map<String, BigDecimal> gradeDue = new java.util.LinkedHashMap<>();
            for (String g : Rollup.GRADES) gradeDue.put(g, BigDecimal.ZERO.setScale(2));
            java.util.Map<String, Integer> statusCount = new java.util.LinkedHashMap<>();
            for (String st : Rollup.STATUSES) statusCount.put(st, 0);
            for (String child : sheets) {
                Rollup.SheetTotals t;
                Rollup.Breakdown b;
                if (asof == null) {
                    try (Connection c = Database.store().getConnection()) {
                        t = Rollup.totals(c, child);
                        b = Rollup.breakdown(c, child);
                    }
                } else {
                    Object[] both = AsOfView.read(child, asof, c -> new Object[] {Rollup.totals(c, child), Rollup.breakdown(c, child)});
                    t = (Rollup.SheetTotals) both[0];
                    b = (Rollup.Breakdown) both[1];
                }
                b.gradeDue().forEach((g, v) -> gradeDue.merge(g, v, BigDecimal::add));
                b.statusCount().forEach((st, n) -> statusCount.merge(st, n, Integer::sum));
                people += t.people();
                due = due.add(t.dueTotal());
                overdue = overdue.add(t.overdueTotal());
            }
            ctx.json(new Descendants(sheets.size(), people, ClaimController.money(due), ClaimController.money(overdue),
                    gradeDue.entrySet().stream().collect(java.util.stream.Collectors.toMap(java.util.Map.Entry::getKey,
                            e -> ClaimController.money(e.getValue()), (a, x) -> a, java.util.LinkedHashMap::new)),
                    statusCount));
        } finally {
            Database.useScratch(scratch);
        }
    }
}
