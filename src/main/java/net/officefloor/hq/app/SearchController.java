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

/**
 * The tree search: every person, over the sheet and every other sheet of its tree, whose name or an
 * alias contains the typed text (case ignored), with their due-total as the sheet shows it now.
 */
public final class SearchController {

    private SearchController() {
    }

    /** One line of the search: the person's sheet, their name with the grade in force on that sheet's today, and their due-total (two decimals or n/a). */
    record Line(String sheet, String name, String dueTotal) {
    }

    /** GET /api/sheets/{id}/search?q= — the sheet's people first in list order, then the other sheets' by id. */
    public static void search(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        String q = ctx.queryParam("q");
        String needle = q == null ? "" : q.toLowerCase(Locale.ROOT);
        List<Line> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> sheets = new ArrayList<>();
            sheets.add(sheet);
            sheets.addAll(new java.util.TreeSet<>(PersonController.treeSheets(c, sheet)));
            // The screen's preview date, when set, is the searched sheet's today for its own figures.
            java.time.LocalDate preview = SheetController.preview(ctx);
            for (String at : sheets) {
                if (preview != null && at.equals(sheet)) {
                    try (History.AsOf view = History.preview(at, preview)) {
                        addLines(view.connection(), at, needle, lines);
                    }
                } else {
                    addLines(c, at, needle, lines);
                }
            }
        }
        ctx.json(lines);
    }

    /** One person of the tree export: their sheet, name, the grade in force on that sheet's today (empty for none) and due-total. */
    record Person(String sheet, String name, String grade, String dueTotal) {
    }

    /** GET /api/sheets/{id}/tree-people — every person of the tree: the sheet's first in list order, then the other sheets' by id. */
    public static void treePeople(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        List<Person> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> sheets = new ArrayList<>();
            sheets.add(sheet);
            sheets.addAll(new java.util.TreeSet<>(PersonController.treeSheets(c, sheet)));
            java.time.LocalDate preview = SheetController.preview(ctx);
            for (String at : sheets) {
                if (preview != null && at.equals(sheet)) {
                    try (History.AsOf view = History.preview(at, preview)) {
                        addPeople(view.connection(), at, people);
                    }
                } else {
                    addPeople(c, at, people);
                }
            }
        }
        ctx.json(people);
    }

    /** Adds every person of one sheet, in list order. */
    private static void addPeople(Connection c, String at, List<Person> people) throws SQLException {
        Rollup.Snapshot figures = Rollup.snapshot(c, at);
        if (figures.people().isEmpty()) {
            return;
        }
        java.time.LocalDate today = SheetController.today(c, at);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, at);
        for (Map.Entry<Long, Rollup.Figures> e : figures.people().entrySet()) {
            String grade = PersonController.gradeOn(grades.getOrDefault(e.getKey(), List.of()), today);
            people.add(new Person(at, e.getValue().name(), grade == null ? "" : grade, e.getValue().dueTotal()));
        }
    }

    /** Adds the lines of one sheet's matching people, in list order. */
    private static void addLines(Connection c, String at, String needle, List<Line> lines) throws SQLException {
        Set<Long> matched = matching(c, at, needle);
        Rollup.Snapshot figures = Rollup.snapshot(c, at);
        if (figures.people().isEmpty()) {
            return;
        }
        java.time.LocalDate today = SheetController.today(c, at);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, at);
        for (Map.Entry<Long, Rollup.Figures> e : figures.people().entrySet()) {
            if (matched.contains(e.getKey())) {
                String grade = PersonController.gradeOn(grades.getOrDefault(e.getKey(), List.of()), today);
                String name = e.getValue().name() + (grade == null ? "" : " (" + grade + ")");
                lines.add(new Line(at, name, e.getValue().dueTotal()));
            }
        }
    }

    /** The ids of the sheet's people whose name or an alias contains the text (lower-cased). */
    private static Set<Long> matching(Connection c, String sheet, String needle) throws SQLException {
        Set<Long> ids = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? "
                        + "UNION ALL SELECT person_id, alias FROM person_alias WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, sheet);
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
