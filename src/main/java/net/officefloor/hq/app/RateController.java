package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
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
 * The sheet's rates for each grade: a percent of 0.00 or more with two decimals, each with an
 * optional from-date (YYYY-MM-DD) it is in force from; a rate with no from-date applies from the
 * beginning of time. A rate may also carry a to-date it is in force through (not before its
 * from-date); a claim dated after it, with no later rate in force then, has no rate. Setting a rate for a grade and from-date that already have one replaces it.
 * Rates travel as strings with two decimals.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");

    private RateController() {
    }

    /** A grade's rate as the screen shows it; {@code from} is null for a rate with no from-date. */
    public record Rate(String grade, String pct, String from, String to) {
    }

    /** Body of POST /api/sheets/{id}/rates; a blank or absent {@code from} means no from-date. */
    public record RateRequest(String grade, String pct, String from, String to) {
    }

    /** GET /api/sheets/{id}/rates — the rates set on the sheet, by grade, then from-date. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(rates(c, sheet));
        }
    }

    /**
     * GET /api/sheets/{id}/rates/inherited — the rates of the sheet's ancestors, nearest first (the
     * parent's, then its parent's, up to {@link Parents#LEVELS} levels up), each as {@link #list} gives
     * them: a grade with no rate in force on a date on the sheet takes the nearest one's.
     */
    public static void inherited(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<List<Rate>> levels = new ArrayList<>();
        try (Connection c = AsOf.connection(ctx, sheet)) {
            for (String ancestor : Parents.ancestors(c, sheet)) {
                levels.add(rates(c, ancestor));
            }
        }
        ctx.json(levels);
    }

    /** The rates set on {@code sheet}, by grade, then from-date. */
    private static List<Rate> rates(Connection c, String sheet) throws SQLException {
        List<Rate> rates = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date FROM rate WHERE sheet_id = ? ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    rates.add(new Rate(rs.getString(1), rs.getBigDecimal(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        return rates;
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
        LocalDate from = null;
        if (body.from() != null && !body.from().isBlank()) {
            try {
                from = LocalDate.parse(body.from().trim());
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A from-date is a date as YYYY-MM-DD");
            }
        }
        LocalDate to = null;
        if (body.to() != null && !body.to().isBlank()) {
            try {
                to = LocalDate.parse(body.to().trim());
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A to-date is a date as YYYY-MM-DD");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("A to-date may not be before the from-date");
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            SheetController.today(c, sheet); // refuses an unknown sheet
            // Replace the grade's rate with this from-date, or add it when there is none.
            int updated;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE rate SET pct = ?, to_date = ? WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setBigDecimal(1, pct);
                ps.setDate(2, to == null ? null : Date.valueOf(to));
                ps.setString(3, sheet);
                ps.setString(4, body.grade());
                ps.setDate(5, from == null ? null : Date.valueOf(from));
                updated = ps.executeUpdate();
            }
            if (updated == 0) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, body.grade());
                    ps.setBigDecimal(3, pct);
                    ps.setDate(4, from == null ? null : Date.valueOf(from));
                    ps.setDate(5, to == null ? null : Date.valueOf(to));
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        c.rollback();
                        throw new ConflictResponse("That rate was set meanwhile");
                    }
                    throw e;
                }
            }
            String entry = Audit.entry("RATE_SET", sheet, user,
                    "grade=" + body.grade(), "rate=" + pct.toPlainString());
            if (from != null) {
                entry += " from=" + from;
            }
            if (to != null) {
                entry += " to=" + to;
            }
            Audit.commitAndRecord(c, entry,
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
        }
        ctx.json(new Rate(body.grade(), pct.toPlainString(), from == null ? null : from.toString(),
                to == null ? null : to.toString()));
    }

    /** Body of POST /api/sheets/{id}/rates/preview. */
    public record PreviewRequest(String grade, String pct) {
    }

    /** What POST /api/sheets/{id}/rates/preview answers; {@code diff} with two decimals. */
    public record PreviewResult(int count, String diff) {
    }

    /**
     * POST /api/sheets/{id}/rates/preview — how many OPEN and PENDING claims of people on a grade
     * would show a different due were a candidate rate that grade's rate on every date, and the sum of
     * the differences. Nothing is saved and nothing is audited.
     */
    public static void preview(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        PreviewRequest body = ctx.bodyAsClass(PreviewRequest.class);
        if (body == null || body.grade() == null || !GRADES.contains(body.grade())) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        String text = body.pct() == null ? "" : body.pct().trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("A rate is a percent of 0.00 or more with at most two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            SheetController.today(c, sheet); // refuses an unknown sheet
            Rollup.Preview p = Rollup.preview(c, sheet, body.grade(), pct);
            ctx.json(new PreviewResult(p.count(), p.diff().toPlainString()));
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
