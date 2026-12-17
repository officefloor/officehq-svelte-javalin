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
import java.util.Map;

/**
 * The sheet's void reasons. A reason is added to the list (VOID_REASON_ADDED reason=<text>); a blank
 * one (400) or one already on it (409) is refused and writes nothing. While the list is not empty,
 * voiding a claim needs a reason chosen from it, kept on the claim and ending its CLAIM_VOIDED line.
 */
public final class VoidReasonController {

    private static final int MAX_LENGTH = 200;

    private VoidReasonController() {
    }

    /** GET /api/sheets/{id}/void-reasons — the sheet's void reasons, in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        try (Connection c = Database.read(ctx, sheet)) {
            ctx.json(reasons(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/void-reasons {reason} — add a reason to the sheet's list. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.body().isBlank() ? Map.of() : ctx.bodyAsClass(Map.class);
        Object raw = body.get("reason");
        String reason = raw == null ? "" : raw.toString().strip();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("a void reason cannot be blank");
        }
        if (reason.length() > MAX_LENGTH) {
            throw new BadRequestResponse("a void reason is at most " + MAX_LENGTH + " characters");
        }
        Database.transaction(c -> {
            Rollup.before(c, sheet); // the sheet must exist; locks it
            if (reasons(c, sheet).contains(reason)) {
                throw new ConflictResponse("that reason is already on the list");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO sheet_void_reason (sheet_id, reason) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, reason);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, Audit.change("VOID_REASON_ADDED", sheet, user, "reason=" + reason));
            return null;
        });
        ctx.status(201).json(Map.of("reason", reason));
    }

    /** The sheet's void reasons, in the order they were added. */
    static List<String> reasons(Connection c, String sheet) throws SQLException {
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

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
