package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Searching people by name or alias over a sheet's whole tree. */
public final class SearchController {

    private SearchController() {
    }

    /**
     * GET /api/sheets/{id}/tree-search?q=text — every person of the sheet's tree whose name or an
     * alias contains the text (case ignored), as "sheet name (grade) due-total" lines, the grade being the one in force on that sheet's today (with a preview date, each sheet as it stands now with that date as its today): this sheet's people
     * first in list order, then the other sheets' by sheet id.
     */
    public static void treeSearch(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String q = ctx.queryParam("q");
        String needle = q == null ? "" : q.toLowerCase(Locale.ROOT);
        List<String> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> order = new ArrayList<>();
            order.add(sheet);
            for (String s : ClaimController.treeOf(c, sheet)) {
                if (!s.equals(sheet)) {
                    order.add(s);
                }
            }
            for (String s : order) {
                lines.addAll(AsOf.previewing(ctx, c, s, x -> found(x, s, needle)));
            }
        }
        ctx.json(Map.of("lines", lines));
    }

    /**
     * GET /api/sheets/{id}/tree-export — every person of the sheet's tree as CSV fields
     * [sheet, name, grade, due-total] (the grade in force on that sheet's today, empty for none; the
     * due-total "n/a" when it is n/a): this sheet's people first in list order, then the other
     * sheets' by sheet id.
     */
    public static void treeExport(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<List<String>> rows = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> order = new ArrayList<>();
            order.add(sheet);
            for (String s : ClaimController.treeOf(c, sheet)) {
                if (!s.equals(sheet)) {
                    order.add(s);
                }
            }
            for (String s : order) {
                rows.addAll(AsOf.previewing(ctx, c, s, x -> exported(x, s)));
            }
        }
        ctx.json(Map.of("rows", rows));
    }

    private static List<List<String>> exported(Connection c, String s) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        java.time.LocalDate today = SheetController.today(c, s);
        Map<Long, List<PersonController.Dated>> grades = PersonController.gradesOn(c, s);
        for (Rollup.PersonDue p : Rollup.personDues(c, s)) {
            String grade = PersonController.gradeOn(grades.getOrDefault(p.id(), List.of()), today);
            rows.add(List.of(s, p.name(), grade == null ? "" : grade,
                    p.due() == null ? "n/a" : p.due().setScale(2).toPlainString()));
        }
        return rows;
    }

    /** The lines of the people of {@code s} whose name or an alias contains the needle. */
    private static List<String> found(Connection c, String s, String needle) throws SQLException {
        List<String> lines = new ArrayList<>();
        Set<Long> byAlias = aliasMatches(c, s, needle);
        java.time.LocalDate today = SheetController.today(c, s);
        Map<Long, List<PersonController.Dated>> grades = PersonController.gradesOn(c, s);
        for (Rollup.PersonDue p : Rollup.personDues(c, s)) {
            if (p.name().toLowerCase(Locale.ROOT).contains(needle) || byAlias.contains(p.id())) {
                String grade = PersonController.gradeOn(grades.getOrDefault(p.id(), List.of()), today);
                String shown = grade == null ? p.name() : p.name() + " (" + grade + ")";
                lines.add(s + " " + shown + " " + (p.due() == null ? "n/a" : p.due().setScale(2).toPlainString()));
            }
        }
        return lines;
    }

    private static Set<Long> aliasMatches(Connection c, String sheet, String needle) throws SQLException {
        Set<Long> ids = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(2).toLowerCase(Locale.ROOT).contains(needle)) {
                        ids.add(rs.getLong(1));
                    }
                }
            }
        }
        return ids;
    }
}
