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
 * The rate for each grade on a sheet: a percent of 0.00 or more (up to eight whole digits) with up to two decimals,
 * travelling as a string with two decimals. A rate may carry a from-date (yyyy-mm-dd); one without
 * applies from the beginning of time. A grade may have several rates with different from-dates;
 * setting a rate for a grade and from-date that already exist keeps the value it replaces as an older
 * version and adds a new one, which is in force; {@code version} is the rate's version count. A rate may also carry
 * a to-date: it applies through that date (a to-date before the from-date is refused).
 */
public final class RateController {

    /** A grade as typed: one to three capital letters; whether it is one of the sheet's is checked in the change. */
    private static final java.util.regex.Pattern GRADE = java.util.regex.Pattern.compile("[A-Z]{1,3}");
    private static final Pattern PCT = Pattern.compile("\\d{1,8}(\\.\\d{1,2})?");

    private RateController() {
    }

    /**
     * A rate as stored: {@code after} is the number a forward-only version took when it was saved (V86),
     * null when it applies to every claim; {@code older} are the versions it replaced, oldest first (a
     * claim added before a forward-only version goes by the version that applied to it).
     */
    record Rate(String grade, String from, String pct, String to, int version, Long after, List<Version> older) { // from: null when it applies from the start; to: null with no end
    }

    /** An older version of a rate. */
    record Version(int version, String pct, String to, Long after) {
    }

    /** Every rate set on a sheet, by grade and from-date, each with its older versions. */
    static List<Rate> stored(Connection c, String sheet) throws SQLException {
        Map<String, List<Version>> older = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT v.grade, v.from_date, v.version, v.pct, v.to_date, v.forward_seq FROM rate_version v "
                        + "JOIN rate r ON r.sheet_id = v.sheet_id AND r.grade = v.grade "
                        + "AND r.from_date IS NOT DISTINCT FROM v.from_date AND v.version < r.version "
                        + "WHERE v.sheet_id = ? ORDER BY v.version")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long after = rs.getLong(6);
                    older.computeIfAbsent(rs.getString(1).trim() + "|" + date(rs.getDate(2)), k -> new ArrayList<>())
                            .add(new Version(rs.getInt(3), rs.getBigDecimal(4).setScale(2).toPlainString(), date(rs.getDate(5)),
                                    rs.wasNull() ? null : after));
                }
            }
        }
        List<Rate> rates = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, from_date, pct, to_date, version, forward_seq FROM rate WHERE sheet_id = ? ORDER BY grade, from_key")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long after = rs.getLong(6);
                    String grade = rs.getString(1).trim();
                    String from = date(rs.getDate(2));
                    rates.add(new Rate(grade, from, rs.getBigDecimal(3).setScale(2).toPlainString(), date(rs.getDate(4)),
                            rs.getInt(5), rs.wasNull() ? null : after, older.getOrDefault(grade + "|" + from, List.of())));
                }
            }
        }
        return rates;
    }

    private static String date(java.sql.Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    /** GET /api/sheets/{id}/rates — every rate set on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(stored(c, sheet));
        }
    }

    /** A rate set on an ancestor of the sheet: {@code level} 1 for the parent, 2 for its parent, 3 above that. */
    record Inherited(String grade, String from, String pct, String to, int level, Long after, List<Version> older) {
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
            for (String ancestor : Rates.chain(c, sheet)) {
                for (Rate r : stored(c, ancestor)) {
                    rates.add(new Inherited(r.grade(), r.from(), r.pct(), r.to(), level, r.after(), r.older()));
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
        if (!GRADE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        String text = rawPct == null ? "" : rawPct.toString().trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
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
        if (!GradeController.known(c, sheet, in.grade())) {
            throw new BadRequestResponse("grade " + in.grade() + " is not one of the sheet's grades");
        }
        java.sql.Date fromDate = in.from() == null ? null : java.sql.Date.valueOf(in.from());
        java.sql.Date toDate = in.to() == null ? null : java.sql.Date.valueOf(in.to());
        // A rate from the sheet's today or later is forward-only (V86): it takes the next number, and applies
        // only to claims added after it (with a greater one).
        Long after = null;
        if (in.from() != null && !in.from().isBefore(SheetController.today(c, sheet))) {
            try (PreparedStatement ps = c.prepareStatement("SELECT NEXT VALUE FOR change_seq");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                after = rs.getLong(1);
            }
        }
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
                    "UPDATE rate SET pct = ?, to_date = ?, version = ?, forward_seq = ? WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setBigDecimal(1, in.pct());
                ps.setDate(2, toDate);
                ps.setInt(3, version + 1);
                ps.setObject(4, after);
                ps.setString(5, sheet);
                ps.setString(6, in.grade());
                ps.setDate(7, fromDate);
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate (sheet_id, grade, from_date, pct, to_date, version, forward_seq) VALUES (?, ?, ?, ?, ?, 1, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, in.grade());
                ps.setDate(3, fromDate);
                ps.setBigDecimal(4, in.pct());
                ps.setDate(5, toDate);
                ps.setObject(6, after);
                ps.executeUpdate();
            }
        }
        version++;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, forward_seq) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, in.grade());
            ps.setDate(3, fromDate);
            ps.setInt(4, version);
            ps.setBigDecimal(5, in.pct());
            ps.setDate(6, toDate);
            ps.setObject(7, after);
            ps.executeUpdate();
        }
        History.rate(c, sheet, in.grade(), fromDate, in.pct(), toDate, after);
        String shown = in.pct().toPlainString();
        String line = Audit.change("RATE_SET", sheet, user, "grade=" + in.grade(), "rate=" + shown);
        if (in.from() != null) {
            line += " from=" + in.from();
        }
        if (in.to() != null) {
            line += " to=" + in.to();
        }
        lines.addAll(Rollup.withLines(line, c, sheet, user, before));
        String from = in.from() == null ? null : in.from().toString();
        for (Rate r : stored(c, sheet)) {
            if (r.grade().equals(in.grade()) && java.util.Objects.equals(r.from(), from)) {
                return r;
            }
        }
        throw new IllegalStateException("rate not stored");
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

    /** What a withdrawal answers: the version in force again, or null when the rate is gone. */
    record Withdrawn(Rate rate) {
    }

    /**
     * POST /api/sheets/{id}/rates/withdraw {grade, from} — a steward withdraws the newest version of a
     * grade's rate from a date (blank: from the start): the version before it, when there is one, is in
     * force again; with none the rate is gone. Writes RATE_WITHDRAWN grade=&lt;grade&gt; (from=&lt;date&gt;
     * when one) and the rollup lines it moves. Anyone but a steward is refused (403), a rate that is not
     * set (404); a refusal writes nothing.
     */
    public static void withdraw(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawGrade = body.get("grade");
        String grade = rawGrade == null ? "" : rawGrade.toString().trim();
        if (!GRADE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        Object rawFrom = body.get("from");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        LocalDate from;
        try {
            from = fromText.isEmpty() ? null : LocalDate.parse(fromText);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("from must be a date (yyyy-mm-dd)");
        }
        java.sql.Date fromDate = from == null ? null : java.sql.Date.valueOf(from);
        Rate rate = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new io.javalin.http.ForbiddenResponse("only a steward may withdraw a rate");
            }
            int version = 0;
            BigDecimal pct = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version, pct FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, fromDate);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        version = rs.getInt(1);
                        pct = rs.getBigDecimal(2);
                    }
                }
            }
            if (version == 0) {
                throw new io.javalin.http.NotFoundResponse("no rate for grade " + grade + (from == null ? "" : " from " + from));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? AND version >= ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, fromDate);
                ps.setInt(4, version);
                ps.executeUpdate();
            }
            boolean restored = false;
            if (version > 1) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE rate r SET (pct, to_date, version, forward_seq) = (SELECT v.pct, v.to_date, v.version, v.forward_seq "
                                + "FROM rate_version v WHERE v.sheet_id = r.sheet_id AND v.grade = r.grade "
                                + "AND v.from_date IS NOT DISTINCT FROM r.from_date AND v.version = ?) "
                                + "WHERE r.sheet_id = ? AND r.grade = ? AND r.from_date IS NOT DISTINCT FROM ? AND EXISTS (SELECT 1 "
                                + "FROM rate_version v WHERE v.sheet_id = r.sheet_id AND v.grade = r.grade "
                                + "AND v.from_date IS NOT DISTINCT FROM r.from_date AND v.version = ?)")) {
                    ps.setInt(1, version - 1);
                    ps.setString(2, sheet);
                    ps.setString(3, grade);
                    ps.setDate(4, fromDate);
                    ps.setInt(5, version - 1);
                    restored = ps.executeUpdate() > 0;
                }
            }
            if (!restored) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setDate(3, fromDate);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setDate(3, fromDate);
                    ps.executeUpdate();
                }
            }
            History.rateWithdrawn(c, sheet, grade, fromDate, pct);
            String line = Audit.change("RATE_WITHDRAWN", sheet, user, "grade=" + grade);
            if (from != null) {
                line += " from=" + from;
            }
            Audit.recordAndCommit(c, Rollup.withLines(line, c, sheet, user, before));
            String key = from == null ? null : from.toString();
            for (Rate r : stored(c, sheet)) {
                if (r.grade().equals(grade) && java.util.Objects.equals(r.from(), key)) {
                    return r;
                }
            }
            return null;
        });
        ctx.json(new Withdrawn(rate));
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
        if (!GRADE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        String rawPct = ctx.queryParam("pct");
        String text = rawPct == null ? "" : rawPct.trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        try (Connection c = Database.read(ctx, sheet)) {
            if (!GradeController.known(c, sheet, grade)) {
                throw new BadRequestResponse("grade " + grade + " is not one of the sheet's grades");
            }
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
