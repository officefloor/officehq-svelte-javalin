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
 * The sheet's crews: each a unique name, a lead chosen from the sheet's people, and members, each a
 * person of the sheet in the crew at most once and never its lead. A crew is also a pool under its
 * name (the lead and members at equal shares, the remainder on the lead), so no pool shares its name.
 */
public final class CrewController {

    private CrewController() {
    }

    /**
     * POST /api/sheets/{id}/crews with body {"name", "leadId"}: adds a crew under the trimmed name
     * led by the person. Refused (400) when the name is blank or no lead is chosen, (404) for no such
     * person, (409) when the sheet has a crew or a pool of that name (a crew is a pool: see
     * {@code crewPool} in the front end). Writes CREW_ADDED. Returns the sheet's
     * crews.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        CrewRequest req = ctx.bodyAsClass(CrewRequest.class);
        String name = req == null || req.name() == null ? "" : req.name().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a crew needs a name");
        }
        if (req.leadId() == null) {
            throw new BadRequestResponse("a crew needs a lead");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lock(c, sheet);
            String lead = personName(c, sheet, req.leadId());
            if (lead == null) {
                c.rollback();
                throw new NotFoundResponse("no such person");
            }
            if (crewId(c, sheet, name) != null) {
                c.rollback();
                throw new ConflictResponse("the sheet has a crew of that name");
            }
            if (PoolController.poolId(c, sheet, name) != null) {
                c.rollback();
                throw new ConflictResponse("the sheet has a pool of that name, and a crew is a pool");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setLong(3, req.leadId());
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("CREW_ADDED", sheet, user, "name", name, "lead", lead));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/crews/{name}/members with body {"personId"}: adds the person to the crew.
     * Refused (400) when no person is chosen, (404) for no such crew or person, (409) when the person
     * leads the crew or is in it already. Writes CREW_MEMBER_ADDED. Returns the sheet's crews.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        String crew = ctx.pathParam("name").strip();
        MemberRequest req = ctx.bodyAsClass(MemberRequest.class);
        if (req == null || req.personId() == null) {
            throw new BadRequestResponse("choose a person");
        }
        long personId = req.personId();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lock(c, sheet);
            Long crewId = crewId(c, sheet, crew);
            if (crewId == null) {
                c.rollback();
                throw new NotFoundResponse("no such crew");
            }
            String name = personName(c, sheet, personId);
            if (name == null) {
                c.rollback();
                throw new NotFoundResponse("no such person");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM crew WHERE id = ? AND lead_id = ? "
                            + "UNION ALL SELECT 1 FROM crew_member WHERE crew_id = ? AND person_id = ?")) {
                ps.setLong(1, crewId);
                ps.setLong(2, personId);
                ps.setLong(3, crewId);
                ps.setLong(4, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("the person leads the crew or is in it already");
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
            Audit.commit(c, Audit.line("CREW_MEMBER_ADDED", sheet, user, "crew", crew, "name", name));
            ctx.json(bySheet(c, sheet));
        }
    }

    private static void lock(Connection c, String sheet) throws SQLException {
        SheetController.today(c, sheet); // 404 when the sheet was never loaded
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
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

    static Long crewId(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM crew WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** Whether the person leads a crew of the sheet. */
    static boolean leadsACrew(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM crew WHERE sheet_id = ? AND lead_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * A person merged into another: the crews the person leads are led by the other, and their
     * memberships go to the other, dropped where the other is in the crew or leads it already.
     */
    static void merge(Connection c, String sheet, long personId, long intoId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE crew SET lead_id = ? WHERE sheet_id = ? AND lead_id = ?")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE crew_member m SET person_id = ? WHERE sheet_id = ? AND person_id = ? AND NOT EXISTS "
                        + "(SELECT 1 FROM crew_member o WHERE o.crew_id = m.crew_id AND o.person_id = ?)")) {
            ps.setLong(1, intoId);
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.setLong(4, intoId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM crew_member m WHERE sheet_id = ? AND (person_id = ? OR (person_id = ? AND EXISTS "
                        + "(SELECT 1 FROM crew r WHERE r.id = m.crew_id AND r.lead_id = ?)))")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, intoId);
            ps.setLong(4, intoId);
            ps.executeUpdate();
        }
    }

    /** The sheet's crews in the order added, each with its lead and members in the order added. */
    public static List<Crew> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, Crew> crews = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.id, r.name, r.lead_id, p.name FROM crew r JOIN person p ON p.id = r.lead_id "
                        + "WHERE r.sheet_id = ? ORDER BY r.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    crews.put(rs.getLong(1), new Crew(rs.getString(2), rs.getLong(3), rs.getString(4), new ArrayList<>()));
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

    /** A crew: its name, its lead (id and name) and its members. */
    public record Crew(String name, long leadId, String lead, List<Member> members) {
    }

    /** A crew member: the person's id and name. */
    public record Member(long personId, String name) {
    }

    /** Body of a crew add. */
    public record CrewRequest(String name, Long leadId) {
    }

    /** Body of a member add. */
    public record MemberRequest(Long personId) {
    }
}
