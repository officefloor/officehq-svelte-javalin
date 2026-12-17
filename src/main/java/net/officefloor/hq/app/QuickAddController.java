package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;

import io.javalin.http.Context;

/**
 * The quick-add bar: a name and an amount make a DRAFT claim for the named person (matched as
 * names are, trimmed and without regard to case, by their name or an alias), dated the sheet's entry date (while set) or else its today, with an empty note. A
 * name not on the sheet adds the person first, with the sheet's default grade (A when blank). The person and claim rules all apply,
 * and the whole quick-add is one change: a refusal adds no person and writes nothing.
 */
public final class QuickAddController {

    private QuickAddController() {
    }

    /**
     * POST /api/sheets/{id}/quick-add — body {@code {"name": ..., "amount": ...}}; answers the
     * person as they are now, with the new claim first in their claims.
     */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        QuickAddRequest body = ctx.bodyAsClass(QuickAddRequest.class);
        String newGrade;
        try (Connection c = Database.dataSource().getConnection()) {
            newGrade = SettingsController.defaultGrade(c, sheet);
        }
        PersonController.PersonRequest who = PersonController.valid(
                new PersonController.PersonRequest(body == null ? null : body.name(), newGrade, null, null, null, null, null, null));
        // Its own lock and snapshots (not Rollup.tracked), so a new person's ROLLUP line falls
        // between PERSON_ADDED and CLAIM_ADDED, as it would for the two forms used one after the other.
        synchronized (Rollup.lock(sheet)) {
            Rollup.Snapshot before = Rollup.snapshot(sheet);
            PersonController.Person out;
            ClaimController.Valid v;
            String personName;
            boolean added;
            boolean lateEntry;
            try (Connection c = Database.dataSource().getConnection()) {
                c.setAutoCommit(false);
                try {
                    v = ClaimController.valid(c, sheet,
                            new ClaimController.ClaimRequest(body == null ? null : body.amount(), "", "", null));
                    Long personId = null;
                    String found = null;
                    Object[] match = PersonController.findByNameOrAlias(c, sheet, who.name());
                    if (match != null) {
                        personId = (Long) match[0];
                        found = (String) match[1];
                    }
                    added = personId == null;
                    if (added) {
                        GradeController.refuseRetired(c, sheet, who.grade()); // A too is retired
                        PersonController.refuseIfUsedInTree(sheet, who.name());
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO person (sheet_id, name, grade) VALUES (?, ?, ?)",
                                Statement.RETURN_GENERATED_KEYS)) {
                            ps.setString(1, sheet);
                            ps.setString(2, who.name());
                            ps.setString(3, who.grade());
                            PersonController.executeUnique(ps);
                            try (ResultSet keys = ps.getGeneratedKeys()) {
                                keys.next();
                                personId = keys.getLong(1);
                            }
                        }
                        found = who.name();
                    }
                    personName = found;
                    PersonController.refuseIfRetired(c, sheet, personId, v.date());
                    // The claim's period is the one containing the due-by it would be fixed with.
                    LocalDate dueBy = ClaimController.dueByFor(c, sheet, personId, v.date());
                    PeriodController.refuseIfClosed(c, sheet, dueBy);
                    lateEntry = PeriodController.softClosed(c, sheet, dueBy);
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note, due_by, late_entry, terms) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, sheet);
                        ps.setLong(2, personId);
                        ps.setBigDecimal(3, v.amount());
                        ps.setDate(4, Date.valueOf(v.date()));
                        ps.setString(5, v.note());
                        ps.setDate(6, Date.valueOf(dueBy));
                        ps.setBoolean(7, lateEntry);
                        ps.setInt(8, ClaimController.termsFor(c, sheet, personId, v.date()));
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            ClaimController.logStatus(c, sheet, keys.getLong(1), user);
                        }
                    }
                    out = PersonController.person(c, sheet, personId);
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            }
            if (added) {
                Audit.change("PERSON_ADDED", sheet, user, "name=" + personName, "grade=" + who.grade());
                // A draft claim moves no figure, so the figures now are those the new person made.
                Rollup.Snapshot afterPerson = Rollup.snapshot(sheet);
                Rollup.record(ctx, sheet, before, afterPerson);
                before = afterPerson;
            }
            ClaimController.audit("CLAIM_ADDED", sheet, user, personName, v, null);
            if (lateEntry) {
                ClaimController.audit("LATE_ENTRY", sheet, user, personName, v, null);
            }
            Rollup.record(ctx, sheet, before, Rollup.snapshot(sheet));
            ctx.status(201).json(out);
        }
    }

    public record QuickAddRequest(String name, String amount) {
    }
}
