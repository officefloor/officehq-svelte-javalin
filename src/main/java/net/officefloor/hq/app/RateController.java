package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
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
 * Rates on a sheet: each grade (A, B or C) may have rates, a percent with two decimals, each with an
 * optional from-date. A rate applies to claims dated on or after its from-date until the grade's
 * next from-date; one with no from-date applies from the beginning of time. Setting a rate for a
 * grade and from-date that already have one replaces it. A claim's due is its amount times the rate
 * in force on its date, divided by 100 (n/a when none is). A rate may also carry a to-date, through
 * which it applies: a claim dated after the to-date of the rate that would apply to it has no rate
 * (n/a); a to-date before the from-date is refused. The front end works that out from the
 * rates listed here. A claim settled while a rate applied keeps the due it had then (see
 * ClaimController). A sheet with a parent sheet (see SettingsController) lists its parent's rates,
 * and theirs up to three levels up, after its own, each carrying its level (0 for its own): a grade
 * with no rate of its own in force on a date takes the nearest level's that is.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    /**
     * A grade's rate as the front end sees it; the percent has two decimals, from and to are YYYY-MM-DD or
     * null; level is the sheet it is set on (0: this sheet, 1: its parent, and so on).
     */
    public record Rate(String grade, String pct, String from, String to, int level) {
    }

    /** The request body of a set; a blank or missing from means from the beginning of time, a blank or missing to no end. */
    public record RateBody(String grade, String pct, String from, String to) {
    }

    /** GET /api/sheets/{id}/rates — every grade's rate that is set, by grade. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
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
        LocalDate from = date(body.from(), "from");
        LocalDate to = date(body.to(), "to");
        if (to != null && from != null && to.isBefore(from)) {
            throw new BadRequestResponse("the to-date must not be before the from-date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            c.setAutoCommit(false);
            try {
                // Lock the sheet's row so two users setting the same grade and from-date at once
                // cannot both insert; the delete then insert replaces any rate it had.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, from);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setBigDecimal(3, pct);
                    ps.setObject(4, from);
                    ps.setObject(5, to);
                    ps.executeUpdate();
                }
                Audit.record("RATE_SET sheet=" + sheet + " by=" + user + " grade=" + grade
                        + " rate=" + pct.toPlainString() + (from == null ? "" : " from=" + from) + (to == null ? "" : " to=" + to));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(rates(c, sheet));
        }
    }

    private static List<Rate> rates(Connection c, String sheet) throws SQLException {
        List<Rate> out = new ArrayList<>();
        List<String> chain = new ArrayList<>();
        chain.add(sheet);
        chain.addAll(SettingsController.ancestors(c, sheet, SettingsController.PARENT_LEVELS));
        for (int level = 0; level < chain.size(); level++) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, pct, from_date, to_date FROM rate WHERE sheet_id = ? "
                            + "ORDER BY grade, from_date IS NOT NULL, from_date")) {
                ps.setString(1, chain.get(level));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Date d = rs.getDate(3);
                        java.sql.Date t = rs.getDate(4);
                        out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                                d == null ? null : d.toLocalDate().toString(),
                                t == null ? null : t.toLocalDate().toString(), level));
                    }
                }
            }
        }
        return out;
    }

    /** A from- or to-date as typed: blank for none, else a YYYY-MM-DD date. */
    private static LocalDate date(String raw, String which) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the " + which + "-date must be a date, YYYY-MM-DD");
        }
    }
}
