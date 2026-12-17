package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Every pool member's cut as the sheet stands now, worked out as the screen works it out (see
 * {@code cuts} in {@code pools.svelte.ts}): the pools and the crews' pools, their members in force
 * on the sheet's today, the sheet's pot, retirements and the holds in force today. A closing period
 * fixes these figures in {@code period_pool_cut} (see {@link #fix}); reopening deletes them.
 */
final class PoolCuts {

    private static final int MAX_DEPTH = 3;

    private PoolCuts() {
    }

    /** A member as the cut sees it: a person (personId) or a pool (poolId), share in cents. */
    private record M(Long personId, Long poolId, String name, long share, String from, String to) {
        String key() {
            return poolId != null ? "pool-" + name : String.valueOf(personId);
        }
    }

    private record P(long id, String name, List<M> members) {
    }

    /** Fixes every pool member's cut for the period as it stands now, replacing any fixed before. */
    static void fix(Connection c, String sheet, long periodId) throws SQLException {
        clear(c, periodId);
        Map<Long, Map<String, Long>> all = now(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_pool_cut (period_id, pool_id, member_key, cut) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, Map<String, Long>> pool : all.entrySet()) {
                for (Map.Entry<String, Long> m : pool.getValue().entrySet()) {
                    ps.setLong(1, periodId);
                    ps.setLong(2, pool.getKey());
                    ps.setString(3, m.getKey());
                    ps.setBigDecimal(4, BigDecimal.valueOf(m.getValue(), 2));
                    ps.addBatch();
                }
            }
            ps.executeBatch();
        }
    }

    /** Deletes the period's fixed cuts. */
    static void clear(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_pool_cut WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
    }

    /** The period's fixed cuts: pool id (a crew's negated) -> member key -> cut (two decimals). */
    static Map<String, Map<String, String>> fixed(Connection c, long periodId) throws SQLException {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool_id, member_key, cut FROM period_pool_cut WHERE period_id = ? ORDER BY pool_id, member_key")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(String.valueOf(rs.getLong(1)), k -> new LinkedHashMap<>())
                            .put(rs.getString(2), ClaimController.money(rs.getBigDecimal(3)));
                }
            }
        }
        return out;
    }

    /** Each pool's members' cuts in cents as the sheet stands now, for the pools that show cuts. */
    static Map<Long, Map<String, Long>> now(Connection c, String sheet) throws SQLException {
        String today = SheetController.today(c, sheet).toString();
        List<P> pools = new ArrayList<>();
        for (PoolController.Pool p : PoolController.list(c, sheet)) {
            List<M> members = new ArrayList<>();
            for (PoolController.Member m : p.members()) {
                members.add(new M(m.personId(), m.poolId(), m.name(), cents(m.share()), m.from(), m.to()));
            }
            pools.add(new P(p.id(), p.name(), members));
        }
        for (CrewController.Crew crew : CrewController.list(c, sheet)) {
            List<Long> ids = new ArrayList<>();
            if (crew.leadId() != null) {
                ids.add(crew.leadId());
            }
            for (CrewController.Member m : crew.members()) {
                ids.add(m.personId());
            }
            List<M> members = new ArrayList<>();
            if (!ids.isEmpty()) {
                long each = divHalfEven(10000, ids.size());
                for (int i = 0; i < ids.size(); i++) {
                    long share = i == 0 ? each + (10000 - each * ids.size()) : each;
                    members.add(new M(ids.get(i), null, null, share, null, null));
                }
            }
            pools.add(new P(-crew.id(), crew.name(), members));
        }
        Set<Long> retired = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    retired.add(rs.getLong(1));
                }
            }
        }
        Map<Long, List<PersonController.Hold>> holds = PersonController.holdsBySheet(c, sheet);
        Long pot = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT pot FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getBigDecimal(1) != null) {
                    pot = rs.getBigDecimal(1).setScale(2).unscaledValue().longValueExact();
                }
            }
        }
        View view = new View(pools, today, pot, retired, holds);
        Map<Long, Map<String, Long>> out = new LinkedHashMap<>();
        for (P p : pools) {
            Map<String, Long> cuts = view.cuts(p, 0);
            if (cuts != null) {
                out.put(p.id(), cuts);
            }
        }
        return out;
    }

    private record View(List<P> pools, String today, Long pot, Set<Long> retired,
            Map<Long, List<PersonController.Hold>> holds) {

        boolean inForce(M m) {
            return (m.from() == null || m.from().compareTo(today) <= 0) && (m.to() == null || today.compareTo(m.to()) <= 0);
        }

        boolean isRetired(M m) {
            return m.personId() != null && retired.contains(m.personId());
        }

        boolean onHold(M m) {
            return m.personId() != null
                    && holds.getOrDefault(m.personId(), List.of()).stream().anyMatch(h -> h.covers(today));
        }

        P parentOf(long id) {
            for (P p : pools) {
                for (M m : p.members()) {
                    if (m.poolId() != null && m.poolId() == id) {
                        return p;
                    }
                }
            }
            return null;
        }

        Long potOf(P pool, int depth) {
            P parent = parentOf(pool.id());
            if (parent == null || depth > MAX_DEPTH) {
                return parent == null ? pot : null;
            }
            Map<String, Long> above = cuts(parent, depth + 1);
            return above == null ? null : above.get("pool-" + pool.name());
        }

        Map<String, Long> cuts(P pool, int depth) {
            List<M> members = pool.members().stream().filter(this::inForce).toList();
            long total = members.stream().mapToLong(M::share).sum();
            if (total != 10000) {
                return null;
            }
            Long pot = potOf(pool, depth);
            if (pot == null) {
                return null;
            }
            if (!members.isEmpty() && members.stream().allMatch(this::isRetired)) {
                return null;
            }
            Map<String, Long> out = new LinkedHashMap<>();
            for (M m : members) {
                out.put(m.key(), 0L);
            }
            List<M> withCut = members.stream().filter(m -> !onHold(m) && !isRetired(m)).toList();
            long divisor = withCut.stream().mapToLong(M::share).sum();
            if (divisor == 0) {
                return out;
            }
            long rest = pot;
            M smallest = null;
            M lastWithShare = null;
            for (M m : withCut) {
                long cut = divHalfEven(pot * m.share(), divisor);
                out.put(m.key(), cut);
                rest -= cut;
                if (m.share() > 0) {
                    lastWithShare = m;
                }
                if (cut > 0 && (smallest == null || cut <= out.get(smallest.key()))) {
                    smallest = m;
                }
            }
            M taker = smallest != null ? smallest : lastWithShare;
            if (taker != null) {
                out.merge(taker.key(), rest, Long::sum);
            }
            return out;
        }
    }

    private static long cents(String share) {
        return new BigDecimal(share).setScale(2).unscaledValue().longValueExact();
    }

    /** n / d rounded half to even (n at least 0, d more than 0). */
    private static long divHalfEven(long n, long d) {
        long q = n / d;
        long twice = (n % d) * 2;
        return twice > d || (twice == d && q % 2 == 1) ? q + 1 : q;
    }
}
