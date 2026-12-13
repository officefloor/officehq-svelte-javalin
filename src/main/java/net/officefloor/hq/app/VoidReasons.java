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
 * The sheet's list of void reasons. While it is not empty, voiding a claim needs a reason chosen from
 * it; the claim keeps the reason it was voided with.
 */
public final class VoidReasons {

    private VoidReasons() {
    }

    public record VoidReasonForm(String reason) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(of(c, sheet));
        }
    }

    /** Add a reason (trimmed); a blank one (400) or one already on the list (409) is refused. */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        VoidReasonForm form = ctx.bodyAsClass(VoidReasonForm.class);
        String reason = form == null || form.reason() == null ? "" : form.reason().trim();
        if (reason.isEmpty()) {
            throw new BadRequestResponse("A void reason cannot be blank");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (of(c, sheet).contains(reason)) {
                throw new ConflictResponse("The reason is already on the list");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO void_reason (sheet_id, reason) VALUES (?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, reason);
                ps.executeUpdate();
            }
            Audit.change("VOID_REASON_ADDED", sheet, user, "reason=" + reason);
            ctx.json(of(c, sheet));
        });
    }

    /** The sheet's void reasons, in the order they were added. */
    static List<String> of(Connection c, String sheet) throws SQLException {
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

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
