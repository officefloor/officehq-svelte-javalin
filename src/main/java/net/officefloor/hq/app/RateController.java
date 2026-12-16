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
 * The sheet's rate for each grade: a percent with two decimals, 0.00 or more. A claim's due is its
 * amount times its person's grade's rate, divided by 100, rounded half up to two decimals.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");

    private RateController() {
    }

    /** GET /api/sheets/{id}/rates — the sheet's rates, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Rate> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, pct FROM rate WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString()));
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/rates — body {@code {"grade": ..., "pct": ...}} sets the grade's rate. */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        RateRequest body = ctx.bodyAsClass(RateRequest.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        String raw = body == null || body.pct() == null ? "" : body.pct().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("Choose a grade: A, B or C.");
        }
        if (raw.isEmpty()) {
            throw new BadRequestResponse("Enter a rate.");
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("Enter a rate of 0.00 or more, with up to two decimals.");
        }
        BigDecimal pct = new BigDecimal(raw).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO rate (sheet_id, grade, pct) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setBigDecimal(3, pct);
                ps.executeUpdate();
            }
        }
        Audit.change("RATE_SET", sheet, Audit.user(ctx), "grade=" + grade, "rate=" + pct.toPlainString());
        ctx.json(new Rate(grade, pct.toPlainString()));
    }

    public record RateRequest(String grade, String pct) {
    }

    public record Rate(String grade, String pct) {
    }
}
