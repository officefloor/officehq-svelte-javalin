package net.officefloor.hq.app;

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

/**
 * The sheet's figures as the screen shows them: each person's claimed, due-total and
 * overdue-total, and the sheet's claimed-total, due-total and overdue-total. A change takes a snapshot before it writes and hands it to
 * {@link #lines}, which compares it with the figures after the change and gives the ROLLUP lines
 * (one per person whose figures moved, in the order they were added) and a TOTALS line (when a
 * total moved) that follow the change's own audit line, then an ALERT line per person whose due-total
 * went from at or below the sheet's alert threshold (or off, or n/a) to above it.
 */
public final class Rollup {

    private Rollup() {
    }

    /** One person's figures: claimed with two decimals, due-total with two decimals or n/a. */
    public record Figures(String name, String claimed, String dueTotal, String overdueTotal) {
    }

    /** One person's settled-total, open-total and cut total, with two decimals (see people.svelte.ts). */
    public record Parts(String settledTotal, String openTotal, String cutTotal) {
    }

    /** Everyone's figures by person id, in the order they were added, and the sheet's totals. */
    public record Snapshot(LocalDate today, Map<Long, Figures> people, String claimedTotal, String dueTotal,
            String overdueTotal, BigDecimal alertThreshold, Map<Long, Parts> parts) {

        /** Whether the person's due-total is above the alert threshold in force (never when it is off or n/a). */
        boolean above(long id) {
            Figures f = people.get(id);
            return alertThreshold != null && f != null && !"n/a".equals(f.dueTotal())
                    && new BigDecimal(f.dueTotal()).compareTo(alertThreshold) > 0;
        }
    }

    /** The sheet's figures as the store (in this transaction) holds them now. */
    public static Snapshot take(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        Map<Long, List<PersonController.Hold>> holds = PersonController.countingHoldsBySheet(c, sheet);
        Map<Long, Figures> people = new LinkedHashMap<>();
        BigDecimal claimedTotal = BigDecimal.ZERO.setScale(2);
        List<BigDecimal> dues = new ArrayList<>();
        List<BigDecimal> overdues = new ArrayList<>();
        Map<Long, BigDecimal> cuts = PoolController.personCutsNow(c, sheet);
        Map<Long, Parts> partsById = new LinkedHashMap<>();
        Shared shared = shared(c, sheet, claims, holds);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    BigDecimal claimed = BigDecimal.ZERO.setScale(2);
                    BigDecimal due = BigDecimal.ZERO.setScale(2);
                    // The parts this person holds of others' claims count in their due-total.
                    BigDecimal parts = shared.held().get(id);
                    boolean figured = parts != null;
                    if (parts != null) {
                        due = due.add(parts);
                    }
                    BigDecimal overdue = BigDecimal.ZERO.setScale(2);
                    BigDecimal settled = shared.heldSettled().getOrDefault(id, BigDecimal.ZERO).setScale(2);
                    BigDecimal open = shared.heldOpen().getOrDefault(id, BigDecimal.ZERO).setScale(2);
                    List<PersonController.Hold> held = holds.getOrDefault(id, List.of());
                    List<ClaimController.Claim> counting = new ArrayList<>();
                    for (ClaimController.Claim claim : claims.getOrDefault(id, List.of())) {
                        // A hold leaves a claim in every total; only a reached retirement leaves it out.
                        if (claim.corrects() == null // a correction is left out of claimed, not of due
                                && PersonController.countsClaimed(claim, held)) {
                            claimed = claimed.add(new BigDecimal(claim.amount()));
                        }
                        if (!PersonController.countsLive(claim, held)) {
                            continue;
                        }
                        counting.add(claim);
                        BigDecimal d = ClaimController.dueNow(c, sheet, claim);
                        if (d != null) {
                            BigDecimal own = d.subtract(shared.given().getOrDefault(claim.id(), BigDecimal.ZERO));
                            due = due.add(own);
                            if (claim.status().equals("SETTLED")) {
                                settled = settled.add(own);
                            } else if (ClaimController.isOpen(claim)) {
                                open = open.add(own);
                            }
                            figured = true;
                            // Overdue: open with its due-by plus its grade's grace before the sheet's today (never capped).
                            if (ClaimController.isOpen(claim) && ClaimController.graceEnd(c, sheet, claim).isBefore(today)) {
                                overdue = overdue.add(d);
                            }
                        }
                    }
                    // n/a when the grade in force today has no rate today, unless a counted claim has
                    // a figure (fixed, or from a grade or rate in force on its own date).
                    boolean na = RateController.inForce(c, sheet, id, today) == null && !figured;
                    // The cap in force on the date of the person's latest claim that counts.
                    BigDecimal cap = SettingsController.capFor(c, sheet, counting);
                    due = SettingsController.capped(due, cap, cuts.get(id));
                    claimedTotal = claimedTotal.add(claimed);
                    overdues.add(overdue);
                    if (!na) {
                        dues.add(due);
                    }
                    partsById.put(id, new Parts(settled.setScale(2).toPlainString(), open.setScale(2).toPlainString(),
                            cuts.getOrDefault(id, BigDecimal.ZERO).setScale(2).toPlainString()));
                    people.put(id, new Figures(rs.getString(2), claimed.toPlainString(),
                            na ? "n/a" : due.setScale(2).toPlainString(), overdue.setScale(2).toPlainString()));
                }
            }
        }
        return new Snapshot(today, people, claimedTotal.toPlainString(), trimmedSum(dues).setScale(2).toPlainString(),
                trimmedSum(overdues).setScale(2).toPlainString(), SettingsController.alertThreshold(c, sheet), partsById);
    }

    /**
     * The parts of shared claims that count live: by claim id, the parts its holders hold (left
     * out of its own person's due-total), and by person id, the parts they hold of others' claims.
     */
    record Shared(Map<Long, BigDecimal> given, Map<Long, BigDecimal> held, Map<Long, BigDecimal> heldSettled,
            Map<Long, BigDecimal> heldOpen) {
    }

    /** The sheet's shared parts as the store (in this transaction) holds them now. */
    static Shared shared(Connection c, String sheet, Map<Long, List<ClaimController.Claim>> claims,
            Map<Long, List<PersonController.Hold>> holds) throws SQLException {
        Map<Long, List<ShareController.Share>> shares = ShareController.bySheet(c, sheet);
        Map<Long, BigDecimal> given = new java.util.HashMap<>();
        Map<Long, BigDecimal> held = new java.util.HashMap<>();
        Map<Long, BigDecimal> heldSettled = new java.util.HashMap<>();
        Map<Long, BigDecimal> heldOpen = new java.util.HashMap<>();
        if (shares.isEmpty()) {
            return new Shared(given, held, heldSettled, heldOpen);
        }
        for (Map.Entry<Long, List<ClaimController.Claim>> e : claims.entrySet()) {
            List<PersonController.Hold> h = holds.getOrDefault(e.getKey(), List.of());
            for (ClaimController.Claim claim : e.getValue()) {
                List<ShareController.Share> of = shares.get(claim.id());
                if (of == null || !PersonController.countsLive(claim, h)) {
                    continue;
                }
                BigDecimal d = ClaimController.dueNow(c, sheet, claim);
                if (d == null) {
                    continue;
                }
                for (ShareController.Share s : of) {
                    BigDecimal part = ShareController.part(c, sheet, claim, d, s);
                    if (part == null) {
                        // The holder's grade has no rate: a part of 0.00, which gives them no figure.
                        continue;
                    }
                    given.merge(claim.id(), part, BigDecimal::add);
                    held.merge(s.personId(), part, BigDecimal::add);
                    if (claim.status().equals("SETTLED")) {
                        heldSettled.merge(s.personId(), part, BigDecimal::add);
                    } else if (ClaimController.isOpen(claim)) {
                        heldOpen.merge(s.personId(), part, BigDecimal::add);
                    }
                }
            }
        }
        return new Shared(given, held, heldSettled, heldOpen);
    }

    /** A sheet total of per-person figures: with three or more, the single highest and lowest are left out. */
    static BigDecimal trimmedSum(List<BigDecimal> figures) {
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        for (BigDecimal f : figures) {
            sum = sum.add(f);
        }
        if (figures.size() < 3) {
            return sum;
        }
        return sum.subtract(java.util.Collections.max(figures)).subtract(java.util.Collections.min(figures));
    }

    /**
     * The audit lines a change from {@code before} to {@code after} adds after its own: ROLLUP per
     * person whose figures moved (a new person counts as moved), then TOTALS when a total moved,
     * then ALERT per person (in list order) whose due-total crossed above the alert threshold.
     */
    public static List<String> lines(String sheet, String user, Snapshot before, Snapshot after) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures was = before.people().get(e.getKey());
            Figures now = e.getValue();
            if (was == null || !was.claimed().equals(now.claimed()) || !was.dueTotal().equals(now.dueTotal())
                    || !was.overdueTotal().equals(now.overdueTotal())) {
                out.add(Audit.line("ROLLUP", sheet, user,
                        "person", now.name(), "claimed", now.claimed(), "due-total", now.dueTotal(),
                        "overdue-total", now.overdueTotal()));
            }
        }
        if (!Objects.equals(before.claimedTotal(), after.claimedTotal())
                || !Objects.equals(before.dueTotal(), after.dueTotal())
                || !Objects.equals(before.overdueTotal(), after.overdueTotal())) {
            out.add(Audit.line("TOTALS", sheet, user,
                    "claimed-total", after.claimedTotal(), "due-total", after.dueTotal(),
                    "overdue-total", after.overdueTotal()));
        }
        // ALERT per person whose due-total crossed from at or below the threshold (or none) to above it.
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            if (after.above(e.getKey()) && !before.above(e.getKey())) {
                out.add(Audit.line("ALERT", sheet, user,
                        "name", e.getValue().name(), "due-total", e.getValue().dueTotal()));
            }
        }
        return out;
    }

    /**
     * Each person's score as the store (in this transaction) holds it now, in list order, name to
     * score (a list: two people may share a name): the dues of their SETTLED claims that count live and correct nothing, divided by 100,
     * minus 5 for every open claim of theirs that counts live and is overdue, rounded half to even.
     */
    public static List<Map.Entry<String, Long>> scores(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        Map<Long, List<PersonController.Hold>> holds = PersonController.countingHoldsBySheet(c, sheet);
        List<Map.Entry<String, Long>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    List<PersonController.Hold> held = holds.getOrDefault(id, List.of());
                    BigDecimal settled = BigDecimal.ZERO;
                    int overdue = 0;
                    for (ClaimController.Claim claim : claims.getOrDefault(id, List.of())) {
                        if (!PersonController.countsLive(claim, held)) {
                            continue;
                        }
                        if (claim.status().equals("SETTLED")) {
                            if (claim.corrects() != null) {
                                continue;
                            }
                            BigDecimal d = ClaimController.dueNow(c, sheet, claim);
                            if (d != null) {
                                settled = settled.add(d);
                            }
                        } else if (ClaimController.isOpen(claim)
                                && ClaimController.graceEnd(c, sheet, claim).isBefore(today)) {
                            overdue++;
                        }
                    }
                    long score = settled.movePointLeft(2).subtract(BigDecimal.valueOf(5L * overdue))
                            .setScale(0, java.math.RoundingMode.HALF_EVEN).longValueExact();
                    out.add(Map.entry(rs.getString(2), score));
                }
            }
        }
        return out;
    }
}
