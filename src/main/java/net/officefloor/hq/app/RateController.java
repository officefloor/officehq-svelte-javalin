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
 * with at the end of that date (see SheetHistory).
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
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
    record Rate(String grade, String rate, String from, String to) {
    }

    /** GET /api/sheets/{id}/rates -> [{grade, rate, from, to}] by grade, then from-date (undated first). */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<Rate> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, rate, from_date, to_date FROM rate WHERE sheet_id = ? ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    rates.add(new Rate(rs.getString(1), pct(rs.getBigDecimal(2)),
                            from == null ? null : from.toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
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
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        String text = in == null || in.rate() == null ? "" : in.rate().trim();
        String fromText = in == null || in.from() == null ? "" : in.from().trim();
        String toText = in == null || in.to() == null ? "" : in.to().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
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
        BigDecimal rate = new BigDecimal(text).setScale(2);
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                c.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, grade);
                        ps.setDate(3, from == null ? null : Date.valueOf(from));
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO rate (sheet_id, grade, rate, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                        ps.setString(1, sheet);
                        ps.setString(2, grade);
                        ps.setBigDecimal(3, rate);
                        ps.setDate(4, from == null ? null : Date.valueOf(from));
                        ps.setDate(5, to == null ? null : Date.valueOf(to));
                        ps.executeUpdate();
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                Audit.record("RATE_SET sheet=" + sheet + " by=" + user + " grade=" + grade + " rate=" + pct(rate)
                        + (from == null ? "" : " from=" + from) + (to == null ? "" : " to=" + to));
                Rollup.record(c, sheet, user, before);
            }
        }
        ctx.json(new Rate(grade, pct(rate), from == null ? null : from.toString(),
                to == null ? null : to.toString()));
    }

    /** How many levels up a sheet's rates are looked for: the parent, its parent, and its parent. */
    static final int LEVELS = 3;

    /** A stored rate: null from for the beginning of time, null to for no end. */
    record Row(String grade, BigDecimal rate, LocalDate from, LocalDate to) {
    }

    /** The rates of a sheet and of its ancestors (up to {@link #LEVELS} up), the sheet's own first. */
    record Chain(List<List<Row>> levels) {

        /** The rate of the grade in force on a date: the sheet's own, else the nearest ancestor's; null with none. */
        BigDecimal on(String grade, LocalDate date) {
            if (grade == null || date == null) {
                return null;
            }
            for (List<Row> rows : levels) {
                Row r = wouldApply(rows, grade, date);
                if (r != null && (r.to() == null || !date.isAfter(r.to()))) {
                    return r.rate();
                }
            }
            return null;
        }

        /** Whether no rate is in force on the date, while one that would apply (on some level) has ended. */
        boolean ended(String grade, LocalDate date) {
            if (grade == null || date == null || on(grade, date) != null) {
                return false;
            }
            for (List<Row> rows : levels) {
                if (wouldApply(rows, grade, date) != null) {
                    return true;
                }
            }
            return false;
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
        levels.add(rows(c, "rate", sheet));
        for (String ancestor : ancestors(c, sheet, LEVELS)) {
            levels.add(ancestorRows(c, ancestor));
        }
        return new Chain(levels);
    }

    /**
     * An ancestor's rates: as they stand, or, while the request is shown as of a date before the
     * ancestor's today, as the ancestor's latest copy on or before that date holds them (none
     * without one).
     */
    private static List<Row> ancestorRows(Connection c, String ancestor) throws SQLException {
        LocalDate asOf = AsOfView.asOf();
        if (asOf == null) {
            return rows(c, "PUBLIC.rate", ancestor);
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, ancestor);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return List.of();
                }
                Date today = rs.getDate(1);
                if (today != null && !asOf.isBefore(today.toLocalDate())) {
                    return rows(c, "PUBLIC.rate", ancestor);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT schema_name FROM PUBLIC.sheet_snapshot WHERE sheet_id = ? AND as_of <= ? "
                        + "AND schema_name IS NOT NULL ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, ancestor);
            ps.setDate(2, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rows(c, rs.getString(1) + ".rate", ancestor) : List.of();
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

    private static List<Row> rows(Connection c, String table, String sheet) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, rate, from_date, to_date FROM " + table + " WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    rows.add(new Row(rs.getString(1), rs.getBigDecimal(2),
                            from == null ? null : from.toLocalDate(), to == null ? null : to.toLocalDate()));
                }
            }
        }
        return rows;
    }

    /**
     * GET /api/sheets/{id}/rates/inherited -> [[{grade, rate, from, to}]]: the rates of each ancestor
     * sheet, nearest first (up to three levels up); empty with no parent.
     */
    public static void inherited(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        List<List<Rate>> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            for (String ancestor : ancestors(c, sheet, LEVELS)) {
                out.add(ancestorRows(c, ancestor).stream()
                        .map(r -> new Rate(r.grade(), pct(r.rate()), r.from() == null ? null : r.from().toString(),
                                r.to() == null ? null : r.to().toString()))
                        .toList());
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
