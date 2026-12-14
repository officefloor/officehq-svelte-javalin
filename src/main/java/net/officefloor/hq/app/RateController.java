package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's rates for each grade: a percent (0.00 or more, up to two decimals, below 100000), each
 * from a date (or from the beginning of time). A claim's due is its amount times the rate of its
 * person's grade in force on the claim's date (the latest from-date on or before it, through its to-date
 * when it has one: after it no rate is in force), divided by 100; that is worked out by
 * the screen from the rates and claims it loads, except for a settled claim, whose due was fixed
 * when it was settled (ClaimController).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern RATE = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    record RateInput(String grade, String rate, String from, String to) {
    }

    /**
     * A rate as the client sees it: the grade, the percent with two decimals and the from-date
     * (yyyy-mm-dd, or null when it applies from the beginning of time) and the to-date (yyyy-mm-dd, or
     * null when it has no end).
     */
    record Rate(String grade, String rate, String from, String to) {
    }

    /** GET /api/sheets/{id}/rates -> [{grade, rate, from, to}] by grade, then from-date (undated first). */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, rate, from_date, to_date FROM rate WHERE sheet_id = ? ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    rates.add(new Rate(rs.getString(1), pct(rs.getBigDecimal(2)),
                            from == null ? null : from.toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        ctx.json(rates);
    }

    /**
     * PUT /api/sheets/{id}/rates {grade, rate, from, to} -> {grade, rate, from, to}: sets the grade's
     * rate from the date given (or from the beginning of time with none) through the to-date given (or
     * with no end; a to-date before the from-date is refused), replacing the rate the grade
     * already has for that from-date.
     */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RateInput in = ctx.bodyAsClass(RateInput.class);
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        String text = in == null || in.rate() == null ? "" : in.rate().trim();
        String fromText = in == null || in.from() == null ? "" : in.from().trim();
        String toText = in == null || in.to() == null ? "" : in.to().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        if (!RATE.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent 0.00 or more with up to two decimals");
        }
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            from = SheetController.parseDate(fromText);
            if (from == null) {
                throw new BadRequestResponse("from must be a date yyyy-mm-dd");
            }
        }
        LocalDate to = null;
        if (!toText.isEmpty()) {
            to = SheetController.parseDate(toText);
            if (to == null) {
                throw new BadRequestResponse("to must be a date yyyy-mm-dd");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("to must not be before from");
            }
        }
        BigDecimal rate = new BigDecimal(text).setScale(2);
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, grade);
                        ps.setDate(3, from == null ? null : Date.valueOf(from));
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO rate (sheet_id, grade, rate, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, grade);
                        ps.setBigDecimal(3, rate);
                        ps.setDate(4, from == null ? null : Date.valueOf(from));
                        ps.setDate(5, to == null ? null : Date.valueOf(to));
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("RATE_SET sheet=" + sheet + " by=" + user + " grade=" + grade + " rate=" + pct(rate)
                        + (from == null ? "" : " from=" + from) + (to == null ? "" : " to=" + to));
                Rollup.record(c, sheet, user, before);
            }
        }
        ctx.json(new Rate(grade, pct(rate), from == null ? null : from.toString(),
                to == null ? null : to.toString()));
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
