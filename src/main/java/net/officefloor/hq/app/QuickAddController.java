package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The quick-add bar: a name and an amount make a DRAFT claim dated the sheet's entry date (while set) or today with an empty
 * note for the named person, who is added first with grade A when the name is not on the sheet.
 */
public final class QuickAddController {

    private QuickAddController() {
    }

    /**
     * POST /api/sheets/{id}/quick-add {name, amount} — one change: the person and the claim are
     * checked by the same rules as their forms before anything is written, so a refusal leaves no
     * new person behind. Answers {person, claim, created}.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        Map<String, Object> claimInput = new HashMap<>();
        claimInput.put("amount", body.get("amount"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.Snapshot before = Rollup.before(c, sheet);
                ClaimController.Fields f = ClaimController.fields(claimInput, c, sheet);
                Map<String, Object> person = PersonController.findByName(c, sheet, name);
                boolean created = person == null;
                // The claim's period is the one its due-by would fall in: a new person is of the sheet's default grade.
                String grade = SettingsController.defaultGrade(c, sheet);
                PeriodController.refuseIfClosed(c, sheet, created
                        ? HolidayController.addBusinessDays(c, sheet, f.date(), SettingsController.termsOf(c, sheet, grade, SheetController.today(c, sheet)))
                        : ClaimController.dueByFor(c, sheet, ((Number) person.get("id")).longValue(), f.date()));
                if (!created) {
                    PersonController.refuseIfRetired(c, sheet, ((Number) person.get("id")).longValue(), f.date());
                }
                if (created) {
                    person = PersonController.insert(c, sheet, user, name, grade);
                    Rollup.audit(c, sheet, user, before);
                    before = Rollup.before(c, sheet);
                }
                long personId = ((Number) person.get("id")).longValue();
                Map<String, Object> claim = ClaimController.insert(c, sheet, user, personId,
                        (String) person.get("name"), f);
                Rollup.audit(c, sheet, user, before);
                c.commit();
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("person", person);
                result.put("claim", claim);
                result.put("created", created);
                ctx.json(result);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
