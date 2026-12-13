package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The pools of a sheet: a name (trimmed, at most once per sheet) and members, each a person of the
 * sheet with a share percent (more than 0.00, at most 100.00, two decimals). A person is at most once
 * in a pool and may be in several. A pool's total share counts a retired member's share (a member with
 * a retirement date set, whatever the date) as 0.00; the pool is balanced when the total is exactly 100.00.
 */
public final class PoolController {

    private PoolController() {
    }

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    /**
     * GET /api/sheets/{id}/pools — the sheet's pools in the order they were added, each with its
     * members in the order they were added: [{name, totalShare, balanced, members: [{personId, name, share, retired}]}].
     */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Map<Long, Map<String, Object>> pools = new LinkedHashMap<>();
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM pool WHERE sheet_id = ? ORDER BY id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", rs.getString(2));
                        m.put("members", new ArrayList<Map<String, Object>>());
                        pools.put(rs.getLong(1), m);
                        totals.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT m.pool_id, m.person_id, p.name, m.share, p.retired_from FROM pool_member m "
                            + "JOIN person p ON p.id = m.person_id WHERE m.sheet_id = ? ORDER BY m.id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long pool = rs.getLong(1);
                        Map<String, Object> p = pools.get(pool);
                        if (p == null) {
                            continue;
                        }
                        BigDecimal share = rs.getBigDecimal(4).setScale(2);
                        boolean retired = rs.getDate(5) != null;
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("personId", rs.getLong(2));
                        m.put("name", rs.getString(3));
                        m.put("share", share.toPlainString());
                        m.put("retired", retired);
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> members = (List<Map<String, Object>>) p.get("members");
                        members.add(m);
                        if (!retired) {
                            totals.put(pool, totals.get(pool).add(share));
                        }
                    }
                }
            }
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<Long, Map<String, Object>> e : pools.entrySet()) {
            BigDecimal total = totals.get(e.getKey());
            Map<String, Object> m = e.getValue();
            m.put("totalShare", total.toPlainString());
            m.put("balanced", total.compareTo(HUNDRED) == 0);
            list.add(m);
        }
        ctx.json(list);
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
        m.put("totalShare", "0.00");
        m.put("balanced", false);
        m.put("members", List.of());
        ctx.json(m);
    }

    /**
     * POST /api/sheets/{id}/pools/members {pool, personId, share} — adds a person to a pool with a share;
     * a person already in the pool, or a share that is not more than 0.00 and at most 100.00 with up
     * to two decimals, is refused.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String poolName = text(body.get("pool"));
        long personId;
        try {
            personId = Long.parseLong(text(body.get("personId")));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("Choose a person");
        }
        String shareText = text(body.get("share"));
        if (!SHARE.matcher(shareText).matches()) {
            throw new BadRequestResponse("The share must be a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(shareText).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("The share must be more than 0.00 and at most 100.00");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            Long pool = poolId(c, sheet, poolName);
            if (pool == null) {
                throw new BadRequestResponse("No such pool");
            }
            String personName;
            try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("No such person");
                    }
                    personName = rs.getString(1);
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
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, pool);
                ps.setLong(3, personId);
                ps.setBigDecimal(4, share);
                ps.executeUpdate();
            }
            Audit.change("POOL_MEMBER_ADDED", sheet, user, "pool=" + poolName, "name=" + personName,
                    "share=" + share.toPlainString());
            c.commit();
        }
        ctx.status(204);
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

    private static Long poolId(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pool WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
