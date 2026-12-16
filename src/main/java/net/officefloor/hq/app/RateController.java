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
 * The sheet's rates: per grade, a percent with two decimals, each from a from-date (or from the
 * beginning of time when it has none). A claim uses the rate whose from-date is the latest one on or
 * before the claim's date. A rate may also carry a to-date and applies through it; a claim dated after
 * the to-date of the rate that would apply to it has no rate (n/a).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");

    private RateController() {
    }

    /**
     * POST /api/sheets/{id}/rates with body {"grade", "pct", "from"}: sets a grade's rate from a
     * from-date (blank: from the beginning of time), replacing the rate the grade already has for
     * that from-date. Returns all rates.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        RateRequest req = ctx.bodyAsClass(RateRequest.class);
        if (req == null || req.grade() == null || !GRADES.contains(req.grade())) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        String text = req.pct() == null ? "" : req.pct().trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent 0.00 or more with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        LocalDate from = req.from() == null || req.from().isBlank() ? null : SheetController.parseDate(req.from());
        LocalDate to = req.to() == null || req.to().isBlank() ? null : SheetController.parseDate(req.to());
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("the to-date must not be before the from-date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            // Lock the sheet's row so two sets of the same grade and from-date cannot both insert.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, req.grade());
                ps.setDate(3, from == null ? null : Date.valueOf(from));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, req.grade());
                ps.setBigDecimal(3, pct);
                ps.setDate(4, from == null ? null : Date.valueOf(from));
                ps.setDate(5, to == null ? null : Date.valueOf(to));
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of("grade", req.grade(), "rate", pct.toPlainString()));
            if (from != null) {
                fields.add("from");
                fields.add(from.toString());
            }
            if (to != null) {
                fields.add("to");
                fields.add(to.toString());
            }
            Audit.commit(c, sheet, user, before, Audit.line("RATE_SET", sheet, user, fields.toArray(String[]::new)));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * The sheet's rates, by grade and then from-date (no from-date first), each percent with two
     * decimals.
     */
    public static List<Rate> bySheet(Connection c, String sheet) throws SQLException {
        List<Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, from_date, pct, to_date FROM rate WHERE sheet_id = ? ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(2);
                    Date to = rs.getDate(4);
                    out.add(new Rate(rs.getString(1), from == null ? null : from.toLocalDate().toString(),
                            rs.getBigDecimal(3).setScale(2).toPlainString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /**
     * The percent of the person's grade in force on {@code date} (their grade whose from-date is the
     * latest on or before it) in force on that date: the rate whose from-date is the
     * latest on or before it (a rate with no from-date applies from the beginning of time); null
     * when none applies, or when that rate's to-date is before {@code date}. When the sheet has no
     * rate in force for the grade on that date, its parent's is used, then the parent's parent, up
     * to three levels up.
     */
    public static BigDecimal inForce(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        String grade = gradeOn(c, sheet, personId, date);
        if (grade == null) {
            return null;
        }
        BigDecimal own = ofSheet(c, sheet, grade, date);
        if (own != null) {
            return own;
        }
        for (String ancestor : ancestors(c, sheet)) {
            BigDecimal pct = ofSheet(c, ancestor, grade, date);
            if (pct != null) {
                return pct;
            }
        }
        return null;
    }

    /** How many levels up a sheet's parents are looked to for a rate. */
    static final int ANCESTOR_LEVELS = 3;

    /**
     * The sheet's parent, the parent's parent, and so on, up to {@link #ANCESTOR_LEVELS} levels up.
     */
    static List<String> ancestors(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        String at = SettingsController.parent(c, sheet);
        while (at != null && out.size() < ANCESTOR_LEVELS && !at.equals(sheet) && !out.contains(at)) {
            out.add(at);
            at = SettingsController.parent(c, at);
        }
        return out;
    }

    /** The rates of each ancestor sheet (see {@link #ancestors}), nearest first. */
    static List<List<Rate>> ancestorRates(Connection c, String sheet) throws SQLException {
        List<List<Rate>> out = new ArrayList<>();
        for (String ancestor : ancestors(c, sheet)) {
            out.add(bySheet(c, ancestor));
        }
        return out;
    }

    /**
     * The grade's percent in force on {@code date} on the sheet itself: the rate whose from-date is
     * the latest on or before it; null when none applies, or when that rate's to-date is before it.
     */
    private static BigDecimal ofSheet(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.pct, r.to_date FROM rate r WHERE r.sheet_id = ? AND r.grade = ?"
                        + " AND (r.from_date IS NULL OR r.from_date <= ?)"
                        + " ORDER BY r.from_date DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Date to = rs.getDate(2);
                return to != null && to.toLocalDate().isBefore(date) ? null : rs.getBigDecimal(1);
            }
        }
    }

    /**
     * GET /api/sheets/{id}/rates/preview?grade=&pct=: how many OPEN and PENDING claims of people on
     * the grade (the grade in force on the claim's date) would show a different due if {@code pct}
     * applied to the grade on every date, and the sum of the differences (new due minus current due;
     * a due of n/a counts as 0.00). A claim bound by a statement does not change. Saves nothing.
     */
    public static void preview(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        String grade = ctx.queryParam("grade");
        if (grade == null || !GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        String text = ctx.queryParam("pct") == null ? "" : ctx.queryParam("pct").trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent 0.00 or more with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            int count = 0;
            BigDecimal diff = BigDecimal.ZERO.setScale(2);
            for (List<ClaimController.Claim> claims : ClaimController.bySheet(c, sheet).values()) {
                for (ClaimController.Claim claim : claims) {
                    if (!ClaimController.isOpen(claim)) {
                        continue;
                    }
                    LocalDate date = LocalDate.parse(claim.date());
                    if (!grade.equals(gradeOn(c, sheet, claim.personId(), date))) {
                        continue;
                    }
                    BigDecimal now = ClaimController.dueNow(c, sheet, claim);
                    BigDecimal then = ClaimController.liveDueAtRate(c, sheet, claim, pct);
                    if (now == null && then == null || now != null && then != null && now.compareTo(then) == 0) {
                        continue;
                    }
                    count++;
                    diff = diff.add(then == null ? BigDecimal.ZERO : then).subtract(now == null ? BigDecimal.ZERO : now);
                }
            }
            ctx.json(new Preview(count, diff.setScale(2).toPlainString()));
        }
    }

    /** A person's grade in force on {@code date} (the one whose from-date is the latest on or before it); null when none. */
    static String gradeOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.grade FROM person_grade g WHERE g.sheet_id = ? AND g.person_id = ?"
                        + " AND (g.from_date IS NULL OR g.from_date <= ?)"
                        + " ORDER BY g.from_date DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** A rate preview: how many claims would change, and by how much in total. */
    public record Preview(int count, String diff) {
    }

    /** A grade's rate from a from-date (null: from the beginning of time) through a to-date (null: no end). */
    public record Rate(String grade, String from, String pct, String to) {
    }

    /** Body of a rate change; {@code from} and {@code to} are yyyy-MM-dd, or blank for none. */
    public record RateRequest(String grade, String pct, String from, String to) {
    }
}
