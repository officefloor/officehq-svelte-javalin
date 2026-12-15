package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** The sheet's rate for each grade: a percent with two decimals. */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");

    private RateController() {
    }

    /** POST /api/sheets/{id}/rates with body {"grade", "pct"}: sets a grade's rate, returns all rates. */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        RateRequest req = ctx.bodyAsClass(RateRequest.class);
        if (req == null || req.grade() == null || !GRADES.contains(req.grade())) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        String text = req.pct() == null ? "" : req.pct().trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent 0.00 or more with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO rate (sheet_id, grade, pct) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, req.grade());
                ps.setBigDecimal(3, pct);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("RATE_SET", sheet, user,
                    "grade", req.grade(), "rate", pct.toPlainString()));
            ctx.json(bySheet(c, sheet));
        }
    }

    /** The sheet's rates by grade, each with two decimals; a grade with no rate is absent. */
    public static Map<String, String> bySheet(Connection c, String sheet) throws SQLException {
        Map<String, String> out = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT grade, pct FROM rate WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString());
                }
            }
        }
        return out;
    }

    /** Body of a rate change. */
    public record RateRequest(String grade, String pct) {
    }
}
