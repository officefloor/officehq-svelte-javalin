package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's crews. A crew has a unique name, a lead (a person of the sheet) and members: other
 * people of the sheet, each at most once, never the lead. A crew's due-total (the lead's and the
 * members' due-totals added up, n/a skipped) is worked out by the front end as it shows them.
 * A crew is also a pool (see {@link PoolController}); a crew cannot take a pool's name.
 */
public final class CrewController {

    private CrewController() {
    }

    /** The request body of a new crew. */
    public record CrewBody(String name, Long leadId) {
    }

    /** The request body of a new member. */
    public record MemberBody(Long personId) {
    }

    /** A crew member: the person and their name. */
    public record Member(long personId, String name) {
    }

    /** A crew, with its lead (both null once the lead has left the sheet) and its members in the
     *  order they were added. */
    public record Crew(long id, String name, Long leadId, String lead, List<Member> members) {
    }

    /** GET /api/sheets/{id}/crews — the sheet's crews, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(crews(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/crews — add a crew (name trimmed) with a lead. Refused, writing nothing:
     * a blank name or no lead (400); a lead not on the sheet (404); a name already used (409).
     */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        CrewBody body = ctx.bodyAsClass(CrewBody.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("type a name");
        }
        if (name.length() > 500) {
            throw new BadRequestResponse("the name is too long");
        }
        if (body.leadId() == null) {
            throw new BadRequestResponse("choose a lead");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                String lead = personName(c, sheet, body.leadId());
                for (Crew crew : crews(c, sheet)) {
                    if (crew.name().equals(name)) {
                        throw new ConflictResponse(name + " is already a crew");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pool WHERE sheet_id = ? AND name = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse(name + " is already a pool");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setLong(3, body.leadId());
                    ps.executeUpdate();
                }
                Audit.record("CREW_ADDED sheet=" + sheet + " by=" + user + " name=" + name + " lead=" + lead);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(crews(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/crews/{crewId}/members — add a person to a crew. Refused, writing
     * nothing: no person (400); a person or crew not on the sheet (404); the crew's lead or a person
     * already in the crew (409).
     */
    public static void addMember(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long crewId;
        try {
            crewId = Long.parseLong(ctx.pathParam("crewId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("no such crew");
        }
        MemberBody body = ctx.bodyAsClass(MemberBody.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("choose a person");
        }
        long personId = body.personId();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                Crew crew = crews(c, sheet).stream().filter(x -> x.id() == crewId).findFirst()
                        .orElseThrow(() -> new NotFoundResponse("no such crew"));
                String person = personName(c, sheet, personId);
                if (crew.leadId() != null && crew.leadId() == personId) {
                    throw new ConflictResponse(person + " leads " + crew.name());
                }
                if (crew.members().stream().anyMatch(m -> m.personId() == personId)) {
                    throw new ConflictResponse(person + " is already in " + crew.name());
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO crew_member (sheet_id, crew_id, person_id) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, crewId);
                    ps.setLong(3, personId);
                    ps.executeUpdate();
                }
                Audit.record("CREW_MEMBER_ADDED sheet=" + sheet + " by=" + user + " crew=" + crew.name()
                        + " name=" + person);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(crews(c, sheet));
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** The sheet's crews, in the order they were added, each with its members in the order added. */
    static List<Crew> crews(Connection c, String sheet) throws SQLException {
        Map<Long, List<Member>> members = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.crew_id, m.person_id, p.name FROM crew_member m JOIN person p ON p.id = m.person_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    members.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new Member(rs.getLong(2), rs.getString(3)));
                }
            }
        }
        List<Crew> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.id, c.name, c.lead_id, p.name FROM crew c LEFT JOIN person p ON p.id = c.lead_id "
                        + "WHERE c.sheet_id = ? ORDER BY c.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    out.add(new Crew(id, rs.getString(2), rs.getObject(3, Long.class), rs.getString(4),
                            List.copyOf(members.getOrDefault(id, List.of()))));
                }
            }
        }
        return out;
    }

    /**
     * A merge: the merged person's crews are led by the other instead, and their memberships move to
     * the other; a membership that would repeat the other, or name a crew's own lead, is dropped.
     */
    static void movePerson(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE crew SET lead_id = ? WHERE sheet_id = ? AND lead_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setLong(3, fromId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM crew_member m WHERE m.sheet_id = ? AND m.person_id = ? AND ("
                        + "EXISTS (SELECT 1 FROM crew_member o WHERE o.crew_id = m.crew_id AND o.person_id = ?) "
                        + "OR EXISTS (SELECT 1 FROM crew x WHERE x.id = m.crew_id AND x.lead_id = ?))")) {
            ps.setString(1, sheet);
            ps.setLong(2, fromId);
            ps.setLong(3, intoId);
            ps.setLong(4, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM crew_member m WHERE m.sheet_id = ? AND m.person_id = ? "
                        + "AND EXISTS (SELECT 1 FROM crew x WHERE x.id = m.crew_id AND x.lead_id = ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, intoId);
            ps.setLong(3, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE crew_member SET person_id = ? WHERE sheet_id = ? AND person_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setLong(3, fromId);
            ps.executeUpdate();
        }
    }

    /** A person leaving the sheet: their memberships are dropped, and the crews they lead with them. */
    static void removePerson(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM crew_member WHERE sheet_id = ? AND person_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
        // The crews they led stay, with no lead.
        try (PreparedStatement ps = c.prepareStatement("UPDATE crew SET lead_id = NULL WHERE sheet_id = ? AND lead_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.executeUpdate();
        }
    }
}
