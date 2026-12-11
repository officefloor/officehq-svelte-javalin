package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's crews: each a unique name (not blank, compared without regard to case) and a lead
 * chosen from the sheet's people, and its members, added one at a time. The lead, or a person already
 * in the crew, is refused as a member. A person may be in several crews. A crew is also a pool (see
 * {@link PoolController}), so a crew cannot take a pool's name.
 */
public final class CrewController {

    private CrewController() {
    }

    static final int NAME_MAX = 200;

    /** A member of a crew: the person and their name. */
    public record Member(long personId, String name) {
    }

    /**
     * A crew: its name, its lead (id and name; a null id and a blank name when its lead has left the
     * sheet) and its members in the order they were added.
     */
    public record Crew(long id, String name, Long leadId, String lead, List<Member> members) {
    }

    /** Body of POST /api/sheets/{id}/crews. */
    public record CrewRequest(String name, Long leadId) {
    }

    /** Body of POST /api/sheets/{id}/crews/{crewId}/members. */
    public record MemberRequest(Long personId) {
    }

    /** GET /api/sheets/{id}/crews — the sheet's crews in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            ctx.json(crews(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/crews — add a crew with its lead; a blank or used name is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        CrewRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(CrewRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A crew needs a name");
        }
        if (name.length() > NAME_MAX) {
            throw new BadRequestResponse("A crew name is at most " + NAME_MAX + " characters");
        }
        if (body.leadId() == null) {
            throw new BadRequestResponse("A crew needs a lead");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            String lead = personName(c, sheet, body.leadId());
            if (lead == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM crew WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("There is already a crew named " + name);
                    }
                }
            }
            if (PoolController.nameTaken(c, "pool", sheet, name)) {
                c.rollback();
                throw new ConflictResponse("There is already a pool named " + name);
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setLong(3, body.leadId());
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            Audit.commitAndRecord(c, Audit.entry("CREW_ADDED", sheet, user, "name=" + name + " lead=" + lead));
            ctx.status(201).json(new Crew(id, name, body.leadId(), lead, List.of()));
        }
    }

    /** POST /api/sheets/{id}/crews/{crewId}/members — add a person to a crew; its lead or a member is refused. */
    public static void addMember(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long crewId;
        try {
            crewId = Long.parseLong(ctx.pathParam("crewId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such crew");
        }
        MemberRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(MemberRequest.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose a person to add to the crew");
        }
        long personId = body.personId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            String crew;
            long leadId;
            try (PreparedStatement ps = c.prepareStatement("SELECT name, lead_id FROM crew WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, crewId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such crew");
                    }
                    crew = rs.getString(1);
                    leadId = rs.getLong(2);
                }
            }
            String member = personName(c, sheet, personId);
            if (member == null) {
                c.rollback();
                throw new NotFoundResponse("No such person");
            }
            if (personId == leadId) {
                c.rollback();
                throw new ConflictResponse(member + " leads crew " + crew);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM crew_member WHERE crew_id = ? AND person_id = ?")) {
                ps.setLong(1, crewId);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        c.rollback();
                        throw new ConflictResponse(member + " is already in crew " + crew);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew_member (sheet_id, crew_id, person_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, crewId);
                ps.setLong(3, personId);
                ps.executeUpdate();
            }
            Crew result = crews(c, sheet).stream().filter(x -> x.id() == crewId).findFirst().orElseThrow();
            Audit.commitAndRecord(c, Audit.entry("CREW_MEMBER_ADDED", sheet, user, "crew=" + crew + " name=" + member));
            ctx.status(201).json(result);
        }
    }

    /** The sheet's crews with their members, as this connection holds them. */
    static List<Crew> crews(Connection c, String sheet) throws SQLException {
        Map<Long, Crew> crews = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT w.id, w.name, w.lead_id, p.name FROM crew w LEFT JOIN person p ON p.id = w.lead_id "
                        + "WHERE w.sheet_id = ? ORDER BY w.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    crews.put(rs.getLong(1),
                            new Crew(rs.getLong(1), rs.getString(2), rs.getObject(3, Long.class),
                                    rs.getString(4) == null ? "" : rs.getString(4), new ArrayList<>()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.crew_id, m.person_id, p.name FROM crew_member m JOIN person p ON p.id = m.person_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Crew crew = crews.get(rs.getLong(1));
                    if (crew != null) {
                        crew.members().add(new Member(rs.getLong(2), rs.getString(3)));
                    }
                }
            }
        }
        return new ArrayList<>(crews.values());
    }

    /** A merged person's crews pass to the person merged into: as lead, or as a member where not already one or its lead. */
    static void movePerson(Connection c, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE crew SET lead_id = ? WHERE lead_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.executeUpdate();
        }
        // the person merged into now leads a crew they were a member of: no longer a member of it
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM crew_member m WHERE m.person_id = ? "
                + "AND EXISTS (SELECT 1 FROM crew w WHERE w.id = m.crew_id AND w.lead_id = ?)")) {
            ps.setLong(1, intoId);
            ps.setLong(2, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM crew_member m WHERE m.person_id = ? AND (EXISTS (SELECT 1 FROM crew_member o "
                        + "WHERE o.crew_id = m.crew_id AND o.person_id = ?) OR EXISTS (SELECT 1 FROM crew w "
                        + "WHERE w.id = m.crew_id AND w.lead_id = ?))")) {
            ps.setLong(1, fromId);
            ps.setLong(2, intoId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE crew_member SET person_id = ? WHERE person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setLong(2, fromId);
            ps.executeUpdate();
        }
    }

    /** Copies the crews and their members to another sheet, people mapped to their copies. */
    static void copy(Connection c, String sheet, String target, Map<Long, Long> people) throws SQLException {
        Map<Long, Long> ids = new HashMap<>();
        for (Crew crew : crews(c, sheet)) {
            Long lead = crew.leadId() == null ? null : people.get(crew.leadId());
            if (lead == null && crew.leadId() != null) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, target);
                ps.setString(2, crew.name());
                ps.setObject(3, lead);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ids.put(crew.id(), keys.getLong(1));
                }
            }
            for (Member m : crew.members()) {
                Long person = people.get(m.personId());
                if (person == null) {
                    continue;
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO crew_member (sheet_id, crew_id, person_id) VALUES (?, ?, ?)")) {
                    ps.setString(1, target);
                    ps.setLong(2, ids.get(crew.id()));
                    ps.setLong(3, person);
                    ps.executeUpdate();
                }
            }
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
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
