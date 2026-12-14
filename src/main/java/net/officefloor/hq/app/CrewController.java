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
 * The sheet's crews: each a name (trimmed, not blank, unique on the sheet) with a lead (none once the lead is transferred away), a person of
 * the sheet, and members, people of the sheet other than the lead, each at most once. A crew's
 * due-total (its lead's and members' due-totals added up) is worked out on the screen from the
 * people's own figures (see crews.svelte.ts).
 */
public final class CrewController {

    private CrewController() {
    }

    record CrewInput(String name, Long leadId) {
    }

    record MemberInput(String crew, Long personId) {
    }

    record Member(long personId, String name) {
    }

    record Crew(String name, Long leadId, String lead, List<Member> members) {
    }

    /** GET /api/sheets/{id}/crews -> [{name, leadId, lead, members}] in the order added. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(crews(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/crews {name, leadId} -> {crew}; a blank or repeated name, or no lead, is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        CrewInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(CrewInput.class);
        String name = in == null || in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a crew needs a name");
        }
        if (name.length() > 600) {
            throw new BadRequestResponse("a crew name is at most 600 characters");
        }
        if (in.leadId() == null) {
            throw new BadRequestResponse("a crew needs a lead");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (exists(c, sheet, name)) {
                    throw new ConflictResponse("there is already a crew with that name");
                }
                if (PoolController.exists(c, sheet, name)) {
                    throw new ConflictResponse("there is already a pool with that name");
                }
                String lead = personName(c, sheet, in.leadId());
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO crew (sheet_id, name, lead_id, position) "
                                + "VALUES (?, ?, ?, (SELECT COUNT(*) FROM crew WHERE sheet_id = ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setLong(3, in.leadId());
                    ps.setString(4, sheet);
                    ps.executeUpdate();
                }
                Audit.record("CREW_ADDED sheet=" + sheet + " by=" + user + " name=" + name + " lead=" + lead);
            }
            ctx.json(crew(c, sheet, name));
        }
    }

    /** POST /api/sheets/{id}/crew-members {crew, personId} -> {crew}; the lead, or a member already in it, is refused. */
    public static void addMember(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        MemberInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(MemberInput.class);
        if (in == null || in.crew() == null || in.personId() == null) {
            throw new BadRequestResponse("a member needs a crew and a person");
        }
        String crewName = in.crew().trim();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Crew crew = crews(c, sheet).stream().filter(w -> w.name().equals(crewName)).findFirst()
                        .orElseThrow(() -> new NotFoundResponse("no such crew"));
                String person = personName(c, sheet, in.personId());
                if (in.personId().equals(crew.leadId())) {
                    throw new ConflictResponse("the lead is not also a member of the crew");
                }
                if (crew.members().stream().anyMatch(m -> m.personId() == in.personId())) {
                    throw new ConflictResponse("that person is already in the crew");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO crew_member (sheet_id, crew_name, person_id, position) VALUES (?, ?, ?, "
                                + "(SELECT COUNT(*) FROM crew_member WHERE sheet_id = ? AND crew_name = ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, crewName);
                    ps.setLong(3, in.personId());
                    ps.setString(4, sheet);
                    ps.setString(5, crewName);
                    ps.executeUpdate();
                }
                Audit.record("CREW_MEMBER_ADDED sheet=" + sheet + " by=" + user + " crew=" + crewName
                        + " name=" + person);
            }
            ctx.json(crew(c, sheet, crewName));
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE sheet_id = ? AND id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString(1);
                }
            }
        }
        throw new NotFoundResponse("no such person on this sheet");
    }

    static boolean exists(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM crew WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static Crew crew(Connection c, String sheet, String name) throws SQLException {
        return crews(c, sheet).stream().filter(w -> w.name().equals(name)).findFirst().orElseThrow();
    }

    /** The sheet's crews now, in the order added, each with its members in the order added. */
    static List<Crew> crews(Connection c, String sheet) throws SQLException {
        Map<String, Crew> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT w.name, w.lead_id, p.name FROM crew w LEFT JOIN person p ON p.id = w.lead_id"
                        + " WHERE w.sheet_id = ? ORDER BY w.position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), new Crew(rs.getString(1), rs.getObject(2, Long.class),
                            rs.getString(3) == null ? "" : rs.getString(3), new ArrayList<>()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.crew_name, m.person_id, p.name FROM crew_member m JOIN person p ON p.id = m.person_id"
                        + " WHERE m.sheet_id = ? ORDER BY m.position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Crew w = out.get(rs.getString(1));
                    if (w != null) {
                        w.members().add(new Member(rs.getLong(2), rs.getString(3)));
                    }
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
