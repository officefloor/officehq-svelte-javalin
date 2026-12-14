package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;

/**
 * The quick-add bar: a name and an amount make a DRAFT claim for that amount, dated the sheet's
 * today with an empty note, for the person of that name (matched as the person form matches names:
 * trimmed, without regard to case). A name not on the sheet adds the person first, with grade A.
 * The person and claim forms' rules all apply, and the whole quick-add is one change: when any part
 * is refused nothing is stored and nothing is audited.
 */
public final class QuickAddController {

    private static final String NEW_GRADE = "A";

    private QuickAddController() {
    }

    record QuickAddInput(String name, String amount) {
    }

    /** What a quick-add made: the claim, its person, and whether that person was added by it. */
    record QuickAdded(PersonController.Person person, ClaimController.Claim claim, boolean personAdded) {
    }

    /** POST /api/sheets/{id}/quick-add {name, amount} -> {person, claim, personAdded}. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        QuickAddInput in = ctx.bodyAsClass(QuickAddInput.class);
        String name = in == null || in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("name is required");
        }
        // Blank date and note: the sheet's today, an empty note (refuses an unknown sheet).
        ClaimController.Valid claim = ClaimController.valid(
                new ClaimController.ClaimInput(in.amount(), "", "", null), sheet);
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Long personId = personNamed(c, sheet, name);
                boolean personAdded = personId == null;
                if (!personAdded) {
                    PersonController.refuseIfRetired(c, sheet, personId, claim.date());
                }
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                Rollup.Snapshot afterPerson = before;
                long claimId;
                LocalDate dueBy;
                boolean late;
                c.setAutoCommit(false);
                try {
                    if (personAdded) {
                        personId = insertPerson(c, sheet, name);
                        afterPerson = Rollup.snapshot(c, sheet);
                    }
                    dueBy = SettingController.dueBy(c, sheet, personId, claim.date());
                    // the claim belongs to the period its due-by falls in (rolled back when closed)
                    PeriodController.refuseIfClosed(c, sheet, dueBy);
                    claimId = insertClaim(c, sheet, personId, claim, dueBy);
                    ClaimController.log(c, sheet, user, claimId);
                    late = PeriodController.markLateEntry(c, sheet, claimId);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                PersonController.Person person = PersonController.find(c, sheet, personId);
                if (personAdded) {
                    Audit.record("PERSON_ADDED sheet=" + sheet + " by=" + user
                            + " name=" + person.name() + " grade=" + person.grade());
                    Rollup.record(sheet, user, before, afterPerson);
                }
                Audit.record(ClaimController.claimLine("CLAIM_ADDED", sheet, user, person.name(), claim, null));
                if (late) {
                    Audit.record(ClaimController.claimLine("LATE_ENTRY", sheet, user, person.name(), claim, null));
                }
                Rollup.record(c, sheet, user, afterPerson);
                ctx.status(201).json(new QuickAdded(person,
                        ClaimController.find(c, sheet, claimId),
                        personAdded));
            }
        }
    }

    /** The id of the sheet's person with this name, compared as the store compares names; null if none. */
    private static Long personNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static long insertPerson(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO person (sheet_id, name) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.executeUpdate();
            long id;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
            PersonController.recordGrade(c, id, null, NEW_GRADE);
            return id;
        }
    }

    private static long insertClaim(Connection c, String sheet, long personId, ClaimController.Valid claim,
            LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, terms) VALUES (?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setBigDecimal(3, claim.amount());
            ps.setDate(4, Date.valueOf(claim.date()));
            ps.setString(5, claim.note());
            ps.setDate(6, Date.valueOf(dueBy));
            ps.setInt(7, SettingController.termsOf(c, sheet, personId, claim.date()));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
