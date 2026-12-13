package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The claim templates of a sheet: a name, an amount and a note. Saving a name again replaces its
 * template; a claim made from a template is a DRAFT claim with the template's amount and note at
 * that moment, added by every rule of the claim form.
 */
public final class TemplateController {

    private TemplateController() {
    }

    /** GET /api/sheets/{id}/templates — the sheet's templates by name: [{name, amount, note}]. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY name")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(template(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(), rs.getString(3)));
                }
            }
        }
        ctx.json(list);
    }

    /**
     * POST /api/sheets/{id}/templates {name, amount, note} — saves a template, replacing one of the same
     * name; a blank name, or an amount or note the claim form would refuse, is refused.
     */
    public static void save(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A template name is required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("The template name is too long");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // Locks the sheet row so two saves of the same name cannot both insert.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("Load the sheet first");
                    }
                }
            }
            // The amount and note are checked as the claim form checks them (no correction is named).
            ClaimController.Fields f = ClaimController.fields(
                    Map.of("amount", text(body.get("amount")), "note", text(body.get("note"))), c, sheet);
            String amount = f.amount().setScale(2).toPlainString();
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_template (sheet_id, name, amount, note) KEY (sheet_id, name) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setBigDecimal(3, f.amount());
                ps.setString(4, f.note());
                ps.executeUpdate();
            }
            Audit.change("TEMPLATE_SAVED", sheet, user, "name=" + name, "amount=" + amount, "note=" + f.note());
            c.commit();
            ctx.json(template(name, amount, f.note()));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/claims/from-template {name} — adds a DRAFT claim with the
     * template's amount and note as they are now, dated like a claim with no date, by every rule of the
     * claim form.
     */
    public static void addClaim(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        long personId;
        try {
            personId = Long.parseLong(ctx.pathParam("personId").trim());
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such person");
        }
        String name = text(ctx.bodyAsClass(Map.class).get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("Choose a template");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Map<String, Object> body;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT amount, note FROM claim_template WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("No such template");
                    }
                    body = Map.of("amount", rs.getBigDecimal(1).setScale(2).toPlainString(), "note", rs.getString(2));
                }
            }
            ctx.json(ClaimController.add(c, sheet, user, personId, body));
        }
    }

    private static Map<String, Object> template(String name, String amount, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("amount", amount);
        m.put("note", note);
        return m;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
