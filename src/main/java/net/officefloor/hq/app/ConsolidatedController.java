package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Consolidated figures: a sheet's children are the sheets naming it as their parent, its descendants
 * their children in turn. The screen shows, over the sheet and all its descendants, the number of
 * people and the due-total and overdue-total (each sheet's as that sheet shows it, added up). This
 * endpoint gives the descendants' part; the screen adds the sheet's own figures as it shows them.
 * While the screen shows an as-of date, every sheet of the tree is read as it stood at the end of that
 * day, with that date as its today: the screen's own figures are as of the date, and so is each
 * descendant here (the tree itself is the parents as set; they are not dated).
 */
public final class ConsolidatedController {

    private ConsolidatedController() {
    }

    /** The descendants' figures, summed: people count, due-total and overdue-total. */
    record Figures(List<String> sheets, int peopleCount, String dueTotal, String overdueTotal) {
    }

    /** GET /api/sheets/{id}/consolidated — the figures of the sheet's descendants (itself excluded). */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<String> descendants;
        try (Connection c = Database.dataSource().getConnection()) {
            descendants = descendants(c, sheet);
        }
        int people = 0;
        BigDecimal due = BigDecimal.ZERO.setScale(2);
        BigDecimal overdue = BigDecimal.ZERO.setScale(2);
        for (String d : descendants) {
            // Each descendant read as the screen reads its own sheet: as of the screen's date, when set.
            try (Connection c = Database.read(ctx, d)) {
                Rollup.Snapshot s = Rollup.now(c, d);
                people += s.people().size();
                due = due.add(new BigDecimal(s.dueTotal()));
                overdue = overdue.add(new BigDecimal(s.overdueTotal()));
            }
        }
        ctx.json(new Figures(descendants, people, ClaimController.money(due), ClaimController.money(overdue)));
    }

    /** Every sheet below this one (children, their children, ...), each once, never the sheet itself. */
    static List<String> descendants(Connection c, String sheet) throws SQLException {
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> todo = new ArrayDeque<>(List.of(sheet));
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT sp.sheet_id FROM sheet_parent sp JOIN sheet s ON s.id = sp.sheet_id WHERE sp.parent_id = ? ORDER BY sp.sheet_id")) {
            while (!todo.isEmpty()) {
                ps.setString(1, todo.pop());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (!child.equals(sheet) && seen.add(child)) {
                            todo.add(child);
                        }
                    }
                }
            }
        }
        return new ArrayList<>(seen);
    }
}
