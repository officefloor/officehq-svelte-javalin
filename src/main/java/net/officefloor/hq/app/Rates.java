package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The rates a sheet goes by. A sheet may name a parent sheet ({@code parent}, see
 * {@link SettingsController}): when a grade has no rate in force on a date on the sheet, the parent's
 * rate for that grade and date is used, then the parent's parent, up to {@link #LEVELS} levels up.
 * When none of those has one in force, a sheet that was cloned goes by the sheet it was cloned from
 * (its {@code source}): that sheet's own, then its parents', then its own source's, and so on.
 */
public final class Rates {

    /** How many levels up a sheet's rates are looked for. */
    static final int LEVELS = 3;

    private Rates() {
    }

    /** The sheet's parent as set; null when none (or the sheet was never loaded). */
    static String parent(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent_id FROM sheet_parent WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet the sheet was cloned from; null when it was not cloned. */
    static String source(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT source_id FROM sheet_source WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The sheets whose rates the sheet falls back on, in the order they are looked at (the sheet itself
     * left out): its ancestors (up to {@link #LEVELS}), then the sheet it was cloned from and that
     * sheet's ancestors, then that sheet's source, and so on. Each sheet appears once.
     */
    static List<String> chain(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add(sheet);
        String at = sheet;
        while (true) {
            for (String a : ancestors(c, at, LEVELS)) {
                if (seen.add(a)) {
                    out.add(a);
                }
            }
            String src = source(c, at);
            if (src == null || !seen.add(src)) {
                return out;
            }
            out.add(src);
            at = src;
        }
    }

    /** The sheet's ancestors, nearest first, up to {@code max} of them. */
    static List<String> ancestors(Connection c, String sheet, int max) throws SQLException {
        List<String> chain = new ArrayList<>();
        String at = sheet;
        while (chain.size() < max) {
            String p = parent(c, at);
            if (p == null || p.equals(sheet) || chain.contains(p)) {
                break;
            }
            chain.add(p);
            at = p;
        }
        return chain;
    }

    /** Every grade's rates: the sheet's own (level 0) and those of the sheets of its {@link #chain} (level 1 on). */
    static Map<String, List<Rollup.Rate>> layered(Connection c, String sheet) throws SQLException {
        Map<String, List<Rollup.Rate>> rates = new HashMap<>();
        own(c, sheet, 0, rates);
        int level = 1;
        for (String other : chain(c, sheet)) {
            own(c, other, level++, rates);
        }
        return rates;
    }

    /**
     * The rates set on one sheet, added to {@code into} at a level: each rate's version in force, and
     * the older versions it replaced (a claim added before a forward-only version goes by the version
     * that applied to it, V86).
     */
    private static void own(Connection c, String sheet, int level, Map<String, List<Rollup.Rate>> into) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, from_date, pct, to_date, version, forward_seq FROM rate WHERE sheet_id = ? "
                        + "UNION ALL SELECT v.grade, v.from_date, v.pct, v.to_date, v.version, v.forward_seq FROM rate_version v "
                        + "JOIN rate r ON r.sheet_id = v.sheet_id AND r.grade = v.grade "
                        + "AND r.from_date IS NOT DISTINCT FROM v.from_date AND v.version < r.version WHERE v.sheet_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date from = rs.getDate(2);
                    java.sql.Date to = rs.getDate(4);
                    long after = rs.getLong(6);
                    into.computeIfAbsent(rs.getString(1).trim(), g -> new ArrayList<>())
                            .add(new Rollup.Rate(from == null ? null : from.toLocalDate(),
                                    to == null ? null : to.toLocalDate(), rs.getBigDecimal(3), level,
                                    rs.wasNull() ? null : after, rs.getInt(5)));
                }
            }
        }
    }

    /** The grade's rate in force on the date for the sheet, its own else its ancestors'; null when none is. */
    static BigDecimal on(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        if (grade == null || date == null) {
            return null;
        }
        return Rollup.rateOn(layered(c, sheet).getOrDefault(grade.trim(), List.of()), date);
    }

    /** {@link #on} for a claim added with the number {@code added} (V86): forward-only rates saved after it are left out. */
    static BigDecimal on(Connection c, String sheet, String grade, LocalDate date, Long added) throws SQLException {
        if (grade == null || date == null) {
            return null;
        }
        return Rollup.rateFor(layered(c, sheet).getOrDefault(grade.trim(), List.of()), date, added);
    }

    /** {@link #on(Connection, String, String, LocalDate, Long)} for queries: {@code RATE_FOR(sheet, grade, date, added_seq)} (V86). */
    public static BigDecimal rateFor(Connection c, String sheet, String grade, java.sql.Date date, Long added) throws SQLException {
        return on(c, sheet, grade, date == null ? null : date.toLocalDate(), added);
    }

    /** {@link #on} for queries: the database function {@code RATE_ON(sheet, grade, date)} (V67). */
    public static BigDecimal rateOn(Connection c, String sheet, String grade, java.sql.Date date) throws SQLException {
        return on(c, sheet, grade, date == null ? null : date.toLocalDate());
    }
}
