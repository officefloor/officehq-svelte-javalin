package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tree search: over the sheet and every other sheet of its tree (see {@link Parents#tree}), every
 * person whose name or one of whose aliases contains the typed text (case ignored), with their
 * due-total as their sheet shows it ({@link Rollup#take}). The sheet's own people come first in list
 * order, then the other sheets' by sheet id (each sheet's in list order).
 */
final class SearchController {

    private SearchController() {
    }

    /**
     * One person found; {@code grade} the one in force on their sheet's today, {@code dueTotal} two
     * decimals, or "n/a".
     */
    record Found(String sheet, long id, String name, String grade, String dueTotal) {
    }

    /** GET /api/sheets/{id}/search?q=... — the people of the sheet's tree matching the text. */
    static void search(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetOf(ctx);
        String text = java.util.Objects.requireNonNullElse(ctx.queryParam("q"), "").strip().toLowerCase(Locale.ROOT);
        ctx.json(treePeople(sheet, text));
    }

    /**
     * GET /api/sheets/{id}/tree-people — every person of the sheet's tree (for the tree export), in
     * the same order and with the same figures as a search.
     */
    static void treePeople(Context ctx) throws SQLException {
        SheetController.user(ctx);
        ctx.json(treePeople(sheetOf(ctx), null));
    }

    private static String sheetOf(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return sheet;
    }

    /** The people of the sheet's tree whose name or an alias contains the text (lower case); all when null. */
    private static List<Found> treePeople(String sheet, String text) throws SQLException {
        List<Found> found = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> sheets = new ArrayList<>();
            if (Parents.exists(c, sheet)) {
                sheets.add(sheet);
                sheets.addAll(Parents.tree(c, sheet).stream().sorted().toList());
            }
            for (String id : sheets) {
                Set<Long> aliasMatches = text == null ? Set.of() : aliasMatches(c, id, text);
                Map<Long, String> grades = gradesToday(c, id);
                Rollup.Snapshot at = Rollup.take(c, id);
                for (Map.Entry<Long, Rollup.Figures> e : at.people().entrySet()) {
                    Rollup.Figures f = e.getValue();
                    if (text == null || f.name().toLowerCase(Locale.ROOT).contains(text) || aliasMatches.contains(e.getKey())) {
                        BigDecimal due = f.dueTotal();
                        found.add(new Found(id, e.getKey(), f.name(), grades.get(e.getKey()), due == null ? "n/a" : due.toPlainString()));
                    }
                }
            }
        }
        return found;
    }

    /** The grade in force on the sheet's today of each of its people, by id. */
    private static Map<Long, String> gradesToday(Connection c, String sheet) throws SQLException {
        Map<Long, String> grades = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.id, " + Grades.todaySql("p") + " FROM person p WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    grades.put(rs.getLong(1), rs.getString(2));
                }
            }
        }
        return grades;
    }

    /** The ids of the sheet's people one of whose aliases contains the text (lower case). */
    private static Set<Long> aliasMatches(Connection c, String sheet, String text) throws SQLException {
        Set<Long> ids = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(2).toLowerCase(Locale.ROOT).contains(text)) {
                        ids.add(rs.getLong(1));
                    }
                }
            }
        }
        return ids;
    }
}
