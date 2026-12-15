package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Each pool member's cut of the pot, worked out on the server exactly as the screen works it out live
 * ({@code cuts.svelte.ts}): a pool in no pool takes the sheet's pot, a member pool takes its cut there as its pot;
 * a balanced pool with a pot gives each member in force on the sheet's today the pot times their share over the
 * shares of the members with a cut, rounded half to even to the cent, a retired or held member cutting 0.00, and
 * what is left of the pot going to the member with the smallest non-zero cut (the latest added on a tie), else to
 * the last member with a cut and a share.
 * <p>
 * A close or soft-close of a period fixes these cuts for it ({@code period_pool_cut}); a reopen removes them.
 */
final class PoolCuts {

    private PoolCuts() {
    }

    /** The cuts of the sheet's pools now, in cents (by pool name, then member key), pools in the order listed. */
    static Map<String, Map<String, Long>> of(Connection c, String sheet) throws SQLException {
        List<PoolController.Pool> list = PoolController.of(c, sheet);
        String pot = SettingsController.pot(c, sheet);
        LocalDate today = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    today = rs.getObject(1, LocalDate.class);
                }
            }
        }
        Map<Long, Boolean> retired = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, retired_from FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date d = rs.getDate(2);
                    retired.put(rs.getLong(1), d != null);
                }
            }
        }
        Map<Long, Holds> holds = Holds.ofSheet(c, sheet);
        Ctx ctx = new Ctx(today, retired, holds);

        Map<String, PoolController.Pool> byName = new LinkedHashMap<>();
        for (PoolController.Pool p : list) {
            byName.putIfAbsent(p.name(), p);
        }
        Map<String, String> parent = new HashMap<>();
        for (PoolController.Pool p : list) {
            for (PoolController.Member m : p.members()) {
                if (m.pool() != null) {
                    parent.put(m.pool(), p.name());
                }
            }
        }
        Map<String, Map<String, Long>> out = new LinkedHashMap<>();
        for (PoolController.Pool p : list) {
            Set<String> seen = new HashSet<>();
            seen.add(p.name());
            resolve(p.name(), seen, byName, parent, pot, ctx, out);
        }
        return out;
    }

    private record Ctx(LocalDate today, Map<Long, Boolean> retired, Map<Long, Holds> holds) {
    }

    private static Map<String, Long> resolve(String name, Set<String> seen, Map<String, PoolController.Pool> byName,
            Map<String, String> parent, String pot, Ctx ctx, Map<String, Map<String, Long>> out) {
        Map<String, Long> done = out.get(name);
        if (done != null) {
            return done;
        }
        PoolController.Pool pool = byName.get(name);
        String poolPot = null;
        String above = parent.get(name);
        if (above == null || !byName.containsKey(above)) {
            poolPot = pot;
        } else if (!seen.contains(above)) {
            Set<String> next = new HashSet<>(seen);
            next.add(name);
            Long cut = resolve(above, next, byName, parent, pot, ctx, out).get("pool:" + name);
            poolPot = cut == null ? null : BigDecimal.valueOf(cut, 2).toPlainString();
        }
        Map<String, Long> each = cuts(pool, poolPot, ctx);
        out.put(name, each);
        return each;
    }

    /** Each person's cut total now (by person id, two decimals): their cuts across every pool they are a member of. */
    static Map<Long, BigDecimal> personTotals(Connection c, String sheet) throws SQLException {
        List<PoolController.Pool> list = PoolController.of(c, sheet);
        if (list.isEmpty()) {
            return Map.of();
        }
        Map<String, Map<String, Long>> all = of(c, sheet);
        Map<Long, BigDecimal> out = new HashMap<>();
        for (PoolController.Pool p : list) {
            Map<String, Long> cuts = all.get(p.name());
            if (cuts == null) {
                continue;
            }
            for (PoolController.Member m : p.members()) {
                if (m.personId() == null) {
                    continue;
                }
                Long v = cuts.get(key(m));
                if (v != null) {
                    out.merge(m.personId(), BigDecimal.valueOf(v, 2), BigDecimal::add);
                }
            }
        }
        return out;
    }

    /** A member's key among its pool's members: the person's id, or pool:<name> for a member pool. */
    static String key(PoolController.Member m) {
        return m.personId() != null ? String.valueOf(m.personId()) : "pool:" + m.pool();
    }

    private static boolean inForce(PoolController.Member m, Ctx ctx) {
        return PoolController.inForce(m, ctx.today() == null ? null : ctx.today().toString());
    }

    private static boolean retired(PoolController.Member m, Ctx ctx) {
        if (m.personId() == null) {
            return false;
        }
        Boolean r = ctx.retired().get(m.personId());
        return r != null ? r : m.retired();
    }

    private static boolean held(PoolController.Member m, Ctx ctx) {
        if (m.personId() == null || ctx.today() == null) {
            return false;
        }
        Holds h = ctx.holds().get(m.personId());
        return h != null && h.covers(ctx.today());
    }

    private static long cents(String text) {
        if (text == null) {
            return 0;
        }
        return new BigDecimal(text.trim()).movePointRight(2).longValueExact();
    }

    private static long totalCents(PoolController.Pool pool, Ctx ctx) {
        long t = 0;
        for (PoolController.Member m : pool.members()) {
            if (inForce(m, ctx)) {
                t += cents(m.share());
            }
        }
        return t;
    }

    private static Map<String, Long> cuts(PoolController.Pool pool, String potText, Ctx ctx) {
        Map<String, Long> each = new LinkedHashMap<>();
        if (potText == null || totalCents(pool, ctx) != 10000) {
            return each;
        }
        long pot = cents(potText);
        List<PoolController.Member> members = pool.members().stream().filter(m -> inForce(m, ctx)).toList();
        if (members.stream().allMatch(m -> retired(m, ctx))) {
            return each;
        }
        long total = 0;
        for (PoolController.Member m : members) {
            if (!retired(m, ctx) && !held(m, ctx)) {
                total += cents(m.share());
            }
        }
        long sum = 0;
        PoolController.Member smallest = null;
        PoolController.Member lastShared = null;
        for (PoolController.Member m : members) {
            if (retired(m, ctx) || held(m, ctx) || total == 0) {
                each.put(key(m), 0L);
                continue;
            }
            long share = cents(m.share());
            long n = pot * share;
            long q = Math.floorDiv(n, total);
            long rem = Math.floorMod(n, total);
            long twice = rem * 2;
            if (twice > total || (twice == total && Math.floorMod(q, 2) == 1)) {
                q += 1;
            }
            each.put(key(m), q);
            sum += q;
            if (share != 0) {
                lastShared = m;
            }
            if (q != 0 && (smallest == null || q <= each.get(key(smallest)))) {
                smallest = m;
            }
        }
        PoolController.Member taker = smallest != null ? smallest : lastShared;
        if (taker != null) {
            each.put(key(taker), each.get(key(taker)) + pot - sum);
        }
        return each;
    }

    /** Fixes the sheet's cuts now as the period's: its earlier rows go first. */
    static void fix(Connection c, String sheet, long periodId) throws SQLException {
        clear(c, periodId);
        Map<String, Map<String, Long>> all = of(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_pool_cut (period_id, pool, member_key, cut, seq) VALUES (?, ?, ?, ?, ?)")) {
            int seq = 0;
            for (Map.Entry<String, Map<String, Long>> p : all.entrySet()) {
                for (Map.Entry<String, Long> m : p.getValue().entrySet()) {
                    ps.setLong(1, periodId);
                    ps.setString(2, p.getKey());
                    ps.setString(3, m.getKey());
                    ps.setBigDecimal(4, BigDecimal.valueOf(m.getValue(), 2));
                    ps.setInt(5, seq++);
                    ps.addBatch();
                }
            }
            ps.executeBatch();
        }
    }

    /** Removes the period's fixed cuts: it is live again. */
    static void clear(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_pool_cut WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
    }

    /** The fixed cuts of the sheet's periods: by period id, then pool name, then member key (two decimals). */
    static Map<Long, Map<String, Map<String, String>>> fixed(Connection c, String sheet) throws SQLException {
        Map<Long, Map<String, Map<String, String>>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT t.period_id, t.pool, t.member_key, t.cut FROM period_pool_cut t JOIN period p ON p.id = t.period_id "
                        + "WHERE p.sheet_id = ? ORDER BY t.period_id, t.seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                            .computeIfAbsent(rs.getString(2), k -> new LinkedHashMap<>())
                            .put(rs.getString(3), ClaimController.money(rs.getBigDecimal(4)));
                }
            }
        }
        return out;
    }
}
