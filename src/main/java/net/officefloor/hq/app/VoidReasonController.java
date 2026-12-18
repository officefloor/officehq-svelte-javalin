package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's void reasons. While the list is not empty, voiding a claim needs one of them (see
 * {@link ClaimController#changeStatus}).
 */
public final class VoidReasonController {

    private VoidReasonController() {
    }

    /** The request body of a void reason. */
    public record VoidReasonBody(String reason) {
    }

    /** GET /api/sheets/{id}/void-reasons — the sheet's void reasons, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(reasons(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/void-reasons — add a void reason (trimmed). Refused, writing nothing: a
     * blank reason (400); one already on the list (409).
     */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        VoidReasonBody body = ctx.bodyAsClass(VoidReasonBody.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("type a reason");
        }
        if (reason.length() > 500) {
            throw new BadRequestResponse("the reason is too long");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet);
            c.setAutoCommit(false);
            try {
                if (reasons(c, sheet).contains(reason)) {
                    throw new ConflictResponse(reason + " is already a void reason");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO void_reason (sheet_id, reason, seq) VALUES (?, ?, "
                                + "(SELECT COALESCE(MAX(seq), 0) + 1 FROM void_reason WHERE sheet_id = ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, reason);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Audit.record("VOID_REASON_ADDED sheet=" + sheet + " by=" + user + " reason=" + reason);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(reasons(c, sheet));
        }
    }

    /** The sheet's void reasons, in the order they were added. */
    static List<String> reasons(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT reason FROM void_reason WHERE sheet_id = ? ORDER BY seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }
}
