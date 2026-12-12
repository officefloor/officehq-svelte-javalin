package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Date;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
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
 * {@value #LEVELS} levels up; then, for a sheet that was cloned, the rates of the sheet it was cloned
 * from (its own, its parents', its source's, and so on: {@link #rateSheets}) ({@link Chain}).
 * <p>
 * A rate is kept as versions: the {@code rate} table holds the newest version for each grade and
 * from-date (the one in force), with its version number; the ones it replaced are kept in
 * {@code rate_version}.
 */
public final class RateController {

    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?|\\.\\d{1,2}");

    /** How many levels of parent sheets a rate is looked up through. */
    static final int LEVELS = 3;

    private RateController() {
    }

    /** One rate record of a sheet (its newest version): {@code from} null from the beginning of time,
     *  {@code to} null no end; {@code version} its version number; {@code after} for a forward-only
     *  rate the highest claim id when it was saved (it applies only to claims with a higher id), null
     *  when it applies to every claim; {@code older} its older versions, newest first. */
    record Entry(String grade, BigDecimal pct, LocalDate from, LocalDate to, int version, Long after,
            List<Entry> older) {

        /** Whether this version applies to the claim {@code claimId}. */
        boolean appliesTo(long claimId) {
            return after == null || claimId > after;
        }

        /** The version of this rate that applies to the claim {@code claimId}: this one, else the
         *  newest older one that does; null when none does. */
        Entry forClaim(long claimId) {
            if (appliesTo(claimId)) {
                return this;
            }
            for (Entry e : older) {
                if (e.appliesTo(claimId)) {
                    return e;
                }
            }
            return null;
        }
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
         *  null when no level has one. Forward-only rates count as any other. */
        BigDecimal on(String grade, LocalDate date) {
            return on(grade, date, null);
        }

        /** The grade's rate on {@code date} for the claim {@code claimId} (null: the rate in force,
         *  whatever claim): on each level, a forward-only rate saved after the claim was added is
         *  left out (its older version that applies to the claim, if any, taking its place). */
        BigDecimal on(String grade, LocalDate date, Long claimId) {
            for (List<Entry> all : levels) {
                List<Entry> level = claimId == null ? all : forClaim(all, claimId);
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
            own.add(new Entry(grade, pct, null, null, 1, null, List.of()));
            List<List<Entry>> out = new ArrayList<>(levels);
            out.set(0, own);
            return new Chain(out);
        }

        /** One level's rates as they apply to the claim {@code claimId}. */
        private static List<Entry> forClaim(List<Entry> level, long claimId) {
            List<Entry> out = new ArrayList<>();
            for (Entry e : level) {
                Entry v = e.forClaim(claimId);
                if (v != null) {
                    out.add(v);
                }
            }
            return out;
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

    /** The sheet a sheet was cloned from; null when it was not cloned (or there is no such sheet). */
    static String source(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT source_id FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The other sheets whose rates the sheet's figures take, in the order they are looked up: its
     * ancestors (up to {@value #LEVELS}), then, when it was cloned, the sheet it was cloned from and
     * that sheet's own rate sheets in turn. Each sheet at most once; never the sheet itself.
     */
    static List<String> rateSheets(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(sheet));
        String at = sheet;
        while (at != null) {
            for (String a : ancestors(c, at, LEVELS)) {
                if (seen.add(a)) {
                    out.add(a);
                }
            }
            at = source(c, at);
            if (at == null || !seen.add(at) || !exists(c, at)) {
                break;
            }
            out.add(at);
        }
        return out;
    }

    private static boolean exists(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** One sheet's own rate records, each with its older versions (those numbered below it), newest first. */
    static List<Entry> entries(Connection c, String sheet) throws SQLException {
        List<Entry> olderAll = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date, version, after_claim FROM rate_version WHERE sheet_id = ?"
                        + " ORDER BY version DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    olderAll.add(entry(rs, List.of()));
                }
            }
        }
        List<Entry> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date, version, after_claim FROM rate WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Entry head = entry(rs, List.of());
                    List<Entry> older = new ArrayList<>();
                    for (Entry o : olderAll) {
                        if (o.grade().equals(head.grade()) && Objects.equals(o.from(), head.from())
                                && o.version() < head.version()) {
                            older.add(o);
                        }
                    }
                    out.add(new Entry(head.grade(), head.pct(), head.from(), head.to(), head.version(), head.after(),
                            older));
                }
            }
        }
        return out;
    }

    private static Entry entry(ResultSet rs, List<Entry> older) throws SQLException {
        Date from = rs.getDate(3);
        Date to = rs.getDate(4);
        long after = rs.getLong(6);
        return new Entry(rs.getString(1), rs.getBigDecimal(2),
                from == null ? null : from.toLocalDate(), to == null ? null : to.toLocalDate(),
                rs.getInt(5), rs.wasNull() ? null : after, older);
    }

    /** The rates the sheet's figures take: its own, then its ancestors'. */
    static Chain chain(Connection c, String sheet) throws SQLException {
        List<List<Entry>> levels = new ArrayList<>();
        levels.add(entries(c, sheet));
        for (String a : rateSheets(c, sheet)) {
            levels.add(entries(c, a));
        }
        return new Chain(levels);
    }

    /**
     * GET /api/sheets/{id}/rates/inherited — the rates of the sheet's ancestors, one list per level,
     * nearest first (at most {@value #LEVELS}), then those of the sheet it was cloned from and its own
     * ({@link #rateSheets}); empty when it has none.
     */
    public static void inherited(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<List<Rate>> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            for (String a : rateSheets(c, sheet)) {
                List<Rate> level = new ArrayList<>();
                for (Entry e : entries(c, a)) {
                    level.add(Rate.of(e));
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
     * to-date (the last day it applies), or null when it has no end; {@code version} how many
     * versions it has (the newest, shown, being the one in force).
     */
    public record Rate(String grade, String pct, String from, String to, int version, Long after,
            List<Older> older) {

        static Rate of(Entry e) {
            List<Older> older = new ArrayList<>();
            for (Entry o : e.older()) {
                older.add(new Older(o.pct().setScale(2).toPlainString(), o.to() == null ? null : o.to().toString(),
                        o.after()));
            }
            return new Rate(e.grade(), e.pct().setScale(2).toPlainString(),
                    e.from() == null ? null : e.from().toString(), e.to() == null ? null : e.to().toString(),
                    e.version(), e.after(), older);
        }
    }

    /**
     * An older version of a rate (newest first): what a claim a newer forward-only version does not
     * apply to takes. {@code after}: as {@link Rate#after}.
     */
    public record Older(String pct, String to, Long after) {
    }

    /** GET /api/sheets/{id}/rates — the rates set on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Rate> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            List<Entry> all = entries(c, sheet);
            all.sort(Comparator.comparing(Entry::grade)
                    .thenComparing(Entry::from, Comparator.nullsFirst(Comparator.naturalOrder())));
            for (Entry e : all) {
                out.add(Rate.of(e));
            }
        }
        ctx.json(out);
    }

    /** A rate input that passed the rate form's rules. */
    record Valid(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
    }

    /** Checks a rate input with the rate form's rules; a refusal is a 400. */
    static Valid check(String rawGrade, String rawPct, String rawFrom, String rawTo) {
        String grade = rawGrade == null ? "" : rawGrade.trim();
        String raw = rawPct == null ? "" : rawPct.trim();
        String f = rawFrom == null ? "" : rawFrom.trim();
        String t = rawTo == null ? "" : rawTo.trim();
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("The rate must be a percent of 0.00 or more, with up to two decimals");
        }
        LocalDate from;
        try {
            from = f.isEmpty() ? null : LocalDate.parse(f);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The from-date must be yyyy-mm-dd");
        }
        LocalDate to;
        try {
            to = t.isEmpty() ? null : LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The to-date must be yyyy-mm-dd");
        }
        if (to != null && from != null && to.isBefore(from)) {
            throw new BadRequestResponse("The to-date cannot be before the from-date");
        }
        return new Valid(grade, new BigDecimal(raw).setScale(2), from, to);
    }

    /**
     * Sets a checked rate inside a transaction, replacing the grade's rate for the same from-date,
     * and writes RATE_SET then the figures it moved.
     */
    static Rate apply(Connection c, String sheet, String by, Valid v) throws SQLException {
        // Locks the sheet's row (404 when there is none), so two sets of the same rate at once
        // cannot both insert.
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Date from = v.from() == null ? null : Date.valueOf(v.from());
        // A from-date on or after the sheet's today makes it forward-only: it applies only to claims
        // added after now (with an id above the highest so far).
        Long after = null;
        if (v.from() != null && !v.from().isBefore(SheetController.today(c, sheet))) {
            try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(id), 0) FROM claim");
                    ResultSet rs = ps.executeQuery()) {
                rs.next();
                after = rs.getLong(1);
            }
        }
        // The version it replaces is kept as an older version; the new one takes the next number.
        int version;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date, after_claim)"
                        + " SELECT sheet_id, grade, from_date, version, pct, to_date, after_claim FROM rate"
                        + " WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, v.grade());
            ps.setDate(3, from);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(MAX(version), 0) FROM rate_version"
                        + " WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, v.grade());
            ps.setDate(3, from);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                version = rs.getInt(1) + 1;
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, v.grade());
            ps.setDate(3, from);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, after_claim)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, v.grade());
            ps.setBigDecimal(3, v.pct());
            ps.setDate(4, from);
            ps.setDate(5, v.to() == null ? null : Date.valueOf(v.to()));
            ps.setInt(6, version);
            if (after == null) {
                ps.setNull(7, java.sql.Types.BIGINT);
            } else {
                ps.setLong(7, after);
            }
            ps.executeUpdate();
        }
        Rate r = null;
        for (Entry e : entries(c, sheet)) {
            if (e.grade().equals(v.grade()) && Objects.equals(e.from(), v.from())) {
                r = Rate.of(e);
            }
        }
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
    }

    /**
     * POST /api/sheets/{id}/rates — sets the rate for a grade from a from-date (blank: from the
     * beginning of time) through an optional to-date (not before the from-date). When the grade already
     * has a rate for that from-date, the one it replaces is kept as an older version and the new one
     * is the next version, in force from then on.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        RateInput body = ctx.bodyAsClass(RateInput.class);
        Valid v = body == null ? check(null, null, null, null)
                : check(body.grade(), body.pct(), body.from(), body.to());
        Rate saved = Database.transaction(c -> {
            GradeController.requireGrade(c, sheet, v.grade());
            return apply(c, sheet, by, v);
        });
        ctx.json(saved);
    }

    public record WithdrawInput(String grade, String from) {
    }

    /**
     * POST /api/sheets/{id}/rates/withdraw — a steward withdraws the newest version of a grade's rate
     * for a from-date (blank: the rate from the beginning of time): the version before it, when there
     * is one, is in force again; with none the rate is gone. Writes RATE_WITHDRAWN then the figures it
     * moved. Answers the rate now in force for that grade and from-date, or null when it is gone.
     * Refused (403) for anyone but a steward, 404 when there is no such rate.
     */
    public static void withdraw(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        WithdrawInput body = ctx.bodyAsClass(WithdrawInput.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        String f = body == null || body.from() == null ? "" : body.from().trim();
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        LocalDate fromDate;
        try {
            fromDate = f.isEmpty() ? null : LocalDate.parse(f);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The from-date must be yyyy-mm-dd");
        }
        Date from = fromDate == null ? null : Date.valueOf(fromDate);
        Rate[] restored = new Rate[1];
        Database.transaction(c -> {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only a steward can withdraw a rate");
            }
            Rollup.Snapshot before = Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such rate");
                }
            }
            // The newest older version, when there is one, is in force again.
            Integer version = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT MAX(version) FROM rate_version"
                            + " WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    int v = rs.getInt(1);
                    version = rs.wasNull() ? null : v;
                }
            }
            if (version != null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, version, after_claim)"
                                + " SELECT sheet_id, grade, pct, from_date, to_date, version, after_claim"
                                + " FROM rate_version WHERE sheet_id = ? AND grade = ?"
                                + " AND from_date IS NOT DISTINCT FROM ? AND version = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setDate(3, from);
                    ps.setInt(4, version);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate_version WHERE sheet_id = ? AND grade = ?"
                                + " AND from_date IS NOT DISTINCT FROM ? AND version >= ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setDate(3, from);
                    ps.setInt(4, version);
                    ps.executeUpdate();
                }
                for (Entry e : entries(c, sheet)) {
                    if (e.grade().equals(grade) && Objects.equals(e.from(), fromDate)) {
                        restored[0] = Rate.of(e);
                    }
                }
            }
            List<String> fields = new ArrayList<>(List.of("grade=" + grade));
            if (fromDate != null) {
                fields.add("from=" + fromDate);
            }
            Audit.change("RATE_WITHDRAWN", sheet, by, fields.toArray(String[]::new));
            before.audit(c, by);
            return null;
        });
        ctx.json(new Withdrawn(restored[0]));
    }

    /** What a withdrawal leaves: the rate now in force for its grade and from-date; null when gone. */
    public record Withdrawn(Rate rate) {
    }

    public record ImportInput(String text) {
    }

    /** The rates set by an import, in the order of their lines. */
    public record Imported(int set, List<Rate> rates) {
    }

    /**
     * POST /api/sheets/{id}/rates-import — lines of {@code grade,rate,from,to} (from and to may be
     * absent or blank; blank lines are skipped). Every line is checked first with the rate form's
     * rules; when any fails nothing is set. Otherwise each line is set in order as the form sets it.
     */
    public static void importRates(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        ImportInput body = ctx.bodyAsClass(ImportInput.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<Valid> lines = new ArrayList<>();
        for (String raw : text.split("\\r?\\n")) {
            if (raw.isBlank()) {
                continue;
            }
            String[] parts = raw.split(",", -1);
            if (parts.length < 2 || parts.length > 4) {
                throw new BadRequestResponse("Each line must be grade,rate,from,to");
            }
            lines.add(check(parts[0], parts[1], parts.length > 2 ? parts[2] : "", parts.length > 3 ? parts[3] : ""));
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of grade,rate,from,to");
        }
        Imported done = Database.transaction(c -> {
            for (Valid v : lines) {
                GradeController.requireGrade(c, sheet, v.grade());
            }
            List<Rate> out = new ArrayList<>();
            for (Valid v : lines) {
                out.add(apply(c, sheet, by, v));
            }
            return new Imported(out.size(), out);
        });
        ctx.json(done);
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
        if (!GradeController.isCode(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("The rate must be a percent of 0.00 or more, with up to two decimals");
        }
        BigDecimal pct = new BigDecimal(raw).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            GradeController.requireGrade(c, sheet, grade);
            ctx.json(Rollup.preview(c, sheet, grade, pct));
        }
    }
}
