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
 * The sheet's crews: each has a unique, non-blank name, a lead chosen from the people, and members
 * (other people, each at most once). A crew's due-total — its lead's and members' due-totals added
 * up, n/a skipped — is worked out by the screen from the people's figures. Each crew is also a pool
 * (see {@link Pools}); a crew cannot take a pool's name.
 */
public final class Crews {

    private Crews() {
    }

    public record CrewForm(String name, Long leadId) {
    }

    public record MemberForm(Long personId) {
    }

    public record Member(long personId, String name) {
    }

    public record Crew(String name, long leadId, String lead, List<Member> members) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(of(c, sheet));
        }
    }

    /** Add a crew (name trimmed) with a lead: a blank name or no lead (400), a name in use (409). */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        CrewForm form = ctx.bodyAsClass(CrewForm.class);
        String name = form == null || form.name() == null ? "" : form.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A crew name cannot be blank");
        }
        if (form.leadId() == null) {
            throw new BadRequestResponse("Choose the crew's lead");
        }
        long leadId = form.leadId();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (exists(c, sheet, name)) {
                throw new ConflictResponse("A crew with that name already exists");
            }
            if (Pools.exists(c, sheet, name)) {
                throw new ConflictResponse("A pool with that name already exists");
            }
            String lead = personName(c, sheet, leadId);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setLong(3, leadId);
                ps.executeUpdate();
            }
            Audit.change("CREW_ADDED", sheet, user, "name=" + name, "lead=" + lead);
            ctx.json(of(c, sheet));
        });
    }

    /** Add a member to a crew: the crew's lead, or a person already in it, is refused (409). */
    public static void addMember(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = PersonController.sheetId(ctx);
        String crew = ctx.pathParam("name");
        MemberForm form = ctx.bodyAsClass(MemberForm.class);
        if (form == null || form.personId() == null) {
            throw new BadRequestResponse("Choose a person");
        }
        long personId = form.personId();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Long leadId = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT lead_id FROM crew WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, crew);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        leadId = rs.getLong(1);
                    }
                }
            }
            if (leadId == null) {
                throw new NotFoundResponse("No such crew");
            }
            String name = personName(c, sheet, personId);
            if (leadId == personId) {
                throw new ConflictResponse("The lead is already in the crew");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM crew_member WHERE sheet_id = ? AND crew_name = ? AND person_id = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, crew);
                ps.setLong(3, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("The person is already in the crew");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO crew_member (sheet_id, crew_name, person_id) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, crew);
                ps.setLong(3, personId);
                ps.executeUpdate();
            }
            Audit.change("CREW_MEMBER_ADDED", sheet, user, "crew=" + crew, "name=" + name);
            ctx.json(of(c, sheet));
        });
    }

    /**
     * A merged person's place in crews goes to the person merged into: leads move over, and
     * memberships move over unless that person already leads or is in the crew.
     */
    static void merge(Connection c, String sheet, long id, long intoId) throws SQLException {
        execute(c, "UPDATE crew SET lead_id = ? WHERE sheet_id = ? AND lead_id = ?", intoId, sheet, id);
        execute(c, "DELETE FROM crew_member m WHERE m.sheet_id = ? AND m.person_id = ? AND EXISTS"
                + " (SELECT 1 FROM crew w WHERE w.sheet_id = m.sheet_id AND w.name = m.crew_name AND w.lead_id = ?)",
                sheet, intoId, intoId);
        execute(c, "UPDATE crew_member m SET person_id = ? WHERE m.sheet_id = ? AND m.person_id = ?"
                + " AND NOT EXISTS (SELECT 1 FROM crew_member o WHERE o.sheet_id = m.sheet_id"
                + " AND o.crew_name = m.crew_name AND o.person_id = ?)"
                + " AND NOT EXISTS (SELECT 1 FROM crew w WHERE w.sheet_id = m.sheet_id"
                + " AND w.name = m.crew_name AND w.lead_id = ?)", intoId, sheet, id, intoId, intoId);
        execute(c, "DELETE FROM crew_member WHERE sheet_id = ? AND person_id = ?", sheet, id);
    }

    /** A person leaving the sheet leaves its crews; a crew they lead goes with its members. */
    static void leave(Connection c, String sheet, long id) throws SQLException {
        execute(c, "DELETE FROM crew_member WHERE sheet_id = ? AND person_id = ?", sheet, id);
        execute(c, "DELETE FROM crew_member m WHERE m.sheet_id = ? AND m.crew_name IN"
                + " (SELECT name FROM crew WHERE sheet_id = ? AND lead_id = ?)", sheet, sheet, id);
        execute(c, "DELETE FROM crew WHERE sheet_id = ? AND lead_id = ?", sheet, id);
    }

    private static void execute(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private static String personName(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM person WHERE sheet_id = ? AND id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString(1);
                }
            }
        }
        throw new NotFoundResponse("No such person");
    }

    static boolean exists(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM crew WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's crews in the order they were added, each with its members in the order added. */
    static List<Crew> of(Connection c, String sheet) throws SQLException {
        Map<String, Crew> crews = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT w.name, w.lead_id, p.name FROM crew w JOIN person p ON p.id = w.lead_id"
                        + " WHERE w.sheet_id = ? ORDER BY w.seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    crews.put(rs.getString(1),
                            new Crew(rs.getString(1), rs.getLong(2), rs.getString(3), new ArrayList<>()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.crew_name, m.person_id, p.name FROM crew_member m JOIN person p ON p.id = m.person_id"
                        + " WHERE m.sheet_id = ? ORDER BY m.seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Crew crew = crews.get(rs.getString(1));
                    if (crew != null) {
                        crew.members().add(new Member(rs.getLong(2), rs.getString(3)));
                    }
                }
            }
        }
        return new ArrayList<>(crews.values());
    }
}
