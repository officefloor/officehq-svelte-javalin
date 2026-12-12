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
 * The sheet's crews: each a name (unique on the sheet, not blank) with a lead, a person of the sheet,
 * and members, other people of the sheet. The lead is never also a member, and a person is a member
 * of a crew at most once. A crew is also a pool of the sheet under its name (see
 * {@link PoolController#pools}), so a crew cannot take a pool's name. A crew's due-total (its lead's and members' due-totals added up) is worked
 * out by the screen from the people's figures.
 */
public final class CrewController {

    private CrewController() {
    }

    public record CrewInput(String name, Long leadId) {
    }

    public record MemberInput(Long personId) {
    }

    /** A person of a crew: their id and name now. */
    public record Member(long personId, String name) {
    }

    /** A crew with its lead and its members in the order added. */
    public record Crew(String name, Member lead, List<Member> members) {
    }

    /** GET /api/sheets/{id}/crews — the sheet's crews, in the order added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(crews(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/crews — adds a crew with its lead; refused when the name is blank or no
     * lead is chosen (400), the lead is not on the sheet (404) or the name is taken (409).
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        CrewInput body = ctx.bodyAsClass(CrewInput.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A crew needs a name");
        }
        if (body.leadId() == null) {
            throw new BadRequestResponse("Choose the crew's lead");
        }
        long leadId = body.leadId();
        Crew crew = Database.transaction(c -> {
            lockSheet(c, sheet);
            if (crewId(c, sheet, name) != null) {
                throw new ConflictResponse("That crew is already on the sheet");
            }
            if (poolNamed(c, sheet, name)) {
                throw new ConflictResponse("A pool of the sheet has that name");
            }
            String lead = livePerson(c, sheet, leadId);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew (sheet_id, name, lead_person_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setLong(3, leadId);
                ps.executeUpdate();
            }
            Audit.change("CREW_ADDED", sheet, by, "name=" + name, "lead=" + lead);
            return crew(c, sheet, name);
        });
        ctx.status(201).json(crew);
    }

    /**
     * POST /api/sheets/{id}/crews/{name}/members — adds a person to the crew; refused when no person
     * is chosen (400), the crew or person is not on the sheet (404), or the person is the crew's lead
     * or already in it (409). Answers the crew as it stands.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String crewName = ctx.pathParam("name");
        String by = SessionController.user(ctx);
        MemberInput body = ctx.bodyAsClass(MemberInput.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose a person");
        }
        long personId = body.personId();
        Crew crew = Database.transaction(c -> {
            lockSheet(c, sheet);
            Long id = crewId(c, sheet, crewName);
            if (id == null) {
                throw new NotFoundResponse("No such crew");
            }
            String person = livePerson(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM crew WHERE id = ? AND lead_person_id = ?"
                            + " UNION ALL SELECT 1 FROM crew_member WHERE crew_id = ? AND person_id = ?")) {
                ps.setLong(1, id);
                ps.setLong(2, personId);
                ps.setLong(3, id);
                ps.setLong(4, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("That person is already in the crew");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew_member (crew_id, person_id) VALUES (?, ?)")) {
                ps.setLong(1, id);
                ps.setLong(2, personId);
                ps.executeUpdate();
            }
            Audit.change("CREW_MEMBER_ADDED", sheet, by, "crew=" + crewName, "name=" + person);
            return crew(c, sheet, crewName);
        });
        ctx.status(201).json(crew);
    }

    /**
     * Moves a merged person's crews to the person they are merged into: crews they lead get the other
     * as lead (the other leaving the members), and their memberships go to the other unless the other
     * is already that crew's lead or a member.
     */
    static void merge(Connection c, long fromId, long intoId) throws SQLException {
        exec(c, "UPDATE crew SET lead_person_id = ? WHERE lead_person_id = ?", intoId, fromId);
        exec(c, "DELETE FROM crew_member WHERE person_id = ? AND crew_id IN"
                + " (SELECT id FROM crew WHERE lead_person_id = ?)", intoId, intoId);
        exec(c, "DELETE FROM crew_member WHERE person_id = ? AND (crew_id IN"
                + " (SELECT crew_id FROM crew_member WHERE person_id = ?)"
                + " OR crew_id IN (SELECT id FROM crew WHERE lead_person_id = ?))", fromId, intoId, intoId);
        exec(c, "UPDATE crew_member SET person_id = ? WHERE person_id = ?", intoId, fromId);
    }

    /**
     * Takes a person transferred off the sheet out of its crews: their memberships go; a crew they
     * lead stays, with no lead on the sheet (its lead is shown blank and is no part of its pool).
     */
    static void transferOut(Connection c, long personId) throws SQLException {
        exec(c, "DELETE FROM crew_member WHERE person_id = ?", personId);
    }

    /** Takes a person leaving the sheet out of its crews: their memberships, and the crews they lead. */
    static void leave(Connection c, long personId) throws SQLException {
        exec(c, "DELETE FROM crew_member WHERE person_id = ?"
                + " OR crew_id IN (SELECT id FROM crew WHERE lead_person_id = ?)", personId, personId);
        exec(c, "DELETE FROM crew WHERE lead_person_id = ?", personId);
    }

    /** Copies the sheet's crews to another sheet, with the people copied ({@code people}: old id to new). */
    static void copy(Connection c, String sheet, String to, Map<Long, Long> people) throws SQLException {
        for (Crew crew : crews(c, sheet)) {
            Long lead = people.get(crew.lead().personId());
            if (lead == null) {
                continue;
            }
            exec(c, "INSERT INTO crew (sheet_id, name, lead_person_id) VALUES (?, ?, ?)", to, crew.name(), lead);
            Long id = crewId(c, to, crew.name());
            for (Member m : crew.members()) {
                Long person = people.get(m.personId());
                if (person != null) {
                    exec(c, "INSERT INTO crew_member (crew_id, person_id) VALUES (?, ?)", id, person);
                }
            }
        }
    }

    private static void exec(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private static String livePerson(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?"
                + " AND merged_into IS NULL AND transferred_to IS NULL")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }

    private static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
        }
    }

    private static boolean poolNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pool WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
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

    private static Crew crew(Connection c, String sheet, String name) throws SQLException {
        return crews(c, sheet).stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow();
    }

    /** The sheet's crews, in the order added, each with its members in the order added. */
    static List<Crew> crews(Connection c, String sheet) throws SQLException {
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, Member> leads = new LinkedHashMap<>();
        Map<Long, List<Member>> members = new LinkedHashMap<>();
        // A lead transferred off the sheet is no longer on it: their name is blank.
        try (PreparedStatement ps = c.prepareStatement("SELECT k.id, k.name, p.id,"
                + " CASE WHEN p.transferred_to IS NULL THEN p.name ELSE '' END FROM crew k"
                + " JOIN person p ON p.id = k.lead_person_id WHERE k.sheet_id = ? ORDER BY k.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.put(rs.getLong(1), rs.getString(2));
                    leads.put(rs.getLong(1), new Member(rs.getLong(3), rs.getString(4)));
                    members.put(rs.getLong(1), new ArrayList<>());
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT m.crew_id, p.id, p.name FROM crew_member m"
                + " JOIN crew k ON k.id = m.crew_id JOIN person p ON p.id = m.person_id"
                + " WHERE k.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    members.get(rs.getLong(1)).add(new Member(rs.getLong(2), rs.getString(3)));
                }
            }
        }
        List<Crew> out = new ArrayList<>();
        for (Map.Entry<Long, String> e : names.entrySet()) {
            out.add(new Crew(e.getValue(), leads.get(e.getKey()), members.get(e.getKey())));
        }
        return out;
    }
}
