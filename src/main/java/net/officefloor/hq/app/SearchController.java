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
 * The tree search: over the sheet and every other sheet of its tree (its ancestors and descendants,
 * see {@link PersonController#tree}), every person whose name or an alias contains the text, case
 * ignored. The sheet's own people come first in list order, then the other sheets' people by sheet
 * id, each sheet's in list order. Each with their due-total as that sheet stands now.
 */
public final class SearchController {

    private SearchController() {
    }

    record Line(String sheet, long id, String name, String dueTotal, String grade) {
    }

    /** GET /api/sheets/{id}/search?text= -> [{sheet, id, name, dueTotal, grade}]. */
    public static void search(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        String text = ctx.queryParam("text");
        String needle = text == null ? "" : text.toLowerCase(Locale.ROOT);
        List<Line> out = new ArrayList<>();
        try (Connection c = Database.live().getConnection()) {
            List<String> sheets = new ArrayList<>(PersonController.tree(c, sheet));
            sheets.sort(null);
            sheets.add(0, sheet);
            for (String s : sheets) {
                lines(c, s, needle, out);
            }
        }
        ctx.json(out);
    }

    private static void lines(Connection c, String sheet, String needle, List<Line> out) throws SQLException {
        Map<Long, List<String>> aliases = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, alias FROM PUBLIC.person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        Rollup.Snapshot snap = Rollup.snapshot(c, sheet);
        for (Map.Entry<Long, Rollup.Figures> e : snap.people().entrySet()) {
            String name = e.getValue().name();
            boolean match = contains(name, needle)
                    || aliases.getOrDefault(e.getKey(), List.of()).stream().anyMatch(a -> contains(a, needle));
            if (match) {
                out.add(new Line(sheet, e.getKey(), name, e.getValue().dueTotal(), e.getValue().grade()));
            }
        }
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }
}
