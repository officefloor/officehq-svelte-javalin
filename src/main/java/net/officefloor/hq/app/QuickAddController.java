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
import java.util.ArrayList;
import java.util.List;

/**
 * The quick-add bar: a name and an amount make a DRAFT claim with that amount, dated the sheet's
 * today (its entry date while set), with an empty note, for the person of that name (matched as the person form matches names:
 * without surrounding spaces, regardless of case). A name not on the sheet adds the person first,
 * with the sheet's default grade (A while it is blank). The person form's and the claim form's rules apply, and the whole quick-add is one
 * change: a refusal stores nothing and writes no audit record.
 */
public final class QuickAddController {

    private QuickAddController() {
    }

    /** Body of POST /api/sheets/{id}/quick-add. */
    public record QuickAddRequest(String name, String amount) {
    }

    /** A quick-add done: the person the claim is for (null when they were already on the sheet), and the claim. */
    public record QuickAdded(PersonController.Person added, ClaimController.Claim claim) {
    }

    /** POST /api/sheets/{id}/quick-add — add a draft claim by the person's name, adding them if new. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        QuickAddRequest body = ctx.bodyAsClass(QuickAddRequest.class);
        if (body == null) {
            throw new BadRequestResponse("A name and an amount are required");
        }
        // the name is checked here; the grade is the sheet's default grade, read with the sheet below
        PersonController.PersonRequest named = PersonController.valid(
                new PersonController.PersonRequest(body.name(), "A", null, null, null, null));
        ClaimController.Valid claim = ClaimController.valid(
                new ClaimController.ClaimRequest(body.amount(), null, "", null, null, null));
        if (claim.amount().signum() < 0) {
            throw new BadRequestResponse("A quick-added claim cannot be a correction");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                Rollup.Snapshot before = Rollup.take(c, sheet);
                LocalDate date = SheetController.entryDefault(c, sheet); // refuses an unknown sheet
                PersonController.PersonRequest person = new PersonController.PersonRequest(named.name(),
                        SettingsController.defaultGrade(c, sheet), null, null, null, null);
                List<String> lines = new ArrayList<>();
                PersonController.Person found = find(c, sheet, person.name());
                PersonController.Person added = null;
                long personId;
                String personName;
                if (found != null) {
                    personId = found.id();
                    personName = found.name();
                    PersonController.refuseIfRetired(c, sheet, personId, date);
                } else {
                    Grades.refuseRetired(c, sheet, person.grade());
                    PersonController.refuseNameInTree(c, sheet, person.name());
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO person (sheet_id, name, grade, list_pos) VALUES (?, ?, ?, "
                    + "(SELECT COALESCE(MAX(e.list_pos), 0) + 1 FROM person e WHERE e.sheet_id = ?))",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, sheet);
                        ps.setString(2, person.name());
                        ps.setString(3, person.grade());
                        ps.setString(4, sheet);
                        PersonController.insertOrUpdate(ps);
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            personId = keys.getLong(1);
                        }
                    }
                    personName = person.name();
                    added = new PersonController.Person(personId, personName, person.grade(), 0, 0, null, null, null, false,
                            Grades.history(person.grade(), null), java.util.List.of(), null, null, java.util.List.of(), false, null, java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(), null, null, null);
                    Rollup.Snapshot mid = Rollup.take(c, sheet);
                    lines.add(Audit.entry("PERSON_ADDED", sheet, user,
                            "name=" + personName, "grade=" + person.grade()));
                    lines.addAll(Rollup.lines(before, mid, sheet, user));
                    before = mid;
                }
                long claimId;
                int terms = ClaimController.terms(c, sheet, personId, date);
                LocalDate dueBy = HolidayController.businessDaysAfter(c, sheet, date, terms);
                PeriodController.refuseIfClosed(c, sheet, dueBy);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, terms) VALUES (?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setBigDecimal(3, claim.amount());
                    ps.setDate(4, Date.valueOf(date));
                    ps.setString(5, claim.note());
                    ps.setDate(6, Date.valueOf(dueBy));
                    ps.setInt(7, terms);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        claimId = keys.getLong(1);
                    }
                }
                ClaimLog.append(c, sheet, claimId, user);
                boolean late = ClaimController.markLate(c, sheet, claimId, dueBy);
                lines.add(ClaimController.auditEntry("CLAIM_ADDED", sheet, user, personName, claim.amount(),
                        date, null));
                if (late) {
                    lines.add(ClaimController.auditEntry("LATE_ENTRY", sheet, user, personName, claim.amount(),
                            date, null));
                }
                lines.addAll(Rollup.lines(before, Rollup.take(c, sheet), sheet, user));
                Audit.commitAndRecord(c, lines);
                ctx.status(201).json(new QuickAdded(added, new ClaimController.Claim(claimId, personId,
                        claim.amount().toPlainString(), date.toString(), claim.note(), "DRAFT", null, null, null,
                        false, null, null, dueBy.toString(), ClaimLog.of(c, claimId), null, 0, null).late(late)));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** The person on the sheet with this name or alias (regardless of case); null when none. */
    private static PersonController.Person find(Connection c, String sheet, String name) throws SQLException {
        Long id = PersonController.findByNameOrAlias(c, sheet, name);
        if (id == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(
                PersonController.PERSON_SELECT + "WHERE p.sheet_id = ? AND p.id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? PersonController.personOf(c, rs) : null;
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
