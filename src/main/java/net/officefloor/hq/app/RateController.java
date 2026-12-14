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
 * The sheet's rate for each grade: a percent (0.00 or more, up to two decimals, below 100000). A
 * claim's due is its amount times its person's grade's rate, divided by 100; that is worked out by
 * the screen from the rates and claims it loads, except for a settled claim, whose due was fixed
 * when it was settled (ClaimController).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern RATE = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    record RateInput(String grade, String rate) {
    }

    /** A rate as the client sees it: the grade and the percent with two decimals. */
    record Rate(String grade, String rate) {
    }

    /** GET /api/sheets/{id}/rates -> [{grade, rate}] by grade. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, rate FROM rate WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rates.add(new Rate(rs.getString(1), pct(rs.getBigDecimal(2))));
                }
            }
        }
        ctx.json(rates);
    }

    /** PUT /api/sheets/{id}/rates {grade, rate} -> {grade, rate}: sets (or replaces) the grade's rate. */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RateInput in = ctx.bodyAsClass(RateInput.class);
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        String text = in == null || in.rate() == null ? "" : in.rate().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        if (!RATE.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent 0.00 or more with up to two decimals");
        }
        BigDecimal rate = new BigDecimal(text).setScale(2);
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO rate (sheet_id, grade, rate) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setBigDecimal(3, rate);
            synchronized (Audit.class) {
                ps.executeUpdate();
                Audit.record("RATE_SET sheet=" + sheet + " by=" + user + " grade=" + grade + " rate=" + pct(rate));
            }
        }
        ctx.json(new Rate(grade, pct(rate)));
    }

    private static String pct(BigDecimal rate) {
        return rate.setScale(2).toPlainString();
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
