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
 * The sheet's void reasons. While a sheet's list is not empty, a claim is voided only with a reason chosen
 * from it, which the claim keeps; the summary counts the VOID claims voided with each reason on the list.
 */
public final class VoidReasonController {

    private VoidReasonController() {
    }

    record AddVoidReason(String sheet, String user, String reason) {
    }

    /** A reason on the list and how many of the sheet's VOID claims were voided with it. */
    record VoidReason(String reason, int count) {
    }

    /** GET /api/sheets/{sheet}/void-reasons -> [{reason, count}], in the order they were added. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT r.reason, (SELECT COUNT(*) FROM claim k WHERE k.sheet_id = r.sheet_id AND k.status = 'VOID' "
                                + "AND k.void_reason = r.reason) FROM void_reason r WHERE r.sheet_id = ? ORDER BY r.added_seq")) {
            ps.setString(1, sheet);
            List<VoidReason> list = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new VoidReason(rs.getString(1), rs.getInt(2)));
                }
            }
            ctx.json(list);
        }
    }

    /** POST /api/void-reasons {sheet, user, reason} -> {reason}; a blank reason (400) or one already on the list (409) is refused. */
    public static void add(Context ctx) throws SQLException {
        AddVoidReason body = ctx.bodyAsClass(AddVoidReason.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String reason = trimmed(body.reason());
        if (reason.isEmpty()) {
            throw new BadRequestResponse("A void reason cannot be blank");
        }
        SheetController.today(sheet); // the sheet must exist
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.of(c, sheet); // locks the sheet's row, so two adds of one reason cannot both insert
                if (of(c, sheet).contains(reason)) {
                    throw new ConflictResponse("That reason is already on the list");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO void_reason (sheet_id, reason) VALUES (?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, reason);
                    ps.executeUpdate();
                }
                Audit.record("VOID_REASON_ADDED sheet=" + sheet + " by=" + user + " reason=" + reason);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("reason", reason));
    }

    /** The sheet's void reasons, in the order they were added. */
    static List<String> of(Connection c, String sheet) throws SQLException {
        List<String> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT reason FROM void_reason WHERE sheet_id = ? ORDER BY added_seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(rs.getString(1));
                }
            }
        }
        return list;
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
