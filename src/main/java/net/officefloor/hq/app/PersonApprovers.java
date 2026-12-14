package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A person's approver: a user name who may approve or reject the person's PENDING claims as a
 * steward may (the four-eyes rules still apply: the opener and the last editor may not approve).
 */
public final class PersonApprovers {

    private PersonApprovers() {
    }

    /** The approver form: the user name (blank: none). */
    public record ApproverForm(String user) {
    }

    /** The approvers of the sheet's people, by person id (only those who have one). */
    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(approversOf(c, sheet));
        }
    }

    /**
     * Set the person's approver (blank clears it): refused (404) for a person not on the sheet.
     * Answers with the sheet's approvers.
     */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("personId", Long.class).get();
        ApproverForm form = ctx.bodyAsClass(ApproverForm.class);
        String approver = form == null || form.user() == null ? "" : form.user().trim();
        if (approver.length() > 200) {
            throw new BadRequestResponse("An approver's name is at most 200 characters");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            String name = nameOf(c, sheet, id);
            if (name == null) {
                throw new NotFoundResponse("No such person on this sheet");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE person SET approver = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setString(1, approver.isEmpty() ? null : approver);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.change("APPROVER_SET", sheet, user, "name=" + name, "user=" + approver);
            ctx.json(approversOf(c, sheet));
        });
    }

    /** Whether the user is the approver of the person. */
    static boolean isApprover(Connection c, String sheet, String user, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT approver FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && user.equals(rs.getString(1));
            }
        }
    }

    private static Map<Long, String> approversOf(Connection c, String sheet) throws SQLException {
        Map<Long, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, approver FROM person WHERE sheet_id = ? AND approver IS NOT NULL ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), rs.getString(2));
                }
            }
        }
        return out;
    }

    private static String nameOf(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
