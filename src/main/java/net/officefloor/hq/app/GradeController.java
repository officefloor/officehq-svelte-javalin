package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The sheet's grades and their retirement. */
public final class GradeController {

    private GradeController() {
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    /** GET /api/sheets/{id}/grades — each grade A, B, C with whether it is retired: [{grade, retired}]. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> retired = retired(c, sheet);
            List<Map<String, Object>> grades = new ArrayList<>();
            for (String g : Rollup.GRADES) {
                grades.add(Map.of("grade", g, "retired", retired.contains(g)));
            }
            ctx.json(grades);
        }
    }

    /**
     * POST /api/sheets/{id}/grades/retire {grade} — retires the grade: it can no longer be chosen. An
     * unknown grade, or one already retired, is refused and nothing is written. Writes GRADE_RETIRED.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String grade = text(ctx.bodyAsClass(Map.class).get("grade"));
        if (!Rollup.GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                if (SettingsController.isViewer(c, sheet, user)) {
                    throw new BadRequestResponse("A viewer cannot retire a grade");
                }
                if (isRetired(c, sheet, grade)) {
                    throw new BadRequestResponse("The grade " + grade + " is already retired");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO grade_retired (sheet_id, grade) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        Audit.change("GRADE_RETIRED", sheet, user, "grade=" + grade);
        ctx.json(Map.of("grade", grade, "retired", true));
    }

    /** The grades retired on the sheet. */
    static List<String> retired(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM grade_retired WHERE sheet_id = ? ORDER BY grade")) {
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
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM grade_retired WHERE sheet_id = ? AND grade = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Refuses choosing a retired grade for a person. */
    static void refuseIfRetired(Connection c, String sheet, String grade) throws SQLException {
        if (grade != null && isRetired(c, sheet, grade)) {
            throw new BadRequestResponse("The grade " + grade + " is retired");
        }
    }
}
