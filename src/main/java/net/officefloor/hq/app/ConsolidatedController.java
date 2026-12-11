package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Consolidated figures: a sheet's children are the sheets naming it as their parent (see
 * {@link Parents}). The screen shows figures over the sheet and all its descendants; it works out
 * the loaded sheet's own figures itself, and this gives the descendants' part: their people (retired
 * included) counted, and each descendant's due-total and overdue-total as that sheet shows them
 * ({@link Rollup#take}), added up. While the screen shows the sheet as of a date, every sheet of the
 * tree is taken as it stood at the end of that date, with that date as its today (see {@link AsOf}).
 */
final class ConsolidatedController {

    private ConsolidatedController() {
    }

    /** The sheet's own figures (as of the date the request carries, if any); the totals two decimals. */
    record Own(int peopleCount, String dueTotal, String overdueTotal) {
    }

    /**
     * The descendants' figures; the totals two decimals. {@code own} is the sheet's own figures, taken
     * the same way.
     */
    record Figures(int sheets, int peopleCount, String dueTotal, String overdueTotal, Own own) {
    }

    /** GET /api/sheets/{id}/descendants — the figures of the sheet's descendants, at any depth. */
    static void descendants(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        try (Connection c = AsOf.treeConnection(ctx, sheet)) {
            int people = 0;
            BigDecimal due = BigDecimal.ZERO.setScale(2);
            BigDecimal overdue = BigDecimal.ZERO.setScale(2);
            List<String> below = descendantsOf(c, sheet);
            for (String id : below) {
                Rollup.Snapshot at = Rollup.take(c, id);
                people += at.people().size();
                due = due.add(at.dueTotal());
                overdue = overdue.add(at.overdueTotal());
            }
            Rollup.Snapshot self = Rollup.take(c, sheet);
            Own own = new Own(self.people().size(), self.dueTotal().toPlainString(),
                    self.overdueTotal().toPlainString());
            ctx.json(new Figures(below.size(), people, due.toPlainString(), overdue.toPlainString(), own));
        }
    }

    /** Every sheet below this one, at any depth, each once; never the sheet itself. */
    static List<String> descendantsOf(Connection c, String sheet) throws SQLException {
        List<String> found = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(sheet));
        Deque<String> todo = new ArrayDeque<>(List.of(sheet));
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent = ? ORDER BY id")) {
            while (!todo.isEmpty()) {
                ps.setString(1, todo.removeFirst());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (seen.add(child)) {
                            found.add(child);
                            todo.addLast(child);
                        }
                    }
                }
            }
        }
        return found;
    }
}
