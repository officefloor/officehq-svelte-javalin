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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's rates for each grade: a percent with two decimals, set through the rate form, each
 * with an optional from-date (none: in force from the beginning of time). A claim uses the rate of
 * its person's grade whose from-date is the latest on or before the claim's date; with none, its
 * due is n/a. A claim's due (its amount times that rate, divided by 100, rounded to cents by the sheet's policy date)
 * is worked out on screen from these rates, except a settled claim's, which is fixed when it is
 * settled (see ClaimController). Setting a rate for a grade and from-date already set replaces it.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    public record RateForm(String grade, String rate, String from) {
    }

    /** A grade's rate as the screen shows it: two decimals, and its from-date (null: from the start). */
    public record Rate(String grade, String rate, String from) {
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
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            Date from = rate.from() == null ? null : Date.valueOf(rate.from());
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM grade_rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, rate.grade());
                ps.setDate(3, from);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO grade_rate (sheet_id, grade, rate, from_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, rate.grade());
                ps.setBigDecimal(3, new BigDecimal(rate.rate()));
                ps.setDate(4, from);
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of("grade=" + rate.grade(), "rate=" + rate.rate()));
            if (rate.from() != null) {
                fields.add("from=" + rate.from());
            }
            Audit.change("RATE_SET", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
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
        String fromText = form.from() == null ? "" : form.from().trim();
        String from = null;
        if (!fromText.isEmpty()) {
            try {
                from = LocalDate.parse(fromText).toString();
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
            }
        }
        return new Rate(grade, new BigDecimal(rate).setScale(2).toPlainString(), from);
    }

    private static List<Rate> rates(Connection c, String sheet) throws SQLException {
        List<Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, rate, from_date FROM grade_rate WHERE sheet_id = ?"
                        + " ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** The rate for a grade in force on a date (the latest from-date on or before it), or null. */
    static BigDecimal rateOn(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT rate FROM grade_rate WHERE sheet_id = ? AND grade = ?"
                        + " AND (from_date IS NULL OR from_date <= ?) ORDER BY from_date DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
