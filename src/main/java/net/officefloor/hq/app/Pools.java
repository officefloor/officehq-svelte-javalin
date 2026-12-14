package net.officefloor.hq.app;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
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
 * The sheet's pools: each has a name and members, a person or another pool with a share percent.
 * A pool is balanced when its shares total exactly 100.00; a retired member's share counts as given
 * (their cut is spread over the other members).
 * A pool is a member of at most one pool, never contains itself through any chain, and a chain of
 * pools is at most three deep.
 * Each crew is also a pool under its name, after the pools added: its lead and members are its
 * members, in that order, at equal shares (100.00 split as a person's patrons' shares are, the
 * remainder on the lead). Its members follow the crew; a crew's pool may be a member of a pool.
 * A pool cannot take a crew's name.
 */
public final class Pools {

    private Pools() {
    }

    public record PoolForm(String name) {
    }

    /** A member to add: a person (personId) or another pool (pool, its name), with a share. */
    public record MemberForm(Long personId, String pool, String share, String from, String to) {
    }

    /**
     * A member: a person (personId, pool null) or another pool (pool, its name; personId null),
     * its name, share, whether it is retired (a person with any date set; a pool never is), and
     * the membership's from- and to-dates (null when not set): a member whose dates do not
     * include the sheet's today is left out of the pool entirely.
     */
    public record Member(Long personId, String pool, String name, String share, boolean retired,
            String from, String to) {
    }

    /** How deep a chain of pools may be: a pool, a pool in it, and a pool in that. */
    static final int MAX_DEPTH = 3;

    /** A pool; crew is true for a crew's pool, whose members follow the crew. */
    public record Pool(String name, List<Member> members, String totalShare, boolean balanced, boolean crew) {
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

    /** A person as the cuts need them at a past day: whether retired then, and their holds then. */
    public record PersonThen(long id, String retiredFrom, List<PersonHolds.Hold> holds) {
    }

    /**
     * The pools as they stood at the end of a period whose to-date is on or before the sheet's
     * today: the pools, the people, and the pot as they were then, with the to-date as today.
     */
    public record PeriodPools(String period, String today, String pot, List<Pool> pools, List<PersonThen> people) {
    }

    /**
     * For every period whose to-date is on or before the sheet's today, or which is closed or
     * soft-closed (in from-date order), the pools, people and pot its cuts are worked out from: for
     * a closed or soft-closed period, as they stood at the moment it was closed (its cuts fixed
     * then, with the sheet's today then as today); for an open one, as they stood at the end of its
     * to-date.
     */
    public static void history(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        record Ended(String name, String to, String frozen) {
        }
        List<Ended> periods = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            LocalDate today = SheetController.today(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, to_date, CASE WHEN closed THEN pool_cuts END FROM period WHERE sheet_id = ?"
                            + " AND (to_date <= ? OR (closed AND pool_cuts IS NOT NULL)) ORDER BY from_date, id")) {
                ps.setString(1, sheet);
                ps.setObject(2, today);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        periods.add(new Ended(rs.getString(1), rs.getDate(2).toLocalDate().toString(),
                                rs.getString(3)));
                    }
                }
            }
        }
        List<PeriodPools> out = new ArrayList<>();
        for (Ended period : periods) {
            if (period.frozen() != null) {
                PeriodPools fixed;
                try {
                    fixed = JSON.readValue(period.frozen(), PeriodPools.class);
                } catch (JsonProcessingException e) {
                    throw new IllegalStateException(e);
                }
                out.add(new PeriodPools(period.name(), fixed.today(), fixed.pot(), fixed.pools(), fixed.people()));
                continue;
            }
            LocalDate to = LocalDate.parse(period.to());
            out.add(AsOf.readAsOf(sheet, to, () -> {
                try (Connection c = Database.dataSource().getConnection()) {
                    return basis(c, sheet, period.name(), period.to());
                }
            }));
        }
        ctx.json(out);
    }

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** The pools, the people and the pot as they stand in the connection, with the day given as today. */
    private static PeriodPools basis(Connection c, String sheet, String period, String today) throws SQLException {
        BigDecimal pot = SettingsController.pot(c, sheet);
        Map<Long, List<PersonHolds.Hold>> holds = PersonHolds.bySheet(c, sheet);
        List<PersonThen> people = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, retired_from FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date r = rs.getDate(2);
                    people.add(new PersonThen(rs.getLong(1), r == null ? null : r.toLocalDate().toString(),
                            holds.getOrDefault(rs.getLong(1), List.of())));
                }
            }
        }
        return new PeriodPools(period, today, pot == null ? "" : pot.toPlainString(), of(c, sheet), people);
    }

    /**
     * What every pool member's cut is worked out from at this moment (the pools, the people, the pot
     * and the sheet's today), as JSON: what a period's close fixes its cuts as.
     */
    static String frozenCuts(Connection c, String sheet, String period) throws SQLException {
        try {
            return JSON.writeValueAsString(basis(c, sheet, period, SheetController.today(c, sheet).toString()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Each person's cut total as the screen shows it now, by person id: their cuts added up over
     * every pool showing cuts (the pot, or a pool's cut in the pool above, spread over its members).
     */
    static Map<Long, BigDecimal> personCuts(Connection c, String sheet) throws SQLException {
        PeriodPools basis = basis(c, sheet, null, SheetController.today(c, sheet).toString());
        Map<String, Pool> parent = new HashMap<>();
        for (Pool p : basis.pools()) {
            for (Member m : p.members()) {
                if (m.pool() != null) {
                    parent.put(m.pool(), p);
                }
            }
        }
        Map<String, Map<String, Long>> resolved = new HashMap<>();
        for (Pool p : basis.pools()) {
            resolve(basis, p, parent, resolved, new java.util.HashSet<>());
        }
        Map<Long, BigDecimal> out = new HashMap<>();
        for (Pool p : basis.pools()) {
            Map<String, Long> cuts = resolved.get(p.name());
            if (cuts == null) {
                continue;
            }
            for (Member m : p.members()) {
                if (m.personId() == null) {
                    continue;
                }
                out.merge(m.personId(), BigDecimal.valueOf(cuts.getOrDefault(key(m), 0L), 2), BigDecimal::add);
            }
        }
        return out;
    }

    private static Map<String, Long> resolve(PeriodPools basis, Pool pool, Map<String, Pool> parent,
            Map<String, Map<String, Long>> out, java.util.Set<String> seen) {
        if (out.containsKey(pool.name())) {
            return out.get(pool.name());
        }
        if (!seen.add(pool.name())) {
            return null;
        }
        Pool above = parent.get(pool.name());
        Long pot;
        if (above != null) {
            Map<String, Long> aboveCuts = resolve(basis, above, parent, out, seen);
            pot = aboveCuts == null ? null : aboveCuts.get("pool-" + pool.name());
        } else {
            pot = basis.pot().isBlank() ? null : cents(basis.pot());
        }
        Map<String, Long> result = pot == null ? null : cuts(basis, pool, pot);
        out.put(pool.name(), result);
        return result;
    }

    private static String key(Member m) {
        return m.pool() != null ? "pool-" + m.pool() : String.valueOf(m.personId());
    }

    private static long cents(String amount) {
        return new BigDecimal(amount.trim()).movePointRight(2).setScale(0, java.math.RoundingMode.HALF_EVEN)
                .longValueExact();
    }

    private static boolean inForce(Member m, String today) {
        return (m.from() == null || m.from().compareTo(today) <= 0) && (m.to() == null || today.compareTo(m.to()) <= 0);
    }

    private static boolean retiredIn(PeriodPools basis, Member m) {
        if (m.pool() != null) {
            return false;
        }
        for (PersonThen p : basis.people()) {
            if (p.id() == m.personId()) {
                return p.retiredFrom() != null;
            }
        }
        return m.retired();
    }

    private static boolean heldOn(PeriodPools basis, Member m) {
        if (m.pool() != null) {
            return false;
        }
        String today = basis.today();
        for (PersonThen p : basis.people()) {
            if (p.id() == m.personId()) {
                for (PersonHolds.Hold h : p.holds()) {
                    if (h.from().compareTo(today) <= 0 && (h.to() == null || today.compareTo(h.to()) <= 0)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** A pool's cuts by member key in cents, or null when it shows none (unbalanced, or every member retired). */
    private static Map<String, Long> cuts(PeriodPools basis, Pool pool, long pot) {
        List<Member> members = new ArrayList<>();
        long total = 0;
        for (Member m : pool.members()) {
            if (inForce(m, basis.today())) {
                members.add(m);
                total += cents(m.share());
            }
        }
        if (total != 10000 || members.stream().allMatch(m -> retiredIn(basis, m))) {
            return null;
        }
        Map<String, Long> out = new HashMap<>();
        long over = 0;
        for (Member m : members) {
            over += retiredIn(basis, m) || heldOn(basis, m) ? 0 : cents(m.share());
        }
        long sum = 0;
        Member smallest = null;
        long smallestCut = 0;
        Member lastWithShare = null;
        for (Member m : members) {
            long share = retiredIn(basis, m) || heldOn(basis, m) ? 0 : cents(m.share());
            long cut = share == 0 ? 0 : spread(pot, share, over);
            out.put(key(m), cut);
            sum += cut;
            if (share > 0) {
                lastWithShare = m;
            }
            if (cut > 0 && (smallest == null || cut <= smallestCut)) {
                smallest = m;
                smallestCut = cut;
            }
        }
        Member taker = smallest != null ? smallest : lastWithShare;
        if (taker != null) {
            out.merge(key(taker), pot - sum, Long::sum);
        }
        return out;
    }

    /** Whole cents of the pot times a share over the shares with a cut, half to even. */
    private static long spread(long pot, long share, long over) {
        return BigDecimal.valueOf(pot).multiply(BigDecimal.valueOf(share))
                .divide(BigDecimal.valueOf(over), 0, java.math.RoundingMode.HALF_EVEN).longValueExact();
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
            if (Crews.exists(c, sheet, name)) {
                throw new ConflictResponse("A crew with that name already exists");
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
        LocalDate from = date(form.from(), "from-date");
        LocalDate to = date(form.to(), "to-date");
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestResponse("The to-date cannot be before the from-date");
        }
        List<String> dates = new ArrayList<>();
        if (from != null) {
            dates.add("from=" + from);
        }
        if (to != null) {
            dates.add("to=" + to);
        }
        if (!memberPool.isEmpty()) {
            addPoolMember(ctx, user, sheet, pool, memberPool, share, from, to, dates);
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
                    "INSERT INTO pool_member (sheet_id, pool_name, person_id, share, from_date, to_date)"
                            + " VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, pool);
                ps.setLong(3, personId);
                ps.setBigDecimal(4, share);
                ps.setObject(5, from);
                ps.setObject(6, to);
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of(
                    "pool=" + pool, "name=" + personName, "share=" + share.toPlainString()));
            fields.addAll(dates);
            Audit.change("POOL_MEMBER_ADDED", sheet, user, fields.toArray(String[]::new));
            ctx.json(of(c, sheet));
        });
    }

    private static void addPoolMember(Context ctx, String user, String sheet, String pool, String member,
            BigDecimal share, LocalDate from, LocalDate to, List<String> dates) throws SQLException {
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!exists(c, sheet, pool) || !(exists(c, sheet, member) || Crews.exists(c, sheet, member))) {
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
                    "INSERT INTO pool_member (sheet_id, pool_name, member_pool, share, from_date, to_date)"
                            + " VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, pool);
                ps.setString(3, member);
                ps.setBigDecimal(4, share);
                ps.setObject(5, from);
                ps.setObject(6, to);
                ps.executeUpdate();
            }
            List<String> fields = new ArrayList<>(List.of(
                    "pool=" + pool, "name=" + member, "share=" + share.toPlainString()));
            fields.addAll(dates);
            Audit.change("POOL_MEMBER_ADDED", sheet, user, fields.toArray(String[]::new));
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

    /** A typed date (YYYY-MM-DD), or null when blank; anything else is refused (400). */
    private static LocalDate date(String text, String which) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(t);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + " is a date as YYYY-MM-DD");
        }
    }

    static boolean exists(Connection c, String sheet, String name) throws SQLException {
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
                "SELECT m.pool_name, m.person_id, p.name, m.share, p.retired_from, m.member_pool,"
                        + " m.from_date, m.to_date FROM pool_member m"
                        + " LEFT JOIN person p ON p.id = m.person_id WHERE m.sheet_id = ? ORDER BY m.seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getString(1));
                    if (list != null) {
                        String memberPool = rs.getString(6);
                        String share = rs.getBigDecimal(4).setScale(2).toPlainString();
                        java.sql.Date f = rs.getDate(7);
                        java.sql.Date t = rs.getDate(8);
                        String from = f == null ? null : f.toLocalDate().toString();
                        String to = t == null ? null : t.toLocalDate().toString();
                        if (memberPool != null) {
                            list.add(new Member(null, memberPool, memberPool, share, false, from, to));
                        } else {
                            list.add(new Member(rs.getLong(2), null, rs.getString(3), share, rs.getDate(5) != null,
                                    from, to));
                        }
                    }
                }
            }
        }
        List<Pool> out = new ArrayList<>();
        for (Map.Entry<String, List<Member>> e : members.entrySet()) {
            BigDecimal total = new BigDecimal("0.00");
            for (Member m : e.getValue()) {
                total = total.add(new BigDecimal(m.share()));
            }
            out.add(new Pool(e.getKey(), e.getValue(), total.toPlainString(), total.compareTo(HUNDRED) == 0, false));
        }
        for (Crews.Crew crew : Crews.of(c, sheet)) {
            out.add(crewPool(c, sheet, crew));
        }
        return out;
    }

    /**
     * A crew's pool: its lead then its members at equal shares, each 100.00 over their count
     * rounded half to even to two decimals, the remainder going to the lead (with no lead, to the
     * first member).
     */
    private static Pool crewPool(Connection c, String sheet, Crews.Crew crew) throws SQLException {
        List<Long> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (crew.leadId() != null) {
            ids.add(crew.leadId());
            names.add(crew.lead());
        }
        for (Crews.Member m : crew.members()) {
            ids.add(m.personId());
            names.add(m.name());
        }
        int n = ids.size();
        if (n == 0) {
            return new Pool(crew.name(), new ArrayList<>(), "0.00", false, true);
        }
        long whole = 10000 / n;
        long rest = 10000 % n;
        long each = 2 * rest > n || (2 * rest == n && whole % 2 == 1) ? whole + 1 : whole;
        long first = 10000 - each * (n - 1);
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String share = BigDecimal.valueOf(i == 0 ? first : each, 2).toPlainString();
            members.add(new Member(ids.get(i), null, names.get(i), share, retired(c, sheet, ids.get(i)), null, null));
        }
        return new Pool(crew.name(), members, HUNDRED.toPlainString(), true, true);
    }

    private static boolean retired(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE sheet_id = ? AND id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null;
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
