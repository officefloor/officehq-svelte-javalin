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
 * setting a rate for a grade and from-date that already exist keeps the value it replaces as an older
 * version and adds a new one, which is in force; {@code version} is the rate's version count. A rate may also carry
 * a to-date: it applies through that date (a to-date before the from-date is refused).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal MAX = new BigDecimal("100");

    private RateController() {
    }

    record Rate(String grade, String from, String pct, String to, int version) { // from: null when it applies from the start; to: null with no end
    }

    /** GET /api/sheets/{id}/rates — every rate set on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT grade, from_date, pct, to_date, version FROM rate WHERE sheet_id = ? ORDER BY grade, from_key")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date from = rs.getDate(2);
                    rates.add(new Rate(rs.getString(1), from == null ? null : from.toLocalDate().toString(),
                            rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4) == null ? null : rs.getDate(4).toLocalDate().toString(), rs.getInt(5)));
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

    /** A rate as typed, once it has passed the rate form's rules. */
    private record Input(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
    }

    /** Check a rate as the rate form does: a refused one throws {@link BadRequestResponse}. */
    private static Input parse(Object rawGrade, Object rawPct, Object rawFrom, Object rawTo) {
        String grade = rawGrade == null ? "" : rawGrade.toString().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        String text = rawPct == null ? "" : rawPct.toString().trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        if (pct.compareTo(MAX) > 0) {
            throw new BadRequestResponse("rate must be 100.00 or less");
        }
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
        return new Input(grade, pct, from, to);
    }

    /**
     * Set one rate inside a change's transaction, replacing the grade's rate for the same from-date:
     * its RATE_SET line and the rollup lines it moves are added to {@code lines}.
     */
    private static Rate apply(Connection c, String sheet, String user, Input in, List<String> lines) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist
        java.sql.Date fromDate = in.from() == null ? null : java.sql.Date.valueOf(in.from());
        java.sql.Date toDate = in.to() == null ? null : java.sql.Date.valueOf(in.to());
        // Add a new version of the grade's rate for this from-date; the one it replaces is kept in rate_version.
        int version = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setString(2, in.grade());
            ps.setDate(3, fromDate);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    version = rs.getInt(1);
                }
            }
        }
        if (version > 0) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE rate SET pct = ?, to_date = ?, version = ? WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setBigDecimal(1, in.pct());
                ps.setDate(2, toDate);
                ps.setInt(3, version + 1);
                ps.setString(4, sheet);
                ps.setString(5, in.grade());
                ps.setDate(6, fromDate);
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate (sheet_id, grade, from_date, pct, to_date, version) VALUES (?, ?, ?, ?, ?, 1)")) {
                ps.setString(1, sheet);
                ps.setString(2, in.grade());
                ps.setDate(3, fromDate);
                ps.setBigDecimal(4, in.pct());
                ps.setDate(5, toDate);
                ps.executeUpdate();
            }
        }
        version++;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, in.grade());
            ps.setDate(3, fromDate);
            ps.setInt(4, version);
            ps.setBigDecimal(5, in.pct());
            ps.setDate(6, toDate);
            ps.executeUpdate();
        }
        History.rate(c, sheet, in.grade(), fromDate, in.pct(), toDate);
        String shown = in.pct().toPlainString();
        String line = Audit.change("RATE_SET", sheet, user, "grade=" + in.grade(), "rate=" + shown);
        if (in.from() != null) {
            line += " from=" + in.from();
        }
        if (in.to() != null) {
            line += " to=" + in.to();
        }
        lines.addAll(Rollup.withLines(line, c, sheet, user, before));
        return new Rate(in.grade(), in.from() == null ? null : in.from().toString(), shown,
                in.to() == null ? null : in.to().toString(), version);
    }

    /** POST /api/sheets/{id}/rates {grade, pct, from, to} — set a grade's rate from a date (or from the start), through a date (or with no end). */
    public static void set(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Input in = parse(body.get("grade"), body.get("pct"), body.get("from"), body.get("to"));
        Rate rate = Database.transaction(c -> {
            List<String> lines = new ArrayList<>();
            Rate saved = apply(c, sheet, user, in, lines);
            Audit.recordAndCommit(c, lines);
            return saved;
        });
        ctx.json(rate);
    }

    /** What a rate import answers: how many rates were set, and those rates as stored. */
    record Imported(int set, List<Rate> rates) {
    }

    /**
     * POST /api/sheets/{id}/rates/import {text} — lines of grade,rate,from,to (the last two may be
     * absent or blank; blank lines are skipped). Every line is checked with the rate form's rules
     * first: if any fails nothing is set; otherwise each is set in order exactly as the form sets it.
     */
    public static void importRates(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawText = body.get("text");
        String text = rawText == null ? "" : rawText.toString();
        List<Input> inputs = new ArrayList<>();
        int number = 0;
        for (String raw : text.split("\\r?\\n", -1)) {
            number++;
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("line " + number + ": type grade,rate,from,to");
            }
            try {
                inputs.add(parse(f[0], f[1], f.length > 2 ? f[2] : null, f.length > 3 ? f[3] : null));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("line " + number + ": " + e.getMessage());
            }
        }
        if (inputs.isEmpty()) {
            throw new BadRequestResponse("paste at least one rate");
        }
        List<Rate> rates = Database.transaction(c -> {
            List<String> lines = new ArrayList<>();
            List<Rate> saved = new ArrayList<>();
            for (Input in : inputs) {
                saved.add(apply(c, sheet, user, in, lines));
            }
            Audit.recordAndCommit(c, lines);
            return saved;
        });
        ctx.json(new Imported(rates.size(), rates));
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
