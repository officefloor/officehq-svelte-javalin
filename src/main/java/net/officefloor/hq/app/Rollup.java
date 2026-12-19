package net.officefloor.hq.app;

import io.javalin.http.Context;
import io.javalin.http.Handler;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The rollup audit: every change that moves a person's claimed, due-total or overdue-total (an
 * overdue claim's due, uncapped; a change of the sheet's today can move it alone) is followed in the
 * audit, after the change's own lines, by a ROLLUP line per person whose figures moved (in list
 * order, by position; a new person counts as moved), then a TOTALS line when the sheet's
 * claimed-total, due-total or overdue-total moved, then an ALERT line per person (in list order) whose
 * due-total went from at or below the sheet's alert threshold (or no due-total) to above it. Figures
 * are worked out as the front end shows them.
 *
 * A change is wrapped with {@link #tracked(Handler)} where it is registered in {@code Application}:
 * the sheet's figures are read before and after it, under a per-sheet lock so the lines of
 * concurrent changes on the same sheet do not interleave.
 */
public final class Rollup {

    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private Rollup() {
    }

    /**
     * A person's figures: claimed (two decimals) and due-total (two decimals or n/a); with the count
     * of their overdue claims among those that count.
     */
    record Figures(String name, String claimed, String dueTotal, String overdueTotal, long score, int overdueCount,
            long settledCents, long openCents, long cutCents) {
    }

    /** The sheet's figures: each person's by id in list order, and the sheet's totals. */
    record Snapshot(Map<Long, Figures> people, String claimedTotal, String dueTotal, String overdueTotal,
            BigDecimal alertThreshold) {
    }

    /** Wraps a change's handler so its rollup lines follow it in the audit. */
    public static Handler tracked(Handler change) {
        return ctx -> {
            String user = SheetController.user(ctx);
            String sheet = SheetController.sheetId(ctx);
            synchronized (lock(sheet)) {
                Snapshot before = snapshot(sheet);
                change.handle(ctx);
                lines(sheet, user, before, snapshot(sheet)).forEach(Audit::record);
            }
        };
    }

    /**
     * The per-sheet lock {@link #tracked(Handler)} holds. A change made of several steps in one
     * transaction (registered untracked) holds it itself and works out its rollup lines step by step
     * with {@link #snapshot(Connection, String)} and {@link #lines}, writing them once it commits.
     */
    static Object lock(String sheet) {
        return LOCKS.computeIfAbsent(sheet, k -> new Object());
    }

    /** The rollup lines for the figures that moved between two snapshots. */
    static List<String> lines(String sheet, String user, Snapshot before, Snapshot after) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (was != null && was.claimed().equals(now.claimed()) && was.dueTotal().equals(now.dueTotal())
                    && was.overdueTotal().equals(now.overdueTotal())) {
                continue;
            }
            out.add("ROLLUP sheet=" + sheet + " by=" + user + " person=" + now.name()
                    + " claimed=" + now.claimed() + " due-total=" + now.dueTotal()
                    + " overdue-total=" + now.overdueTotal());
        }
        if (!Objects.equals(before.claimedTotal(), after.claimedTotal())
                || !Objects.equals(before.dueTotal(), after.dueTotal())
                || !Objects.equals(before.overdueTotal(), after.overdueTotal())) {
            out.add("TOTALS sheet=" + sheet + " by=" + user + " claimed-total=" + after.claimedTotal()
                    + " due-total=" + after.dueTotal() + " overdue-total=" + after.overdueTotal());
        }
        BigDecimal threshold = after.alertThreshold();
        if (threshold != null) {
            for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
                Figures now = e.getValue();
                Figures was = before.people().get(e.getKey());
                if (above(now.dueTotal(), threshold) && (was == null || !above(was.dueTotal(), threshold))) {
                    out.add("ALERT sheet=" + sheet + " by=" + user + " name=" + now.name()
                            + " due-total=" + now.dueTotal());
                }
            }
        }
        return out;
    }

    private static Snapshot snapshot(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return snapshot(c, sheet);
        }
    }

    /** The sheet's figures as the connection sees them (with its own uncommitted changes). */
    static Snapshot snapshot(Connection c, String sheet) throws SQLException {
        Map<Long, Figures> people = new LinkedHashMap<>();
        long claimedTotal = 0;
        List<Long> dueFigures = new java.util.ArrayList<>();
        List<Long> overdueFigures = new java.util.ArrayList<>();
        LocalDate today;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new Snapshot(people, cents(0), cents(0), cents(0), null);
                }
                today = rs.getDate(1).toLocalDate();
            }
        }
        SettingsController.Dated floor = SettingsController.floor(c, sheet);
        java.util.NavigableMap<LocalDate, String> caps = SettingsController.caps(c, sheet);
        Map<Long, Long> cutTotals = PoolController.cutTotalsCents(c, sheet);
        StatementController.Late late = StatementController.late(c, sheet);
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsByPerson(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, sheet);
        Map<String, List<StatementController.Rate>> rates = StatementController.ratesByGrade(c, sheet);
        Map<Long, List<PersonController.Hold>> holds = PersonController.holdsByPerson(c, sheet);
        java.util.Set<Long> retired = PersonController.retiredOn(c, sheet, today);
        Map<Long, long[]> shareParts = shareParts(claims, grades, rates, holds, retired, floor, late);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    List<PersonController.GradeFrom> personGrades = grades.getOrDefault(id, List.of());
                    long claimed = 0;
                    long due = 0;
                    long overdue = 0;
                    long settled = 0;
                    long settledAll = 0;
                    long dueAll = 0;
                    int overdueCount = 0;
                    boolean kept = false;
                    LocalDate latest = null; // the date of the person's latest claim that counts
                    for (ClaimController.Claim claim : claims.getOrDefault(id, List.of())) {
                        // A hold (the person's or the claim's) leaves claimed alone; only the due figures leave.
                        if (claim.corrects() == null && PersonController.countsClaimed(claim, retired.contains(id))) {
                            claimed += toCents(new BigDecimal(claim.amount()));
                        }
                        if (!PersonController.countsLive(claim, holds.getOrDefault(id, List.of()), retired.contains(id))) {
                            continue;
                        }
                        LocalDate on = LocalDate.parse(claim.date());
                        latest = latest == null || on.isAfter(latest) ? on : latest;
                        BigDecimal figure = StatementController.due(claim, rates, personGrades, floor, late);
                        if (StatementController.overdue(claim, late)) {
                            overdueCount += 1;
                        }
                        if (figure != null && claim.status().equals("SETTLED") && claim.corrects() == null) {
                            settled += toCents(figure);
                        }
                        if (figure != null && claim.status().equals("SETTLED")) {
                            settledAll += toCents(figure);
                        }
                        if (figure != null) {
                            dueAll += toCents(figure);
                            kept = true;
                            due += toCents(figure);
                            if (StatementController.overdue(claim, late)) {
                                overdue += toCents(figure);
                            }
                        }
                    }
                    long[] part = shareParts.get(id);
                    if (part != null) {
                        kept = kept || part[2] > 0;
                        due += part[0];
                        dueAll += part[0];
                        settledAll += part[1];
                    }
                    boolean na = !kept && StatementController.rateOn(
                            StatementController.ratesFor(rates, personGrades, today), today) == null;
                    long cut = cutTotals.getOrDefault(id, 0L);
                    // The person's cap is the one in force on the date of their latest claim that counts.
                    BigDecimal cap = SettingsController.capOn(caps, latest == null ? today : latest);
                    due = cap == null ? due : SettingsController.capped(due, cap, cut);
                    claimedTotal += claimed;
                    overdueFigures.add(overdue);
                    if (!na) {
                        dueFigures.add(due);
                    }
                    people.put(id, new Figures(rs.getString(2), cents(claimed), na ? "n/a" : cents(due),
                            cents(overdue), score(settled, overdueCount), overdueCount, settledAll, dueAll - settledAll, cut));
                }
            }
        }
        return new Snapshot(people, cents(claimedTotal), cents(trimmedSum(dueFigures)),
                cents(trimmedSum(overdueFigures)), SettingsController.alertThreshold(c, sheet));
    }

    /**
     * Each person's change from the claims shared on the sheet, by person id: their due (cents), the
     * part of it from SETTLED claims (cents), and how many parts they hold (a part from a grade with no rate is
     * not held). A claim that counts for its own person and has a due gives each holder their part (see
     * {@link #holderPartCents}; a SETTLED claim keeps its frozen parts, see {@link #partCents}) and its own
     * person loses that part (as the front end's sharePartsCents).
     */
    static Map<Long, long[]> shareParts(Map<Long, List<ClaimController.Claim>> claims,
            Map<Long, List<PersonController.GradeFrom>> grades, Map<String, List<StatementController.Rate>> rates,
            Map<Long, List<PersonController.Hold>> holds, java.util.Set<Long> retired,
            SettingsController.Dated floor, StatementController.Late late) {
        Map<Long, long[]> out = new java.util.HashMap<>();
        for (Map.Entry<Long, List<ClaimController.Claim>> e : claims.entrySet()) {
            long owner = e.getKey();
            for (ClaimController.Claim claim : e.getValue()) {
                if (claim.shares().isEmpty()
                        || !PersonController.countsLive(claim, holds.getOrDefault(owner, List.of()), retired.contains(owner))) {
                    continue;
                }
                BigDecimal figure = StatementController.due(claim, rates, grades.getOrDefault(owner, List.of()), floor, late);
                if (figure == null) {
                    continue;
                }
                boolean settledClaim = claim.status().equals("SETTLED");
                long dueCents = toCents(figure);
                for (ClaimController.Share share : claim.shares()) {
                    long p;
                    boolean rated = true;
                    if (settledClaim) {
                        p = partCents(dueCents, share.share());
                    } else {
                        BigDecimal rate = holderRate(claim, rates, grades.getOrDefault(share.personId(), List.of()));
                        rated = rate != null;
                        p = rated ? holderPartCents(claim, share.share(), rate, late) : 0;
                    }
                    long[] holder = out.computeIfAbsent(share.personId(), k -> new long[3]);
                    long[] own = out.computeIfAbsent(owner, k -> new long[3]);
                    holder[0] += p;
                    own[0] -= p;
                    if (rated) {
                        holder[2] += 1;
                    }
                    if (settledClaim) {
                        holder[1] += p;
                        own[1] -= p;
                    }
                }
            }
        }
        return out;
    }

    /** The rate of the holder's own grade in force on the claim's date, among those that apply to the claim (null: none). */
    static BigDecimal holderRate(ClaimController.Claim claim, Map<String, List<StatementController.Rate>> rates,
            List<PersonController.GradeFrom> holderGrades) {
        LocalDate date = LocalDate.parse(claim.date());
        return StatementController.rateOn(
                StatementController.forClaim(StatementController.ratesFor(rates, holderGrades, date), claim.added()), date);
    }

    /**
     * A holder's part of an unsettled shared claim in cents: the claim's amount times the share divided by 100,
     * times the holder's rate divided by 100, rounded as the claim's figure rounds (as the front end's holderPartCents).
     */
    static long holderPartCents(ClaimController.Claim claim, String share, BigDecimal rate, StatementController.Late late) {
        return new BigDecimal(claim.amount()).multiply(new BigDecimal(share)).multiply(rate)
                .divide(BigDecimal.valueOf(10_000), 2, StatementController.rounding(claim, late))
                .movePointRight(2).longValueExact();
    }

    /** A settled claim's frozen holder part in cents: the due times the share (percent, two decimals) divided by 100, rounded half to even. */
    static long partCents(long dueCents, String share) {
        return BigDecimal.valueOf(dueCents).multiply(new BigDecimal(share)).movePointLeft(2)
                .setScale(0, java.math.RoundingMode.HALF_EVEN).longValueExact();
    }

    /** A person's score: their settled figures (SETTLED claims that correct nothing) divided by 100, minus 5 for every overdue claim that
     *  counts, rounded half to even to a whole number (as the front end's scoreOf). */
    static long score(long settledCents, int overdueCount) {
        return BigDecimal.valueOf(settledCents - 50_000L * overdueCount, 4)
                .setScale(0, java.math.RoundingMode.HALF_EVEN).longValueExact();
    }

    /** The sum of figures, leaving out the single highest and single lowest when there are three or more. */
    static long trimmedSum(List<Long> figures) {
        long sum = 0;
        for (long f : figures) {
            sum += f;
        }
        if (figures.size() >= 3) {
            sum -= java.util.Collections.max(figures) + java.util.Collections.min(figures);
        }
        return sum;
    }

    /** Whether a due-total (two decimals, or n/a for none) is above the threshold. */
    private static boolean above(String dueTotal, BigDecimal threshold) {
        return !"n/a".equals(dueTotal) && new BigDecimal(dueTotal).compareTo(threshold) > 0;
    }

    private static long toCents(BigDecimal value) {
        return value.movePointRight(2).longValueExact();
    }

    private static String cents(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }
}
