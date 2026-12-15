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
            java.util.Map<String, String> gradeDueTotals, java.util.Map<String, Integer> statusCounts,
            java.util.List<PersonFigures> persons, int overdueCount) {
    }

    /**
     * One descendant person's figures, for the screen to trim once over the whole tree and count each person once:
     * their name and aliases in comparison form, their due-total (null when n/a) and overdue-total; and, for the
     * tree export, their sheet, name and grade in force on that sheet's today; then their settled-total, open-total
     * and cut total, which the screen also trims once over the tree. Each sheet's people come in list order.
     */
    record PersonFigures(java.util.List<String> keys, String dueTotal, String overdueTotal, String sheet, String name,
            String grade, String settledTotal, String openTotal, String cutTotal) {
    }

    /** Every person's figures on the sheet, with their name and aliases in comparison form (trimmed, lower-cased). */
    private static java.util.List<PersonFigures> persons(Connection c, String sheet, int[] overdueCounts) throws SQLException {
        java.util.Map<Long, Rollup.Figures> figures = Rollup.figures(c, sheet);
        java.util.Map<Long, BigDecimal> cuts = PoolCuts.personTotals(c, sheet);
        java.util.Map<Long, java.util.List<String>> aliases = new java.util.HashMap<>();
        try (java.sql.PreparedStatement ps = c.prepareStatement("SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.computeIfAbsent(rs.getLong(1), k -> new java.util.ArrayList<>()).add(key(rs.getString(2)));
                }
            }
        }
        java.util.List<PersonFigures> out = new java.util.ArrayList<>();
        for (var e : figures.entrySet()) {
            overdueCounts[0] += e.getValue().overdueCount();
            java.util.List<String> keys = new java.util.ArrayList<>();
            keys.add(key(e.getValue().name()));
            keys.addAll(aliases.getOrDefault(e.getKey(), java.util.List.of()));
            BigDecimal due = e.getValue().dueTotal();
            out.add(new PersonFigures(keys, due == null ? null : ClaimController.money(due),
                    ClaimController.money(e.getValue().overdueTotal()), sheet, e.getValue().name(), e.getValue().grade(),
                    ClaimController.money(e.getValue().settledTotal()), ClaimController.money(e.getValue().openTotal()),
                    ClaimController.money(cuts.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2)))));
        }
        return out;
    }

    /** The comparison form of a name or alias, as the store's {@code LOWER} makes it. */
    private static String key(String text) {
        return text.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * GET /api/sheets/{sheet}/descendants -> Descendants: each descendant's figures as that sheet shows them, added
     * up. The tree is the one the sheets name now (a parent is not dated); with an as-of date, each descendant is
     * taken as it stood at the end of that day, with that date as its today.
     */
    public static void descendants(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        LocalDate asof = AsOfView.of(ctx);
        LocalDate preview = AsOfView.previewOf(ctx);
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
            java.util.List<PersonFigures> persons = new java.util.ArrayList<>();
            // how many overdue claims that count, over the descendants (the steward's dashboard adds these up)
            int[] overdueCount = {0};
            for (String child : sheets) {
                Rollup.SheetTotals t;
                Rollup.Breakdown b;
                java.util.List<PersonFigures> ps;
                if (asof == null && preview == null) {
                    try (Connection c = Database.store().getConnection()) {
                        t = Rollup.totals(c, child);
                        b = Rollup.breakdown(c, child);
                        ps = persons(c, child, overdueCount);
                    }
                } else {
                    AsOfView.Read<Object[]> figures = c -> new Object[] {Rollup.totals(c, child), Rollup.breakdown(c, child), persons(c, child, overdueCount)};
                    Object[] all = asof != null ? AsOfView.read(child, asof, figures) : AsOfView.readPreview(child, preview, figures);
                    t = (Rollup.SheetTotals) all[0];
                    b = (Rollup.Breakdown) all[1];
                    @SuppressWarnings("unchecked")
                    java.util.List<PersonFigures> read = (java.util.List<PersonFigures>) all[2];
                    ps = read;
                }
                persons.addAll(ps);
                b.gradeDue().forEach((g, v) -> gradeDue.merge(g, v, BigDecimal::add));
                b.statusCount().forEach((st, n) -> statusCount.merge(st, n, Integer::sum));
                people += t.people();
                due = due.add(t.dueTotal());
                overdue = overdue.add(t.overdueTotal());
            }
            ctx.json(new Descendants(sheets.size(), people, ClaimController.money(due), ClaimController.money(overdue),
                    gradeDue.entrySet().stream().collect(java.util.stream.Collectors.toMap(java.util.Map.Entry::getKey,
                            e -> ClaimController.money(e.getValue()), (a, x) -> a, java.util.LinkedHashMap::new)),
                    statusCount, persons, overdueCount[0]));
        } finally {
            Database.useScratch(scratch);
        }
    }

    /**
     * GET /api/sheets/{sheet}/tree-people -> PersonFigures[]: the people of every other sheet of the sheet's whole
     * tree (its root, found by following parents, and all the root's descendants), sheet by sheet in id order, each
     * sheet's people in list order. With an as-of date (or a preview), each sheet as it stood then, as
     * {@link #descendants} takes them.
     */
    public static void treePeople(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        LocalDate asof = AsOfView.of(ctx);
        LocalDate preview = AsOfView.previewOf(ctx);
        boolean scratch = Database.usingScratch();
        Database.useScratch(false);
        try {
            java.util.List<String> sheets = new java.util.ArrayList<>();
            try (Connection c = Database.store().getConnection()) {
                // the root: follow parents until a sheet names none (or the chain comes round again)
                String root = sheet;
                java.util.Set<String> seen = new java.util.HashSet<>(java.util.List.of(sheet));
                for (String p = Rollup.parentOf(c, root); p != null && seen.add(p); p = Rollup.parentOf(c, p)) {
                    root = p;
                }
                java.util.Set<String> tree = new java.util.TreeSet<>(Rollup.descendants(c, root));
                tree.add(root);
                tree.remove(sheet);
                sheets.addAll(tree);
            }
            int[] overdueCount = {0};
            java.util.List<PersonFigures> persons = new java.util.ArrayList<>();
            for (String other : sheets) {
                if (asof == null && preview == null) {
                    try (Connection c = Database.store().getConnection()) {
                        persons.addAll(persons(c, other, overdueCount));
                    }
                } else {
                    AsOfView.Read<java.util.List<PersonFigures>> read = c -> persons(c, other, overdueCount);
                    persons.addAll(asof != null ? AsOfView.read(other, asof, read) : AsOfView.readPreview(other, preview, read));
                }
            }
            ctx.json(persons);
        } finally {
            Database.useScratch(scratch);
        }
    }
}
