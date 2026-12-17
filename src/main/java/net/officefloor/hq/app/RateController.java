package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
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
 * The sheet's rates for each grade: a percent with two decimals, 0.00 or more, each with an optional
 * from-date (none applies from the beginning of time) and an optional to-date it applies through. A
 * claim uses the rate of its person's grade whose from-date is the latest on or before the claim's
 * date (none when that rate's to-date is before the claim's date); its due is its amount times that
 * rate, divided by 100, rounded half up to two decimals.
 * <p>
 * A rate saved with a from-date on or after the sheet's today is forward-only: it applies only to
 * claims added after it was saved ({@link #pctFor}); claims already on the sheet keep the rates that
 * applied to them. The rate in force ({@link #pctOn}) is without regard to this.
 */
public final class RateController {

    private static final Pattern PCT = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");

    private RateController() {
    }

    /** GET /api/sheets/{id}/rates — the sheet's rates, by grade then from-date (undated first). */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(rates(c, sheet));
            return;
        }
    }

    /**
     * POST /api/sheets/{id}/rates — body {@code {"grade": ..., "pct": ..., "from": ...}} sets the
     * grade's rate from the date (blank: from the beginning of time) as a new version of any rate
     * the grade already has for that from-date (which is kept as an older version).
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        RateRequest body = ctx.bodyAsClass(RateRequest.class);
        Checked rate = body == null ? check(null, null, null, null)
                : check(body.grade(), body.pct(), body.from(), body.to());
        apply(ctx, sheet, rate);
        String from = rate.from() == null ? null : rate.from().toString();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(rates(c, sheet).stream()
                    .filter(r -> r.grade().equals(rate.grade()) && java.util.Objects.equals(r.from(), from))
                    .findFirst().orElseThrow());
        }
    }

    /**
     * POST /api/sheets/{id}/rates/withdraw — body {@code {"grade": ..., "from": ...}} (blank from:
     * the rate from the beginning of time) withdraws the newest version of that grade's rate for the
     * from-date: the version before it, when there is one, is in force again; with none the rate is
     * gone. Only a steward (403); a rate that does not exist is refused (404). Writes RATE_WITHDRAWN.
     */
    public static void withdraw(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        WithdrawRequest body = ctx.bodyAsClass(WithdrawRequest.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        String fromText = body == null || body.from() == null ? "" : body.from().trim();
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("Choose a grade.");
        }
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            try {
                from = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Enter the from-date as YYYY-MM-DD.");
            }
        }
        String user = Audit.user(ctx);
        Object fromParam = from == null ? null : Date.valueOf(from);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new io.javalin.http.ForbiddenResponse("Only a steward can withdraw a rate.");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, fromParam, java.sql.Types.DATE);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("There is no such rate to withdraw.");
                    }
                }
                // The version before it, when there is one, becomes the rate in force again.
                Long previous = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?"
                                + " ORDER BY version DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, fromParam, java.sql.Types.DATE);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            previous = rs.getLong(1);
                        }
                    }
                }
                if (previous != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, forward_after)"
                                    + " SELECT sheet_id, grade, pct, from_date, to_date, version, forward_after"
                                    + " FROM rate_version WHERE id = ?")) {
                        ps.setLong(1, previous);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM rate_version WHERE id = ?")) {
                        ps.setLong(1, previous);
                        ps.executeUpdate();
                    }
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
        List<String> fields = new ArrayList<>(List.of("grade=" + grade));
        if (from != null) {
            fields.add("from=" + from);
        }
        Audit.change("RATE_WITHDRAWN", sheet, user, fields.toArray(String[]::new));
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(rates(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/rates/import — body {@code {"text": ...}}: one rate per line as
     * {@code grade,rate,from,to} (from and to may be absent or blank; blank lines are skipped). Every
     * line is checked first by the rate form's rules; when one fails nothing is set. Otherwise each
     * is set in order as {@link #set} sets it, its rollup lines following its own. Answers
     * {@code {"set": n}}.
     */
    public static void importRates(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        ImportRequest body = ctx.bodyAsClass(ImportRequest.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<Checked> lines = new ArrayList<>();
        String[] raw = text.split("\\r?\\n", -1);
        for (int i = 0; i < raw.length; i++) {
            String line = raw[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split(",", -1);
            if (parts.length < 2 || parts.length > 4) {
                throw new BadRequestResponse("Line " + (i + 1) + ": enter grade,rate,from,to.");
            }
            try {
                lines.add(check(parts[0], parts[1], parts.length > 2 ? parts[2] : "", parts.length > 3 ? parts[3] : ""));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("Line " + (i + 1) + ": " + e.getMessage());
            }
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one rate.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            requireSheet(c, sheet);
            List<String> grades = GradeController.grades(c, sheet);
            for (int i = 0; i < lines.size(); i++) {
                if (!grades.contains(lines.get(i).grade())) {
                    throw new BadRequestResponse("Line " + (i + 1) + ": choose one of the sheet's grades.");
                }
            }
        }
        // Its own lock and snapshots (not Rollup.tracked), so each rate's rollup lines follow its
        // RATE_SET line, as when each is set through the form.
        synchronized (Rollup.lock(sheet)) {
            for (Checked rate : lines) {
                Rollup.Snapshot before = Rollup.snapshot(sheet);
                apply(ctx, sheet, rate);
                Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
            }
        }
        ctx.json(java.util.Map.of("set", lines.size()));
    }

    /** A rate that passed the form's rules. */
    private record Checked(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
    }

    /** Checks a rate by the form's rules; a 400 with the reason when it fails. */
    private static Checked check(String rawGrade, String rawPct, String rawFrom, String rawTo) {
        String grade = rawGrade == null ? "" : rawGrade.trim();
        String raw = rawPct == null ? "" : rawPct.trim();
        String fromText = rawFrom == null ? "" : rawFrom.trim();
        String toText = rawTo == null ? "" : rawTo.trim();
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("Choose a grade.");
        }
        if (raw.isEmpty()) {
            throw new BadRequestResponse("Enter a rate.");
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("Enter a rate of 0.00 or more, with up to two decimals.");
        }
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            try {
                from = LocalDate.parse(fromText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Enter the from-date as YYYY-MM-DD.");
            }
        }
        LocalDate to = null;
        if (!toText.isEmpty()) {
            try {
                to = LocalDate.parse(toText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Enter the to-date as YYYY-MM-DD.");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("The to-date cannot be before the from-date.");
            }
        }
        return new Checked(grade, new BigDecimal(raw).setScale(2), from, to);
    }

    /** 404 when the sheet does not exist. */
    private static void requireSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
        }
    }

    /**
     * Sets a checked rate as the newest version of the grade's rate for its from-date (the one it
     * replaces kept as an older version), and writes RATE_SET. Answers its version number.
     */
    private static int apply(Context ctx, String sheet, Checked rate) throws SQLException {
        String grade = rate.grade();
        BigDecimal pct = rate.pct();
        LocalDate from = rate.from();
        LocalDate to = rate.to();
        int version;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Locks the sheet's row until commit, so two users setting the same grade and
                // from-date at once leave one rate, not two; 404 when the sheet does not exist.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                GradeController.refuseUnknown(c, sheet, grade);
                // The rate it replaces, if any, is kept as an older version; the rate row becomes
                // the newest version, one more than it.
                version = 1;
                // Forward-only (a from-date on or after the sheet's today): it applies only to the
                // claims added after this point in the order claims are added.
                Long forwardAfter = null;
                if (from != null && !from.isBefore(SheetController.today(c, sheet))) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT NEXT VALUE FOR claim_added_seq");
                            ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        forwardAfter = rs.getLong(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, forward_after)"
                                + " SELECT sheet_id, grade, from_date, version, pct, to_date, forward_after FROM rate"
                                + " WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, from == null ? null : Date.valueOf(from), java.sql.Types.DATE);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT MAX(version) FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, from == null ? null : Date.valueOf(from), java.sql.Types.DATE);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getObject(1) != null) {
                            version = rs.getInt(1) + 1;
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, from == null ? null : Date.valueOf(from), java.sql.Types.DATE);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, forward_after) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setBigDecimal(3, pct);
                    ps.setObject(4, from == null ? null : Date.valueOf(from), java.sql.Types.DATE);
                    ps.setObject(5, to == null ? null : Date.valueOf(to), java.sql.Types.DATE);
                    ps.setInt(6, version);
                    ps.setObject(7, forwardAfter, java.sql.Types.BIGINT);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
        List<String> fields = new ArrayList<>(List.of("grade=" + grade, "rate=" + pct.toPlainString()));
        if (from != null) {
            fields.add("from=" + from);
        }
        if (to != null) {
            fields.add("to=" + to);
        }
        Audit.change("RATE_SET", sheet, Audit.user(ctx), fields.toArray(String[]::new));
        return version;
    }

    /**
     * The grade's rate for a claim dated {@code date} that was added as {@code added} (its place in
     * the order claims are added): as {@link #pctOn}, but each rate is taken at its newest version
     * that applies to the claim (a forward-only version applies only to claims added after it was
     * saved); a from-date with no version that applies to the claim is passed by.
     */
    static BigDecimal pctFor(Connection c, String sheet, String grade, LocalDate date, long added) throws SQLException {
        BigDecimal own = ownPctFor(c, sheet, grade, date, added);
        if (own != null) {
            return own;
        }
        List<String> parents = ancestors(c, sheet);
        if (parents.isEmpty()) {
            return null;
        }
        try (Connection p = Database.primary().getConnection()) {
            for (String parent : parents) {
                BigDecimal pct = ownPctFor(p, parent, grade, date, added);
                if (pct != null) {
                    return pct;
                }
            }
        }
        return null;
    }

    /** The sheet's own rate for the grade for a claim dated {@code date} and added as {@code added}. */
    private static BigDecimal ownPctFor(Connection c, String sheet, String grade, LocalDate date, long added)
            throws SQLException {
        String cols = " from_date, version, pct, to_date, forward_after FROM ";
        String where = " WHERE sheet_id = ? AND grade = ? AND (from_date IS NULL OR from_date <= ?)";
        try (PreparedStatement ps = c.prepareStatement("SELECT pct, to_date, forward_after FROM ("
                + "SELECT" + cols + "rate" + where + " UNION ALL SELECT" + cols + "rate_version" + where
                + ") v ORDER BY from_date DESC NULLS LAST, version DESC")) {
            for (int i = 0; i < 2; i++) {
                ps.setString(3 * i + 1, sheet);
                ps.setString(3 * i + 2, grade);
                ps.setDate(3 * i + 3, Date.valueOf(date));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long after = rs.getLong(3);
                    if (!rs.wasNull() && added <= after) {
                        continue;
                    }
                    Date to = rs.getDate(2);
                    return to == null || !to.toLocalDate().isBefore(date) ? rs.getBigDecimal(1) : null;
                }
                return null;
            }
        }
    }

    /** How many levels of parent sheets a grade with no rate in force looks up. */
    static final int PARENT_LEVELS = 3;

    /** Whether the grade has a rate in force on the date, on the sheet or a parent ({@link #pctOn}). */
    static boolean hasRate(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        return pctOn(c, sheet, grade, date) != null;
    }

    /**
     * The grade's rate in force on the date: the sheet's own (the latest from-date on or before it,
     * not ended before it); with none, its parent's, then the parent's parent's, up to
     * {@value #PARENT_LEVELS} levels up; then, for a cloned sheet, the sheet it was cloned from and
     * so on ({@link #ancestors}). Null when none of them has one. The sheet itself is read through
     * {@code c} (as of a date, its copy); the others as they are now.
     */
    static BigDecimal pctOn(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        BigDecimal own = ownPctOn(c, sheet, grade, date);
        if (own != null) {
            return own;
        }
        List<String> parents = ancestors(c, sheet);
        if (parents.isEmpty()) {
            return null;
        }
        try (Connection p = Database.primary().getConnection()) {
            for (String parent : parents) {
                BigDecimal pct = ownPctOn(p, parent, grade, date);
                if (pct != null) {
                    return pct;
                }
            }
        }
        return null;
    }

    /**
     * The sheets a grade with no rate in force on the sheet looks to, in order: the sheet's parent,
     * its parent's parent ... up to {@value #PARENT_LEVELS} levels; then, for a sheet that was
     * cloned, the sheet it was cloned from, that sheet's parents, and its own source, and so on.
     * The sheet itself is read through {@code c}; the others as they are now.
     */
    static List<String> ancestors(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        String parent = SettingsController.parent(c, sheet);
        String source = clonedFrom(c, sheet);
        if (parent == null && source == null) {
            return out;
        }
        try (Connection p = Database.primary().getConnection()) {
            String at = sheet;
            while (true) {
                int levels = 0;
                while (parent != null && levels < PARENT_LEVELS && !parent.equals(sheet) && !out.contains(parent)) {
                    out.add(parent);
                    levels++;
                    parent = SettingsController.parent(p, parent);
                }
                if (source == null || source.equals(sheet) || out.contains(source)) {
                    return out;
                }
                out.add(source);
                at = source;
                parent = SettingsController.parent(p, at);
                source = clonedFrom(p, at);
            }
        }
    }

    /** The sheet the sheet was cloned from; null when it was not cloned. */
    static String clonedFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cloned_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's own rate for the grade in force on the date; null when none. */
    private static BigDecimal ownPctOn(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pct, to_date FROM rate WHERE sheet_id = ? AND grade = ? AND (from_date IS NULL OR from_date <= ?)"
                        + " ORDER BY from_date DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Date to = rs.getDate(2);
                return to == null || !to.toLocalDate().isBefore(date) ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /**
     * GET /api/sheets/{id}/rates/inherited — the rates of the sheets the sheet looks to ({@link #ancestors}), nearest first (parents up to
     * {@value #PARENT_LEVELS} levels), each with its sheet id and its rates as {@link #list} gives.
     */
    public static void inherited(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Inherited> out = new ArrayList<>();
        List<String> parents;
        try (Connection c = Database.dataSource().getConnection()) {
            parents = ancestors(c, sheet);
        }
        if (!parents.isEmpty()) {
            try (Connection p = Database.primary().getConnection()) {
                for (String parent : parents) {
                    out.add(new Inherited(parent, rates(p, parent)));
                }
            }
        }
        ctx.json(out);
    }

    private static List<Rate> rates(Connection c, String sheet) throws SQLException {
        java.util.Map<String, List<Version>> older = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, from_date, version, pct, to_date, forward_after FROM rate_version WHERE sheet_id = ?"
                        + " ORDER BY version DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date to = rs.getDate(5);
                    older.computeIfAbsent(rs.getString(1) + "|" + rs.getDate(2), k -> new ArrayList<>())
                            .add(new Version(rs.getInt(3), rs.getBigDecimal(4).setScale(2).toPlainString(),
                                    to == null ? null : to.toLocalDate().toString(), (Long) rs.getObject(6, Long.class)));
                }
            }
        }
        List<Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date, version, forward_after FROM rate WHERE sheet_id = ? ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString(), rs.getInt(5),
                            (Long) rs.getObject(6, Long.class),
                            older.getOrDefault(rs.getString(1) + "|" + from, List.of())));
                }
            }
        }
        return out;
    }

    /** A parent sheet's rates. */
    public record Inherited(String sheet, List<Rate> rates) {
    }

    public record ImportRequest(String text) {
    }

    public record WithdrawRequest(String grade, String from) {
    }

    public record RateRequest(String grade, String pct, String from, String to) {
    }

    /**
     * A rate; {@code from} is null for a rate that applies from the beginning of time, {@code to}
     * null for one that applies with no end (else it applies through that date); {@code version} its
     * version count (the newest version, in force; 1 for a rate never replaced); {@code forwardAfter}
     * null when it applies to every claim, else it applies only to claims added after it (a claim's
     * {@code added} greater); {@code older} its older versions, newest first.
     */
    public record Rate(String grade, String pct, String from, String to, int version, Long forwardAfter,
            List<Version> older) {
    }

    /**
     * An older version of a rate (newest first in {@link Rate#older}); {@code forwardAfter} is null
     * for a version that applies to every claim, else it applies only to claims added after it.
     */
    public record Version(int version, String pct, String to, Long forwardAfter) {
    }
}
