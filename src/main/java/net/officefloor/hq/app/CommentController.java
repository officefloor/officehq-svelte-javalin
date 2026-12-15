package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * A claim's comments: free text written on a claim, each kept with the user who wrote it and the sheet's
 * today when it was written, listed in the order they were written. An empty comment is refused.
 */
public final class CommentController {

    private CommentController() {
    }

    /** A comment as the screen shows it: on which claim, by whom, on which day (YYYY-MM-DD) and its text. */
    record Comment(long id, long claimId, String by, String date, String text) {
    }

    /** A comment asked for: who writes it, on which sheet, and its text. */
    record AddComment(String sheet, String user, String text) {
    }

    /** GET /api/sheets/{sheet}/comments -> every comment on the sheet's claims, oldest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Comment> comments = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT m.id, m.claim_id, m.by_user, m.made_on, m.body FROM claim_comment m JOIN claim c ON c.id = m.claim_id"
                                + " WHERE c.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    comments.add(new Comment(rs.getLong(1), rs.getLong(2), rs.getString(3),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5)));
                }
            }
        }
        ctx.json(comments);
    }

    /**
     * POST /api/claims/{id}/comments {sheet, user, text} -> the comment. The text is trimmed; an empty one is
     * refused (400) and writes nothing.
     */
    public static void add(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        AddComment body = ctx.bodyAsClass(AddComment.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String text = trimmed(body.text());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (text.isEmpty()) {
            throw new BadRequestResponse("A comment needs some text");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            String personName;
            String amount;
            String date;
            String number;
            Date today;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT p.name, c.amount, c.claim_date, c.claim_number, s.today FROM claim c JOIN person p ON p.id = c.person_id"
                            + " JOIN sheet s ON s.id = c.sheet_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    personName = rs.getString(1);
                    amount = ClaimController.money(rs.getBigDecimal(2));
                    date = rs.getDate(3).toLocalDate().toString();
                    number = rs.getString(4);
                    today = rs.getDate(5);
                }
            }
            long commentId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_comment (claim_id, by_user, made_on, body) VALUES (?, ?, ?, ?)",
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, id);
                ps.setString(2, user);
                ps.setDate(3, today);
                ps.setString(4, text);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    commentId = keys.getLong(1);
                }
            }
            Audit.record("COMMENT_ADDED sheet=" + sheet + " by=" + user + " person=" + personName
                    + " amount=" + amount + " date=" + date + (number == null ? "" : " number=" + number)
                    + " text=" + text);
            c.commit();
            ctx.json(new Comment(commentId, id, user, today.toLocalDate().toString(), text));
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
