package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's pools: each a unique name and members, a member being a person of the sheet or
 * another pool, with a share percent. A person may be in several pools, but in each at most once; a
 * pool is in at most one pool, never in itself through any chain, and chains are at most three deep.
 */
public final class PoolController {

    /** A share: up to three whole digits and up to two decimals. */
    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private PoolController() {
    }

    /**
     * POST /api/sheets/{id}/pools with body {"name"}: adds a pool under the trimmed name. Refused
     * (400) when blank, (409) when the sheet has a pool or a crew of that name (a crew is a pool).
     * Writes POOL_ADDED. Returns the sheet's pools.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        PoolRequest req = ctx.bodyAsClass(PoolRequest.class);
        String name = req == null || req.name() == null ? "" : req.name().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a pool needs a name");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lock(c, sheet);
            if (poolId(c, sheet, name) != null) {
                c.rollback();
                throw new ConflictResponse("the sheet has a pool of that name");
            }
            if (CrewController.crewId(c, sheet, name) != null) {
                c.rollback();
                throw new ConflictResponse("the sheet has a crew of that name, and a crew is a pool");
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO pool (sheet_id, name, added_on) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setObject(3, SheetController.today(c, sheet));
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("POOL_ADDED", sheet, user, "name", name));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/pools/{name}/members with body {"personId" or "pool", "share"}: adds the
     * person, or the named pool, to the pool with the share (more than 0.00, at most 100.00, up to two decimals) and optional
     * "from" and "to" dates (yyyy-MM-dd; a to-date before the from-date is a 400). Refused (400) for
     * a bad share, (404) for no such pool or person, (409) when the person is in the pool already, or the
     * pool may not be nested there (see {@link #nestRefusal}).
     * Writes POOL_MEMBER_ADDED. Returns the sheet's pools.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        String pool = ctx.pathParam("name").strip();
        MemberRequest req = ctx.bodyAsClass(MemberRequest.class);
        String memberPool = req == null || req.pool() == null ? null : req.pool().strip();
        if (req == null || (req.personId() == null && (memberPool == null || memberPool.isEmpty()))) {
            throw new BadRequestResponse("choose a person or a pool");
        }
        BigDecimal share = share(req.share());
        LocalDate from = req.from() == null || req.from().isBlank() ? null : SheetController.parseDate(req.from().trim());
        LocalDate to = req.to() == null || req.to().isBlank() ? null : SheetController.parseDate(req.to().trim());
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("a to-date is not before the from-date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lock(c, sheet);
            Long poolId = poolId(c, sheet, pool);
            if (poolId == null) {
                c.rollback();
                throw new NotFoundResponse("no such pool");
            }
            String memberName;
            Long personId = null;
            Long memberPoolId = null;
            if (req.personId() != null) {
                personId = req.personId();
                try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            throw new NotFoundResponse("no such person");
                        }
                        memberName = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM pool_member WHERE pool_id = ? AND person_id = ?")) {
                    ps.setLong(1, poolId);
                    ps.setLong(2, personId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            c.rollback();
                            throw new ConflictResponse("the person is in the pool already");
                        }
                    }
                }
            } else {
                memberPoolId = poolId(c, sheet, memberPool);
                if (memberPoolId == null) {
                    c.rollback();
                    throw new NotFoundResponse("no such pool");
                }
                memberName = memberPool;
                String refusal = nestRefusal(c, sheet, poolId, memberPoolId);
                if (refusal != null) {
                    c.rollback();
                    throw new ConflictResponse(refusal);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date, added_on) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, poolId);
                ps.setObject(3, personId);
                ps.setObject(4, memberPoolId);
                ps.setBigDecimal(5, share);
                ps.setObject(6, from);
                ps.setObject(7, to);
                ps.setObject(8, SheetController.today(c, sheet));
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of("pool", pool, "name", memberName, "share", share.toPlainString()));
            if (from != null) {
                fields.add("from");
                fields.add(from.toString());
            }
            if (to != null) {
                fields.add("to");
                fields.add(to.toString());
            }
            Audit.commit(c, Audit.line("POOL_MEMBER_ADDED", sheet, user, fields.toArray(new String[0])));
            ctx.json(bySheet(c, sheet));
        }
    }

    /** The longest chain of pools allowed: a pool, a pool in it, and a pool in that. */
    private static final int MAX_DEPTH = 3;

    /**
     * Why the pool {@code member} may not be made a member of {@code pool}, or null when it may: it
     * is the pool itself, a member of a pool already, contains the pool through some chain, or the
     * chain of pools would pass three deep.
     */
    private static String nestRefusal(Connection c, String sheet, long pool, long member) throws SQLException {
        if (pool == member) {
            return "a pool cannot be a member of itself";
        }
        Map<Long, Long> parent = new HashMap<>();
        Map<Long, List<Long>> children = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool_id, member_pool_id FROM pool_member WHERE sheet_id = ? AND member_pool_id IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    parent.put(rs.getLong(2), rs.getLong(1));
                    children.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        if (parent.containsKey(member)) {
            return "the pool is a member of a pool already";
        }
        int above = 1; // the pool and the pools it is in
        for (Long p = parent.get(pool); p != null; p = parent.get(p)) {
            if (p == member) {
                return "a pool cannot contain itself";
            }
            above++;
        }
        if (above + height(member, children) > MAX_DEPTH) {
            return "a chain of pools is at most three deep";
        }
        return null;
    }

    /** How many pools deep the chain from this pool down goes, the pool itself counting one. */
    private static int height(long pool, Map<Long, List<Long>> children) {
        int max = 0;
        for (long child : children.getOrDefault(pool, List.of())) {
            max = Math.max(max, height(child, children));
        }
        return max + 1;
    }

    /** A share percent, two decimals: more than 0.00 and at most 100.00, or a 400. */
    static BigDecimal share(String text) {
        String t = text == null ? "" : text.strip();
        if (!SHARE.matcher(t).matches()) {
            throw new BadRequestResponse("a share has up to two decimals");
        }
        BigDecimal share = new BigDecimal(t).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("a share is more than 0.00 and at most 100.00");
        }
        return share;
    }

    private static void lock(Connection c, String sheet) throws SQLException {
        SheetController.today(c, sheet); // 404 when the sheet was never loaded
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
    }

    static Long poolId(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pool WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** The sheet's pools in the order added, each with its members in the order added. */
    public static List<Pool> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, Pool> pools = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name, added_on FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pools.put(rs.getLong(1), new Pool(rs.getString(2), rs.getString(3), new ArrayList<>()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.person_id, p.name, m.share, q.name, m.from_date, m.to_date, m.added_on FROM pool_member m "
                        + "LEFT JOIN person p ON p.id = m.person_id LEFT JOIN pool q ON q.id = m.member_pool_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Pool pool = pools.get(rs.getLong(1));
                    if (pool != null) {
                        long personId = rs.getLong(2);
                        boolean isPerson = !rs.wasNull();
                        String share = rs.getBigDecimal(4).toPlainString();
                        String from = rs.getString(6);
                        String to = rs.getString(7);
                        String addedOn = rs.getString(8);
                        pool.members().add(isPerson
                                ? new Member(personId, null, rs.getString(3), share, from, to, addedOn)
                                : new Member(null, rs.getString(5), rs.getString(5), share, from, to, addedOn));
                    }
                }
            }
        }
        return new ArrayList<>(pools.values());
    }

    /**
     * Every pool's (and crew's) cuts as they stand now, by pool name, each by member key (the
     * person's id, or pool-&lt;name&gt; for a pool) in cents: worked out as the screen works them out
     * (see poolCuts in people.svelte.ts) on the sheet's today with its pools, crews, pot, holds and
     * retirements as they are. A pool that shows no cuts (unbalanced, no pot, every member retired)
     * is left out.
     */
    static Map<String, Map<String, Long>> cutsNow(Connection c, String sheet) throws SQLException {
        String today = SheetController.today(c, sheet).toString();
        BigDecimal potText = SettingsController.pot(c, sheet);
        Long pot = potText == null ? null : potText.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
        java.util.Set<Long> retired = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    retired.add(rs.getLong(1));
                }
            }
        }
        Map<Long, List<PersonController.Hold>> holds = PersonController.holdsBySheet(c, sheet);
        List<Pool> pools = bySheet(c, sheet);
        List<Pool> all = new ArrayList<>(pools);
        for (CrewController.Crew crew : CrewController.bySheet(c, sheet)) {
            all.add(crewPool(crew));
        }
        Cutter cutter = new Cutter(today, pot, pools, retired, holds);
        Map<String, Map<String, Long>> out = new LinkedHashMap<>();
        for (Pool pool : all) {
            Map<String, Long> cuts = cutter.cuts(pool, 0);
            if (cuts != null) {
                out.put(pool.name(), cuts);
            }
        }
        return out;
    }

    /**
     * Every person's cut total as it stands now, by person id: their cut in every pool (and crew)
     * they are a member of, added up (see personCutCents in people.svelte.ts). A person with no cut
     * is left out.
     */
    static Map<Long, BigDecimal> personCutsNow(Connection c, String sheet) throws SQLException {
        Map<Long, BigDecimal> out = new java.util.HashMap<>();
        for (Map<String, Long> cuts : cutsNow(c, sheet).values()) {
            for (Map.Entry<String, Long> e : cuts.entrySet()) {
                if (e.getKey().startsWith("pool-")) {
                    continue;
                }
                long id = Long.parseLong(e.getKey());
                out.merge(id, BigDecimal.valueOf(e.getValue(), 2), BigDecimal::add);
            }
        }
        return out;
    }

    /** A crew as a pool, as the screen makes it (see crewPool in people.svelte.ts). */
    private static Pool crewPool(CrewController.Crew crew) {
        List<Long> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (crew.leadId() != null) {
            ids.add(crew.leadId());
            names.add(crew.lead());
        }
        for (CrewController.Member m : crew.members()) {
            ids.add(m.personId());
            names.add(m.name());
        }
        long each = ids.isEmpty() ? 0 : divHalfEven(10000, ids.size());
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            long share = each + (i == 0 ? 10000 - each * ids.size() : 0);
            members.add(new Member(ids.get(i), null, names.get(i), BigDecimal.valueOf(share, 2).toPlainString(), null, null, null));
        }
        return new Pool(crew.name(), crew.addedOn(), members);
    }

    private static long divHalfEven(long n, long d) {
        return BigDecimal.valueOf(n).divide(BigDecimal.valueOf(d), 0, java.math.RoundingMode.HALF_EVEN).longValueExact();
    }

    private static long shareCents(String text) {
        return new BigDecimal(text).movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
    }

    private static String key(Member m) {
        return m.pool() != null ? "pool-" + m.pool() : Long.toString(m.personId());
    }

    /** Works out cuts on one day with one set of pools, pot, retirements and holds. */
    private record Cutter(String day, Long pot, List<Pool> pools, java.util.Set<Long> retired,
            Map<Long, List<PersonController.Hold>> holds) {

        boolean inDates(Member m) {
            return (m.from() == null || m.from().compareTo(day) <= 0) && (m.to() == null || day.compareTo(m.to()) <= 0);
        }

        boolean retired(Member m) {
            return m.personId() != null && retired.contains(m.personId());
        }

        boolean held(Member m) {
            if (m.personId() == null) {
                return false;
            }
            for (PersonController.Hold h : holds.getOrDefault(m.personId(), List.of())) {
                if (h.from().compareTo(day) <= 0 && (h.to() == null || day.compareTo(h.to()) <= 0)) {
                    return true;
                }
            }
            return false;
        }

        Long potOf(Pool pool, int depth) {
            Pool above = null;
            if (depth < 10) {
                for (Pool p : pools) {
                    if (p.members().stream().anyMatch(m -> pool.name().equals(m.pool()))) {
                        above = p;
                        break;
                    }
                }
            }
            if (above == null) {
                return pot;
            }
            Map<String, Long> cuts = cuts(above, depth + 1);
            return cuts == null ? null : cuts.get("pool-" + pool.name());
        }

        Map<String, Long> cuts(Pool pool, int depth) {
            long total = 0;
            for (Member m : pool.members()) {
                total += inDates(m) ? shareCents(m.share()) : 0;
            }
            if (total != 10000) {
                return null;
            }
            Long potCents = potOf(pool, depth);
            if (potCents == null) {
                return null;
            }
            List<Member> in = pool.members().stream().filter(this::inDates).toList();
            if (!in.isEmpty() && in.stream().allMatch(this::retired)) {
                return null;
            }
            long cutShares = 0;
            for (Member m : in) {
                if (!retired(m) && !held(m)) {
                    cutShares += shareCents(m.share());
                }
            }
            Map<String, Long> out = new LinkedHashMap<>();
            long sum = 0;
            String top = null;
            long topCut = 0;
            String lastShared = null;
            for (Member m : in) {
                String key = key(m);
                if (retired(m) || held(m) || cutShares <= 0) {
                    out.put(key, 0L);
                    continue;
                }
                long s = shareCents(m.share());
                long cut = BigDecimal.valueOf(potCents).multiply(BigDecimal.valueOf(s))
                        .divide(BigDecimal.valueOf(cutShares), 0, java.math.RoundingMode.HALF_EVEN).longValueExact();
                out.put(key, cut);
                sum += cut;
                if (s > 0) {
                    lastShared = key;
                }
                if (cut > 0 && (top == null || cut <= topCut)) {
                    top = key;
                    topCut = cut;
                }
            }
            String to = top != null ? top : lastShared;
            if (to != null) {
                out.put(to, out.getOrDefault(to, 0L) + potCents - sum);
            }
            return out;
        }
    }

    /** A pool: its name, the sheet's today it was added on (yyyy-MM-dd), and members. */
    public record Pool(String name, String addedOn, List<Member> members) {
    }

    /**
     * A member: a person (their id and name, pool null) or another pool (pool and name its name,
     * personId null), the share (two decimals), and the membership's from- and to-date (yyyy-MM-dd,
     * inclusive; null when open), and the sheet's today it was added on (yyyy-MM-dd).
     */
    public record Member(Long personId, String pool, String name, String share, String from, String to, String addedOn) {
    }

    /** Body of a pool add. */
    public record PoolRequest(String name) {
    }

    /** Body of a member add. */
    public record MemberRequest(Long personId, String pool, String share, String from, String to) {
    }
}
