package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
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

    /** The request body of a merge: the grade merged and the grade it is merged into. */
    public record MergeBody(String from, String into) {
    }

    /** How a merge went: how many people were given the other grade. */
    public record Merged(int merged) {
    }

    /**
     * POST /api/sheets/{id}/grades/merge — a steward merges a grade into another: every person whose
     * grade in force on the sheet's today is the merged grade is given the other from the sheet's today,
     * in list order, exactly as the person form would (their version moves on; a PERSON_EDITED line
     * followed by their rollup lines). Refused when the grades are the same, either is not a grade, the
     * grade merged into is retired, or the user is not a steward. Holds the sheet's rollup lock while
     * it runs.
     */
    public static void merge(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        MergeBody body = ctx.bodyAsClass(MergeBody.class);
        String from = body == null || body.from() == null ? "" : body.from().trim();
        String into = body == null || body.into() == null ? "" : body.into().trim();
        if (!GRADES.contains(from) || !GRADES.contains(into)) {
            throw new BadRequestResponse("the grades must be A, B or C");
        }
        if (from.equals(into)) {
            throw new BadRequestResponse("a grade cannot be merged into itself");
        }
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward may merge grades");
                }
                requireActive(c, sheet, into);
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ordered.add(rs.getLong(1));
                        }
                    }
                }
                List<String> lines = new ArrayList<>();
                lines.add("GRADE_MERGED sheet=" + sheet + " by=" + user + " from=" + from + " into=" + into);
                int merged = 0;
                c.setAutoCommit(false);
                try {
                    for (long personId : ordered) {
                        if (!from.equals(PersonController.person(c, sheet, personId).grade())) {
                            continue;
                        }
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        try (PreparedStatement ps = c.prepareStatement(
                                "UPDATE person SET version = version + 1 WHERE id = ? AND sheet_id = ?")) {
                            ps.setLong(1, personId);
                            ps.setString(2, sheet);
                            ps.executeUpdate();
                        }
                        PersonController.recordGrade(c, sheet, personId, into, today);
                        PersonController.Person saved = PersonController.person(c, sheet, personId);
                        lines.add("PERSON_EDITED sheet=" + sheet + " by=" + user + " name=" + saved.name()
                                + " grade=" + saved.grade());
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                        merged++;
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                lines.forEach(Audit::record);
                ctx.json(new Merged(merged));
            }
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
