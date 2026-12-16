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
 * The sheet's claim templates: a name, an amount and a note. A person's row adds a DRAFT claim from
 * one, with the template's amount and note at that moment, by every rule of the claim form.
 */
public final class TemplateController {

    private TemplateController() {
    }

    /**
     * POST /api/sheets/{id}/templates with body {"name", "amount", "note"}: saves the template under
     * its trimmed name, replacing one of that name. Refused (400) when the name is blank or the amount
     * is one the claim form would refuse. Writes TEMPLATE_SAVED. Returns the sheet's templates.
     */
    public static void save(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        TemplateRequest req = ctx.bodyAsClass(TemplateRequest.class);
        String name = req == null || req.name() == null ? "" : req.name().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a template needs a name");
        }
        ClaimController.ClaimRequest asClaim = new ClaimController.ClaimRequest(req.amount(), null, req.note(), null);
        BigDecimal amount = ClaimController.signedAmount(asClaim);
        ClaimController.corrects(asClaim, amount); // a negative amount without a claim it corrects is refused
        String note = req.note() == null ? "" : req.note().strip();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            int updated;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim_template SET amount = ?, note = ? WHERE sheet_id = ? AND name = ?")) {
                ps.setBigDecimal(1, amount);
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
                    ps.setBigDecimal(3, amount);
                    ps.setString(4, note);
                    ps.executeUpdate();
                }
            }
            Audit.commit(c, Audit.line("TEMPLATE_SAVED", sheet, user,
                    "name", name, "amount", amount.toPlainString(), "note", note));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/claims/from-template with body {"name"}: adds a DRAFT
     * claim with the template's amount and note as stored now, dated like a claim with no date, by
     * every rule of the claim form (404 when there is no such template). Returns the claim.
     */
    public static void addClaim(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        TemplateRequest req = ctx.bodyAsClass(TemplateRequest.class);
        String name = req == null || req.name() == null ? "" : req.name().strip();
        Template t;
        try (Connection c = Database.dataSource().getConnection()) {
            t = find(c, sheet, name);
        }
        if (t == null) {
            throw new NotFoundResponse("no template of that name");
        }
        ClaimController.add(ctx, sheet, user, personId,
                new ClaimController.ClaimRequest(t.amount(), null, t.note(), null, null, null));
    }

    private static Template find(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Template(rs.getString(1), rs.getBigDecimal(2).toPlainString(), rs.getString(3)) : null;
            }
        }
    }

    /** The sheet's templates, in the order first saved. */
    public static List<Template> bySheet(Connection c, String sheet) throws SQLException {
        List<Template> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Template(rs.getString(1), rs.getBigDecimal(2).toPlainString(), rs.getString(3)));
                }
            }
        }
        return out;
    }

    /** A template: its name, amount (two decimals) and note. */
    public record Template(String name, String amount, String note) {
    }

    /** Body of a template save ({"name", "amount", "note"}) or of a claim from one ({"name"}). */
    public record TemplateRequest(String name, String amount, String note) {
    }
}
