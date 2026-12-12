package net.officefloor.hq.app;

import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * A person's approver: a user name who may approve or reject the person's PENDING claims as a
 * steward may (though the opener and the last editor still may not approve their own).
 */
public final class ApproverController {

    private ApproverController() {
    }

    /** The body of setting an approver: the user name (blank removes the approver). */
    public record ApproverInput(String user) {
    }

    /** A person's approver: the person's id and the user name. */
    public record Approver(long personId, String user) {
    }

    /** GET /api/sheets/{id}/approvers — every approver on the sheet. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(approvers(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/people/{personId}/approver — sets the person's approver (APPROVER_SET),
     * replacing any they had; a blank user removes it. Refused (409) on an archived sheet. Replies
     * with the sheet's approvers.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        String by = SessionController.user(ctx);
        ApproverInput body = ctx.body().isBlank() ? null : ctx.bodyAsClass(ApproverInput.class);
        String user = body == null || body.user() == null ? "" : body.user().trim();
        List<Approver> saved = Database.transaction(c -> {
            if (SheetController.archived(c, sheet)) {
                throw new ConflictResponse("An archived sheet cannot be changed");
            }
            PersonController.Person person = PersonController.person(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM person_approver WHERE person_id = ?")) {
                ps.setLong(1, personId);
                ps.executeUpdate();
            }
            if (!user.isEmpty()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_approver (sheet_id, person_id, user_name) VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, personId);
                    ps.setString(3, user);
                    ps.executeUpdate();
                }
            }
            Audit.change("APPROVER_SET", sheet, by, "name=" + person.name(), "user=" + user);
            return approvers(c, sheet);
        });
        ctx.json(saved);
    }

    /** Every approver on the sheet, in the order set. */
    static List<Approver> approvers(Connection c, String sheet) throws SQLException {
        List<Approver> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, user_name FROM person_approver WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Approver(rs.getLong(1), rs.getString(2)));
                }
            }
        }
        return out;
    }

    /** Whether {@code user} is the person's approver. */
    static boolean isApprover(Connection c, String sheet, long personId, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM person_approver WHERE sheet_id = ? AND person_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
