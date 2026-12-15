package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's pools: each a name (trimmed, not blank, unique on the sheet) with members, each a
 * person of the sheet with a share percent (at most two decimals, more than 0.00, at most 100.00).
 * A person is in a pool at most once, but may be in several. A pool's total share counts a retired
 * member's share (one with a retirement date set, whatever the date) as given; it is balanced when the
 * total is exactly 100.00. A membership may carry a from-date and a to-date (both optional and
 * inclusive; a to-date before the from-date is refused): a member whose dates do not include the
 * sheet's today is left out of its pool entirely — not in the total share, not in the balance.
 */
public final class PoolController {

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private PoolController() {
    }

    record PoolInput(String name) {
    }

    record MemberInput(String pool, Long personId, String memberPool, String share, String from, String to) {
    }

    /** A member: a person (personId set, memberPool null) or another pool (memberPool set, personId null). */
    record Member(Long personId, String memberPool, String name, String share, boolean retired, long position,
            String from, String to) {

        /** Whether the membership's dates include the date. */
        boolean on(LocalDate date) {
            String d = date.toString();
            return (from == null || from.compareTo(d) <= 0) && (to == null || d.compareTo(to) <= 0);
        }
    }

    /** The deepest a chain of pools may be, counting the pool at its top. */
    private static final int MAX_DEPTH = 3;

    /** A pool; crew is set for a crew's own pool (its lead and members at equal shares, kept by the crew). */
    record Pool(String name, List<Member> members, String totalShare, boolean balanced, boolean crew) {
    }

    /** GET /api/sheets/{id}/pools -> [{name, members, totalShare, balanced}] in the order added. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(pools(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/pools {name} -> {pool}; blank or repeated is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PoolInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(PoolInput.class);
        String name = in == null || in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a pool needs a name");
        }
        if (name.length() > 600) {
            throw new BadRequestResponse("a pool name is at most 600 characters");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (exists(c, sheet, name)) {
                    throw new ConflictResponse("there is already a pool with that name");
                }
                if (CrewController.exists(c, sheet, name)) {
                    throw new ConflictResponse("there is already a crew with that name");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO pool (sheet_id, name, position) "
                                + "VALUES (?, ?, (SELECT COUNT(*) FROM pool WHERE sheet_id = ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Audit.record("POOL_ADDED sheet=" + sheet + " by=" + user + " name=" + name);
            }
            ctx.json(pool(c, sheet, name));
        }
    }

    /**
     * POST /api/sheets/{id}/pool-members {pool, personId | memberPool, share} -> {pool}; a repeat, a bad
     * share, a pool already a member of another, one that would contain itself, or a chain of pools
     * more than three deep is refused.
     */
    public static void addMember(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        MemberInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(MemberInput.class);
        String memberPool = in == null || in.memberPool() == null ? null : in.memberPool().trim();
        if (in == null || in.pool() == null || (in.personId() == null) == (memberPool == null || memberPool.isEmpty())) {
            throw new BadRequestResponse("a member needs a pool and a person or a pool");
        }
        BigDecimal share = share(in.share());
        LocalDate from = date(in.from(), "from");
        LocalDate to = date(in.to(), "to");
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("a membership's to-date is not before its from-date");
        }
        String poolName = in.pool().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!exists(c, sheet, poolName)) {
                    if (CrewController.exists(c, sheet, poolName)) {
                        throw new ConflictResponse("a crew's pool has the crew's lead and members");
                    }
                    throw new NotFoundResponse("no such pool");
                }
                String name;
                if (in.personId() != null) {
                    name = addPerson(c, sheet, poolName, in.personId(), share, from, to);
                } else {
                    addPool(c, sheet, poolName, memberPool, share, from, to);
                    name = memberPool;
                }
                Audit.record("POOL_MEMBER_ADDED sheet=" + sheet + " by=" + user + " pool=" + poolName
                        + " name=" + name + " share=" + ClaimController.money(share)
                        + (from == null ? "" : " from=" + from) + (to == null ? "" : " to=" + to));
            }
            ctx.json(pool(c, sheet, poolName));
        }
    }

    /** An optional date as typed: blank is none, anything else must be yyyy-mm-dd. */
    private static LocalDate date(String text, String which) {
        if (text == null || text.isBlank()) {
            return null;
        }
        LocalDate d = SheetController.parseDate(text);
        if (d == null) {
            throw new BadRequestResponse("a membership's " + which + "-date is yyyy-mm-dd");
        }
        return d;
    }

    private static void setDate(PreparedStatement ps, int i, LocalDate d) throws SQLException {
        ps.setDate(i, d == null ? null : Date.valueOf(d));
    }

    private static String text(Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    private static final String NEXT_POSITION = "(SELECT COUNT(*) FROM pool_member WHERE sheet_id = ? AND pool_name = ?)"
            + " + (SELECT COUNT(*) FROM pool_pool WHERE sheet_id = ? AND pool_name = ?)";

    private static String addPerson(Connection c, String sheet, String poolName, long personId, BigDecimal share,
            LocalDate from, LocalDate to)
            throws SQLException {
        String person = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE sheet_id = ? AND id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    person = rs.getString(1);
                }
            }
        }
        if (person == null) {
            throw new NotFoundResponse("no such person on this sheet");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM pool_member WHERE sheet_id = ? AND pool_name = ? AND person_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, poolName);
            ps.setLong(3, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("that person is already in the pool");
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO pool_member (sheet_id, pool_name, person_id, share, from_date, to_date, position)"
                        + " VALUES (?, ?, ?, ?, ?, ?, " + NEXT_POSITION + ")")) {
            ps.setString(1, sheet);
            ps.setString(2, poolName);
            ps.setLong(3, personId);
            ps.setBigDecimal(4, share);
            setDate(ps, 5, from);
            setDate(ps, 6, to);
            ps.setString(7, sheet);
            ps.setString(8, poolName);
            ps.setString(9, sheet);
            ps.setString(10, poolName);
            ps.executeUpdate();
        }
        return person;
    }

    private static void addPool(Connection c, String sheet, String poolName, String memberPool, BigDecimal share,
            LocalDate from, LocalDate to)
            throws SQLException {
        if (!exists(c, sheet, memberPool)) {
            if (CrewController.exists(c, sheet, memberPool)) {
                throw new ConflictResponse("a crew's pool is not a member of another pool");
            }
            throw new NotFoundResponse("no such pool");
        }
        Map<String, String> parent = parents(c, sheet);
        if (memberPool.equals(poolName)) {
            throw new ConflictResponse("a pool cannot be a member of itself");
        }
        if (parent.containsKey(memberPool)) {
            throw new ConflictResponse("that pool is already a member of a pool");
        }
        int above = 0; // pools from poolName up to the top of its chain, poolName included
        for (String p = poolName; p != null; p = parent.get(p)) {
            if (p.equals(memberPool)) {
                throw new ConflictResponse("a pool cannot contain itself");
            }
            above++;
        }
        if (above + height(parent, memberPool) > MAX_DEPTH) {
            throw new ConflictResponse("a chain of pools is at most " + MAX_DEPTH + " deep");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO pool_pool (sheet_id, pool_name, member_pool, share, from_date, to_date, position)"
                        + " VALUES (?, ?, ?, ?, ?, ?, " + NEXT_POSITION + ")")) {
            ps.setString(1, sheet);
            ps.setString(2, poolName);
            ps.setString(3, memberPool);
            ps.setBigDecimal(4, share);
            setDate(ps, 5, from);
            setDate(ps, 6, to);
            ps.setString(7, sheet);
            ps.setString(8, poolName);
            ps.setString(9, sheet);
            ps.setString(10, poolName);
            ps.executeUpdate();
        }
    }

    /** Each pool that is a member of another, to the pool it is a member of. */
    private static Map<String, String> parents(Connection c, String sheet) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT member_pool, pool_name FROM pool_pool WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        return out;
    }

    /** How many pools deep the chain below a pool goes, the pool itself counting 1. */
    private static int height(Map<String, String> parent, String pool) {
        int deepest = 0;
        for (Map.Entry<String, String> e : parent.entrySet()) {
            if (e.getValue().equals(pool)) {
                deepest = Math.max(deepest, height(parent, e.getKey()));
            }
        }
        return deepest + 1;
    }

    /** A share as typed: a number with at most two decimals, more than 0.00 and at most 100.00. */
    static BigDecimal share(String text) {
        String t = text == null ? "" : text.trim();
        if (!t.matches("\\d{1,3}(\\.\\d{1,2})?")) {
            throw new BadRequestResponse("a share is a percent with at most two decimals");
        }
        BigDecimal share = new BigDecimal(t).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("a share is more than 0.00 and at most 100.00");
        }
        return share;
    }

    /** Whether the sheet has a pool of its own (not a crew's) with the name. */
    static boolean exists(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pool WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static Pool pool(Connection c, String sheet, String name) throws SQLException {
        return pools(c, sheet).stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow();
    }

    /**
     * The sheet's pools now: its own pools in the order added, each with its members in the order
     * added, then each crew's pool in the order the crews were added — the lead and then the members
     * in the order added, at equal shares of 100.00 split as patrons' shares are (each the even split
     * rounded half to even, the remainder on the lead).
     */
    static List<Pool> pools(Connection c, String sheet) throws SQLException {
        Map<String, List<Member>> members = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM pool WHERE sheet_id = ? ORDER BY position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    members.put(rs.getString(1), new ArrayList<>());
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_name, m.person_id, p.name, m.share, p.retired_from, m.position, m.from_date, m.to_date"
                        + " FROM pool_member m "
                        + "JOIN person p ON p.id = m.person_id WHERE m.sheet_id = ? ORDER BY m.position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getString(1));
                    if (list != null) {
                        list.add(new Member(rs.getLong(2), null, rs.getString(3),
                                ClaimController.money(rs.getBigDecimal(4)), rs.getDate(5) != null, rs.getLong(6),
                                text(rs.getDate(7)), text(rs.getDate(8))));
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool_name, member_pool, share, position, from_date, to_date FROM pool_pool WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getString(1));
                    if (list != null) {
                        list.add(new Member(null, rs.getString(2), rs.getString(2),
                                ClaimController.money(rs.getBigDecimal(3)), false, rs.getLong(4),
                                text(rs.getDate(5)), text(rs.getDate(6))));
                    }
                }
            }
        }
        for (List<Member> list : members.values()) {
            list.sort(java.util.Comparator.comparingLong(Member::position));
        }
        Map<String, List<Member>> crewPools = crewPools(c, sheet);
        LocalDate today = members.isEmpty() ? null : today(c, sheet);
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<String, List<Member>> e : crewPools.entrySet()) {
            members.putIfAbsent(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, List<Member>> e : members.entrySet()) {
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (Member m : e.getValue()) {
                if (today == null || m.on(today)) {
                    total = total.add(new BigDecimal(m.share()));
                }
            }
            out.add(new Pool(e.getKey(), e.getValue(), ClaimController.money(total), total.compareTo(HUNDRED) == 0,
                    crewPools.containsKey(e.getKey())));
        }
        return out;
    }

    /** The sheet's today as the connection sees it (a view's stands in for the sheet's); refused for no sheet. */
    private static LocalDate today(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("no such sheet");
                }
                Date d = rs.getDate(1);
                return d == null ? LocalDate.now() : d.toLocalDate();
            }
        }
    }

    /** The most dates one history request may ask for. */
    private static final int MAX_DATES = 400;

    /**
     * The sheet's pools as they stood at the end of a date, that date as its today: the pools and
     * their members (a member's retired as it stood then), the pot (null when blank) and the people
     * with a hold in force on the date.
     */
    record CutState(String on, List<Pool> pools, String pot, List<Long> held) {
    }

    /**
     * GET /api/sheets/{id}/pool-history?on=yyyy-mm-dd&on=... -> [{on, pools, pot, held}], one per
     * date in the order asked (repeats left out), each worked out on the sheet as it stood at the end
     * of that date ({@link SheetHistory#view}) by the same code that lists the pools live.
     */
    public static void history(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        java.util.LinkedHashSet<LocalDate> dates = new java.util.LinkedHashSet<>();
        for (String text : ctx.queryParams("on")) {
            LocalDate d = SheetController.parseDate(text);
            if (d == null) {
                throw new BadRequestResponse("each date is yyyy-mm-dd");
            }
            dates.add(d);
        }
        if (dates.size() > MAX_DATES) {
            throw new BadRequestResponse("at most " + MAX_DATES + " dates");
        }
        List<CutState> out = new ArrayList<>();
        try (Connection c = Database.live().getConnection()) {
            for (LocalDate date : dates) {
                String schema;
                synchronized (Audit.class) { // one schema change at a time: H2 locks its catalogue for each
                    schema = SheetHistory.view(c, sheet, date);
                }
                if (schema == null) {
                    throw new NotFoundResponse("no such sheet");
                }
                try (java.sql.Statement st = c.createStatement()) {
                    st.execute("SET SCHEMA " + schema);
                    try {
                        out.add(new CutState(date.toString(), pools(c, sheet),
                                SettingController.value(c, sheet, SettingController.POT), held(c, sheet, date)));
                    } finally {
                        st.execute("SET SCHEMA PUBLIC");
                        synchronized (Audit.class) {
                            SheetHistory.drop(c, schema);
                        }
                    }
                }
            }
        }
        ctx.json(out);
    }

    /** The ids of the sheet's people with a hold in force on the date. */
    private static List<Long> held(Connection c, String sheet, LocalDate date) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT DISTINCT h.person_id FROM person_hold h JOIN person p ON p.id = h.person_id "
                        + "WHERE p.sheet_id = ? AND h.from_date <= ? AND (h.to_date IS NULL OR h.to_date >= ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
    }

    /** A member's key within its pool: the person id, or pool-<name> for a pool (as the client keys it). */
    static String memberKey(Member m) {
        return m.memberPool() != null ? "pool-" + m.memberPool() : String.valueOf(m.personId());
    }

    /**
     * Every pool's cuts as they stand now, by pool name, each by member key: worked out exactly as the
     * client shows them live (see poolCuts in pools.svelte.ts) — the sheet's pot (or a parent pool's
     * cut), the sheet's today, retired members and holds in force on today. A pool showing no cuts has
     * an empty map.
     */
    static Map<String, Map<String, BigDecimal>> cuts(Connection c, String sheet) throws SQLException {
        List<Pool> list = pools(c, sheet);
        Map<String, Map<String, BigDecimal>> out = new LinkedHashMap<>();
        if (list.isEmpty()) {
            return out;
        }
        LocalDate today = today(c, sheet);
        String potText = SettingController.value(c, sheet, SettingController.POT);
        BigDecimal pot = potText == null || potText.isBlank() ? null : new BigDecimal(potText.trim()).setScale(2,
                java.math.RoundingMode.HALF_EVEN);
        java.util.Set<Long> held = new java.util.HashSet<>(held(c, sheet, today));
        for (Pool pool : list) {
            out.put(pool.name(), cutsOf(pool, list, pot, today, held, 0));
        }
        return out;
    }

    /**
     * Each person's cut total as it stands now, by person id: their cuts across every pool they are a
     * member of, added up (as personCutCents in pools.svelte.ts); a person with no cut is left out.
     */
    static Map<Long, BigDecimal> cutTotals(Connection c, String sheet) throws SQLException {
        Map<Long, BigDecimal> out = new HashMap<>();
        for (Map<String, BigDecimal> pool : cuts(c, sheet).values()) {
            for (Map.Entry<String, BigDecimal> e : pool.entrySet()) {
                if (!e.getKey().startsWith("pool-")) {
                    out.merge(Long.valueOf(e.getKey()), e.getValue(), BigDecimal::add);
                }
            }
        }
        return out;
    }

    private static Map<String, BigDecimal> cutsOf(Pool pool, List<Pool> list, BigDecimal sheetPot, LocalDate today,
            java.util.Set<Long> held, int depth) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        Pool parent = null;
        if (depth < 10) {
            for (Pool p : list) {
                if (p.members().stream().anyMatch(m -> pool.name().equals(m.memberPool()))) {
                    parent = p;
                    break;
                }
            }
        }
        BigDecimal pot = parent != null ? cutsOf(parent, list, sheetPot, today, held, depth + 1)
                .get("pool-" + pool.name()) : sheetPot;
        List<Member> present = pool.members().stream().filter(m -> m.on(today)).toList();
        long shareTotal = present.stream().mapToLong(m -> cents(new BigDecimal(m.share()))).sum();
        if (pot == null || shareTotal != 10000) {
            return out;
        }
        if (!present.isEmpty() && present.stream().allMatch(m -> retired(m))) {
            return out;
        }
        List<Member> cutting = present.stream()
                .filter(m -> !retired(m) && !(m.memberPool() == null && held.contains(m.personId()))).toList();
        Map<String, Long> raw = new LinkedHashMap<>();
        for (Member m : present) {
            raw.put(memberKey(m), 0L);
        }
        long potCents = cents(pot);
        long shares = cutting.stream().mapToLong(m -> cents(new BigDecimal(m.share()))).sum();
        long sum = 0;
        Member smallest = null;
        Member lastShared = null;
        for (Member m : cutting) {
            long share = cents(new BigDecimal(m.share()));
            long n = potCents * share;
            long q = n / shares; // truncating, as the client's bigint division
            long r = n % shares;
            if (r * 2 > shares || (r * 2 == shares && q % 2 == 1)) {
                q += 1;
            }
            raw.put(memberKey(m), q);
            sum += q;
            if (share > 0) {
                lastShared = m;
            }
            if (q != 0 && (smallest == null || q <= raw.get(memberKey(smallest)))) {
                smallest = m;
            }
        }
        Member top = smallest != null ? smallest : lastShared != null ? lastShared
                : cutting.isEmpty() ? null : cutting.get(cutting.size() - 1);
        if (top != null) {
            raw.put(memberKey(top), raw.get(memberKey(top)) + (potCents - sum));
        }
        raw.forEach((k, v) -> out.put(k, BigDecimal.valueOf(v, 2)));
        return out;
    }

    private static boolean retired(Member m) {
        return m.memberPool() == null && m.retired();
    }

    private static long cents(BigDecimal amount) {
        return amount.setScale(2, java.math.RoundingMode.DOWN).unscaledValue().longValueExact();
    }

    /** Each crew's pool members by crew name, in the order the crews were added. */
    private static Map<String, List<Member>> crewPools(Connection c, String sheet) throws SQLException {
        Map<String, List<Member>> out = new LinkedHashMap<>();
        List<CrewController.Crew> crews = CrewController.crews(c, sheet);
        if (crews.isEmpty()) {
            return out;
        }
        java.util.Set<Long> retired = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    retired.add(rs.getLong(1));
                }
            }
        }
        for (CrewController.Crew crew : crews) {
            List<CrewController.Member> people = new ArrayList<>();
            if (crew.leadId() != null) { // none once the lead has left the sheet
                people.add(new CrewController.Member(crew.leadId(), crew.lead()));
            }
            people.addAll(crew.members());
            long n = people.size();
            if (n == 0) {
                out.put(crew.name(), new ArrayList<>());
                continue;
            }
            long each = BigDecimal.valueOf(10000).divide(BigDecimal.valueOf(n), 0, java.math.RoundingMode.HALF_EVEN)
                    .longValueExact();
            long rest = 10000 - each * n;
            List<Member> list = new ArrayList<>();
            for (int i = 0; i < people.size(); i++) {
                CrewController.Member m = people.get(i);
                long cents = i == 0 ? each + rest : each;
                list.add(new Member(m.personId(), null, m.name(), ClaimController.money(BigDecimal.valueOf(cents, 2)),
                        retired.contains(m.personId()), i, null, null));
            }
            out.put(crew.name(), list);
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
