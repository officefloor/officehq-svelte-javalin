package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Review assignment: a steward (by role or by delegation) assigns a REVIEW claim to a user, who then reviews it.
 * A blank user, a claim in any other status, or anyone but a steward is refused, writing nothing.
 */
public final class ReviewAssignController {

    private ReviewAssignController() {
    }

    /** A claim's assignee as the screen shows it. */
    record Assignee(long claimId, String user) {
    }

    /** An assignment asked for: who asks, on which sheet, and the user to assign the claim to. */
    record Assign(String sheet, String user, String assignee) {
    }

    /** GET /api/sheets/{sheet}/review-assignees -> every claim's assignee on the sheet. */
    public static void list(Context ctx) throws SQLException {
        List<Assignee> list = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT a.claim_id, a.user_name FROM claim_review_assignee a JOIN claim c ON c.id = a.claim_id"
                                + " WHERE c.sheet_id = ? ORDER BY a.claim_id")) {
            ps.setString(1, ctx.pathParam("sheet"));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Assignee(rs.getLong(1), rs.getString(2)));
                }
            }
        }
        ctx.json(list);
    }

    /** POST /api/claims/{id}/review-assign {sheet, user, assignee} -> the assignee. A refusal writes nothing. */
    public static void assign(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        Assign body = ctx.bodyAsClass(Assign.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String assignee = trimmed(body.assignee());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (assignee.isEmpty()) {
            throw new BadRequestResponse("Type the user to assign the review to");
        }
        if (assignee.contains(" ")) {
            throw new BadRequestResponse("A user name has no spaces");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ConflictResponse("Only a steward can assign a review");
                }
                String personName;
                String amount;
                String date;
                String number;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, c.status, c.claim_date, c.claim_number, c.amount FROM claim c"
                                + " JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such claim on this sheet");
                        }
                        personName = rs.getString(1);
                        String status = rs.getString(2);
                        date = rs.getDate(3).toLocalDate().toString();
                        number = rs.getString(4);
                        amount = ClaimController.money(rs.getBigDecimal(5));
                        if (!"REVIEW".equals(status)) {
                            throw new ConflictResponse("Only a REVIEW claim can be assigned for review");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO claim_review_assignee (claim_id, user_name) KEY (claim_id) VALUES (?, ?)")) {
                    ps.setLong(1, id);
                    ps.setString(2, assignee);
                    ps.executeUpdate();
                }
                Audit.record("REVIEW_ASSIGNED sheet=" + sheet + " by=" + user + " person=" + personName
                        + " amount=" + amount + " date=" + date + (number == null ? "" : " number=" + number)
                        + " user=" + assignee);
                c.commit();
                ctx.json(new Assignee(id, assignee));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
