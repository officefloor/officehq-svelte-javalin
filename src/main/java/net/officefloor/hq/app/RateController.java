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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's rates for each grade: a percent (0.00 or more, up to two decimals, below 100000), each
 * from a date (or from the beginning of time). A claim's due is its amount times the rate of its
 * person's grade in force on the claim's date (the latest from-date on or before it, through its to-date
 * when it has one: after it no rate is in force), divided by 100; that is worked out by
 * the screen from the rates and claims it loads, except for a settled claim, whose due was fixed
 * when it was settled (ClaimController).
 * <p>
 * A sheet may name a parent sheet (the parent setting, see SettingController). When a grade has no
 * rate in force on a date on the sheet, the parent's rate for that grade and date is used, then the
 * parent's parent, up to three levels up ({@link Chain}). The parent links are read as they stand
 * now, even while the sheet is shown as of a date; the ancestors' rates then are those each stood
 * with at the end of that date (see SheetHistory). When a grade has no rate in force on a date on
 * the sheet nor on its parents, a sheet that was cloned takes the rate of the sheet it was cloned
 * from, then that sheet's parents and source, and so on ({@link #rateSources}).
 */
public final class RateController {

    private static final Pattern RATE = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    record RateInput(String grade, String rate, String from, String to) {
    }

    /**
     * A rate as the client sees it: the grade, the percent with two decimals and the from-date
     * (yyyy-mm-dd, or null when it applies from the beginning of time) and the to-date (yyyy-mm-dd, or
     * null when it has no end).
     */
    record Rate(String grade, String rate, String from, String to, int version, Long after, List<Older> older) {
    }

    /**
     * An older version of a rate (one a newer version replaced), for the claims a newer forward-only
     * version does not apply to: its percent, to-date and the sequence number it applies after (null:
     * to every claim).
     */
    record Older(int version, String rate, String to, Long after) {
    }

    /** GET /api/sheets/{id}/rates -> [{grade, rate, from, to}] by grade, then from-date (undated first). */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Rate> rates;
        try (Connection c = Database.dataSource().getConnection()) {
            rates = toRates(allRows(c, null, sheet));
        }
        ctx.json(rates);
    }

    /**
     * PUT /api/sheets/{id}/rates {grade, rate, from, to} -> {grade, rate, from, to}: sets the grade's
     * rate from the date given (or from the beginning of time with none) through the to-date given (or
     * with no end; a to-date before the from-date is refused), replacing the rate the grade
     * already has for that from-date.
     */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RateInput in = ctx.bodyAsClass(RateInput.class);
        Parsed r = parse(in == null ? null : in.grade(), in == null ? null : in.rate(),
                in == null ? null : in.from(), in == null ? null : in.to());
        SheetController.today(sheet); // refuses an unknown sheet
        Rate saved;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                GradeController.refuseIfUnknown(c, sheet, r.grade());
                store(c, sheet, user, r);
                saved = rateOf(c, sheet, r.grade(), r.from());
            }
        }
        ctx.json(saved);
    }

    /**
     * The rates as the client sees them, by grade then from-date (undated first): the newest version
     * of each, carrying the older versions of the same grade and from-date, newest first.
     */
    private static List<Rate> toRates(List<Row> all) {
        java.util.Map<String, Row> newest = new java.util.HashMap<>();
        for (Row r : all) {
            newest.merge(r.grade() + "|" + r.from(), r, (a, b) -> a.version() >= b.version() ? a : b);
        }
        List<Row> older = all.stream().filter(r -> newest.get(r.grade() + "|" + r.from()) != r).toList();
        return newest.values().stream()
                .sorted(java.util.Comparator.comparing(Row::grade)
                        .thenComparing(Row::from, java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())))
                .map(r -> new Rate(r.grade(), pct(r.rate()), r.from() == null ? null : r.from().toString(),
                        r.to() == null ? null : r.to().toString(), r.version(), r.after(),
                        older.stream()
                                .filter(o -> o.grade().equals(r.grade()) && java.util.Objects.equals(o.from(), r.from()))
                                .sorted(java.util.Comparator.comparingInt(Row::version).reversed())
                                .map(o -> new Older(o.version(), pct(o.rate()), o.to() == null ? null : o.to().toString(), o.after()))
                                .toList()))
                .toList();
    }

    /** The grade's rates (newest versions, with their older ones) as the client sees them. */
    private static Rate rateOf(Connection c, String sheet, String grade, LocalDate from) throws SQLException {
        return toRates(allRows(c, null, sheet)).stream()
                .filter(r -> r.grade().equals(grade) && java.util.Objects.equals(r.from(), from == null ? null : from.toString()))
                .findFirst().orElseThrow();
    }

    /** A rate checked by the rate form's rules: from and to null when blank. */
    record Parsed(String grade, BigDecimal rate, LocalDate from, LocalDate to) {
    }

    /** Checks a rate by the rate form's rules, refusing one that breaks them. */
    private static Parsed parse(String gradeIn, String rateIn, String fromIn, String toIn) {
        String grade = gradeIn == null ? "" : gradeIn.trim();
        String text = rateIn == null ? "" : rateIn.trim();
        String fromText = fromIn == null ? "" : fromIn.trim();
        String toText = toIn == null ? "" : toIn.trim();
        if (!GradeController.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        if (!RATE.matcher(text).matches()) {
            throw new BadRequestResponse("rate must be a percent 0.00 or more with up to two decimals");
        }
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            from = SheetController.parseDate(fromText);
            if (from == null) {
                throw new BadRequestResponse("from must be a date yyyy-mm-dd");
            }
        }
        LocalDate to = null;
        if (!toText.isEmpty()) {
            to = SheetController.parseDate(toText);
            if (to == null) {
                throw new BadRequestResponse("to must be a date yyyy-mm-dd");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("to must not be before from");
            }
        }
        return new Parsed(grade, new BigDecimal(text).setScale(2), from, to);
    }

    /**
     * Stores a checked rate as the newest version of the grade's rate for that from-date (the value it
     * replaces kept as an older version), and writes RATE_SET and the ROLLUP/TOTALS lines that follow.
     * The caller holds the Audit lock. Returns the new version number (1 for a first rate).
     */
    private static int store(Connection c, String sheet, String user, Parsed r) throws SQLException {
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        Date from = r.from() == null ? null : Date.valueOf(r.from());
        int version;
        LocalDate today = SheetController.today(sheet);
        // forward-only (from on or after the sheet's today): applies only to claims added from now on
        Long after = null;
        if (r.from() != null && today != null && !r.from().isBefore(today)) {
            try (PreparedStatement ps = c.prepareStatement("SELECT NEXT VALUE FOR entry_seq");
                    ResultSet rs = ps.executeQuery()) {
                rs.next();
                after = rs.getLong(1);
            }
        }
        c.setAutoCommit(false);
        try {
            Integer current = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setString(2, r.grade());
                ps.setDate(3, from);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        current = rs.getInt(1);
                    }
                }
            }
            if (current == null) {
                version = 1;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, rate, from_date, to_date, version, after_seq) VALUES (?, ?, ?, ?, ?, 1, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, r.grade());
                    ps.setBigDecimal(3, r.rate());
                    ps.setDate(4, from);
                    ps.setDate(5, r.to() == null ? null : Date.valueOf(r.to()));
                    ps.setObject(6, after);
                    ps.executeUpdate();
                }
            } else {
                version = current + 1;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate_version (sheet_id, grade, from_date, version, rate, to_date, after_seq) "
                                + "SELECT sheet_id, grade, from_date, version, rate, to_date, after_seq FROM rate "
                                + "WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, r.grade());
                    ps.setDate(3, from);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE rate SET rate = ?, to_date = ?, version = ?, after_seq = ? "
                                + "WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setBigDecimal(1, r.rate());
                    ps.setDate(2, r.to() == null ? null : Date.valueOf(r.to()));
                    ps.setInt(3, version);
                    ps.setObject(4, after);
                    ps.setString(5, sheet);
                    ps.setString(6, r.grade());
                    ps.setDate(7, from);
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
        Audit.record("RATE_SET sheet=" + sheet + " by=" + user + " grade=" + r.grade() + " rate=" + pct(r.rate())
                + (r.from() == null ? "" : " from=" + r.from()) + (r.to() == null ? "" : " to=" + r.to()));
        Rollup.record(c, sheet, user, before);
        return version;
    }

    record WithdrawInput(String grade, String from) {
    }

    /** The rate left for the grade and from-date after a withdraw: the version before, or null when it is gone. */
    record Withdrawn(Rate rate) {
    }

    /**
     * POST /api/sheets/{id}/rates/withdraw {grade, from} -> {rate}: a steward withdraws the newest
     * version of the grade's rate for that from-date (blank: from the beginning of time). The version
     * before it, when there is one, applies again (rate is it); with none the rate is gone (rate is
     * null). Writes RATE_WITHDRAWN and the ROLLUP/TOTALS lines that follow. Refused (400/404/409),
     * writing nothing, for anyone but a steward or a rate that does not exist.
     */
    public static void withdraw(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        WithdrawInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(WithdrawInput.class);
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        String fromText = in == null || in.from() == null ? "" : in.from().trim();
        if (!GradeController.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("grade must be one of the sheet's grades");
        }
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            from = SheetController.parseDate(fromText);
            if (from == null) {
                throw new BadRequestResponse("from must be a date yyyy-mm-dd");
            }
        }
        SheetController.today(sheet); // refuses an unknown sheet
        Date fromDate = from == null ? null : Date.valueOf(from);
        Rate left;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("only a steward can withdraw a rate");
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                boolean restored;
                c.setAutoCommit(false);
                try {
                    Integer current = null;
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT version FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? FOR UPDATE")) {
                        ps.setString(1, sheet);
                        ps.setString(2, grade);
                        ps.setDate(3, fromDate);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                current = rs.getInt(1);
                            }
                        }
                    }
                    if (current == null) {
                        throw new NotFoundResponse("no such rate");
                    }
                    Integer prior = null;
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT MAX(version) FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, grade);
                        ps.setDate(3, fromDate);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                prior = (Integer) rs.getObject(1, Integer.class);
                            }
                        }
                    }
                    restored = prior != null;
                    if (restored) {
                        try (PreparedStatement ps = c.prepareStatement(
                                "UPDATE rate r SET (rate, to_date, version, after_seq) = (SELECT v.rate, v.to_date, v.version, v.after_seq "
                                        + "FROM rate_version v WHERE v.sheet_id = ? AND v.grade = ? AND v.from_date IS NOT DISTINCT FROM ? AND v.version = ?) "
                                        + "WHERE r.sheet_id = ? AND r.grade = ? AND r.from_date IS NOT DISTINCT FROM ?")) {
                            ps.setString(1, sheet);
                            ps.setString(2, grade);
                            ps.setDate(3, fromDate);
                            ps.setInt(4, prior);
                            ps.setString(5, sheet);
                            ps.setString(6, grade);
                            ps.setDate(7, fromDate);
                            ps.executeUpdate();
                        }
                        try (PreparedStatement ps = c.prepareStatement(
                                "DELETE FROM rate_version WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ? AND version = ?")) {
                            ps.setString(1, sheet);
                            ps.setString(2, grade);
                            ps.setDate(3, fromDate);
                            ps.setInt(4, prior);
                            ps.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement ps = c.prepareStatement(
                                "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                            ps.setString(1, sheet);
                            ps.setString(2, grade);
                            ps.setDate(3, fromDate);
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
                Audit.record("RATE_WITHDRAWN sheet=" + sheet + " by=" + user + " grade=" + grade
                        + (from == null ? "" : " from=" + from));
                Rollup.record(c, sheet, user, before);
                left = restored ? rateOf(c, sheet, grade, from) : null;
            }
        }
        ctx.json(new Withdrawn(left));
    }

    record ImportInput(String text) {
    }

    /**
     * POST /api/sheets/{id}/rates/import {text} -> {set, rates}: lines of grade,rate,from,to (the last
     * two may be absent or blank; blank lines are skipped). Every line is checked by the rate form's
     * rules first; with any failing (or no line at all) nothing is set. Otherwise each is set in order
     * exactly as the rate form would set it.
     */
    public static void importRates(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        ImportInput in = ctx.bodyAsClass(ImportInput.class);
        String text = in == null || in.text() == null ? "" : in.text();
        List<Parsed> parsed = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split(",", -1);
            if (f.length < 2 || f.length > 4) {
                throw new BadRequestResponse("each line is grade,rate,from,to");
            }
            parsed.add(parse(f[0], f[1], f.length > 2 ? f[2] : "", f.length > 3 ? f[3] : ""));
        }
        if (parsed.isEmpty()) {
            throw new BadRequestResponse("paste at least one line of grade,rate,from,to");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        List<Rate> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                for (Parsed r : parsed) {
                    GradeController.refuseIfUnknown(c, sheet, r.grade());
                }
                for (Parsed r : parsed) {
                    store(c, sheet, user, r);
                    out.add(rateOf(c, sheet, r.grade(), r.from()));
                }
            }
        }
        ctx.json(java.util.Map.of("set", out.size(), "rates", out));
    }

    /** How many levels up a sheet's rates are looked for: the parent, its parent, and its parent. */
    static final int LEVELS = 3;

    /**
     * A stored rate version: null from for the beginning of time, null to for no end; after is the
     * sequence number of a forward-only version (it applies only to claims added after it, whose
     * added_seq is greater), null for one that applies to every claim.
     */
    record Row(String grade, BigDecimal rate, LocalDate from, LocalDate to, int version, Long after) {

        /** Whether this version applies to a claim added with the given sequence number. */
        boolean appliesTo(long added) {
            return after == null || added > after;
        }
    }

    /** A claim's sequence number for the rate in force regardless of forward-only rates (a claim added now). */
    static final long IN_FORCE = Long.MAX_VALUE;

    /** The rates of a sheet and of its ancestors (up to {@link #LEVELS} up), the sheet's own first. */
    record Chain(List<List<Row>> levels) {

        /** The rate of the grade in force on a date: the sheet's own, else the nearest ancestor's; null with none. */
        BigDecimal on(String grade, LocalDate date) {
            return on(grade, date, IN_FORCE);
        }

        /**
         * The rate of the grade that applies on a date to a claim added with the given sequence
         * number: as {@link #on(String, LocalDate)}, of the rate versions that apply to it (for each
         * grade and from-date, the newest one that is not forward-only or was saved before the claim
         * was added).
         */
        BigDecimal on(String grade, LocalDate date, long added) {
            if (grade == null || date == null) {
                return null;
            }
            for (List<Row> all : levels) {
                List<Row> rows = applying(all, added);
                Row r = wouldApply(rows, grade, date);
                if (r != null && (r.to() == null || !date.isAfter(r.to()))) {
                    return r.rate();
                }
            }
            return null;
        }

        /** Whether no rate is in force on the date, while one that would apply (on some level) has ended. */
        boolean ended(String grade, LocalDate date) {
            return ended(grade, date, IN_FORCE);
        }

        /** {@link #ended(String, LocalDate)} for a claim added with the given sequence number. */
        boolean ended(String grade, LocalDate date, long added) {
            if (grade == null || date == null || on(grade, date, added) != null) {
                return false;
            }
            for (List<Row> rows : levels) {
                if (wouldApply(applying(rows, added), grade, date) != null) {
                    return true;
                }
            }
            return false;
        }

        /** Of every version, for each grade and from-date the newest that applies to the claim. */
        private static List<Row> applying(List<Row> rows, long added) {
            java.util.Map<String, Row> newest = new java.util.HashMap<>();
            for (Row r : rows) {
                if (!r.appliesTo(added)) {
                    continue;
                }
                newest.merge(r.grade() + "|" + r.from(), r, (a, b) -> a.version() >= b.version() ? a : b);
            }
            return new ArrayList<>(newest.values());
        }

        /** The grade's rate with the latest from-date on or before the date (ended or not); null with none. */
        private static Row wouldApply(List<Row> rows, String grade, LocalDate date) {
            Row found = null;
            for (Row r : rows) {
                if (!r.grade().equals(grade) || (r.from() != null && r.from().isAfter(date))) {
                    continue;
                }
                if (found == null || (r.from() != null && (found.from() == null || r.from().isAfter(found.from())))) {
                    found = r;
                }
            }
            return found;
        }
    }

    /** The sheet's rate chain: its own rates (in the connection's schema), then each ancestor's. */
    static Chain chain(Connection c, String sheet) throws SQLException {
        List<List<Row>> levels = new ArrayList<>();
        levels.add(allRows(c, null, sheet));
        for (String ancestor : rateSources(c, sheet)) {
            levels.add(ancestorRows(c, ancestor));
        }
        return new Chain(levels);
    }

    /**
     * An ancestor's rates: as they stand, or, while the request is shown as of a date before the
     * ancestor's today, as the ancestor's latest copy on or before that date holds them (none without
     * one: nothing had been done on the ancestor yet then, as {@link SheetHistory#view} has it).
     */
    private static List<Row> ancestorRows(Connection c, String ancestor) throws SQLException {
        LocalDate asOf = AsOfView.asOf();
        if (asOf == null) {
            return allRows(c, "PUBLIC", ancestor);
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, ancestor);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return List.of();
                }
                Date today = rs.getDate(1);
                if (today != null && !asOf.isBefore(today.toLocalDate())) {
                    return allRows(c, "PUBLIC", ancestor);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT schema_name FROM PUBLIC.sheet_snapshot WHERE sheet_id = ? AND as_of <= ? "
                        + "AND schema_name IS NOT NULL ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, ancestor);
            ps.setDate(2, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                // without one nothing had been done on the ancestor yet then (see SheetHistory#view)
                return rs.next() ? allRows(c, rs.getString(1), ancestor) : List.of();
            }
        }
    }

    /**
     * The sheet's ancestors, nearest first, up to the given number of levels: its parent, then each
     * parent's parent (all read live); a repeat ends the list.
     */
    static List<String> ancestors(Connection c, String sheet, int levels) throws SQLException {
        List<String> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        seen.add(sheet);
        String parent = parentOf(c, sheet);
        while (parent != null && out.size() < levels && seen.add(parent)) {
            out.add(parent);
            parent = parentOf(c, parent);
        }
        return out;
    }

    /**
     * The sheets whose rates a grade with no rate of the sheet's own takes, nearest first: its
     * ancestors (up to {@link #LEVELS} up), then, for a sheet that was cloned, the sheet it was cloned
     * from and that sheet's own such sheets (its ancestors, then its source, and so on); all read live,
     * a repeat left out.
     */
    static List<String> rateSources(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        seen.add(sheet);
        String at = sheet;
        while (at != null) {
            for (String a : ancestors(c, at, LEVELS)) {
                if (seen.add(a)) {
                    out.add(a);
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

    /** The sheet a sheet was cloned from (live); null for one that was not cloned. */
    static String clonedFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cloned_from FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's parent as it stands now (live, even while shown as of a date); null with none. */
    static String parentOf(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_value FROM PUBLIC.sheet_setting WHERE sheet_id = ? AND setting_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, SettingController.PARENT);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** A sheet's rate versions in a schema: the newest of each, then the older ones. */
    private static List<Row> allRows(Connection c, String schema, String sheet) throws SQLException {
        String prefix = schema == null ? "" : schema + ".";
        List<Row> rows = new ArrayList<>(rows(c, prefix + "rate", sheet));
        rows.addAll(rows(c, prefix + "rate_version", sheet));
        return rows;
    }

    private static List<Row> rows(Connection c, String table, String sheet) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, rate, from_date, to_date, version, after_seq FROM " + table + " WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    rows.add(new Row(rs.getString(1), rs.getBigDecimal(2),
                            from == null ? null : from.toLocalDate(), to == null ? null : to.toLocalDate(), rs.getInt(5),
                            (Long) rs.getObject(6, Long.class)));
                }
            }
        }
        return rows;
    }

    /**
     * GET /api/sheets/{id}/rates/inherited -> [[{grade, rate, from, to}]]: the rates of each sheet
     * the sheet takes rates from, nearest first ({@link #rateSources}): its ancestors (up to three
     * levels up), then the sheet it was cloned from and so on; empty with neither.
     */
    public static void inherited(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<List<Rate>> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            for (String ancestor : rateSources(c, sheet)) {
                out.add(toRates(ancestorRows(c, ancestor)));
            }
        }
        ctx.json(out);
    }

    private static String pct(BigDecimal rate) {
        return rate.setScale(2).toPlainString();
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
