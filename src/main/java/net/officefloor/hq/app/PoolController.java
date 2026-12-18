package net.officefloor.hq.app;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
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
import java.util.regex.Pattern;

/**
 * The sheet's pools. A pool is added from a form by its name, stored without surrounding spaces
 * (POOL_ADDED name=<name>); a blank name is refused (400), a name already used on the sheet (409).
 * A member, a person of the sheet with a share percent (up to two decimals, more than 0.00 and at
 * most 100.00), is added from the pool's row (POOL_MEMBER_ADDED pool=<pool> name=<person>
 * share=<share>); a bad share is refused (400), a person already in the pool (409). A person can be
 * in several pools. A member may instead be another pool of the sheet ({@code memberPoolId}; audited by
 * its name): a pool is a member of at most one pool (409), cannot contain itself through any chain, and a
 * chain of pools is at most three deep (each refused with 409). The pool's total share, whether it is
 * balanced and each member's cut are worked out by the screen: a pool that is a member of none shares
 * out the sheet's pot ({@link SettingsController#pot}); a pool that is a member of another shares out its
 * cut in the pool above. A membership may carry a from-date and a to-date (inclusive; either optional, a
 * to-date before the from-date refused with 422; audited at the end as from=<date> and to=<date> when
 * given): a member whose dates do not include the screen's day is left out of the pool entirely. A crew
 * is a pool too, shown by the screen after the pools under its name (its lead and members at equal shares);
 * a pool cannot take a crew's name, nor a crew a pool's (409).
 */
public final class PoolController {

    private static final Pattern SHARE = Pattern.compile("\\d{1,3}(\\.\\d{1,2})?");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    /** The most pools a chain of pools holds, the top one included. */
    private static final int MAX_DEPTH = 3;

    private PoolController() {
    }

    /** A member: a person ({@code personId}) or a pool ({@code poolId}), the other null. */
    record Member(Long personId, Long poolId, String name, String share, String from, String to) {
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

    /**
     * The pools as they stood at the end of a period, or at the moment it was closed: the sheet's pools
     * and crews, its pot ("" for none), its retired people and the people with a hold in force on
     * {@code day} — the period's to-date, or the sheet's today when it was closed — the day the cuts
     * are worked out on.
     */
    record Stood(String period, String to, String day, List<Pool> pools, List<CrewController.Crew> crews, String pot,
            List<Long> retired, List<Long> held) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * GET /api/sheets/{id}/pools/history — by from-date, every period that is closed (or soft-closed)
     * and every other period whose to-date is on or before the sheet's today (the as-of date while one is
     * shown). A closed period shows the pools as they stood at the moment it was closed (fixed then,
     * see {@link #fixed}); any other the pools as they stood at the end of the period, read by rewinding
     * the sheet to the to-date ({@link AsOfView#rewind}) in a transaction then rolled back, so the to-date
     * stands in for the sheet's today and nothing changes.
     */
    public static void history(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        record Ended(String name, LocalDate to, String fixed) {
        }
        List<Ended> ended = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet)) {
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, to_date, CASE WHEN closed THEN pools_fixed END FROM period WHERE sheet_id = ? "
                            + "AND (to_date <= ? OR (closed AND pools_fixed IS NOT NULL)) ORDER BY from_date, id")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(today));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ended.add(new Ended(rs.getString(1), rs.getDate(2).toLocalDate(), rs.getString(3)));
                    }
                }
            }
        }
        List<Stood> out = new ArrayList<>();
        for (Ended e : ended) {
            if (e.fixed() != null) {
                try {
                    out.add(JSON.readValue(e.fixed(), Stood.class));
                } catch (JsonProcessingException ex) {
                    throw new SQLException("a period's fixed pools could not be read", ex);
                }
                continue;
            }
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    AsOfView.rewind(c, sheet, e.to());
                    out.add(stood(c, sheet, e.name(), e.to(), e.to()));
                } finally {
                    c.rollback();
                    c.setAutoCommit(true);
                }
            }
        }
        ctx.json(out);
    }

    /** The pools as they stand now on the connection, worked out on {@code day}, for the period. */
    private static Stood stood(Connection c, String sheet, String period, LocalDate to, LocalDate day) throws SQLException {
        BigDecimal pot = SettingsController.pot(c, sheet);
        return new Stood(period, to.toString(), day.toString(), pools(c, sheet), CrewController.crews(c, sheet),
                pot == null ? "" : ClaimController.money(pot),
                ids(c, "SELECT id FROM person WHERE sheet_id = ? AND retired_from IS NOT NULL ORDER BY id", sheet, null),
                ids(c, "SELECT DISTINCT h.person_id FROM person_hold h JOIN person p ON p.id = h.person_id "
                        + "WHERE p.sheet_id = ? AND h.from_date <= ? AND (h.to_date IS NULL OR ? <= h.to_date) "
                        + "ORDER BY h.person_id", sheet, day));
    }

    /**
     * The pools as they stand at this moment (the sheet's today as the day), as JSON, for a period being
     * closed (within its transaction): stored on the period, they fix every member's cut for it.
     */
    static String fixed(Connection c, String sheet, String period, LocalDate to) throws SQLException {
        try {
            return JSON.writeValueAsString(stood(c, sheet, period, to, SheetController.today(c, sheet)));
        } catch (JsonProcessingException e) {
            throw new SQLException("the pools could not be fixed", e);
        }
    }

    /** The ids a query on the sheet (and, when given, a day bound twice) returns. */
    private static List<Long> ids(Connection c, String sql, String sheet, LocalDate day) throws SQLException {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            if (day != null) {
                ps.setDate(2, java.sql.Date.valueOf(day));
                ps.setDate(3, java.sql.Date.valueOf(day));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getLong(1));
                }
            }
        }
        return out;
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
            if (PoolController.named(c, "crew", sheet, name)) {
                throw new ConflictResponse("there is already a crew of that name");
            }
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

    /**
     * POST /api/sheets/{id}/pools/{poolId}/members {personId, share} or {memberPoolId, share} — add a
     * member (a person or another pool) to the pool.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long poolId = ctx.pathParamAsClass("poolId", Long.class).get();
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        Long personId = null;
        Long memberPoolId = null;
        try {
            if (!text(body.get("memberPoolId")).isEmpty()) {
                memberPoolId = Long.parseLong(text(body.get("memberPoolId")));
            } else {
                personId = Long.parseLong(text(body.get("personId")));
            }
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("choose a person or a pool");
        }
        String shareText = text(body.get("share"));
        if (!SHARE.matcher(shareText).matches()) {
            throw new BadRequestResponse("a share is a percent with up to two decimals");
        }
        BigDecimal share = new BigDecimal(shareText).setScale(2);
        if (share.signum() <= 0 || share.compareTo(HUNDRED) > 0) {
            throw new BadRequestResponse("a share is more than 0.00 and at most 100.00");
        }
        LocalDate from = optionalDate(body.get("from"), "from");
        LocalDate to = optionalDate(body.get("to"), "to");
        if (from != null && to != null && to.isBefore(from)) {
            throw new HttpResponseException(422, "the to-date is before the from-date");
        }
        Long person = personId;
        Long child = memberPoolId;
        Member added = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            String pool = poolName(c, sheet, poolId);
            String name;
            if (child != null) {
                name = poolName(c, sheet, child);
                checkNesting(c, sheet, poolId, child);
            } else {
                name = PersonController.find(c, sheet, person).name();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO pool_member (sheet_id, pool_id, person_id, member_pool_id, share, from_date, to_date) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, poolId);
                ps.setObject(3, person);
                ps.setObject(4, child);
                ps.setBigDecimal(5, share);
                ps.setDate(6, from == null ? null : java.sql.Date.valueOf(from));
                ps.setDate(7, to == null ? null : java.sql.Date.valueOf(to));
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse(child != null
                                ? "that pool is already a member of a pool" : "that person is already in the pool");
                    }
                    throw e;
                }
            }
            List<String> fields = new ArrayList<>(List.of("pool=" + pool, "name=" + name, "share=" + share.toPlainString()));
            if (from != null) {
                fields.add("from=" + from);
            }
            if (to != null) {
                fields.add("to=" + to);
            }
            Audit.recordAndCommit(c, Audit.change("POOL_MEMBER_ADDED", sheet, user, fields.toArray(new String[0])));
            return new Member(person, child, name, share.toPlainString(), from == null ? null : from.toString(),
                    to == null ? null : to.toString());
        });
        ctx.status(201).json(added);
    }

    /**
     * Refuses (409) making {@code child} a member of {@code parent} when the child is already a member
     * of a pool, when the parent is the child or lies within it, or when the chain would be more than
     * {@link #MAX_DEPTH} pools deep.
     */
    private static void checkNesting(Connection c, String sheet, long parent, long child) throws SQLException {
        Map<Long, Long> above = new HashMap<>(); // pool -> the pool it is a member of
        Map<Long, List<Long>> below = new HashMap<>(); // pool -> its member pools
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool_id, member_pool_id FROM pool_member WHERE sheet_id = ? AND member_pool_id IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    above.put(rs.getLong(2), rs.getLong(1));
                    below.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        if (above.containsKey(child)) {
            throw new ConflictResponse("that pool is already a member of a pool");
        }
        int depthAbove = 0; // pools from the parent up to the top, the parent included
        for (Long p = parent; p != null; p = above.get(p)) {
            if (p == child) {
                throw new ConflictResponse("a pool cannot contain itself");
            }
            depthAbove++;
        }
        if (depthAbove + height(below, child) > MAX_DEPTH) {
            throw new ConflictResponse("a chain of pools is at most " + MAX_DEPTH + " deep");
        }
    }

    /** The pools in the deepest chain from {@code pool} down, the pool included. */
    private static int height(Map<Long, List<Long>> below, long pool) {
        int most = 0;
        for (long p : below.getOrDefault(pool, List.of())) {
            most = Math.max(most, height(below, p));
        }
        return most + 1;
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
                "SELECT m.pool_id, m.person_id, m.member_pool_id, COALESCE(p.name, q.name), m.share, m.from_date, m.to_date FROM pool_member m "
                        + "LEFT JOIN person p ON p.id = m.person_id LEFT JOIN pool q ON q.id = m.member_pool_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getLong(1));
                    if (list != null) {
                        list.add(new Member(rs.getObject(2, Long.class), rs.getObject(3, Long.class), rs.getString(4),
                                rs.getBigDecimal(5).setScale(2).toPlainString(),
                                rs.getDate(6) == null ? null : rs.getDate(6).toLocalDate().toString(),
                                rs.getDate(7) == null ? null : rs.getDate(7).toLocalDate().toString()));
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

    /** True when the sheet has a {@code table} (pool or crew) of that name. */
    static boolean named(Connection c, String table, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + table + " WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** A date from a request body; null when blank. Refused (400) when not a date. */
    private static LocalDate optionalDate(Object raw, String field) {
        String text = text(raw);
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(field + " must be a date (yyyy-mm-dd)");
        }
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
