package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** The sheet's rate for each grade: a percent (0.00 or more, up to two decimals). */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    /** A grade's rate as the screen shows it: the percent with two decimals. */
    record Rate(String grade, String pct) {
    }

    record SetRate(String sheet, String user, String grade, String pct) {
    }

    /** GET /api/sheets/{sheet}/rates -> [{grade, pct}] by grade; a grade with no rate is absent. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, pct FROM rate WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rates.add(new Rate(rs.getString(1), pct(rs.getBigDecimal(2))));
                }
            }
        }
        ctx.json(rates);
    }

    /** POST /api/rates {sheet, user, grade, pct} -> {grade, pct}; sets (or replaces) the grade's rate. */
    public static void set(Context ctx) throws SQLException {
        SetRate body = ctx.bodyAsClass(SetRate.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String grade = trimmed(body.grade());
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        String text = trimmed(body.pct());
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("The rate must be a percent of 0.00 or more with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO rate (sheet_id, grade, pct) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setBigDecimal(3, pct);
                ps.executeUpdate();
            }
            Audit.record("RATE_SET sheet=" + sheet + " by=" + user + " grade=" + grade + " rate=" + pct(pct));
            c.commit();
        }
        ctx.json(new Rate(grade, pct(pct)));
    }

    private static String pct(BigDecimal pct) {
        return pct.setScale(2).toPlainString();
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
