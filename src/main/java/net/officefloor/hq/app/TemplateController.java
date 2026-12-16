package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's claim templates: a name, an amount and a note. A template is refused for a blank name
 * or an amount the claim form would refuse; saving a name again replaces that template. A claim
 * added from a template is a DRAFT with the template's amount and note as they are at that moment,
 * added by every rule of the claim form ({@link ClaimController#add}); a later change to the
 * template does not alter it.
 */
public final class TemplateController {

    private TemplateController() {
    }

    /** POST /api/sheets/{id}/templates — body {@code {"name", "amount", "note"}}; saves (or replaces) the template. */
    public static void save(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        TemplateRequest body = ctx.bodyAsClass(TemplateRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter the template's name.");
        }
        if (name.length() > 255) {
            throw new BadRequestResponse("Enter a name of up to 255 characters.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            // The amount and note as the claim form would take them (no date, no correction).
            ClaimController.Valid v = ClaimController.valid(c, sheet,
                    new ClaimController.ClaimRequest(body.amount(), "", body.note(), ""));
            String amount = v.amount().setScale(2).toPlainString();
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_template (sheet_id, name, amount, note, by_user) KEY (sheet_id, name) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setBigDecimal(3, v.amount());
                ps.setString(4, v.note());
                ps.setString(5, by);
                ps.executeUpdate();
            }
            Audit.change("TEMPLATE_SAVED", sheet, by, "name=" + name, "amount=" + amount, "note=" + v.note());
            ctx.json(list(c, sheet));
        }
    }

    /** GET /api/sheets/{id}/templates — the sheet's templates, by name. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            ctx.json(list(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/claims/template — body {@code {"name"}}; adds a DRAFT
     * claim to the person with the named template's amount and note, dated like a claim with no date.
     */
    public static void addClaim(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        TemplateClaimRequest body = ctx.bodyAsClass(TemplateClaimRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Choose a template.");
        }
        Template t;
        try (Connection c = Database.dataSource().getConnection()) {
            t = find(c, sheet, name);
        }
        ClaimController.add(ctx, new ClaimController.ClaimRequest(t.amount(), "", t.note(), ""));
    }

    private static Template find(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No template named " + name + ".");
                }
                return new Template(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(), rs.getString(3));
            }
        }
    }

    static List<Template> list(Connection c, String sheet) throws SQLException {
        List<Template> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY name")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Template(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(), rs.getString(3)));
                }
            }
        }
        return out;
    }

    public record Template(String name, String amount, String note) {
    }

    public record TemplateRequest(String name, String amount, String note) {
    }

    public record TemplateClaimRequest(String name) {
    }
}
