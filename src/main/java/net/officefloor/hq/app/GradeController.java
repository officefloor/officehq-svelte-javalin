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
 * The sheet's grades — A, B and C, then those added to it (a code of one to three capital letters),
 * in the order they were added — and which of them are retired. A retired grade cannot be chosen
 * for a new person or in an edit — by the person form, the inline or bulk grade, the quick-add bar
 * (whose default grade falls back to A) or an import — but people on it keep it: an edit leaving it
 * as it was, with no from-date, is not a choice of it.
 */
public final class GradeController {

    /** The grades every sheet has, listed first. */
    static final List<String> GRADES = List.of("A", "B", "C");

    /** The form of a grade's code: one to three capital letters. */
    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("[A-Z]{1,3}");

    /** Whether the text has the form of a grade's code (whether or not the sheet has it). */
    static boolean isCode(String grade) {
        return grade != null && CODE.matcher(grade).matches();
    }

    private GradeController() {
    }

    /**
     * POST /api/sheets/{id}/grades — body {@code {"grade"}}: adds a grade to the sheet. The code
     * (trimmed) must be one to three capital letters and not yet a grade of the sheet.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        GradeRequest body = ctx.bodyAsClass(GradeRequest.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (!isCode(grade)) {
            throw new BadRequestResponse("Enter a grade as one to three capital letters.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            if (GRADES.contains(grade)) {
                throw new BadRequestResponse("Grade " + grade + " is already a grade.");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_grade (sheet_id, grade, by_user) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setString(3, by);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse("Grade " + grade + " is already a grade.");
                }
                throw e;
            }
            Audit.change("GRADE_ADDED", sheet, by, "grade=" + grade);
            ctx.json(list(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/grades/retire — body {@code {"grade"}}; a grade already retired is refused. */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        GradeRequest body = ctx.bodyAsClass(GradeRequest.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            refuseUnknown(c, sheet, grade);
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
     * the figures it moved), in list order; each one's move is then made retroactive — every grade
     * record of theirs on the merged grade becomes the other — followed by the figures that moved. The same grade twice, or a retired grade to merge into, is
     * refused. Answers how many people were moved.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        MergeRequest body = ctx.bodyAsClass(MergeRequest.class);
        String from = body == null || body.from() == null ? "" : body.from().trim();
        String into = body == null || body.into() == null ? "" : body.into().trim();
        if (!isCode(from) || !isCode(into)) {
            throw new BadRequestResponse("Choose the grades to merge.");
        }
        if (from.equals(into)) {
            throw new BadRequestResponse("Choose two different grades to merge.");
        }
        // Its own lock and snapshots (not Rollup.tracked), so each person's figures follow them.
        synchronized (Rollup.lock(sheet)) {
            List<Long> moving;
            try (Connection c = Database.dataSource().getConnection()) {
                LocalDate today = SheetController.today(c, sheet); // 404 when the sheet does not exist
                List<String> known = grades(c, sheet);
                if (!known.contains(from) || !known.contains(into)) {
                    throw new BadRequestResponse("Choose the grades to merge.");
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, by))) {
                    throw new ForbiddenResponse("Only a steward can merge grades.");
                }
                moving = PersonController.onGrade(c, sheet, from, today);
                if (!moving.isEmpty()) {
                    refuseRetired(c, sheet, into);
                }
            }
            Audit.change("GRADE_MERGED", sheet, by, "from=" + from, "into=" + into);
            int merged = 0;
            for (long personId : moving) {
                if (PersonController.gradeEach(ctx, sheet, by, List.of(personId), into, null) == 0) {
                    continue;
                }
                merged++;
                // Retroactive: every grade record of theirs on the merged grade becomes the other,
                // so all their claims, whatever their date, use its rates, terms and thresholds.
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                PersonController.regradeAll(sheet, personId, from, into);
                Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
            }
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
        for (String g : grades(c, sheet)) {
            out.add(new GradeRow(g, retired.contains(g)));
        }
        return out;
    }

    /**
     * The sheet's grades, in the order they are listed: A, B and C, then those added, oldest first.
     * Grades are not dated: they are read from the store as it is now, even while the sheet is
     * shown as of a date.
     */
    static List<String> grades(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>(GRADES);
        try (Connection now = Database.primary().getConnection();
                PreparedStatement ps = now.prepareStatement("SELECT grade FROM sheet_grade WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** Refuses (400) a grade the sheet does not have. */
    static void refuseUnknown(Connection c, String sheet, String grade) throws SQLException {
        if (!grades(c, sheet).contains(grade)) {
            throw new BadRequestResponse("Choose one of the sheet's grades.");
        }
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

    /** Refuses (400) a choice of the grade when the sheet does not have it, or it is retired there. */
    static void refuseRetired(Connection c, String sheet, String grade) throws SQLException {
        refuseUnknown(c, sheet, grade);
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
