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
 * The sheet's void reasons: a list of short texts, each at most once (regardless of case). While
 * the list is not empty, voiding a claim of the sheet needs a reason chosen from it.
 */
public final class VoidReasonController {

    private VoidReasonController() {
    }

    static final int REASON_MAX = 50;

    /** A void reason on the sheet, and how many VOID claims were voided with it. */
    public record VoidReason(String reason, int voided) {
    }

    /** Body of POST /api/sheets/{id}/void-reasons. */
    public record VoidReasonRequest(String reason) {
    }

    /** GET /api/sheets/{id}/void-reasons — the sheet's void reasons in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = AsOf.connection(ctx, sheet)) {
            List<VoidReason> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT r.reason, (SELECT COUNT(*) FROM claim k WHERE k.sheet_id = r.sheet_id "
                            + "AND k.status = 'VOID' AND k.void_reason = r.reason) "
                            + "FROM void_reason r WHERE r.sheet_id = ? ORDER BY r.id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new VoidReason(rs.getString(1), rs.getInt(2)));
                    }
                }
            }
            ctx.json(out);
        }
    }

    /** POST /api/sheets/{id}/void-reasons — add a reason; a blank one or one already on the list is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        VoidReasonRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(VoidReasonRequest.class);
        String reason = body == null || body.reason() == null ? "" : body.reason().strip().replaceAll("\\s+", " ");
        if (reason.isEmpty()) {
            throw new BadRequestResponse("A void reason needs some text");
        }
        if (reason.length() > REASON_MAX) {
            throw new BadRequestResponse("A void reason is at most " + REASON_MAX + " characters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            if (reasons(c, sheet).stream().anyMatch(r -> r.equalsIgnoreCase(reason))) {
                c.rollback();
                throw new ConflictResponse(reason + " is already a void reason");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO void_reason (sheet_id, reason) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, reason);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("VOID_REASON_ADDED", sheet, user, "reason=" + reason));
            ctx.status(201).json(new VoidReason(reason, 0));
        }
    }

    /** The sheet's void reasons, in the order they were added. */
    static List<String> reasons(Connection c, String sheet) throws SQLException {
        List<String> reasons = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT reason FROM void_reason WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    reasons.add(rs.getString(1));
                }
            }
        }
        return reasons;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
