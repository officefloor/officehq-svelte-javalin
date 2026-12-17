package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    /**
     * POST /api/sheets/{id}/grades/merge — body {@code {"from", "into"}}; only a steward. Writes
     * GRADE_MERGED, then gives every person whose grade in force on the sheet's today is the merged
     * grade the other from the sheet's today, each exactly as the person form would (PERSON_EDITED and
     * the figures it moved), in list order. The same grade twice, or a retired grade to merge into, is
     * refused. Answers how many people were moved.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        MergeRequest body = ctx.bodyAsClass(MergeRequest.class);
        String from = body == null || body.from() == null ? "" : body.from().trim();
        String into = body == null || body.into() == null ? "" : body.into().trim();
        if (!GRADES.contains(from) || !GRADES.contains(into)) {
            throw new BadRequestResponse("Choose the grades to merge: A, B or C.");
        }
        if (from.equals(into)) {
            throw new BadRequestResponse("Choose two different grades to merge.");
        }
        // Its own lock and snapshots (not Rollup.tracked), so each person's figures follow them.
        synchronized (Rollup.lock(sheet)) {
            List<Long> moving;
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate today = SheetController.today(c, sheet); // 404 when the sheet does not exist
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, by))) {
                    throw new ForbiddenResponse("Only a steward can merge grades.");
                }
                moving = PersonController.onGrade(c, sheet, from, today);
                if (!moving.isEmpty()) {
                    refuseRetired(c, sheet, into);
                }
            }
            Audit.change("GRADE_MERGED", sheet, by, "from=" + from, "into=" + into);
            int merged = PersonController.gradeEach(ctx, sheet, by, moving, into, null);
            ctx.json(Map.of("merged", merged));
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

    public record MergeRequest(String from, String into) {
    }

    public record GradeRow(String grade, boolean retired) {
    }
}
