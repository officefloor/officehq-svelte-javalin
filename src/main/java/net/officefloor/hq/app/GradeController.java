package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The sheet's retired grades: a retired grade cannot be chosen for a new person or in an edit (by
 * the person form, a row's inline grade, a bulk regrade or an import), and the quick-add bar's
 * default grade falls back to A while it is retired. People already on it keep it.
 */
public final class GradeController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private GradeController() {
    }

    /**
     * POST /api/sheets/{id}/grades/retire with body {"grade"}: retires the grade; refused (400) for
     * a grade other than A, B or C, (409) when it is retired already. Writes GRADE_RETIRED. Returns
     * the retired grades.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        RetireRequest req = ctx.bodyAsClass(RetireRequest.class);
        String grade = req == null || req.grade() == null ? "" : req.grade().strip();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (retired(c, sheet).contains(grade)) {
                c.rollback();
                throw new ConflictResponse("that grade is retired already");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO grade_retired (sheet_id, grade) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("GRADE_RETIRED", sheet, user, "grade", grade));
            ctx.json(retired(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/grades/merge with body {"from", "into"}: a steward merges a grade into
     * another. Every person whose grade in force on the sheet's today is the merged grade is given
     * the other from the sheet's today, in list order, exactly as the person form would. Writes
     * GRADE_MERGED, then each person's PERSON_EDITED line followed by the ROLLUP and TOTALS lines
     * for the figures their regrade moved, then the ROLLUP and TOTALS lines for the figures the
     * whole merge moved, all in one change. Refused (400) for a grade other than
     * A, B or C or the same grade twice, (403) for anyone but a steward. Returns how many people
     * were regraded and those people as stored.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        MergeRequest req = ctx.bodyAsClass(MergeRequest.class);
        String from = req == null || req.from() == null ? "" : req.from().strip();
        String into = req == null || req.into() == null ? "" : req.into().strip();
        if (!GRADES.contains(from) || !GRADES.contains(into)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        if (from.equals(into)) {
            throw new BadRequestResponse("choose two different grades");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can merge grades");
            }
            Map<Long, List<PersonController.DatedGrade>> grades = PersonController.gradesBySheet(c, sheet);
            Rollup.Snapshot whole = Rollup.take(c, sheet);
            List<Rollup.Snapshot> befores = new ArrayList<>();
            List<List<String>> groups = new ArrayList<>();
            List<PersonController.Person> saved = new ArrayList<>();
            String merged = Audit.line("GRADE_MERGED", sheet, user, "from", from, "into", into);
            for (PersonController.Person current : PersonController.list(c, sheet)) {
                String inForce = PersonController.gradeOn(grades.getOrDefault(current.id(), List.of()), today);
                if (!from.equals(inForce)) {
                    continue;
                }
                befores.add(Rollup.take(c, sheet));
                PersonController.Person after = PersonController.regrade(c, sheet, current, into, false, today);
                saved.add(after);
                List<String> group = new ArrayList<>();
                if (groups.isEmpty()) {
                    group.add(merged);
                }
                group.add(Audit.line("PERSON_EDITED", sheet, user, "name", after.name(), "grade", after.grade()));
                groups.add(group);
            }
            if (groups.isEmpty()) {
                Audit.commit(c, merged);
            } else {
                Audit.commitGroupsThenWhole(c, sheet, user, whole, befores, groups);
            }
            ctx.json(new Merged(saved.size(), saved));
        }
    }

    /** Body of a grade merge. */
    public record MergeRequest(String from, String into) {
    }

    /** A grade merge's result: how many people were given the other grade. */
    public record Merged(int changed, List<PersonController.Person> people) {
    }

    /** The sheet's retired grades, in grade order. */
    public static List<String> retired(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade FROM grade_retired WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** Whether the grade is retired on the sheet. */
    static boolean isRetired(Connection c, String sheet, String grade) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM grade_retired WHERE sheet_id = ? AND grade = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Refuses (400) choosing a retired grade. */
    static void requireNotRetired(Connection c, String sheet, String grade) throws SQLException {
        if (isRetired(c, sheet, grade)) {
            throw new BadRequestResponse("grade " + grade + " is retired");
        }
    }

    /** Body of a grade retire. */
    public record RetireRequest(String grade) {
    }
}
