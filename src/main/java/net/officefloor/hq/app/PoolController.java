package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's pools: each a name with members, people of the sheet each with a share percent. A
 * pool is balanced when its members' shares total exactly 100.00; a retired member's share counts
 * as given toward the total (its cut is spread over the other members). A member may also be another pool of the sheet, with a share like a
 * person's: a pool is a member of at most one pool, never contains itself through any chain, and a
 * chain of pools is at most {@value #MAX_DEPTH} deep.
 */
public final class PoolController {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    private static final int MAX_DEPTH = 3;

    private PoolController() {
    }

    public record PoolInput(String name) {
    }

    /** A member to add: a person ({@code personId}) or another pool of the sheet ({@code pool}). */
    public record MemberInput(Long personId, String pool, String share, String from, String to) {
    }

    /**
     * A member of a pool: a person (their id, name now and whether they are retired) or another pool
     * ({@code pool} its name, {@code personId} null), with its share and the membership's from-date
     * and to-date (yyyy-mm-dd, inclusive; null when open). A member whose dates do not include the
     * sheet's today ({@code current} false) is left out: not in the total share, and no cut.
     */
    public record Member(Long personId, String pool, String name, String share, boolean retired,
            String from, String to, boolean current) {
    }

    /**
     * A pool with its members in the order added, its total share and whether it is balanced.
     * {@code crew}: the pool is a crew of the sheet, its members the crew's lead and members (see
     * {@link #crewPool}); its members come from the crew, not added to it as a pool.
     */
    public record Pool(String name, List<Member> members, String total, boolean balanced, boolean crew) {
    }

    /**
     * The sheet as it stood at the end of a period (its to-date as the sheet's today), or, for a
     * closed or soft-closed period, when it was closed (that day as the sheet's today): the pools and
     * their members then, the pot then (blank: none), and the people with a hold in force that day.
     */
    public record PeriodPools(String period, String today, String pot, List<Pool> pools, List<Long> held) {
    }

    /**
     * GET /api/sheets/{id}/pools/history — by from-date, every period that is closed or soft-closed,
     * with the pools as they stood when it was (see {@link #fixedNow}), and every other period whose
     * to-date is on or before the sheet's today, with the pools as they stood at the end of it (see
     * {@link SheetHistory#view}), each computed on the sheet restored and then rolled back.
     */
    public static void history(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        java.util.concurrent.locks.ReentrantLock lock = AsOfController.lock(sheet);
        lock.lock();
        try (Connection c = Database.dataSource().getConnection()) {
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                LocalDate today = SheetController.today(c, sheet);
                record Ended(String name, LocalDate to, String fixed) {
                }
                List<Ended> ends = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, to_date, CASE WHEN closed OR soft THEN closed_pools END FROM period"
                                + " WHERE sheet_id = ? AND (to_date <= ? OR ((closed OR soft) AND closed_pools IS NOT NULL))"
                                + " ORDER BY from_date")) {
                    ps.setString(1, sheet);
                    ps.setObject(2, today);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ends.add(new Ended(rs.getString(1), rs.getObject(2, LocalDate.class), rs.getString(3)));
                        }
                    }
                }
                List<PeriodPools> out = new ArrayList<>();
                for (Ended e : ends) {
                    if (e.fixed() != null) {
                        PeriodPools fixed = readFixed(e.fixed());
                        out.add(new PeriodPools(e.name(), fixed.today(), fixed.pot(), fixed.pools(), fixed.held()));
                        continue;
                    }
                    java.sql.Savepoint past = c.setSavepoint();
                    try {
                        SheetHistory.view(c, sheet, e.to());
                        BigDecimal pot = SettingController.pot(c, sheet);
                        out.add(new PeriodPools(e.name(), e.to().toString(),
                                pot == null ? "" : pot.toPlainString(), pools(c, sheet), held(c, sheet, e.to())));
                    } finally {
                        c.rollback(past);
                    }
                }
                ctx.json(out);
            } finally {
                c.rollback();
                c.setAutoCommit(auto);
            }
        } finally {
            lock.unlock();
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * The pools of the sheet as they stand now, as stored on a period when it is closed or
     * soft-closed (JSON of {@link PeriodPools}, its period left blank): the sheet's today, the pot
     * now, the pools and their members now and the people with a hold in force today. Every pool
     * member's cut for the period is fixed by it, as it stood at that moment.
     */
    static String fixedNow(Connection c, String sheet) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        BigDecimal pot = SettingController.pot(c, sheet);
        PeriodPools now = new PeriodPools("", today.toString(), pot == null ? "" : pot.toPlainString(),
                pools(c, sheet), held(c, sheet, today));
        try {
            return JSON.writeValueAsString(now);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Could not keep the pools", e);
        }
    }

    private static PeriodPools readFixed(String json) {
        try {
            return JSON.readValue(json, PeriodPools.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Could not read the kept pools", e);
        }
    }

    /**
     * Each person's cut total as the screen shows it, by person id: their cuts of the sheet's pot across
     * every pool they are a member of, added up, as of the sheet's today (see the screen's pools state:
     * a pool that is a member of none shares out the pot, a member pool its cut in the pool above; a
     * balanced pool only; a retired or held person cuts 0.00, their share spread over the others; the
     * remainder to the smallest non-zero cut, the latest added on a tie). People with no cut are absent.
     */
    static Map<Long, BigDecimal> cutsByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, BigDecimal> out = new HashMap<>();
        BigDecimal pot = SettingController.pot(c, sheet);
        if (pot == null) {
            return out;
        }
        List<Pool> list = pools(c, sheet);
        Set<Long> held = new HashSet<>(held(c, sheet, SheetController.today(c, sheet)));
        Map<String, Map<String, Long>> all = new HashMap<>();
        for (Pool p : list) {
            cutsOf(list, p, pot.movePointRight(2).longValueExact(), held, all, new HashSet<>());
        }
        Map<Long, Long> cents = new LinkedHashMap<>();
        for (Pool p : list) {
            Map<String, Long> cuts = all.get(p.name());
            if (cuts == null) {
                continue;
            }
            for (Member m : p.members()) {
                if (m.personId() == null) {
                    continue;
                }
                Long cut = cuts.get(memberKey(m));
                if (cut != null) {
                    cents.merge(m.personId(), cut, Long::sum);
                }
            }
        }
        cents.forEach((id, v) -> out.put(id, BigDecimal.valueOf(v, 2)));
        return out;
    }

    private static String memberKey(Member m) {
        return m.pool() != null ? "pool:" + m.pool() : String.valueOf(m.personId());
    }

    /** A pool's cuts in cents by member key (memoised in {@code all}); null when it has none. */
    private static Map<String, Long> cutsOf(List<Pool> list, Pool pool, long pot, Set<Long> held,
            Map<String, Map<String, Long>> all, Set<String> seen) {
        if (all.containsKey(pool.name())) {
            return all.get(pool.name());
        }
        if (!seen.add(pool.name())) {
            return null;
        }
        Pool above = list.stream().filter(p -> p.members().stream().anyMatch(m -> pool.name().equals(m.pool())))
                .findFirst().orElse(null);
        Long own = pot;
        if (above != null) {
            Map<String, Long> up = cutsOf(list, above, pot, held, all, seen);
            own = up == null ? null : up.get("pool:" + pool.name());
        }
        Map<String, Long> cuts = own == null ? null : poolCuts(pool, own, held);
        all.put(pool.name(), cuts);
        return cuts;
    }

    private static long shareCents(Member m) {
        return new BigDecimal(m.share()).movePointRight(2).longValue();
    }

    /** Each current member's cut of {@code pot} cents in a balanced pool; null when unbalanced or none cut. */
    private static Map<String, Long> poolCuts(Pool pool, long pot, Set<Long> held) {
        List<Member> members = pool.members().stream().filter(Member::current).toList();
        if (members.stream().mapToLong(PoolController::shareCents).sum() != 10000) {
            return null;
        }
        List<Member> cutting = members.stream()
                .filter(m -> m.pool() != null || (!m.retired() && !held.contains(m.personId()))).toList();
        if (cutting.isEmpty() && members.stream().allMatch(m -> m.pool() == null && m.retired())) {
            return null;
        }
        long denom = cutting.stream().mapToLong(PoolController::shareCents).sum();
        Map<String, Long> cents = new LinkedHashMap<>();
        for (Member m : members) {
            cents.put(memberKey(m), 0L);
        }
        long sum = 0;
        Member target = null;
        long targetSize = 0;
        for (Member m : cutting) {
            long cut = BigDecimal.valueOf(pot * shareCents(m))
                    .divide(BigDecimal.valueOf(denom), 0, java.math.RoundingMode.HALF_EVEN).longValueExact();
            cents.put(memberKey(m), cut);
            sum += cut;
            long size = Math.abs(cut);
            if (size != 0 && (targetSize == 0 || size <= targetSize)) {
                target = m;
                targetSize = size;
            }
        }
        if (target == null && !cutting.isEmpty()) {
            target = cutting.get(cutting.size() - 1);
        }
        if (target != null) {
            cents.merge(memberKey(target), pot - sum, Long::sum);
        }
        return cents;
    }

    /** The people of the sheet with a hold in force on {@code day}. */
    private static List<Long> held(Connection c, String sheet, LocalDate day) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT person_id FROM person_hold WHERE sheet_id = ?"
                + " AND from_date <= ? AND (to_date IS NULL OR to_date >= ?)")) {
            ps.setString(1, sheet);
            ps.setObject(2, day);
            ps.setObject(3, day);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    /** GET /api/sheets/{id}/pools — the sheet's pools, in the order added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(pools(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/pools — adds a pool; refused when blank (400) or the name is taken (409). */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        PoolInput body = ctx.bodyAsClass(PoolInput.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A pool needs a name");
        }
        Database.transaction(c -> {
            lockSheet(c, sheet);
            if (poolId(c, sheet, name) != null) {
                throw new ConflictResponse("That pool is already on the sheet");
            }
            if (CrewController.crewId(c, sheet, name) != null) {
                throw new ConflictResponse("A crew of the sheet has that name");
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO pool (sheet_id, name) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.executeUpdate();
            }
            Audit.change("POOL_ADDED", sheet, by, "name=" + name);
            return null;
        });
        ctx.status(201).json(new Pool(name, List.of(), "0.00", false, false));
    }

    /**
     * POST /api/sheets/{id}/pools/{name}/members — adds a person or another pool to the pool with a
     * share; refused when the share is not 0.01..100.00 with at most two decimals (400), the person or
     * pool is not on the sheet (404), the person is already in the pool, the member pool is already a
     * member of a pool, would contain itself, or would make a chain of pools more than three deep (409).
     * Answers the pool as it stands.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String poolName = ctx.pathParam("name");
        String by = SessionController.user(ctx);
        MemberInput body = ctx.bodyAsClass(MemberInput.class);
        String text = body == null || body.share() == null ? "" : body.share().trim();
        if (!SHARE.matcher(text).matches()) {
            throw new BadRequestResponse("A share is a percent with at most two decimals");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("A share is more than 0.00 and at most 100.00");
        }
        LocalDate from = date(body.from(), "from-date");
        LocalDate to = date(body.to(), "to-date");
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("The to-date cannot be before the from-date");
        }
        String dates = (from == null ? "" : " from=" + from) + (to == null ? "" : " to=" + to);
        String memberPool = body.pool() == null ? "" : body.pool().trim();
        if (!memberPool.isEmpty()) {
            Pool pool = Database.transaction(c -> {
                // Cuts count against the cap, so a new member can move dues.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                Long id = poolId(c, sheet, poolName);
                if (id == null) {
                    throw new NotFoundResponse("No such pool");
                }
                Long memberId = poolId(c, sheet, memberPool);
                if (memberId == null) {
                    throw new NotFoundResponse("No such pool");
                }
                checkNesting(c, sheet, id, memberId);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO pool_member (pool_id, member_pool_id, share, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setLong(1, id);
                    ps.setLong(2, memberId);
                    ps.setBigDecimal(3, share);
                    ps.setObject(4, from);
                    ps.setObject(5, to);
                    ps.executeUpdate();
                }
                Audit.change("POOL_MEMBER_ADDED", sheet, by, "pool=" + poolName, "name=" + memberPool,
                        "share=" + share.toPlainString() + dates);
                before.audit(c, by);
                return pools(c, sheet).stream().filter(p -> p.name().equals(poolName)).findFirst().orElseThrow();
            });
            ctx.status(201).json(pool);
            return;
        }
        if (body.personId() == null) {
            throw new BadRequestResponse("Choose a person");
        }
        long personId = body.personId();
        Pool pool = Database.transaction(c -> {
            // Cuts count against the cap, so a new member can move dues.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Long id = poolId(c, sheet, poolName);
            if (id == null) {
                throw new NotFoundResponse("No such pool");
            }
            String person;
            try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person");
                    }
                    person = rs.getString(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM pool_member WHERE pool_id = ? AND person_id = ?")) {
                ps.setLong(1, id);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("That person is already in the pool");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (pool_id, person_id, share, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                ps.setLong(1, id);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, share);
                ps.setObject(4, from);
                ps.setObject(5, to);
                ps.executeUpdate();
            }
            Audit.change("POOL_MEMBER_ADDED", sheet, by, "pool=" + poolName, "name=" + person,
                    "share=" + share.toPlainString() + dates);
            before.audit(c, by);
            return pools(c, sheet).stream().filter(p -> p.name().equals(poolName)).findFirst().orElseThrow();
        });
        ctx.status(201).json(pool);
    }

    /**
     * Refuses (409) putting pool {@code member} into pool {@code pool}: when it is the pool itself, is
     * already a member of a pool, already contains the pool through some chain, or the chain of pools
     * would be more than {@value #MAX_DEPTH} deep.
     */
    private static void checkNesting(Connection c, String sheet, long pool, long member) throws SQLException {
        if (pool == member) {
            throw new ConflictResponse("A pool cannot be a member of itself");
        }
        Map<Long, Long> parent = new HashMap<>();
        Map<Long, List<Long>> children = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.member_pool_id FROM pool_member m JOIN pool o ON o.id = m.pool_id"
                        + " WHERE o.sheet_id = ? AND m.member_pool_id IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    parent.put(rs.getLong(2), rs.getLong(1));
                    children.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        if (parent.containsKey(member)) {
            throw new ConflictResponse("That pool is already a member of a pool");
        }
        // The pools above `pool`, counting itself: none may be the member (it would contain itself).
        int depth = 0;
        Set<Long> seen = new HashSet<>();
        for (Long p = pool; p != null && seen.add(p); p = parent.get(p)) {
            if (p == member) {
                throw new ConflictResponse("A pool cannot contain itself");
            }
            depth++;
        }
        if (depth + height(children, member, new HashSet<>()) > MAX_DEPTH) {
            throw new ConflictResponse("A chain of pools is at most " + MAX_DEPTH + " deep");
        }
    }

    /** How many pools deep the chains below {@code pool} go, counting itself. */
    private static int height(Map<Long, List<Long>> children, long pool, Set<Long> seen) {
        if (!seen.add(pool)) {
            return 0;
        }
        int below = 0;
        for (long child : children.getOrDefault(pool, List.of())) {
            below = Math.max(below, height(children, child, seen));
        }
        return 1 + below;
    }

    /** An optional date field: null when blank; refused (400) unless yyyy-mm-dd. */
    private static LocalDate date(String raw, String what) {
        String t = raw == null ? "" : raw.trim();
        try {
            return t.isEmpty() ? null : LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + what + " must be yyyy-mm-dd");
        }
    }

    private static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
        }
    }

    private static Long poolId(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pool WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** The sheet's pools, in the order added, each with its members in the order added. */
    static List<Pool> pools(Connection c, String sheet) throws SQLException {
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<Member>> members = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.put(rs.getLong(1), rs.getString(2));
                    members.put(rs.getLong(1), new ArrayList<>());
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.person_id, p.name, m.share, p.retired_from IS NOT NULL, q.name, m.from_date, m.to_date"
                        + " FROM pool_member m JOIN pool o ON o.id = m.pool_id"
                        + " LEFT JOIN person p ON p.id = m.person_id LEFT JOIN pool q ON q.id = m.member_pool_id"
                        + " WHERE o.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            LocalDate today = SheetController.today(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate from = rs.getObject(7, LocalDate.class);
                    LocalDate to = rs.getObject(8, LocalDate.class);
                    String f = from == null ? null : from.toString();
                    String t = to == null ? null : to.toString();
                    boolean current = (from == null || !today.isBefore(from)) && (to == null || !today.isAfter(to));
                    String share = rs.getBigDecimal(4).setScale(2).toPlainString();
                    String sub = rs.getString(6);
                    members.get(rs.getLong(1)).add(sub != null
                            ? new Member(null, sub, sub, share, false, f, t, current)
                            : new Member(rs.getLong(2), null, rs.getString(3), share, rs.getBoolean(5), f, t, current));
                }
            }
        }
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<Long, String> e : names.entrySet()) {
            List<Member> list = members.get(e.getKey());
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (Member m : list) {
                if (m.current()) {
                    total = total.add(new BigDecimal(m.share()));
                }
            }
            out.add(new Pool(e.getValue(), list, total.toPlainString(), total.compareTo(HUNDRED) == 0, false));
        }
        for (CrewController.Crew crew : CrewController.crews(c, sheet)) {
            out.add(crewPool(c, crew));
        }
        return out;
    }

    /** Whether a person is still on their sheet (not transferred off it). */
    private static boolean onSheet(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT transferred_to IS NULL FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** Whether a person is retired now. */
    private static boolean retired(Connection c, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT retired_from IS NOT NULL FROM person WHERE id = ?")) {
            ps.setLong(1, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * A crew as a pool under its name: the lead then the members, in the order added, at equal shares
     * of 100.00 as patrons' shares are split (each 100.00 divided by how many, rounded half to even to
     * two decimals), the remainder on the lead; so it is always balanced.
     */
    private static Pool crewPool(Connection c, CrewController.Crew crew) throws SQLException {
        List<CrewController.Member> people = new ArrayList<>();
        if (onSheet(c, crew.lead().personId())) {
            people.add(crew.lead());
        }
        people.addAll(crew.members());
        if (people.isEmpty()) {
            return new Pool(crew.name(), List.of(), BigDecimal.ZERO.setScale(2).toPlainString(), false, true);
        }
        BigDecimal each = HUNDRED.divide(BigDecimal.valueOf(people.size()), 2, java.math.RoundingMode.HALF_EVEN);
        BigDecimal first = HUNDRED.subtract(each.multiply(BigDecimal.valueOf(people.size() - 1)));
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < people.size(); i++) {
            CrewController.Member p = people.get(i);
            String share = (i == 0 ? first : each).setScale(2).toPlainString();
            members.add(new Member(p.personId(), null, p.name(), share, retired(c, p.personId()), null, null, true));
        }
        return new Pool(crew.name(), members, HUNDRED.toPlainString(), true, true);
    }
}
