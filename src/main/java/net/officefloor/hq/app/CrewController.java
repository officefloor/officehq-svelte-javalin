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
 * The sheet's crews. A crew has a unique, not blank name, a lead (a person of the sheet) and members:
 * other people of the sheet, each in the crew at most once. The lead is never a member of their own crew.
 * The crew's due-total is worked out on the screen from its people's due-totals.
 */
public final class CrewController {

    private CrewController() {
    }

    record AddCrew(String sheet, String user, String name, Long leadId) {
    }

    record AddMember(String sheet, String user, String crew, Long personId) {
    }

    /** A crew member: the person's id and name. */
    record Member(long personId, String name) {
    }

    /** A crew with its lead and its members, in the order they were added. */
    record Crew(String name, long leadId, String lead, List<Member> members) {
    }

    /** GET /api/sheets/{sheet}/crews -> [Crew], in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(of(c, sheet));
        }
    }

    /**
     * POST /api/crews {sheet, user, name, leadId} -> Crew; a blank name or no lead (400), a lead not on the
     * sheet (404) or a name already used (409) is refused.
     */
    public static void add(Context ctx) throws SQLException {
        AddCrew body = ctx.bodyAsClass(AddCrew.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A crew name cannot be blank");
        }
        if (body.leadId() == null) {
            throw new BadRequestResponse("Choose a lead");
        }
        SheetController.today(sheet); // the sheet must exist
        Crew result;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // locks the sheet's row, so two adds of one name cannot both insert
                if (exists(c, sheet, name)) {
                    throw new ConflictResponse("A crew of that name is already on the sheet");
                }
                if (PoolController.exists(c, sheet, name)) {
                    throw new ConflictResponse("A pool of that name is already on the sheet");
                }
                String lead = personName(c, sheet, body.leadId());
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO crew (sheet_id, name, lead_id) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setLong(3, body.leadId());
                    ps.executeUpdate();
                }
                Audit.record("CREW_ADDED sheet=" + sheet + " by=" + user + " name=" + name + " lead=" + lead);
                c.commit();
                result = new Crew(name, body.leadId(), lead, List.of());
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(result);
    }

    /**
     * POST /api/crew-members {sheet, user, crew, personId} -> Crew; no person (400), a crew or person not on
     * the sheet (404), the crew's lead or a person already in the crew (409) is refused.
     */
    public static void addMember(Context ctx) throws SQLException {
        AddMember body = ctx.bodyAsClass(AddMember.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String crew = trimmed(body.crew());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (body.personId() == null) {
            throw new BadRequestResponse("Choose a person");
        }
        long personId = body.personId();
        SheetController.today(sheet); // the sheet must exist
        Crew result;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // locks the sheet's row
                Crew existing = of(c, sheet).stream().filter(x -> x.name().equals(crew)).findFirst()
                        .orElseThrow(() -> new NotFoundResponse("No such crew"));
                String person = personName(c, sheet, personId);
                if (existing.leadId() == personId) {
                    throw new ConflictResponse("The lead cannot be a member of their own crew");
                }
                if (existing.members().stream().anyMatch(m -> m.personId() == personId)) {
                    throw new ConflictResponse("That person is already in the crew");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO crew_member (sheet_id, crew, person_id) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, crew);
                    ps.setLong(3, personId);
                    ps.executeUpdate();
                }
                Audit.record("CREW_MEMBER_ADDED sheet=" + sheet + " by=" + user + " crew=" + crew + " name=" + person);
                c.commit();
                result = of(c, sheet).stream().filter(x -> x.name().equals(crew)).findFirst().orElseThrow();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(result);
    }

    /** The sheet's crews with their leads and members, in the order they were added. */
    static List<Crew> of(Connection c, String sheet) throws SQLException {
        Map<String, Crew> crews = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.name, k.lead_id, p.name FROM crew k JOIN person p ON p.id = k.lead_id "
                        + "WHERE k.sheet_id = ? ORDER BY k.added_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    crews.put(rs.getString(1), new Crew(rs.getString(1), rs.getLong(2), rs.getString(3), new ArrayList<>()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m.crew, m.person_id, p.name FROM crew_member m JOIN person p ON p.id = m.person_id "
                        + "WHERE m.sheet_id = ? ORDER BY m.added_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Crew k = crews.get(rs.getString(1));
                    if (k != null) {
                        k.members().add(new Member(rs.getLong(2), rs.getString(3)));
                    }
                }
            }
        }
        return new ArrayList<>(crews.values());
    }

    /**
     * A person merged into another on the same sheet: the crews they lead are led by the other, and their
     * memberships move to the other, except where the other already is in that crew or leads it.
     */
    static void merge(Connection c, long from, long into) throws SQLException {
        update(c, "UPDATE crew SET lead_id = ? WHERE lead_id = ?", into, from);
        update(c, "DELETE FROM crew_member m WHERE m.person_id = ? AND (EXISTS (SELECT 1 FROM crew_member o WHERE "
                + "o.sheet_id = m.sheet_id AND o.crew = m.crew AND o.person_id = ?) OR EXISTS (SELECT 1 FROM crew k WHERE "
                + "k.sheet_id = m.sheet_id AND k.name = m.crew AND k.lead_id = ?))", from, into, into);
        update(c, "UPDATE crew_member SET person_id = ? WHERE person_id = ?", into, from);
        update(c, "DELETE FROM crew_member m WHERE m.person_id = ? AND EXISTS (SELECT 1 FROM crew k WHERE "
                + "k.sheet_id = m.sheet_id AND k.name = m.crew AND k.lead_id = ?)", into, into);
    }

    /** A person leaving the sheet: their memberships go, and so do the crews they lead (with their members). */
    static void drop(Connection c, long person) throws SQLException {
        update(c, "DELETE FROM crew_member WHERE person_id = ?", person);
        update(c, "DELETE FROM crew_member m WHERE EXISTS (SELECT 1 FROM crew k WHERE k.sheet_id = m.sheet_id "
                + "AND k.name = m.crew AND k.lead_id = ?)", person);
        update(c, "DELETE FROM crew WHERE lead_id = ?", person);
    }

    private static void update(Connection c, String sql, long... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setLong(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person on the sheet");
                }
                return rs.getString(1);
            }
        }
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

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
