package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A sheet's grades and which of them are retired. Every sheet has A, B and C; more can be added to a sheet,
 * each a code of one to three capital letters, listed after A, B and C in the order they were added. A retired grade cannot be chosen for a
 * new person or in an edit; people already on it keep it.
 */
public final class GradeController {

    private GradeController() {
    }

    record Grade(String grade, boolean retired) {
    }

    record Retire(String sheet, String user, String grade) {
    }

    record Add(String sheet, String user, String grade) {
    }

    /** The grades every sheet has. */
    static final List<String> BUILT_IN = List.of("A", "B", "C");

    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("[A-Z]{1,3}");

    /** GET /api/sheets/{sheet}/grades -> [{grade, retired}] in grade order. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        try (Connection c = Database.dataSource().getConnection()) {
            Set<String> retired = retired(c, sheet);
            List<Grade> out = new ArrayList<>();
            for (String g : of(sheet)) {
                out.add(new Grade(g, retired.contains(g)));
            }
            ctx.json(out);
        }
    }

    /** POST /api/grades/retire {sheet, user, grade} -> {grade, retired}. An unknown or already retired grade is refused. */
    public static void retire(Context ctx) throws SQLException {
        Retire body = ctx.bodyAsClass(Retire.class);
        String sheet = body.sheet() == null ? "" : body.sheet().trim();
        String user = body.user() == null ? "" : body.user().trim();
        String grade = body.grade() == null ? "" : body.grade().trim();
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            refuseUnknown(c, sheet, grade);
            if (retired(c, sheet).contains(grade)) {
                throw new ConflictResponse("That grade is already retired");
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO grade_retired (sheet_id, grade) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.executeUpdate();
            }
            c.commit();
        }
        Audit.record("GRADE_RETIRED sheet=" + sheet + " by=" + user + " grade=" + grade);
        ctx.json(new Grade(grade, true));
    }

    /**
     * POST /api/grades {sheet, user, grade} -> {grade, retired}: adds a grade to the sheet. The grade (trimmed) must be
     * one to three capital letters and not already one of the sheet's grades.
     */
    public static void add(Context ctx) throws SQLException {
        Add body = ctx.bodyAsClass(Add.class);
        String sheet = body.sheet() == null ? "" : body.sheet().trim();
        String user = body.user() == null ? "" : body.user().trim();
        String grade = body.grade() == null ? "" : body.grade().trim();
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (!CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (of(c, sheet).contains(grade)) {
                throw new ConflictResponse("That grade already exists");
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO grade (sheet_id, grade) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.executeUpdate();
            }
            c.commit();
        }
        Audit.record("GRADE_ADDED sheet=" + sheet + " by=" + user + " grade=" + grade);
        ctx.json(new Grade(grade, false));
    }

    /** The sheet's grades: A, B and C, then those added to it in the order they were added. */
    static List<String> of(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>(BUILT_IN);
        try (PreparedStatement ps = c.prepareStatement("SELECT grade FROM grade WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /**
     * The sheet's grades as the store holds them now: a grade is not dated, so a screen viewing an as-of date
     * (or a preview) shows every grade the sheet has today.
     */
    static List<String> of(String sheet) throws SQLException {
        try (Connection c = Database.store().getConnection()) {
            return of(c, sheet);
        }
    }

    /** Whether {@code grade} is one of the sheet's grades. */
    static boolean known(String sheet, String grade) throws SQLException {
        return BUILT_IN.contains(grade) || of(sheet).contains(grade);
    }

    /** Refuse {@code grade} when it is not one of the sheet's grades. */
    static void refuseUnknown(String sheet, String grade) throws SQLException {
        if (!known(sheet, grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
    }

    /** Refuse {@code grade} when it is not one of the sheet's grades, read on {@code c}. */
    static void refuseUnknown(Connection c, String sheet, String grade) throws SQLException {
        if (!of(c, sheet).contains(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
    }

    /** The sheet's retired grades. */
    static Set<String> retired(Connection c, String sheet) throws SQLException {
        Set<String> out = new HashSet<>();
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

    /**
     * Refuse giving the person {@code grade} from {@code from} (null: today) when it is retired, unless the
     * change leaves it as their grade today with no from-date: keeping a retired grade is not choosing it.
     */
    static void refuseChoice(Connection c, String sheet, long personId, String grade, java.time.LocalDate from,
            java.time.LocalDate today) throws SQLException {
        if (from == null) {
            Grades before = Grades.of(c, personId, sheet);
            if (before != null && grade.equals(before.on(today))) {
                return;
            }
        }
        refuseRetired(c, sheet, grade);
    }

    /** Refuse {@code grade} when it is retired on the sheet: it cannot be chosen. */
    static void refuseRetired(Connection c, String sheet, String grade) throws SQLException {
        if (retired(c, sheet).contains(grade)) {
            throw new BadRequestResponse("Grade " + grade + " is retired");
        }
    }
}
