package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The sheet's grades (A, B and C) and which of them are retired. A retired grade stays with the
 * people already on it, but cannot be chosen for a new person or in an edit
 * ({@link #refuseIfRetired}); the quick-add bar's and a blank import grade's default falls back to
 * A while the default grade is retired ({@link SettingController#defaultGrade}).
 */
public final class GradeController {

    static final List<String> GRADES = List.of("A", "B", "C");

    private GradeController() {
    }

    record RetireInput(String grade) {
    }

    record Grade(String grade, boolean retired) {
    }

    /** GET /api/sheets/{id}/grades -> [{grade, retired}] for A, B and C. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(grades(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/grades/retire {grade} -> [{grade, retired}]; an unknown or retired grade is refused. */
    public static void retire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RetireInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(RetireInput.class);
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (retired(c, sheet).contains(grade)) {
                    throw new ConflictResponse("grade " + grade + " is already retired");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO grade_retired (sheet_id, grade) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.executeUpdate();
                }
                Audit.record("GRADE_RETIRED sheet=" + sheet + " by=" + user + " grade=" + grade);
            }
            ctx.json(grades(c, sheet));
        }
    }

    record MergeInput(String from, String into) {
    }

    record MergeResult(int merged, List<PersonController.Person> people) {
    }

    /**
     * POST /api/sheets/{id}/grades/merge {from, into} -> {merged, people}. A steward merges a grade
     * into another: GRADE_MERGED, then every person whose grade in force today is the merged grade,
     * in list order, is given the other from the sheet's today exactly as the person form would
     * (PERSON_EDITED and the rollup). Refused (400/409), writing nothing, for an unknown grade, the
     * same grade twice, a retired grade to merge into, or anyone but a steward.
     */
    public static void merge(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        MergeInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(MergeInput.class);
        String from = in == null || in.from() == null ? "" : in.from().trim();
        String into = in == null || in.into() == null ? "" : in.into().trim();
        if (!GRADES.contains(from) || !GRADES.contains(into)) {
            throw new BadRequestResponse("grades must be A, B or C");
        }
        if (from.equals(into)) {
            throw new ConflictResponse("a grade cannot be merged into itself");
        }
        java.time.LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can merge grades");
                }
                refuseIfRetired(c, sheet, into);
                List<PersonController.Person> was = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY position")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            PersonController.Person p = PersonController.find(c, sheet, rs.getLong(1));
                            if (p != null && from.equals(p.grade())) {
                                was.add(p);
                            }
                        }
                    }
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                Audit.record("GRADE_MERGED sheet=" + sheet + " by=" + user + " from=" + from + " into=" + into);
                List<PersonController.Person> changed = new ArrayList<>();
                for (PersonController.Person p : was) {
                    changed.add(PersonController.regrade(c, sheet, user, p, into, today, false));
                }
                Rollup.record(c, sheet, user, before); // the merge's own rollup, over everyone it moved
                ctx.json(new MergeResult(changed.size(), changed));
            }
        }
    }

    /** Refuses (409) choosing a grade retired on the sheet. */
    static void refuseIfRetired(Connection c, String sheet, String grade) throws SQLException {
        if (retired(c, sheet).contains(grade)) {
            throw new ConflictResponse("grade " + grade + " is retired: it cannot be chosen");
        }
    }

    /** The sheet's retired grades. */
    static Set<String> retired(Connection c, String sheet) throws SQLException {
        Set<String> set = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM grade_retired WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    set.add(rs.getString(1));
                }
            }
        }
        return set;
    }

    private static List<Grade> grades(Connection c, String sheet) throws SQLException {
        Set<String> retired = retired(c, sheet);
        List<Grade> list = new ArrayList<>();
        for (String g : GRADES) {
            list.add(new Grade(g, retired.contains(g)));
        }
        return list;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
