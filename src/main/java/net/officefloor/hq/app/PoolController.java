package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's pools. A pool has a unique name and members: people of the sheet, each with a share
 * percent. A pool's total share counts every member's share, a retired member's as given; it is
 * balanced when the total is exactly 100.00. With a pot set, each member of a balanced pool has a
 * cut: the pot times their share over 100, rounded half to even to two decimals; the remainder,
 * the pot less the cuts summed, goes to the member with the smallest non-zero cut (the latest added on
 * a tie; a member with no cut gets none; with no non-zero cut, the last member with a share), so the cuts total the pot. An unbalanced pool, or no pot, has no cuts.
 *
 * <p>A retired member is left out of the cuts (0.00), their share spread over the others as a held
 * member's is (below). A pool whose every current member is retired has no cuts.
 *
 * <p>A person with a hold in force on the sheet's today (a hold whose dates include today), or a
 * retired person, gets no cut (0.00): their share is spread over the other members with a cut in proportion to their
 * shares, so each member's cut is the pot times their share over the shares of the members with a
 * cut, added up (rounded half to even, the remainder to the smallest non-zero cut as above; every cut is
 * 0.00 when no member is left with a cut and not every member is retired). A hold, or a retirement,
 * changes neither the total share nor the balance.
 *
 * <p>A member may instead be another pool, with a share like a person's. A pool is a member of at
 * most one pool, never contains itself through any chain, and a chain of pools is at most three
 * deep. A pool that is a member of another has no pot of its own: its pot is its cut in the pool
 * above (none when that pool has no cuts). The sheet's pot is the pot of a pool that is a member
 * of none.
 *
 * <p>A membership may carry a from-date and a to-date (inclusive; either open when not given). A
 * member whose dates do not include the sheet's today is left out entirely: their share counts
 * 0.00 in the total and the balance, and they get no cut (shown as none, null).
 *
 * <p>A crew is also a pool, listed after the sheet's own pools in the order the crews were added,
 * under the crew's name: its members are the lead and then the crew's members in the order added,
 * at equal shares (100.00 split as a person's patrons' shares are: each the even share rounded half
 * to even, the remainder on the lead). It shares the sheet's pot like any pool that is a member of
 * none. Its members come from the crew alone: none can be added to it, and it cannot be a member of
 * another pool. A pool cannot take a crew's name, nor a crew a pool's.
 */
public final class PoolController {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    /** The most pools in a chain, the top one included. */
    private static final int MAX_DEPTH = 3;

    private PoolController() {
    }

    /** The request body of a new pool. */
    public record PoolBody(String name) {
    }

    /** The request body of a new member: a person, or a pool (memberPoolId). */
    public record MemberBody(Long personId, Long memberPoolId, String share, String from, String to) {
    }

    /**
     * A pool's member: the person (or, with poolId set and personId null, the member pool), the
     * name, the share (two decimals), whether they are retired (never for a pool) and their cut of
     * the pool's pot (two decimals; null when the pool has no cuts), and whether a hold of theirs is
     * in force on the sheet's today (never for a pool); the membership's from-date and to-date
     * (YYYY-MM-DD, null when not given) and whether they include the sheet's today (current).
     */
    public record Member(Long personId, Long poolId, String name, String share, boolean retired, String cut,
            boolean held, String from, String to, boolean current) {

        /** Whether the member's share counts in the pool's total: current today (retired or not). */
        boolean counts() {
            return current;
        }

        /** Whether the member has a cut of the pot: counted, not retired, and not on hold today. */
        boolean hasCut() {
            return counts() && !retired && !held;
        }

        Member withCut(String cut) {
            return new Member(personId, poolId, name, share, retired, cut, held, from, to, current);
        }

        Member withHeld(boolean held) {
            return new Member(personId, poolId, name, share, retired, cut, held, from, to, current);
        }
    }

    /**
     * A pool, with its members in the order they were added, the sheet's pot (null for none), the
     * pool it is a member of (null for none) and its own pot (the sheet's pot for a pool that is a
     * member of none, else its cut in the pool above; null for none).
     */
    public record Pool(long id, String name, List<Member> members, String totalShare, boolean balanced, String pot,
            Long parentId, String ownPot, Long crewId, Map<String, Map<String, String>> history) {

        Pool withHistory(Map<String, Map<String, String>> history) {
            return new Pool(id, name, members, totalShare, balanced, pot, parentId, ownPot, crewId, history);
        }
    }

    /** A member's key within its pool: "pool:<id>" for a pool, else the person's id. */
    private static String key(Member m) {
        return m.poolId() != null ? "pool:" + m.poolId() : String.valueOf(m.personId());
    }

    /**
     * Fixes, inside the caller's transaction, every pool member's cut for the period as it stands
     * now (replacing any fixed before), as a close or soft-close does.
     */
    static void freezeCuts(Connection c, String sheet, long periodId) throws SQLException {
        thawCuts(c, periodId);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_pool_cut (period_id, pool_id, member_key, cut) VALUES (?, ?, ?, ?)")) {
            for (Pool p : pools(c, sheet)) {
                for (Member m : p.members()) {
                    ps.setLong(1, periodId);
                    ps.setLong(2, p.id());
                    ps.setString(3, key(m));
                    ps.setBigDecimal(4, m.cut() == null ? null : new BigDecimal(m.cut()));
                    ps.addBatch();
                }
            }
            ps.executeBatch();
        }
    }

    /** Drops the period's fixed cuts, so they are live again (a reopen). */
    static void thawCuts(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_pool_cut WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
    }

    /**
     * The pools, each with its members' cut history, by member key and then period name (periods by
     * from-date): for every closed or soft-closed period, each member's cut as it was fixed when the
     * period was closed (null for a member who had none then, or was not yet a member); for every
     * other period whose to-date is on or before the sheet's today, each member's cut as it stood at
     * the end of that period (the sheet as it stood then, that day its today; see
     * {@link History#asOf}); null when there was none.
     */
    static List<Pool> withHistory(Connection c, String sheet, List<Pool> pools) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        record Shown(long id, LocalDate to, boolean fixed) {
        }
        Map<String, Shown> periods = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, to_date, closed OR soft_closed FROM period WHERE sheet_id = ? "
                        + "AND (to_date <= ? OR closed = TRUE OR soft_closed = TRUE) ORDER BY from_date")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.put(rs.getString(2), new Shown(rs.getLong(1), rs.getDate(3).toLocalDate(), rs.getBoolean(4)));
                }
            }
        }
        // Per period: the cuts then, by pool id and member key.
        Map<String, Map<Long, Map<String, String>>> then = new LinkedHashMap<>();
        for (Map.Entry<String, Shown> period : periods.entrySet()) {
            Map<Long, Map<String, String>> cuts = new LinkedHashMap<>();
            if (period.getValue().fixed()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT pool_id, member_key, cut FROM period_pool_cut WHERE period_id = ?")) {
                    ps.setLong(1, period.getValue().id());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            BigDecimal cut = rs.getBigDecimal(3);
                            cuts.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                    .put(rs.getString(2), cut == null ? null : cut.setScale(2).toPlainString());
                        }
                    }
                }
            } else {
                try (History.AsOf view = History.asOf(sheet, period.getValue().to())) {
                    for (Pool p : pools(view.connection(), sheet)) {
                        Map<String, String> byMember = new LinkedHashMap<>();
                        for (Member m : p.members()) {
                            byMember.put(key(m), m.cut());
                        }
                        cuts.put(p.id(), byMember);
                    }
                }
            }
            then.put(period.getKey(), cuts);
        }
        List<Pool> out = new ArrayList<>();
        for (Pool p : pools) {
            Map<String, Map<String, String>> history = new LinkedHashMap<>();
            for (Member m : p.members()) {
                Map<String, String> line = new LinkedHashMap<>();
                for (Map.Entry<String, Map<Long, Map<String, String>>> e : then.entrySet()) {
                    line.put(e.getKey(), e.getValue().getOrDefault(p.id(), Map.of()).get(key(m)));
                }
                history.put(key(m), line);
            }
            out.add(p.withHistory(history));
        }
        return out;
    }

    /** GET /api/sheets/{id}/pools — the sheet's pools, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(withHistory(c, sheet, pools(c, sheet)));
        }
    }

    /**
     * POST /api/sheets/{id}/pools — add a pool (name trimmed). Refused, writing nothing: a blank
     * name (400); a name already used (409).
     */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        PoolBody body = ctx.bodyAsClass(PoolBody.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("type a name");
        }
        if (name.length() > 500) {
            throw new BadRequestResponse("the name is too long");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                for (Pool p : pools(c, sheet)) {
                    if (p.name().equals(name)) {
                        throw new ConflictResponse(name + " is already a pool");
                    }
                }
                if (CrewController.crews(c, sheet).stream().anyMatch(crew -> crew.name().equals(name))) {
                    throw new ConflictResponse(name + " is already a crew");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO pool (sheet_id, name) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.executeUpdate();
                }
                Audit.record("POOL_ADDED sheet=" + sheet + " by=" + user + " name=" + name);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(withHistory(c, sheet, pools(c, sheet)));
        }
    }

    /**
     * POST /api/sheets/{id}/pools/{poolId}/members — add a person to a pool with a share. Refused,
     * writing nothing: a share not of two decimals, more than 0.00 and at most 100.00 (400); a
     * person not on the sheet or a pool not on it (404); a person already in the pool (409).
     */
    public static void addMember(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long poolId;
        try {
            poolId = Long.parseLong(ctx.pathParam("poolId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("no such pool");
        }
        MemberBody body = ctx.bodyAsClass(MemberBody.class);
        if (body == null || (body.personId() == null) == (body.memberPoolId() == null)) {
            throw new BadRequestResponse("choose a person or a pool");
        }
        String text = body.share() == null ? "" : body.share().trim();
        if (!SHARE.matcher(text).matches()) {
            throw new BadRequestResponse("the share must be a percent with at most two decimals");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("the share must be more than 0.00 and at most 100.00");
        }
        String rawFrom = body.from() == null ? "" : body.from().trim();
        String rawTo = body.to() == null ? "" : body.to().trim();
        LocalDate from;
        LocalDate to;
        try {
            from = rawFrom.isEmpty() ? null : LocalDate.parse(rawFrom);
            to = rawTo.isEmpty() ? null : LocalDate.parse(rawTo);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the dates must be dates (YYYY-MM-DD)");
        }
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("the to-date must not be before the from-date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                List<Pool> all = pools(c, sheet);
                Map<Long, Pool> byId = new LinkedHashMap<>();
                for (Pool p : all) {
                    byId.put(p.id(), p);
                }
                Pool pool = byId.get(poolId);
                if (pool == null) {
                    throw new NotFoundResponse("no such pool");
                }
                if (pool.crewId() != null) {
                    throw new ConflictResponse(pool.name() + " is a crew: its members are the crew's");
                }
                String person;
                if (body.personId() != null) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                        ps.setLong(1, body.personId());
                        ps.setString(2, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                throw new NotFoundResponse("no such person");
                            }
                            person = rs.getString(1);
                        }
                    }
                    if (pool.members().stream().anyMatch(m -> body.personId().equals(m.personId()))) {
                        throw new ConflictResponse(person + " is already in " + pool.name());
                    }
                } else {
                    Pool member = byId.get(body.memberPoolId());
                    if (member == null) {
                        throw new NotFoundResponse("no such pool");
                    }
                    person = member.name();
                    if (member.crewId() != null) {
                        throw new ConflictResponse(member.name() + " is a crew and cannot be a member of a pool");
                    }
                    checkNesting(byId, pool, member);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, poolId);
                    ps.setObject(3, body.personId());
                    ps.setObject(4, body.memberPoolId());
                    ps.setBigDecimal(5, share);
                    ps.setDate(6, from == null ? null : Date.valueOf(from));
                    ps.setDate(7, to == null ? null : Date.valueOf(to));
                    ps.executeUpdate();
                }
                Audit.record("POOL_MEMBER_ADDED sheet=" + sheet + " by=" + user + " pool=" + pool.name()
                        + " name=" + person + " share=" + share.toPlainString()
                        + (from == null ? "" : " from=" + from) + (to == null ? "" : " to=" + to));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(withHistory(c, sheet, pools(c, sheet)));
        }
    }

    /**
     * Refuses (409) putting member into pool: a pool already a member of a pool, a pool containing
     * itself through any chain, or a chain of pools more than three deep.
     */
    private static void checkNesting(Map<Long, Pool> byId, Pool pool, Pool member) {
        if (member.id() == pool.id()) {
            throw new ConflictResponse(pool.name() + " cannot be a member of itself");
        }
        if (member.parentId() != null) {
            throw new ConflictResponse(member.name() + " is already a member of " + byId.get(member.parentId()).name());
        }
        int above = 0;
        for (Pool p = pool; p != null; p = p.parentId() == null ? null : byId.get(p.parentId())) {
            if (p.id() == member.id()) {
                throw new ConflictResponse(pool.name() + " is already within " + member.name());
            }
            above++;
        }
        if (above + height(byId, member) > MAX_DEPTH) {
            throw new ConflictResponse("a chain of pools is at most " + MAX_DEPTH + " deep");
        }
    }

    /** The most pools in a chain down from this one, itself included. */
    private static int height(Map<Long, Pool> byId, Pool pool) {
        int most = 0;
        for (Member m : pool.members()) {
            if (m.poolId() != null && byId.containsKey(m.poolId())) {
                most = Math.max(most, height(byId, byId.get(m.poolId())));
            }
        }
        return most + 1;
    }

    /** Each person's cut total in cents, by person id: their cuts across every pool they are a member of, added up. */
    static Map<Long, Long> cutTotalsCents(Connection c, String sheet) throws SQLException {
        Map<Long, Long> out = new java.util.HashMap<>();
        for (Pool pool : pools(c, sheet)) {
            for (Member m : pool.members()) {
                if (m.personId() != null && m.cut() != null) {
                    out.merge(m.personId(), new BigDecimal(m.cut()).movePointRight(2).longValueExact(), Long::sum);
                }
            }
        }
        return out;
    }

    /** The sheet's pools, in the order they were added, each with its members and total. */
    static List<Pool> pools(Connection c, String sheet) throws SQLException {
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<Member>> members = new LinkedHashMap<>();
        Map<Long, Long> parents = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.put(rs.getLong(1), rs.getString(2));
                    members.put(rs.getLong(1), new ArrayList<>());
                }
            }
        }
        String today = SheetController.today(c, sheet).toString();
        Map<Long, Long> crewIds = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.person_id, p.name, m.share, p.retired_from, m.member_pool_id, q.name, m.from_date, m.to_date "
                        + "FROM pool_member m LEFT JOIN person p ON p.id = m.person_id "
                        + "LEFT JOIN pool q ON q.id = m.member_pool_id WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long poolId = rs.getLong(1);
                    List<Member> list = members.get(poolId);
                    if (list == null) {
                        continue;
                    }
                    String share = rs.getBigDecimal(4).setScale(2).toPlainString();
                    Date fromDate = rs.getDate(8);
                    Date toDate = rs.getDate(9);
                    String from = fromDate == null ? null : fromDate.toLocalDate().toString();
                    String to = toDate == null ? null : toDate.toLocalDate().toString();
                    boolean current = (from == null || today.compareTo(from) >= 0) && (to == null || today.compareTo(to) <= 0);
                    long memberPool = rs.getLong(6);
                    if (rs.wasNull()) {
                        list.add(new Member(rs.getLong(2), null, rs.getString(3), share, rs.getDate(5) != null, null, false,
                                from, to, current));
                    } else {
                        list.add(new Member(null, memberPool, rs.getString(7), share, false, null, false, from, to, current));
                        parents.put(memberPool, poolId);
                    }
                }
            }
        }
        crewPools(c, sheet, names, members, crewIds);
        BigDecimal pot = SettingsController.pot(c, sheet);
        Map<Long, List<PersonController.Hold>> holds = PersonController.holdsByPerson(c, sheet);
        for (List<Member> list : members.values()) {
            list.replaceAll(m -> m.personId() == null ? m
                    : m.withHeld(holds.getOrDefault(m.personId(), List.of()).stream().anyMatch(h -> h.covers(today))));
        }
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        for (Map.Entry<Long, List<Member>> e : members.entrySet()) {
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (Member m : e.getValue()) {
                if (m.counts()) {
                    total = total.add(new BigDecimal(m.share()));
                }
            }
            totals.put(e.getKey(), total);
        }
        // Each pool's own pot: the sheet's for a top pool, else its cut in the pool above.
        Map<Long, BigDecimal> pots = new LinkedHashMap<>();
        for (Long id : names.keySet()) {
            potOf(id, pot, parents, members, totals, pots, 0);
        }
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<Long, String> e : names.entrySet()) {
            long id = e.getKey();
            List<Member> list = members.get(id);
            BigDecimal total = totals.get(id);
            boolean balanced = total.compareTo(HUNDRED) == 0;
            BigDecimal own = pots.get(id);
            if (balanced && own != null) {
                list = cuts(list, own);
            }
            out.add(new Pool(id, e.getValue(), list, total.toPlainString(), balanced,
                    pot == null ? null : pot.toPlainString(), parents.get(id), own == null ? null : own.toPlainString(),
                    crewIds.get(id), null));
        }
        return out;
    }

    /**
     * Adds each crew as a pool, under the id -crewId (never a stored pool's): the lead then the
     * members in the order added, at equal shares with the remainder on the lead.
     */
    private static void crewPools(Connection c, String sheet, Map<Long, String> names, Map<Long, List<Member>> members,
            Map<Long, Long> crewIds) throws SQLException {
        List<CrewController.Crew> crews = CrewController.crews(c, sheet);
        if (crews.isEmpty()) {
            return;
        }
        Map<Long, Boolean> retired = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, retired_from FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    retired.put(rs.getLong(1), rs.getDate(2) != null);
                }
            }
        }
        for (CrewController.Crew crew : crews) {
            long id = -crew.id();
            // With no lead (it has left the sheet) the members share it, the remainder on the first.
            boolean led = crew.leadId() != null;
            int n = crew.members().size() + (led ? 1 : 0);
            List<Member> list = new ArrayList<>();
            if (n > 0) {
                BigDecimal each = HUNDRED.divide(BigDecimal.valueOf(n), 2, RoundingMode.HALF_EVEN);
                BigDecimal first = HUNDRED.subtract(each.multiply(BigDecimal.valueOf(n - 1)));
                if (led) {
                    list.add(new Member(crew.leadId(), null, crew.lead(), first.toPlainString(),
                            retired.getOrDefault(crew.leadId(), false), null, false, null, null, true));
                }
                for (CrewController.Member m : crew.members()) {
                    String share = list.isEmpty() ? first.toPlainString() : each.toPlainString();
                    list.add(new Member(m.personId(), null, m.name(), share,
                            retired.getOrDefault(m.personId(), false), null, false, null, null, true));
                }
            }
            names.put(id, crew.name());
            members.put(id, list);
            crewIds.put(id, crew.id());
        }
    }

    /** A pool's own pot (null for none), memoised in pots. */
    private static BigDecimal potOf(long id, BigDecimal sheetPot, Map<Long, Long> parents, Map<Long, List<Member>> members,
            Map<Long, BigDecimal> totals, Map<Long, BigDecimal> pots, int depth) {
        if (pots.containsKey(id)) {
            return pots.get(id);
        }
        BigDecimal own = null;
        Long parent = parents.get(id);
        if (parent == null) {
            own = sheetPot;
        } else if (depth <= members.size()) {
            BigDecimal above = potOf(parent, sheetPot, parents, members, totals, pots, depth + 1);
            List<Member> siblings = members.get(parent);
            if (above != null && siblings != null && totals.get(parent).compareTo(HUNDRED) == 0) {
                for (Member m : cuts(siblings, above)) {
                    if (m.poolId() != null && m.poolId() == id && m.cut() != null) {
                        own = new BigDecimal(m.cut());
                    }
                }
            }
        }
        pots.put(id, own);
        return own;
    }

    /** The members with their cuts of the pot (see the class comment); the pool is balanced. */
    private static List<Member> cuts(List<Member> members, BigDecimal pot) {
        if (members.stream().filter(Member::current).allMatch(Member::retired)) {
            // Every member retired: no cuts at all.
            return members.stream().map(m -> m.withCut(null)).toList();
        }
        BigDecimal shares = BigDecimal.ZERO.setScale(2);
        for (Member m : members) {
            if (m.hasCut()) {
                shares = shares.add(new BigDecimal(m.share()));
            }
        }
        List<BigDecimal> cuts = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        int to = -1;
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            BigDecimal share = new BigDecimal(m.share());
            BigDecimal cut = !m.hasCut() || shares.signum() == 0 ? BigDecimal.ZERO.setScale(2)
                    : pot.multiply(share).divide(shares, 2, RoundingMode.HALF_EVEN);
            cuts.add(cut);
            sum = sum.add(cut);
            // The remainder goes to the smallest non-zero cut, the latest added on a tie.
            if (m.hasCut() && cut.signum() > 0 && (to < 0 || cut.compareTo(cuts.get(to)) <= 0)) {
                to = i;
            }
        }
        // With no non-zero cut, to the last member with a cut and a share (else the last with a cut).
        for (int i = 0; to < 0 && i < members.size(); i++) {
            Member m = members.get(members.size() - 1 - i);
            if (m.hasCut() && new BigDecimal(m.share()).signum() > 0) {
                to = members.size() - 1 - i;
            }
        }
        for (int i = members.size() - 1; to < 0 && i >= 0; i--) {
            if (members.get(i).hasCut()) {
                to = i;
            }
        }
        if (to >= 0) {
            cuts.set(to, cuts.get(to).add(pot.subtract(sum)));
        }
        List<Member> out = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            out.add(m.withCut(m.current() ? cuts.get(i).toPlainString() : null));
        }
        return out;
    }
}
