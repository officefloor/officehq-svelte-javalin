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
 * The sheet's grades (A, B and C, then those added to it) and which of them are retired. A retired grade cannot be chosen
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
        if (!Grades.isCode(grade)) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                SheetController.today(c, sheet); // refuses an unknown sheet
                Grades.refuseUnknown(c, sheet, grade);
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

    /** Body of POST /api/sheets/{id}/grades. */
    public record AddRequest(String grade) {
    }

    /**
     * POST /api/sheets/{id}/grades — add a grade to the sheet: a code of one to three capital letters
     * (surrounding spaces dropped) that is not yet one of its grades; anything else is refused.
     * Answers every grade as it now is.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        AddRequest body = ctx.bodyAsClass(AddRequest.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (!Grades.isCode(grade)) {
            throw new BadRequestResponse("A grade is a code of one to three capital letters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                SheetController.today(c, sheet); // refuses an unknown sheet
                if (Grades.exists(c, sheet, grade)) {
                    throw new ConflictResponse("The grade " + grade + " is already a grade");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO grade_added (sheet_id, grade) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.executeUpdate();
                }
                List<Grade> now = grades(c, sheet);
                Audit.commitAndRecord(c, Audit.entry("GRADE_ADDED", sheet, user, "grade=" + grade));
                ctx.json(now);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Body of POST /api/sheets/{id}/grades/merge. */
    public record MergeRequest(String from, String into) {
    }

    /** What a merge answers: how many people were moved onto the other grade. */
    public record Merged(int moved) {
    }

    /**
     * POST /api/sheets/{id}/grades/merge — a steward merges a grade into another: every person whose
     * grade in force on the sheet's today is the merged grade is given the other from the sheet's
     * today, in list order, each exactly as the person form would save it (a PERSON_EDITED record
     * followed by its rollup lines), after a GRADE_MERGED record. The merge is then made retroactive:
     * every grade record of each moved person on the merged grade becomes the other grade, so all
     * their claims use its rates, terms and thresholds; then come the rollup lines of the merge as a
     * whole. The same grade twice, anyone but a
     * steward, an archived sheet, a screen shown as of a date, or a retired target is refused.
     */
    public static void merge(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        MergeRequest body = ctx.bodyAsClass(MergeRequest.class);
        String from = body == null || body.from() == null ? "" : body.from().trim();
        String into = body == null || body.into() == null ? "" : body.into().trim();
        if (!Grades.isCode(from) || !Grades.isCode(into)) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        if (from.equals(into)) {
            throw new BadRequestResponse("A grade cannot be merged into itself");
        }
        if (AsOf.of(ctx) != null) {
            throw new BadRequestResponse("A sheet shown as of a date cannot be changed");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                java.time.LocalDate today = SheetController.today(c, sheet); // refuses an unknown sheet
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new io.javalin.http.ForbiddenResponse("Only a steward can merge grades");
                }
                if (SheetController.isArchived(c, sheet)) {
                    throw new ConflictResponse("The sheet is archived");
                }
                Grades.refuseUnknown(c, sheet, from);
                Grades.refuseUnknown(c, sheet, into);
                if (Grades.isRetired(c, sheet, into)) {
                    throw new ConflictResponse("The grade " + into + " is retired");
                }
                List<Long> ids = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
                    ps.setString(1, sheet);
                    try (java.sql.ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ids.add(rs.getLong(1));
                        }
                    }
                }
                Rollup.Snapshot start = Rollup.take(c, sheet);
                List<String> lines = new ArrayList<>();
                lines.add(Audit.entry("GRADE_MERGED", sheet, user, "from=" + from, "into=" + into));
                List<Long> movedIds = new ArrayList<>();
                for (long id : ids) {
                    PersonController.Person current = PersonController.lockPerson(c, sheet, id);
                    if (current == null || !from.equals(current.grade())) {
                        continue;
                    }
                    Rollup.Snapshot before = Rollup.take(c, sheet);
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET version = ? WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, current.version() + 1);
                        ps.setLong(2, id);
                        ps.setString(3, sheet);
                        ps.executeUpdate();
                    }
                    Grades.record(c, id, today, into);
                    PersonController.Person saved = PersonController.lockPerson(c, sheet, id);
                    lines.add(Audit.entry("PERSON_EDITED", sheet, user, "name=" + saved.name(), "grade=" + saved.grade()));
                    lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                    movedIds.add(id);
                }
                // the merge is retroactive: every grade record of a moved person on the merged grade
                // becomes the other grade, so all their claims, whatever their date, use its rates
                for (long id : movedIds) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person SET grade = ? WHERE id = ? AND sheet_id = ? AND grade = ?")) {
                        ps.setString(1, into);
                        ps.setLong(2, id);
                        ps.setString(3, sheet);
                        ps.setString(4, from);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE person_grade SET grade = ? WHERE person_id = ? AND grade = ?")) {
                        ps.setString(1, into);
                        ps.setLong(2, id);
                        ps.setString(3, from);
                        ps.executeUpdate();
                    }
                }
                int moved = movedIds.size();
                // then the rollup lines of the merge as a whole
                lines.addAll(Rollup.lines(start, Rollup.take(c, sheet), sheet, user));
                Audit.commitAndRecord(c, lines);
                ctx.json(new Merged(moved));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private static List<Grade> grades(Connection c, String sheet) throws SQLException {
        Set<String> retired = Grades.retired(c, sheet);
        List<Grade> list = new ArrayList<>();
        for (String g : Grades.all(c, sheet)) {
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
