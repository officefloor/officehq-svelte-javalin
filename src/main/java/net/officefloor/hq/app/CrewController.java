package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The crews of a sheet: a name (trimmed, not blank, at most once per sheet), a lead chosen from the
 * sheet's people, and members, other people of the sheet. The lead, or a person already in the crew,
 * cannot be added as a member. A crew is also a pool under its name (see {@link PoolController}), so a
 * crew cannot take a pool's name. A crew's due-total is worked out by the front end from its people's.
 */
public final class CrewController {

    private CrewController() {
    }

    /**
     * GET /api/sheets/{id}/crews — the sheet's crews in the order they were added:
     * [{name, leadId, lead, members: [{personId, name}]}], members in the order they were added.
     */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Map<Long, Map<String, Object>> crews = new LinkedHashMap<>();
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT k.id, k.name, k.lead_id, p.name FROM crew k LEFT JOIN person p ON p.id = k.lead_id AND p.sheet_id = k.sheet_id "
                            + "WHERE k.sheet_id = ? ORDER BY k.id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", rs.getString(2));
                        // A crew whose lead left the sheet has none: no lead id, and a blank lead.
                        boolean led = rs.getString(4) != null;
                        m.put("leadId", led ? rs.getLong(3) : null);
                        m.put("lead", led ? rs.getString(4) : "");
                        m.put("members", new ArrayList<Map<String, Object>>());
                        crews.put(rs.getLong(1), m);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT m.crew_id, m.person_id, p.name FROM crew_member m JOIN person p ON p.id = m.person_id AND p.sheet_id = m.sheet_id "
                            + "WHERE m.sheet_id = ? ORDER BY m.id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> crew = crews.get(rs.getLong(1));
                        if (crew == null) {
                            continue;
                        }
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("personId", rs.getLong(2));
                        m.put("name", rs.getString(3));
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> members = (List<Map<String, Object>>) crew.get("members");
                        members.add(m);
                    }
                }
            }
        }
        ctx.json(new ArrayList<>(crews.values()));
    }

    /** POST /api/sheets/{id}/crews {name, leadId} — adds a crew; a blank or repeated name is refused. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A crew name is required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("The crew name is too long");
        }
        long leadId = personIdOf(body.get("leadId"), "Choose a lead");
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            // A crew is a pool: changing it moves its cuts, and through the cap its members' due-totals.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            String lead = personName(c, sheet, leadId);
            if (crewId(c, sheet, name) != null) {
                throw new ConflictResponse("A crew of that name is already on the sheet", Map.of("reason", "DUPLICATE"));
            }
            if (PoolController.poolId(c, sheet, name) != null) {
                throw new ConflictResponse("A pool of that name is already on the sheet", Map.of("reason", "POOL"));
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setLong(3, leadId);
                ps.executeUpdate();
            }
            Audit.change("CREW_ADDED", sheet, user, "name=" + name + " lead=" + lead);
            Rollup.audit(c, sheet, user, before);
            c.commit();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("leadId", leadId);
            m.put("lead", lead);
            m.put("members", List.of());
            ctx.json(m);
        }
    }

    /**
     * POST /api/sheets/{id}/crews/members {crew, personId} — adds a person to a crew; the crew's lead
     * and a person already in the crew are refused.
     */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String crewName = text(body.get("crew"));
        long personId = personIdOf(body.get("personId"), "Choose a member");
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            // A crew is a pool: changing it moves its cuts, and through the cap its members' due-totals.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            Long crew = crewId(c, sheet, crewName);
            if (crew == null) {
                throw new BadRequestResponse("No such crew");
            }
            String name = personName(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM crew WHERE id = ? AND lead_id = ?")) {
                ps.setLong(1, crew);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("That person leads the crew", Map.of("reason", "LEAD"));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM crew_member WHERE crew_id = ? AND person_id = ?")) {
                ps.setLong(1, crew);
                ps.setLong(2, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("That person is already in the crew", Map.of("reason", "DUPLICATE"));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew_member (sheet_id, crew_id, person_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, crew);
                ps.setLong(3, personId);
                ps.executeUpdate();
            }
            Audit.change("CREW_MEMBER_ADDED", sheet, user, "crew=" + crewName + " name=" + name);
            Rollup.audit(c, sheet, user, before);
            c.commit();
        }
        ctx.status(204);
    }

    private static long personIdOf(Object value, String message) {
        try {
            return Long.parseLong(text(value));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse(message);
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("No such person");
                }
                return rs.getString(1);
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

    private static void lockSheet(Connection c, String sheet) throws SQLException {
        // Locks the sheet row so two concurrent additions cannot both insert.
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("Load the sheet first");
                }
            }
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
