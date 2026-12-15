package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's rates for each grade: a percent (0.00 or more, up to two decimals) with an optional
 * from-date and an optional to-date. A claim uses its grade's rate whose from-date is the latest on or
 * before the claim's date; a rate with no from-date applies from the beginning of time. A rate applies
 * through its to-date: a claim dated after it (with no later rate) has no rate.
 */
public final class RateController {

    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    /**
     * A rate as the screen shows it: the percent with two decimals, the from- and to-dates as YYYY-MM-DD or null.
     * {@code forward} is, for a forward-only rate, the highest claim id when it was saved: it applies only to claims
     * with a greater id (null: to every claim). {@code prior} holds the versions it replaced, oldest first, which a
     * claim the newer ones do not apply to still uses (null when it has none).
     */
    record Rate(String grade, String pct, String from, String to, Integer version, Long forward, List<Rate> prior) {
        Rate(String grade, String pct, String from, String to, Integer version) {
            this(grade, pct, from, to, version, null, null);
        }
    }

    record SetRate(String sheet, String user, String grade, String pct, String from, String to) {
    }

    /**
     * GET /api/sheets/{sheet}/rates -> [{grade, pct, from, to, version}] by grade, then from-date (none first);
     * a grade with no rate is absent.
     */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            java.util.Map<String, List<Rate>> prior = new java.util.HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, pct, from_date, to_date, version, forward_after FROM rate_version WHERE sheet_id = ?"
                            + " ORDER BY grade, from_key, version")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Rate r = rateOf(rs, null);
                        prior.computeIfAbsent(r.grade() + "|" + r.from(), k -> new ArrayList<>()).add(r);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, pct, from_date, to_date, version, forward_after FROM rate WHERE sheet_id = ? ORDER BY grade, from_key")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Date from = rs.getDate(3);
                        rates.add(rateOf(rs, prior.get(rs.getString(1) + "|" + (from == null ? null : from.toLocalDate().toString()))));
                    }
                }
            }
        }
        ctx.json(rates);
    }

    /** A rate row (grade, pct, from_date, to_date, version, forward_after) as the screen shows it. */
    private static Rate rateOf(ResultSet rs, List<Rate> prior) throws SQLException {
        Date from = rs.getDate(3);
        Date to = rs.getDate(4);
        Long forward = rs.getObject(6) == null ? null : rs.getLong(6);
        return new Rate(rs.getString(1), pct(rs.getBigDecimal(2)), from == null ? null : from.toLocalDate().toString(),
                to == null ? null : to.toLocalDate().toString(), rs.getInt(5), forward, prior);
    }

    /**
     * GET /api/sheets/{sheet}/rates/inherited -> [[{grade, pct, from, to}]]: the rates of the sheet's parent, its
     * parent's parent and the one above (nearest first, up to three), then for a clone those of the sheet it was cloned
     * from and of that sheet's own lineage (see {@link Rollup#lineage}), each by grade, then from-date (none first).
     * A grade takes them, in that order, on a date the sheet has no rate of its own in force.
     */
    public static void inherited(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<List<Rate>> levels = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            // Each grade and from-date's versions come oldest first: the last is the one in force, the others its prior.
            List<Rollup.Rate> versions = new ArrayList<>();
            List<Rollup.Rate> all = Rollup.ancestorRates(c, sheet);
            for (int i = 0; i < all.size(); i++) {
                Rollup.Rate r = all.get(i);
                Rollup.Rate next = i + 1 < all.size() ? all.get(i + 1) : null;
                if (next != null && next.level() == r.level() && next.grade().equals(r.grade())
                        && java.util.Objects.equals(next.from(), r.from())) {
                    versions.add(r);
                    continue;
                }
                while (levels.size() < r.level()) {
                    levels.add(new ArrayList<>());
                }
                List<Rate> prior = versions.isEmpty() ? null : versions.stream().map(v -> inheritedRate(v, null)).toList();
                levels.get(r.level() - 1).add(inheritedRate(r, prior));
                versions.clear();
            }
        }
        ctx.json(levels);
    }

    /**
     * POST /api/rates {sheet, user, grade, pct, from?, to?} -> {grade, pct, from, to}; sets the grade's rate from
     * that date (or from the beginning of time when none is given) through the to-date (or with no end),
     * replacing one already there. A to-date before the from-date is refused.
     */
    public static void set(Context ctx) throws SQLException {
        SetRate body = ctx.bodyAsClass(SetRate.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Valid v = validate(sheet, body.grade(), body.pct(), body.from(), body.to());
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            int version = apply(c, sheet, user, v);
            c.commit();
            ctx.json(v.shown(version));
        }
    }

    record WithdrawRate(String sheet, String user, String grade, String from) {
    }

    /**
     * POST /api/rates/withdraw {sheet, user, grade, from?} -> the grade and from-date's rate now in force, or
     * {grade, from} with no pct when it is gone. Only a steward withdraws: the newest version of the grade and
     * from-date is removed and the version before it, when there is one, applies again; with none the rate is
     * gone. A rate that is not there, or anyone but a steward, is refused, writing nothing.
     */
    public static void withdraw(Context ctx) throws SQLException {
        WithdrawRate body = ctx.bodyAsClass(WithdrawRate.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String grade = trimmed(body.grade());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate from = null;
        if (!trimmed(body.from()).isEmpty()) {
            try {
                from = LocalDate.parse(trimmed(body.from()));
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be a date (YYYY-MM-DD)");
            }
        }
        Object fromParam = from == null ? null : Date.valueOf(from);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // Locks the sheet's row, so two withdrawals of the same rate cannot both remove a version.
            Rollup rollup = Rollup.of(c, sheet);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                c.rollback();
                throw new ConflictResponse("Only a steward may withdraw a rate");
            }
            BigDecimal pct;
            LocalDate to;
            Long forward;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT pct, to_date, forward_after FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setObject(3, fromParam, Types.DATE);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("There is no such rate to withdraw");
                    }
                    pct = rs.getBigDecimal(1);
                    to = rs.getDate(2) == null ? null : rs.getDate(2).toLocalDate();
                    forward = rs.getObject(3) == null ? null : rs.getLong(3);
                }
            }
            Integer before = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT MAX(version) FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setObject(3, fromParam, Types.DATE);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getObject(1) != null) {
                        before = rs.getInt(1);
                    }
                }
            }
            if (before == null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, fromParam, Types.DATE);
                    ps.executeUpdate();
                }
            } else {
                // the version before it applies again
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE rate r SET (pct, to_date, forward_after, version) = (SELECT v.pct, v.to_date, v.forward_after, v.version"
                                + " FROM rate_version v WHERE v.sheet_id = r.sheet_id AND v.grade = r.grade AND v.from_key = r.from_key AND v.version = ?)"
                                + " WHERE r.sheet_id = ? AND r.grade = ? AND r.from_date IS NOT DISTINCT FROM ?")) {
                    ps.setInt(1, before);
                    ps.setString(2, sheet);
                    ps.setString(3, grade);
                    ps.setObject(4, fromParam, Types.DATE);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? AND version = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, fromParam, Types.DATE);
                    ps.setInt(4, before);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate_log (sheet_id, grade, pct, from_date, to_date, forward_after, withdrawn, made_on)"
                            + " VALUES (?, ?, ?, ?, ?, ?, TRUE, (SELECT s.today FROM sheet s WHERE s.id = ?))")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setBigDecimal(3, pct);
                ps.setObject(4, fromParam, Types.DATE);
                ps.setObject(5, to == null ? null : Date.valueOf(to), Types.DATE);
                ps.setObject(6, forward, Types.BIGINT);
                ps.setString(7, sheet);
                ps.executeUpdate();
            }
            Audit.record("RATE_WITHDRAWN sheet=" + sheet + " by=" + user + " grade=" + grade
                    + (from == null ? "" : " from=" + from));
            rollup.audit(c, sheet, user);
            c.commit();
        }
        ctx.json(new Rate(grade, null, from == null ? null : from.toString(), null, null));
    }

    record ImportRates(String sheet, String user, String text) {
    }

    record Imported(int set) {
    }

    /**
     * POST /api/rates/import {sheet, user, text} -> {set}: lines of grade,rate[,from[,to]] (blank lines skipped).
     * Every line is checked first with the rate form's rules; if any fails nothing is set. Otherwise every line is
     * set in order exactly as {@link #set} would set it.
     */
    public static void importRates(Context ctx) throws SQLException {
        ImportRates body = ctx.bodyAsClass(ImportRates.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String text = body.text() == null ? "" : body.text();
        List<Valid> lines = new ArrayList<>();
        int n = 0;
        for (String line : text.split("\\r?\\n", -1)) {
            n++;
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("Line " + n + ": type grade,rate[,from[,to]]");
            }
            try {
                lines.add(validate(sheet, f[0], f[1], f.length > 2 ? f[2] : null, f.length > 3 ? f[3] : null));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("Line " + n + ": " + e.getMessage());
            }
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one rate");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            for (Valid v : lines) {
                apply(c, sheet, user, v);
            }
            c.commit();
        }
        ctx.json(new Imported(lines.size()));
    }

    /** A rate that passed the form's rules. */
    private record Valid(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
        Rate shown(int version) {
            return new Rate(grade, RateController.pct(pct), from == null ? null : from.toString(), to == null ? null : to.toString(),
                    version);
        }
    }

    /** Checks a rate with the form's rules: one of the sheet's grades, a percent, an optional from- and to-date in order. */
    private static Valid validate(String sheet, String gradeText, String pctText, String fromText, String toText) throws SQLException {
        String grade = trimmed(gradeText);
        GradeController.refuseUnknown(sheet, grade);
        String text = trimmed(pctText);
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("The rate must be a percent of 0.00 or more with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        LocalDate from = null;
        if (!trimmed(fromText).isEmpty()) {
            try {
                from = LocalDate.parse(trimmed(fromText));
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be a date (YYYY-MM-DD)");
            }
        }
        LocalDate to = null;
        if (!trimmed(toText).isEmpty()) {
            try {
                to = LocalDate.parse(trimmed(toText));
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The to-date must be a date (YYYY-MM-DD)");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("The to-date cannot be before the from-date");
            }
        }
        return new Valid(grade, pct, from, to);
    }

    /**
     * Sets a checked rate on {@code c} (in the caller's transaction): replaces the grade's rate with the same
     * from-date with its next version (keeping the one it replaces in rate_version) or adds it as version 1, logs
     * it, audits RATE_SET and how the sheet's figures moved. Returns the version now in force.
     */
    private static int apply(Connection c, String sheet, String user, Valid v) throws SQLException {
        String grade = v.grade();
        BigDecimal pct = v.pct();
        LocalDate from = v.from();
        LocalDate to = v.to();
        // Locks the sheet's row, so two sets of the same grade and from-date cannot both insert.
        Rollup rollup = Rollup.of(c, sheet);
        Long forward = forwardAfter(c, sheet, from);
        // keep the version being replaced, if there is one
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, forward_after)"
                        + " SELECT sheet_id, grade, from_date, version, pct, to_date, forward_after FROM rate"
                        + " WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setObject(3, from == null ? null : Date.valueOf(from), Types.DATE);
            ps.executeUpdate();
        }
        int updated;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE rate SET pct = ?, to_date = ?, forward_after = ?, version = version + 1"
                        + " WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setBigDecimal(1, pct);
            ps.setObject(2, to == null ? null : Date.valueOf(to), Types.DATE);
            ps.setObject(3, forward, Types.BIGINT);
            ps.setString(4, sheet);
            ps.setString(5, grade);
            ps.setObject(6, from == null ? null : Date.valueOf(from), Types.DATE);
            updated = ps.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, forward_after) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setBigDecimal(3, pct);
                ps.setObject(4, from == null ? null : Date.valueOf(from), Types.DATE);
                ps.setObject(5, to == null ? null : Date.valueOf(to), Types.DATE);
                ps.setObject(6, forward, Types.BIGINT);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate_log (sheet_id, grade, pct, from_date, to_date, forward_after, made_on)"
                        + " VALUES (?, ?, ?, ?, ?, ?, (SELECT s.today FROM sheet s WHERE s.id = ?))")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setBigDecimal(3, pct);
            ps.setObject(4, from == null ? null : Date.valueOf(from), Types.DATE);
            ps.setObject(5, to == null ? null : Date.valueOf(to), Types.DATE);
            ps.setObject(6, forward, Types.BIGINT);
            ps.setString(7, sheet);
            ps.executeUpdate();
        }
        Audit.record("RATE_SET sheet=" + sheet + " by=" + user + " grade=" + grade + " rate=" + pct(pct)
                + (from == null ? "" : " from=" + from) + (to == null ? "" : " to=" + to));
        rollup.audit(c, sheet, user);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setObject(3, from == null ? null : Date.valueOf(from), Types.DATE);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /**
     * Whether a rate saved now from {@code from} is forward-only, and if so the highest claim id in the store: a
     * from-date on or after the sheet's today makes the rate apply only to claims added after it is saved (those
     * with a greater id). Null (it applies to every claim) for no from-date or one before the sheet's today.
     */
    private static Long forwardAfter(Connection c, String sheet, LocalDate from) throws SQLException {
        if (from == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getDate(1) == null || from.isBefore(rs.getDate(1).toLocalDate())) {
                    return null;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(id), 0) FROM claim");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    record Preview(String grade, String pct, int count, String diff) {
    }

    /**
     * GET /api/sheets/{sheet}/rates/preview?grade=&pct= -> {grade, pct, count, diff}: how many OPEN and PENDING
     * claims of people on the grade would show a different due if the candidate rate applied to the grade on every
     * date, and the sum of the differences (new due minus current). Saves nothing and audits nothing.
     */
    public static void preview(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        String grade = trimmed(ctx.queryParam("grade"));
        GradeController.refuseUnknown(sheet, grade);
        String text = trimmed(ctx.queryParam("pct"));
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("The rate must be a percent of 0.00 or more with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(text).setScale(2);
        Rollup.Preview p;
        try (Connection c = Database.dataSource().getConnection()) {
            p = Rollup.preview(c, sheet, grade, pct);
        }
        ctx.json(new Preview(grade, pct(pct), p.count(), ClaimController.money(p.diff())));
    }

    private static Rate inheritedRate(Rollup.Rate r, List<Rate> prior) {
        return new Rate(r.grade(), pct(r.pct()), r.from() == null ? null : r.from().toString(),
                r.to() == null ? null : r.to().toString(), null, r.forward(), prior);
    }

    private static String pct(BigDecimal pct) {
        return pct.setScale(2).toPlainString();
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
