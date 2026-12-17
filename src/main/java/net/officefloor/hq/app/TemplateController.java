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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's claim templates. A template (a name, an amount and a note) is saved from a form
 * (TEMPLATE_SAVED name=<name> amount=<amount> note=<note>); a blank name, or an amount the claim
 * form would refuse, is refused (400) and writes nothing. Saving a name again replaces that
 * template. A claim made from a template ({@link ClaimController#fromTemplate}) copies its amount
 * and note at that moment; changing the template later leaves the claim as it is.
 */
public final class TemplateController {

    private static final Pattern SIGNED_AMOUNT = Pattern.compile("-?\\d+(\\.\\d{1,2})?");
    private static final int MAX_NAME = 200;
    private static final int MAX_NOTE = 2000;

    private TemplateController() {
    }

    record Template(String name, String amount, String note) {
    }

    /** GET /api/sheets/{id}/templates — the sheet's templates, by name. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(templates(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/templates {name, amount, note} — save a template, replacing one of that name. */
    public static void save(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("a template needs a name");
        }
        if (name.length() > MAX_NAME) {
            throw new BadRequestResponse("a template name is at most " + MAX_NAME + " characters");
        }
        String amountText = text(body.get("amount"));
        if (!SIGNED_AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("amount must be a number with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        if (amount.precision() > 14) {
            throw new BadRequestResponse("amount is too large");
        }
        // A negative amount is a correction, which must name the claim it corrects: a template cannot.
        if (amount.signum() < 0) {
            throw new BadRequestResponse("a template amount cannot be below zero");
        }
        String note = text(body.get("note"));
        if (note.length() > MAX_NOTE) {
            throw new BadRequestResponse("note is too long");
        }
        Template saved = new Template(name, amount.toPlainString(), note);
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO claim_template (sheet_id, name, amount, note) KEY (sheet_id, name) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setBigDecimal(3, amount);
                ps.setString(4, note);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("TEMPLATE_SAVED", sheet, user,
                    "name=" + name, "amount=" + saved.amount(), "note=" + note));
            return null;
        });
        ctx.json(saved);
    }

    /** The sheet's templates, by name. */
    static List<Template> templates(Connection c, String sheet) throws SQLException {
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

    /**
     * The claim form's body for a claim made from the named template as it is now: its amount and
     * note, and no date (the claim takes the default date); 404 when there is no such template.
     */
    static Map<String, Object> claimBody(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT amount, note FROM claim_template WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no template named " + name);
                }
                Map<String, Object> body = new HashMap<>();
                body.put("amount", rs.getBigDecimal(1).setScale(2).toPlainString());
                body.put("date", "");
                body.put("note", rs.getString(2));
                return body;
            }
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : raw.toString().strip();
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
