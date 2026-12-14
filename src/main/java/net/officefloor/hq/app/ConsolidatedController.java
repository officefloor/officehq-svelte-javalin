package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A sheet's descendants: its children (the sheets naming it as their parent, read live), their
 * children, and so on; a repeat is skipped. The consolidated figures add a sheet's own figures (as
 * its screen shows them) to its descendants' figures, each as that sheet shows it now
 * ({@link Rollup#snapshot}); while the screen is shown as of a date ({@link AsOfView}), each as it
 * stood at the end of that date, with that date as its today ({@link SheetHistory#view}).
 */
public final class ConsolidatedController {

    private ConsolidatedController() {
    }

    record Figures(int people, String dueTotal, String overdueTotal) {
    }

    /** The descendants' figures added up, and the sheet's own figures as it stands. */
    record Consolidated(int people, String dueTotal, String overdueTotal, Figures own,
            Map<String, String> gradeDueTotals, Map<String, Integer> statusCounts) {
    }

    static final List<String> GRADES = List.of("A", "B", "C");

    static final List<String> STATUSES = List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "VOID", "REVIEW");

    /**
     * GET /api/sheets/{id}/descendants/figures -> {people, dueTotal, overdueTotal, gradeDueTotals,
     * statusCounts}: the descendants'
     * figures added up (0 with none), each sheet as it stands, or, while the screen is shown as of a
     * date, as it stood at the end of that date; and {own}: the sheet's own figures the same way.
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
        Figures own = new Figures(0, "0.00", "0.00");
        Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
        GRADES.forEach(g -> gradeDue.put(g, BigDecimal.ZERO));
        Map<String, Integer> statuses = new LinkedHashMap<>();
        STATUSES.forEach(st -> statuses.put(st, 0));
        LocalDate asOf = AsOfView.date(ctx);
        try (Connection c = Database.live().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM PUBLIC.sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        Rollup.Snapshot s = snapshot(c, sheet, asOf);
                        own = new Figures(s.people().size(), s.dueTotal(), s.overdueTotal());
                    }
                }
            }
            for (String d : descendants(c, sheet)) {
                Rollup.Snapshot s = snapshot(c, d, asOf);
                people += s.people().size();
                due = due.add(new BigDecimal(s.dueTotal()));
                overdue = overdue.add(new BigDecimal(s.overdueTotal()));
                // per grade: the due-totals of the people not retired on it (n/a skipped)
                for (Rollup.Figures p : s.people().values()) {
                    if (!p.retired() && p.grade() != null && gradeDue.containsKey(p.grade())
                            && !"n/a".equals(p.dueTotal())) {
                        gradeDue.merge(p.grade(), new BigDecimal(p.dueTotal()), BigDecimal::add);
                    }
                }
                s.statusCounts().forEach((st, n) -> statuses.merge(st, n, Integer::sum));
            }
        }
        Map<String, String> gradeDueTotals = new LinkedHashMap<>();
        gradeDue.forEach((g, v) -> gradeDueTotals.put(g, v.setScale(2).toPlainString()));
        ctx.json(new Consolidated(people, due.setScale(2).toPlainString(), overdue.setScale(2).toPlainString(), own,
                gradeDueTotals, statuses));
    }

    /**
     * A sheet's figures as it stands (asOf null), or as it stood at the end of asOf with that date as
     * its today, worked out by the same code on a view of it ({@link SheetHistory#view}).
     */
    private static Rollup.Snapshot snapshot(Connection c, String sheet, LocalDate asOf) throws SQLException {
        if (asOf == null) {
            return Rollup.snapshot(c, sheet);
        }
        String schema;
        synchronized (Audit.class) { // one schema change at a time: H2 locks its catalogue for each
            schema = SheetHistory.view(c, sheet, asOf);
        }
        if (schema == null) {
            return Rollup.snapshot(c, sheet);
        }
        try (Statement st = c.createStatement()) {
            st.execute("SET SCHEMA " + schema);
            AsOfView.setAsOf(asOf); // ancestors' rates as of the date too
            try {
                return Rollup.snapshot(c, sheet);
            } finally {
                AsOfView.setAsOf(null);
                st.execute("SET SCHEMA PUBLIC");
                synchronized (Audit.class) {
                    SheetHistory.drop(c, schema);
                }
            }
        }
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
