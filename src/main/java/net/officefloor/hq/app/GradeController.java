package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The sheet's grades (A, B and C) and which of them are retired. A retired grade cannot be chosen
 * for a new person or in an edit (by the person form, the inline grade, a bulk grade, the quick-add
 * bar's default grade or an import); the people already on it keep it. Retiring a grade already
 * retired, or one that is not a grade, is refused.
 */
public final class GradeController {

    private GradeController() {
    }

    /** A grade and whether it is retired on the sheet. */
    public record Grade(String grade, boolean retired) {
    }

    /** Body of POST /api/sheets/{id}/grades/retire. */
    public record RetireRequest(String grade) {
    }

    /** GET /api/sheets/{id}/grades — every grade, in order, and whether it is retired. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(grades(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/grades/retire — retire a grade; answers every grade as it now is. */
    public static void retire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        RetireRequest body = ctx.bodyAsClass(RetireRequest.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (!ConsolidatedController.GRADES.contains(grade)) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                SheetController.today(c, sheet); // refuses an unknown sheet
                if (Grades.isRetired(c, sheet, grade)) {
                    throw new ConflictResponse("The grade " + grade + " is already retired");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO grade_retired (sheet_id, grade) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.executeUpdate();
                }
                List<Grade> now = grades(c, sheet);
                Audit.commitAndRecord(c, Audit.entry("GRADE_RETIRED", sheet, user, "grade=" + grade));
                ctx.json(now);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private static List<Grade> grades(Connection c, String sheet) throws SQLException {
        Set<String> retired = Grades.retired(c, sheet);
        List<Grade> list = new ArrayList<>();
        for (String g : ConsolidatedController.GRADES) {
            list.add(new Grade(g, retired.contains(g)));
        }
        return list;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
