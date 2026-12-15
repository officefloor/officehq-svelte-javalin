package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The tree search: every person, on the sheet and every other sheet of its tree, whose name or an alias
 * contains the typed text (case ignored).
 */
public final class SearchController {

    private SearchController() {
    }

    /** One person found: their sheet, name shown with the grade in force on that sheet's today, and due-total as that sheet shows it ("n/a" when none). */
    record Found(String sheet, String name, String dueTotal) {
    }

    /**
     * GET /api/sheets/{sheet}/search?text= -> [Found]: the sheet's people first, in list order, then those of
     * the other sheets of its tree by sheet id; each as their sheet shows them now, read from the store.
     */
    public static void search(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        String text = ctx.queryParam("text");
        String needle = text == null ? "" : text.toLowerCase(Locale.ROOT);
        boolean scratch = Database.usingScratch();
        Database.useScratch(false);
        try (Connection c = Database.store().getConnection()) {
            List<String> sheets = new ArrayList<>();
            sheets.add(sheet);
            sheets.addAll(PersonController.treeOf(c, sheet).stream().filter(s -> !s.equals(sheet)).sorted().toList());
            List<Found> found = new ArrayList<>();
            for (String s : sheets) {
                Map<Long, List<String>> aliases = aliasesOf(c, s);
                Map<Long, Grades> grades = Grades.ofSheet(c, s);
                LocalDate today = todayOf(c, s);
                for (Map.Entry<Long, Rollup.Figures> e : Rollup.figures(c, s).entrySet()) {
                    Rollup.Figures f = e.getValue();
                    if (matches(f.name(), needle) || aliases.getOrDefault(e.getKey(), List.of()).stream().anyMatch(a -> matches(a, needle))) {
                        Grades g = grades.get(e.getKey());
                        String name = g == null ? f.name() : f.name() + " (" + g.on(today) + ")";
                        found.add(new Found(s, name, StatementController.shown(f.dueTotal())));
                    }
                }
            }
            ctx.json(found);
        } finally {
            Database.useScratch(scratch);
        }
    }

    /** The sheet's today; null when the sheet has no row. */
    private static LocalDate todayOf(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    private static boolean matches(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static Map<Long, List<String>> aliasesOf(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> aliases = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return aliases;
    }
}
