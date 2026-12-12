package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.SQLException;

/**
 * The quick-add bar: a name and an amount make a DRAFT claim, dated the sheet's entry date (its
 * today when there is none) with an empty
 * note, for the person of that name — who is first added with the sheet's default grade (A when blank) when the sheet has no one of
 * that name. The whole quick-add is one transaction, and the claim is checked before the person is
 * added, so a refusal leaves no new person behind and writes nothing to the audit file.
 */
public final class QuickAddController {

    private QuickAddController() {
    }

    public record QuickAddInput(String name, String amount) {
    }

    /** The claim made, and its person; {@code personAdded} tells whether the person was new. */
    public record QuickAdded(PersonController.Person person, boolean personAdded, ClaimController.Claim claim) {
    }

    /** POST /api/sheets/{id}/quick-add — adds a claim for a person named by their name. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        QuickAddInput body = ctx.bodyAsClass(QuickAddInput.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        ClaimController.ClaimInput claimInput = new ClaimController.ClaimInput(body.amount(), "", "", "", null);
        QuickAdded added = Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when the sheet does not exist; locks it for the whole quick-add
            ClaimController.Valid valid = ClaimController.check(c, sheet, claimInput);
            PersonController.Person person = PersonController.byName(c, sheet, name);
            boolean personAdded = person == null;
            String newGrade = SettingController.defaultGrade(c, sheet);
            // Refused before a new person is added when the claim's due-by would fall in a closed
            // period: a new person has no terms of their own, so theirs are their grade's on the sheet's today.
            PeriodController.requireOpen(c, sheet, personAdded
                    ? HolidayController.dueBy(c, sheet, valid.date(),
                            SettingController.values(c, sheet).terms(newGrade, SheetController.today(c, sheet)))
                    : ClaimController.dueByFor(c, sheet, person.id(), valid.date()));
            if (personAdded) {
                person = PersonController.insert(c, sheet, by, name, newGrade);
            }
            ClaimController.Claim claim = ClaimController.insert(c, sheet, by, person.id(), claimInput);
            return new QuickAdded(person, personAdded, claim);
        });
        ctx.status(201).json(added);
    }
}
