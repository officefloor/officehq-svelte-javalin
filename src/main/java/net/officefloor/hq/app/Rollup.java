package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.math.RoundingMode;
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
import java.util.Objects;

/**
 * The sheet's figures as the screen shows them: each person's claimed and due-total, and the sheet's
 * claimed-total and due-total. A change takes a {@link #snapshot} before it writes and hands it to
 * {@link #record} after its own audit lines, which appends a ROLLUP line per person whose figures
 * moved (people in their list positions; a new person counts as moved) and, when the sheet's
 * totals moved, a TOTALS line. A person's figures include their overdue-total, so a change of the
 * sheet's today that takes a claim into or out of overdue moves them too. Call both inside {@code synchronized (Audit.class)}.
 */
public final class Rollup {

    private Rollup() {
    }

    /**
     * A person's figures: claimed (the amounts of their claims that count, corrections left out) with two decimals, due-total with two decimals or n/a, and
     * overdue-total (the dues of their overdue claims that count, n/a skipped) with two decimals; and the grade
     * in force on the sheet's today (null with none); and whether they are retired (have a retirement
     * date, whatever it is); and their score: the figures of their SETTLED claims that count and correct nothing divided by
     * 100, minus 5 for every overdue claim of theirs that counts, rounded half to even to a whole number
     * (as the front end's personScore); and their settled-total and open-total (the figures of their
     * SETTLED, and of their OPEN and PENDING, claims that count, each their own part of a shared claim
     * and the parts they hold of others', n/a skipped, before the cap) and cut total (their cuts across
     * every pool, 0.00 with none), each with two decimals.
     */
    record Figures(String name, String claimed, String dueTotal, String overdueTotal, String grade, boolean retired,
            long score, String settledTotal, String openTotal, String cutTotal) {
    }

    /**
     * The sheet's figures: each person's in their list positions, and the totals; with the sheet's
     * alert threshold (null when off); and per status, how many of the sheet's claims have it.
     */
    record Snapshot(Map<Long, Figures> people, String claimedTotal, String dueTotal, String overdueTotal,
            BigDecimal alertThreshold, Map<String, Integer> statusCounts, int overdueCount) {
    }

    /**
     * The condition on claim (unaliased) for a claim whose person's retirement date the sheet's today
     * has reached (on or after it).
     */
    static final String RETIRED_REACHED = "EXISTS (SELECT 1 FROM person rp WHERE rp.id = claim.person_id"
            + " AND rp.retired_from IS NOT NULL AND rp.retired_from <= "
            + "COALESCE((SELECT sh.today FROM sheet sh WHERE sh.id = claim.sheet_id), CURRENT_DATE))";

    /**
     * The condition on claim (unaliased, in a query on claim) for the claims that count: OPEN,
     * PENDING and SETTLED ones, except the claims deferred (see ClaimController.DEFERRED),
     * and the OPEN and PENDING claims, unbound by a statement, of a person whose retirement date the
     * sheet's today has reached. A hold (on the claim or its person) leaves nothing out of any total:
     * it acts only on pool cuts (see PoolController).
     */
    static final String COUNTS = "(NOT " + ClaimController.DEFERRED + " AND (status = 'SETTLED'"
            + " OR (status IN ('OPEN', 'PENDING') AND (stated OR NOT " + RETIRED_REACHED + "))))";

    private record PersonRow(long id, String name, boolean retired) {
    }

    /** A person's grade from a date (null: from the beginning of time). */
    private record GradeRow(String grade, LocalDate from) {
    }

    /** The sheet's figures as they stand in the store now. */
    static Snapshot snapshot(Connection c, String sheet) throws SQLException {
        LocalDate today = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    today = rs.getDate(1).toLocalDate();
                }
            }
        }
        RateController.Chain rates = RateController.chain(c, sheet);
        SettingController.Late late = SettingController.late(c, sheet);
        LocalDate policy = late.policy();
        List<PersonRow> people = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, retired_from IS NOT NULL FROM person WHERE sheet_id = ? ORDER BY position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(new PersonRow(rs.getLong(1), rs.getString(2), rs.getBoolean(3)));
                }
            }
        }
        Map<Long, List<GradeRow>> gradesOf = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT g.person_id, g.grade, g.from_date FROM person_grade g JOIN person p ON p.id = g.person_id"
                        + " WHERE p.sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    gradesOf.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new GradeRow(rs.getString(2), from == null ? null : from.toLocalDate()));
                }
            }
        }
        Map<Long, List<ClaimShares.Held>> sharesOf = ClaimShares.of(c, sheet);
        Map<Long, BigDecimal> claimed = new HashMap<>();
        Map<Long, BigDecimal> due = new HashMap<>();
        Map<Long, BigDecimal> overdue = new HashMap<>();
        Map<Long, Boolean> fixed = new HashMap<>();
        Map<Long, BigDecimal> settledOf = new HashMap<>();
        Map<Long, Integer> overdueCount = new HashMap<>();
        Map<Long, BigDecimal> settledSplit = new HashMap<>();
        Map<Long, BigDecimal> openSplit = new HashMap<>();
        // the date of each person's latest claim that counts: their cap is the one in force on it
        Map<Long, LocalDate> latest = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, amount, claim_date, settled_due, stated_due, status, " + SettingController.ROUND_DATE
                        + ", due_by, stated, stated_na, corrects, added_seq, waived, id FROM claim "
                        + "WHERE sheet_id = ? AND " + COUNTS)) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long personId = rs.getLong(1);
                    latest.merge(personId, rs.getDate(3).toLocalDate(), (a, b) -> a.isAfter(b) ? a : b);
                    BigDecimal amount = rs.getBigDecimal(2);
                    BigDecimal settled = rs.getBigDecimal(4);
                    BigDecimal stated = rs.getBigDecimal(5);
                    // claimed leaves out corrections (claims that correct another); due still takes them
                    if (rs.getString(11) == null) {
                        claimed.merge(personId, amount, BigDecimal::add);
                    }
                    // a SETTLED claim keeps the figure frozen when it was settled; one settled with no figure (n/a) stays live
                    boolean frozen = settled != null;
                    BigDecimal figure = frozen ? settled
                            : stated != null ? stated
                            : ClaimController.boundNa(rs.getString(6), rs.getBoolean(9), rs.getBoolean(10)) ? null
                            : due(rates, gradeOn(gradesOf.get(personId), rs.getDate(3).toLocalDate()), amount, rs.getDate(3).toLocalDate(),
                                    SettingController.rounding(late.dated(), policy, rs.getDate(7).toLocalDate()), rs.getLong(12));
                    // a figure a statement bound has its late charge in it already
                    if (!frozen && stated == null) {
                        figure = late.withCharge(rs.getString(6), rs.getBoolean(13), personId, amount, rs.getDate(3).toLocalDate(), rs.getDate(8).toLocalDate(), figure);
                    }
                    if (late.overdue(rs.getString(6), personId, rs.getDate(3).toLocalDate(), rs.getDate(8).toLocalDate())) {
                        overdueCount.merge(personId, 1, Integer::sum);
                    }
                    // the score's settled figures leave out corrections
                    if (figure != null && "SETTLED".equals(rs.getString(6)) && rs.getString(11) == null) {
                        settledOf.merge(personId, figure, BigDecimal::add);
                    }
                    String status = rs.getString(6);
                    Map<Long, BigDecimal> split = "SETTLED".equals(status) ? settledSplit
                            : "OPEN".equals(status) || "PENDING".equals(status) ? openSplit : null;
                    if (figure != null) {
                        due.merge(personId, figure, BigDecimal::add);
                        if (split != null) {
                            split.merge(personId, figure, BigDecimal::add);
                        }
                        // each holder of a share takes their part from the claim's own person: frozen
                        // on a settled claim, otherwise worked out under the holder's own grade
                        for (ClaimShares.Held h : sharesOf.getOrDefault(rs.getLong(14), List.of())) {
                            LocalDate on = rs.getDate(3).toLocalDate();
                            BigDecimal part = frozen ? ClaimShares.part(figure, h.share())
                                    : ClaimShares.part(rates, gradeOn(gradesOf.get(h.personId()), on), amount,
                                            h.share(), on, rs.getLong(12),
                                            SettingController.rounding(late.dated(), policy, rs.getDate(7).toLocalDate()));
                            if (part == null) {
                                continue;
                            }
                            due.merge(h.personId(), part, BigDecimal::add);
                            due.merge(personId, part.negate(), BigDecimal::add);
                            if (split != null) {
                                split.merge(h.personId(), part, BigDecimal::add);
                                split.merge(personId, part.negate(), BigDecimal::add);
                            }
                            fixed.put(h.personId(), true);
                        }
                        // overdue: OPEN or PENDING with its due-by (plus its grade's grace) before the sheet's today
                        if (late.overdue(rs.getString(6), personId, rs.getDate(3).toLocalDate(), rs.getDate(8).toLocalDate())) {
                            overdue.merge(personId, figure, BigDecimal::add);
                        }
                    }
                    // a figure fixed, or worked out under a grade other than the one in force on
                    // the sheet's today, or under a rate in force on a date up to today (one since
                    // ended), keeps the person's due-total a figure
                    if (settled != null || stated != null || (figure != null && today != null
                            && (!Objects.equals(gradeOn(gradesOf.get(personId), rs.getDate(3).toLocalDate()),
                                    gradeOn(gradesOf.get(personId), today))
                                    || !rs.getDate(3).toLocalDate().isAfter(today)))) {
                        fixed.put(personId, true);
                    }
                }
            }
        }
        Map<Long, BigDecimal> cutTotals = PoolController.cutTotals(c, sheet);
        Map<Long, Figures> figures = new LinkedHashMap<>();
        BigDecimal claimedTotal = BigDecimal.ZERO;
        List<BigDecimal> dues = new ArrayList<>();
        List<BigDecimal> overdues = new ArrayList<>();
        for (PersonRow p : people) {
            BigDecimal personClaimed = claimed.getOrDefault(p.id(), BigDecimal.ZERO);
            boolean rateToday = today != null && rates.on(gradeOn(gradesOf.get(p.id()), today), today) != null;
            BigDecimal personDue = !rateToday && !fixed.getOrDefault(p.id(), false) ? null
                    : SettingController.capped(due.getOrDefault(p.id(), BigDecimal.ZERO),
                            late.dated().cap(latest.getOrDefault(p.id(), today)),
                            cutTotals.get(p.id()));
            claimedTotal = claimedTotal.add(personClaimed);
            if (personDue != null) {
                dues.add(personDue);
            }
            BigDecimal personOverdue = overdue.getOrDefault(p.id(), BigDecimal.ZERO);
            overdues.add(personOverdue);
            figures.put(p.id(), new Figures(p.name(), money(personClaimed),
                    personDue == null ? "n/a" : money(personDue), money(personOverdue),
                    gradeOn(gradesOf.get(p.id()), today == null ? LocalDate.now() : today), p.retired(),
                    settledOf.getOrDefault(p.id(), BigDecimal.ZERO).movePointLeft(2)
                            .subtract(BigDecimal.valueOf(5L * overdueCount.getOrDefault(p.id(), 0)))
                            .setScale(0, RoundingMode.HALF_EVEN).longValueExact(),
                    money(settledSplit.getOrDefault(p.id(), BigDecimal.ZERO)),
                    money(openSplit.getOrDefault(p.id(), BigDecimal.ZERO)),
                    money(cutTotals.getOrDefault(p.id(), BigDecimal.ZERO))));
        }
        Map<String, Integer> statusCounts = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, COUNT(*) FROM claim WHERE sheet_id = ? GROUP BY status")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    statusCounts.put(rs.getString(1), rs.getInt(2));
                }
            }
        }
        return new Snapshot(figures, money(claimedTotal), money(trimmedSum(dues)), money(trimmedSum(overdues)),
                SettingController.alertThreshold(c, sheet), statusCounts,
                overdueCount.values().stream().mapToInt(Integer::intValue).sum());
    }

    /** The figures added up, leaving out the single highest and the single lowest when there are three or more. */
    static BigDecimal trimmedSum(List<BigDecimal> figures) {
        BigDecimal sum = figures.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (figures.size() < 3) {
            return sum;
        }
        BigDecimal max = figures.stream().max(BigDecimal::compareTo).orElseThrow();
        BigDecimal min = figures.stream().min(BigDecimal::compareTo).orElseThrow();
        return sum.subtract(max).subtract(min);
    }

    /** Appends the ROLLUP and TOTALS lines for what moved between before and the store now. */
    static void record(Connection c, String sheet, String user, Snapshot before) throws SQLException {
        record(sheet, user, before, snapshot(c, sheet));
    }

    /** Appends the ROLLUP and TOTALS lines for what moved between two snapshots. */
    static void record(String sheet, String user, Snapshot before, Snapshot after) {
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (was == null || !Objects.equals(was.claimed(), now.claimed())
                    || !Objects.equals(was.dueTotal(), now.dueTotal())
                    || !Objects.equals(was.overdueTotal(), now.overdueTotal())) {
                Audit.record("ROLLUP sheet=" + sheet + " by=" + user + " person=" + now.name()
                        + " claimed=" + now.claimed() + " due-total=" + now.dueTotal()
                        + " overdue-total=" + now.overdueTotal());
            }
        }
        if (!before.claimedTotal().equals(after.claimedTotal()) || !before.dueTotal().equals(after.dueTotal())
                || !before.overdueTotal().equals(after.overdueTotal())) {
            Audit.record("TOTALS sheet=" + sheet + " by=" + user + " claimed-total=" + after.claimedTotal()
                    + " due-total=" + after.dueTotal() + " overdue-total=" + after.overdueTotal());
        }
        alerts(sheet, user, before, after);
    }

    /**
     * Appends an ALERT line, in list order, for each person whose due-total went from at or below
     * the sheet's alert threshold (or no due-total) to above it; nothing while the threshold is off.
     */
    static void alerts(String sheet, String user, Snapshot before, Snapshot after) {
        BigDecimal threshold = after.alertThreshold();
        if (threshold == null) {
            return;
        }
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before == null ? null : before.people().get(e.getKey());
            if (above(now.dueTotal(), threshold) && (was == null || !above(was.dueTotal(), threshold))) {
                Audit.record("ALERT sheet=" + sheet + " by=" + user + " name=" + now.name()
                        + " due-total=" + now.dueTotal());
            }
        }
    }

    /** Whether a due-total (two decimals, or n/a) is above a threshold. */
    private static boolean above(String dueTotal, BigDecimal threshold) {
        return !"n/a".equals(dueTotal) && new BigDecimal(dueTotal).compareTo(threshold) > 0;
    }

    /** The grade in force on a date: the one with the latest from-date on or before it; null with none. */
    private static String gradeOn(List<GradeRow> grades, LocalDate date) {
        GradeRow found = null;
        for (GradeRow g : grades == null ? List.<GradeRow>of() : grades) {
            if (g.from() != null && g.from().isAfter(date)) {
                continue;
            }
            if (found == null || (g.from() != null && (found.from() == null || g.from().isAfter(found.from())))) {
                found = g;
            }
        }
        return found == null ? null : found.grade();
    }

    private static BigDecimal due(RateController.Chain rates, String grade, BigDecimal amount, LocalDate date,
            RoundingMode mode, long added) {
        BigDecimal rate = rates.on(grade, date, added);
        return rate == null ? null
                : amount.multiply(rate).divide(BigDecimal.valueOf(100), 2, mode);
    }

    private static String money(BigDecimal amount) {
        return amount.setScale(2).toPlainString();
    }
}
