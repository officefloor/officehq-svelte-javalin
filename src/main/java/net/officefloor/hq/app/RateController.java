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
 * The sheet's rate for each grade: a percent with two decimals, set through the rate form. A grade
 * without a rate is simply absent from the list. A claim's due (its amount times its person's grade
 * rate, divided by 100, rounded half up to cents) is worked out on screen from these rates,
 * except a settled claim's, which is fixed when it is settled (see ClaimController).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    public record RateForm(String grade, String rate) {
    }

    /** A grade's rate as the screen shows it: two decimals. */
    public record Rate(String grade, String rate) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(rates(c, sheet));
        }
    }

    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        Rate rate = validate(ctx.bodyAsClass(RateForm.class));
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO grade_rate (sheet_id, grade, rate) KEY (sheet_id, grade) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, rate.grade());
                ps.setBigDecimal(3, new BigDecimal(rate.rate()));
                ps.executeUpdate();
            }
            Audit.change("RATE_SET", sheet, user, "grade=" + rate.grade(), "rate=" + rate.rate());
            ctx.json(rates(c, sheet));
        });
    }

    private static Rate validate(RateForm form) {
        String grade = form == null || form.grade() == null ? "" : form.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        String rate = form.rate() == null ? "" : form.rate().trim();
        if (!PCT.matcher(rate).matches()) {
            throw new BadRequestResponse("A rate is a percent of 0.00 or more with up to two decimals");
        }
        return new Rate(grade, new BigDecimal(rate).setScale(2).toPlainString());
    }

    private static List<Rate> rates(Connection c, String sheet) throws SQLException {
        List<Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, rate FROM grade_rate WHERE sheet_id = ? ORDER BY grade")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString()));
                }
            }
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
