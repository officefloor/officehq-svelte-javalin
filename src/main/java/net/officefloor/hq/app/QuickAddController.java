package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The quick-add bar: a name and an amount make a DRAFT claim with that amount, dated the sheet's entry date while set, otherwise its
 * today, with an empty note, for the person of that name (compared without regard to case). When
 * no one on the sheet has the name, the person is added first with grade A. Every rule of adding a
 * person and adding a claim applies, and the whole quick-add is one change: when any part is
 * refused nothing is stored and nothing is written to the audit file.
 *
 * <p>The audit records are those of the two changes, in order: PERSON_ADDED and its rollup lines
 * (when the person is new), then CLAIM_ADDED and its rollup lines.
 */
public final class QuickAddController {

    private static final String DEFAULT_GRADE = "A";

    private QuickAddController() {
    }

    record Result(PersonController.Person person, // the person the claim is for
            boolean personAdded, // whether the quick-add added the person
            ClaimController.Claim claim) {
    }

    /** POST /api/sheets/{id}/quick-add {name, amount} — add a draft claim by the person's name. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String name = PersonController.name(body.get("name"));
        BigDecimal amount = ClaimController.amount(body.get("amount"));
        Result result = Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, sheet);
            List<String> lines = new ArrayList<>();
            PersonController.Person person = PersonController.findByName(c, sheet, name);
            boolean personAdded = person == null;
            if (personAdded) {
                person = PersonController.insert(c, sheet, name, DEFAULT_GRADE);
                lines.addAll(Rollup.withLines(PersonController.addedLine(sheet, user, person), c, sheet, user, before));
                before = Rollup.now(c, sheet);
            }
            ClaimController.Fields f = new ClaimController.Fields(amount, SettingsController.entryDefault(c, sheet), "");
            ClaimController.Claim claim = ClaimController.insert(c, sheet, user, person.id(), f);
            lines.addAll(Rollup.withLines(ClaimController.addedLines(f, claim, sheet, user, person.name()), c, sheet, user, before));
            Audit.recordAndCommit(c, lines);
            return new Result(person, personAdded, claim);
        });
        ctx.status(201).json(result);
    }
}
