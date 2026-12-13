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
 * one with the template's amount and note as they are at that moment, by every rule of the claim
 * form (the date left blank); the claim keeps no link to the template.
 */
public final class ClaimTemplates {

    private ClaimTemplates() {
    }

    public record TemplateForm(String name, String amount, String note) {
    }

    public record Template(String name, String amount, String note) {
    }

    public record FromTemplateForm(String name) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(of(c, sheet));
        }
    }

    /**
     * Save a template (name trimmed; saving a name again replaces that template). A blank name, or an
     * amount the claim form would refuse (a template names no corrected claim, so a negative one too),
     * is refused (400).
     */
    public static void save(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        TemplateForm form = ctx.bodyAsClass(TemplateForm.class);
        String name = form == null || form.name() == null ? "" : form.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A template needs a name");
        }
        String note = form.note() == null ? "" : form.note().trim();
        // the claim form's own checks of an amount
        ClaimController.Valid v = ClaimController.validate(new ClaimController.ClaimForm(form.amount(), null, note), null);
        if (v.amount().signum() < 0) {
            throw new BadRequestResponse("A template's amount cannot be negative: a correction names the claim it corrects");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_template (sheet_id, name, amount, note) KEY (sheet_id, name) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setBigDecimal(3, v.amount());
                ps.setString(4, note);
                ps.executeUpdate();
            }
            Audit.change("TEMPLATE_SAVED", sheet, user, "name=" + name, "amount=" + money(v.amount()),
                    "note=" + note);
            ctx.json(of(c, sheet));
        });
    }

    /** Add a DRAFT claim for the person from a template, as the claim form adds one with no date. */
    public static void addClaim(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        FromTemplateForm form = ctx.bodyAsClass(FromTemplateForm.class);
        String name = form == null || form.name() == null ? "" : form.name().trim();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            Template t = find(c, sheet, name);
            if (t == null) {
                throw new NotFoundResponse("No such template on this sheet");
            }
            ClaimController.add(ctx, c, sheet, user, personId,
                    new ClaimController.ClaimForm(t.amount(), null, t.note()));
        });
    }

    private static Template find(Connection c, String sheet, String name) throws SQLException {
        for (Template t : of(c, sheet)) {
            if (t.name().equals(name)) {
                return t;
            }
        }
        return null;
    }

    /** The sheet's templates, in the order they were first saved. */
    static List<Template> of(Connection c, String sheet) throws SQLException {
        List<Template> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Template(rs.getString(1), money(rs.getBigDecimal(2)), rs.getString(3)));
                }
            }
        }
        return out;
    }

    private static String money(BigDecimal value) {
        return value.setScale(2).toPlainString();
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
