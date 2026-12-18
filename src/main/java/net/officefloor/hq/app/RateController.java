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

/**
 * Rates on a sheet: each grade (A, B or C) may have a rate, a percent with two decimals. Setting a
 * grade's rate replaces the one it had. A claim's due is its amount times its person's grade's
 * rate, divided by 100; the front end works that out from the rates listed here. A claim settled
 * while its grade had a rate keeps the due it had then (see ClaimController).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    /** A grade's rate as the front end sees it; the percent has two decimals. */
    public record Rate(String grade, String pct) {
    }

    /** The request body of a set. */
    public record RateBody(String grade, String pct) {
    }

    /** GET /api/sheets/{id}/rates — every grade's rate that is set, by grade. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(rates(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/rates — set a grade's rate. */
    public static void set(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        RateBody body = ctx.bodyAsClass(RateBody.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("the grade must be A, B or C");
        }
        String raw = body.pct() == null ? "" : body.pct().trim();
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("the rate must be a percent of 0.00 or more, with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(raw).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO rate (sheet_id, grade, pct) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setBigDecimal(3, pct);
                ps.executeUpdate();
            }
            Audit.record("RATE_SET sheet=" + sheet + " by=" + user + " grade=" + grade
                    + " rate=" + pct.toPlainString());
            ctx.json(rates(c, sheet));
        }
    }

    private static List<Rate> rates(Connection c, String sheet) throws SQLException {
        List<Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct FROM rate WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString()));
                }
            }
        }
        return out;
    }
}
