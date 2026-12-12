package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The void reasons of a sheet: texts, each at most once. While the list is not empty, voiding a claim
 * needs a reason chosen from it ({@link #refuseBadReason}); the claim keeps the reason it was voided with.
 */
public final class VoidReasonController {

    private VoidReasonController() {
    }

    /**
     * GET /api/sheets/{id}/void-reasons — the sheet's void reasons in the order they were added, each
     * with the count of VOID claims voided with it: [{reason, count}].
     */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT r.reason, (SELECT COUNT(*) FROM claim cl WHERE cl.sheet_id = r.sheet_id "
                                + "AND cl.status = 'VOID' AND cl.void_reason = r.reason) "
                                + "FROM void_reason r WHERE r.sheet_id = ? ORDER BY r.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("reason", rs.getString(1));
                    m.put("count", rs.getLong(2));
                    list.add(m);
                }
            }
        }
        ctx.json(list);
    }

    /** POST /api/sheets/{id}/void-reasons {reason} — adds a reason; a blank or repeated one is refused. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String reason = text(ctx.bodyAsClass(Map.class).get("reason"));
        if (reason.isEmpty()) {
            throw new BadRequestResponse("A void reason is required");
        }
        if (reason.length() > 200) {
            throw new BadRequestResponse("The void reason is too long");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // Locks the sheet row so two additions of the same reason cannot both insert.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("Load the sheet first");
                    }
                }
            }
            if (reasonsOf(c, sheet).contains(reason)) {
                throw new ConflictResponse("That reason is already on the list", Map.of("reason", "DUPLICATE"));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO void_reason (sheet_id, reason) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, reason);
                ps.executeUpdate();
            }
            Audit.change("VOID_REASON_ADDED", sheet, user, "reason=" + reason);
            c.commit();
        }
        ctx.json(Map.of("reason", reason, "count", 0));
    }

    /** The sheet's void reasons, in the order they were added. */
    static List<String> reasonsOf(Connection c, String sheet) throws SQLException {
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

    /**
     * The reason a void is given, checked against the sheet's list: while the list is not empty, one
     * from it is required; while it is empty, none is kept. Answers the reason to keep (null for none).
     */
    static String refuseBadReason(Connection c, String sheet, String reason) throws SQLException {
        List<String> reasons = reasonsOf(c, sheet);
        if (reasons.isEmpty()) {
            return null;
        }
        if (reason == null || reason.isBlank()) {
            throw new ConflictResponse("A reason from the sheet's list is required to void a claim",
                    Map.of("reason", "NEEDS_VOID_REASON"));
        }
        if (!reasons.contains(reason.trim())) {
            throw new ConflictResponse("That reason is not on the sheet's list", Map.of("reason", "NEEDS_VOID_REASON"));
        }
        return reason.trim();
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
