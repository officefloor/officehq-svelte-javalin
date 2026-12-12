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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.time.LocalDate;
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
     * The descendants' figures; the totals two decimals. {@code overdueCount} is how many of the
     * descendants' claims that count are overdue, as each sheet's rollup counts them. {@code own} is the sheet's own figures, taken
     * the same way.
     */
    record Figures(int sheets, int peopleCount, String dueTotal, String overdueTotal, Own own,
            Map<String, String> gradeDueTotals, Map<String, Integer> statusCounts, Tree tree, int overdueCount) {
    }

    /**
     * The figures over the whole tree (the sheet and all its descendants), the totals two decimals:
     * the people counted once each across the tree (people whose names or aliases match, as names are
     * compared, are one person), and the due-total, overdue-total, settled-total, open-total and cut
     * total each trimmed once over every person of the tree ({@link Rollup#trimmedSum}).
     */
    record Tree(int peopleCount, String dueTotal, String overdueTotal, String settledTotal, String openTotal,
            String cutTotal) {
    }

    /** The statuses a claim can be in. */
    private static final List<String> STATUSES = List.of("DRAFT", "OPEN", "PENDING", "SETTLED", "VOID", "REVIEW");

    /** GET /api/sheets/{id}/descendants — the figures of the sheet's descendants, at any depth. */
    static void descendants(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        try (Connection c = AsOf.treeConnection(ctx, sheet)) {
            int people = 0;
            int overdueCount = 0;
            BigDecimal due = BigDecimal.ZERO.setScale(2);
            BigDecimal overdue = BigDecimal.ZERO.setScale(2);
            Map<String, BigDecimal> gradeDue = new LinkedHashMap<>();
            for (String g : Grades.all(c, sheet)) {
                gradeDue.put(g, BigDecimal.ZERO.setScale(2));
            }
            Map<String, Integer> statusCounts = new LinkedHashMap<>();
            for (String s : STATUSES) {
                statusCounts.put(s, 0);
            }
            List<String> below = descendantsOf(c, sheet);
            List<BigDecimal> treeDues = new ArrayList<>();
            List<BigDecimal> treeOverdues = new ArrayList<>();
            List<BigDecimal> treeSettled = new ArrayList<>();
            List<BigDecimal> treeOpen = new ArrayList<>();
            List<BigDecimal> treeCuts = new ArrayList<>();
            Map<Long, Set<String>> treeKeys = new LinkedHashMap<>();
            for (String id : below) {
                Rollup.Snapshot at = Rollup.take(c, id);
                addTreeFigures(c, id, at, treeDues, treeOverdues, treeKeys);
                addTreeSplits(at, treeSettled, treeOpen, treeCuts);
                people += at.people().size();
                for (Rollup.Figures f : at.people().values()) {
                    overdueCount += f.overdueCount();
                }
                due = due.add(at.dueTotal());
                overdue = overdue.add(at.overdueTotal());
                addGradeDues(c, id, at, gradeDue);
                addStatusCounts(c, id, statusCounts);
            }
            Map<String, String> gradeDueTotals = new LinkedHashMap<>();
            gradeDue.forEach((g, v) -> gradeDueTotals.put(g, v.toPlainString()));
            Rollup.Snapshot self = Rollup.take(c, sheet);
            addTreeFigures(c, sheet, self, treeDues, treeOverdues, treeKeys);
            addTreeSplits(self, treeSettled, treeOpen, treeCuts);
            Own own = new Own(self.people().size(), self.dueTotal().toPlainString(),
                    self.overdueTotal().toPlainString());
            Tree tree = new Tree(distinctPeople(treeKeys), Rollup.trimmedSum(treeDues).toPlainString(),
                    Rollup.trimmedSum(treeOverdues).toPlainString(), Rollup.trimmedSum(treeSettled).toPlainString(),
                    Rollup.trimmedSum(treeOpen).toPlainString(), Rollup.trimmedSum(treeCuts).toPlainString());
            ctx.json(new Figures(below.size(), people, due.toPlainString(), overdue.toPlainString(), own,
                    gradeDueTotals, statusCounts, tree, overdueCount));
        }
    }

    /**
     * Adds each of the sheet's people's due-total (as the sheet shows it; n/a counts as nothing) to
     * the grade they are on at the sheet's today; retired people are left out.
     */
    static void addGradeDues(Connection c, String sheet, Rollup.Snapshot at, Map<String, BigDecimal> gradeDue)
            throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, NavigableMap<LocalDate, String>> grades = Grades.dated(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, grade FROM person WHERE sheet_id = ? AND retired_from IS NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    Rollup.Figures figures = at.people().get(id);
                    if (figures == null || figures.dueTotal() == null) {
                        continue;
                    }
                    String grade = Grades.on(rs.getString(2), grades.get(id), today);
                    gradeDue.merge(grade, figures.dueTotal(), BigDecimal::add);
                }
            }
        }
    }

    /**
     * Adds the sheet's people to the tree's figures: each person's due-total (n/a left out) and
     * overdue-total, as the sheet shows them, and their name and aliases as names are compared.
     */
    private static void addTreeFigures(Connection c, String sheet, Rollup.Snapshot at, List<BigDecimal> dues,
            List<BigDecimal> overdues, Map<Long, Set<String>> keys) throws SQLException {
        for (Map.Entry<Long, Rollup.Figures> e : at.people().entrySet()) {
            Rollup.Figures f = e.getValue();
            if (f.dueTotal() != null) {
                dues.add(f.dueTotal());
            }
            overdues.add(f.overdueTotal());
            keys.put(e.getKey(), new HashSet<>());
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name_key FROM person WHERE sheet_id = ? "
                        + "UNION ALL SELECT person_id, alias_key FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Set<String> of = keys.get(rs.getLong(1));
                    if (of != null && rs.getString(2) != null) {
                        of.add(rs.getString(2).strip());
                    }
                }
            }
        }
    }

    /** Adds each of the sheet's people's settled-total, open-total and cut total, as the sheet shows them. */
    private static void addTreeSplits(Rollup.Snapshot at, List<BigDecimal> settled, List<BigDecimal> open,
            List<BigDecimal> cuts) {
        for (Rollup.Figures f : at.people().values()) {
            settled.add(f.settledTotal());
            open.add(f.openTotal());
            cuts.add(f.cutTotal());
        }
    }

    /** How many people there are once those sharing a name or alias (as names are compared) are taken as one. */
    private static int distinctPeople(Map<Long, Set<String>> keys) {
        Map<Long, Long> parent = new HashMap<>();
        Map<String, Long> byKey = new HashMap<>();
        for (Map.Entry<Long, Set<String>> e : keys.entrySet()) {
            parent.put(e.getKey(), e.getKey());
            for (String key : e.getValue()) {
                Long other = byKey.putIfAbsent(key, e.getKey());
                if (other != null) {
                    parent.put(root(parent, e.getKey()), root(parent, other));
                }
            }
        }
        Set<Long> roots = new HashSet<>();
        for (Long id : parent.keySet()) {
            roots.add(root(parent, id));
        }
        return roots.size();
    }

    private static Long root(Map<Long, Long> parent, Long id) {
        Long at = id;
        while (!parent.get(at).equals(at)) {
            at = parent.get(at);
        }
        return at;
    }

    /** Counts the sheet's claims in each status. */
    private static void addStatusCounts(Connection c, String sheet, Map<String, Integer> counts) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, COUNT(*) FROM claim WHERE sheet_id = ? GROUP BY status")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    counts.merge(rs.getString(1), rs.getInt(2), Integer::sum);
                }
            }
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
