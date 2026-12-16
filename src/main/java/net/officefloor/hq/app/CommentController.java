package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A claim's comments: each kept with the user who wrote it and the sheet's today then. */
public final class CommentController {

    private CommentController() {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/comments with body {"text"}: adds a comment to the claim
     * and writes COMMENT_ADDED naming the claim, ending text=&lt;text&gt;. Returns the claim's comment
     * lines. Refused (400) for an empty comment; (404) for no such claim.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        CommentRequest req = ctx.bodyAsClass(CommentRequest.class);
        String text = req == null || req.text() == null ? "" : req.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("a comment needs text");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            String[] fields = ClaimController.claimFields(c, sheet, claimId); // 404 when no such claim
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_comment (sheet_id, claim_id, by_user, comment_date, text) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setString(3, user);
                ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
                ps.setString(5, text);
                ps.executeUpdate();
            }
            fields = java.util.Arrays.copyOf(fields, fields.length + 2);
            fields[fields.length - 2] = "text";
            fields[fields.length - 1] = text;
            Audit.commit(c, sheet, user, before, Audit.line("COMMENT_ADDED", sheet, user, fields));
            ctx.json(bySheet(c, sheet).getOrDefault(claimId, List.of()));
        }
    }

    /** Every claim's comment lines on a sheet, by claim id, each oldest first: {@code <user> on <date>: <text>}. */
    public static Map<Long, List<String>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, by_user, comment_date, text FROM claim_comment WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(
                            rs.getString(2) + " on " + rs.getDate(3).toLocalDate() + ": " + rs.getString(4));
                }
            }
        }
        return out;
    }

    /** Body of a comment. */
    public record CommentRequest(String text) {
    }
}
