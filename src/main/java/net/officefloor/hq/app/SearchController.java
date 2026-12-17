package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tree search: the people of the sheet and of every other sheet of its tree (its ancestors and
 * descendants, as they are now) whose name or an alias contains the text, case ignored. The
 * sheet's own people come first in list order, then the other sheets' by sheet id, each sheet's in
 * its list order; each shown as <name> (<grade in force on their sheet's today>), with their
 * due-total as their sheet shows it ("n/a" when none).
 */
public final class SearchController {

    private SearchController() {
    }

    /** One line of the result. */
    public record Hit(String sheet, long personId, String name, String dueTotal) {
    }

    /** GET /api/sheets/{id}/search?q=text — the matching people across the tree. */
    public static void search(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        String q = ctx.queryParam("q");
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<String> sheets = treeSheets(sheet);
        List<Hit> out = new ArrayList<>();
        for (String s : sheets) {
            Map<Long, List<String>> aliases = aliases(s);
            for (Map.Entry<Long, Rollup.Figures> e : Rollup.snapshot(s).people().entrySet()) {
                Rollup.Figures f = e.getValue();
                if (matches(f.name(), needle)
                        || aliases.getOrDefault(e.getKey(), List.of()).stream().anyMatch(a -> matches(a, needle))) {
                    out.add(new Hit(s, e.getKey(), f.name() + " (" + f.grade() + ")", f.due()));
                }
            }
        }
        ctx.json(out);
    }

    /** One line of the tree export. */
    public record TreePerson(String sheet, String name, String grade, String dueTotal) {
    }

    /**
     * GET /api/sheets/{id}/tree-people — every person of the sheet's tree: the sheet's own first in
     * list order, then the other sheets' by sheet id, with their grade and due-total as their sheet
     * shows them.
     */
    public static void treePeople(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        List<TreePerson> out = new ArrayList<>();
        for (String s : treeSheets(sheet)) {
            for (Rollup.Figures f : Rollup.snapshot(s).people().values()) {
                out.add(new TreePerson(s, f.name(), f.grade(), f.due()));
            }
        }
        ctx.json(out);
    }

    /** The sheet, then the other sheets of its tree by sheet id. */
    private static List<String> treeSheets(String sheet) throws SQLException {
        List<String> sheets = new ArrayList<>();
        sheets.add(sheet);
        sheets.addAll(PersonController.treeOf(sheet).stream().filter(s -> !s.equals(sheet)).sorted().toList());
        return sheets;
    }

    private static boolean matches(String text, String needle) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(needle);
    }

    /** The sheet's aliases, by person. */
    private static Map<Long, List<String>> aliases(String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        return out;
    }
}
