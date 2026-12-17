package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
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
 * People on a sheet: each has a name and a grade (A, B or C). They are listed in the order they
 * were added. A name is required, stored without surrounding spaces, and unique on the sheet
 * compared without regard to case; adding or editing to a name already in use is refused (409).
 */
public final class PersonController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");

    private PersonController() {
    }

    record Person(long id, String name, String grade, int version,
            int statementCount, // how many statements have been taken
            String statedTotal, // the last statement's due-total; null before the first
            String statementDate, // the sheet's today when the last statement was taken
            String retiredFrom, // the date the person is retired from; null while not retired
            boolean held) { // on hold: their OPEN claims count in no live total

        /** Set, the person counts as retired at once, whatever the date. */
        public boolean retired() {
            return retiredFrom != null;
        }
    }

    private static final String COLUMNS =
            "id, name, grade, version, statement_count, stated_total, statement_date, retired_from, held FROM person";

    private static Person person(ResultSet rs) throws SQLException {
        java.sql.Date date = rs.getDate(7);
        java.sql.Date retired = rs.getDate(8);
        return new Person(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                rs.getString(6), date == null ? null : date.toLocalDate().toString(),
                retired == null ? null : retired.toLocalDate().toString(), rs.getBoolean(9));
    }

    /** The person as the store holds them now; refused when there is no such person. */
    static Person find(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person on this sheet");
                }
                return person(rs);
            }
        }
    }

    /** GET /api/sheets/{id}/people — every person on the sheet, in the order added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Person> people = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + COLUMNS + " WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    people.add(person(rs));
                }
            }
        }
        ctx.json(people);
    }

    /** POST /api/sheets/{id}/people {name, grade} — add a person. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Fields f = fields(ctx);
        Person person = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet); // the sheet must exist
            Person added = insert(c, sheet, f.name(), f.grade());
            Audit.recordAndCommit(c, Rollup.withLines(addedLine(sheet, user, added), c, sheet, user, before));
            return added;
        });
        ctx.status(201).json(person);
    }

    /**
     * Add a person with a name already validated by {@link #name}; refused (409) when the name is
     * in use on the sheet. The caller records {@link #addedLine} and commits.
     */
    static Person insert(Connection c, String sheet, String name, String grade) throws SQLException {
        requireNameFree(c, sheet, name, null);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setString(3, grade);
            executeUnique(ps);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return new Person(keys.getLong(1), name, grade, 1, 0, null, null, null, false);
            }
        }
    }

    /** The PERSON_ADDED record of a person just added. */
    static String addedLine(String sheet, String user, Person p) {
        return Audit.change("PERSON_ADDED", sheet, user, "name=" + p.name(), "grade=" + p.grade());
    }

    /** The person on the sheet with this name (compared without regard to case); null for none. */
    static Person findByName(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? person(rs) : null;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId} {name, grade, version} — edit a person. {@code version}
     * is the version the editor loaded; when someone else has saved the person since, the save is
     * refused (412) and nothing is stored.
     */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Fields f = fields(ctx);
        int version = version(ctx);
        Person saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            int current;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, personId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such person on this sheet");
                    }
                    current = rs.getInt(1);
                }
            }
            if (current != version) {
                throw new HttpResponseException(412, STALE);
            }
            requireNameFree(c, sheet, f.name(), personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET name = ?, grade = ?, version = version + 1"
                            + " WHERE id = ? AND sheet_id = ? AND version = ?")) {
                ps.setString(1, f.name());
                ps.setString(2, f.grade());
                ps.setLong(3, personId);
                ps.setString(4, sheet);
                ps.setInt(5, version);
                if (executeUnique(ps) == 0) {
                    throw new HttpResponseException(412, STALE);
                }
            }
            Person after = find(c, sheet, personId);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("PERSON_EDITED", sheet, user,
                    "name=" + f.name(), "grade=" + f.grade()), c, sheet, user, before));
            return after;
        });
        ctx.json(saved);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/retire {from} — retire the person from a date (the
     * sheet's today when blank). It does not change the person's version: an open editor stays valid.
     */
    public static void retire(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Object raw = ctx.bodyAsClass(Map.class).get("from");
        String text = raw == null ? "" : raw.toString().trim();
        Person retired = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            LocalDate from;
            if (text.isEmpty()) {
                from = SheetController.today(c, sheet);
            } else {
                try {
                    from = LocalDate.parse(text);
                } catch (DateTimeParseException e) {
                    throw new BadRequestResponse("from must be a date (yyyy-mm-dd)");
                }
            }
            Person person = find(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET retired_from = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Person after = find(c, sheet, personId);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change("PERSON_RETIRED", sheet, user,
                    "name=" + person.name(), "from=" + from), c, sheet, user, before));
            return after;
        });
        ctx.json(retired);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/hold — put the person on hold, or take them off it when
     * held. It does not change the person's version: an open editor stays valid.
     */
    public static void hold(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Person saved = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Person person = find(c, sheet, personId);
            boolean held = !person.held();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET held = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBoolean(1, held);
                ps.setLong(2, personId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Person after = find(c, sheet, personId);
            Audit.recordAndCommit(c, Rollup.withLines(Audit.change(held ? "PERSON_HELD" : "PERSON_RELEASED",
                    sheet, user, "name=" + person.name()), c, sheet, user, before));
            return after;
        });
        ctx.json(saved);
    }

    /** Refuse (422) a claim for the person dated after the date they are retired from. */
    static void refuseIfRetired(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        Person person = find(c, sheet, personId);
        if (person.retired() && date.isAfter(LocalDate.parse(person.retiredFrom()))) {
            throw new HttpResponseException(422, "the person is retired from " + person.retiredFrom());
        }
    }

    private static final String STALE = "someone else has saved this person since it was loaded";

    private static int version(Context ctx) {
        Object raw = ctx.bodyAsClass(Map.class).get("version");
        if (raw instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("version is required");
        }
    }

    private static final String NAME_IN_USE = "that name is already in use on this sheet";

    /** Refuse a name another person on the sheet (other than {@code self}) already has. */
    private static void requireNameFree(Connection c, String sheet, String name, Long self) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person WHERE sheet_id = ? AND name_key = LOWER(?) AND id <> ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setLong(3, self == null ? -1 : self);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse(NAME_IN_USE);
                }
            }
        }
    }

    /** Execute a write, turning a lost race on the unique name into the same refusal. */
    private static int executeUnique(PreparedStatement ps) throws SQLException {
        try {
            return ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new ConflictResponse(NAME_IN_USE);
            }
            throw e;
        }
    }

    private record Fields(String name, String grade) {
    }

    private static Fields fields(Context ctx) {
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String name = name(body.get("name"));
        Object rawGrade = body.get("grade");
        String grade = rawGrade == null ? "" : rawGrade.toString().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("grade must be A, B or C");
        }
        return new Fields(name, grade);
    }

    /** A person's name as stored: without surrounding spaces; refused when empty or too long. */
    static String name(Object raw) {
        String name = raw == null ? "" : raw.toString().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("name is required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("name is too long");
        }
        return name;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
