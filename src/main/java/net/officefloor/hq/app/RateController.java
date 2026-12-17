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
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rate for each grade on a sheet: a percent from 0.00 to 100.00 with up to two decimals,
 * travelling as a string with two decimals. A rate may carry a from-date (yyyy-mm-dd); one without
 * applies from the beginning of time. A grade may have several rates with different from-dates;
 * setting a rate for a grade and from-date that already exist replaces that rate. A rate may also carry
 * a to-date: it applies through that date (a to-date before the from-date is refused).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal MAX = new BigDecimal("100");

    private RateController() {
    }

    record Rate(String grade, String from, String pct, String to) { // from: null when it applies from the start; to: null with no end
    }

    /** GET /api/sheets/{id}/rates — every rate set on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT grade, from_date, pct, to_date FROM rate WHERE sheet_id = ? ORDER BY grade, from_key")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date from = rs.getDate(2);
                    rates.add(new Rate(rs.getString(1), from == null ? null : from.toLocalDate().toString(),
                            rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4) == null ? null : rs.getDate(4).toLocalDate().toString()));
                }
            }
        }
        ctx.json(rates);
    }

    /** A rate set on an ancestor of the sheet: {@code level} 1 for the parent, 2 for its parent, 3 above that. */
    record Inherited(String grade, String from, String pct, String to, int level) {
    }

    /**
     * GET /api/sheets/{id}/rates/inherited — every rate set on the sheet's ancestors (up to
     * {@link Rates#LEVELS} levels up), each with its level: a grade with no rate in force on a date on
     * the sheet goes by the nearest one's in force on it.
     */
    public static void inherited(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Inherited> rates = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet)) {
            int level = 1;
            for (String ancestor : Rates.ancestors(c, sheet, Rates.LEVELS)) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, from_date, pct, to_date FROM rate WHERE sheet_id = ? ORDER BY grade, from_key")) {
                    ps.setString(1, ancestor);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            java.sql.Date from = rs.getDate(2);
                            java.sql.Date to = rs.getDate(4);
                            rates.add(new Inherited(rs.getString(1), from == null ? null : from.toLocalDate().toString(),
                                    rs.getBigDecimal(3).setScale(2).toPlainString(), to == null ? null : to.toLocalDate().toString(), level));
                        }
                    }
                }
                level++;
            }
        }
        ctx.json(rates);
    }

    /** POST /api/sheets/{id}/rates {grade, pct, from, to} — set a grade's rate from a date (or from the start), through a date (or with no end). */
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
        Object rawFrom = body.get("from");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        LocalDate from;
        if (fromText.isEmpty()) {
            from = null;
        } else {
            try {
                from = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("from must be a date (yyyy-mm-dd)");
            }
        }
        Object rawTo = body.get("to");
        String toText = rawTo == null ? "" : rawTo.toString().trim();
        LocalDate to;
        if (toText.isEmpty()) {
            to = null;
        } else {
            try {
                to = LocalDate.parse(toText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("to must be a date (yyyy-mm-dd)");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("to must not be before from");
            }
        }
        Rate rate = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist
            java.sql.Date fromDate = from == null ? null : java.sql.Date.valueOf(from);
            java.sql.Date toDate = to == null ? null : java.sql.Date.valueOf(to);
            // Replace the grade's rate for this from-date, or add one when there is none.
            int replaced;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE rate SET pct = ?, to_date = ? WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setBigDecimal(1, pct);
                ps.setDate(2, toDate);
                ps.setString(3, sheet);
                ps.setString(4, grade);
                ps.setDate(5, fromDate);
                replaced = ps.executeUpdate();
            }
            if (replaced == 0) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, from_date, pct, to_date) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setDate(3, fromDate);
                    ps.setBigDecimal(4, pct);
                    ps.setDate(5, toDate);
                    ps.executeUpdate();
                }
            }
            History.rate(c, sheet, grade, fromDate, pct, toDate);
            String shown = pct.toPlainString();
            String line = Audit.change("RATE_SET", sheet, user, "grade=" + grade, "rate=" + shown);
            if (from != null) {
                line += " from=" + from;
            }
            if (to != null) {
                line += " to=" + to;
            }
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            return new Rate(grade, from == null ? null : from.toString(), shown, to == null ? null : to.toString());
        });
        ctx.json(rate);
    }

    /** GET /api/sheets/{id}/rates/preview?grade=&pct= — what a candidate rate would change; saves nothing. */
    public static void preview(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        String rawGrade = ctx.queryParam("grade");
        String grade = rawGrade == null ? "" : rawGrade.trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        String rawPct = ctx.queryParam("pct");
        String text = rawPct == null ? "" : rawPct.trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        if (pct.compareTo(MAX) > 0) {
            throw new BadRequestResponse("rate must be 100.00 or less");
        }
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(Rollup.preview(c, sheet, grade, pct));
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
