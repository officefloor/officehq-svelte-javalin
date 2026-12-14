package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The sheet's figures as the screen shows them: each person's claimed and due-total, and the sheet's
 * claimed-total, due-total and overdue-total. A change takes a {@link #snapshot} before it alters anything and,
 * after its own audit record, calls {@link #audit} to record one ROLLUP line per person whose figures
 * moved (in the order people were added; a new person counts as moved) and a TOTALS line when the
 * sheet's totals moved; then, when the sheet has an alert threshold, one ALERT line (in list order) per
 * person whose due-total went from at or below it (or none) to above it.
 */
public final class Rollup {

    private Rollup() {
    }

    /** A person's figures: claimed, due-total (null: n/a) and overdue-total, their score, and how many overdue claims count. */
    record Figures(String name, BigDecimal claimed, BigDecimal dueTotal, BigDecimal overdueTotal, long score, int overdueCount,
            BigDecimal settledTotal, BigDecimal openTotal, BigDecimal cutTotal) {
    }

    /** The sheet's figures, per person id in the order they were added, and its three totals. */
    public record Snapshot(Map<Long, Figures> people, BigDecimal claimedTotal, BigDecimal dueTotal,
            BigDecimal overdueTotal) {
    }

    /** Shared claims' parts of their due: by holder's person id (held) and by claim id (given away). */
    record SharedParts(Map<Long, BigDecimal> held, Map<Long, BigDecimal> given, Map<Long, BigDecimal> heldSettled,
            Map<Long, BigDecimal> heldOpen) {
    }

    /** Every counting shared claim's parts of its due as the sheet stands on {@code today}. */
    static SharedParts sharedParts(Connection c, String sheet, LocalDate today) throws SQLException {
        return sharedParts(c, sheet, today, ClaimController.bySheet(c, sheet), PersonGrades.bySheet(c, sheet),
                PersonHolds.bySheet(c, sheet), PersonController.retiredBySheet(c, sheet));
    }

    private static SharedParts sharedParts(Connection c, String sheet, LocalDate today,
            Map<Long, List<ClaimController.Claim>> claims, Map<Long, List<PersonGrades.GradeFrom>> gradesBySheet,
            Map<Long, List<PersonHolds.Hold>> holdsBySheet, Map<Long, LocalDate> retiredBySheet) throws SQLException {
        Map<Long, BigDecimal> heldParts = new java.util.HashMap<>();
        Map<Long, BigDecimal> givenParts = new java.util.HashMap<>();
        Map<Long, BigDecimal> heldSettled = new java.util.HashMap<>();
        Map<Long, BigDecimal> heldOpen = new java.util.HashMap<>();
        Map<Long, List<ClaimShares.Share>> shares = ClaimShares.bySheet(c, sheet);
        if (!shares.isEmpty()) {
            for (Map.Entry<Long, List<ClaimController.Claim>> owner : claims.entrySet()) {
                List<PersonGrades.GradeFrom> grades = gradesBySheet.getOrDefault(owner.getKey(), List.of());
                List<PersonHolds.Hold> holds = holdsBySheet.getOrDefault(owner.getKey(), List.of());
                boolean retired = PersonController.retiredOn(retiredBySheet.get(owner.getKey()), today);
                for (ClaimController.Claim claim : owner.getValue()) {
                    List<ClaimShares.Share> held = shares.get(claim.id());
                    if (held == null || !claim.countsLive(holds, retired)) {
                        continue;
                    }
                    BigDecimal figure = ClaimController.due(c, sheet, grades, claim);
                    if (figure == null) {
                        continue;
                    }
                    for (ClaimShares.Share share : held) {
                        // a settled claim keeps its parts as frozen: its frozen due times the share
                        BigDecimal part = claim.settledDue() != null ? ClaimShares.part(figure, share.share())
                                : ClaimShares.holderPart(c, sheet, claim,
                                        gradesBySheet.getOrDefault(share.personId(), List.of()), share.share());
                        // a holder whose grade has no rate has a part of 0.00: their due-total is left as it is
                        if (part == null) {
                            continue;
                        }
                        heldParts.merge(share.personId(), part, BigDecimal::add);
                        givenParts.merge(claim.id(), part, BigDecimal::add);
                        if ("SETTLED".equals(claim.status())) {
                            heldSettled.merge(share.personId(), part, BigDecimal::add);
                        }
                        if (claim.open()) {
                            heldOpen.merge(share.personId(), part, BigDecimal::add);
                        }
                    }
                }
            }
        }
        return new SharedParts(heldParts, givenParts, heldSettled, heldOpen);
    }

    /** The sheet's figures as stored now. */
    public static Snapshot snapshot(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        Map<Long, List<PersonGrades.GradeFrom>> gradesBySheet = PersonGrades.bySheet(c, sheet);
        Map<Long, List<PersonHolds.Hold>> holdsBySheet = PersonHolds.bySheet(c, sheet);
        Map<Long, LocalDate> retiredBySheet = PersonController.retiredBySheet(c, sheet);
        // a shared claim's holders' parts of its due: added to each holder's due-total, taken off its own person's
        SharedParts parts = sharedParts(c, sheet, today, claims, gradesBySheet, holdsBySheet, retiredBySheet);
        Map<Long, BigDecimal> heldParts = parts.held();
        Map<Long, BigDecimal> givenParts = parts.given();
        Map<Long, BigDecimal> cuts = Pools.personCuts(c, sheet);
        Map<Long, Figures> people = new LinkedHashMap<>();
        BigDecimal claimedTotal = BigDecimal.ZERO.setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    List<PersonGrades.GradeFrom> grades = gradesBySheet.getOrDefault(id, List.of());
                    String grade = PersonGrades.on(grades, today);
                    List<PersonHolds.Hold> holds = holdsBySheet.getOrDefault(id, List.of());
                    boolean retired = PersonController.retiredOn(retiredBySheet.get(id), today);
                    BigDecimal claimed = BigDecimal.ZERO.setScale(2);
                    BigDecimal due = BigDecimal.ZERO.setScale(2);
                    BigDecimal overdue = BigDecimal.ZERO.setScale(2);
                    BigDecimal settled = BigDecimal.ZERO.setScale(2);
                    BigDecimal settledTotal = parts.heldSettled().getOrDefault(id, BigDecimal.ZERO);
                    BigDecimal openTotal = parts.heldOpen().getOrDefault(id, BigDecimal.ZERO);
                    int overdueCount = 0;
                    boolean figured = false;
                    // the person's cap is the one in force on the date of their latest claim that counts
                    LocalDate latest = null;
                    for (ClaimController.Claim claim : claims.getOrDefault(id, List.of())) {
                        // a held claim still counts in claimed; only its due leaves the totals
                        // a correction (one naming the claim it corrects) adds nothing to claimed; its due still counts
                        if (claim.countsClaimed(retired) && claim.corrects() == null) {
                            claimed = claimed.add(new BigDecimal(claim.amount()));
                        }
                        if (!claim.countsLive(holds, retired)) {
                            continue;
                        }
                        LocalDate claimDate = LocalDate.parse(claim.date());
                        if (latest == null || claimDate.isAfter(latest)) {
                            latest = claimDate;
                        }
                        BigDecimal figure = ClaimController.due(c, sheet, grades, claim);
                        // an overdue claim takes 5 off the score, with a figure or not
                        if (claim.open() && ClaimController.overdueFrom(c, sheet, grades, claim).isBefore(today)) {
                            overdueCount++;
                        }
                        // only a settled claim that corrects nothing counts toward the score
                        if (figure != null && "SETTLED".equals(claim.status()) && claim.corrects() == null) {
                            settled = settled.add(figure);
                        }
                        if (figure != null) {
                            BigDecimal own = figure.subtract(givenParts.getOrDefault(claim.id(), BigDecimal.ZERO));
                            due = due.add(own);
                            // the settled-total and open-total: the person's own part of each such claim (not capped)
                            if ("SETTLED".equals(claim.status())) {
                                settledTotal = settledTotal.add(own);
                            }
                            if (claim.open()) {
                                openTotal = openTotal.add(own);
                            }
                            // an open claim past its due-by (plus its grade's grace) is overdue; its due (not capped) adds to the overdue-total
                            if (claim.open() && ClaimController.overdueFrom(c, sheet, grades, claim).isBefore(today)) {
                                overdue = overdue.add(figure);
                            }
                        }
                        // a counting claim with a figure (fixed, or at the grade in force on its date) keeps the total
                        figured |= figure != null;
                    }
                    if (heldParts.containsKey(id)) {
                        due = due.add(heldParts.get(id));
                        figured = true;
                    }
                    boolean rateToday = grade != null && RateController.rateOn(c, sheet, grade, today) != null;
                    BigDecimal dueTotal = SettingsController.capped(rateToday || figured ? due.setScale(2) : null,
                            SettingsController.capFor(c, sheet, latest),
                            cuts.get(id));
                    people.put(id, new Figures(rs.getString(2), claimed.setScale(2), dueTotal,
                            overdue.setScale(2), score(settled, overdueCount), overdueCount,
                            settledTotal.setScale(2), openTotal.setScale(2),
                            cuts.getOrDefault(id, BigDecimal.ZERO).setScale(2)));
                    claimedTotal = claimedTotal.add(claimed);
                }
            }
        }
        List<BigDecimal> dues = new ArrayList<>();
        List<BigDecimal> overdues = new ArrayList<>();
        for (Figures f : people.values()) {
            if (f.dueTotal() != null) {
                dues.add(f.dueTotal());
            }
            overdues.add(f.overdueTotal());
        }
        return new Snapshot(people, claimedTotal.setScale(2), trimmed(dues), trimmed(overdues));
    }

    /**
     * A person's score: the settled figures of their claims that correct nothing, divided by 100, rounded half to even to a whole number,
     * minus 5 for each overdue claim that counts.
     */
    static long score(BigDecimal settled, int overdueCount) {
        return settled.movePointLeft(2).setScale(0, java.math.RoundingMode.HALF_EVEN).longValueExact()
                - 5L * overdueCount;
    }

    /**
     * A sheet total of people's figures: their sum, leaving out the single highest and the single lowest
     * figure when three or more people have one.
     */
    static BigDecimal trimmed(List<BigDecimal> figures) {
        BigDecimal sum = figures.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (figures.size() >= 3) {
            sum = sum.subtract(Collections.max(figures)).subtract(Collections.min(figures));
        }
        return sum.setScale(2);
    }

    /** Record the figures that moved since {@code before}; nothing when none did. */
    public static void audit(Connection c, String sheet, String user, Snapshot before) throws SQLException {
        Snapshot after = snapshot(c, sheet);
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (was == null || !same(was.claimed(), now.claimed()) || !same(was.dueTotal(), now.dueTotal())
                    || !same(was.overdueTotal(), now.overdueTotal())) {
                Audit.change("ROLLUP", sheet, user, "person=" + now.name(), "claimed=" + money(now.claimed()),
                        "due-total=" + money(now.dueTotal()), "overdue-total=" + money(now.overdueTotal()));
            }
        }
        if (!same(before.claimedTotal(), after.claimedTotal()) || !same(before.dueTotal(), after.dueTotal())
                || !same(before.overdueTotal(), after.overdueTotal())) {
            Audit.change("TOTALS", sheet, user, "claimed-total=" + money(after.claimedTotal()),
                    "due-total=" + money(after.dueTotal()),
                    "overdue-total=" + money(after.overdueTotal()));
        }
        // a person whose due-total crossed from at or below the alert threshold (or none) to above it
        BigDecimal threshold = SettingsController.alertThreshold(c, sheet);
        if (threshold != null) {
            for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
                Figures now = e.getValue();
                Figures was = before.people().get(e.getKey());
                if (above(now, threshold) && !above(was, threshold)) {
                    Audit.change("ALERT", sheet, user, "name=" + now.name(), "due-total=" + money(now.dueTotal()));
                }
            }
        }
    }

    private static boolean above(Figures f, BigDecimal threshold) {
        return f != null && f.dueTotal() != null && f.dueTotal().compareTo(threshold) > 0;
    }

    /** Record every person's figures, in list order, then the sheet's totals, whether or not they moved. */
    public static void auditAll(Connection c, String sheet, String user) throws SQLException {
        Snapshot empty = new Snapshot(Map.of(), null, null, null);
        audit(c, sheet, user, empty);
    }

    /** One SCORE line per person, in list order, with their score in {@code snapshot}. */
    public static void auditScores(String sheet, String user, Snapshot snapshot) {
        for (Figures f : snapshot.people().values()) {
            Audit.change("SCORE", sheet, user, "name=" + f.name(), "score=" + f.score());
        }
    }

    /** One SNAPSHOT line per person, in list order, with their due-total in {@code snapshot}, each also
     * stored as the person's snapshot line for {@code day} (the day being left). */
    public static void auditSnapshot(Connection c, String sheet, String user, LocalDate day, Snapshot snapshot)
            throws SQLException {
        for (Map.Entry<Long, Figures> e : snapshot.people().entrySet()) {
            Figures f = e.getValue();
            PersonSnapshots.record(c, sheet, e.getKey(), day, f.dueTotal());
            Audit.change("SNAPSHOT", sheet, user, "name=" + f.name(), "due-total=" + money(f.dueTotal()));
        }
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? Objects.equals(a, b) : a.compareTo(b) == 0;
    }

    private static String money(BigDecimal value) {
        return value == null ? "n/a" : value.setScale(2).toPlainString();
    }
}
