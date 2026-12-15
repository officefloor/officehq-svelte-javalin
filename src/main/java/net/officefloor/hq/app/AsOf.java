package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet as it stood at the end of a past day: every change made while the sheet's today was on or
 * before that day counts, every later change does not, and the day stands in for the sheet's today. Each
 * change that moves a figure is logged with the sheet's today when it was made ({@code made_on}): rates
 * ({@code rate_log}), dated settings ({@code setting_log}), dated grades ({@code grade_log}), holds, a
 * retirement ({@code person.retired_on}), a person's addition ({@code person.added_on}), a claim's status
 * ({@code claim_log}) and a claim's person, amount, date, due-by, deferral and statement binding
 * ({@code claim_version}).
 */
final class AsOf {

    private AsOf() {
    }

    /** A claim as it stood at the end of the day. */
    record Claim(long id, long personId, BigDecimal amount, LocalDate date, LocalDate dueBy, LocalDate deferredUntil,
            boolean stated, BigDecimal statedDue, String status, BigDecimal settledDue) {
        /** Whether it was deferred then: unbound, with a deferred-until date the day had not reached. */
        boolean deferred(LocalDate day) {
            return !stated && deferredUntil != null && deferredUntil.isAfter(day);
        }
    }

    /** Whether the person had been added by the end of {@code day}; false when there is no such person. */
    static boolean personExisted(Connection c, String sheet, long personId, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT added_on FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && !rs.getDate(1).toLocalDate().isAfter(day);
            }
        }
    }

    /** The sheet's rates at the end of {@code day}, by grade, then from-date (none first). */
    static List<Rollup.Rate> rates(Connection c, String sheet, LocalDate day) throws SQLException {
        List<Rollup.Rate> rates = new ArrayList<>(rates(c, sheet, day, 0));
        // the lineage named now (the parent and source are not dated), each with its rates at the end of the day
        try (Connection store = Database.usingScratch() ? Database.store().getConnection() : null) {
            Connection src = store != null ? store : c;
            List<String> chain = Rollup.lineage(src, sheet);
            for (int i = 0; i < chain.size(); i++) {
                rates.addAll(rates(src, chain.get(i), day, i + 1));
            }
        }
        return rates;
    }

    /** One sheet's own rates at the end of {@code day}, as kept on {@code level} (see {@link Rollup.Rate}). */
    static List<Rollup.Rate> rates(Connection c, String sheet, LocalDate day, int level) throws SQLException {
        // every version set by then, oldest first (the sort below keeps that order within a grade and from-date)
        List<Rollup.Rate> rates = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, pct, from_date, to_date, forward_after, withdrawn FROM rate_log WHERE sheet_id = ? AND made_on <= ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate from = date(rs.getDate(3));
                    if (rs.getBoolean(6)) {
                        // a withdrawal undoes the latest version of that grade and from-date set before it
                        for (int i = rates.size() - 1; i >= 0; i--) {
                            Rollup.Rate r = rates.get(i);
                            if (r.grade().equals(rs.getString(1)) && java.util.Objects.equals(r.from(), from)) {
                                rates.remove(i);
                                break;
                            }
                        }
                        continue;
                    }
                    Long forward = rs.getObject(5) == null ? null : rs.getLong(5);
                    rates.add(new Rollup.Rate(rs.getString(1), rs.getBigDecimal(2), from,
                            date(rs.getDate(4)), level, forward));
                }
            }
        }
        rates.sort(Comparator.comparing(Rollup.Rate::grade)
                .thenComparing(Rollup.Rate::from, Comparator.nullsFirst(Comparator.naturalOrder())));
        return rates;
    }

    /** The person's grades at the end of {@code day}. */
    static Grades grades(Connection c, String sheet, long personId, LocalDate day) throws SQLException {
        Grades now = Grades.of(c, personId, sheet);
        Map<LocalDate, String> dated = new java.util.TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, grade FROM grade_log WHERE person_id = ? AND made_on <= ? ORDER BY id")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dated.put(rs.getDate(1).toLocalDate(), rs.getString(2));
                }
            }
        }
        List<Grades.Dated> list = new ArrayList<>();
        dated.forEach((from, grade) -> list.add(new Grades.Dated(from, grade)));
        return new Grades(now.first(), list);
    }

    /** The person's holds at the end of {@code day}, as they applied to live totals then (with their retirement, if recorded by then). */
    static Holds holds(Connection c, long personId, LocalDate day) throws SQLException {
        List<Holds.Hold> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_hold WHERE person_id = ? AND made_on <= ? ORDER BY id")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Holds.Hold(rs.getDate(1).toLocalDate(), date(rs.getDate(2))));
                }
            }
        }
        LocalDate retiredFrom = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT retired_from, retired_on FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null && rs.getDate(2) != null && !rs.getDate(2).toLocalDate().isAfter(day)) {
                    retiredFrom = rs.getDate(1).toLocalDate();
                }
            }
        }
        if (retiredFrom == null) {
            // a past retirement, recorded by then and not yet ended by an unretire then
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT from_date FROM person_retirement WHERE person_id = ? AND retired_on IS NOT NULL AND retired_on <= ? AND to_date > ? ORDER BY id")) {
                ps.setLong(1, personId);
                ps.setDate(2, Date.valueOf(day));
                ps.setDate(3, Date.valueOf(day));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        retiredFrom = rs.getDate(1).toLocalDate();
                    }
                }
            }
        }
        return new Holds(list).live(retiredFrom, day);
    }

    /** The sheet's rounding policy at the end of {@code day}: its policy date, else the day. */
    static Rollup.Policy policy(Connection c, String sheet, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT policy_date FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                LocalDate set = rs.next() ? date(rs.getDate(1)) : null;
                return new Rollup.Policy(set != null ? set : day, DatedSettings.asOf(c, sheet, day));
            }
        }
    }

    /**
     * The person's claims as they stood at the end of {@code day}, by claim id, among the claims that are theirs
     * now: a claim not yet added then, or then another person's, is absent.
     */
    static Map<Long, Claim> claims(Connection c, String sheet, long personId, LocalDate day) throws SQLException {
        Map<Long, Claim> claims = new LinkedHashMap<>();
        Map<Long, List<String[]>> logs = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT l.claim_id, l.status, l.due FROM claim_log l JOIN claim c ON c.id = l.claim_id"
                        + " WHERE c.person_id = ? AND c.sheet_id = ? AND l.log_date <= ? ORDER BY l.id")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal due = rs.getBigDecimal(3);
                    logs.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new String[] {rs.getString(2), due == null ? null : due.toPlainString()});
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT v.claim_id, v.person_id, v.amount, v.claim_date, v.due_by, v.deferred_until, v.stated, v.stated_due"
                        + " FROM claim_version v JOIN claim c ON c.id = v.claim_id"
                        + " WHERE c.person_id = ? AND c.sheet_id = ? AND v.made_on <= ? ORDER BY c.id, v.id")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    List<String[]> log = logs.get(id);
                    if (log == null) {
                        continue; // not yet added at the end of the day
                    }
                    String[] last = log.get(log.size() - 1);
                    BigDecimal settled = last[0].equals("SETTLED") && last[1] != null ? new BigDecimal(last[1]) : null;
                    claims.put(id, new Claim(id, rs.getLong(2), rs.getBigDecimal(3), rs.getDate(4).toLocalDate(),
                            rs.getDate(5).toLocalDate(), date(rs.getDate(6)), rs.getBoolean(7), rs.getBigDecimal(8), last[0], settled));
                }
            }
        }
        claims.values().removeIf(cl -> cl.personId() != personId);
        return claims;
    }

    /** The date each claim of the person rounds by (see {@link Rollup#ROUND_DATE}), by claim id. */
    static Map<Long, LocalDate> roundDates(Connection c, String sheet, long personId) throws SQLException {
        Map<Long, LocalDate> dates = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.id, " + Rollup.ROUND_DATE + " FROM claim c WHERE c.person_id = ? AND c.sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dates.put(rs.getLong(1), rs.getDate(2).toLocalDate());
                }
            }
        }
        return dates;
    }

    private static LocalDate date(Date d) {
        return d == null ? null : d.toLocalDate();
    }
}
