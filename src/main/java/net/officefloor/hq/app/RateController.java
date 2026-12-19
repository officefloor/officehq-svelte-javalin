package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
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
 * Rates on a sheet: each of the sheet's grades may have rates, a percent with two decimals, each with an
 * optional from-date. A rate applies to claims dated on or after its from-date until the grade's
 * next from-date; one with no from-date applies from the beginning of time. Setting a rate for a
 * grade and from-date that already have one adds a new version: the one it replaces is kept as an
 * older version (see V85), and the newest version is the one in force. A claim's due is its amount times the rate
 * in force on its date, divided by 100 (n/a when none is). A rate may also carry a to-date, through
 * which it applies: a claim dated after the to-date of the rate that would apply to it has no rate
 * (n/a); a to-date before the from-date is refused. The front end works that out from the
 * rates listed here. A claim settled while a rate applied keeps the due it had then (see
 * ClaimController). A sheet with a parent sheet (see SettingsController) lists its parent's rates,
 * and theirs up to three levels up, after its own, each carrying its level (0 for its own): a grade
 * with no rate of its own in force on a date takes the nearest level's that is. A sheet that was
 * cloned (see SheetCloneController) then lists the rates of the sheet it was cloned from, with that
 * sheet's parents and source, at the levels after its parents' (see SettingsController.rateChain).
 *
 * A rate saved with a from-date on or after the sheet's today is forward-only: that version applies
 * only to claims added after it was saved (by any path); a claim already on the sheet keeps the
 * version it had (the newest older version of that grade and from-date that applies to it, or none).
 * One saved with no from-date, or a from-date before the sheet's today, applies to every claim. The
 * rate in force (as listed, previewed and shown) is the newest version, regardless (see V87).
 */
public final class RateController {

    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    /**
     * A grade's rate as the front end sees it; the percent has two decimals, from and to are YYYY-MM-DD or
     * null; level is the sheet it is set on (0: this sheet, 1: its parent, and so on); version is how many
     * versions it has (the newest, in force, is the one shown). After is, for a forward-only version, the
     * highest claim added-order when it was saved: it applies only to claims added after (null: to every
     * claim). Earlier are its older versions, newest first, for the claims a forward-only version passes over.
     */
    public record Rate(String grade, String pct, String from, String to, int level, int version, Long after,
            List<Earlier> earlier) {
    }

    /** An older version of a rate (see {@link Rate#earlier}): its percent, to-date and after. */
    public record Earlier(String pct, String to, Long after) {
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
        Checked rate = check(ctx.bodyAsClass(RateBody.class));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            GradeController.requireGrade(c, sheet, rate.grade());
            c.setAutoCommit(false);
            try {
                lockSheet(c, sheet);
                store(c, sheet, rate);
                Audit.record(setLine(sheet, user, rate));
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

    /** The request body of a withdraw: the grade and from-date (blank or missing: from the start). */
    public record WithdrawBody(String grade, String from) {
    }

    /**
     * POST /api/sheets/{id}/rates/withdraw — a steward withdraws the newest version of a grade's rate
     * for a from-date: the version before it, when there is one, is in force again (with its own
     * percent, to-date and forward-only mark, and its version number); with none, the rate is gone.
     * Writes {@code RATE_WITHDRAWN grade=<grade> from=<date when one>}. Refused, writing nothing: by
     * anyone but a steward (403); a grade and from-date with no rate of this sheet's own (404).
     */
    public static void withdraw(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        WithdrawBody body = ctx.bodyAsClass(WithdrawBody.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        GradeController.requireCode(grade);
        LocalDate from = date(body.from(), "from");
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may withdraw a rate");
            }
            c.setAutoCommit(false);
            try {
                lockSheet(c, sheet);
                int current;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT version FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, from);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("grade " + grade + " has no rate from that date");
                        }
                        current = rs.getInt(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, from);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT version, pct, to_date, after_added FROM rate_version WHERE sheet_id = ? AND grade = ? "
                                + "AND from_date IS NOT DISTINCT FROM ? AND version < ? ORDER BY version DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, from);
                    ps.setInt(4, current);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            int version = rs.getInt(1);
                            try (PreparedStatement put = c.prepareStatement(
                                    "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, after_added) "
                                            + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                                put.setString(1, sheet);
                                put.setString(2, grade);
                                put.setBigDecimal(3, rs.getBigDecimal(2));
                                put.setObject(4, from);
                                put.setObject(5, rs.getObject(3, LocalDate.class));
                                put.setInt(6, version);
                                put.setObject(7, rs.getObject(4, Long.class));
                                put.executeUpdate();
                            }
                            try (PreparedStatement drop = c.prepareStatement(
                                    "DELETE FROM rate_version WHERE sheet_id = ? AND grade = ? "
                                            + "AND from_date IS NOT DISTINCT FROM ? AND version = ?")) {
                                drop.setString(1, sheet);
                                drop.setString(2, grade);
                                drop.setObject(3, from);
                                drop.setInt(4, version);
                                drop.executeUpdate();
                            }
                        }
                    }
                }
                Audit.record("RATE_WITHDRAWN sheet=" + sheet + " by=" + user + " grade=" + grade
                        + (from == null ? "" : " from=" + from));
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

    /** The request body of an import: lines of grade,rate,from,to. */
    public record ImportBody(String text) {
    }

    /** How an import went: how many rates it set, and every rate as it now is. */
    public record Imported(int set, List<Rate> rates) {
    }

    /**
     * POST /api/sheets/{id}/import-rates — lines of grade,rate,from,to (from and to may be absent or
     * blank). Every line is checked first by exactly the rules of the rate form; if any fails, nothing
     * is written. Blank lines are skipped; a paste with no lines is refused. Otherwise each line is set
     * in order as the form sets it (replacing the rate for that grade and from-date), writing its
     * RATE_SET line followed by its rollup lines. Holds the sheet's rollup lock itself (registered
     * untracked).
     */
    public static void importRates(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        ImportBody raw = ctx.bodyAsClass(ImportBody.class);
        String text = raw == null || raw.text() == null ? "" : raw.text();
        List<Checked> checked = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("each line must be grade,rate,from,to");
            }
            checked.add(check(new RateBody(f[0], f[1], f.length > 2 ? f[2] : "", f.length > 3 ? f[3] : "")));
        }
        if (checked.isEmpty()) {
            throw new BadRequestResponse("paste at least one line");
        }
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                SheetController.today(c, sheet); // refuses a sheet that was never loaded
                for (Checked rate : checked) {
                    GradeController.requireGrade(c, sheet, rate.grade());
                }
                List<String> lines = new ArrayList<>();
                c.setAutoCommit(false);
                try {
                    lockSheet(c, sheet);
                    for (Checked rate : checked) {
                        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                        store(c, sheet, rate);
                        lines.add(setLine(sheet, user, rate));
                        lines.addAll(Rollup.lines(sheet, user, before, Rollup.snapshot(c, sheet)));
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                lines.forEach(Audit::record);
                ctx.json(new Imported(checked.size(), rates(c, sheet)));
            }
        }
    }

    /** A rate that passed the form's rules. */
    private record Checked(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
    }

    /** A rate checked by the form's rules; a failure is refused. */
    private static Checked check(RateBody body) {
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        GradeController.requireCode(grade);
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
        return new Checked(grade, pct, from, to);
    }

    /**
     * Locks the sheet's row so two users setting the same grade and from-date at once cannot both
     * insert.
     */
    private static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
    }

    /**
     * Sets a rate as a new version: the version the grade and from-date had (if any) is kept in
     * rate_version, and the new one replaces it in rate with the next version number. A rate with a
     * from-date on or after the sheet's today is stored forward-only (see V87).
     */
    private static void store(Connection c, String sheet, Checked rate) throws SQLException {
        Long after = null;
        if (rate.from() != null && !rate.from().isBefore(SheetController.today(c, sheet))) {
            // Forward-only: it applies to the claims added after the newest there is now.
            try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(added_seq), 0) FROM claim");
                    ResultSet rs = ps.executeQuery()) {
                rs.next();
                after = rs.getLong(1);
            }
        }
        int version = 1;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pct, to_date, version, after_added FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setObject(3, rate.from());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    try (PreparedStatement keep = c.prepareStatement(
                            "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, after_added) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                        keep.setString(1, sheet);
                        keep.setString(2, rate.grade());
                        keep.setObject(3, rate.from());
                        keep.setInt(4, rs.getInt(3));
                        keep.setBigDecimal(5, rs.getBigDecimal(1));
                        keep.setObject(6, rs.getObject(2, LocalDate.class));
                        keep.setObject(7, rs.getObject(4, Long.class));
                        keep.executeUpdate();
                    }
                    version = rs.getInt(3) + 1;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setObject(3, rate.from());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, after_added) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setBigDecimal(3, rate.pct());
            ps.setObject(4, rate.from());
            ps.setObject(5, rate.to());
            ps.setInt(6, version);
            ps.setObject(7, after);
            ps.executeUpdate();
        }
    }

    private static String setLine(String sheet, String user, Checked rate) {
        return "RATE_SET sheet=" + sheet + " by=" + user + " grade=" + rate.grade()
                + " rate=" + rate.pct().toPlainString() + (rate.from() == null ? "" : " from=" + rate.from())
                + (rate.to() == null ? "" : " to=" + rate.to());
    }

    private static List<Rate> rates(Connection c, String sheet) throws SQLException {
        List<Rate> out = new ArrayList<>();
        List<String> chain = new ArrayList<>();
        chain.addAll(SettingsController.rateChain(c, sheet));
        for (int level = 0; level < chain.size(); level++) {
            java.util.Map<String, List<Earlier>> earlier = new java.util.HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, from_date, pct, to_date, after_added FROM rate_version WHERE sheet_id = ? "
                            + "ORDER BY version DESC")) {
                ps.setString(1, chain.get(level));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Date t = rs.getDate(4);
                        earlier.computeIfAbsent(rs.getString(1) + "|" + rs.getObject(2, LocalDate.class),
                                k -> new ArrayList<>()).add(new Earlier(rs.getBigDecimal(3).setScale(2).toPlainString(),
                                        t == null ? null : t.toLocalDate().toString(), rs.getObject(5, Long.class)));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, pct, from_date, to_date, version, after_added FROM rate WHERE sheet_id = ? "
                            + "ORDER BY grade, from_date IS NOT NULL, from_date")) {
                ps.setString(1, chain.get(level));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Date d = rs.getDate(3);
                        java.sql.Date t = rs.getDate(4);
                        out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                                d == null ? null : d.toLocalDate().toString(),
                                t == null ? null : t.toLocalDate().toString(), level, rs.getInt(5),
                                rs.getObject(6, Long.class),
                                earlier.getOrDefault(rs.getString(1) + "|" + (d == null ? null : d.toLocalDate()), List.of())));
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
