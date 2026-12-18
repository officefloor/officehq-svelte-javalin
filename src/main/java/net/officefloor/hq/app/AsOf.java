package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The sheet as it stood at the end of a date, read back from the {@link History} records: every change
 * made while the sheet's today was on or before that date counts, every later change does not. Each
 * thing (a claim, a rate for a grade and from-date, a setting's value from a from-date, a person's grade
 * from a from-date, their retirement) is its latest record made on or before the date; a hold counts
 * from the day it was made.
 */
final class AsOf {

    private AsOf() {
    }

    /** A claim as it stood. */
    record ClaimAt(long id, BigDecimal amount, LocalDate date, LocalDate dueBy, String status, BigDecimal settled,
            boolean stated, BigDecimal statedDue, boolean statedNa, LocalDate deferredUntil, LocalDate roundOn,
            long added, // added: the number it took when it was added (V86)
            boolean waived) { // its late charge was waived as it stood then
    }

    /** How a statement as of the date binds one claim. */
    record Bind(BigDecimal figure, boolean na) {
    }

    /** A statement as of the date: its due-total, the count of counting claims, and the binds by claim id. */
    record Statement(String dueTotal, int counting, Map<Long, Bind> binds) {
    }

    /** Whether the person was on the sheet at the end of the date (one added before this history always was). */
    static boolean present(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT added_on FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                Date added = rs.getDate(1);
                return added == null || !added.toLocalDate().isAfter(date);
            }
        }
    }

    /** The person's claims as they stood (a claim then someone else's, or not yet added, is not among them). */
    static List<ClaimAt> claims(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        List<ClaimAt> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.claim_id, h.amount, h.claim_date, h.due_by, h.status, h.settled_due, h.stated, h.stated_due, "
                        + "h.stated_na, h.deferred_until, " + ClaimController.ROUND_ON + ", c.added_seq, h.waived FROM claim_history h "
                        + "JOIN claim c ON c.id = h.claim_id WHERE h.sheet_id = ? AND h.id = (SELECT MAX(h2.id) FROM "
                        + "claim_history h2 WHERE h2.claim_id = h.claim_id AND h2.made_on <= ?) AND h.person_id = ? "
                        + "ORDER BY h.claim_id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setLong(3, personId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date deferred = rs.getDate(10);
                    list.add(new ClaimAt(rs.getLong(1), rs.getBigDecimal(2), rs.getDate(3).toLocalDate(),
                            rs.getDate(4).toLocalDate(), rs.getString(5), rs.getBigDecimal(6), rs.getBoolean(7),
                            rs.getBigDecimal(8), rs.getBoolean(9), deferred == null ? null : deferred.toLocalDate(),
                            rs.getDate(11).toLocalDate(), rs.getLong(12), rs.getBoolean(13)));
                }
            }
        }
        return list;
    }

    /** Every grade's rates as they stood: the sheet's own, and its ancestors' (as each stood) at their levels. */
    static Map<String, List<Rollup.Rate>> rates(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<String, List<Rollup.Rate>> rates = new HashMap<>();
        rates(c, sheet, date, 0, rates);
        int level = 1;
        for (String ancestor : Rates.ancestors(c, sheet, Rates.LEVELS)) {
            rates(c, ancestor, date, level++, rates);
        }
        return rates;
    }

    /**
     * One sheet's rates as they stood, at a level: every entry made by then, the newest for each grade and
     * from-date last (a claim added before a forward-only entry goes by the newest one that applied to it, V86).
     */
    private static void rates(Connection c, String sheet, LocalDate date, int level, Map<String, List<Rollup.Rate>> rates) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.grade, h.from_date, h.pct, h.to_date, h.forward_seq, h.id FROM rate_history h "
                        + "WHERE h.sheet_id = ? AND h.made_on <= ? ORDER BY h.id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(2);
                    Date to = rs.getDate(4);
                    long after = rs.getLong(5);
                    Long forward = rs.wasNull() ? null : after;
                    rates.computeIfAbsent(rs.getString(1), g -> new ArrayList<>()).add(new Rollup.Rate(
                            from == null ? null : from.toLocalDate(), to == null ? null : to.toLocalDate(),
                            rs.getBigDecimal(3), level, forward, rs.getLong(6)));
                }
            }
        }
    }

    /** The person's recorded grades as they stood. */
    static List<PersonController.DatedGrade> grades(Connection c, long personId, LocalDate date) throws SQLException {
        List<PersonController.DatedGrade> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.from_date, h.grade FROM person_grade_history h WHERE h.person_id = ? AND h.id = ("
                        + "SELECT MAX(h2.id) FROM person_grade_history h2 WHERE h2.person_id = h.person_id "
                        + "AND h2.from_date IS NOT DISTINCT FROM h.from_date AND h2.made_on <= ?)")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(1);
                    list.add(new PersonController.DatedGrade(from == null ? null : from.toLocalDate().toString(),
                            rs.getString(2)));
                }
            }
        }
        return list;
    }

    /** Each grade's grace days (by grade) as they stood. */
    static Map<String, SettingsController.Dated> graces(Connection c, String sheet, LocalDate date) throws SQLException {
        Map<String, SettingsController.Dated> graces = new TreeMap<>();
        for (String g : List.of("A", "B", "C")) {
            graces.put(g, dated(c, sheet, "grace-" + g, date));
        }
        return graces;
    }

    /** A dated setting's values as they stood. */
    static SettingsController.Dated dated(Connection c, String sheet, String key, LocalDate date) throws SQLException {
        TreeMap<LocalDate, String> values = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.from_date, h.setting FROM setting_history h WHERE h.sheet_id = ? AND h.setting_key = ? AND h.id = ("
                        + "SELECT MAX(h2.id) FROM setting_history h2 WHERE h2.sheet_id = h.sheet_id "
                        + "AND h2.setting_key = h.setting_key AND h2.from_date = h.from_date AND h2.made_on <= ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.put(rs.getDate(1).toLocalDate(), rs.getString(2));
                }
            }
        }
        return new SettingsController.Dated(values, SettingsController.start(key));
    }

    /** The policy date as it stood; null when blank. */
    static LocalDate policyDate(Connection c, String sheet, LocalDate date) throws SQLException {
        String v = dated(c, sheet, "policy-date", date).on(LocalDate.of(1, 1, 1));
        return v == null || v.isEmpty() ? null : LocalDate.parse(v);
    }

    /** The person's retirement date as it stood; null when not retired then. */
    static LocalDate retiredFrom(Connection c, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person_retire_history WHERE person_id = ? AND made_on <= ? "
                        + "ORDER BY id DESC FETCH FIRST 1 ROW ONLY")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Date d = rs.getDate(1);
                return d == null ? null : d.toLocalDate();
            }
        }
    }

    /** The person's holds made on or before the date, as from/to pairs (to null: open-ended). */
    private static List<LocalDate[]> holds(Connection c, long personId, LocalDate date) throws SQLException {
        List<LocalDate[]> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM person_hold WHERE person_id = ? AND made_on <= ?")) {
            ps.setLong(1, personId);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date to = rs.getDate(2);
                    list.add(new LocalDate[] {rs.getDate(1).toLocalDate(), to == null ? null : to.toLocalDate()});
                }
            }
        }
        return list;
    }

    /**
     * The person's statement as of the end of the date, worked out as {@link StatementController#take} works
     * out one now, with the sheet as it stood then and the date standing in for the sheet's today.
     */
    static Statement statement(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        Map<String, List<Rollup.Rate>> rates = rates(c, sheet, date);
        List<PersonController.DatedGrade> grades = grades(c, personId, date);
        SettingsController.Dated floor = dated(c, sheet, "floor", date);
        ClaimController.Late late = new ClaimController.Late(dated(c, sheet, "late-pct", date), date, graces(c, sheet, date));
        LocalDate policy = policyDate(c, sheet, date);
        ClaimController.Rounding rounding = new ClaimController.Rounding(policy != null ? policy : date, dated(c, sheet, "rounding", date));
        BigDecimal cap = dated(c, sheet, "cap", date).moneyOn(date);
        LocalDate retired = retiredFrom(c, personId, date);
        boolean retiredReached = retired != null && !retired.isAfter(date);
        List<LocalDate[]> holds = holds(c, personId, date);

        Map<Long, Bind> binds = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        boolean kept = false;
        int counting = 0;
        for (ClaimAt k : claims(c, sheet, personId, date)) {
            String status = k.status();
            boolean open = ClaimController.isOpen(status);
            boolean held = false;
            for (LocalDate[] h : holds) {
                if (!h[0].isAfter(k.date()) && (h[1] == null || !h[1].isBefore(k.date()))) {
                    held = true;
                }
            }
            boolean deferred = "OPEN".equals(status) && k.deferredUntil() != null && k.deferredUntil().isAfter(date);
            boolean counts = ("SETTLED".equals(status)
                    || (open && (k.stated() || (!held && !retiredReached)))) && !deferred;
            if (!counts) {
                continue;
            }
            java.math.RoundingMode mode = rounding.mode(k.roundOn());
            BigDecimal settled = k.settled();
            BigDecimal bound = k.stated() ? k.statedDue() : null;
            boolean na = settled == null && k.stated() && k.statedNa();
            List<Rollup.Rate> gradeRates = rates.getOrDefault(PersonController.gradeOn(grades, k.date()), List.of());
            BigDecimal figure = settled != null ? settled
                    : bound != null ? bound
                    : na ? null
                    : ClaimController.due(k.amount(), Rollup.rateFor(gradeRates, k.date(), k.added()), mode);
            if (figure == null) {
                na = true; // no figure (no rate applies to its date): bound to n/a, whatever later rates or grades
            }
            if (figure != null) {
                kept = true;
            }
            // The figure as shown, late charge and floor included, is what the statement binds; one
            // already bound stays as it is.
            BigDecimal charged = settled != null ? settled
                    : bound != null ? bound
                    : late.live(status, k.waived(), PersonController.gradeOn(grades, k.date()), k.date(), k.dueBy(), k.amount(), figure, floor.moneyOn(k.date()), mode);
            if (charged != null) {
                total = total.add(charged);
            }
            counting++;
            binds.put(k.id(), new Bind(charged, na));
        }
        boolean hasRate = Rollup.rateOn(rates.getOrDefault(PersonController.gradeOn(grades, date), List.of()), date) != null;
        String dueTotal = kept || hasRate ? SettingsController.capped(total, cap).toPlainString() : "n/a";
        return new Statement(dueTotal, counting, binds);
    }
}
