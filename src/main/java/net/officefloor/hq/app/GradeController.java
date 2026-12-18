package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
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
 * The sheet's grades (A, B and C) and which are retired. A grade is retired with GRADE_RETIRED
 * grade=<grade>; an unknown grade, or one already retired, is refused and writes nothing. A retired
 * grade cannot be chosen for a new person or in an edit (the form, the row's grade select, the bulk
 * grade, an import or the quick-add bar); people already on it keep it.
 */
public final class GradeController {

    static final List<String> GRADES = List.of("A", "B", "C");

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
            for (String g : GRADES) {
                out.add(new Grade(g, retired.contains(g)));
            }
            ctx.json(out);
        }
    }

    /** POST /api/sheets/{id}/grades/retire {grade} — retire a grade on the sheet. */
    public static void retire(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Object raw = ctx.bodyAsClass(Map.class).get("grade");
        String grade = raw == null ? "" : raw.toString().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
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

    /** Refuse (409) choosing a grade retired on the sheet. */
    static void requireChoosable(Connection c, String sheet, String grade) throws SQLException {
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
