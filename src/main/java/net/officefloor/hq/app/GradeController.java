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
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The sheet's retired grades. People on a retired grade keep it, but it cannot be chosen for a new
 * person or in an edit ({@link #requireNotRetired}).
 */
public final class GradeController {

    /** The grades every sheet has; a sheet's added grades follow them, in the order added. */
    static final List<String> BUILT_IN = List.of("A", "B", "C");

    /** A grade's code: one to three capital letters. */
    private static final Pattern CODE = Pattern.compile("[A-Z]{1,3}");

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
     * the sheet has no such grade, (409) when it is already retired.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        RetireInput body = ctx.bodyAsClass(RetireInput.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when the sheet does not exist; locks it
            requireGrade(c, sheet, grade);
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

    public record AddInput(String code) {
    }

    /** GET /api/sheets/{id}/grades — the sheet's grades: A, B, C, then those added, in the order added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(grades(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/grades — adds a grade, writing GRADE_ADDED; refused (400) when the code is
     * not one to three capital letters, (409) when the sheet already has that grade.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        AddInput body = ctx.bodyAsClass(AddInput.class);
        String code = body == null || body.code() == null ? "" : body.code().trim();
        if (!CODE.matcher(code).matches()) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when the sheet does not exist; locks it
            if (grades(c, sheet).contains(code)) {
                throw new ConflictResponse("That grade already exists");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO grade_added (sheet_id, grade) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, code);
                ps.executeUpdate();
            }
            Audit.change("GRADE_ADDED", sheet, by, "grade=" + code);
            return null;
        });
        ctx.status(201).json(new AddInput(code));
    }

    /** The sheet's grades: A, B, C, then those added to it, in the order added. */
    static List<String> grades(Connection c, String sheet) throws SQLException {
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

    /** Whether the text has a grade code's form: one to three capital letters. */
    static boolean isCode(String grade) {
        return grade != null && CODE.matcher(grade).matches();
    }

    /** Refuses (400) a grade the sheet does not have. */
    static void requireGrade(Connection c, String sheet, String grade) throws SQLException {
        if (!grades(c, sheet).contains(grade)) {
            throw new BadRequestResponse("The grade must be one of " + String.join(", ", grades(c, sheet)));
        }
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
        requireGrade(c, sheet, grade);
        if (retired(c, sheet).contains(grade)) {
            throw new BadRequestResponse("The grade " + grade + " is retired");
        }
    }
}
