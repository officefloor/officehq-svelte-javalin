package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * People on a sheet: each has a name (required) and a grade (A, B or C), listed in the order added,
 * each with their claims (newest first).
 */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /**
     * A person as the front end sees it, with their statement count and the last statement's due-total
     * (two decimals, or n/a) and date; both null before their first statement.
     */
    public record Person(long id, String name, String grade, long version, List<ClaimController.Claim> claims,
            long statementCount, String statedTotal, String statementDate, String retiredFrom, boolean held,
            List<Long> patrons) {

        Person(long id, String name, String grade, long version, List<ClaimController.Claim> claims,
                StatementController.Summary s, String retiredFrom, boolean held, List<Long> patrons) {
            this(id, name, grade, version, claims, s.count(), s.statedTotal(), s.date(), retiredFrom, held, patrons);
        }
    }

    /** The request body of a retirement: the date retired from (blank for the sheet's today). */
    public record RetireBody(String from) {
    }

    /** The request body of an add or an edit; an edit carries the version of the person it loaded. */
    public record PersonBody(String name, String grade, Long version) {
    }

    /** GET /api/sheets/{id}/people — everyone on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(people(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people — add a person. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        PersonBody body = valid(ctx.bodyAsClass(PersonBody.class));
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            requireUniqueName(c, sheet, body.name(), null);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, body.name());
                ps.setString(3, body.grade());
                executeUnique(ps);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    audit("PERSON_ADDED", sheet, user, body);
                    ctx.status(201).json(new Person(keys.getLong(1), body.name(), body.grade(), 1, List.of(),
                            StatementController.Summary.NONE, null, false, List.of()));
                }
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId} — edit a person. The edit is refused (412, with the person
     * as stored now) when the version it names is not the stored one: someone else saved it since.
     */
    public static void update(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PersonBody body = valid(ctx.bodyAsClass(PersonBody.class));
        if (body.version() == null) {
            throw new BadRequestResponse("the version of the person being edited is required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET name = ?, grade = ?, version = version + 1"
                                + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
            ps.setString(1, body.name());
            ps.setString(2, body.grade());
            ps.setLong(3, personId);
            ps.setString(4, sheet);
            ps.setLong(5, body.version());
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            if (current.version() != body.version()) {
                ctx.status(412).json(current);
                return;
            }
            requireUniqueName(c, sheet, body.name(), personId);
            if (executeUnique(ps) == 0) { // saved by someone else between the read and the write
                Person now = person(c, sheet, personId);
                if (now == null) {
                    throw new NotFoundResponse("no such person");
                }
                ctx.status(412).json(now);
                return;
            }
            audit("PERSON_EDITED", sheet, user, body);
            ctx.json(person(c, sheet, personId));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire — retire a person from a date (the sheet's today
     * when blank). Retiring again moves the date. A retired person's claims keep counting; a claim
     * dated after the date is refused.
     */
    public static void retire(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        RetireBody body = ctx.bodyAsClass(RetireBody.class);
        String raw = body == null || body.from() == null ? "" : body.from().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate from;
            if (raw.isEmpty()) {
                from = SheetController.today(c, sheet);
            } else {
                try {
                    from = LocalDate.parse(raw);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("the date must be a date (YYYY-MM-DD)");
                }
            }
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.record("PERSON_RETIRED sheet=" + sheet + " by=" + user + " name=" + current.name()
                    + " from=" + from);
            ctx.json(person(c, sheet, personId));
        }
    }

    /** The request body of a hold: true to put the person on hold, false to take them off it. */
    public record HoldBody(Boolean held) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold — put a person on hold or take them off it. While
     * held, their OPEN claims count in no live total; their SETTLED claims still do. Setting the state
     * the person is already in changes nothing.
     */
    public static void hold(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        HoldBody body = ctx.bodyAsClass(HoldBody.class);
        if (body == null || body.held() == null) {
            throw new BadRequestResponse("whether the person is held is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            Person current = person(c, sheet, personId);
            if (current == null) {
                throw new NotFoundResponse("no such person");
            }
            if (current.held() != body.held()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE person SET held = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setBoolean(1, body.held());
                    ps.setLong(2, personId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Audit.record((body.held() ? "PERSON_HELD" : "PERSON_RELEASED") + " sheet=" + sheet + " by=" + user
                        + " name=" + current.name());
            }
            ctx.json(person(c, sheet, personId));
        }
    }

    /** The request body of adding a patron: the id of the person named as patron. */
    public record PatronBody(Long patronId) {
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons — name another person on the sheet as the person's
     * patron. Refused (422) for the person themselves, (409) for someone already their patron.
     */
    public static void addPatron(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        PatronBody body = ctx.bodyAsClass(PatronBody.class);
        if (body == null || body.patronId() == null) {
            throw new BadRequestResponse("the patron is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            Person current = person(c, sheet, personId);
            Person patron = person(c, sheet, body.patronId());
            if (current == null || patron == null) {
                throw new NotFoundResponse("no such person");
            }
            if (current.id() == patron.id()) {
                throw new HttpResponseException(422, "a person cannot be their own patron");
            }
            if (current.patrons().contains(patron.id())) {
                throw new ConflictResponse("already a patron of this person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, patron.id());
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) { // added concurrently
                    throw new ConflictResponse("already a patron of this person");
                }
                throw e;
            }
            Audit.record("PATRON_ADDED sheet=" + sheet + " by=" + user + " name=" + current.name()
                    + " patron=" + patron.name());
            ctx.json(person(c, sheet, personId));
        }
    }

    /** Each person's patrons (person ids), by person id. */
    static Map<Long, List<Long>> patronsByPerson(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY patron_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** Whether a claim of a person counts in the live totals: OPEN and SETTLED claims do, but a held
     *  person's OPEN claims do not. */
    static boolean countsLive(ClaimController.Claim claim, boolean held) {
        return claim.status().equals("SETTLED") || (!held && claim.status().equals("OPEN"));
    }

    /** The date a person is retired from, or null when they are not retired. */
    static LocalDate retiredFrom(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** Refuses (422) a claim dated after the person's retirement date. */
    static void requireNotRetiredOn(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        LocalDate from = retiredFrom(c, sheet, personId);
        if (from != null && date.isAfter(from)) {
            throw new HttpResponseException(422, "the person is retired from " + from);
        }
    }

    private static String dateText(java.sql.Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    /** The person as stored now, or null when there is no such person on the sheet. */
    static Person person(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, grade, version, retired_from, held FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new Person(personId, rs.getString(1), rs.getString(2), rs.getLong(3),
                        ClaimController.claimsByPerson(c, sheet).getOrDefault(personId, List.of()),
                        StatementController.summaries(c, sheet).getOrDefault(personId, StatementController.Summary.NONE),
                        dateText(rs.getDate(4)), rs.getBoolean(5),
                        patronsByPerson(c, sheet).getOrDefault(personId, List.of()));
            }
        }
    }

    /** Records a person change, once it is written: the event, sheet, user, then name, grade. */
    private static void audit(String event, String sheet, String user, PersonBody body) {
        Audit.record(auditLine(event, sheet, user, body));
    }

    static String auditLine(String event, String sheet, String user, PersonBody body) {
        return event + " sheet=" + sheet + " by=" + user + " name=" + body.name() + " grade=" + body.grade();
    }

    static PersonBody valid(PersonBody body) {
        if (body == null || body.name() == null || body.name().isBlank()) {
            throw new BadRequestResponse("a name is required");
        }
        String grade = body.grade() == null ? "" : body.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("the grade must be A, B or C");
        }
        return new PersonBody(body.name().trim(), grade, body.version());
    }

    /** Refuses a name already used on the sheet by someone else (case-insensitive, trimmed). */
    private static void requireUniqueName(Connection c, String sheet, String name, Long exceptId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, exceptId == null ? -1 : exceptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("the name is already in use on this sheet");
                }
            }
        }
    }

    /** Runs an insert or update, turning a clash on the unique name index into a refusal. */
    static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) { // unique index violation: a concurrent same name
                throw new ConflictResponse("the name is already in use on this sheet");
            }
            throw e;
        }
    }

    private static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsByPerson(c, sheet);
        Map<Long, StatementController.Summary> statements = StatementController.summaries(c, sheet);
        Map<Long, List<Long>> patrons = patronsByPerson(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version, retired_from, held FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    out.add(new Person(id, rs.getString(2), rs.getString(3), rs.getLong(4),
                            claims.getOrDefault(id, List.of()),
                            statements.getOrDefault(id, StatementController.Summary.NONE),
                            dateText(rs.getDate(5)), rs.getBoolean(6), patrons.getOrDefault(id, List.of())));
                }
            }
        }
        return out;
    }
}
