package net.officefloor.hq.app;

import io.javalin.http.Context;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The tree search: every person, on the sheet and on every other sheet of its tree (its ancestors
 * and descendants), whose name or an alias contains the typed text, case ignored. One line per
 * person as {@code <sheet id> <name> (<grade in force on its today>) <due-total>}: the sheet's own people first in list order, then
 * the other sheets' (by sheet id), each in its list order, with the due-total its sheet shows.
 */
public final class SearchController {

    private SearchController() {
    }

    /** GET /api/sheets/{id}/search?q=text: {"lines": [...]}. Changes nothing. */
    public static void search(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        String q = ctx.queryParam("q");
        String key = q == null ? "" : PersonController.nameKey(q);
        List<String> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> sheets = new ArrayList<>();
            sheets.add(sheet);
            sheets.addAll(new TreeSet<>(PersonController.treeSheets(c, sheet)));
            for (String s : sheets) {
                Map<Long, List<String>> aliases = PersonController.aliasesBySheet(c, s);
                Map<Long, List<PersonController.DatedGrade>> grades = PersonController.gradesBySheet(c, s);
                Rollup.Snapshot snap = Rollup.take(c, s);
                for (Map.Entry<Long, Rollup.Figures> e : snap.people().entrySet()) {
                    Rollup.Figures f = e.getValue();
                    if (matches(f.name(), aliases.getOrDefault(e.getKey(), List.of()), key)) {
                        String grade = PersonController.gradeOn(grades.getOrDefault(e.getKey(), List.of()), snap.today());
                        String shown = grade == null ? f.name() : f.name() + " (" + grade + ")";
                        lines.add(s + " " + shown + " " + f.dueTotal());
                    }
                }
            }
        }
        ctx.json(Map.of("lines", lines));
    }

    /**
     * GET /api/sheets/{id}/tree-export: {"rows": [[sheet, name, grade, due-total], ...]}, every
     * person of the tree (the sheet's own first in list order, then the other sheets by sheet id),
     * with the grade in force on its sheet's today and the due-total its sheet shows. Changes nothing.
     */
    public static void exportTree(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        List<List<String>> rows = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> sheets = new ArrayList<>();
            sheets.add(sheet);
            sheets.addAll(new TreeSet<>(PersonController.treeSheets(c, sheet)));
            for (String s : sheets) {
                Map<Long, List<PersonController.DatedGrade>> grades = PersonController.gradesBySheet(c, s);
                Rollup.Snapshot snap = Rollup.take(c, s);
                for (Map.Entry<Long, Rollup.Figures> e : snap.people().entrySet()) {
                    Rollup.Figures f = e.getValue();
                    String grade = PersonController.gradeOn(grades.getOrDefault(e.getKey(), List.of()), snap.today());
                    rows.add(List.of(s, f.name(), grade == null ? "" : grade, f.dueTotal()));
                }
            }
        }
        ctx.json(Map.of("rows", rows));
    }

    private static boolean matches(String name, List<String> aliases, String key) {
        if (PersonController.nameKey(name).contains(key)) {
            return true;
        }
        for (String alias : aliases) {
            if (PersonController.nameKey(alias).contains(key)) {
                return true;
            }
        }
        return false;
    }
}
