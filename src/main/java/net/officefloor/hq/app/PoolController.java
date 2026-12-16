package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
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
 * The sheet's pools. A pool has a unique name and members: people of the sheet, each with a share
 * percent (more than 0.00, at most 100.00, two decimals). A person is in a pool at most once and may
 * be in several pools. A pool is balanced when its members' shares total exactly 100.00, a retired
 * member's share counting as 0.00.
 */
public final class PoolController {

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private PoolController() {
    }

    /** POST /api/sheets/{id}/pools — body {@code {"name"}}; a blank or repeated name is refused. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        PoolRequest body = ctx.bodyAsClass(PoolRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter the pool's name.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool (sheet_id, name, by_user) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, by);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse("There is already a pool named " + name + ".");
                }
                throw e;
            }
            Audit.change("POOL_ADDED", sheet, by, "name=" + name);
            ctx.json(list(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/pools/{poolId}/members — body {@code {"personId", "share"}}. */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        long poolId = Long.parseLong(ctx.pathParam("poolId"));
        MemberRequest body = ctx.bodyAsClass(MemberRequest.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose the person to add.");
        }
        BigDecimal share = share(body.share());
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            String pool = name(c, "SELECT name FROM pool WHERE id = ? AND sheet_id = ?", poolId, sheet, "pool");
            String person = name(c, "SELECT name FROM person WHERE id = ? AND sheet_id = ?", body.personId(), sheet, "person");
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, share, by_user) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, poolId);
                ps.setLong(3, body.personId());
                ps.setBigDecimal(4, share);
                ps.setString(5, by);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse(person + " is already in the pool " + pool + ".");
                }
                throw e;
            }
            Audit.change("POOL_MEMBER_ADDED", sheet, by,
                    "pool=" + pool + " name=" + person + " share=" + share.toPlainString());
            ctx.json(list(c, sheet));
        }
    }

    /** GET /api/sheets/{id}/pools — the sheet's pools, in the order they were added. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            ctx.json(list(c, sheet));
        }
    }

    /** A share percent: two decimals at most, more than 0.00 and at most 100.00. */
    private static BigDecimal share(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (!text.matches("\\d{1,3}(\\.\\d{1,2})?")) {
            throw new BadRequestResponse("Enter the share as a percent with up to two decimals.");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("The share must be more than 0.00 and at most 100.00.");
        }
        return share;
    }

    private static String name(Connection c, String sql, long id, String sheet, String what) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such " + what + " on this sheet.");
                }
                return rs.getString(1);
            }
        }
    }

    static List<Pool> list(Connection c, String sheet) throws SQLException {
        Map<Long, Pool> pools = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pools.put(rs.getLong(1), new Pool(rs.getLong(1), rs.getString(2), new ArrayList<>()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.person_id, p.name, m.share FROM pool_member m JOIN person p ON p.id = m.person_id"
                        + " WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Pool pool = pools.get(rs.getLong(1));
                    if (pool != null) {
                        pool.members().add(new Member(rs.getLong(2), rs.getString(3),
                                rs.getBigDecimal(4).setScale(2).toPlainString()));
                    }
                }
            }
        }
        return new ArrayList<>(pools.values());
    }

    public record PoolRequest(String name) {
    }

    public record MemberRequest(Long personId, String share) {
    }

    public record Pool(long id, String name, List<Member> members) {
    }

    public record Member(long personId, String name, String share) {
    }
}
