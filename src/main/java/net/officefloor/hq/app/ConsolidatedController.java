package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * The consolidated figures of a sheet's descendants: its children (the sheets naming it as their parent), their
 * children and so on. The screen adds its own sheet's figures to these, so a sheet with no children shows its own.
 */
public final class ConsolidatedController {

    private ConsolidatedController() {
    }

    /** The descendants' figures added up: how many sheets, people, and their due-totals and overdue-totals;
     *  {@code own} the sheet's own figures as it shows them now (what an as-of view consolidates, as the
     *  consolidated figures are not dated). */
    record Descendants(int sheets, int people, String dueTotal, String overdueTotal, Own own) {
    }

    /** A sheet's own figures now: its people, due-total and overdue-total. */
    record Own(int people, String dueTotal, String overdueTotal) {
    }

    /**
     * GET /api/sheets/{sheet}/descendants -> Descendants: each descendant's figures as that sheet shows them now
     * (read from the store, even in an as-of view, as the parent a sheet names is not dated), added up.
     */
    public static void descendants(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        boolean scratch = Database.usingScratch();
        Database.useScratch(false);
        try (Connection c = Database.store().getConnection()) {
            int people = 0;
            BigDecimal due = BigDecimal.ZERO.setScale(2);
            BigDecimal overdue = BigDecimal.ZERO.setScale(2);
            var sheets = Rollup.descendants(c, sheet);
            for (String child : sheets) {
                Rollup.SheetTotals t = Rollup.totals(c, child);
                people += t.people();
                due = due.add(t.dueTotal());
                overdue = overdue.add(t.overdueTotal());
            }
            Rollup.SheetTotals self = Rollup.totals(c, sheet);
            ctx.json(new Descendants(sheets.size(), people, ClaimController.money(due), ClaimController.money(overdue),
                    new Own(self.people(), ClaimController.money(self.dueTotal()), ClaimController.money(self.overdueTotal()))));
        } finally {
            Database.useScratch(scratch);
        }
    }
}
