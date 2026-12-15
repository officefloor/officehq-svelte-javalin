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
 * The sheet's grades (A, B and C, then those added to it in the order they were added) and which of
 * them are retired. A grade added is a code of one to three capital letters not yet a grade on the
 * sheet ({@link #add}); a grade not on the sheet cannot be chosen anywhere ({@link #refuseIfUnknown}). A retired grade stays with the
 * people already on it, but cannot be chosen for a new person or in an edit
 * ({@link #refuseIfRetired}); the quick-add bar's and a blank import grade's default falls back to
 * A while the default grade is retired ({@link SettingController#defaultGrade}).
 */
public final class GradeController {

    /** The grades every sheet has. */
    static final List<String> GRADES = List.of("A", "B", "C");
    /** The form of a grade's code: one to three capital letters. */
    static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("[A-Z]{1,3}");

    private GradeController() {
    }

    record RetireInput(String grade) {
    }

    record Grade(String grade, boolean retired) {
    }

    record AddInput(String grade) {
    }

    /**
     * POST /api/sheets/{id}/grades {grade} -> [{grade, retired}]: adds a grade to the sheet
     * (GRADE_ADDED), after its others. Refused (400/409), writing nothing, for a code that is not one
     * to three capital letters, or one already a grade on the sheet.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        AddInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(AddInput.class);
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        if (!CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("a grade is one to three capital letters");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (gradesOf(c, sheet).contains(grade)) {
                    throw new ConflictResponse("grade " + grade + " is already a grade");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO PUBLIC.sheet_grade (sheet_id, grade, position) VALUES (?, ?, "
                                + "(SELECT COALESCE(MAX(position), 0) + 1 FROM PUBLIC.sheet_grade WHERE sheet_id = ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Audit.record("GRADE_ADDED sheet=" + sheet + " by=" + user + " grade=" + grade);
            }
            ctx.json(grades(c, sheet));
        }
    }

    /**
     * The sheet's grades: A, B and C, then the ones added to it in the order they were added. Always
     * as they stand now, even while the screen is shown as of a date: a grade, once added, is offered
     * and listed throughout.
     */
    static List<String> gradesOf(Connection c, String sheet) throws SQLException {
        List<String> list = new ArrayList<>(GRADES);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade FROM PUBLIC.sheet_grade WHERE sheet_id = ? ORDER BY position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(rs.getString(1));
                }
            }
        }
        return list;
    }

    /** Refuses (400) a grade that is not one of the sheet's grades. */
    static void refuseIfUnknown(Connection c, String sheet, String grade) throws SQLException {
        if (grade == null || !gradesOf(c, sheet).contains(grade)) {
            throw new BadRequestResponse("grade " + grade + " is not a grade on this sheet");
        }
    }

    /** Refuses (400) a grade that is not one of the sheet's grades, opening a connection of its own. */
    static void refuseIfUnknown(String sheet, String grade) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            refuseIfUnknown(c, sheet, grade);
        }
    }

    /** GET /api/sheets/{id}/grades -> [{grade, retired}] for the sheet's grades. */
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
        if (!CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("a grade is one to three capital letters");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                refuseIfUnknown(c, sheet, grade);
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
     * (PERSON_EDITED and the rollup); then, retroactively, every grade record of each person moved
     * that is on the merged grade becomes the other, so all their claims use the other grade (frozen
     * and statement-bound figures are stored, so unchanged), and the merge's own rollup. Refused
     * (400/409), writing nothing, for an unknown grade, the same grade twice, a retired grade to merge
     * into, or anyone but a steward.
     */
    public static void merge(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        MergeInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(MergeInput.class);
        String from = in == null || in.from() == null ? "" : in.from().trim();
        String into = in == null || in.into() == null ? "" : in.into().trim();
        if (!CODE.matcher(from).matches() || !CODE.matcher(into).matches()) {
            throw new BadRequestResponse("a grade is one to three capital letters");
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
                refuseIfUnknown(c, sheet, from);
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
                // retroactive: every grade record of a moved person on the merged grade becomes the other
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person_grade SET grade = ? WHERE person_id = ? AND grade = ?")) {
                    for (PersonController.Person p : was) {
                        ps.setString(1, into);
                        ps.setLong(2, p.id());
                        ps.setString(3, from);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                for (int i = 0; i < changed.size(); i++) {
                    changed.set(i, PersonController.find(c, sheet, changed.get(i).id()));
                }
                Rollup.record(c, sheet, user, before); // the merge's own rollup, over everyone it moved
                ctx.json(new MergeResult(changed.size(), changed));
            }
        }
    }

    /** Refuses choosing a grade not on the sheet (400) or retired on it (409). */
    static void refuseIfRetired(Connection c, String sheet, String grade) throws SQLException {
        refuseIfUnknown(c, sheet, grade);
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
        for (String g : gradesOf(c, sheet)) {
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
