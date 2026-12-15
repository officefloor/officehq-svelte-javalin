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
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The people on a sheet: adding one and editing one's name and grade. */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** POST /api/sheets/{id}/people with body {"name", "grade"}: adds a person, returns them. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        PersonRequest req = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            requireNameFree(c, sheet, req.name(), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, req.name());
                ps.setString(3, req.grade());
                executeUnique(ps);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    long id = keys.getLong(1);
                    Audit.commit(c, sheet, user, before, Audit.line("PERSON_ADDED", sheet, user,
                            "name", req.name(), "grade", req.grade()));
                    ctx.json(new Person(id, req.name(), req.grade(), 1, 0, null, null, null, false, List.of(), List.of()));
                }
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId} with body {"name", "grade", "version"}: saves a
     * person's edit, refused (409, with the stored person) when someone saved them since.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonRequest req = valid(ctx.bodyAsClass(PersonRequest.class));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Person current = find(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            if (req.version() == null || req.version() != current.version()) {
                // Someone else saved this person since the form loaded it: refuse, send what is stored.
                ctx.status(409).json(new EditConflict("version", current));
                return;
            }
            requireNameFree(c, sheet, req.name(), personId);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            long version = current.version() + 1;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, grade = ?, version = ? "
                            + "WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, req.name());
                ps.setString(2, req.grade());
                ps.setLong(3, version);
                ps.setLong(4, personId);
                ps.setString(5, sheet);
                ps.setLong(6, current.version());
                if (executeUnique(ps) == 0) {
                    c.rollback();
                    ctx.status(409).json(new EditConflict("version", find(c, sheet, personId)));
                    return;
                }
            }
            Audit.commit(c, sheet, user, before, Audit.line("PERSON_EDITED", sheet, user,
                    "name", req.name(), "grade", req.grade()));
            ctx.json(find(c, sheet, personId));
        }
    }

    /** One person on a sheet as the store holds them now, or null. */
    static Person find(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, grade, version, statement_count, stated_total, statement_date, retired_from, held FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new Person(personId, rs.getString(1), rs.getString(2), rs.getLong(3),
                        rs.getInt(4), rs.getString(5), date(rs.getDate(6)), date(rs.getDate(7)), rs.getBoolean(8),
                        ClaimController.bySheet(c, sheet).getOrDefault(personId, List.of()),
                        patronsBySheet(c, sheet).getOrDefault(personId, List.of()));
            }
        }
    }

    /** Everyone on a sheet, in the order they were added. */
    public static List<Person> list(Connection c, String sheet) throws SQLException {
        List<Person> people = new ArrayList<>();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        Map<Long, List<Long>> patrons = patronsBySheet(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version, statement_count, stated_total, statement_date, retired_from, held FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    people.add(new Person(id, rs.getString(2), rs.getString(3), rs.getLong(4),
                            rs.getInt(5), rs.getString(6), date(rs.getDate(7)), date(rs.getDate(8)), rs.getBoolean(9), claims.getOrDefault(id, List.of()),
                            patrons.getOrDefault(id, List.of())));
                }
            }
        }
        return people;
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/statement: takes the person's statement. Records
     * their due-total now, binds every claim of theirs that counts (OPEN or SETTLED) to the due it
     * shows now and unbinds the rest. Returns the person as stored.
     */
    public static void statement(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet);
            String name;
            // Lock the person's row so two statements of the same person run one after the other.
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such person");
                    }
                    name = rs.getString(1);
                }
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            // A held person's OPEN claims count in no live total, so a statement neither counts nor binds them.
            boolean held = heldIds(c, sheet).contains(personId);
            List<ClaimController.Claim> counted = ClaimController.bySheet(c, sheet)
                    .getOrDefault(personId, List.of()).stream()
                    .filter(x -> countsLive(x, held)).toList();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = FALSE, stated_due = NULL WHERE person_id = ? AND sheet_id = ?")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            boolean fixed = false;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET stated = TRUE, stated_due = ? WHERE id = ? AND sheet_id = ?")) {
                for (ClaimController.Claim claim : counted) {
                    // The total includes any late charge; the claim is bound to the figure under it.
                    BigDecimal due = ClaimController.dueNow(c, sheet, claim);
                    if (due != null) {
                        total = total.add(due);
                        fixed = fixed || claim.stated()
                                || (claim.status().equals("SETTLED") && claim.settledDue() != null);
                    }
                    ps.setBigDecimal(1, ClaimController.figureToBind(c, sheet, claim));
                    ps.setLong(2, claim.id());
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
            }
            // n/a when the grade has no rate today, unless a counted claim keeps a fixed figure.
            String dueTotal = RateController.inForce(c, sheet, personId, today) == null && !fixed
                    ? "n/a" : total.toPlainString();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET statement_count = statement_count + 1, stated_total = ?, statement_date = ? "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, dueTotal);
                ps.setDate(2, java.sql.Date.valueOf(today));
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("STATEMENT", sheet, user,
                    "name", name, "due-total", dueTotal, "claims", Integer.toString(counted.size())));
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire with body {"date"}: retires the person from the
     * date (the sheet's today when blank). They count as retired at once, whatever the date; no
     * claim dated after it can be added. Refused (409) when they are retired already.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        RetireRequest req = ctx.bodyAsClass(RetireRequest.class);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            LocalDate from = req == null || req.date() == null || req.date().isBlank()
                    ? today : SheetController.parseDate(req.date());
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, retired_from FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such person");
                    }
                    if (rs.getDate(2) != null) {
                        c.rollback();
                        throw new ConflictResponse("the person is retired already");
                    }
                    name = rs.getString(1);
                }
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("PERSON_RETIRED", sheet, user,
                    "name", name, "from", from.toString()));
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold with body {"held"}: puts the person on hold
     * (true) or takes them off it (false). While held their OPEN claims count in no live total.
     * Refused (409) when they are already in that state.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        HoldRequest req = ctx.bodyAsClass(HoldRequest.class);
        if (req == null || req.held() == null) {
            throw new BadRequestResponse("held is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, held FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such person");
                    }
                    if (rs.getBoolean(2) == req.held()) {
                        c.rollback();
                        throw new ConflictResponse(req.held() ? "the person is on hold already" : "the person is not on hold");
                    }
                    name = rs.getString(1);
                }
            }
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET held = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBoolean(1, req.held());
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line(req.held() ? "PERSON_HELD" : "PERSON_RELEASED",
                    sheet, user, "name", name));
            ctx.json(person);
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons with body {"patronId"}: names another person
     * on the sheet as the person's patron. Refused (409) for the person themselves or a patron they
     * have already; 404 when either is not on the sheet. Returns the person as stored.
     */
    public static void addPatron(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PatronRequest req = ctx.bodyAsClass(PatronRequest.class);
        if (req == null || req.patronId() == null) {
            throw new BadRequestResponse("patronId is required");
        }
        long patronId = req.patronId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.Snapshot before = Rollup.take(c, sheet); // 404 when the sheet was never loaded
            String name = lockName(c, sheet, personId);
            String patron = lockName(c, sheet, patronId);
            if (personId == patronId) {
                c.rollback();
                throw new ConflictResponse("a person cannot be their own patron");
            }
            if (patronsBySheet(c, sheet).getOrDefault(personId, List.of()).contains(patronId)) {
                c.rollback();
                throw new ConflictResponse("that person is a patron already");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, patronId);
                try {
                    ps.executeUpdate();
                } catch (SQLIntegrityConstraintViolationException e) {
                    c.rollback();
                    throw new ConflictResponse("that person is a patron already");
                }
            }
            Person person = find(c, sheet, personId);
            Audit.commit(c, sheet, user, before, Audit.line("PATRON_ADDED", sheet, user,
                    "name", name, "patron", patron));
            ctx.json(person);
        }
    }

    /** Body of a patron add: the id of the person named as patron. */
    public record PatronRequest(Long patronId) {
    }

    /** Locks a person's row and returns their name; a 404 (writing nothing) when not on the sheet. */
    private static String lockName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    c.rollback();
                    throw new NotFoundResponse("no such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** Each person's patron ids on the sheet, in the order they were named, by person id. */
    static Map<Long, List<Long>> patronsBySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** Body of a hold: true to put the person on hold, false to take them off it. */
    public record HoldRequest(Boolean held) {
    }

    /** Whether a claim counts in the live totals: OPEN or SETTLED, but not OPEN while its person is held. */
    static boolean countsLive(ClaimController.Claim claim, boolean held) {
        return claim.status().equals("SETTLED") || (claim.status().equals("OPEN") && !held);
    }

    /** The ids of the people on the sheet who are on hold. */
    static Set<Long> heldIds(Connection c, String sheet) throws SQLException {
        Set<Long> ids = new java.util.HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND held")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /** A 409 (writing nothing) when the person is retired from a date before {@code date}. */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null && date.isAfter(rs.getDate(1).toLocalDate())) {
                    c.rollback();
                    throw new ConflictResponse("the claim is dated after the person's retirement");
                }
            }
        }
    }

    /** Body of a retire: the date they are retired from (blank: the sheet's today). */
    public record RetireRequest(String date) {
    }

    private static String date(java.sql.Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    /** Refuses (409) a name another person on the sheet already has, ignoring case. */
    private static void requireNameFree(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                String key = nameKey(name);
                while (rs.next()) {
                    if ((exceptId == null || rs.getLong(1) != exceptId) && nameKey(rs.getString(2)).equals(key)) {
                        throw new ConflictResponse("that name is already in use");
                    }
                }
            }
        }
    }

    /** Runs an insert or update, turning a clash on the unique name index into a 409. */
    static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new ConflictResponse("that name is already in use");
        }
    }

    static String nameKey(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    /** Checks the body, returning it with the name's surrounding spaces removed. */
    private static PersonRequest valid(PersonRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new BadRequestResponse("a name is required");
        }
        if (req.grade() == null || !GRADES.contains(req.grade())) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        return new PersonRequest(req.name().strip(), req.grade(), req.version());
    }

    /** Body of an add or an edit; an edit carries the version its form loaded. */
    public record PersonRequest(String name, String grade, Long version) {
    }

    /**
     * A person as the screen shows them, with their claims newest first: their statement count,
     * and the due-total and date (yyyy-MM-dd) of their last statement (null before the first), and
     * the date they are retired from (null when not retired), and whether they are on hold (their
     * OPEN claims then count in no live total), and the ids of their patrons in the order named.
     */
    public record Person(long id, String name, String grade, long version,
            int statementCount, String statedTotal, String statementDate, String retiredFrom,
            boolean held, List<ClaimController.Claim> claims, List<Long> patrons) {
    }

    /** A refused edit (409): {@code conflict} is "version" and {@code current} what is stored now. */
    public record EditConflict(String conflict, Person current) {
    }
}
