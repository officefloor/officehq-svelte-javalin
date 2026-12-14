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
 * A sheet's descendants: its children (the sheets naming it as their parent, read live), their
 * children, and so on; a repeat is skipped. The consolidated figures add a sheet's own figures (as
 * its screen shows them) to its descendants' figures, each as that sheet shows it now
 * ({@link Rollup#snapshot}).
 */
public final class ConsolidatedController {

    private ConsolidatedController() {
    }

    record Figures(int people, String dueTotal, String overdueTotal) {
    }

    /**
     * GET /api/sheets/{id}/descendants/figures -> {people, dueTotal, overdueTotal}: the descendants'
     * figures added up (0 with none), each sheet as it stands, even while the screen is shown as of a date.
     */
    public static void figures(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        int people = 0;
        BigDecimal due = BigDecimal.ZERO;
        BigDecimal overdue = BigDecimal.ZERO;
        try (Connection c = Database.live().getConnection()) {
            for (String d : descendants(c, sheet)) {
                Rollup.Snapshot s = Rollup.snapshot(c, d);
                people += s.people().size();
                due = due.add(new BigDecimal(s.dueTotal()));
                overdue = overdue.add(new BigDecimal(s.overdueTotal()));
            }
        }
        ctx.json(new Figures(people, due.setScale(2).toPlainString(), overdue.setScale(2).toPlainString()));
    }

    /** The sheet's descendants, breadth first, the sheet itself and repeats left out. */
    static List<String> descendants(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        seen.add(sheet);
        Deque<String> queue = new ArrayDeque<>(List.of(sheet));
        while (!queue.isEmpty()) {
            for (String child : children(c, queue.poll())) {
                if (seen.add(child)) {
                    out.add(child);
                    queue.add(child);
                }
            }
        }
        return out;
    }

    private static List<String> children(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.sheet_id FROM PUBLIC.sheet_setting s JOIN PUBLIC.sheet sh ON sh.id = s.sheet_id"
                        + " WHERE s.setting_key = ? AND s.setting_value = ? ORDER BY s.sheet_id")) {
            ps.setString(1, SettingController.PARENT);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }
}
