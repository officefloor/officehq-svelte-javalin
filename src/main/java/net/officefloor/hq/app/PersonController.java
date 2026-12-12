package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The people kept on a sheet: each has a name and a grade (A, B or C). */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    /** A person's values as a form sends them; {@code version} is the version an editor loaded. */
    public record PersonInput(String name, String grade, Integer version) {
    }

    /**
     * A person as sent to the screen, with their statements: how many were taken, and the last one's
     * due-total ("n/a" when it had none) and date; both null before the first statement. {@code held}:
     * whether the person is on hold (their OPEN claims then count in no live total). {@code patrons}: the
     * ids of the people the person has named as their patrons.
     */
    public record Person(long id, String name, String grade, int version, int statements, String statedTotal,
            String statedOn, String retiredFrom, boolean held, List<Long> patrons) {

        Person(long id, String name, String grade, int version, String retiredFrom, boolean held) {
            this(id, name, grade, version, 0, null, null, retiredFrom, held, List.of());
        }

        Person withStatements(Statements s) {
            return new Person(id, name, grade, version, s.count(), s.lastTotal(), s.lastOn(), retiredFrom, held,
                    patrons);
        }

        Person withPatrons(List<Long> ids) {
            return new Person(id, name, grade, version, statements, statedTotal, statedOn, retiredFrom, held,
                    List.copyOf(ids));
        }
    }

    /** The body of an add-patron: the id of the person named as patron. */
    public record PatronInput(Long patron) {
    }

    /** The body of a hold: true to put the person on hold, false to take them off it. */
    public record HoldInput(Boolean held) {
    }

    /** The body of a retire: the date the person is retired from; blank is the sheet's today. */
    public record RetireInput(String date) {
    }

    /** A person's statements: how many, and the last one's due-total and date. */
    record Statements(int count, String lastTotal, String lastOn) {
        static final Statements NONE = new Statements(0, null, null);
    }

    /** The reply to a save refused because someone else saved the person since the editor loaded it. */
    public record StaleEdit(String error, Person current) {
    }

    /** GET /api/sheets/{id}/people — every person on the sheet, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(people(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/people — adds a person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        PersonInput in = valid(ctx.bodyAsClass(PersonInput.class));
        Person added = Database.transaction(c -> insert(c, sheet, by, in.name(), in.grade()));
        ctx.status(201).json(added);
    }

    /**
     * POST /api/sheets/{id}/people/{personId} — saves a person's name and grade. The body carries the
     * version the editor loaded; when the person has been saved since, the save is refused (409) with
     * the person's current values, and nothing is stored.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        PersonInput in = valid(ctx.bodyAsClass(PersonInput.class));
        if (in.version() == null) {
            throw new BadRequestResponse("The version the editor loaded is required");
        }
        Object reply = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Person current = person(c, sheet, personId);
            if (current.version() != in.version()) {
                return new StaleEdit("stale", current);
            }
            requireUniqueName(c, sheet, in.name(), personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, grade = ?, version = version + 1"
                            + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, in.name());
                ps.setString(2, in.grade());
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.setInt(5, in.version());
                if (executeUnique(ps) == 0) {
                    return new StaleEdit("stale", person(c, sheet, personId));
                }
            }
            Person p = new Person(personId, in.name(), in.grade(), in.version() + 1, current.retiredFrom(),
                    current.held())
                    .withStatements(statements(c, sheet).getOrDefault(personId, Statements.NONE))
                    .withPatrons(current.patrons());
            audit("PERSON_EDITED", sheet, by, p);
            before.audit(c, by);
            return p;
        });
        if (reply instanceof StaleEdit) {
            ctx.status(409);
        }
        ctx.json(reply);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire — retires the person from a date (blank: the
     * sheet's today). A person with a retirement date counts as retired at once, whatever the date.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        RetireInput body = ctx.bodyAsClass(RetireInput.class);
        String date = body == null || body.date() == null ? "" : body.date().trim();
        Person retired = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            LocalDate from;
            try {
                from = date.isEmpty() ? SheetController.today(c, sheet) : LocalDate.parse(date);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The date must be yyyy-mm-dd");
            }
            Person current = person(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.change("PERSON_RETIRED", sheet, by, "name=" + current.name(), "from=" + from);
            before.audit(c, by);
            return person(c, sheet, personId);
        });
        ctx.json(retired);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold — puts the person on hold ({@code held} true) or
     * takes them off it (false). Refused (409) when the person already is as asked, so a press made
     * on a stale screen changes nothing.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        HoldInput body = ctx.bodyAsClass(HoldInput.class);
        if (body == null || body.held() == null) {
            throw new BadRequestResponse("Say whether the person is to be held");
        }
        boolean held = body.held();
        Person saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Person current = person(c, sheet, personId);
            if (current.held() == held) {
                throw new ConflictResponse(held ? "The person is already on hold" : "The person is not on hold");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET held = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBoolean(1, held);
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.change(held ? "PERSON_HELD" : "PERSON_RELEASED", sheet, by, "name=" + current.name());
            before.audit(c, by);
            return person(c, sheet, personId);
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/patrons — names another person on the sheet as one of
     * the person's patrons. Refused (409) when it is the person themself or already their patron; 404
     * when either person is not on the sheet.
     */
    public static void addPatron(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        PatronInput body = ctx.bodyAsClass(PatronInput.class);
        if (body == null || body.patron() == null) {
            throw new BadRequestResponse("Say who the patron is");
        }
        long patronId = body.patron();
        Person saved = Database.transaction(c -> {
            Person current = person(c, sheet, personId);
            if (patronId == personId) {
                throw new ConflictResponse("A person cannot be their own patron");
            }
            Person patron = lockedPerson(c, sheet, patronId);
            if (current.patrons().contains(patronId)) {
                throw new ConflictResponse(patron.name() + " is already a patron");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO person_patron (sheet_id, person_id, patron_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setLong(3, patronId);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse(patron.name() + " is already a patron");
                    }
                    throw e;
                }
            }
            Audit.change("PATRON_ADDED", sheet, by, "name=" + current.name(), "patron=" + patron.name());
            return person(c, sheet, personId);
        });
        ctx.json(saved);
    }

    /**
     * Refuses (409) a claim dated after the person's retirement date; claims on or before it are
     * allowed. 404 when there is no such person.
     */
    static void requireNotRetiredOn(Connection c, String sheet, long personId, LocalDate claimDate)
            throws SQLException {
        String from = lockedPerson(c, sheet, personId).retiredFrom();
        if (from != null && claimDate.isAfter(LocalDate.parse(from))) {
            throw new ConflictResponse("The person is retired from " + from);
        }
    }

    private static String date(java.sql.Date d) {
        return d == null ? null : d.toLocalDate().toString();
    }

    /**
     * Adds a person with a valid, trimmed name and grade inside the caller's transaction, writing its
     * audit lines; 404 when the sheet does not exist, 409 when the name is in use.
     */
    static Person insert(Connection c, String sheet, String by, String name, String grade) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet); // 404 when the sheet does not exist
        requireUniqueName(c, sheet, name, null);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setString(3, grade);
            executeUnique(ps);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                Person p = new Person(keys.getLong(1), name, grade, 1, null, false);
                audit("PERSON_ADDED", sheet, by, p);
                before.audit(c, by);
                return p;
            }
        }
    }

    /** The person on the sheet with this name (ignoring case and surrounding spaces), or null. */
    static Person byName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? person(c, sheet, rs.getLong(1)) : null;
            }
        }
    }

    /** The person as stored now, locked for this transaction; 404 when there is no such person. */
    static Person person(Connection c, String sheet, long personId) throws SQLException {
        return lockedPerson(c, sheet, personId)
                .withStatements(statements(c, sheet).getOrDefault(personId, Statements.NONE))
                .withPatrons(patrons(c, sheet).getOrDefault(personId, List.of()));
    }

    private static Person lockedPerson(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version, retired_from, held FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), date(rs.getDate(5)),
                        rs.getBoolean(6));
            }
        }
    }

    private static void audit(String event, String sheet, String by, Person p) {
        Audit.change(event, sheet, by, "name=" + p.name(), "grade=" + p.grade());
    }

    private static PersonInput valid(PersonInput in) {
        String name = in == null || in.name() == null ? "" : in.name().trim();
        String grade = in == null || in.grade() == null ? "" : in.grade().trim();
        if (name.isBlank()) {
            throw new BadRequestResponse("A name is required");
        }
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        return new PersonInput(name, grade, in == null ? null : in.version());
    }

    /** Refuses (409) a name already used on the sheet by someone other than {@code self}, ignoring case. */
    private static void requireUniqueName(Connection c, String sheet, String name, Long self) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?))"
                        + (self == null ? "" : " AND id <> ?"))) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            if (self != null) {
                ps.setLong(3, self);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw nameInUse();
                }
            }
        }
    }

    /** Runs an insert or update, turning a clash on the unique name index (a concurrent save) into a 409. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw nameInUse();
            }
            throw e;
        }
    }

    private static ConflictResponse nameInUse() {
        return new ConflictResponse("That name is already in use on this sheet");
    }

    static List<Person> people(Connection c, String sheet) throws SQLException {
        List<Person> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, grade, version, retired_from, held FROM person WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                            date(rs.getDate(5)), rs.getBoolean(6)));
                }
            }
        }
        Map<Long, Statements> statements = statements(c, sheet);
        Map<Long, List<Long>> patrons = patrons(c, sheet);
        out.replaceAll(p -> p.withStatements(statements.getOrDefault(p.id(), Statements.NONE))
                .withPatrons(patrons.getOrDefault(p.id(), List.of())));
        return out;
    }

    /** The patrons of every person on the sheet who has any, by person id. */
    private static Map<Long, List<Long>> patrons(Connection c, String sheet) throws SQLException {
        Map<Long, List<Long>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, patron_id FROM person_patron WHERE sheet_id = ? ORDER BY person_id, patron_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
        return out;
    }

    /** The statements of every person on the sheet who has any, by person id. */
    private static Map<Long, Statements> statements(Connection c, String sheet) throws SQLException {
        Map<Long, Statements> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, due_total, taken_on FROM statement WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal total = rs.getBigDecimal(2);
                    int count = out.getOrDefault(rs.getLong(1), Statements.NONE).count() + 1;
                    out.put(rs.getLong(1), new Statements(count,
                            total == null ? "n/a" : total.setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString()));
                }
            }
        }
        return out;
    }
}
