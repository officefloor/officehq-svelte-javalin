package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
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
 * The sheet's pools: each a unique name and its members, a person at most once per pool, each with a
 * share percent (two decimals, more than 0.00 and at most 100.00). A person can be in several pools.
 * A pool's total share counts a retired member's share (retirement date set, whatever the date) as
 * given; the pool is balanced when the total is exactly 100.00.
 *
 * <p>Each member of a balanced pool has a cut of the sheet's pot (see {@link SettingsController}): the
 * pot times their share divided by 100, rounded half to even to two decimals. A retired member is
 * left out of the cuts (0.00) and the pot is spread over the other members as for a held one (below);
 * a pool whose every current member is retired has no cuts (blank). The remainder (the pot minus the cuts added up) goes to the member with the
 * smallest non-zero cut (the latest added on a tie), so the cuts total exactly the pot; a member with
 * no cut gets none, and a pool with no non-zero cut gives it to the last member with a cut. A person with a hold
 * in force on the sheet's today has no cut (0.00) either, and the pot is spread over the members with
 * a cut: each one's cut is the pot times their share divided by the shares of the members with a cut
 * added up (all 0.00 when no member has a cut). The total share and balance ignore holds. An unbalanced pool,
 * or a sheet without a pot, has no cuts (blank).
 *
 * <p>A member may also be another pool, with a share like a person's (never retired). A pool is a
 * member of at most one pool, never contains itself through any chain, and a chain of pools is at
 * most {@value #DEPTH_MAX} deep. A pool that is a member of another has no pot of its own: its pot is
 * its cut in the pool above (so an unbalanced pool above, or none, leaves it without cuts). The
 * sheet's pot is the pot of each pool that is a member of none.
 *
 * <p>Each crew (see {@link CrewController}) is also a pool under its name, listed after the pools:
 * its lead and its members at equal shares (100.00 split equally, the remainder on the lead), always
 * current and balanced, with cuts of the sheet's pot like any pool. No member can be added to a
 * crew's pool and it is a member of no pool. A pool and a crew never share a name.
 *
 * <p>A membership may carry a from-date and a to-date (each optional; a to-date before the from-date
 * is refused). A member whose dates do not include the sheet's today is left out entirely: its share
 * is not in the total, it plays no part in the balance or in spreading the pot, and it has no cut
 * (blank).
 *
 * <p>For every period whose to-date is on or before the sheet's today, each member also has its cut
 * as it stood at the end of that period: the pool, its members, the pot and the holds as they were
 * then, with that day as the sheet's today (blank when there was none). Closing or soft-closing a
 * period fixes every member's cut for it as it stood at that moment (blank for a member who joined
 * since); that fixed figure is shown from then on, whatever its to-date, until the period is reopened.
 */
public final class PoolController {

    private PoolController() {
    }

    static final int NAME_MAX = 200;

    /** How many pools deep a chain of pools may be. */
    static final int DEPTH_MAX = 3;

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");

    /**
     * A member of a pool: the person (or, for a pool that is a member, null and the member pool's
     * id), the name, share (two decimals), whether they are retired, and their cut of the pot (two
     * decimals; blank when the pool is unbalanced or there is no pot, or the member is not current),
     * the membership's from- and to-date (null when not given), whether those dates include the
     * sheet's today, and its cut at the end of each period that has ended (see {@link PeriodCut}).
     */
    public record Member(Long personId, Long poolId, String name, String share, boolean retired, String cut,
            String from, String to, boolean current, List<PeriodCut> periodCuts) {

        Member(Long personId, Long poolId, String name, String share, boolean retired, String cut,
                String from, String to, boolean current) {
            this(personId, poolId, name, share, retired, cut, from, to, current, List.of());
        }

        /** The key of the member within its pool: the person's id, or the member pool's. */
        String key() {
            return personId != null ? "person:" + personId : "pool:" + poolId;
        }
    }

    /**
     * A member's cut as it stood at the end of a period whose to-date is on or before the sheet's
     * today: the period's name and the cut (two decimals; blank when there was none then).
     */
    public record PeriodCut(String period, String cut) {
    }

    /**
     * A pool, its members in the order they were added, its total share and whether it is balanced,
     * and whether it is a crew's (its members the crew's lead and members; none can be added to it,
     * and it joins no other pool). A crew's pool has the crew's id negated as its id.
     */
    public record Pool(long id, String name, List<Member> members, String totalShare, boolean balanced, boolean crew) {
    }

    /** Body of POST /api/sheets/{id}/pools. */
    public record PoolRequest(String name) {
    }

    /** Body of POST /api/sheets/{id}/pools/{poolId}/members. */
    public record MemberRequest(Long personId, Long poolId, String share, String from, String to) {
    }

    /** GET /api/sheets/{id}/pools — the sheet's pools in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(withHistory(c, sheet, pools(c, sheet)));
        }
    }

    /** POST /api/sheets/{id}/pools — add a pool; a blank name or one already used is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        PoolRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(PoolRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A pool needs a name");
        }
        if (name.length() > NAME_MAX) {
            throw new BadRequestResponse("A pool name is at most " + NAME_MAX + " characters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM pool WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("There is already a pool named " + name);
                    }
                }
            }
            if (nameTaken(c, "crew", sheet, name)) {
                c.rollback();
                throw new ConflictResponse("There is already a crew named " + name);
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool (sheet_id, name) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            Audit.commitAndRecord(c, Audit.entry("POOL_ADDED", sheet, user, "name=" + name));
            ctx.status(201).json(new Pool(id, name, List.of(), format(0), false, false));
        }
    }

    /** POST /api/sheets/{id}/pools/{poolId}/members — add a person to a pool with a share. */
    public static void addMember(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long poolId;
        try {
            poolId = Long.parseLong(ctx.pathParam("poolId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such pool");
        }
        MemberRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(MemberRequest.class);
        if (body == null || (body.personId() == null) == (body.poolId() == null)) {
            throw new BadRequestResponse("Choose a person or a pool to add to the pool");
        }
        String text = body.share() == null ? "" : body.share().strip();
        if (!SHARE.matcher(text).matches()) {
            throw new BadRequestResponse("A share is a percent with at most two decimals");
        }
        int share = parse(text);
        if (share <= 0 || share > 10000) {
            throw new BadRequestResponse("A share is more than 0.00 and at most 100.00");
        }
        LocalDate from = date(body.from(), "from-date");
        LocalDate to = date(body.to(), "to-date");
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("A to-date is not before the from-date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            String pool;
            try (PreparedStatement ps = c.prepareStatement("SELECT name FROM pool WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, poolId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such pool");
                    }
                    pool = rs.getString(1);
                }
            }
            String member;
            if (body.personId() != null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, body.personId());
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            throw new NotFoundResponse("No such person");
                        }
                        member = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM pool_member WHERE pool_id = ? AND person_id = ?")) {
                    ps.setLong(1, poolId);
                    ps.setLong(2, body.personId());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            c.rollback();
                            throw new ConflictResponse(member + " is already in pool " + pool);
                        }
                    }
                }
            } else {
                long child = body.poolId();
                try (PreparedStatement ps = c.prepareStatement("SELECT name FROM pool WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, child);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            throw new NotFoundResponse("No such pool");
                        }
                        member = rs.getString(1);
                    }
                }
                Map<Long, Long> parents = parents(c, sheet);
                if (parents.containsKey(child)) {
                    c.rollback();
                    throw new ConflictResponse("Pool " + member + " is already a member of a pool");
                }
                int above = 0;
                for (Long p = poolId; p != null; p = parents.get(p)) {
                    if (p == child) {
                        c.rollback();
                        throw new ConflictResponse("Pool " + pool + " would contain itself");
                    }
                    if (++above > DEPTH_MAX) {
                        break;
                    }
                }
                if (above + height(parents, child) > DEPTH_MAX) {
                    c.rollback();
                    throw new ConflictResponse("A chain of pools is at most " + DEPTH_MAX + " deep");
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, poolId);
                ps.setObject(3, body.personId());
                ps.setObject(4, body.poolId());
                ps.setInt(5, share);
                ps.setObject(6, from);
                ps.setObject(7, to);
                ps.executeUpdate();
            }
            Pool result = pools(c, sheet).stream().filter(p -> p.id() == poolId).findFirst().orElseThrow();
            Audit.commitAndRecord(c, Audit.entry("POOL_MEMBER_ADDED", sheet, user,
                    "pool=" + pool + " name=" + member + " share=" + format(share)
                    + (from == null ? "" : " from=" + from) + (to == null ? "" : " to=" + to)));
            ctx.status(201).json(result);
        }
    }

    /** The sheet's pools with their members, as this connection holds them. */
    static List<Pool> pools(Connection c, String sheet) throws SQLException {
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<Member>> members = new LinkedHashMap<>();
        Map<Long, Integer> totals = new LinkedHashMap<>();
        LocalDate today = SheetController.today(c, sheet);
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.put(rs.getLong(1), rs.getString(2));
                    members.put(rs.getLong(1), new ArrayList<>());
                    totals.put(rs.getLong(1), 0);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.person_id, m.member_pool_id, COALESCE(p.name, q.name), m.share, "
                        + "COALESCE(p.retired_from IS NOT NULL, FALSE), m.from_date, m.to_date "
                        + "FROM pool_member m LEFT JOIN person p ON p.id = m.person_id "
                        + "LEFT JOIN pool q ON q.id = m.member_pool_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long pool = rs.getLong(1);
                    if (!members.containsKey(pool)) {
                        continue;
                    }
                    Long personId = rs.getObject(2, Long.class);
                    Long memberPool = rs.getObject(3, Long.class);
                    int share = rs.getInt(5);
                    boolean retired = rs.getBoolean(6);
                    LocalDate from = rs.getObject(7, LocalDate.class);
                    LocalDate to = rs.getObject(8, LocalDate.class);
                    boolean current = (from == null || !today.isBefore(from)) && (to == null || !today.isAfter(to));
                    members.get(pool).add(new Member(personId, memberPool, rs.getString(4), format(share), retired, "",
                            from == null ? null : from.toString(), to == null ? null : to.toString(), current));
                    if (current) {
                        totals.merge(pool, share, Integer::sum);
                    }
                }
            }
        }
        // Each crew is also a pool: its lead and members at equal shares of 100.00, the remainder on the lead.
        Set<Long> crewPools = new HashSet<>();
        Map<Long, Boolean> retiredPeople = retired(c, sheet);
        for (CrewController.Crew crew : CrewController.crews(c, sheet)) {
            long id = -crew.id();
            crewPools.add(id);
            names.put(id, crew.name());
            List<Long> people = new ArrayList<>();
            List<String> who = new ArrayList<>();
            if (crew.leadId() != null) {
                people.add(crew.leadId());
                who.add(crew.lead());
            }
            for (CrewController.Member m : crew.members()) {
                people.add(m.personId());
                who.add(m.name());
            }
            // a crew whose lead has left: the remainder on its first member; with no one, no shares
            int each = people.isEmpty() ? 0 : 10000 / people.size();
            int lead = people.isEmpty() ? 0 : 10000 - each * (people.size() - 1);
            List<Member> list = new ArrayList<>();
            for (int i = 0; i < people.size(); i++) {
                list.add(new Member(people.get(i), null, who.get(i), format(i == 0 ? lead : each),
                        retiredPeople.getOrDefault(people.get(i), false), "", null, null, true));
            }
            members.put(id, list);
            totals.put(id, people.isEmpty() ? 0 : 10000);
        }
        // Each pool's pot: the sheet's for a pool that is a member of none, else its cut in the pool
        // above; worked out from the top down.
        Map<Long, Long> parents = new LinkedHashMap<>();
        members.forEach((pool, list) -> list.stream().filter(m -> m.poolId() != null)
                .forEach(m -> parents.put(m.poolId(), pool)));
        BigDecimal sheetPot = SettingsController.pot(c, sheet);
        Map<Long, List<Holds.Hold>> holds = Holds.bySheet(c, sheet);
        Set<Long> held = new HashSet<>();
        holds.forEach((person, list) -> {
            if (Holds.covers(list, today)) {
                held.add(person);
            }
        });
        Map<Long, BigDecimal> pots = new LinkedHashMap<>();
        Map<Long, List<Member>> cut = new LinkedHashMap<>();
        List<Long> todo = new ArrayList<>();
        for (Long id : names.keySet()) {
            if (!parents.containsKey(id)) {
                todo.add(id);
                pots.put(id, sheetPot);
            }
        }
        for (int i = 0; i < todo.size(); i++) {
            long id = todo.get(i);
            BigDecimal pot = pots.get(id);
            List<Member> list = members.get(id);
            if (totals.get(id) == 10000 && pot != null) {
                list = withCuts(list, pot, held);
            }
            cut.put(id, list);
            for (Member m : list) {
                if (m.poolId() != null && names.containsKey(m.poolId()) && !cut.containsKey(m.poolId())
                        && !todo.contains(m.poolId())) {
                    pots.put(m.poolId(), m.cut().isEmpty() ? null : new BigDecimal(m.cut()));
                    todo.add(m.poolId());
                }
            }
        }
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<Long, String> e : names.entrySet()) {
            int total = totals.get(e.getKey());
            List<Member> list = cut.getOrDefault(e.getKey(), members.get(e.getKey()));
            out.add(new Pool(e.getKey(), e.getValue(), list, format(total), total == 10000,
                    crewPools.contains(e.getKey())));
        }
        return out;
    }

    /**
     * The pools with each member's cut as it stood at the end of every period whose to-date is on or
     * before the sheet's today: the sheet as it stood at the end of that day (see {@link History}),
     * that day as its today, rebuilt in a savepoint that is rolled back. Blank when there was none.
     */
    static List<Pool> withHistory(Connection c, String sheet, List<Pool> pools) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        List<String> periods = new ArrayList<>();
        List<LocalDate> ends = new ArrayList<>();
        List<Map<String, String>> fixed = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, to_date, pool_cuts FROM period WHERE sheet_id = ? "
                        + "AND (to_date <= ? OR pool_cuts IS NOT NULL) ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            ps.setObject(2, today);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(rs.getString(1));
                    ends.add(rs.getObject(2, LocalDate.class));
                    String frozen = rs.getString(3);
                    fixed.add(frozen == null ? null : parseCuts(frozen));
                }
            }
        }
        if (periods.isEmpty()) {
            return pools;
        }
        // for each period, each pool's id and member key to the member's cut then
        List<Map<String, String>> then = new ArrayList<>();
        boolean autoCommit = c.getAutoCommit();
        boolean rebuild = fixed.contains(null);
        if (autoCommit && rebuild) {
            c.setAutoCommit(false);
        }
        try {
            // the rebuild rewrites the sheet's rows: take the sheet first, as every change does, so it
            // cannot deadlock with a change running at the same time
            if (autoCommit && rebuild) {
                Rollup.lockSheet(c, sheet);
            }
            for (int p = 0; p < ends.size(); p++) {
                if (fixed.get(p) != null) {
                    then.add(fixed.get(p));
                    continue;
                }
                LocalDate end = ends.get(p);
                Map<String, String> cuts = new HashMap<>();
                Savepoint savepoint = c.setSavepoint();
                try {
                    History.restore(c, sheet, end);
                    for (Pool pool : pools(c, sheet)) {
                        for (Member m : pool.members()) {
                            cuts.put(pool.id() + "|" + m.key(), m.cut() == null ? "" : m.cut());
                        }
                    }
                } finally {
                    c.rollback(savepoint);
                }
                then.add(cuts);
            }
        } finally {
            if (autoCommit && rebuild) {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
        List<Pool> out = new ArrayList<>();
        for (Pool pool : pools) {
            List<Member> members = new ArrayList<>();
            for (Member m : pool.members()) {
                List<PeriodCut> history = new ArrayList<>();
                for (int i = 0; i < periods.size(); i++) {
                    history.add(new PeriodCut(periods.get(i), then.get(i).getOrDefault(pool.id() + "|" + m.key(), "")));
                }
                members.add(new Member(m.personId(), m.poolId(), m.name(), m.share(), m.retired(), m.cut(), m.from(),
                        m.to(), m.current(), List.copyOf(history)));
            }
            out.add(new Pool(pool.id(), pool.name(), members, pool.totalShare(), pool.balanced(), pool.crew()));
        }
        return out;
    }

    /**
     * Every pool member's cut on the sheet as it is now, as a period stores it when it is closed or
     * soft-closed: one {@code <pool id>|<member key>=<cut>} entry per member, separated by ';'.
     */
    static String frozenCuts(Connection c, String sheet) throws SQLException {
        StringBuilder out = new StringBuilder();
        for (Pool pool : pools(c, sheet)) {
            for (Member m : pool.members()) {
                if (!out.isEmpty()) {
                    out.append(';');
                }
                out.append(pool.id()).append('|').append(m.key()).append('=').append(m.cut() == null ? "" : m.cut());
            }
        }
        return out.toString();
    }

    /** The cuts {@link #frozenCuts} stored, each pool's id and member key to the member's cut. */
    private static Map<String, String> parseCuts(String text) {
        Map<String, String> out = new HashMap<>();
        for (String entry : text.split(";")) {
            int eq = entry.lastIndexOf('=');
            if (eq > 0) {
                out.put(entry.substring(0, eq), entry.substring(eq + 1));
            }
        }
        return out;
    }

    /** Each of the sheet's people to whether they are retired (a retirement date set, whatever the date). */
    private static Map<Long, Boolean> retired(Connection c, String sheet) throws SQLException {
        Map<Long, Boolean> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, retired_from IS NOT NULL FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getBoolean(2));
                }
            }
        }
        return out;
    }

    /** Whether a pool or a crew (the table named) on the sheet already has the name, compared without regard to case. */
    static boolean nameTaken(Connection c, String table, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM " + table + " WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Each pool that is a member of another, to the pool it is a member of. */
    private static Map<Long, Long> parents(Connection c, String sheet) throws SQLException {
        Map<Long, Long> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT member_pool_id, pool_id FROM pool_member WHERE sheet_id = ? AND member_pool_id IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** How many pools deep the chain below a pool goes, counting the pool itself. */
    private static int height(Map<Long, Long> parents, long pool) {
        int most = 0;
        for (Map.Entry<Long, Long> e : parents.entrySet()) {
            if (e.getValue() == pool && e.getKey() != pool) {
                most = Math.max(most, height(parents, e.getKey()));
            }
        }
        return 1 + most;
    }

    /**
     * The members of a balanced pool with their cuts of the pot, the remainder to the smallest non-zero cut.
     * A retired member, or a person with a hold in force on the sheet's today ({@code held}), has no
     * cut (0.00); the pot is spread over the other members in proportion to their shares. A pool
     * whose every current member is retired has no cuts (blank).
     */
    private static List<Member> withCuts(List<Member> members, BigDecimal pot, Set<Long> held) {
        List<BigDecimal> cuts = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        int smallest = -1;
        int lastWithCut = -1;
        int cutShares = 0;
        boolean allRetired = true;
        for (Member m : members) {
            if (m.current() && hasCut(m, held)) {
                cutShares += parse(m.share());
            }
            if (m.current() && !m.retired()) {
                allRetired = false;
            }
        }
        if (allRetired) {
            return members;
        }
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            if (!m.current()) {
                cuts.add(null);
                continue;
            }
            int share = parse(m.share());
            boolean hasCut = hasCut(m, held);
            BigDecimal cut = !hasCut ? BigDecimal.ZERO.setScale(2)
                    : pot.multiply(BigDecimal.valueOf(share)).divide(BigDecimal.valueOf(cutShares), 2,
                            RoundingMode.HALF_EVEN);
            if (hasCut) {
                lastWithCut = i;
                if (cut.signum() > 0 && (smallest < 0 || cut.compareTo(cuts.get(smallest)) <= 0)) {
                    smallest = i;
                }
            }
            cuts.add(cut);
            sum = sum.add(cut);
        }
        int target = smallest >= 0 ? smallest : lastWithCut;
        if (target >= 0) {
            cuts.set(target, cuts.get(target).add(pot.subtract(sum)).setScale(2));
        }
        List<Member> out = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            BigDecimal cut = cuts.get(i);
            out.add(new Member(m.personId(), m.poolId(), m.name(), m.share(), m.retired(),
                    cut == null ? "" : cut.toPlainString(), m.from(), m.to(), m.current()));
        }
        return out;
    }

    /** Whether a member has a cut: not retired, and not a person with a hold in force today. */
    private static boolean hasCut(Member m, Set<Long> held) {
        return !m.retired() && (m.personId() == null || !held.contains(m.personId()));
    }

    /** A date typed as YYYY-MM-DD, or null when blank; anything else is refused. */
    private static LocalDate date(String text, String what) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.strip());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A " + what + " is a date (YYYY-MM-DD)");
        }
    }

    /** Hundredths of a percent from a share typed as digits with at most two decimals. */
    private static int parse(String text) {
        int dot = text.indexOf('.');
        String whole = dot < 0 ? text : text.substring(0, dot);
        String frac = dot < 0 ? "" : text.substring(dot + 1);
        frac = (frac + "00").substring(0, 2);
        return Integer.parseInt(whole) * 100 + Integer.parseInt(frac);
    }

    /** A share in hundredths of a percent, as two decimals. */
    static String format(int hundredths) {
        return String.format("%d.%02d", hundredths / 100, hundredths % 100);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
