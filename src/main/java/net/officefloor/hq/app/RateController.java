package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The sheet's rates: per grade, a percent with two decimals, each from a from-date (or from the
 * beginning of time when it has none). A claim uses the rate whose from-date is the latest one on or
 * before the claim's date. A rate may also carry a to-date and applies through it; a claim dated after
 * the to-date of the rate that would apply to it has no rate (n/a). A rate saved with a from-date on or
 * after the sheet's today is forward-only: only claims added after it was saved use it; the claims
 * already there keep the rates that applied to them.
 */
public final class RateController {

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
        Checked rate = check(sheet, req);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            String entry = write(c, sheet, user, rate);
            Audit.commit(c, sheet, user, before, entry);
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/rates/import with body {"text"}: lines of {@code grade,rate,from,to}
     * (from and to may be absent or blank; blank lines are skipped). Every line is checked first
     * with the rate form's rules; if any fails nothing is set. Otherwise each line is set in order
     * as the form sets it, written as RATE_SET. Returns {set, rates}.
     */
    public static void importRates(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        ImportRequest req = ctx.bodyAsClass(ImportRequest.class);
        String text = req == null || req.text() == null ? "" : req.text();
        List<Checked> lines = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",", -1);
            if (parts.length < 2 || parts.length > 4) {
                throw new BadRequestResponse("each line is grade,rate,from,to");
            }
            lines.add(check(sheet, new RateRequest(parts[0].strip(), parts[1],
                    parts.length > 2 ? parts[2].strip() : null, parts.length > 3 ? parts[3].strip() : null)));
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            List<Rollup.Snapshot> before = new ArrayList<>();
            List<String> entries = new ArrayList<>();
            for (Checked rate : lines) {
                before.add(Rollup.take(c, sheet));
                entries.add(write(c, sheet, user, rate));
            }
            Audit.commitSteps(c, sheet, user, before, entries);
            ctx.json(new Imported(lines.size(), bySheet(c, sheet)));
        }
    }

    /**
     * POST /api/sheets/{id}/rates/withdraw with body {"grade", "from"}: a steward withdraws the newest
     * version of a grade's rate for a from-date (blank: from the beginning of time). The version
     * before it, when there is one, applies again; with none the rate is gone. Refused (403) for
     * anyone but a steward, (404) when the grade has no rate for that from-date. Writes
     * RATE_WITHDRAWN. Returns all rates.
     */
    public static void withdraw(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        WithdrawRequest req = ctx.bodyAsClass(WithdrawRequest.class);
        if (req == null || req.grade() == null || req.grade().isBlank()) {
            throw new BadRequestResponse("choose a rate to withdraw");
        }
        String grade = req.grade().trim();
        LocalDate fromDate = req.from() == null || req.from().isBlank() ? null : SheetController.parseDate(req.from().trim());
        Date from = fromDate == null ? null : Date.valueOf(fromDate);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can withdraw a rate");
            }
            boolean exists;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from);
                try (ResultSet rs = ps.executeQuery()) {
                    exists = rs.next();
                }
            }
            if (!exists) {
                c.rollback();
                throw new NotFoundResponse("the grade has no rate for that from-date");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version, pct, to_date, forward_after FROM rate_version WHERE sheet_id = ? AND grade = ? "
                            + "AND from_date IS NOT DISTINCT FROM ? ORDER BY version DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        int version = rs.getInt(1);
                        try (PreparedStatement ins = c.prepareStatement(
                                "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, forward_after) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                            ins.setString(1, sheet);
                            ins.setString(2, grade);
                            ins.setBigDecimal(3, rs.getBigDecimal(2));
                            ins.setDate(4, from);
                            ins.setDate(5, rs.getDate(3));
                            ins.setInt(6, version);
                            ins.setObject(7, rs.getObject(4), java.sql.Types.BIGINT);
                            ins.executeUpdate();
                        }
                        try (PreparedStatement del = c.prepareStatement(
                                "DELETE FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? AND version = ?")) {
                            del.setString(1, sheet);
                            del.setString(2, grade);
                            del.setDate(3, from);
                            del.setInt(4, version);
                            del.executeUpdate();
                        }
                    }
                }
            }
            List<String> fields = new ArrayList<>(List.of("grade", grade));
            if (fromDate != null) {
                fields.add("from");
                fields.add(fromDate.toString());
            }
            Audit.commit(c, sheet, user, before, Audit.line("RATE_WITHDRAWN", sheet, user, fields.toArray(String[]::new)));
            ctx.json(bySheet(c, sheet));
        }
    }

    /** Body of a rate withdrawal; {@code from} is yyyy-MM-dd, or blank for the rate from the beginning of time. */
    public record WithdrawRequest(String grade, String from) {
    }

    /** A rate change that passed the form's rules. */
    private record Checked(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
    }

    /** Checks a rate change with the rate form's rules; refuses it with a 400 when it fails one. */
    private static Checked check(String sheet, RateRequest req) throws SQLException {
        if (req == null || !GradeController.isGrade(sheet, req.grade())) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        String text = req.pct() == null ? "" : req.pct().trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent 0.00 or more with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        LocalDate from = req.from() == null || req.from().isBlank() ? null : SheetController.parseDate(req.from().trim());
        LocalDate to = req.to() == null || req.to().isBlank() ? null : SheetController.parseDate(req.to().trim());
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("the to-date must not be before the from-date");
        }
        return new Checked(req.grade(), pct, from, to);
    }

    /** Checks the sheet was loaded (404 otherwise) and locks its row so two sets cannot both insert. */
    private static void lockSheet(Connection c, String sheet) throws SQLException {
        SheetController.today(c, sheet); // 404 when the sheet was never loaded
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
    }

    /**
     * Sets a grade's rate from its from-date, keeping the one the grade already has for that
     * from-date as an older version (the new one is the newest, in force); returns its RATE_SET record (not yet written).
     */
    private static String write(Connection c, String sheet, String user, Checked rate) throws SQLException {
        Date from = rate.from() == null ? null : Date.valueOf(rate.from());
        int version = 1;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version, pct, to_date, forward_after FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setDate(3, from);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int old = rs.getInt(1);
                    try (PreparedStatement keep = c.prepareStatement(
                            "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, forward_after) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                        keep.setString(1, sheet);
                        keep.setString(2, rate.grade());
                        keep.setDate(3, from);
                        keep.setInt(4, old);
                        keep.setBigDecimal(5, rs.getBigDecimal(2));
                        keep.setDate(6, rs.getDate(3));
                        keep.setObject(7, rs.getObject(4), java.sql.Types.BIGINT);
                        keep.executeUpdate();
                    }
                    version = Math.max(version, old + 1);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setDate(3, from);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, forward_after) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setBigDecimal(3, rate.pct());
            ps.setDate(4, from);
            ps.setDate(5, rate.to() == null ? null : Date.valueOf(rate.to()));
            ps.setInt(6, version);
            ps.setObject(7, forwardAfter(c, sheet, rate.from()), java.sql.Types.BIGINT);
            ps.executeUpdate();
        }
        List<String> fields = new ArrayList<>(List.of("grade", rate.grade(), "rate", rate.pct().toPlainString()));
        if (rate.from() != null) {
            fields.add("from");
            fields.add(rate.from().toString());
        }
        if (rate.to() != null) {
            fields.add("to");
            fields.add(rate.to().toString());
        }
        return Audit.line("RATE_SET", sheet, user, fields.toArray(String[]::new));
    }

    /**
     * The watermark of a rate saved now from {@code from}: when the from-date is on or after the
     * sheet's today the rate is forward-only, and this is the highest added_seq of any claim (it
     * applies only to claims added after it); null otherwise (it applies to every claim).
     */
    private static Long forwardAfter(Connection c, String sheet, LocalDate from) throws SQLException {
        if (from == null || from.isBefore(SheetController.today(c, sheet))) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(added_seq), 0) FROM claim");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /**
     * The sheet's rates, by grade and then from-date (no from-date first), each percent with two
     * decimals.
     */
    public static List<Rate> bySheet(Connection c, String sheet) throws SQLException {
        List<Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, from_date, pct, to_date, version, forward_after FROM rate WHERE sheet_id = ? ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(2);
                    Date to = rs.getDate(4);
                    out.add(new Rate(rs.getString(1), from == null ? null : from.toLocalDate().toString(),
                            rs.getBigDecimal(3).setScale(2).toPlainString(),
                            to == null ? null : to.toLocalDate().toString(), rs.getInt(5),
                            (Long) rs.getObject(6)));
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
     * to three levels up; then, for a sheet that was cloned, the rate of the sheet it was cloned from,
     * looked for the same way (see {@link #rateSources}).
     */
    public static BigDecimal inForce(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        return inForce(c, sheet, personId, date, null);
    }

    /**
     * The percent that applies on {@code date} to a claim added at {@code added} (its added_seq): as
     * {@link #inForce(Connection, String, long, LocalDate)}, but leaving out forward-only rates saved
     * after the claim was added.
     */
    public static BigDecimal forClaim(Connection c, String sheet, long personId, LocalDate date, long added) throws SQLException {
        return inForce(c, sheet, personId, date, added);
    }

    private static BigDecimal inForce(Connection c, String sheet, long personId, LocalDate date, Long added) throws SQLException {
        String grade = gradeOn(c, sheet, personId, date);
        if (grade == null) {
            return null;
        }
        BigDecimal own = ofSheet(c, sheet, grade, date, added);
        if (own != null) {
            return own;
        }
        for (String ancestor : rateSources(c, sheet)) {
            BigDecimal pct = ofSheet(c, ancestor, grade, date, added);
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

    /**
     * The sheets a grade with no rate in force on the sheet falls back on, in the order they are
     * looked to: its ancestors (see {@link #ancestors}), then, when the sheet was cloned, the sheet it
     * was cloned from, that sheet's ancestors, the sheet that one was cloned from, and so on. Each
     * sheet appears once and the sheet itself never.
     */
    static List<String> rateSources(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add(sheet);
        String at = sheet;
        while (at != null) {
            for (String ancestor : ancestors(c, at)) {
                if (seen.add(ancestor)) {
                    out.add(ancestor);
                }
            }
            String source = clonedFrom(c, at);
            if (source == null || !seen.add(source)) {
                break;
            }
            out.add(source);
            at = source;
        }
        return out;
    }

    /** The sheet the sheet was cloned from: null when it was not cloned. */
    static String clonedFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cloned_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The rates of each sheet the sheet falls back on (see {@link #rateSources}), nearest first. */
    static List<List<Rate>> ancestorRates(Connection c, String sheet) throws SQLException {
        List<List<Rate>> out = new ArrayList<>();
        for (String ancestor : rateSources(c, sheet)) {
            out.add(bySheet(c, ancestor));
        }
        return out;
    }

    /**
     * The grade's percent in force on {@code date} on the sheet itself: the rate whose from-date is
     * the latest on or before it; null when none applies, or when that rate's to-date is before it.
     */
    private static BigDecimal ofSheet(Connection c, String sheet, String grade, LocalDate date, Long added) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.pct, r.to_date FROM rate r WHERE r.sheet_id = ? AND r.grade = ?"
                        + " AND (r.from_date IS NULL OR r.from_date <= ?)"
                        + " AND (CAST(? AS BIGINT) IS NULL OR r.forward_after IS NULL OR r.forward_after < ?)"
                        + " ORDER BY r.from_date DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            ps.setObject(4, added, java.sql.Types.BIGINT);
            ps.setObject(5, added, java.sql.Types.BIGINT);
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
        if (!GradeController.isGrade(sheet, grade)) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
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

    /**
     * A grade's rate from a from-date (null: from the beginning of time) through a to-date (null: no
     * end). {@code forwardAfter}: for a forward-only rate, it applies only to claims whose
     * {@code added} is above it; null: it applies to every claim.
     */
    public record Rate(String grade, String from, String pct, String to, int version, Long forwardAfter) {
    }

    /** Body of a rate import: the pasted lines. */
    public record ImportRequest(String text) {
    }

    /** The result of a rate import: how many rates were set, and all the sheet's rates. */
    public record Imported(int set, List<Rate> rates) {
    }

    /** Body of a rate change; {@code from} and {@code to} are yyyy-MM-dd, or blank for none. */
    public record RateRequest(String grade, String pct, String from, String to) {
    }
}
