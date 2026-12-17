package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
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
 * The sheet's crews. A crew has a unique, non-blank name and a lead, a person of the sheet (none once the lead is transferred away); its
 * members are other people of the sheet, each at most once, never the lead. A crew's due-total is
 * the lead's and the members' due-totals added up (worked out where the due-totals are shown).
 * A crew is also a pool under its name, its lead and members at equal shares (worked out where the
 * pools are shown), so a crew cannot take a pool's name.
 */
public final class CrewController {

    private CrewController() {
    }

    /** POST /api/sheets/{id}/crews — body {@code {"name", "leadId"}}; a blank or repeated name is refused. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        CrewRequest body = ctx.bodyAsClass(CrewRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter the crew's name.");
        }
        if (body.leadId() == null) {
            throw new BadRequestResponse("Choose the crew's lead.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            java.time.LocalDate today = SheetController.today(c, sheet); // 404 when the sheet does not exist
            String lead = personName(c, body.leadId(), sheet);
            if (PoolController.named(c, sheet, name)) {
                throw new BadRequestResponse("There is already a pool named " + name + ".");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew (sheet_id, name, lead_id, by_user, added_on) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setLong(3, body.leadId());
                ps.setString(4, by);
                ps.setObject(5, today);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse("There is already a crew named " + name + ".");
                }
                throw e;
            }
            Audit.change("CREW_ADDED", sheet, by, "name=" + name + " lead=" + lead);
            ctx.json(list(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/crews/{crewId}/members — body {@code {"personId"}}; the lead, or a person
     *  already in the crew, is refused. */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        long crewId = Long.parseLong(ctx.pathParam("crewId"));
        MemberRequest body = ctx.bodyAsClass(MemberRequest.class);
        if (body == null || body.personId() == null) {
            throw new BadRequestResponse("Choose the person to add.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            java.time.LocalDate today = SheetController.today(c, sheet);
            String crew;
            long leadId;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, lead_id FROM crew WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, crewId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such crew on this sheet.");
                    }
                    crew = rs.getString(1);
                    leadId = rs.getLong(2);
                }
            }
            String member = personName(c, body.personId(), sheet);
            if (body.personId() == leadId) {
                throw new BadRequestResponse(member + " leads the crew " + crew + ".");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew_member (sheet_id, crew_id, person_id, by_user, added_on) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, crewId);
                ps.setLong(3, body.personId());
                ps.setString(4, by);
                ps.setObject(5, today);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse(member + " is already in the crew " + crew + ".");
                }
                throw e;
            }
            Audit.change("CREW_MEMBER_ADDED", sheet, by, "crew=" + crew + " name=" + member);
            ctx.json(list(c, sheet));
        }
    }

    /** GET /api/sheets/{id}/crews — the sheet's crews, in the order they were added. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            ctx.json(list(c, sheet));
        }
    }

    /** Whether the sheet has a crew with the name. */
    static boolean named(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM crew WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static String personName(Connection c, long id, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person on this sheet.");
                }
                return rs.getString(1);
            }
        }
    }

    static List<Crew> list(Connection c, String sheet) throws SQLException {
        Map<Long, Crew> crews = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.id, k.name, k.lead_id, p.name, k.added_on FROM crew k LEFT JOIN person p ON p.id = k.lead_id"
                        + " WHERE k.sheet_id = ? ORDER BY k.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    crews.put(rs.getLong(1), new Crew(rs.getLong(1), rs.getString(2), rs.getObject(3, Long.class),
                            rs.getString(4) == null ? "" : rs.getString(4), new ArrayList<>(), text(rs.getDate(5))));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.crew_id, m.person_id, p.name, m.added_on FROM crew_member m JOIN person p ON p.id = m.person_id"
                        + " WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Crew crew = crews.get(rs.getLong(1));
                    if (crew != null) {
                        crew.members().add(new Member(rs.getLong(2), rs.getString(3), text(rs.getDate(4))));
                    }
                }
            }
        }
        return new ArrayList<>(crews.values());
    }

    public record CrewRequest(String name, Long leadId) {
    }

    public record MemberRequest(Long personId) {
    }

    private static String text(java.sql.Date date) {
        return date == null ? null : date.toLocalDate().toString();
    }

    /** A crew; {@code addedOn} is the sheet's today it was added on (null when not recorded). */
    public record Crew(long id, String name, Long leadId, String lead, List<Member> members, String addedOn) {
    }

    /** A crew member; {@code addedOn} is the sheet's today they were added on (null when not recorded). */
    public record Member(long personId, String name, String addedOn) {
    }
}
