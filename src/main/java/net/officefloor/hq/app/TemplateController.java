package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The sheet's claim templates: a name, an amount and a note. A person's row adds a DRAFT claim from
 * one (see {@link ClaimController#fromTemplate}), copying its amount and note at that moment.
 */
public final class TemplateController {

    /** An amount the claim form takes without a correction: up to two decimals, not below zero. */
    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private TemplateController() {
    }

    /** A template as the front end sees it; the amount has two decimals. */
    public record Template(String name, String amount, String note) {
    }

    /** The request body of a template save. */
    public record TemplateBody(String name, String amount, String note) {
    }

    /** GET /api/sheets/{id}/templates — the sheet's templates, in the order first saved. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(templates(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/templates — save a template (name and note trimmed); saving a name again
     * replaces that template. Refused (400), writing nothing: a blank name; an amount the claim form
     * would refuse (not a number with up to two decimals, or below zero).
     */
    public static void save(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        TemplateBody body = ctx.bodyAsClass(TemplateBody.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        String rawAmount = body == null || body.amount() == null ? "" : body.amount().trim();
        String note = body == null || body.note() == null ? "" : body.note().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("type a name");
        }
        if (name.length() > 500 || note.length() > 2000) {
            throw new BadRequestResponse("the name or note is too long");
        }
        if (!AMOUNT.matcher(rawAmount).matches()) {
            throw new BadRequestResponse("the amount must be a number with up to two decimals, not below zero");
        }
        BigDecimal amount = new BigDecimal(rawAmount).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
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
                            "INSERT INTO claim_template (sheet_id, name, amount, note, seq) VALUES (?, ?, ?, ?, "
                                    + "(SELECT COALESCE(MAX(seq), 0) + 1 FROM claim_template WHERE sheet_id = ?))")) {
                        ps.setString(1, sheet);
                        ps.setString(2, name);
                        ps.setBigDecimal(3, amount);
                        ps.setString(4, note);
                        ps.setString(5, sheet);
                        ps.executeUpdate();
                    }
                }
                Audit.record("TEMPLATE_SAVED sheet=" + sheet + " by=" + user + " name=" + name
                        + " amount=" + amount.toPlainString() + " note=" + note);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(templates(c, sheet));
        }
    }

    /** The sheet's template of that name (trimmed), or null when it has none. */
    static Template template(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name == null ? "" : name.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? template(rs) : null;
            }
        }
    }

    /** The sheet's templates, in the order first saved. */
    static List<Template> templates(Connection c, String sheet) throws SQLException {
        List<Template> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(template(rs));
                }
            }
        }
        return out;
    }

    private static Template template(ResultSet rs) throws SQLException {
        return new Template(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(), rs.getString(3));
    }
}
