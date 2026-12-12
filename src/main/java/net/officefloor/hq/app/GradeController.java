package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The sheet's retired grades. People on a retired grade keep it, but it cannot be chosen for a new
 * person or in an edit ({@link #requireNotRetired}).
 */
public final class GradeController {

    private static final List<String> GRADES = List.of("A", "B", "C");

    private GradeController() {
    }

    public record RetireInput(String grade) {
    }

    /** GET /api/sheets/{id}/grades/retired — the sheet's retired grades, in order. */
    public static void retiredList(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(List.copyOf(retired(c, sheet)));
        }
    }

    /**
     * POST /api/sheets/{id}/grades/retired — retires a grade, writing GRADE_RETIRED; refused (400) when
     * it is not A, B or C, (409) when it is already retired.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        RetireInput body = ctx.bodyAsClass(RetireInput.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when the sheet does not exist; locks it
            if (retired(c, sheet).contains(grade)) {
                throw new ConflictResponse("That grade is already retired");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO grade_retired (sheet_id, grade) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.executeUpdate();
            }
            Audit.change("GRADE_RETIRED", sheet, by, "grade=" + grade);
            return null;
        });
        ctx.status(201).json(new RetireInput(grade));
    }

    /** The sheet's retired grades. */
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

    /** Refuses (400) choosing a retired grade. */
    static void requireNotRetired(Connection c, String sheet, String grade) throws SQLException {
        if (retired(c, sheet).contains(grade)) {
            throw new BadRequestResponse("The grade " + grade + " is retired");
        }
    }
}
