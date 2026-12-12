package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Date;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's rates for each grade: a percent (0.00 or more, up to two decimals), in force from its
 * from-date (or, with none, from the beginning of time) until the grade's next from-date, and
 * through its to-date when it has one (after it, with no later from-date, the grade has no rate).
 * <p>
 * A sheet may name a parent sheet: when a grade has no rate in force on a date on this sheet, the
 * parent's rate for that grade and date is used, then the parent's parent's, up to
 * {@value #LEVELS} levels up ({@link Chain}).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?|\\.\\d{1,2}");

    /** How many levels of parent sheets a rate is looked up through. */
    static final int LEVELS = 3;

    private RateController() {
    }

    /** One rate record of a sheet: {@code from} null from the beginning of time, {@code to} null no end. */
    record Entry(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
    }

    /**
     * The rates a sheet's figures take: its own, then its parent's, its parent's parent's ... up to
     * {@value #LEVELS} levels up. On a date a grade takes the first level's rate in force then.
     */
    static final class Chain {
        private final List<List<Entry>> levels;

        Chain(List<List<Entry>> levels) {
            this.levels = levels;
        }

        /** The grade's rate in force on {@code date}: the sheet's own, else the nearest ancestor's;
         *  null when no level has one. */
        BigDecimal on(String grade, LocalDate date) {
            for (List<Entry> level : levels) {
                Entry best = latest(level, grade, date);
                if (best != null && (best.to() == null || !best.to().isBefore(date))) {
                    return best.pct();
                }
            }
            return null;
        }

        /** Whether the grade has no rate in force on {@code date} because a rate that would apply
         *  then (on some level) ended (its to-date) before it. */
        boolean ended(String grade, LocalDate date) {
            if (on(grade, date) != null) {
                return false;
            }
            for (List<Entry> level : levels) {
                if (latest(level, grade, date) != null) {
                    return true;
                }
            }
            return false;
        }

        /** This chain with {@code pct} the sheet's own rate for {@code grade} on every date. */
        Chain withOwn(String grade, BigDecimal pct) {
            List<Entry> own = new ArrayList<>();
            for (Entry e : levels.get(0)) {
                if (!Objects.equals(e.grade(), grade)) {
                    own.add(e);
                }
            }
            own.add(new Entry(grade, pct, null, null));
            List<List<Entry>> out = new ArrayList<>(levels);
            out.set(0, own);
            return new Chain(out);
        }

        /** The grade's rate on one level with the latest from-date on or before {@code date}; null when none. */
        private static Entry latest(List<Entry> level, String grade, LocalDate date) {
            Entry best = null;
            for (Entry r : level) {
                if (!Objects.equals(r.grade(), grade) || (r.from() != null && r.from().isAfter(date))) {
                    continue;
                }
                if (best == null || (best.from() == null && r.from() != null)
                        || (best.from() != null && r.from() != null && r.from().isAfter(best.from()))) {
                    best = r;
                }
            }
            return best;
        }
    }

    /** The sheet's parent sheet's id; null when it has none (or there is no such sheet). */
    static String parent(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent_id FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's ancestors, nearest first, at most {@code max} of them. */
    static List<String> ancestors(Connection c, String sheet, int max) throws SQLException {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(sheet));
        String at = sheet;
        while (out.size() < max) {
            at = parent(c, at);
            if (at == null || !seen.add(at)) {
                break;
            }
            out.add(at);
        }
        return out;
    }

    /** One sheet's own rate records. */
    static List<Entry> entries(Connection c, String sheet) throws SQLException {
        List<Entry> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date FROM rate WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    out.add(new Entry(rs.getString(1), rs.getBigDecimal(2),
                            from == null ? null : from.toLocalDate(), to == null ? null : to.toLocalDate()));
                }
            }
        }
        return out;
    }

    /** The rates the sheet's figures take: its own, then its ancestors'. */
    static Chain chain(Connection c, String sheet) throws SQLException {
        List<List<Entry>> levels = new ArrayList<>();
        levels.add(entries(c, sheet));
        for (String a : ancestors(c, sheet, LEVELS)) {
            levels.add(entries(c, a));
        }
        return new Chain(levels);
    }

    /**
     * GET /api/sheets/{id}/rates/inherited — the rates of the sheet's ancestors, one list per level,
     * nearest first (at most {@value #LEVELS}); empty when it has no parent.
     */
    public static void inherited(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<List<Rate>> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            for (String a : ancestors(c, sheet, LEVELS)) {
                List<Rate> level = new ArrayList<>();
                for (Entry e : entries(c, a)) {
                    level.add(new Rate(e.grade(), e.pct().setScale(2).toPlainString(),
                            e.from() == null ? null : e.from().toString(), e.to() == null ? null : e.to().toString()));
                }
                out.add(level);
            }
        }
        ctx.json(out);
    }

    public record RateInput(String grade, String pct, String from, String to) {
    }

    /**
     * A rate as sent to the screen; {@code pct} is a string with two decimals, {@code from} its
     * from-date (yyyy-mm-dd), or null when it applies from the beginning of time; {@code to} its
     * to-date (the last day it applies), or null when it has no end.
     */
    public record Rate(String grade, String pct, String from, String to) {
    }

    /** GET /api/sheets/{id}/rates — the rates set on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Rate> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, pct, from_date, to_date FROM rate WHERE sheet_id = ?"
                                + " ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        ctx.json(out);
    }

    /**
     * POST /api/sheets/{id}/rates — sets the rate for a grade from a from-date (blank: from the
     * beginning of time) through an optional to-date (not before the from-date), replacing the rate the grade already has for that from-date.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        RateInput body = ctx.bodyAsClass(RateInput.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        String raw = body == null || body.pct() == null ? "" : body.pct().trim();
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("The rate must be a percent of 0.00 or more, with up to two decimals");
        }
        LocalDate from;
        try {
            from = rawFrom.isEmpty() ? null : LocalDate.parse(rawFrom);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The from-date must be yyyy-mm-dd");
        }
        LocalDate to;
        try {
            to = rawTo.isEmpty() ? null : LocalDate.parse(rawTo);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The to-date must be yyyy-mm-dd");
        }
        if (to != null && from != null && to.isBefore(from)) {
            throw new BadRequestResponse("The to-date cannot be before the from-date");
        }
        BigDecimal pct = new BigDecimal(raw).setScale(2);
        Rate saved = Database.transaction(c -> {
            // Locks the sheet's row (404 when there is none), so two sets of the same rate at once
            // cannot both insert.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from == null ? null : Date.valueOf(from));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setBigDecimal(3, pct);
                ps.setDate(4, from == null ? null : Date.valueOf(from));
                ps.setDate(5, to == null ? null : Date.valueOf(to));
                ps.executeUpdate();
            }
            Rate r = new Rate(grade, pct.toPlainString(), from == null ? null : from.toString(),
                    to == null ? null : to.toString());
            List<String> fields = new ArrayList<>(List.of("grade=" + r.grade(), "rate=" + r.pct()));
            if (r.from() != null) {
                fields.add("from=" + r.from());
            }
            if (r.to() != null) {
                fields.add("to=" + r.to());
            }
            Audit.change("RATE_SET", sheet, by, fields.toArray(String[]::new));
            before.audit(c, by);
            return r;
        });
        ctx.json(saved);
    }

    /**
     * GET /api/sheets/{id}/rates/preview?grade=&pct= — how many OPEN and PENDING claims of people on
     * the grade (on the claim's date) would show a different due were the percent the grade's rate on
     * every date, and the sum of the differences. Saves nothing and audits nothing.
     */
    public static void preview(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String grade = ctx.queryParam("grade") == null ? "" : ctx.queryParam("grade").trim();
        String raw = ctx.queryParam("pct") == null ? "" : ctx.queryParam("pct").trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("The rate must be a percent of 0.00 or more, with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(raw).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(Rollup.preview(c, sheet, grade, pct));
        }
    }
}
