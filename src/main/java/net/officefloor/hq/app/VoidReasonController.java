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
 * The sheet's void reasons: while the list is not empty, voiding a claim needs one of them (see
 * {@link ClaimController#voidClaim}). A blank reason, or one already on the list, is refused.
 */
public final class VoidReasonController {

    private VoidReasonController() {
    }

    /**
     * POST /api/sheets/{id}/void-reasons with body {"reason"}: adds the trimmed reason; refused
     * (400) when blank, (409) when already on the list. Writes VOID_REASON_ADDED. Returns the list
     * with each reason's count.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        VoidReasonRequest req = ctx.bodyAsClass(VoidReasonRequest.class);
        String reason = req == null || req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("a void reason cannot be blank");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (reasons(c, sheet).contains(reason)) {
                c.rollback();
                throw new ConflictResponse("that reason is already on the list");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO void_reason (sheet_id, reason) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, reason);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("VOID_REASON_ADDED", sheet, user, "reason", reason));
            ctx.json(bySheet(c, sheet));
        }
    }

    /** The sheet's void reasons, in the order they were added. */
    public static List<String> reasons(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT reason FROM void_reason WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** Each reason on the list, in the order added, with how many VOID claims were voided with it. */
    public static List<VoidReason> bySheet(Connection c, String sheet) throws SQLException {
        List<VoidReason> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.reason, (SELECT COUNT(*) FROM claim c WHERE c.sheet_id = r.sheet_id"
                        + " AND c.status = 'VOID' AND c.void_reason = r.reason)"
                        + " FROM void_reason r WHERE r.sheet_id = ? ORDER BY r.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new VoidReason(rs.getString(1), rs.getInt(2)));
                }
            }
        }
        return out;
    }

    /** A reason on the list and the count of VOID claims voided with it. */
    public record VoidReason(String reason, int count) {
    }

    /** Body of a void reason add. */
    public record VoidReasonRequest(String reason) {
    }
}
