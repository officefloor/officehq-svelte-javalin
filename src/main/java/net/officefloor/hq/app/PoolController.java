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
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's pools. A pool has a unique name and members: people of the sheet, each with a share
 * percent. A pool's total share leaves out a member whose dates do not include the sheet's today, and counts a retired member's share (one with a retirement date set,
 * whatever the date) as given; the pool is balanced when the total is exactly 100.00.
 * <p>
 * A member may instead be another pool of the sheet, with a share like a person's. A pool is a member of at
 * most one pool, never contains itself through any chain, and a chain of pools is at most three deep.
 * <p>
 * A membership may carry a from-date and a to-date (each optional; a to-date before the from-date is refused).
 * A member whose dates do not include the sheet's today is left out of the pool's total share and has no cut.
 */
public final class PoolController {

    private static final Pattern SHARE = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final int MAX_DEPTH = 3;
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private PoolController() {
    }

    record AddPool(String sheet, String user, String name) {
    }

    record AddMember(String sheet, String user, String pool, Long personId, String memberPool, String share, String from,
            String to) {
    }

    /**
     * A member of a pool: the person (personId, pool null) or the member pool (pool, personId null), their
     * name, share (two decimals), whether they are retired (a pool never is), and the membership's from- and
     * to-dates (YYYY-MM-DD, null when not given).
     */
    record Member(Long personId, String pool, String name, String share, boolean retired, String from, String to) {
    }

    /**
     * A pool with its members (in the order they were added), its total share, whether it is balanced and
     * whether it is a crew's pool (its members are the crew's lead and members, not added to it as a pool).
     */
    record Pool(String name, List<Member> members, String totalShare, boolean balanced, boolean crew) {
    }

    /** GET /api/sheets/{sheet}/pools -> [Pool], in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(of(c, sheet));
        }
    }

    /** POST /api/pools {sheet, user, name} -> Pool; a blank name (400) or one already used (409) is refused. */
    public static void add(Context ctx) throws SQLException {
        AddPool body = ctx.bodyAsClass(AddPool.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A pool name cannot be blank");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // locks the sheet's row, so two adds of one name cannot both insert
                if (exists(c, sheet, name)) {
                    throw new ConflictResponse("A pool of that name is already on the sheet");
                }
                if (CrewController.exists(c, sheet, name)) {
                    throw new ConflictResponse("A crew of that name is already on the sheet");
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
            }
        }
        ctx.json(new Pool(name, List.of(), "0.00", false, false));
    }

    /**
     * POST /api/pool-members {sheet, user, pool, personId | memberPool, share} -> Pool; a bad share (400), a
     * person or pool not on the sheet (404), a person already in the pool, a pool already a member of a pool,
     * a pool that would contain itself or a chain of pools more than three deep (409) is refused.
     */
    public static void addMember(Context ctx) throws SQLException {
        AddMember body = ctx.bodyAsClass(AddMember.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String pool = trimmed(body.pool());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String memberPool = trimmed(body.memberPool());
        if ((body.personId() == null) == memberPool.isEmpty()) {
            throw new BadRequestResponse("Choose a person or a pool");
        }
        String raw = trimmed(body.share());
        if (!SHARE.matcher(raw).matches()) {
            throw new BadRequestResponse("A share is a percent with at most two decimals");
        }
        BigDecimal share = new BigDecimal(raw).setScale(2, RoundingMode.UNNECESSARY);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("A share is more than 0.00 and at most 100.00");
        }
        LocalDate from = date(body.from(), "from-date");
        LocalDate to = date(body.to(), "to-date");
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("A to-date cannot be before the from-date");
        }
        SheetController.today(sheet); // the sheet must exist
        Pool result;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, sheet); // locks the sheet's row
                if (!exists(c, sheet, pool)) {
                    throw new NotFoundResponse(CrewController.exists(c, sheet, pool)
                            ? "A crew's members are its lead and members" : "No such pool");
                }
                String member = body.personId() != null ? addPerson(c, sheet, pool, body.personId(), share, from, to)
                        : addPool(c, sheet, pool, memberPool, share, from, to);
                Audit.record("POOL_MEMBER_ADDED sheet=" + sheet + " by=" + user + " pool=" + pool + " name=" + member
                        + " share=" + share.toPlainString() + (from != null ? " from=" + from : "")
                        + (to != null ? " to=" + to : ""));
                rollup.audit(c, sheet, user); // a member's cut moves the cap their due-total is held to
                c.commit();
                result = of(c, sheet).stream().filter(p -> p.name().equals(pool)).findFirst().orElseThrow();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(result);
    }

    /** Add a person to the pool; returns their name. */
    private static String addPerson(Connection c, String sheet, String pool, long personId, BigDecimal share,
            LocalDate from, LocalDate to)
            throws SQLException {
        String person;
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person on the sheet");
                }
                person = rs.getString(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM pool_member WHERE sheet_id = ? AND pool = ? AND person_id = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, pool);
            ps.setLong(3, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("That person is already in the pool");
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO pool_member (sheet_id, pool, person_id, share, from_date, to_date) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, pool);
            ps.setLong(3, personId);
            ps.setBigDecimal(4, share);
            ps.setObject(5, from);
            ps.setObject(6, to);
            ps.executeUpdate();
        }
        return person;
    }

    /** Add the pool {@code member} to the pool; returns its name. */
    private static String addPool(Connection c, String sheet, String pool, String member, BigDecimal share,
            LocalDate from, LocalDate to)
            throws SQLException {
        if (!exists(c, sheet, member) && !CrewController.exists(c, sheet, member)) {
            throw new NotFoundResponse("No such pool");
        }
        if (member.equals(pool)) {
            throw new ConflictResponse("A pool cannot contain itself");
        }
        Map<String, String> parent = new LinkedHashMap<>(); // member pool -> the pool it is in
        Map<String, List<String>> children = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool, member_pool FROM pool_member WHERE sheet_id = ? AND member_pool IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    parent.put(rs.getString(2), rs.getString(1));
                    children.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }
            }
        }
        if (parent.containsKey(member)) {
            throw new ConflictResponse("That pool is already a member of a pool");
        }
        // the pool must not be inside the member, at any depth
        int above = 1;
        for (String p = pool; parent.containsKey(p); p = parent.get(p)) {
            if (parent.get(p).equals(member)) {
                throw new ConflictResponse("A pool cannot contain itself");
            }
            above++;
        }
        if (above + height(children, member) > MAX_DEPTH) {
            throw new ConflictResponse("A chain of pools is at most " + MAX_DEPTH + " deep");
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO pool_member (sheet_id, pool, member_pool, share, from_date, to_date) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, pool);
            ps.setString(3, member);
            ps.setBigDecimal(4, share);
            ps.setObject(5, from);
            ps.setObject(6, to);
            ps.executeUpdate();
        }
        return member;
    }

    /** How many levels of pools a pool heads: 1 for a pool with no pool members. */
    private static int height(Map<String, List<String>> children, String pool) {
        int h = 0;
        for (String child : children.getOrDefault(pool, List.of())) {
            h = Math.max(h, height(children, child));
        }
        return h + 1;
    }

    /** The sheet's pools with their members, in the order they were added. */
    static List<Pool> of(Connection c, String sheet) throws SQLException {
        Map<String, List<Member>> members = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM pool WHERE sheet_id = ? ORDER BY added_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    members.put(rs.getString(1), new ArrayList<>());
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool, m.person_id, m.member_pool, p.name, m.share, p.retired_from, m.from_date, m.to_date FROM pool_member m "
                        + "LEFT JOIN person p ON p.id = m.person_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.added_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getString(1));
                    if (list != null) {
                        long personId = rs.getLong(2);
                        boolean isPerson = !rs.wasNull();
                        String memberPool = rs.getString(3);
                        list.add(new Member(isPerson ? personId : null, memberPool, isPerson ? rs.getString(4) : memberPool,
                                rs.getBigDecimal(5).setScale(2).toPlainString(), isPerson && rs.getDate(6) != null,
                                text(rs.getObject(7, LocalDate.class)), text(rs.getObject(8, LocalDate.class))));
                    }
                }
            }
        }
        String today = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    today = rs.getObject(1, LocalDate.class).toString();
                }
            }
        }
        List<Pool> pools = new ArrayList<>();
        for (Map.Entry<String, List<Member>> e : members.entrySet()) {
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (Member m : e.getValue()) {
                if (inForce(m, today)) {
                    total = total.add(new BigDecimal(m.share()));
                }
            }
            pools.add(new Pool(e.getKey(), e.getValue(), total.toPlainString(), total.compareTo(HUNDRED) == 0, false));
        }
        pools.addAll(crewPools(c, sheet));
        return pools;
    }

    /**
     * Each crew of the sheet as a pool, after the pools, in the order the crews were added: its lead and then its
     * members (in the order added) at equal shares of 100.00, each rounded half to even to two decimals, the
     * remainder going to the lead. A crew's pool is always balanced; a retired member counts as given.
     */
    private static List<Pool> crewPools(Connection c, String sheet) throws SQLException {
        Map<Long, Boolean> retired = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, retired_from FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    retired.put(rs.getLong(1), rs.getDate(2) != null);
                }
            }
        }
        List<Pool> out = new ArrayList<>();
        for (CrewController.Crew k : CrewController.of(c, sheet)) {
            List<Member> people = new ArrayList<>();
            if (k.leadId() != null) { // a crew whose lead has left the sheet has none
                people.add(new Member(k.leadId(), null, k.lead(), null, retired.getOrDefault(k.leadId(), false), null, null));
            }
            for (CrewController.Member m : k.members()) {
                people.add(new Member(m.personId(), null, m.name(), null, retired.getOrDefault(m.personId(), false), null,
                        null));
            }
            int n = people.size();
            if (n == 0) {
                out.add(new Pool(k.name(), List.of(), BigDecimal.ZERO.setScale(2).toPlainString(), false, true));
                continue;
            }
            long each = BigDecimal.valueOf(10000).divide(BigDecimal.valueOf(n), 0, RoundingMode.HALF_EVEN).longValue();
            long first = 10000 - each * (n - 1);
            List<Member> members = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Member m = people.get(i);
                String share = BigDecimal.valueOf(i == 0 ? first : each, 2).toPlainString();
                members.add(new Member(m.personId(), null, m.name(), share, m.retired(), null, null));
            }
            out.add(new Pool(k.name(), members, HUNDRED.toPlainString(), true, true));
        }
        return out;
    }

    static boolean exists(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pool WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Whether a membership's dates include {@code today}: no from-date or one on or before it, and likewise. */
    static boolean inForce(Member m, String today) {
        return today == null || ((m.from() == null || m.from().compareTo(today) <= 0)
                && (m.to() == null || m.to().compareTo(today) >= 0));
    }

    private static String text(LocalDate d) {
        return d == null ? null : d.toString();
    }

    /** A date field: null when blank; one not YYYY-MM-DD is refused (400). */
    private static LocalDate date(String raw, String what) {
        String t = trimmed(raw);
        if (t.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A " + what + " is a date YYYY-MM-DD");
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
