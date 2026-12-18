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
import java.util.Map;
import java.util.TreeMap;
import java.time.LocalDate;
import java.util.Set;

/**
 * Consolidated figures: a sheet's children are the sheets naming it as their parent, its descendants
 * their children in turn. The screen shows, over the sheet and all its descendants, the number of
 * people and the due-total and overdue-total (each sheet's as that sheet shows it, added up). This
 * endpoint gives the descendants' part; the screen adds the sheet's own figures as it shows them.
 * While the screen shows an as-of date, every sheet of the tree is read as it stood at the end of that
 * day, with that date as its today. Per grade, the tree's people not retired (by their grade on their
 * sheet's today) have their due-totals added up; per status, the tree's claims are counted: the screen's own figures are as of the date, and so is each
 * descendant here (the tree itself is the parents as set; they are not dated).
 */
public final class ConsolidatedController {

    private ConsolidatedController() {
    }

    /** The descendants' figures, summed: people count, due-total and overdue-total. */
    record Figures(List<String> sheets, int peopleCount, String dueTotal, String overdueTotal,
            Map<String, String> gradeDueTotals, Map<String, Integer> statusCounts) {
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
        Map<String, BigDecimal> gradeDues = new TreeMap<>();
        Map<String, Integer> statuses = new TreeMap<>();
        for (String d : descendants) {
            // Each descendant read as the screen reads its own sheet: as of the screen's date, when set.
            try (Connection c = Database.read(ctx, d)) {
                Rollup.Snapshot s = Rollup.now(c, d);
                people += s.people().size();
                due = due.add(new BigDecimal(s.dueTotal()));
                overdue = overdue.add(new BigDecimal(s.overdueTotal()));
                addGradeDues(c, d, s, gradeDues);
                addStatusCounts(c, d, statuses);
            }
        }
        Map<String, String> gradeDueTotals = new TreeMap<>();
        gradeDues.forEach((g, v) -> gradeDueTotals.put(g, ClaimController.money(v)));
        ctx.json(new Figures(descendants, people, ClaimController.money(due), ClaimController.money(overdue),
                gradeDueTotals, statuses));
    }

    /**
     * Adds, per grade, the due-totals (n/a counting as 0.00) of the sheet's people not retired, each
     * by the grade they have on the sheet's today.
     */
    private static void addGradeDues(Connection c, String sheet, Rollup.Snapshot s, Map<String, BigDecimal> into)
            throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<PersonController.DatedGrade>> grades = PersonController.grades(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NULL ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    String grade = PersonController.gradeOn(grades.getOrDefault(id, List.of()), today);
                    Rollup.Figures f = s.people().get(id);
                    if (grade == null || f == null) {
                        continue;
                    }
                    BigDecimal d = "n/a".equals(f.dueTotal()) ? BigDecimal.ZERO.setScale(2) : new BigDecimal(f.dueTotal());
                    into.merge(grade, d, BigDecimal::add);
                }
            }
        }
    }

    /** Adds the count of the sheet's claims in each status. */
    private static void addStatusCounts(Connection c, String sheet, Map<String, Integer> into) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, COUNT(*) FROM claim WHERE sheet_id = ? GROUP BY status")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    into.merge(rs.getString(1), rs.getInt(2), Integer::sum);
                }
            }
        }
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
