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
 * The sheet's void reasons: a list of texts, in the order added. While the list is not empty a
 * claim can be voided only with a reason chosen from it ({@link ClaimController#changeStatus}). A
 * blank reason, or one already on the list, is refused.
 */
public final class VoidReasonController {

    private VoidReasonController() {
    }

    record VoidReasonInput(String reason) {
    }

    record VoidReason(String reason) {
    }

    /** GET /api/sheets/{id}/void-reasons -> [{reason}] in the order added. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(reasons(c, sheet).stream().map(VoidReason::new).toList());
        }
    }

    /** POST /api/sheets/{id}/void-reasons {reason} -> {reason}; blank or repeated is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        VoidReasonInput in = ctx.body().isBlank() ? null : ctx.bodyAsClass(VoidReasonInput.class);
        String reason = normalise(in == null ? null : in.reason());
        if (reason.isEmpty()) {
            throw new BadRequestResponse("a void reason must not be blank");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                List<String> list = reasons(c, sheet);
                if (list.contains(reason)) {
                    throw new ConflictResponse("that reason is already on the list");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO void_reason (sheet_id, reason, position) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, reason);
                    ps.setLong(3, list.size());
                    ps.executeUpdate();
                }
                Audit.record("VOID_REASON_ADDED sheet=" + sheet + " by=" + user + " reason=" + reason);
            }
        }
        ctx.json(new VoidReason(reason));
    }

    /** A reason as kept: trimmed, inner runs of white space made one space; "" for none. */
    static String normalise(String reason) {
        return reason == null ? "" : reason.trim().replaceAll("\\s+", " ");
    }

    /** The sheet's void reasons now, in the order added. */
    static List<String> reasons(Connection c, String sheet) throws SQLException {
        List<String> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT reason FROM void_reason WHERE sheet_id = ? ORDER BY position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(rs.getString(1));
                }
            }
        }
        return list;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
