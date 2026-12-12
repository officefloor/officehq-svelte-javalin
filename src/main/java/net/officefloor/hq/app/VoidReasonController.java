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
 * The sheet's void reasons: texts, each on the list once, in the order they were added. While the
 * list is not empty, voiding a claim needs a reason chosen from it, kept on the claim.
 */
public final class VoidReasonController {

    private VoidReasonController() {
    }

    public record VoidReasonInput(String reason) {
    }

    /** A reason on the list and how many VOID claims were voided with it. */
    public record VoidReason(String reason, int count) {
    }

    /** GET /api/sheets/{id}/void-reasons — the sheet's void reasons, in the order added, with their counts. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT r.reason, (SELECT COUNT(*) FROM claim cl WHERE cl.sheet_id = r.sheet_id"
                                + " AND cl.status = 'VOID' AND cl.void_reason = r.reason)"
                                + " FROM void_reason r WHERE r.sheet_id = ? ORDER BY r.added")) {
            ps.setString(1, sheet);
            List<VoidReason> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new VoidReason(rs.getString(1), rs.getInt(2)));
                }
            }
            ctx.json(out);
        }
    }

    /** POST /api/sheets/{id}/void-reasons — adds a reason; refused when blank (400) or already on the list (409). */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        VoidReasonInput body = ctx.bodyAsClass(VoidReasonInput.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().trim();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("A void reason needs a text");
        }
        Database.transaction(c -> {
            // Locks the sheet's row (404 when there is none), so reasons are added one at a time.
            Rollup.before(c, sheet);
            if (reasons(c, sheet).contains(reason)) {
                throw new ConflictResponse("That reason is already on the list");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO void_reason (sheet_id, reason) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, reason);
                ps.executeUpdate();
            }
            Audit.change("VOID_REASON_ADDED", sheet, by, "reason=" + reason);
            return null;
        });
        ctx.status(201).json(new VoidReason(reason, 0));
    }

    /** The sheet's void reasons, in the order they were added. */
    static List<String> reasons(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT reason FROM void_reason WHERE sheet_id = ? ORDER BY added")) {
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
