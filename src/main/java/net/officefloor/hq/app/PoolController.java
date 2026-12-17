package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's pools. A pool has a unique name and members: people of the sheet, each with a share
 * percent (more than 0.00, at most 100.00, two decimals). A person is in a pool at most once and may
 * be in several pools. A member may instead be another pool of the sheet (see {@link #addMember}).
 * A pool is balanced when its members' shares total exactly 100.00, a retired
 * member's share counting as given. A membership may carry a from-date and a to-date (optional,
 * inclusive); a member whose dates do not include the sheet's today is left out entirely.
 * A crew is also a pool under its name (worked out where the pools are shown), so a pool cannot
 * take a crew's name.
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
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet does not exist
            if (CrewController.named(c, sheet, name)) {
                throw new BadRequestResponse("There is already a crew named " + name + ".");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool (sheet_id, name, by_user, added_on) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setString(3, by);
                ps.setObject(4, today);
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

    /** Whether the sheet has a pool with the name. */
    static boolean named(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pool WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The deepest a chain of pools may be, counting each pool in it. */
    private static final int MAX_DEPTH = 3;

    /**
     * POST /api/sheets/{id}/pools/{poolId}/members — body {@code {"personId", "share"}} for a person,
     * or {@code {"poolId", "share"}} for another pool of the sheet. A pool is a member of at most one
     * pool, cannot contain itself through any chain, and a chain of pools is at most three deep.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        long poolId = Long.parseLong(ctx.pathParam("poolId"));
        MemberRequest body = ctx.bodyAsClass(MemberRequest.class);
        if (body == null || (body.personId() == null) == (body.poolId() == null)) {
            throw new BadRequestResponse("Choose the person or pool to add.");
        }
        BigDecimal share = share(body.share());
        LocalDate from = date(body.from(), "Enter the membership's from-date as YYYY-MM-DD.");
        LocalDate to = date(body.to(), "Enter the membership's to-date as YYYY-MM-DD.");
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("The to-date cannot be before the from-date.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet);
            String pool = name(c, "SELECT name FROM pool WHERE id = ? AND sheet_id = ?", poolId, sheet, "pool");
            String member;
            if (body.personId() != null) {
                member = name(c, "SELECT name FROM person WHERE id = ? AND sheet_id = ?", body.personId(), sheet, "person");
            } else {
                member = name(c, "SELECT name FROM pool WHERE id = ? AND sheet_id = ?", body.poolId(), sheet, "pool");
                checkNesting(c, sheet, poolId, pool, body.poolId(), member);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, by_user, from_date, to_date, added_on)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, poolId);
                ps.setObject(3, body.personId());
                ps.setObject(4, body.poolId());
                ps.setBigDecimal(5, share);
                ps.setString(6, by);
                ps.setObject(7, from);
                ps.setObject(8, to);
                ps.setObject(9, today);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse(body.personId() != null
                            ? member + " is already in the pool " + pool + "."
                            : "The pool " + member + " is already a member of a pool.");
                }
                throw e;
            }
            Audit.change("POOL_MEMBER_ADDED", sheet, by,
                    "pool=" + pool + " name=" + member + " share=" + share.toPlainString()
                            + (from == null ? "" : " from=" + from)
                            + (to == null ? "" : " to=" + to));
            ctx.json(list(c, sheet));
        }
    }

    /** Refuses making pool {@code memberId} a member of pool {@code poolId}, when it may not be. */
    private static void checkNesting(Connection c, String sheet, long poolId, String pool, long memberId, String member)
            throws SQLException {
        Map<Long, Long> parent = new HashMap<>(); // member pool -> the pool it is a member of
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT member_pool_id, pool_id FROM pool_member WHERE sheet_id = ? AND member_pool_id IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    parent.put(rs.getLong(1), rs.getLong(2));
                }
            }
        }
        if (memberId == poolId) {
            throw new BadRequestResponse("A pool cannot be a member of itself.");
        }
        if (parent.containsKey(memberId)) {
            throw new BadRequestResponse("The pool " + member + " is already a member of a pool.");
        }
        // The pools above the target, the target included.
        int above = 0;
        for (Long p = poolId; p != null; p = parent.get(p)) {
            if (p == memberId) {
                throw new BadRequestResponse("The pool " + pool + " is within " + member + ": a pool cannot contain itself.");
            }
            above++;
        }
        int depth = above + height(parent, memberId);
        if (depth > MAX_DEPTH) {
            throw new BadRequestResponse("A chain of pools is at most " + MAX_DEPTH + " deep.");
        }
    }

    /** How many pools deep the chain below {@code pool} goes, the pool itself counting one. */
    private static int height(Map<Long, Long> parent, long pool) {
        int most = 1;
        for (Map.Entry<Long, Long> e : parent.entrySet()) {
            if (e.getValue() == pool) {
                most = Math.max(most, 1 + height(parent, e.getKey()));
            }
        }
        return most;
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

    /** An optional date (YYYY-MM-DD); null when blank. */
    private static LocalDate date(String raw, String message) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(message);
        }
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
                "SELECT id, name, added_on FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pools.put(rs.getLong(1), new Pool(rs.getLong(1), rs.getString(2), new ArrayList<>(), text(rs.getDate(3))));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.person_id, m.member_pool_id, COALESCE(p.name, q.name), m.share, m.from_date, m.to_date, m.added_on FROM pool_member m"
                        + " LEFT JOIN person p ON p.id = m.person_id LEFT JOIN pool q ON q.id = m.member_pool_id"
                        + " WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Pool pool = pools.get(rs.getLong(1));
                    if (pool != null) {
                        pool.members().add(new Member(rs.getObject(2, Long.class), rs.getObject(3, Long.class),
                                rs.getString(4), rs.getBigDecimal(5).setScale(2).toPlainString(),
                                text(rs.getDate(6)), text(rs.getDate(7)), text(rs.getDate(8))));
                    }
                }
            }
        }
        return new ArrayList<>(pools.values());
    }

    private static String text(java.sql.Date date) {
        return date == null ? null : date.toLocalDate().toString();
    }

    public record PoolRequest(String name) {
    }

    public record MemberRequest(Long personId, Long poolId, String share, String from, String to) {
    }

    /** A pool; {@code addedOn} is the sheet's today it was added on (null when not recorded). */
    public record Pool(long id, String name, List<Member> members, String addedOn) {
    }

    /** A member: a person ({@code personId}) or another pool ({@code poolId}), the other null; its
     *  from- and to-date (inclusive) are null when not given; {@code addedOn} is the sheet's today it
     *  was added on (null when not recorded). */
    public record Member(Long personId, Long poolId, String name, String share, String from, String to, String addedOn) {
    }
}
