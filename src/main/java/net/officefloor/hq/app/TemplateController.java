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
 * The sheet's claim templates: a name, an amount and a note. A person's claim can be made from one: it copies
 * the template's amount and note as they are then, so a later change of the template alters no claim.
 */
public final class TemplateController {

    /** An amount the claim form takes without naming a claim it corrects: 0 or more, up to two decimals. */
    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private TemplateController() {
    }

    record SaveTemplate(String sheet, String user, String name, String amount, String note) {
    }

    /** A template: its name, its amount (two decimals) and its note. */
    record Template(String name, String amount, String note) {
    }

    /** GET /api/sheets/{sheet}/templates -> [{name, amount, note}], in the order they were first saved. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Template> list = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? ORDER BY added_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Template(rs.getString(1), ClaimController.money(rs.getBigDecimal(2)), rs.getString(3)));
                }
            }
        }
        ctx.json(list);
    }

    /**
     * POST /api/templates {sheet, user, name, amount, note} -> the template. Saving a name already on the sheet
     * replaces that template. A blank name or an amount the claim form would refuse is refused (400).
     */
    public static void save(Context ctx) throws SQLException {
        SaveTemplate body = ctx.bodyAsClass(SaveTemplate.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A template needs a name");
        }
        if (name.length() > 255) {
            throw new BadRequestResponse("The name must be at most 255 characters");
        }
        String amountText = trimmed(body.amount());
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount must be a number of 0 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        String note = body.note() == null ? "" : body.note();
        if (note.length() > 2000) {
            throw new BadRequestResponse("The note must be at most 2000 characters");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // locks the sheet's row, so two saves of one name cannot both insert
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
                Audit.record("TEMPLATE_SAVED sheet=" + sheet + " by=" + user + " name=" + name
                        + " amount=" + ClaimController.money(amount) + " note=" + note);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(new Template(name, ClaimController.money(amount), note));
    }

    /** The sheet's template of that name as it is now; null when there is none. */
    static Template find(String sheet, String name) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT name, amount, note FROM claim_template WHERE sheet_id = ? AND name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Template(rs.getString(1), ClaimController.money(rs.getBigDecimal(2)), rs.getString(3)) : null;
            }
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
