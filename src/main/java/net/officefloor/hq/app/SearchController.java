package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tree search: over the sheet and every other sheet of its tree (its ancestors and descendants), every
 * person whose name or an alias contains the text (case ignored), with their due-total as their sheet
 * shows it. The sheet's own people come first in list order, then the other sheets' by sheet id.
 */
public final class SearchController {

    private SearchController() {
    }

    record Line(String sheet, String name, String dueTotal) {
    }

    /** GET /api/sheets/{id}/search?q=text — the matching people of the sheet's tree. */
    public static void search(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String q = ctx.queryParam("q");
        String text = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<String> sheets = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            if (SheetController.exists(c, sheet)) {
                sheets.add(sheet);
            }
            sheets.addAll(PersonController.tree(c, sheet).stream().sorted().toList());
        }
        List<Line> lines = new ArrayList<>();
        for (String s : sheets) {
            // Each sheet as it shows itself (as of its date, when the screen shows one).
            try (Connection c = Database.read(ctx, s)) {
                Set<Long> matched = matching(c, s, text);
                LocalDate today = SheetController.today(c, s);
                Map<Long, List<PersonController.DatedGrade>> grades = PersonController.grades(c, s);
                for (Map.Entry<Long, Rollup.Figures> e : Rollup.now(c, s).people().entrySet()) {
                    if (matched.contains(e.getKey())) {
                        // The name as the screen shows it: with the grade in force on the sheet's today.
                        String grade = PersonController.gradeOn(grades.getOrDefault(e.getKey(), List.of()), today);
                        String name = grade == null ? e.getValue().name() : e.getValue().name() + " (" + grade + ")";
                        lines.add(new Line(s, name, e.getValue().dueTotal()));
                    }
                }
            }
        }
        ctx.json(lines);
    }

    /** The people of the sheet whose name or an alias contains the (lower-cased) text. */
    private static Set<Long> matching(Connection c, String sheet, String text) throws SQLException {
        Set<Long> out = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ?"
                        + " UNION ALL SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(2).toLowerCase(Locale.ROOT).contains(text)) {
                        out.add(rs.getLong(1));
                    }
                }
            }
        }
        return out;
    }
}
