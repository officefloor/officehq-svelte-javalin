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
 * The sheet's crews. A crew is added from a form by its name, stored without surrounding spaces, and
 * its lead, a person of the sheet (CREW_ADDED name=<name> lead=<person>); a blank name or no lead is
 * refused (400), a name already used on the sheet by a crew or a pool (409). A member, a person of the sheet, is added
 * from the crew's row (CREW_MEMBER_ADDED crew=<crew> name=<person>); the crew's lead or a person
 * already in the crew is refused (409). A person can be in several crews. The crew's due-total (the
 * lead's and the members' due-totals added up, n/a skipped) is worked out by the screen.
 */
public final class CrewController {

    private CrewController() {
    }

    record Member(long personId, String name) {
    }

    record Crew(long id, String name, Long leadId, String lead, List<Member> members) {
    }

    /** GET /api/sheets/{id}/crews — the sheet's crews in the order added, each with its members in the order added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(crews(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/crews {name, leadId} — add a crew. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("a crew needs a name");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("a crew name is at most 200 characters");
        }
        long leadId = personId(body.get("leadId"), "choose the crew's lead");
        Crew added = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            String lead = PersonController.find(c, sheet, leadId).name();
            if (PoolController.named(c, "pool", sheet, name)) {
                throw new ConflictResponse("there is already a pool of that name");
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)", new String[] {"ID"})) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setLong(3, leadId);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse("there is already a crew of that name");
                    }
                    throw e;
                }
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.recordAndCommit(c, Audit.change("CREW_ADDED", sheet, user, "name=" + name, "lead=" + lead));
            return new Crew(id, name, leadId, lead, List.of());
        });
        ctx.status(201).json(added);
    }

    /** POST /api/sheets/{id}/crews/{crewId}/members {personId} — add a member to the crew. */
    public static void addMember(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long crewId = ctx.pathParamAsClass("crewId", Long.class).get();
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        long personId = personId(body.get("personId"), "choose a person");
        Member added = Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            String crew;
            long leadId;
            try (PreparedStatement ps = c.prepareStatement("SELECT name, lead_id FROM crew WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, crewId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such crew on this sheet");
                    }
                    crew = rs.getString(1);
                    leadId = rs.getLong(2);
                }
            }
            String name = PersonController.find(c, sheet, personId).name();
            if (leadId == personId) {
                throw new ConflictResponse("that person leads the crew");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew_member (sheet_id, crew_id, person_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, crewId);
                ps.setLong(3, personId);
                try {
                    ps.executeUpdate();
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictResponse("that person is already in the crew");
                    }
                    throw e;
                }
            }
            Audit.recordAndCommit(c, Audit.change("CREW_MEMBER_ADDED", sheet, user, "crew=" + crew, "name=" + name));
            return new Member(personId, name);
        });
        ctx.status(201).json(added);
    }

    /** The sheet's crews in the order added, each with its members in the order added. */
    static List<Crew> crews(Connection c, String sheet) throws SQLException {
        record Head(String name, Long leadId, String lead) {
        }
        Map<Long, Head> heads = new LinkedHashMap<>();
        Map<Long, List<Member>> members = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.id, k.name, k.lead_id, p.name FROM crew k LEFT JOIN person p ON p.id = k.lead_id "
                        + "WHERE k.sheet_id = ? ORDER BY k.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    heads.put(rs.getLong(1), new Head(rs.getString(2), rs.getObject(3, Long.class), rs.getString(4)));
                    members.put(rs.getLong(1), new ArrayList<>());
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.crew_id, m.person_id, p.name FROM crew_member m JOIN person p ON p.id = m.person_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Member> list = members.get(rs.getLong(1));
                    if (list != null) {
                        list.add(new Member(rs.getLong(2), rs.getString(3)));
                    }
                }
            }
        }
        List<Crew> out = new ArrayList<>();
        for (Map.Entry<Long, Head> e : heads.entrySet()) {
            Head h = e.getValue();
            out.add(new Crew(e.getKey(), h.name(), h.leadId(), h.lead(), members.get(e.getKey())));
        }
        return out;
    }

    /** The merged person's crews move to the other: as lead, and as member where the other is not already in the crew. */
    static void move(Connection c, String sheet, long fromId, long intoId) throws SQLException {
        exec(c, "UPDATE crew SET lead_id = ? WHERE sheet_id = ? AND lead_id = ?", intoId, sheet, fromId);
        // The other now leading a crew it was a member of: that membership goes.
        exec(c, "DELETE FROM crew_member m WHERE m.sheet_id = ? AND m.person_id = ? "
                + "AND EXISTS (SELECT 1 FROM crew k WHERE k.id = m.crew_id AND k.lead_id = ?)", sheet, intoId, intoId);
        exec(c, "DELETE FROM crew_member m WHERE m.sheet_id = ? AND m.person_id = ? AND EXISTS (SELECT 1 FROM crew k "
                + "WHERE k.id = m.crew_id AND (k.lead_id = ? OR EXISTS (SELECT 1 FROM crew_member o WHERE o.crew_id = k.id AND o.person_id = ?)))",
                sheet, fromId, intoId, intoId);
        exec(c, "UPDATE crew_member SET person_id = ? WHERE sheet_id = ? AND person_id = ?", intoId, sheet, fromId);
    }

    /** True when the person leads a crew of the sheet. */
    static boolean leads(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM crew WHERE sheet_id = ? AND lead_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Every crew, then its members, onto another sheet, people mapped by {@code people}. */
    static void copy(Connection c, String sheet, String to, Map<Long, Long> people) throws SQLException {
        Map<Long, Long> crews = new LinkedHashMap<>();
        for (Crew k : crews(c, sheet)) {
            // A crew without a lead is copied without one; one whose lead is not copied is left out.
            Long lead = k.leadId() == null ? null : people.get(k.leadId());
            if (k.leadId() != null && lead == null) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)", new String[] {"ID"})) {
                ps.setString(1, to);
                ps.setString(2, k.name());
                ps.setObject(3, lead);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    crews.put(k.id(), keys.getLong(1));
                }
            }
            for (Member m : k.members()) {
                Long person = people.get(m.personId());
                if (person != null) {
                    exec(c, "INSERT INTO crew_member (sheet_id, crew_id, person_id) VALUES (?, ?, ?)", to, crews.get(k.id()), person);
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

    private static long personId(Object raw, String message) {
        try {
            return Long.parseLong(text(raw));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse(message);
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : raw.toString().strip();
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
