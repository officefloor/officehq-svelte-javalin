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
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rate for each grade on a sheet: a percent from 0.00 to 100.00 with up to two decimals,
 * travelling as a string with two decimals. Setting a grade's rate replaces any rate it had.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal MAX = new BigDecimal("100");

    private RateController() {
    }

    record Rate(String grade, String pct) {
    }

    /** GET /api/sheets/{id}/rates — every rate set on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT grade, pct FROM rate WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rates.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString()));
                }
            }
        }
        ctx.json(rates);
    }

    /** POST /api/sheets/{id}/rates {grade, pct} — set a grade's rate. */
    public static void set(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawGrade = body.get("grade");
        String grade = rawGrade == null ? "" : rawGrade.toString().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        Object rawPct = body.get("pct");
        String text = rawPct == null ? "" : rawPct.toString().trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        if (pct.compareTo(MAX) > 0) {
            throw new BadRequestResponse("rate must be 100.00 or less");
        }
        Rate rate = Database.transaction(c -> {
            SheetController.today(c, sheet); // the sheet must exist
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO rate (sheet_id, grade, pct) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setBigDecimal(3, pct);
                ps.executeUpdate();
            }
            String shown = pct.toPlainString();
            Audit.recordAndCommit(c, Audit.change("RATE_SET", sheet, user, "grade=" + grade, "rate=" + shown));
            return new Rate(grade, shown);
        });
        ctx.json(rate);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
