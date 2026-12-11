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
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's pools: each a unique name and its members, a person at most once per pool, each with a
 * share percent (two decimals, more than 0.00 and at most 100.00). A person can be in several pools.
 * A pool's total share counts a retired member's share (retirement date set, whatever the date) as
 * 0.00; the pool is balanced when the total is exactly 100.00.
 *
 * <p>Each member of a balanced pool has a cut of the sheet's pot (see {@link SettingsController}): the
 * pot times their share divided by 100, rounded half to even to two decimals; a retired member's cut
 * is 0.00. The remainder (the pot minus the cuts added up) goes to the member, not retired, with the
 * largest share (the earliest added on a tie), so the cuts total exactly the pot. An unbalanced pool,
 * or a sheet without a pot, has no cuts (blank).
 */
public final class PoolController {

    private PoolController() {
    }

    static final int NAME_MAX = 200;

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");

    /**
     * A member of a pool: the person, their name, share (two decimals), whether they are retired,
     * and their cut of the pot (two decimals; blank when the pool is unbalanced or there is no pot).
     */
    public record Member(long personId, String name, String share, boolean retired, String cut) {
    }

    /** A pool, its members in the order they were added, its total share and whether it is balanced. */
    public record Pool(long id, String name, List<Member> members, String totalShare, boolean balanced) {
    }

    /** Body of POST /api/sheets/{id}/pools. */
    public record PoolRequest(String name) {
    }

    /** Body of POST /api/sheets/{id}/pools/{poolId}/members. */
    public record MemberRequest(Long personId, String share) {
    }

    /** GET /api/sheets/{id}/pools — the sheet's pools in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(pools(c, sheet));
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
            ctx.status(201).json(new Pool(id, name, List.of(), format(0), false));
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
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose a person to add to the pool");
        }
        String text = body.share() == null ? "" : body.share().strip();
        if (!SHARE.matcher(text).matches()) {
            throw new BadRequestResponse("A share is a percent with at most two decimals");
        }
        int share = parse(text);
        if (share <= 0 || share > 10000) {
            throw new BadRequestResponse("A share is more than 0.00 and at most 100.00");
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
            String person;
            try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, body.personId());
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such person");
                    }
                    person = rs.getString(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM pool_member WHERE pool_id = ? AND person_id = ?")) {
                ps.setLong(1, poolId);
                ps.setLong(2, body.personId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        c.rollback();
                        throw new ConflictResponse(person + " is already in pool " + pool);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, poolId);
                ps.setLong(3, body.personId());
                ps.setInt(4, share);
                ps.executeUpdate();
            }
            Pool result = pools(c, sheet).stream().filter(p -> p.id() == poolId).findFirst().orElseThrow();
            Audit.commitAndRecord(c, Audit.entry("POOL_MEMBER_ADDED", sheet, user,
                    "pool=" + pool + " name=" + person + " share=" + format(share)));
            ctx.status(201).json(result);
        }
    }

    /** The sheet's pools with their members, as this connection holds them. */
    static List<Pool> pools(Connection c, String sheet) throws SQLException {
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<Member>> members = new LinkedHashMap<>();
        Map<Long, Integer> totals = new LinkedHashMap<>();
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
                "SELECT m.pool_id, m.person_id, p.name, m.share, p.retired_from IS NOT NULL "
                        + "FROM pool_member m JOIN person p ON p.id = m.person_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long pool = rs.getLong(1);
                    if (!members.containsKey(pool)) {
                        continue;
                    }
                    int share = rs.getInt(4);
                    boolean retired = rs.getBoolean(5);
                    members.get(pool).add(new Member(rs.getLong(2), rs.getString(3), format(share), retired, ""));
                    if (!retired) {
                        totals.merge(pool, share, Integer::sum);
                    }
                }
            }
        }
        BigDecimal pot = SettingsController.pot(c, sheet);
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<Long, String> e : names.entrySet()) {
            int total = totals.get(e.getKey());
            boolean balanced = total == 10000;
            List<Member> list = members.get(e.getKey());
            if (balanced && pot != null) {
                list = withCuts(list, pot);
            }
            out.add(new Pool(e.getKey(), e.getValue(), list, format(total), balanced));
        }
        return out;
    }

    /** The members of a balanced pool with their cuts of the pot, the remainder to the largest share. */
    private static List<Member> withCuts(List<Member> members, BigDecimal pot) {
        List<BigDecimal> cuts = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        int largest = -1;
        int largestShare = -1;
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            int share = parse(m.share());
            BigDecimal cut = m.retired() ? BigDecimal.ZERO.setScale(2)
                    : pot.multiply(BigDecimal.valueOf(share, 2)).divide(BigDecimal.valueOf(100))
                            .setScale(2, RoundingMode.HALF_EVEN);
            if (!m.retired() && share > largestShare) {
                largest = i;
                largestShare = share;
            }
            cuts.add(cut);
            sum = sum.add(cut);
        }
        if (largest >= 0) {
            cuts.set(largest, cuts.get(largest).add(pot.subtract(sum)).setScale(2));
        }
        List<Member> out = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            out.add(new Member(m.personId(), m.name(), m.share(), m.retired(), cuts.get(i).toPlainString()));
        }
        return out;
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
