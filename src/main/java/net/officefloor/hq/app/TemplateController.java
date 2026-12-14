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
 * The sheet's claim templates: a name, an amount and a note. A template is saved from a form
 * (TEMPLATE_SAVED); a blank name, or an amount (or note) the claim form would refuse, is refused.
 * Saving a name again replaces that template. A person's claim is added from a template as a DRAFT
 * with the template's amount and note at that moment, dated like a claim with no date, by every rule
 * of the claim form ({@link ClaimController#insert}); the claim keeps its own copy, so changing the
 * template later leaves it as it is.
 */
public final class TemplateController {

    private TemplateController() {
    }

    record TemplateInput(String name, String amount, String note) {
    }

    record Template(String name, String amount, String note) {
    }

    record FromTemplateInput(String template) {
    }

    /** GET /api/sheets/{id}/templates -> [{name, amount, note}] in the order first saved. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(templates(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/templates {name, amount, note} -> {name, amount, note}. */
    public static void save(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        TemplateInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(TemplateInput.class);
        String name = in == null || in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a template needs a name");
        }
        if (name.length() > 600) {
            throw new BadRequestResponse("a template name is at most 600 characters");
        }
        // The claim form's own rules: a template holds only what the form would add.
        ClaimController.Valid v = ClaimController.valid(
                new ClaimController.ClaimInput(in.amount(), "", in.note(), ""), sheet);
        if (v.note().length() > 2000) {
            throw new BadRequestResponse("a note is at most 2000 characters");
        }
        Template t = new Template(name, ClaimController.money(v.amount()), v.note());
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                int updated;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE claim_template SET amount = ?, note = ? WHERE sheet_id = ? AND name = ?")) {
                    ps.setBigDecimal(1, v.amount());
                    ps.setString(2, v.note());
                    ps.setString(3, sheet);
                    ps.setString(4, name);
                    updated = ps.executeUpdate();
                }
                if (updated == 0) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO claim_template (sheet_id, name, amount, note, position) "
                                    + "VALUES (?, ?, ?, ?, (SELECT COUNT(*) FROM claim_template WHERE sheet_id = ?))")) {
                        ps.setString(1, sheet);
                        ps.setString(2, name);
                        ps.setBigDecimal(3, v.amount());
                        ps.setString(4, v.note());
                        ps.setString(5, sheet);
                        ps.executeUpdate();
                    }
                }
                Audit.record("TEMPLATE_SAVED sheet=" + sheet + " by=" + user + " name=" + t.name()
                        + " amount=" + t.amount() + " note=" + t.note());
            }
        }
        ctx.json(t);
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/claims/template {template} -> claim: a DRAFT with the
     * template's amount and note now, no date (so the entry date, else the sheet's today).
     */
    public static void addClaim(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        FromTemplateInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(FromTemplateInput.class);
        String name = in == null || in.template() == null ? "" : in.template().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("pick a template");
        }
        Template t;
        try (Connection c = Database.dataSource().getConnection()) {
            t = templates(c, sheet).stream().filter(x -> x.name().equals(name)).findFirst()
                    .orElseThrow(() -> new NotFoundResponse("no such template"));
        }
        ClaimController.Valid v = ClaimController.valid(
                new ClaimController.ClaimInput(t.amount(), "", t.note(), ""), sheet);
        ClaimController.insert(ctx, user, sheet, personId, v);
    }

    static List<Template> templates(Connection c, String sheet) throws SQLException {
        List<Template> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal amount = rs.getBigDecimal(2);
                    list.add(new Template(rs.getString(1), ClaimController.money(amount), rs.getString(3)));
                }
            }
        }
        return list;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
