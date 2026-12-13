package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The pools of a sheet: a name (trimmed, at most once per sheet) and members, each a person of the
 * sheet with a share percent (more than 0.00, at most 100.00, two decimals). A person is at most once
 * in a pool and may be in several. A pool's total share counts every active member's share, a retired
 * member's (a member with a retirement date set, whatever the date) included; the pool is balanced when the
 * total is exactly 100.00.
 * While the sheet has a pot, each member of a balanced pool has a cut: the pot times their share over
 * the shares of the members with a cut added up, rounded half to even to two decimals; a retired member,
 * and a person with a hold in force on the sheet's today, has no cut (0.00) — their share is spread over
 * the others in proportion to their shares. The pot less the cuts added up goes to the member with the
 * smallest non-zero cut (the latest added on a tie; the last member with a cut when none is non-zero), so the cuts total the pot (all 0.00 when no member
 * has a cut). A pool whose every member is retired shows no cuts (null). A hold changes neither the pool's total share nor whether it is balanced.
 * A membership may carry a from-date and a to-date (either optional; a to-date before the from-date is
 * refused). A member whose dates do not include the sheet's today is left out entirely: their share is not
 * in the pool's total, does not count toward whether it is balanced, and they have no cut (null).
 * A member may also be another pool, with a share like a person's: a pool is a member of at most one
 * pool, never contains itself through any chain, and a chain of pools is at most three deep. A pool that
 * is a member of another has no pot of its own: its pot is its cut in the pool above.
 * A crew of the sheet is also a pool, listed after the stored pools in the order the crews were added,
 * under the crew's name: its lead and then its members, in the order added, each at an equal share —
 * 100.00 split as a person's patrons' shares are (each rounded half to even to two decimals, the
 * remainder on the lead). A crew's pool is a member of no pool, so it shares out the sheet's pot. Its
 * members come from the crew alone: no member is added to it here. A pool and a crew never share a name.
 */
public final class PoolController {

    private PoolController() {
    }

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    /** The most pools a chain of pools (a pool, a pool in it, and so on) may hold. */
    private static final int MAX_DEPTH = 3;

    /**
     * GET /api/sheets/{id}/pools — the sheet's pools in the order they were added, each with its
     * members in the order they were added: [{name, totalShare, balanced, members: [{personId, pool, name, share, from, to, active, retired, held, cut, cutHistory}]}].
     * `cutHistory` is, for every period whose to-date is on or before the sheet's today (by from-date),
     * {period, cut}: the member's cut as it stood at the end of that period, null when there was none.
     * A closed or soft-closed period (whatever its to-date) is listed too, and shows instead the cut
     * fixed when it was closed (see {@link #fixCuts}).
     * `active` is whether the membership's dates include the sheet's today; an inactive member has no cut.
     * A member is a person (personId set, pool null) or another pool (pool its name, personId null,
     * never retired). `crew` is whether the pool is a crew's (see the class). A pool that is a member of none shares out the sheet's pot; a pool that is a
     * member of another shares out its cut there. A member's cut is null in an unbalanced pool or when
     * the pool has no pot.
     */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> list;
        List<String[]> ended = new ArrayList<>();
        Map<String, Map<String, String>> byMember = new HashMap<>();
        try (Connection c = Database.dataSource().getConnection()) {
            list = pools(c, sheet);
            java.time.LocalDate today = SheetController.today(c, sheet);
            Map<Long, String> fixed = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, to_date, closed OR soft_closed FROM period WHERE sheet_id = ? "
                            + "AND (to_date <= ? OR closed OR soft_closed) ORDER BY from_date, id")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(today));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ended.add(new String[] {rs.getString(2), rs.getDate(3).toLocalDate().toString()});
                        if (rs.getBoolean(4)) {
                            fixed.put(rs.getLong(1), rs.getString(2));
                            byMember.put(rs.getString(2), new HashMap<>());
                        }
                    }
                }
            }
            // A closed period's cuts are those fixed when it was closed.
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT period_id, member_key, cut FROM period_pool_cut WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String period = fixed.get(rs.getLong(1));
                        if (period != null) {
                            byMember.get(period).put(rs.getString(2), rs.getBigDecimal(3).setScale(2).toPlainString());
                        }
                    }
                }
            }
        }
        // Each member's cut as it stood at the end of every other period ended by the sheet's today:
        // the sheet rebuilt as of the period's to-date (that day its today), worked out exactly as now.
        for (String[] period : ended) {
            if (byMember.containsKey(period[0])) {
                continue;
            }
            List<Map<String, Object>> then = AsOf.read(sheet, java.time.LocalDate.parse(period[1]), ac -> pools(ac, sheet));
            Map<String, String> cuts = new HashMap<>();
            for (Map<String, Object> pool : then) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> members = (List<Map<String, Object>>) pool.get("members");
                for (Map<String, Object> m : members) {
                    if (m.get("cut") != null) {
                        cuts.put(memberKey(pool, m), (String) m.get("cut"));
                    }
                }
            }
            byMember.put(period[0], cuts);
        }
        for (Map<String, Object> pool : list) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> members = (List<Map<String, Object>>) pool.get("members");
            for (Map<String, Object> m : members) {
                List<Map<String, Object>> history = new ArrayList<>();
                for (String[] period : ended) {
                    Map<String, Object> h = new LinkedHashMap<>();
                    h.put("period", period[0]);
                    h.put("cut", byMember.get(period[0]).get(memberKey(pool, m)));
                    history.add(h);
                }
                m.put("cutHistory", history);
            }
        }
        ctx.json(list);
    }

    /**
     * Fixes, inside the caller's transaction, every pool member's cut for the period as it stands at
     * this moment (replacing any fixed before, after a soft close).
     */
    static void fixCuts(Connection c, String sheet, long periodId) throws SQLException {
        unfixCuts(c, periodId);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_pool_cut (sheet_id, period_id, member_key, cut) VALUES (?, ?, ?, ?)")) {
            for (Map<String, Object> pool : pools(c, sheet)) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> members = (List<Map<String, Object>>) pool.get("members");
                for (Map<String, Object> m : members) {
                    if (m.get("cut") != null) {
                        ps.setString(1, sheet);
                        ps.setLong(2, periodId);
                        ps.setString(3, memberKey(pool, m));
                        ps.setBigDecimal(4, new BigDecimal((String) m.get("cut")));
                        ps.addBatch();
                    }
                }
            }
            ps.executeBatch();
        }
    }

    /** Removes, inside the caller's transaction, the cuts fixed for the period, making them live again. */
    static void unfixCuts(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_pool_cut WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
    }

    /** A member's key within the sheet: its pool's name and the person's id or the member pool's name. */
    private static String memberKey(Map<String, Object> pool, Map<String, Object> m) {
        return pool.get("name") + "\n" + (m.get("pool") != null ? "pool:" + m.get("pool") : String.valueOf(m.get("personId")));
    }

    /** The sheet's pools with their members and cuts, worked out from what `c` holds (see {@link #list}). */
    static List<Map<String, Object>> pools(Connection c, String sheet) throws SQLException {
        Map<Long, Map<String, Object>> pools = new LinkedHashMap<>();
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        // A member pool's id to its member entry in the pool above.
        Map<Long, Map<String, Object>> asMember = new LinkedHashMap<>();
        BigDecimal pot;
        Set<Long> held;
        java.time.LocalDate today;
        {
            pot = SettingsController.pot(c, sheet);
            today = SheetController.today(c, sheet);
            held = heldOn(c, sheet, today);
            try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM pool WHERE sheet_id = ? ORDER BY id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", rs.getString(2));
                        m.put("crew", false);
                        m.put("members", new ArrayList<Map<String, Object>>());
                        pools.put(rs.getLong(1), m);
                        totals.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT m.pool_id, m.person_id, p.name, m.share, p.retired_from, m.member_pool_id, m.from_date, m.to_date FROM pool_member m "
                            + "LEFT JOIN person p ON p.id = m.person_id WHERE m.sheet_id = ? ORDER BY m.id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long pool = rs.getLong(1);
                        Map<String, Object> p = pools.get(pool);
                        if (p == null) {
                            continue;
                        }
                        BigDecimal share = rs.getBigDecimal(4).setScale(2);
                        long memberPool = rs.getLong(6);
                        boolean isPool = !rs.wasNull();
                        Map<String, Object> m = new LinkedHashMap<>();
                        boolean retired;
                        if (isPool) {
                            Map<String, Object> mp = pools.get(memberPool);
                            if (mp == null) {
                                continue;
                            }
                            retired = false;
                            m.put("personId", null);
                            m.put("pool", mp.get("name"));
                            m.put("name", mp.get("name"));
                            m.put("held", false);
                            asMember.put(memberPool, m);
                        } else {
                            if (rs.getString(3) == null) {
                                continue;
                            }
                            retired = rs.getDate(5) != null;
                            m.put("personId", rs.getLong(2));
                            m.put("pool", null);
                            m.put("name", rs.getString(3));
                            m.put("held", !retired && held.contains(rs.getLong(2)));
                        }
                        java.sql.Date from = rs.getDate(7);
                        java.sql.Date to = rs.getDate(8);
                        boolean active = (from == null || !from.toLocalDate().isAfter(today))
                                && (to == null || !to.toLocalDate().isBefore(today));
                        m.put("share", share.toPlainString());
                        m.put("from", from == null ? null : from.toLocalDate().toString());
                        m.put("to", to == null ? null : to.toLocalDate().toString());
                        m.put("active", active);
                        m.put("retired", retired);
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> members = (List<Map<String, Object>>) p.get("members");
                        members.add(m);
                        if (active) {
                            totals.put(pool, totals.get(pool).add(share));
                        }
                    }
                }
            }
            crewPools(c, sheet, held, pools, totals);
        }
        for (Map.Entry<Long, Map<String, Object>> e : pools.entrySet()) {
            BigDecimal total = totals.get(e.getKey());
            Map<String, Object> m = e.getValue();
            m.put("totalShare", total.toPlainString());
            m.put("balanced", total.compareTo(HUNDRED) == 0);
        }
        // Cuts are worked out from the pools that are members of none down through their member pools.
        for (Long id : pools.keySet()) {
            if (!asMember.containsKey(id)) {
                shareOut(id, pot, pools, asMember, 0);
            }
        }
        return new ArrayList<>(pools.values());
    }

    /**
     * Each person's cut total as the pools show it now: their cuts across every pool (crews' too) they
     * are a member of, added up; a pool that shows no cut for them adds nothing. A person with no cut is absent.
     */
    @SuppressWarnings("unchecked")
    static Map<Long, BigDecimal> cutTotals(Connection c, String sheet) throws SQLException {
        Map<Long, BigDecimal> all = new HashMap<>();
        for (Map<String, Object> pool : pools(c, sheet)) {
            for (Map<String, Object> m : (List<Map<String, Object>>) pool.get("members")) {
                Object person = m.get("personId");
                Object cut = m.get("cut");
                if (person != null && cut != null) {
                    all.merge((Long) person, new BigDecimal((String) cut), BigDecimal::add);
                }
            }
        }
        return all;
    }

    /**
     * Adds each crew of the sheet as a pool (keyed by the crew's id negated, so never a stored pool's
     * id): its lead (when still on the sheet) and members at equal shares of 100.00, the remainder on the first.
     */
    @SuppressWarnings("unchecked")
    private static void crewPools(Connection c, String sheet, Set<Long> held, Map<Long, Map<String, Object>> pools,
            Map<Long, BigDecimal> totals) throws SQLException {
        Map<Long, Map<String, Object>> crews = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.id, k.name, p.id, p.name, p.retired_from FROM crew k LEFT JOIN person p ON p.id = k.lead_id AND p.sheet_id = k.sheet_id "
                        + "WHERE k.sheet_id = ? ORDER BY k.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", rs.getString(2));
                    m.put("crew", true);
                    List<Map<String, Object>> members = new ArrayList<>();
                    // A crew whose lead has left the sheet (or has none) is a pool of its members alone.
                    if (rs.getObject(3) != null) {
                        members.add(crewMember(rs.getLong(3), rs.getString(4), rs.getDate(5) != null, held));
                    }
                    m.put("members", members);
                    crews.put(rs.getLong(1), m);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.crew_id, p.id, p.name, p.retired_from FROM crew_member m JOIN person p ON p.id = m.person_id AND p.sheet_id = m.sheet_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> crew = crews.get(rs.getLong(1));
                    if (crew != null) {
                        ((List<Map<String, Object>>) crew.get("members"))
                                .add(crewMember(rs.getLong(2), rs.getString(3), rs.getDate(4) != null, held));
                    }
                }
            }
        }
        for (Map.Entry<Long, Map<String, Object>> e : crews.entrySet()) {
            List<Map<String, Object>> members = (List<Map<String, Object>>) e.getValue().get("members");
            List<BigDecimal> shares = equalShares(members.size());
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (int i = 0; i < members.size(); i++) {
                members.get(i).put("share", shares.get(i).toPlainString());
                total = total.add(shares.get(i));
            }
            pools.put(-e.getKey(), e.getValue());
            totals.put(-e.getKey(), total);
        }
    }

    /** A crew's pool member: a person of the crew, always in force. */
    private static Map<String, Object> crewMember(long personId, String name, boolean retired, Set<Long> held) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("personId", personId);
        m.put("pool", null);
        m.put("name", name);
        m.put("held", !retired && held.contains(personId));
        m.put("share", null);
        m.put("from", null);
        m.put("to", null);
        m.put("active", true);
        m.put("retired", retired);
        return m;
    }

    /**
     * 100.00 split over `n` equally: each share rounded half to even to two decimals, the remainder
     * (either way) on the first, as a person's patrons' shares are.
     */
    static List<BigDecimal> equalShares(int n) {
        List<BigDecimal> shares = new ArrayList<>();
        if (n == 0) {
            return shares;
        }
        BigDecimal each = HUNDRED.divide(BigDecimal.valueOf(n), 2, RoundingMode.HALF_EVEN);
        for (int i = 0; i < n; i++) {
            shares.add(each);
        }
        shares.set(0, each.add(HUNDRED.subtract(each.multiply(BigDecimal.valueOf(n)))).setScale(2));
        return shares;
    }

    /** Shares out `pot` (null: none) over the pool's members, then each member pool's cut over its members. */
    @SuppressWarnings("unchecked")
    private static void shareOut(Long id, BigDecimal pot, Map<Long, Map<String, Object>> pools,
            Map<Long, Map<String, Object>> asMember, int depth) {
        Map<String, Object> pool = pools.get(id);
        List<Map<String, Object>> members = (List<Map<String, Object>>) pool.get("members");
        cuts(members, Boolean.TRUE.equals(pool.get("balanced")) ? pot : null);
        if (depth > pools.size()) {
            return;
        }
        for (Map.Entry<Long, Map<String, Object>> e : asMember.entrySet()) {
            if (members.contains(e.getValue())) {
                Object cut = e.getValue().get("cut");
                shareOut(e.getKey(), cut == null ? null : new BigDecimal((String) cut), pools, asMember, depth + 1);
            }
        }
    }

    /**
     * Puts each member's cut of the pot (null: none) on them. A retired member, and a person with a
     * hold in force on the sheet's today, has 0.00; each other member has the pot times their share
     * over the shares of the members with a cut added up, rounded half to even to two decimals; the
     * remainder goes to the member with the smallest non-zero cut, the latest added on a tie (the last
     * member with a cut when no cut is non-zero).
     * When no member has a cut, each has 0.00 — unless every member is retired, when none has a cut (null).
     */
    private static void cuts(List<Map<String, Object>> members, BigDecimal pot) {
        // A pool whose every (active) member is a retired person shows no cuts.
        boolean allRetired = members.stream().anyMatch(PoolController::isActive)
                && members.stream().filter(PoolController::isActive).allMatch(m -> Boolean.TRUE.equals(m.get("retired")));
        if (pot == null || allRetired) {
            for (Map<String, Object> m : members) {
                m.put("cut", null);
            }
            return;
        }
        BigDecimal base = BigDecimal.ZERO.setScale(2);
        for (Map<String, Object> m : members) {
            if (hasCut(m)) {
                base = base.add(new BigDecimal((String) m.get("share")));
            }
        }
        List<BigDecimal> cuts = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        int smallest = -1;
        int last = -1;
        for (int i = 0; i < members.size(); i++) {
            Map<String, Object> m = members.get(i);
            BigDecimal share = new BigDecimal((String) m.get("share"));
            boolean cutFor = hasCut(m) && base.signum() > 0;
            BigDecimal cut = cutFor ? pot.multiply(share).divide(base, 2, RoundingMode.HALF_EVEN)
                    : BigDecimal.ZERO.setScale(2);
            cuts.add(cut);
            sum = sum.add(cut);
            if (cutFor) {
                last = i;
                // The smallest non-zero cut, the latest added on a tie.
                if (cut.signum() != 0 && (smallest < 0 || cut.compareTo(cuts.get(smallest)) <= 0)) {
                    smallest = i;
                }
            }
        }
        int to = smallest >= 0 ? smallest : last;
        if (to >= 0) {
            cuts.set(to, cuts.get(to).add(pot.subtract(sum)));
        }
        for (int i = 0; i < members.size(); i++) {
            Map<String, Object> m = members.get(i);
            m.put("cut", isActive(m) ? cuts.get(i).setScale(2).toPlainString() : null);
        }
    }

    /** Whether the member has a cut: their dates include the sheet's today, and neither retired nor on hold on it. */
    private static boolean hasCut(Map<String, Object> m) {
        return isActive(m) && !Boolean.TRUE.equals(m.get("retired")) && !Boolean.TRUE.equals(m.get("held"));
    }

    /** Whether the membership's dates include the sheet's today. */
    private static boolean isActive(Map<String, Object> m) {
        return !Boolean.FALSE.equals(m.get("active"));
    }

    /** The ids of the sheet's people with a hold in force on `today` (one whose dates include it). */
    private static Set<Long> heldOn(Connection c, String sheet, java.time.LocalDate today) throws SQLException {
        Set<Long> held = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id FROM person_hold WHERE sheet_id = ? "
                + "AND from_date <= ? AND (to_date IS NULL OR to_date >= ?)")) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(today));
            ps.setDate(3, java.sql.Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    held.add(rs.getLong(1));
                }
            }
        }
        return held;
    }

    /** POST /api/sheets/{id}/pools {name} — adds a pool; a blank or repeated name is refused. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = text(ctx.bodyAsClass(Map.class).get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A pool name is required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("The pool name is too long");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            if (poolId(c, sheet, name) != null) {
                throw new ConflictResponse("A pool of that name is already on the sheet", Map.of("reason", "DUPLICATE"));
            }
            if (CrewController.crewId(c, sheet, name) != null) {
                throw new ConflictResponse("A crew of that name is already on the sheet", Map.of("reason", "CREW"));
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO pool (sheet_id, name) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.executeUpdate();
            }
            Audit.change("POOL_ADDED", sheet, user, "name=" + name);
            c.commit();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("crew", false);
        m.put("totalShare", "0.00");
        m.put("balanced", false);
        m.put("members", List.of());
        ctx.json(m);
    }

    /**
     * POST /api/sheets/{id}/pools/members {pool, personId | memberPool, share, from?, to?} — adds a person, or
     * another pool, to a pool with a share and optional from- and to-dates. Refused: a date that is not
     * yyyy-mm-dd, a to-date before the from-date, a member already in the pool, a share that is not more than
     * 0.00 and at most 100.00 with up to two decimals, a pool that is already a member of a pool, a pool
     * that would contain itself through any chain, and a chain of pools more than three deep.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String poolName = text(body.get("pool"));
        String memberPoolName = text(body.get("memberPool"));
        Long personId = null;
        if (memberPoolName.isEmpty()) {
            try {
                personId = Long.parseLong(text(body.get("personId")));
            } catch (NumberFormatException e) {
                throw new BadRequestResponse("Choose a member");
            }
        }
        String shareText = text(body.get("share"));
        if (!SHARE.matcher(shareText).matches()) {
            throw new BadRequestResponse("The share must be a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(shareText).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("The share must be more than 0.00 and at most 100.00");
        }
        java.time.LocalDate from = date(text(body.get("from")), "from");
        java.time.LocalDate to = date(text(body.get("to")), "to");
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("The to-date cannot be before the from-date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            Long pool = poolId(c, sheet, poolName);
            if (pool == null && CrewController.crewId(c, sheet, poolName) != null) {
                throw new ConflictResponse("A crew's pool takes its members from the crew", Map.of("reason", "CREW"));
            }
            if (pool == null) {
                throw new BadRequestResponse("No such pool");
            }
            String memberName;
            Long memberPool = null;
            if (personId != null) {
                try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, personId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("No such person");
                        }
                        memberName = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM pool_member WHERE pool_id = ? AND person_id = ?")) {
                    ps.setLong(1, pool);
                    ps.setLong(2, personId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("That person is already in the pool", Map.of("reason", "DUPLICATE"));
                        }
                    }
                }
            } else {
                memberPool = poolId(c, sheet, memberPoolName);
                if (memberPool == null && CrewController.crewId(c, sheet, memberPoolName) != null) {
                    throw new ConflictResponse("A crew's pool is a member of no pool", Map.of("reason", "CREW"));
                }
                if (memberPool == null) {
                    throw new BadRequestResponse("No such pool");
                }
                memberName = memberPoolName;
                checkNesting(c, sheet, pool, memberPool);
            }
            // A new member moves the pool's cuts, and through the cap its members' due-totals.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, pool);
                ps.setObject(3, personId);
                ps.setObject(4, memberPool);
                ps.setBigDecimal(5, share);
                ps.setObject(6, from == null ? null : java.sql.Date.valueOf(from));
                ps.setObject(7, to == null ? null : java.sql.Date.valueOf(to));
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of("pool=" + poolName, "name=" + memberName,
                    "share=" + share.toPlainString()));
            if (from != null) {
                fields.add("from=" + from);
            }
            if (to != null) {
                fields.add("to=" + to);
            }
            Audit.change("POOL_MEMBER_ADDED", sheet, user, fields.toArray(new String[0]));
            Rollup.audit(c, sheet, user, before);
            c.commit();
        }
        ctx.status(204);
    }

    /** Refuses putting `member` in `pool` when that breaks the rules on nesting pools. */
    private static void checkNesting(Connection c, String sheet, long pool, long member) throws SQLException {
        // Each member pool's id to the id of the pool it is in.
        Map<Long, Long> parent = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT member_pool_id, pool_id FROM pool_member WHERE sheet_id = ? AND member_pool_id IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    parent.put(rs.getLong(1), rs.getLong(2));
                }
            }
        }
        if (pool == member) {
            throw new ConflictResponse("A pool cannot be a member of itself", Map.of("reason", "CYCLE"));
        }
        if (parent.containsKey(member)) {
            throw new ConflictResponse("That pool is already a member of a pool", Map.of("reason", "ALREADY_MEMBER"));
        }
        // The pools above `pool`, counting itself; reaching `member` would make a cycle.
        int above = 0;
        Set<Long> seen = new HashSet<>();
        for (Long p = pool; p != null && seen.add(p); p = parent.get(p)) {
            if (p == member) {
                throw new ConflictResponse("A pool cannot contain itself", Map.of("reason", "CYCLE"));
            }
            above++;
        }
        if (above + height(member, parent, new HashSet<>()) > MAX_DEPTH) {
            throw new ConflictResponse("A chain of pools is at most " + MAX_DEPTH + " deep", Map.of("reason", "TOO_DEEP"));
        }
    }

    /** How many pools deep the chain below `pool` goes, counting itself. */
    private static int height(long pool, Map<Long, Long> parent, Set<Long> seen) {
        if (!seen.add(pool)) {
            return 0;
        }
        int max = 0;
        for (Map.Entry<Long, Long> e : parent.entrySet()) {
            if (e.getValue() == pool) {
                max = Math.max(max, height(e.getKey(), parent, seen));
            }
        }
        return max + 1;
    }

    private static void lockSheet(Connection c, String sheet) throws SQLException {
        // Locks the sheet row so two concurrent additions cannot both insert.
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("Load the sheet first");
                }
            }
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

    /** A yyyy-mm-dd date, or null when blank. */
    private static java.time.LocalDate date(String value, String which) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            return java.time.LocalDate.parse(value, java.time.format.DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + "-date must be a date (yyyy-mm-dd)");
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
