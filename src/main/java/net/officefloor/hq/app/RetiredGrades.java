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
 * The sheet's retired grades. A retired grade cannot be chosen for a new person or in an edit (by
 * the person form, the inline or bulk grade, the quick-add bar or an import); people on it keep it.
 */
public final class RetiredGrades {

    private RetiredGrades() {
    }

    /** A grade and whether it is retired on the sheet. */
    public record Grade(String grade, boolean retired) {
    }

    public record RetireForm(String grade) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(grades(c, sheet));
        }
    }

    /** Retire a grade: refused (400) for a grade not A, B or C, (409) for one already retired. */
    public static void retire(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RetireForm form = ctx.bodyAsClass(RetireForm.class);
        String grade = form == null || form.grade() == null ? "" : form.grade().trim();
        if (!SettingsController.GRADES.contains(grade)) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (of(c, sheet).contains(grade)) {
                throw new ConflictResponse("That grade is already retired");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO retired_grade (sheet_id, grade) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.executeUpdate();
            }
            Audit.change("GRADE_RETIRED", sheet, user, "grade=" + grade);
            ctx.json(grades(c, sheet));
        });
    }

    /** Every grade, in order, with whether it is retired. */
    static List<Grade> grades(Connection c, String sheet) throws SQLException {
        Set<String> retired = of(c, sheet);
        List<Grade> out = new ArrayList<>();
        for (String g : SettingsController.GRADES) {
            out.add(new Grade(g, retired.contains(g)));
        }
        return out;
    }

    /** The sheet's retired grades. */
    static Set<String> of(Connection c, String sheet) throws SQLException {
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

    /** Refuse (400) choosing a retired grade. */
    static void refuseIfRetired(Connection c, String sheet, String grade) throws SQLException {
        if (grade != null && of(c, sheet).contains(grade)) {
            throw new BadRequestResponse("Grade " + grade + " is retired");
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
