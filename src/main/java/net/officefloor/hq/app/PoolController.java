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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's pools. A pool has a unique name and members: people of the sheet, each with a share
 * percent. A pool's total share counts a retired member's share as 0.00; it is balanced when the
 * total is exactly 100.00. With a pot set, each member of a balanced pool has a cut: the pot times
 * their share over 100, rounded half to even to two decimals (0.00 when retired); the remainder,
 * the pot less the cuts summed, goes to the member with the largest share (the earliest added on
 * a tie), so the cuts total the pot. An unbalanced pool, or no pot, has no cuts.
 */
public final class PoolController {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private PoolController() {
    }

    /** The request body of a new pool. */
    public record PoolBody(String name) {
    }

    /** The request body of a new member. */
    public record MemberBody(Long personId, String share) {
    }

    /**
     * A pool's member: the person, their share (two decimals), whether they are retired and their
     * cut of the pot (two decimals; null when the pool has no cuts).
     */
    public record Member(long personId, String name, String share, boolean retired, String cut) {
    }

    /** A pool, with its members in the order they were added, and the sheet's pot (null for none). */
    public record Pool(long id, String name, List<Member> members, String totalShare, boolean balanced, String pot) {
    }

    /** GET /api/sheets/{id}/pools — the sheet's pools, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(pools(c, sheet));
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
            ctx.json(pools(c, sheet));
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
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("choose a person");
        }
        String text = body.share() == null ? "" : body.share().trim();
        if (!SHARE.matcher(text).matches()) {
            throw new BadRequestResponse("the share must be a percent with at most two decimals");
        }
        BigDecimal share = new BigDecimal(text).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("the share must be more than 0.00 and at most 100.00");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                Pool pool = pools(c, sheet).stream().filter(p -> p.id() == poolId).findFirst()
                        .orElseThrow(() -> new NotFoundResponse("no such pool"));
                String person;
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
                if (pool.members().stream().anyMatch(m -> m.personId() == body.personId())) {
                    throw new ConflictResponse(person + " is already in " + pool.name());
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO pool_member (sheet_id, pool_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, poolId);
                    ps.setLong(3, body.personId());
                    ps.setBigDecimal(4, share);
                    ps.executeUpdate();
                }
                Audit.record("POOL_MEMBER_ADDED sheet=" + sheet + " by=" + user + " pool=" + pool.name()
                        + " name=" + person + " share=" + share.toPlainString());
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(pools(c, sheet));
        }
    }

    /** The sheet's pools, in the order they were added, each with its members and total. */
    static List<Pool> pools(Connection c, String sheet) throws SQLException {
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<Member>> members = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM pool WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.put(rs.getLong(1), rs.getString(2));
                    members.put(rs.getLong(1), new ArrayList<>());
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.pool_id, m.person_id, p.name, m.share, p.retired_from FROM pool_member m "
                        + "JOIN person p ON p.id = m.person_id WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getLong(1));
                    if (list != null) {
                        list.add(new Member(rs.getLong(2), rs.getString(3),
                                rs.getBigDecimal(4).setScale(2).toPlainString(), rs.getDate(5) != null, null));
                    }
                }
            }
        }
        BigDecimal pot = SettingsController.pot(c, sheet);
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<Long, String> e : names.entrySet()) {
            List<Member> list = members.get(e.getKey());
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            for (Member m : list) {
                if (!m.retired()) {
                    total = total.add(new BigDecimal(m.share()));
                }
            }
            boolean balanced = total.compareTo(HUNDRED) == 0;
            if (balanced && pot != null) {
                list = cuts(list, pot);
            }
            out.add(new Pool(e.getKey(), e.getValue(), list, total.toPlainString(), balanced,
                    pot == null ? null : pot.toPlainString()));
        }
        return out;
    }

    /** The members with their cuts of the pot (see the class comment); the pool is balanced. */
    private static List<Member> cuts(List<Member> members, BigDecimal pot) {
        List<BigDecimal> cuts = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        int largest = -1;
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            BigDecimal share = new BigDecimal(m.share());
            BigDecimal cut = m.retired() ? BigDecimal.ZERO.setScale(2)
                    : pot.multiply(share).divide(HUNDRED, 2, RoundingMode.HALF_EVEN);
            cuts.add(cut);
            sum = sum.add(cut);
            if (!m.retired() && (largest < 0 || share.compareTo(new BigDecimal(members.get(largest).share())) > 0)) {
                largest = i;
            }
        }
        if (largest >= 0) {
            cuts.set(largest, cuts.get(largest).add(pot.subtract(sum)));
        }
        List<Member> out = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            out.add(new Member(m.personId(), m.name(), m.share(), m.retired(), cuts.get(i).toPlainString()));
        }
        return out;
    }
}
