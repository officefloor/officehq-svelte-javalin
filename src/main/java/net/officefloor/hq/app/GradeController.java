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

/** The sheet's grades and their retirement. */
public final class GradeController {

    private GradeController() {
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    /** The grades every sheet has. */
    static final List<String> BUILT_IN = List.of("A", "B", "C");

    /** A grade's code: one to three capital letters. */
    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("[A-Z]{1,3}");

    /** Whether the text has the form of a grade (one to three capital letters). */
    static boolean isCode(String grade) {
        return grade != null && CODE.matcher(grade).matches();
    }

    /** The sheet's grades: A, B and C, then those added to it in the order they were added. */
    static List<String> all(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>(BUILT_IN);
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM grade_added WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** Whether the grade is one of the sheet's grades. */
    static boolean isGrade(Connection c, String sheet, String grade) throws SQLException {
        return grade != null && all(c, sheet).contains(grade);
    }

    /** Refuses a grade that is not one of the sheet's grades. */
    static void refuseUnknown(Connection c, String sheet, String grade) throws SQLException {
        if (!isGrade(c, sheet, grade)) {
            throw new BadRequestResponse("The grade " + grade + " is not a grade on this sheet");
        }
    }

    /** GET /api/sheets/{id}/grades — each of the sheet's grades with whether it is retired: [{grade, retired}]. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> retired = retired(c, sheet);
            List<Map<String, Object>> grades = new ArrayList<>();
            for (String g : all(c, sheet)) {
                grades.add(Map.of("grade", g, "retired", retired.contains(g)));
            }
            ctx.json(grades);
        }
    }

    /**
     * POST /api/sheets/{id}/grades {grade} — adds a grade to the sheet: a code of one to three capital
     * letters (surrounding spaces ignored) not yet a grade on it. Anything else, or a viewer, is
     * refused and nothing is written. Writes GRADE_ADDED.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String grade = text(ctx.bodyAsClass(Map.class).get("grade"));
        if (!isCode(grade)) {
            throw new BadRequestResponse("A grade must be one to three capital letters");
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
                    throw new BadRequestResponse("A viewer cannot add a grade");
                }
                if (isGrade(c, sheet, grade)) {
                    throw new BadRequestResponse("The grade " + grade + " is already a grade");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO grade_added (sheet_id, grade) VALUES (?, ?)")) {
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
        Audit.change("GRADE_ADDED", sheet, user, "grade=" + grade);
        ctx.json(Map.of("grade", grade, "retired", false));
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
        if (!isCode(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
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
                refuseUnknown(c, sheet, grade);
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

    /**
     * POST /api/sheets/{id}/grades/merge {from, into} — a steward merges a grade into another: every
     * person whose grade in force on the sheet's today is {@code from} is given {@code into} from the
     * sheet's today, each in list order exactly as the person form would (PERSON_EDITED and the rollup
     * lines); then, retroactively, every grade record of theirs on {@code from} becomes {@code into},
     * so all their claims, whatever their date, use {@code into}. The same grade twice, an unknown or retired target grade, or anyone but a steward is
     * refused and nothing is written. Writes GRADE_MERGED first, then each person's lines, then the
     * rollup lines for the merge as a whole. Answers {merged}, the number of people changed.
     */
    public static void merge(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String from = text(body.get("from"));
        String into = text(body.get("into"));
        if (!isCode(from) || !isCode(into)) {
            throw new BadRequestResponse("The grades must be grades on the sheet");
        }
        if (from.equals(into)) {
            throw new BadRequestResponse("A grade cannot be merged into itself");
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
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can merge grades", Map.of("reason", "NOT_STEWARD"));
                }
                refuseUnknown(c, sheet, from);
                refuseUnknown(c, sheet, into);
                // The figures the whole merge moves are told after each person's own lines.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                LocalDate today = SheetController.today(c, sheet);
                Map<Long, List<PersonController.Dated>> grades = PersonController.gradesOn(c, sheet);
                List<Long> ordered = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM person WHERE sheet_id = ? ORDER BY " + PersonController.LIST_ORDER)) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            long id = rs.getLong(1);
                            if (from.equals(PersonController.gradeOn(grades.getOrDefault(id, List.of()), today))) {
                                ordered.add(id);
                            }
                        }
                    }
                }
                if (!ordered.isEmpty()) {
                    refuseIfRetired(c, sheet, into);
                }
                Audit.change("GRADE_MERGED", sheet, user, "from=" + from, "into=" + into);
                for (long personId : ordered) {
                    PersonController.gradeOne(c, sheet, user, personId, today, into);
                }
                // Retroactive: every earlier grade record of a moved person on the merged grade
                // becomes the other grade, so all their claims use it whatever their date.
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person_grade SET grade = ? WHERE sheet_id = ? AND person_id = ? AND grade = ?")) {
                    for (long personId : ordered) {
                        ps.setString(1, into);
                        ps.setString(2, sheet);
                        ps.setLong(3, personId);
                        ps.setString(4, from);
                        ps.addBatch();
                    }
                    if (!ordered.isEmpty()) {
                        ps.executeBatch();
                    }
                }
                Rollup.audit(c, sheet, user, before);
                c.commit();
                ctx.json(Map.of("merged", ordered.size()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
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
        if (grade != null) {
            refuseUnknown(c, sheet, grade);
        }
        if (grade != null && isRetired(c, sheet, grade)) {
            throw new BadRequestResponse("The grade " + grade + " is retired");
        }
    }
}
