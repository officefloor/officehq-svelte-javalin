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
 * A sheet's grades (A, B and C) and which of them are retired. A retired grade cannot be chosen for a
 * new person or in an edit; people already on it keep it.
 */
public final class GradeController {

    private GradeController() {
    }

    record Grade(String grade, boolean retired) {
    }

    record Retire(String sheet, String user, String grade) {
    }

    /** GET /api/sheets/{sheet}/grades -> [{grade, retired}] in grade order. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        try (Connection c = Database.dataSource().getConnection()) {
            Set<String> retired = retired(c, sheet);
            List<Grade> out = new ArrayList<>();
            for (String g : SettingsController.GRADES) {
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
        if (!SettingsController.GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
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
