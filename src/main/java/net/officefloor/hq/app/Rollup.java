package net.officefloor.hq.app;

import io.javalin.http.Context;
import io.javalin.http.Handler;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The sheet's figures as the screen shows them: each person's claimed and due-total, and the
 * sheet's claimed-total and due-total. A change wrapped by {@link #tracked(Handler)} is followed in
 * the audit, after its own lines, by one {@code ROLLUP} line per person whose figures moved (people
 * in the order they were added; a new person counts as moved), then one {@code TOTALS} line when
 * the sheet's totals moved (overdue-totals included, so a new today can move them). A change that moves no figure adds no such line; a refused change
 * adds none. When the sheet has an alert threshold, those lines are followed by one {@code ALERT}
 * line per person (in list order) whose due-total went from at or below it (or none) to above it.
 */
public final class Rollup {

    /** One lock per sheet: a tracked change and its before/after figures are taken one at a time. */
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private Rollup() {
    }

    /**
     * One person's figures: due is "n/a" when they have none; overdue is their counted overdue
     * claims' dues; grade is the grade they have in force on the sheet's today; retired is whether
     * they are retired (from any date); score is their score as the screen shows it (their
     * settled figure, SETTLED claims that correct nothing, divided by 100, minus 5 for each counted overdue claim, rounded half to even);
     * overdueCount is the number of their counted overdue claims; settledTotal and openTotal are
     * their settled-total and open-total as the screen shows them (the dues of their counted SETTLED,
     * or OPEN and PENDING, claims less others' parts, plus their parts of such claims shared with
     * them; not capped); cutTotal is their cut total across the pools that show cuts.
     */
    record Figures(String name, BigDecimal claimed, String due, BigDecimal overdue, String grade, boolean retired,
            java.util.Set<String> keys, long score, int overdueCount, BigDecimal settledTotal, BigDecimal openTotal,
            BigDecimal cutTotal) {
    }

    /** The sheet's figures: per person (in the order they were added), the totals, and per status the
     *  count of the sheet's claims in it (statuses with none left out). */
    record Snapshot(Map<Long, Figures> people, BigDecimal claimedTotal, BigDecimal dueTotal,
            BigDecimal overdueTotal, Map<String, Integer> statuses) {
    }

    /** Wraps a handler of a change to the sheet named by the {@code id} path parameter. */
    public static Handler tracked(Handler handler) {
        return ctx -> {
            String sheet = ctx.pathParam("id").trim();
            synchronized (lock(sheet)) {
                Snapshot before = snapshot(sheet);
                handler.handle(ctx);
                Snapshot after = snapshot(sheet);
                record(ctx, sheet, before, after);
            }
        };
    }

    /** The lock a tracked change of the sheet holds while it runs. */
    static Object lock(String sheet) {
        return LOCKS.computeIfAbsent(sheet, k -> new Object());
    }

    /**
     * Records the figures that moved between {@code before} and {@code after}; a change that takes
     * the lock and snapshots itself calls it so its rollup lines can fall between its own lines.
     */
    static void record(Context ctx, String sheet, Snapshot before, Snapshot after) {
        String user = Audit.user(ctx);
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (was == null || was.claimed().compareTo(now.claimed()) != 0 || !was.due().equals(now.due())
                    || was.overdue().compareTo(now.overdue()) != 0) {
                Audit.change("ROLLUP", sheet, user, "person=" + now.name(),
                        "claimed=" + ClaimController.money(now.claimed()), "due-total=" + now.due(),
                        "overdue-total=" + ClaimController.money(now.overdue()));
            }
        }
        if (before.claimedTotal().compareTo(after.claimedTotal()) != 0
                || before.dueTotal().compareTo(after.dueTotal()) != 0
                || before.overdueTotal().compareTo(after.overdueTotal()) != 0) {
            Audit.change("TOTALS", sheet, user, "claimed-total=" + ClaimController.money(after.claimedTotal()),
                    "due-total=" + ClaimController.money(after.dueTotal()),
                    "overdue-total=" + ClaimController.money(after.overdueTotal()));
        }
        BigDecimal threshold = alertThreshold(sheet);
        if (threshold == null) {
            return;
        }
        for (Map.Entry<Long, Figures> e : after.people().entrySet()) {
            Figures now = e.getValue();
            Figures was = before.people().get(e.getKey());
            if (above(now.due(), threshold) && (was == null || !above(was.due(), threshold))) {
                Audit.change("ALERT", sheet, user, "name=" + now.name(), "due-total=" + now.due());
            }
        }
    }

    /** The sheet's alert threshold; null when it is off (or the sheet is gone). */
    private static BigDecimal alertThreshold(String sheet) {
        try (Connection c = Database.dataSource().getConnection()) {
            return SettingsController.alertThreshold(c, sheet);
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Whether a due-total ("n/a" when none) is above the threshold. */
    private static boolean above(String due, BigDecimal threshold) {
        return !"n/a".equals(due) && new BigDecimal(due).compareTo(threshold) > 0;
    }

    /** The sheet's figures now; empty when the sheet does not exist. */
    static Snapshot snapshot(String sheet) throws SQLException {
        Map<Long, Figures> people = new LinkedHashMap<>();
        BigDecimal claimedTotal = BigDecimal.ZERO.setScale(2);
        BigDecimal dueTotal = BigDecimal.ZERO.setScale(2);
        BigDecimal overdueTotal = BigDecimal.ZERO.setScale(2);
        List<BigDecimal> dues = new java.util.ArrayList<>();
        List<BigDecimal> overdues = new java.util.ArrayList<>();
        // Per status: the count of the sheet's claims in it.
        Map<String, Integer> statuses = new LinkedHashMap<>();
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today;
            try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return new Snapshot(people, claimedTotal, dueTotal, overdueTotal, statuses);
                    }
                    today = rs.getDate(1).toLocalDate();
                }
            }
            Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsBySheet(c, sheet);
            for (List<ClaimController.Claim> list : claims.values()) {
                for (ClaimController.Claim claim : list) {
                    statuses.merge(claim.status(), 1, Integer::sum);
                }
            }
            ClaimController.Late late = ClaimController.late(c, sheet);
            Map<Long, List<PersonController.Hold>> holds = PersonController.countingHoldsBySheet(c, sheet, today);
            // Per person: their cut total in cents (across every pool showing cuts); the cap covers it.
            Map<String, Long> cutTotals = new java.util.HashMap<>();
            for (Map<String, Long> cuts : PoolCuts.now(c, sheet).values()) {
                cuts.forEach((key, cut) -> cutTotals.merge(key, cut, Long::sum));
            }
            // Per person: their name and aliases as names are compared (trimmed, lower-cased).
            Map<Long, java.util.Set<String>> keys = new java.util.HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, alias_key FROM person_alias WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        keys.computeIfAbsent(rs.getLong(1), k -> new java.util.LinkedHashSet<>()).add(rs.getString(2));
                    }
                }
            }
            // Per counting claim: its figure (null: n/a); per holder: their parts of shared claims.
            Map<Long, BigDecimal> figures = new java.util.HashMap<>();
            Map<Long, BigDecimal> owns = new java.util.HashMap<>();
            Map<Long, List<BigDecimal>> parts = new java.util.HashMap<>();
            // Per holder: their parts of shared SETTLED claims, and of shared OPEN and PENDING ones.
            Map<Long, BigDecimal> settledParts = new java.util.HashMap<>();
            Map<Long, BigDecimal> openParts = new java.util.HashMap<>();
            Map<Long, List<ShareController.Share>> shares = ShareController.bySheet(c, sheet);
            for (Map.Entry<Long, List<ClaimController.Claim>> e : claims.entrySet()) {
                List<PersonController.Hold> held = holds.getOrDefault(e.getKey(), List.of());
                for (ClaimController.Claim claim : e.getValue()) {
                    if (!ClaimController.counts(claim, held)) {
                        continue;
                    }
                    BigDecimal figure;
                    if (claim.due() != null) {
                        figure = new BigDecimal(claim.due());
                    } else if (ClaimController.bound(claim)) {
                        figure = claim.statedDue() == null ? null : new BigDecimal(claim.statedDue());
                    } else {
                        figure = ClaimController.currentDue(c, sheet, claim.id());
                    }
                    figure = ClaimController.withLate(figure, late, claim);
                    if (figure != null) {
                        BigDecimal own = figure;
                        for (ShareController.Share share : shares.getOrDefault(claim.id(), List.of())) {
                            if (share.personId() == claim.personId()) {
                                continue;
                            }
                            BigDecimal part = ShareController.part(c, sheet, claim, figure, share);
                            if (part == null) {
                                continue;
                            }
                            parts.computeIfAbsent(share.personId(), k -> new java.util.ArrayList<>()).add(part);
                            if ("SETTLED".equals(claim.status())) {
                                settledParts.merge(share.personId(), part, BigDecimal::add);
                            } else if (live(claim)) {
                                openParts.merge(share.personId(), part, BigDecimal::add);
                            }
                            own = own.subtract(part);
                        }
                        owns.put(claim.id(), own);
                    }
                    figures.put(claim.id(), figure);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT p.id, p.name, " + PersonController.gradeOnSql("?")
                            + ", p.retired_from FROM person p WHERE p.sheet_id = ? ORDER BY COALESCE(p.list_pos, p.id)")) {
                ps.setDate(1, java.sql.Date.valueOf(today));
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long id = rs.getLong(1);
                        String grade = rs.getString(3);
                        List<PersonController.Hold> held = holds.getOrDefault(id, List.of());
                        BigDecimal claimed = BigDecimal.ZERO.setScale(2);
                        BigDecimal due = BigDecimal.ZERO.setScale(2);
                        BigDecimal overdue = BigDecimal.ZERO.setScale(2);
                        BigDecimal settled = BigDecimal.ZERO.setScale(2);
                        BigDecimal settledTotal = settledParts.getOrDefault(id, BigDecimal.ZERO.setScale(2));
                        BigDecimal openTotal = openParts.getOrDefault(id, BigDecimal.ZERO.setScale(2));
                        int overdueCount = 0;
                        boolean fixed = false;
                        // The cap is the one in force on the date of their latest claim that counts.
                        LocalDate latest = null;
                        for (ClaimController.Claim claim : claims.getOrDefault(id, List.of())) {
                            if (claim.corrects() == null && ClaimController.countsClaimed(claim, held)) {
                                // A correction does not count toward claimed; its due still counts.
                                // A hold leaves a claim in claimed: only its due leaves the totals.
                                claimed = claimed.add(new BigDecimal(claim.amount()));
                            }
                            if (!ClaimController.counts(claim, held)) {
                                continue;
                            }
                            LocalDate dated = LocalDate.parse(claim.date());
                            if (latest == null || dated.isAfter(latest)) {
                                latest = dated;
                            }
                            // The due-total counts the figure less any holders' parts; overdue and
                            // the score count the whole figure.
                            BigDecimal figure = figures.get(claim.id());
                            fixed |= figure != null || claim.due() != null;
                            if (overdue(claim, late)) {
                                overdueCount++;
                            }
                            if (figure != null && "SETTLED".equals(claim.status()) && claim.corrects() == null) {
                                // A correction does not count toward the score's settled figure.
                                settled = settled.add(figure);
                            }
                            if (figure != null) {
                                due = due.add(owns.get(claim.id()));
                                if ("SETTLED".equals(claim.status())) {
                                    settledTotal = settledTotal.add(owns.get(claim.id()));
                                } else if (live(claim)) {
                                    openTotal = openTotal.add(owns.get(claim.id()));
                                }
                                if (overdue(claim, late)) {
                                    overdue = overdue.add(figure);
                                }
                            }
                        }
                        // Their parts of claims shared with them.
                        for (BigDecimal part : parts.getOrDefault(id, List.of())) {
                            due = due.add(part);
                            fixed = true;
                        }
                        // As the screen shows it: n/a when the grade in force today has no rate
                        // today and no counted claim has a figure.
                        boolean none = !fixed && !RateController.hasRate(c, sheet, grade, today);
                        BigDecimal cutTotal = BigDecimal.valueOf(cutTotals.getOrDefault(String.valueOf(id), 0L), 2);
                        BigDecimal cap = SettingsController.capOn(c, sheet, latest == null ? today : latest);
                        due = SettingsController.capped(due, cap == null ? null
                                : cap.subtract(BigDecimal.valueOf(cutTotals.getOrDefault(String.valueOf(id), 0L), 2))
                                        .max(BigDecimal.ZERO.setScale(2)));
                        people.put(id, new Figures(rs.getString(2), claimed,
                                none ? "n/a" : Objects.requireNonNull(ClaimController.money(due)), overdue, grade,
                                rs.getDate(4) != null, personKeys(rs.getString(2), keys.get(id)),
                                score(settled, overdueCount), overdueCount, settledTotal, openTotal, cutTotal));
                        claimedTotal = claimedTotal.add(claimed);
                        overdues.add(overdue);
                        if (!none) {
                            dues.add(due);
                        }
                    }
                }
            }
        }
        return new Snapshot(people, claimedTotal, trimmedSum(dues), trimmedSum(overdues), statuses);
    }

    /** A score: the settled-total divided by 100, minus 5 per overdue claim, rounded half to even. */
    private static long score(BigDecimal settled, int overdueCount) {
        return settled.divide(BigDecimal.valueOf(100)).subtract(BigDecimal.valueOf(5L * overdueCount))
                .setScale(0, java.math.RoundingMode.HALF_EVEN).longValueExact();
    }

    private static java.util.Set<String> personKeys(String name, java.util.Set<String> aliases) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        out.add(PersonController.key(name));
        if (aliases != null) {
            out.addAll(aliases);
        }
        return out;
    }

    /** The figures added up; with three or more, the single highest and lowest are left out. */
    static BigDecimal trimmedSum(List<BigDecimal> figures) {
        BigDecimal sum = figures.stream().reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
        if (figures.size() >= 3) {
            sum = sum.subtract(figures.stream().max(BigDecimal::compareTo).orElseThrow())
                    .subtract(figures.stream().min(BigDecimal::compareTo).orElseThrow());
        }
        return sum;
    }

    /** OPEN or PENDING: not yet settled. */
    private static boolean live(ClaimController.Claim claim) {
        return "OPEN".equals(claim.status()) || "PENDING".equals(claim.status());
    }

    /** As the screen has it: OPEN or PENDING with its due-by (plus any grace of its grade) before today. */
    private static boolean overdue(ClaimController.Claim claim, ClaimController.Late late) {
        return ("OPEN".equals(claim.status()) || "PENDING".equals(claim.status()))
                && claim.dueBy() != null
                && late.overdue(claim.personId(), LocalDate.parse(claim.date()), LocalDate.parse(claim.dueBy()));
    }
}
