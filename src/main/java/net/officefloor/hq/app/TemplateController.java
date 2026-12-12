package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's claim templates: a name (each on the sheet once), an amount and a note. Saving a name
 * again replaces its template. A claim made from a template is a DRAFT with the template's amount and
 * note as they are at that moment, added by every rule of the claim form; a later change to the
 * template does not alter it.
 */
public final class TemplateController {

    private TemplateController() {
    }

    public record TemplateInput(String name, String amount, String note) {
    }

    /** A template as sent to the screen; {@code amount} has two decimals. */
    public record Template(String name, String amount, String note) {
    }

    /** The name of the template to make a claim from. */
    public record FromTemplateInput(String name) {
    }

    /** GET /api/sheets/{id}/templates — the sheet's templates, in the order first saved. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY added")) {
            ps.setString(1, sheet);
            List<Template> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Template(rs.getString(1), ClaimController.money(rs.getBigDecimal(2)), rs.getString(3)));
                }
            }
            ctx.json(out);
        }
    }

    /**
     * POST /api/sheets/{id}/templates — saves a template, replacing one of the same name; refused
     * (400) when the name is blank or the amount is one the claim form would refuse.
     */
    public static void save(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        TemplateInput body = ctx.bodyAsClass(TemplateInput.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        String note = body == null || body.note() == null ? "" : body.note().trim();
        String amount = body == null || body.amount() == null ? "" : body.amount();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A template needs a name");
        }
        Template saved = Database.transaction(c -> {
            // Locks the sheet's row (404 when there is none), so templates are saved one at a time.
            Rollup.before(c, sheet);
            // The amount must be one the claim form takes for a claim that corrects nothing.
            BigDecimal value = ClaimController.check(c, sheet,
                    new ClaimController.ClaimInput(amount, "", note, "", "")).amount();
            int updated;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim_template SET amount = ?, note = ? WHERE sheet_id = ? AND name = ?")) {
                ps.setBigDecimal(1, value);
                ps.setString(2, note);
                ps.setString(3, sheet);
                ps.setString(4, name);
                updated = ps.executeUpdate();
            }
            if (updated == 0) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_template (sheet_id, name, amount, note) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setBigDecimal(3, value);
                    ps.setString(4, note);
                    ps.executeUpdate();
                }
            }
            Template t = new Template(name, ClaimController.money(value), note);
            Audit.change("TEMPLATE_SAVED", sheet, by, "name=" + t.name(), "amount=" + t.amount(), "note=" + t.note());
            return t;
        });
        ctx.status(201).json(saved);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/claims-from-template — adds a DRAFT claim for the person
     * with the template's amount and note now, dated like a claim with no date; refused as the claim
     * form refuses it, or (404) when there is no such template.
     */
    public static void addClaim(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        FromTemplateInput body = ctx.bodyAsClass(FromTemplateInput.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        ClaimController.Claim added = Database.transaction(c -> {
            ClaimController.ClaimInput input;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT amount, note FROM claim_template WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such template");
                    }
                    input = new ClaimController.ClaimInput(rs.getBigDecimal(1).toPlainString(), "", rs.getString(2), "", "", "");
                }
            }
            return ClaimController.insert(c, sheet, by, personId, input);
        });
        ctx.status(201).json(added);
    }
}
