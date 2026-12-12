package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** The rate for each grade on a sheet: a percent with two decimals. */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,4}(\\.\\d{1,2})?");

    private RateController() {
    }

    /** GET /api/sheets/{id}/rates — every grade's rate on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, pct FROM rate WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rates.add(rate(rs.getString(1), rs.getBigDecimal(2)));
                }
            }
        }
        ctx.json(rates);
    }

    /** POST /api/sheets/{id}/rates {grade, pct} — sets a grade's rate. */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String grade = text(body.get("grade"));
        String pctText = text(body.get("pct"));
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        if (!PCT.matcher(pctText).matches()) {
            throw new BadRequestResponse("The rate must be a percent, 0.00 or more, with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(pctText).setScale(2);
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO rate (sheet_id, grade, pct) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
            c.setAutoCommit(false);
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setBigDecimal(3, pct);
            try {
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new BadRequestResponse("Load the sheet first");
            }
            // Written only once the change has been accepted; committed after the record is kept.
            Audit.change("RATE_SET", sheet, user, "grade=" + grade, "rate=" + pct.toPlainString());
            c.commit();
        }
        ctx.json(rate(grade, pct));
    }

    private static Map<String, Object> rate(String grade, BigDecimal pct) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("grade", grade);
        m.put("pct", pct.setScale(2).toPlainString());
        return m;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
