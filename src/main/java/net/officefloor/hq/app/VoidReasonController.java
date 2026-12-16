package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's void reasons. While the list is not empty, a claim is voided only with a reason chosen
 * from it ({@link ClaimController}), which the claim keeps.
 */
public final class VoidReasonController {

    private VoidReasonController() {
    }

    /** POST /api/sheets/{id}/void-reasons — body {@code {"reason"}}; a blank or repeated reason is refused. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = Audit.user(ctx);
        VoidReasonRequest body = ctx.bodyAsClass(VoidReasonRequest.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("Enter the void reason.");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // 404 when the sheet does not exist
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_void_reason (sheet_id, reason, by_user) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, reason);
                ps.setString(3, by);
                ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new BadRequestResponse(reason + " is already on the list of void reasons.");
                }
                throw e;
            }
            Audit.change("VOID_REASON_ADDED", sheet, by, "reason=" + reason);
            ctx.json(list(c, sheet));
        }
    }

    /** GET /api/sheets/{id}/void-reasons — the sheet's void reasons, in the order they were added. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            ctx.json(list(c, sheet));
        }
    }

    static List<String> list(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT reason FROM sheet_void_reason WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    public record VoidReasonRequest(String reason) {
    }
}
