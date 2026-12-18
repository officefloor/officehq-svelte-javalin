package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Each person's cut total, worked out exactly as the screen works it out ({@code pools.ts}): the sheet's
 * pot shared out over its pools (and its crews, each a pool at equal shares), a nested pool sharing out its
 * own cut, a retired or held person cutting nothing, a membership out of its dates left out.
 */
final class Cuts {

    private Cuts() {
    }

    private record M(Long personId, Long poolId, String name, long share, String from, String to) {
        String key() {
            return poolId != null ? "pool-" + name : String.valueOf(personId);
        }
    }

    private record P(long id, List<M> members) {
    }

    /** Each person's cut total in cents, by person id, on the day (the sheet's today). */
    static Map<Long, Long> totals(Connection c, String sheet, LocalDate day) throws SQLException {
        BigDecimal pot = SettingsController.pot(c, sheet);
        List<P> pools = new ArrayList<>();
        for (PoolController.Pool p : PoolController.pools(c, sheet)) {
            List<M> ms = new ArrayList<>();
            for (PoolController.Member m : p.members()) {
                ms.add(new M(m.personId(), m.poolId(), m.name(), cents(m.share()), m.from(), m.to()));
            }
            pools.add(new P(p.id(), ms));
        }
        for (CrewController.Crew k : CrewController.crews(c, sheet)) {
            List<Long> people = new ArrayList<>();
            List<String> names = new ArrayList<>();
            if (k.leadId() != null) {
                people.add(k.leadId());
                names.add(k.lead() == null ? "" : k.lead());
            }
            for (CrewController.Member m : k.members()) {
                people.add(m.personId());
                names.add(m.name());
            }
            long[] shares = splitShares(people.size());
            List<M> ms = new ArrayList<>();
            for (int i = 0; i < people.size(); i++) {
                ms.add(new M(people.get(i), null, names.get(i), shares[i], null, null));
            }
            pools.add(new P(-k.id(), ms));
        }
        Set<Long> retired = new HashSet<>();
        Set<Long> held = new HashSet<>();
        String today = day.toString();
        for (Map.Entry<Long, List<PersonController.Hold>> e : PersonController.holds(c, sheet).entrySet()) {
            for (PersonController.Hold h : e.getValue()) {
                if (h.from().compareTo(today) <= 0 && (h.to() == null || today.compareTo(h.to()) <= 0)) {
                    held.add(e.getKey());
                }
            }
        }
        try (var ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    retired.add(rs.getLong(1));
                }
            }
        }
        Map<Long, Map<String, Long>> cuts = poolCuts(pools, retired, pot == null ? null : pot.movePointRight(2).longValueExact(), held, today);
        Map<Long, Long> totals = new HashMap<>();
        for (P pool : pools) {
            Map<String, Long> poolCut = cuts.get(pool.id());
            if (poolCut == null) {
                continue;
            }
            for (M m : pool.members()) {
                if (m.personId() == null) {
                    continue;
                }
                Long cut = poolCut.get(m.key());
                if (cut != null) {
                    totals.merge(m.personId(), cut, Long::sum);
                }
            }
        }
        return totals;
    }

    private static long cents(String money) {
        return new BigDecimal(money).setScale(2).movePointRight(2).longValueExact();
    }

    private static long[] splitShares(int n) {
        if (n == 0) {
            return new long[0];
        }
        long q = 10000 / n;
        long r = 10000 % n;
        long each = 2 * r > n || (2 * r == n && q % 2 == 1) ? q + 1 : q;
        long[] shares = new long[n];
        java.util.Arrays.fill(shares, each);
        shares[0] += 10000 - each * n;
        return shares;
    }

    private static boolean inForce(M m, String day) {
        return (m.from() == null || m.from().compareTo(day) <= 0) && (m.to() == null || day.compareTo(m.to()) <= 0);
    }

    private static Map<Long, Map<String, Long>> poolCuts(List<P> pools, Set<Long> retired, Long pot, Set<Long> held, String day) {
        Map<Long, Map<String, Long>> out = new HashMap<>();
        Set<Long> nested = new HashSet<>();
        for (P p : pools) {
            for (M m : p.members()) {
                if (m.poolId() != null) {
                    nested.add(m.poolId());
                }
            }
        }
        Set<Long> seen = new HashSet<>();
        for (P p : pools) {
            if (!nested.contains(p.id())) {
                share(p, pot, pools, retired, held, day, seen, out);
            }
        }
        return out;
    }

    private static void share(P pool, Long pot, List<P> pools, Set<Long> retired, Set<Long> held, String day,
            Set<Long> seen, Map<Long, Map<String, Long>> out) {
        if (!seen.add(pool.id())) {
            return;
        }
        List<M> inDates = pool.members().stream().filter(m -> inForce(m, day)).toList();
        Map<String, Long> cuts = cutsOf(inDates, pot, retired, held);
        out.put(pool.id(), cuts);
        for (M m : inDates) {
            if (m.poolId() == null) {
                continue;
            }
            for (P child : pools) {
                if (child.id() == m.poolId()) {
                    share(child, cuts.get(m.key()), pools, retired, held, day, seen, out);
                    break;
                }
            }
        }
    }

    private static Map<String, Long> cutsOf(List<M> members, Long pot, Set<Long> retired, Set<Long> held) {
        Map<String, Long> cuts = new HashMap<>();
        if (pot == null || members.stream().mapToLong(M::share).sum() != 10000) {
            return cuts;
        }
        if (!members.isEmpty() && members.stream().allMatch(m -> m.personId() != null && retired.contains(m.personId()))) {
            return cuts;
        }
        long shares = 0;
        for (M m : members) {
            shares += cutShare(m, retired, held);
        }
        long sum = 0;
        M smallest = null;
        M lastWithShare = null;
        for (M m : members) {
            long share = cutShare(m, retired, held);
            long cut = share == 0 ? 0 : proportion(pot, share, shares);
            cuts.put(m.key(), cut);
            sum += cut;
            if (share > 0) {
                lastWithShare = m;
            }
            if (cut != 0 && (smallest == null || Math.abs(cut) <= Math.abs(cuts.getOrDefault(smallest.key(), 0L)))) {
                smallest = m;
            }
        }
        M taker = smallest != null ? smallest : lastWithShare;
        if (taker != null) {
            cuts.put(taker.key(), cuts.getOrDefault(taker.key(), 0L) + pot - sum);
        }
        return cuts;
    }

    private static long cutShare(M m, Set<Long> retired, Set<Long> held) {
        return m.personId() != null && (held.contains(m.personId()) || retired.contains(m.personId())) ? 0 : m.share();
    }

    private static long proportion(long amount, long part, long whole) {
        if (amount < 0) {
            return -proportion(-amount, part, whole);
        }
        BigInteger product = BigInteger.valueOf(amount).multiply(BigInteger.valueOf(part));
        BigInteger d = BigInteger.valueOf(whole);
        BigInteger[] qr = product.divideAndRemainder(d);
        BigInteger q = qr[0];
        int cmp = qr[1].shiftLeft(1).compareTo(d);
        boolean up = cmp > 0 || (cmp == 0 && q.testBit(0));
        return (up ? q.add(BigInteger.ONE) : q).longValueExact();
    }
}
