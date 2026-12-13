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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's pools: each has a name and members, a person or another pool with a share percent.
 * A pool is balanced when its shares total exactly 100.00; a retired member's share counts as 0.00.
 * A pool is a member of at most one pool, never contains itself through any chain, and a chain of
 * pools is at most three deep.
 */
public final class Pools {

    private Pools() {
    }

    public record PoolForm(String name) {
    }

    /** A member to add: a person (personId) or another pool (pool, its name), with a share. */
    public record MemberForm(Long personId, String pool, String share) {
    }

    /**
     * A member: a person (personId, pool null) or another pool (pool, its name; personId null),
     * its name, share, and whether it is retired (a person with any date set; a pool never is).
     */
    public record Member(Long personId, String pool, String name, String share, boolean retired) {
    }

    /** How deep a chain of pools may be: a pool, a pool in it, and a pool in that. */
    static final int MAX_DEPTH = 3;

    public record Pool(String name, List<Member> members, String totalShare, boolean balanced) {
    }

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(of(c, sheet));
        }
    }

    /** Add a pool (trimmed); a blank name (400) or one already used (409) is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PoolForm form = ctx.bodyAsClass(PoolForm.class);
        String name = form == null || form.name() == null ? "" : form.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A pool name cannot be blank");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (exists(c, sheet, name)) {
                throw new ConflictResponse("A pool with that name already exists");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool (sheet_id, name) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.executeUpdate();
            }
            Audit.change("POOL_ADDED", sheet, user, "name=" + name);
            ctx.json(of(c, sheet));
        });
    }

    /**
     * Add a member to a pool: a bad share (400), a person already in the pool (409), or a pool
     * that is itself, already a member of a pool, would make a cycle, or would make a chain of
     * pools more than three deep (409) is refused.
     */
    public static void addMember(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        String pool = ctx.pathParam("name");
        MemberForm form = ctx.bodyAsClass(MemberForm.class);
        String memberPool = form == null || form.pool() == null ? "" : form.pool().trim();
        if (form == null || (form.personId() == null) == memberPool.isEmpty()) {
            throw new BadRequestResponse("Choose a person or a pool");
        }
        String text = form.share() == null ? "" : form.share().trim();
        if (!text.matches("\\d{1,3}(\\.\\d{1,2})?")) {
            throw new BadRequestResponse("A share is a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("A share is more than 0.00 and at most 100.00");
        }
        if (!memberPool.isEmpty()) {
            addPoolMember(ctx, user, sheet, pool, memberPool, share);
            return;
        }
        long personId = form.personId();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!exists(c, sheet, pool)) {
                throw new NotFoundResponse("No such pool");
            }
            String personName = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE sheet_id = ? AND id = ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        personName = rs.getString(1);
                    }
                }
            }
            if (personName == null) {
                throw new NotFoundResponse("No such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM pool_member WHERE sheet_id = ? AND pool_name = ? AND person_id = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, pool);
                ps.setLong(3, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("The person is already in the pool");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_name, person_id, share) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, pool);
                ps.setLong(3, personId);
                ps.setBigDecimal(4, share);
                ps.executeUpdate();
            }
            Audit.change("POOL_MEMBER_ADDED", sheet, user,
                    "pool=" + pool, "name=" + personName, "share=" + share.toPlainString());
            ctx.json(of(c, sheet));
        });
    }

    private static void addPoolMember(Context ctx, String user, String sheet, String pool, String member,
            BigDecimal share) throws SQLException {
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!exists(c, sheet, pool) || !exists(c, sheet, member)) {
                throw new NotFoundResponse("No such pool");
            }
            if (member.equals(pool)) {
                throw new ConflictResponse("A pool cannot be a member of itself");
            }
            Map<String, String> parent = new HashMap<>();
            Map<String, List<String>> children = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT pool_name, member_pool FROM pool_member WHERE sheet_id = ? AND member_pool IS NOT NULL")) {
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
            // the pool's level: 1 for a pool in none, one more for each pool above it
            int level = 1;
            for (String at = pool; parent.containsKey(at); at = parent.get(at)) {
                if (parent.get(at).equals(member)) {
                    throw new ConflictResponse("A pool cannot contain itself through a chain of pools");
                }
                level++;
            }
            if (level + height(member, children) > MAX_DEPTH) {
                throw new ConflictResponse("A chain of pools is at most " + MAX_DEPTH + " deep");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_name, member_pool, share) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, pool);
                ps.setString(3, member);
                ps.setBigDecimal(4, share);
                ps.executeUpdate();
            }
            Audit.change("POOL_MEMBER_ADDED", sheet, user,
                    "pool=" + pool, "name=" + member, "share=" + share.toPlainString());
            ctx.json(of(c, sheet));
        });
    }

    /** How many pools deep a pool's chain goes: 1 for a pool with no pool members. */
    private static int height(String pool, Map<String, List<String>> children) {
        int deepest = 0;
        for (String child : children.getOrDefault(pool, List.of())) {
            deepest = Math.max(deepest, height(child, children));
        }
        return deepest + 1;
    }

    private static boolean exists(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM pool WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's pools in the order they were added, each with its members in the order added. */
    static List<Pool> of(Connection c, String sheet) throws SQLException {
        Map<String, List<Member>> members = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM pool WHERE sheet_id = ? ORDER BY seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    members.put(rs.getString(1), new ArrayList<>());
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_name, m.person_id, p.name, m.share, p.retired_from, m.member_pool FROM pool_member m"
                        + " LEFT JOIN person p ON p.id = m.person_id WHERE m.sheet_id = ? ORDER BY m.seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getString(1));
                    if (list != null) {
                        String memberPool = rs.getString(6);
                        String share = rs.getBigDecimal(4).setScale(2).toPlainString();
                        if (memberPool != null) {
                            list.add(new Member(null, memberPool, memberPool, share, false));
                        } else {
                            list.add(new Member(rs.getLong(2), null, rs.getString(3), share, rs.getDate(5) != null));
                        }
                    }
                }
            }
        }
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<String, List<Member>> e : members.entrySet()) {
            BigDecimal total = new BigDecimal("0.00");
            for (Member m : e.getValue()) {
                if (!m.retired()) {
                    total = total.add(new BigDecimal(m.share()));
                }
            }
            out.add(new Pool(e.getKey(), e.getValue(), total.toPlainString(), total.compareTo(HUNDRED) == 0));
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
