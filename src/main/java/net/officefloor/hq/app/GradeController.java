package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The sheet's grades (A, B and C) and which of them are retired. A retired grade cannot be chosen
 * for a new person or in an edit — by the person form, the inline or bulk grade, the quick-add bar
 * (whose default grade falls back to A) or an import — but people on it keep it: an edit leaving it
 * as it was, with no from-date, is not a choice of it.
 */
public final class GradeController {

    /** The grades, in the order they are listed. */
    static final List<String> GRADES = List.of("A", "B", "C");

    private GradeController() {
    }

    /** POST /api/sheets/{id}/grades/retire — body {@code {"grade"}}; a grade already retired is refused. */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        GradeRequest body = ctx.bodyAsClass(GradeRequest.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("Choose a grade: A, B or C.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_grade_retired (sheet_id, grade, by_user) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setString(3, by);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse("Grade " + grade + " is already retired.");
                }
                throw e;
            }
            Audit.change("GRADE_RETIRED", sheet, by, "grade=" + grade);
            ctx.json(list(c, sheet));
        }
    }

    /** GET /api/sheets/{id}/grades — each grade, with whether it is retired. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            ctx.json(list(c, sheet));
        }
    }

    static List<GradeRow> list(Connection c, String sheet) throws SQLException {
        Set<String> retired = retired(c, sheet);
        List<GradeRow> out = new ArrayList<>();
        for (String g : GRADES) {
            out.add(new GradeRow(g, retired.contains(g)));
        }
        return out;
    }

    /** The sheet's retired grades. */
    static Set<String> retired(Connection c, String sheet) throws SQLException {
        Set<String> out = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM sheet_grade_retired WHERE sheet_id = ?")) {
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

    /** Refuses (400) a choice of the grade when it is retired on the sheet. */
    static void refuseRetired(Connection c, String sheet, String grade) throws SQLException {
        if (isRetired(c, sheet, grade)) {
            throw new BadRequestResponse("Grade " + grade + " is retired: choose another grade.");
        }
    }

    public record GradeRequest(String grade) {
    }

    public record GradeRow(String grade, boolean retired) {
    }
}
