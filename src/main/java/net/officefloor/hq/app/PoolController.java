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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's pools: each a name (trimmed, not blank, unique on the sheet) with members, each a
 * person of the sheet with a share percent (at most two decimals, more than 0.00, at most 100.00).
 * A person is in a pool at most once, but may be in several. A pool's total share counts a retired
 * member's share (one with a retirement date set, whatever the date) as 0.00; it is balanced when the
 * total is exactly 100.00.
 */
public final class PoolController {

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private PoolController() {
    }

    record PoolInput(String name) {
    }

    record MemberInput(String pool, Long personId, String memberPool, String share) {
    }

    /** A member: a person (personId set, memberPool null) or another pool (memberPool set, personId null). */
    record Member(Long personId, String memberPool, String name, String share, boolean retired, long position) {
    }

    /** The deepest a chain of pools may be, counting the pool at its top. */
    private static final int MAX_DEPTH = 3;

    record Pool(String name, List<Member> members, String totalShare, boolean balanced) {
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
        String poolName = in.pool().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!exists(c, sheet, poolName)) {
                    throw new NotFoundResponse("no such pool");
                }
                String name;
                if (in.personId() != null) {
                    name = addPerson(c, sheet, poolName, in.personId(), share);
                } else {
                    addPool(c, sheet, poolName, memberPool, share);
                    name = memberPool;
                }
                Audit.record("POOL_MEMBER_ADDED sheet=" + sheet + " by=" + user + " pool=" + poolName
                        + " name=" + name + " share=" + ClaimController.money(share));
            }
            ctx.json(pool(c, sheet, poolName));
        }
    }

    private static final String NEXT_POSITION = "(SELECT COUNT(*) FROM pool_member WHERE sheet_id = ? AND pool_name = ?)"
            + " + (SELECT COUNT(*) FROM pool_pool WHERE sheet_id = ? AND pool_name = ?)";

    private static String addPerson(Connection c, String sheet, String poolName, long personId, BigDecimal share)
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
                "INSERT INTO pool_member (sheet_id, pool_name, person_id, share, position) VALUES (?, ?, ?, ?, "
                        + NEXT_POSITION + ")")) {
            ps.setString(1, sheet);
            ps.setString(2, poolName);
            ps.setLong(3, personId);
            ps.setBigDecimal(4, share);
            ps.setString(5, sheet);
            ps.setString(6, poolName);
            ps.setString(7, sheet);
            ps.setString(8, poolName);
            ps.executeUpdate();
        }
        return person;
    }

    private static void addPool(Connection c, String sheet, String poolName, String memberPool, BigDecimal share)
            throws SQLException {
        if (!exists(c, sheet, memberPool)) {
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
                "INSERT INTO pool_pool (sheet_id, pool_name, member_pool, share, position) VALUES (?, ?, ?, ?, "
                        + NEXT_POSITION + ")")) {
            ps.setString(1, sheet);
            ps.setString(2, poolName);
            ps.setString(3, memberPool);
            ps.setBigDecimal(4, share);
            ps.setString(5, sheet);
            ps.setString(6, poolName);
            ps.setString(7, sheet);
            ps.setString(8, poolName);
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

    private static boolean exists(Connection c, String sheet, String name) throws SQLException {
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

    /** The sheet's pools now, in the order added, each with its members in the order added. */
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
                "SELECT m.pool_name, m.person_id, p.name, m.share, p.retired_from, m.position FROM pool_member m "
                        + "JOIN person p ON p.id = m.person_id WHERE m.sheet_id = ? ORDER BY m.position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getString(1));
                    if (list != null) {
                        list.add(new Member(rs.getLong(2), null, rs.getString(3),
                                ClaimController.money(rs.getBigDecimal(4)), rs.getDate(5) != null, rs.getLong(6)));
                    }
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool_name, member_pool, share, position FROM pool_pool WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getString(1));
                    if (list != null) {
                        list.add(new Member(null, rs.getString(2), rs.getString(2),
                                ClaimController.money(rs.getBigDecimal(3)), false, rs.getLong(4)));
                    }
                }
            }
        }
        for (List<Member> list : members.values()) {
            list.sort(java.util.Comparator.comparingLong(Member::position));
        }
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<String, List<Member>> e : members.entrySet()) {
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (Member m : e.getValue()) {
                if (!m.retired()) {
                    total = total.add(new BigDecimal(m.share()));
                }
            }
            out.add(new Pool(e.getKey(), e.getValue(), ClaimController.money(total), total.compareTo(HUNDRED) == 0));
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
