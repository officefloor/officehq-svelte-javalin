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
 * from-date); a claim dated after it, with no later rate in force then, has no rate. Setting a rate
 * for a grade and from-date that already have one keeps the value it replaces as an older version
 * (in {@code rate_version}) and makes the new value the next version, the one in force. Rates travel
 * as strings with two decimals, each with its version count.
 *
 * <p>A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
 * claims added after it was saved (by any path); the claims already on the sheet keep the rates that
 * applied to them. It keeps the value {@code claim_added_seq} stood at when it was saved
 * ({@code forward_after}), and applies to the claims whose {@code added_seq} is above it. A rate with no
 * from-date, or one before the sheet's today when it is saved, applies to every claim. The rate in
 * force (the rates panel, the preview, the calendar) is shown without regard to this.
 */
public final class RateController {

    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?");

    private RateController() {
    }

    /**
     * A grade's rate as the screen shows it: its newest version, and how many versions it has;
     * {@code from} is null for a rate with no from-date. {@code exempt} is, for a forward-only rate, the
     * ids of the claims on the sheet shown that were there when it was saved (it does not apply to
     * them); empty for a rate that applies to every claim.
     */
    public record Rate(String grade, String pct, String from, String to, int version, List<Long> exempt) {
    }

    /** Body of POST /api/sheets/{id}/rates; a blank or absent {@code from} means no from-date. */
    public record RateRequest(String grade, String pct, String from, String to) {
    }

    /** GET /api/sheets/{id}/rates — the rates set on the sheet, by grade, then from-date. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(rates(c, sheet, sheet));
        }
    }

    /**
     * GET /api/sheets/{id}/rates/inherited — the rates of the sheet's ancestors, nearest first (the
     * parent's, then its parent's, up to {@link Parents#LEVELS} levels up, then the sheet it was cloned
     * from and that sheet's own chain: see {@link Parents#rateChain}), each as {@link #list} gives
     * them: a grade with no rate in force on a date on the sheet takes the nearest one's.
     */
    public static void inherited(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<List<Rate>> levels = new ArrayList<>();
        try (Connection c = AsOf.connection(ctx, sheet)) {
            for (String ancestor : Parents.rateChain(c, sheet)) {
                levels.add(rates(c, ancestor, sheet));
            }
        }
        ctx.json(levels);
    }

    /**
     * The rates set on {@code sheet}, by grade, then from-date, each with the claims of
     * {@code shown} (the sheet on screen) it does not apply to.
     */
    private static List<Rate> rates(Connection c, String sheet, String shown) throws SQLException {
        List<Rate> rates = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date, version, forward_after FROM rate WHERE sheet_id = ? "
                        + "ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    rates.add(new Rate(rs.getString(1), rs.getBigDecimal(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString(), rs.getInt(5),
                            exempt(c, shown, rs.getObject(6, Long.class))));
                }
            }
        }
        return rates;
    }

    /**
     * The ids of the claims of {@code sheet} a rate saved when {@code claim_added_seq} stood at
     * {@code forwardAfter} does not apply to: those added by then. Empty when it is not forward-only.
     */
    private static List<Long> exempt(Connection c, String sheet, Long forwardAfter) throws SQLException {
        List<Long> ids = new ArrayList<>();
        if (forwardAfter == null) {
            return ids;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM claim WHERE sheet_id = ? AND added_seq <= ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, forwardAfter);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /** A rate checked by the rate form's rules, ready to be set. */
    private record Checked(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
    }

    /** POST /api/sheets/{id}/rates — set a grade's rate. */
    public static void set(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        RateRequest body = ctx.bodyAsClass(RateRequest.class);
        if (body == null) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        Checked rate = check(body.grade(), body.pct(), body.from(), body.to());
        ctx.json(apply(sheet, user, rate));
    }

    /** Body of POST /api/sheets/{id}/rates/import: lines of grade,rate,from,to. */
    public record ImportRequest(String text) {
    }

    /** What POST /api/sheets/{id}/rates/import answers: how many were set, and each rate as set. */
    public record ImportResult(int set, List<Rate> rates) {
    }

    /**
     * POST /api/sheets/{id}/rates/import — lines of grade,rate,from,to (from and to may be absent or
     * blank; blank lines are skipped). Every line is checked by the rate form's rules first; if any
     * fails, nothing is set. Otherwise each line is set in order exactly as {@link #set} sets it.
     */
    public static void importRates(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        ImportRequest body = ctx.bodyAsClass(ImportRequest.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<Checked> checked = new ArrayList<>();
        int n = 0;
        for (String line : text.split("\\r?\\n")) {
            n++;
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("Line " + n + " is not grade,rate,from,to");
            }
            try {
                checked.add(check(f[0].trim(), f[1], f.length > 2 ? f[2] : null, f.length > 3 ? f[3] : null));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("Line " + n + ": " + e.getMessage());
            }
        }
        if (checked.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of grade,rate,from,to");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses an unknown sheet before anything is set
            for (Checked rate : checked) {
                Grades.refuseUnknown(c, sheet, rate.grade());
            }
        }
        List<Rate> set = new ArrayList<>();
        for (Checked rate : checked) {
            set.add(apply(sheet, user, rate));
        }
        ctx.json(new ImportResult(set.size(), set));
    }

    /** Checks a rate by the rate form's rules, refusing it with a 400 when one fails. */
    private static Checked check(String grade, String pctText, String fromText, String toText) {
        if (grade == null || !Grades.isCode(grade)) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        String text = pctText == null ? "" : pctText.trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("A rate is a percent of 0.00 or more with at most two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        LocalDate from = null;
        if (fromText != null && !fromText.isBlank()) {
            try {
                from = LocalDate.parse(fromText.trim());
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A from-date is a date as YYYY-MM-DD");
            }
        }
        LocalDate to = null;
        if (toText != null && !toText.isBlank()) {
            try {
                to = LocalDate.parse(toText.trim());
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A to-date is a date as YYYY-MM-DD");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("A to-date may not be before the from-date");
            }
        }
        return new Checked(grade, pct, from, to);
    }

    /**
     * Sets a checked rate as the newest version of the grade's rate with the same from-date, and writes RATE_SET
     * with the rollup lines it changes.
     */
    private static Rate apply(String sheet, String user, Checked rate) throws SQLException {
        String grade = rate.grade();
        BigDecimal pct = rate.pct();
        LocalDate from = rate.from();
        LocalDate to = rate.to();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            LocalDate today = SheetController.today(c, sheet); // refuses an unknown sheet
            if (!Grades.exists(c, sheet, grade)) {
                c.rollback();
                throw new BadRequestResponse("The grade " + grade + " is not a grade of the sheet");
            }
            // A from-date on or after today makes the rate forward-only: it applies to the claims
            // added from now on, each of which takes a later value of claim_added_seq than this.
            Long forwardAfter = null;
            if (from != null && !from.isBefore(today)) {
                try (PreparedStatement ps = c.prepareStatement("SELECT NEXT VALUE FOR claim_added_seq");
                        ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    forwardAfter = rs.getLong(1);
                }
            }
            // Keep the grade's rate with this from-date as an older version and make this the next
            // one, or add it as the first version when there is none.
            int version = 0;
            BigDecimal oldPct = null;
            Date oldTo = null;
            Long oldForwardAfter = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version, pct, to_date, forward_after FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from == null ? null : Date.valueOf(from));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        version = rs.getInt(1);
                        oldPct = rs.getBigDecimal(2);
                        oldTo = rs.getDate(3);
                        oldForwardAfter = rs.getObject(4, Long.class);
                    }
                }
            }
            if (oldPct != null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate_version (sheet_id, grade, from_key, version, pct, from_date, to_date, forward_after) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setString(3, from == null ? "start" : from.toString());
                    ps.setInt(4, version);
                    ps.setBigDecimal(5, oldPct);
                    ps.setDate(6, from == null ? null : Date.valueOf(from));
                    ps.setDate(7, oldTo);
                    ps.setObject(8, oldForwardAfter, java.sql.Types.BIGINT);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE rate SET pct = ?, to_date = ?, version = ?, forward_after = ? "
                                + "WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setBigDecimal(1, pct);
                    ps.setDate(2, to == null ? null : Date.valueOf(to));
                    ps.setInt(3, version + 1);
                    ps.setObject(4, forwardAfter, java.sql.Types.BIGINT);
                    ps.setString(5, sheet);
                    ps.setString(6, grade);
                    ps.setDate(7, from == null ? null : Date.valueOf(from));
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, forward_after) "
                                + "VALUES (?, ?, ?, ?, ?, 1, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setBigDecimal(3, pct);
                    ps.setDate(4, from == null ? null : Date.valueOf(from));
                    ps.setDate(5, to == null ? null : Date.valueOf(to));
                    ps.setObject(6, forwardAfter, java.sql.Types.BIGINT);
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
                    "grade=" + grade, "rate=" + pct.toPlainString());
            if (from != null) {
                entry += " from=" + from;
            }
            if (to != null) {
                entry += " to=" + to;
            }
            List<Long> exempt = exempt(c, sheet, forwardAfter);
            Audit.commitAndRecord(c, entry,
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            return new Rate(grade, pct.toPlainString(), from == null ? null : from.toString(),
                    to == null ? null : to.toString(), version + 1, exempt);
        }
    }

    /** Body of POST /api/sheets/{id}/rates/withdraw; a blank or absent {@code from} means no from-date. */
    public record WithdrawRequest(String grade, String from) {
    }

    /**
     * What POST /api/sheets/{id}/rates/withdraw answers: the grade and from-date withdrawn, and the
     * version that applies again, or null when the rate is gone.
     */
    public record WithdrawResult(String grade, String from, Rate rate) {
    }

    /**
     * POST /api/sheets/{id}/rates/withdraw — a steward withdraws a rate: the newest version of the
     * grade's rate with that from-date is removed and the version before it, when there is one,
     * applies again; with none the rate is gone. Writes RATE_WITHDRAWN with the rollup lines it
     * changes. Anyone else is refused (403), as is a grade and from-date with no rate (404).
     */
    public static void withdraw(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        WithdrawRequest body = ctx.bodyAsClass(WithdrawRequest.class);
        if (body == null || body.grade() == null || !Grades.isCode(body.grade())) {
            throw new BadRequestResponse("A grade is one to three capital letters");
        }
        String grade = body.grade();
        LocalDate from = null;
        if (body.from() != null && !body.from().isBlank() && !"start".equals(body.from().trim())) {
            try {
                from = LocalDate.parse(body.from().trim());
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("A from-date is a date as YYYY-MM-DD");
            }
        }
        String fromKey = from == null ? "start" : from.toString();
        Date fromDate = from == null ? null : Date.valueOf(from);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            SheetController.today(c, sheet); // refuses an unknown sheet
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new io.javalin.http.ForbiddenResponse("Only a steward can withdraw a rate");
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            int version;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, fromDate);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new io.javalin.http.NotFoundResponse("No such rate");
                    }
                    version = rs.getInt(1);
                }
            }
            // The version before the newest, when there is one.
            BigDecimal oldPct = null;
            Date oldTo = null;
            Long oldForwardAfter = null;
            int oldVersion = 0;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version, pct, to_date, forward_after FROM rate_version "
                            + "WHERE sheet_id = ? AND grade = ? AND from_key = ? ORDER BY version DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setString(3, fromKey);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        oldVersion = rs.getInt(1);
                        oldPct = rs.getBigDecimal(2);
                        oldTo = rs.getDate(3);
                        oldForwardAfter = rs.getObject(4, Long.class);
                    }
                }
            }
            Rate restored = null;
            if (oldPct != null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_key = ? AND version = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setString(3, fromKey);
                    ps.setInt(4, oldVersion);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE rate SET pct = ?, to_date = ?, version = ?, forward_after = ? "
                                + "WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setBigDecimal(1, oldPct);
                    ps.setDate(2, oldTo);
                    ps.setInt(3, version - 1);
                    ps.setObject(4, oldForwardAfter, java.sql.Types.BIGINT);
                    ps.setString(5, sheet);
                    ps.setString(6, grade);
                    ps.setDate(7, fromDate);
                    ps.executeUpdate();
                }
                restored = new Rate(grade, oldPct.toPlainString(), from == null ? null : from.toString(),
                        oldTo == null ? null : oldTo.toLocalDate().toString(), version - 1,
                        exempt(c, sheet, oldForwardAfter));
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setDate(3, fromDate);
                    ps.executeUpdate();
                }
            }
            String entry = Audit.entry("RATE_WITHDRAWN", sheet, user, "grade=" + grade);
            if (from != null) {
                entry += " from=" + from;
            }
            Audit.commitAndRecord(c, entry,
                    Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
            ctx.json(new WithdrawResult(grade, from == null ? null : from.toString(), restored));
        }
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
        if (body == null || body.grade() == null || !Grades.isCode(body.grade())) {
            throw new BadRequestResponse("A grade is one to three capital letters");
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
