package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A sheet's grades (A, B and C) and which of them are retired. A retired grade cannot be chosen for a
 * new person or in an edit (by the form, the quick-add bar, an import or a bulk grade); the people
 * already on it keep it. A grade, once retired, stays retired.
 */
public final class GradeController {
    static final List<String> GRADES = List.of("A", "B", "C");

    private GradeController() {
    }

    /** A grade as the front end sees it. */
    public record Grade(String grade, boolean retired) {
    }

    /** The request body of a retire. */
    public record RetireBody(String grade) {
    }

    /** GET /api/sheets/{id}/grades — every grade, in order, with whether it is retired. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(grades(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/grades/retire — retire a grade; refused when it is not one or is retired. */
    public static void retire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        RetireBody body = ctx.bodyAsClass(RetireBody.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("the grade must be A, B or C");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO retired_grade (sheet_id, grade) SELECT ?, ? WHERE NOT EXISTS "
                            + "(SELECT 1 FROM retired_grade WHERE sheet_id = ? AND grade = ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setString(3, sheet);
                ps.setString(4, grade);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the grade " + grade + " is already retired");
                }
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) { // retired by someone else at the same moment
                    throw new ConflictResponse("the grade " + grade + " is already retired");
                }
                throw e;
            }
            Audit.record("GRADE_RETIRED sheet=" + sheet + " by=" + user + " grade=" + grade);
            ctx.json(grades(c, sheet));
        }
    }

    static List<Grade> grades(Connection c, String sheet) throws SQLException {
        Set<String> retired = retired(c, sheet);
        List<Grade> out = new ArrayList<>();
        for (String g : GRADES) {
            out.add(new Grade(g, retired.contains(g)));
        }
        return out;
    }

    /** The sheet's retired grades. */
    static Set<String> retired(Connection c, String sheet) throws SQLException {
        Set<String> out = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM retired_grade WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    static boolean isRetired(Connection c, String sheet, String grade) throws SQLException {
        return retired(c, sheet).contains(grade);
    }

    /** Refuses (409) choosing a retired grade. */
    static void requireActive(Connection c, String sheet, String grade) throws SQLException {
        if (isRetired(c, sheet, grade)) {
            throw new ConflictResponse("the grade " + grade + " is retired: it cannot be chosen");
        }
    }
}
