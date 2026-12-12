package net.officefloor.hq.app;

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
 * Searching a sheet's tree for people by name or alias: the sheet itself and every other sheet of
 * its tree (its topmost ancestor and every descendant of that).
 */
public final class SearchController {

    private SearchController() {
    }

    /**
     * One person found: the sheet they are on, their name, their grade in force on that sheet's today
     * and their due-total as that sheet shows it.
     */
    public record Line(String sheet, String name, String grade, String dueTotal) {
    }

    /**
     * GET /api/sheets/{id}/search?q= — every person whose name or an alias contains {@code q} (case
     * ignored; blank: everyone), the sheet's own people first in list order, then the other sheets'
     * by sheet id. Reads only.
     */
    public static void search(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String q = ctx.queryParam("q");
        String text = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<Line> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> sheets = new ArrayList<>();
            sheets.add(sheet);
            sheets.addAll(PersonController.treeOthers(c, sheet).stream().sorted().toList());
            for (String s : sheets) {
                Map<Long, List<String>> aliases = aliases(c, s);
                Rollup.Snapshot snap = Rollup.current(c, s);
                java.time.LocalDate today = SheetController.today(c, s);
                Map<Long, List<PersonController.GradeFrom>> grades = PersonController.grades(c, s);
                for (Map.Entry<Long, Rollup.Figures> e : snap.people().entrySet()) {
                    Rollup.Figures f = e.getValue();
                    if (matches(f.name(), text) || aliases.getOrDefault(e.getKey(), List.of()).stream()
                            .anyMatch(a -> matches(a, text))) {
                        String grade = PersonController.gradeOn(grades.getOrDefault(e.getKey(), List.of()), today);
                        out.add(new Line(s, f.name(), grade, f.dueTotal()));
                    }
                }
            }
        }
        ctx.json(out);
    }

    private static boolean matches(String value, String text) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(text);
    }

    private static Map<Long, List<String>> aliases(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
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
