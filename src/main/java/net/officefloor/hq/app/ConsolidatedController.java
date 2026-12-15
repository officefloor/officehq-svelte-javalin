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
    record Descendants(int sheets, int people, String dueTotal, String overdueTotal) {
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
            for (String child : sheets) {
                Rollup.SheetTotals t;
                if (asof == null) {
                    try (Connection c = Database.store().getConnection()) {
                        t = Rollup.totals(c, child);
                    }
                } else {
                    t = AsOfView.read(child, asof, c -> Rollup.totals(c, child));
                }
                people += t.people();
                due = due.add(t.dueTotal());
                overdue = overdue.add(t.overdueTotal());
            }
            ctx.json(new Descendants(sheets.size(), people, ClaimController.money(due), ClaimController.money(overdue)));
        } finally {
            Database.useScratch(scratch);
        }
    }
}
