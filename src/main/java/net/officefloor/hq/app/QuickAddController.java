package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The quick-add bar: a DRAFT claim of an amount, dated the sheet's entry date while set, else its today, with an empty note, for a
 * person named by typing (by their name or an alias). A name not on the sheet adds the person first, with grade A. The whole
 * quick-add is one change: when the claim is refused no person is added and nothing is written.
 */
public final class QuickAddController {

    private QuickAddController() {
    }

    /** POST /api/sheets/{id}/quick-add with body {"name", "amount"}: returns the person as stored. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        QuickAddRequest req = ctx.bodyAsClass(QuickAddRequest.class);
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new BadRequestResponse("a name is required");
        }
        String typed = req.name().strip();
        BigDecimal amount = ClaimController.amount(new ClaimController.ClaimRequest(req.amount(), null, null, null));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            List<Rollup.Snapshot> before = new ArrayList<>();
            List<String> entries = new ArrayList<>();
            LocalDate date = SettingsController.claimDefaultDate(c, sheet); // 404 when the sheet was never loaded; the entry date while set
            Long personId = null;
            String name = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY position, id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    String key = PersonController.nameKey(typed);
                    while (rs.next()) {
                        if (PersonController.nameKey(rs.getString(2)).equals(key)) {
                            personId = rs.getLong(1);
                            name = rs.getString(2);
                            break;
                        }
                    }
                }
            }
            if (personId == null) {
                // The typed text may be an alias: the claim is for the person it belongs to.
                Long owner = PersonController.aliasOwner(c, sheet, typed);
                if (owner != null) {
                    personId = owner;
                    name = PersonController.find(c, sheet, owner).name();
                }
            }
            if (personId == null) {
                name = typed;
                before.add(Rollup.take(c, sheet));
                String grade = SettingsController.defaultGrade(c, sheet);
                personId = PersonController.insert(c, sheet, name, grade);
                entries.add(Audit.line("PERSON_ADDED", sheet, user, "name", name, "grade", grade));
            }
            PersonController.refuseIfRetired(c, sheet, personId, date);
            LocalDate dueBy = SettingsController.dueBy(c, sheet, personId, date);
            ClaimController.refuseIfClosed(c, sheet, dueBy);
            boolean late = PeriodController.softClosedOn(c, sheet, dueBy);
            before.add(Rollup.take(c, sheet));
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, terms) VALUES (?, ?, ?, ?, '', ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(date));
                ps.setDate(5, Date.valueOf(dueBy));
                ps.setBoolean(6, late);
                ps.setInt(7, SettingsController.termsFor(c, sheet, personId, date));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ClaimController.writeLog(c, sheet, user, keys.getLong(1));
                }
            }
            entries.add(Audit.line("CLAIM_ADDED", sheet, user,
                    "person", name, "amount", amount.toPlainString(), "date", date.toString()));
            if (late) {
                before.add(Rollup.take(c, sheet));
                entries.add(Audit.line("LATE_ENTRY", sheet, user,
                        "person", name, "amount", amount.toPlainString(), "date", date.toString()));
            }
            PersonController.Person person = PersonController.find(c, sheet, personId);
            Audit.commitSteps(c, sheet, user, before, entries);
            ctx.json(person);
        }
    }

    /** Body of a quick-add: the typed name and the amount. */
    public record QuickAddRequest(String name, String amount) {
    }
}
