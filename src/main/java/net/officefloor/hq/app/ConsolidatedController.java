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
import java.util.HashMap;
import java.util.Locale;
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
 *
 * <p>The tree's people count, due-total and overdue-total are taken over the whole tree, the sheet
 * itself included: people whose names or aliases match (as names are compared, case and surrounding
 * spaces ignored), on any sheets of the tree, are one person; and the trim rule applies once, over
 * every person's figure of the tree (each person row's figure on its sheet; n/a is no figure),
 * leaving out the single highest and the single lowest when three or more have one. The tree's
 * settled-, open- and cut totals are trimmed the same way, once over every person row's figure.
 */
public final class ConsolidatedController {

    private ConsolidatedController() {
    }

    /** The descendants' figures, summed: people count, due-total and overdue-total; and their overdue claims that count. */
    record Figures(List<String> sheets, int peopleCount, String dueTotal, String overdueTotal,
            Map<String, String> gradeDueTotals, Map<String, Integer> statusCounts,
            int treePeopleCount, String treeDueTotal, String treeOverdueTotal, int overdueCount,
            String treeSettledTotal, String treeOpenTotal, String treeCutTotal) {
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
        int overdueCount = 0;
        for (String d : descendants) {
            // Each descendant read as the screen reads its own sheet: as of the screen's date, when set.
            try (Connection c = Database.read(ctx, d)) {
                Rollup.Snapshot s = Rollup.now(c, d);
                people += s.people().size();
                due = due.add(new BigDecimal(s.dueTotal()));
                overdue = overdue.add(new BigDecimal(s.overdueTotal()));
                overdueCount += s.overdueCount();
                addGradeDues(c, d, s, gradeDues);
                addStatusCounts(c, d, statuses);
            }
        }
        Map<String, String> gradeDueTotals = new TreeMap<>();
        gradeDues.forEach((g, v) -> gradeDueTotals.put(g, ClaimController.money(v)));
        Tree tree = tree(ctx, sheet, descendants);
        ctx.json(new Figures(descendants, people, ClaimController.money(due), ClaimController.money(overdue),
                gradeDueTotals, statuses, tree.people(), ClaimController.money(tree.due()),
                ClaimController.money(tree.overdue()), overdueCount,
                ClaimController.money(tree.settled()), ClaimController.money(tree.open()),
                ClaimController.money(tree.cut())));
    }

    /** Another sheet's per-grade due-totals, for comparing with this one; none when it does not exist. */
    record Comparison(boolean exists, Map<String, String> gradeDueTotals) {
    }

    /** GET /api/sheets/{id}/compare?other=X — the other sheet's per-grade due-totals, as its summary shows them. */
    public static void compare(Context ctx) throws SQLException {
        String other = ctx.queryParam("other") == null ? "" : ctx.queryParam("other").trim();
        boolean exists = false;
        if (!other.isEmpty()) {
            try (Connection c = Database.dataSource().getConnection();
                    PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
                ps.setString(1, other);
                try (ResultSet rs = ps.executeQuery()) {
                    exists = rs.next();
                }
            }
        }
        Map<String, String> totals = new TreeMap<>();
        if (exists) {
            Map<String, BigDecimal> dues = new TreeMap<>();
            try (Connection c = Database.read(ctx, other)) {
                addGradeDues(c, other, Rollup.now(c, other), dues);
            }
            dues.forEach((g, v) -> totals.put(g, ClaimController.money(v)));
        }
        ctx.json(new Comparison(exists, totals));
    }

    private record Tree(int people, BigDecimal due, BigDecimal overdue, BigDecimal settled, BigDecimal open, BigDecimal cut) {
    }

    /**
     * The whole tree's figures (the sheet and its descendants, each read as the screen reads it):
     * the people counted once across the tree, matched by name or alias as names are compared; and
     * the due- and overdue-totals over every person's figure of the tree, trimmed once.
     */
    private static Tree tree(Context ctx, String sheet, List<String> descendants) throws SQLException {
        List<String> sheets = new ArrayList<>();
        sheets.add(sheet);
        sheets.addAll(descendants);
        List<BigDecimal> dues = new ArrayList<>();
        List<BigDecimal> overdues = new ArrayList<>();
        List<BigDecimal> settleds = new ArrayList<>();
        List<BigDecimal> opens = new ArrayList<>();
        List<BigDecimal> cuts = new ArrayList<>();
        // Union-find over the tree's person rows, joined through the name keys they carry.
        List<Integer> parent = new ArrayList<>();
        Map<String, Integer> byKey = new HashMap<>();
        for (String d : sheets) {
            try (Connection c = Database.read(ctx, d)) {
                Rollup.Snapshot s = Rollup.now(c, d);
                Map<Long, Long> cutCents = Cuts.totals(c, d, SheetController.today(c, d));
                Map<Long, List<String>> keys = new HashMap<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
                    ps.setString(1, d);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            keys.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(key(rs.getString(2)));
                        }
                    }
                }
                for (Map.Entry<Long, Rollup.Figures> e : s.people().entrySet()) {
                    Rollup.Figures f = e.getValue();
                    if (!"n/a".equals(f.dueTotal())) {
                        dues.add(new BigDecimal(f.dueTotal()));
                    }
                    overdues.add(new BigDecimal(f.overdueTotal()));
                    settleds.add(new BigDecimal(f.settledTotal()));
                    opens.add(new BigDecimal(f.openTotal()));
                    cuts.add(BigDecimal.valueOf(cutCents.getOrDefault(e.getKey(), 0L), 2));
                    int me = parent.size();
                    parent.add(me);
                    List<String> mine = new ArrayList<>(keys.getOrDefault(e.getKey(), List.of()));
                    mine.add(key(f.name()));
                    for (String k : mine) {
                        Integer other = byKey.putIfAbsent(k, me);
                        if (other != null) {
                            parent.set(find(parent, me), find(parent, other));
                        }
                    }
                }
            }
        }
        int people = 0;
        for (int i = 0; i < parent.size(); i++) {
            if (find(parent, i) == i) {
                people++;
            }
        }
        return new Tree(people, Rollup.trimmedSum(dues), Rollup.trimmedSum(overdues),
                Rollup.trimmedSum(settleds), Rollup.trimmedSum(opens), Rollup.trimmedSum(cuts));
    }

    private static int find(List<Integer> parent, int i) {
        while (parent.get(i) != i) {
            parent.set(i, parent.get(parent.get(i)));
            i = parent.get(i);
        }
        return i;
    }

    private static String key(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * Adds, per grade, the due-totals (n/a counting as 0.00) of the sheet's people not retired, each
     * by the grade they have on the sheet's today.
     */
    static void addGradeDues(Connection c, String sheet, Rollup.Snapshot s, Map<String, BigDecimal> into)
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
