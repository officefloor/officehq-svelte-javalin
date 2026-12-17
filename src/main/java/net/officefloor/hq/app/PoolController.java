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
import java.util.regex.Pattern;

/**
 * The sheet's pools. A pool is added from a form by its name, stored without surrounding spaces
 * (POOL_ADDED name=<name>); a blank name is refused (400), a name already used on the sheet (409).
 * A member, a person of the sheet with a share percent (up to two decimals, more than 0.00 and at
 * most 100.00), is added from the pool's row (POOL_MEMBER_ADDED pool=<pool> name=<person>
 * share=<share>); a bad share is refused (400), a person already in the pool (409). A person can be
 * in several pools. The pool's total share, whether it is balanced and each member's cut of the sheet's
 * pot ({@link SettingsController#pot}) are worked out by the screen.
 */
public final class PoolController {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private PoolController() {
    }

    record Member(long personId, String name, String share) {
    }

    record Pool(long id, String name, List<Member> members) {
    }

    /** GET /api/sheets/{id}/pools — the sheet's pools in the order added, each with its members in the order added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(pools(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/pools {name} — add a pool. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("a pool needs a name");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("a pool name is at most 200 characters");
        }
        Pool added = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool (sheet_id, name) VALUES (?, ?)", new String[] {"ID"})) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse("there is already a pool of that name");
                    }
                    throw e;
                }
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.recordAndCommit(c, Audit.change("POOL_ADDED", sheet, user, "name=" + name));
            return new Pool(id, name, List.of());
        });
        ctx.status(201).json(added);
    }

    /** POST /api/sheets/{id}/pools/{poolId}/members {personId, share} — add a member to the pool. */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long poolId = ctx.pathParamAsClass("poolId", Long.class).get();
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        long personId;
        try {
            personId = Long.parseLong(text(body.get("personId")));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("choose a person");
        }
        String shareText = text(body.get("share"));
        if (!SHARE.matcher(shareText).matches()) {
            throw new BadRequestResponse("a share is a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(shareText).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("a share is more than 0.00 and at most 100.00");
        }
        Member added = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            String pool = poolName(c, sheet, poolId);
            PersonController.Person person = PersonController.find(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, share) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, poolId);
                ps.setLong(3, personId);
                ps.setBigDecimal(4, share);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse("that person is already in the pool");
                    }
                    throw e;
                }
            }
            Audit.recordAndCommit(c, Audit.change("POOL_MEMBER_ADDED", sheet, user,
                    "pool=" + pool, "name=" + person.name(), "share=" + share.toPlainString()));
            return new Member(personId, person.name(), share.toPlainString());
        });
        ctx.status(201).json(added);
    }

    private static String poolName(Connection c, String sheet, long poolId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM pool WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, poolId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such pool on this sheet");
                }
                return rs.getString(1);
            }
        }
    }

    /** The sheet's pools in the order added, each with its members in the order added. */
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
                "SELECT m.pool_id, m.person_id, p.name, m.share FROM pool_member m JOIN person p ON p.id = m.person_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getLong(1));
                    if (list != null) {
                        list.add(new Member(rs.getLong(2), rs.getString(3), rs.getBigDecimal(4).setScale(2).toPlainString()));
                    }
                }
            }
        }
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<Long, String> e : names.entrySet()) {
            out.add(new Pool(e.getKey(), e.getValue(), members.get(e.getKey())));
        }
        return out;
    }

    private static String text(Object raw) {
        return raw == null ? "" : raw.toString().strip();
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
