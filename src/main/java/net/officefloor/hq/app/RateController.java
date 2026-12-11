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
 * The sheet's rate for each grade: a percent of 0.00 or more with two decimals. Setting a grade's
 * rate replaces the one it had. Rates travel as strings with two decimals.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");

    private RateController() {
    }

    /** A grade's rate as the screen shows it. */
    public record Rate(String grade, String pct) {
    }

    /** Body of POST /api/sheets/{id}/rates. */
    public record RateRequest(String grade, String pct) {
    }

    /** GET /api/sheets/{id}/rates — the rates set on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT grade, pct FROM rate WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rates.add(new Rate(rs.getString(1), rs.getBigDecimal(2).toPlainString()));
                }
            }
        }
        ctx.json(rates);
    }

    /** POST /api/sheets/{id}/rates — set a grade's rate. */
    public static void set(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        RateRequest body = ctx.bodyAsClass(RateRequest.class);
        if (body == null || body.grade() == null || !GRADES.contains(body.grade())) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        String text = body.pct() == null ? "" : body.pct().trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("A rate is a percent of 0.00 or more with at most two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // refuses an unknown sheet
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO rate (sheet_id, grade, pct) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, body.grade());
                ps.setBigDecimal(3, pct);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("RATE_SET", sheet, user,
                    "grade=" + body.grade(), "rate=" + pct.toPlainString()));
        }
        ctx.json(new Rate(body.grade(), pct.toPlainString()));
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
