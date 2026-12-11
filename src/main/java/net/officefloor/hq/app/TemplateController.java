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
 * The sheet's claim templates: a name, an amount and a note. Saving a name again replaces that
 * template. A claim made from a template is a DRAFT claim with the template's amount and note as
 * they are at that moment, dated like a claim with no date, by every rule of the claim form; a
 * later change to the template does not alter it.
 */
public final class TemplateController {

    static final int NAME_MAX = 100;

    private TemplateController() {
    }

    /** A claim template on the sheet. */
    public record Template(String name, String amount, String note) {
    }

    /** Body of POST /api/sheets/{id}/templates. */
    public record TemplateRequest(String name, String amount, String note) {
    }

    /** Body of POST /api/sheets/{id}/people/{personId}/claims/from-template. */
    public record FromTemplateRequest(String name) {
    }

    /** GET /api/sheets/{id}/templates — the sheet's templates, by name. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            List<Template> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY name")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new Template(rs.getString(1), rs.getBigDecimal(2).toPlainString(), rs.getString(3)));
                    }
                }
            }
            ctx.json(out);
        }
    }

    /**
     * POST /api/sheets/{id}/templates — save a template, replacing the one of that name; a blank
     * name, or an amount or note the claim form would refuse, is refused.
     */
    public static void save(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        TemplateRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(TemplateRequest.class);
        if (body == null) {
            throw new BadRequestResponse("A name and an amount are required");
        }
        String name = body.name() == null ? "" : body.name().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A template needs a name");
        }
        if (name.length() > NAME_MAX) {
            throw new BadRequestResponse("A template name is at most " + NAME_MAX + " characters");
        }
        // The claim form's rules for an amount and a note; a template cannot name a settled claim to
        // correct, so a negative amount (a correction) is refused as the claim form would refuse it.
        ClaimController.Valid claim = ClaimController.valid(
                new ClaimController.ClaimRequest(body.amount(), null, body.note(), null, null, null));
        if (claim.amount().signum() < 0) {
            throw new BadRequestResponse("A template's amount cannot be negative");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            SheetController.entryDefault(c, sheet); // refuses an unknown sheet
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_template (sheet_id, name, amount, note) KEY (sheet_id, name) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setBigDecimal(3, claim.amount());
                ps.setString(4, claim.note());
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("TEMPLATE_SAVED", sheet, user, "name=" + name,
                    "amount=" + claim.amount().toPlainString(), "note=" + claim.note()));
            ctx.status(201).json(new Template(name, claim.amount().toPlainString(), claim.note()));
        }
    }

    /** POST /api/sheets/{id}/people/{personId}/claims/from-template — add a draft claim from a template. */
    public static void addClaim(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        FromTemplateRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(FromTemplateRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Choose a template");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            String amount;
            String note;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT amount, note FROM claim_template WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No template named " + name);
                    }
                    amount = rs.getBigDecimal(1).toPlainString();
                    note = rs.getString(2);
                }
            }
            ClaimController.Valid claim = ClaimController.valid(
                    new ClaimController.ClaimRequest(amount, null, note, null, null, null));
            try {
                ctx.status(201).json(ClaimController.addFor(c, sheet, user, personId, claim));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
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
