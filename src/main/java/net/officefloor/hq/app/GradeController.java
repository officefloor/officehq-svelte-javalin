package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The sheet's grades (A, B and C, then any added with GRADE_ADDED grade=<grade>) and which are retired. A grade is retired with GRADE_RETIRED
 * grade=<grade>; an unknown grade, or one already retired, is refused and writes nothing. A retired
 * grade cannot be chosen for a new person or in an edit (the form, the row's grade select, the bulk
 * grade, an import or the quick-add bar); people already on it keep it.
 */
public final class GradeController {

    /** The grades every sheet has; a sheet's added grades follow them. */
    static final List<String> GRADES = List.of("A", "B", "C");

    /** A grade's code as one can be added: one to three capital letters. */
    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("[A-Z]{1,3}");

    private GradeController() {
    }

    record Grade(String grade, boolean retired) {
    }

    /** GET /api/sheets/{id}/grades — each grade and whether it is retired on the sheet. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            Set<String> retired = retired(c, sheet);
            List<Grade> out = new ArrayList<>();
            for (String g : grades(c, sheet)) {
                out.add(new Grade(g, retired.contains(g)));
            }
            ctx.json(out);
        }
    }

    /**
     * POST /api/sheets/{id}/grades {grade} — add a grade to the sheet: GRADE_ADDED grade=<grade>. A code
     * that is not one to three capital letters, or that is already a grade, is refused and writes nothing.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Object raw = ctx.bodyAsClass(Map.class).get("grade");
        String grade = raw == null ? "" : raw.toString().trim();
        if (!CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("a grade is one to three capital letters");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            if (grades(c, sheet).contains(grade)) {
                throw new ConflictResponse("grade " + grade + " is already a grade");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_grade (sheet_id, grade) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("GRADE_ADDED", sheet, user, "grade=" + grade));
            return null;
        });
        ctx.status(201).json(new Grade(grade, false));
    }

    /** The sheet's grades, in order: A, B and C, then those added on it, oldest first. */
    static List<String> grades(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>(GRADES);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade FROM sheet_grade WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** Whether the grade is one of the sheet's grades. */
    static boolean known(Connection c, String sheet, String grade) throws SQLException {
        return grades(c, sheet).contains(grade);
    }

    /** POST /api/sheets/{id}/grades/retire {grade} — retire a grade on the sheet. */
    public static void retire(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Object raw = ctx.bodyAsClass(Map.class).get("grade");
        String grade = raw == null ? "" : raw.toString().trim();
        if (grade.isEmpty()) {
            throw new BadRequestResponse("grade required");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            if (!known(c, sheet, grade)) {
                throw new BadRequestResponse("unknown grade " + grade);
            }
            if (retired(c, sheet).contains(grade)) {
                throw new ConflictResponse("grade " + grade + " is already retired");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO grade_retired (sheet_id, grade) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("GRADE_RETIRED", sheet, user, "grade=" + grade));
            return null;
        });
        ctx.status(201).json(new Grade(grade, true));
    }

    record MergeResult(String from, String into, int merged, List<PersonController.Person> people) {
    }

    /**
     * POST /api/sheets/{id}/grades/merge {from, into} — a steward merges a grade into another:
     * GRADE_MERGED from=<grade> into=<grade>, then every person whose grade in force on the sheet's
     * today is the merged grade is given the other from the sheet's today, in list order, each as the
     * person form would (PERSON_EDITED and its rollup lines); then, the merge being retroactive, every
     * grade record of each moved person on the merged grade becomes the other (frozen and stated figures
     * unchanged), and last the rollup lines of the whole merge. The same grade twice, an unknown grade,
     * or anyone but a steward is refused and writes nothing.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String from = body.get("from") == null ? "" : body.get("from").toString().trim();
        String into = body.get("into") == null ? "" : body.get("into").toString().trim();
        if (from.isEmpty() || into.isEmpty()) {
            throw new BadRequestResponse("grades required");
        }
        if (from.equals(into)) {
            throw new HttpResponseException(422, "a grade cannot be merged into itself");
        }
        MergeResult result = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist; locks it
            if (!known(c, sheet, from) || !known(c, sheet, into)) {
                throw new BadRequestResponse("unknown grade");
            }
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may merge grades");
            }
            List<String> lines = new ArrayList<>();
            lines.add(Audit.change("GRADE_MERGED", sheet, user, "from=" + from, "into=" + into));
            List<PersonController.Person> people = PersonController.mergeGrade(c, sheet, user, from, into, before, lines);
            // Then the merge's own rollup lines: what moved over the whole merge.
            lines.addAll(Rollup.lines(c, sheet, user, before));
            Audit.recordAndCommit(c, lines);
            return new MergeResult(from, into, people.size(), people);
        });
        ctx.json(result);
    }

    /** The grades retired on the sheet. */
    static Set<String> retired(Connection c, String sheet) throws SQLException {
        Set<String> out = new TreeSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM grade_retired WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** Refuse choosing a grade that is not the sheet's (400) or is retired on it (409). */
    static void requireChoosable(Connection c, String sheet, String grade) throws SQLException {
        if (!known(c, sheet, grade)) {
            throw new BadRequestResponse("grade " + grade + " is not one of the sheet's grades");
        }
        if (retired(c, sheet).contains(grade)) {
            throw new ConflictResponse("grade " + grade + " is retired and cannot be chosen");
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
