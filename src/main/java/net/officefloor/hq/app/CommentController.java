package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A claim's comments: any claim may be commented, each comment kept with the user who wrote it and
 * the sheet's today when it was written, shown oldest first as {@code <user> on <date>: <text>}.
 * An empty comment is refused; a viewer, an archived sheet and the as-of view refuse it like any
 * change (the before-handlers in {@link Application}).
 */
public final class CommentController {

    static final int COMMENT_MAX = 1000;

    private CommentController() {
    }

    /** Body of POST .../claims/{claimId}/comments. */
    public record CommentRequest(String text) {
    }

    /** GET /api/sheets/{id}/comments — every claim's comment lines, by claim id, oldest first. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        Map<Long, List<String>> by = new LinkedHashMap<>();
        try (Connection c = AsOf.connection(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT m.claim_id, m.by_user, m.on_date, m.body FROM claim_comment m "
                             + "JOIN claim k ON k.id = m.claim_id WHERE k.sheet_id = ? ORDER BY m.id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    by.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(line(rs));
                }
            }
        }
        ctx.json(by);
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/comments — add a comment to a claim. Answers the
     * claim's comment lines, oldest first. An empty comment is refused and writes nothing.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        CommentRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(CommentRequest.class);
        String text = body == null || body.text() == null ? "" : body.text().strip();
        if (text.isEmpty()) {
            throw new BadRequestResponse("A comment needs some text");
        }
        if (text.length() > COMMENT_MAX) {
            throw new BadRequestResponse("A comment is at most " + COMMENT_MAX + " characters");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            ClaimController.Claim claim;
            try (PreparedStatement ps = c.prepareStatement("SELECT " + ClaimController.CLAIM_COLUMNS
                    + " FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such claim");
                    }
                    claim = ClaimController.claimOf(rs);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_comment (claim_id, by_user, on_date, body) VALUES (?, ?, ?, ?)")) {
                ps.setLong(1, id);
                ps.setString(2, user);
                ps.setDate(3, Date.valueOf(SheetController.today(c, sheet)));
                ps.setString(4, text);
                ps.executeUpdate();
            }
            String entry = ClaimController.auditEntry("COMMENT_ADDED", sheet, user,
                    ClaimController.personName(c, sheet, claim.personId()), new BigDecimal(claim.amount()),
                    LocalDate.parse(claim.date()), claim.number()) + " text=" + text;
            List<String> lines = of(c, id);
            Audit.commitAndRecord(c, entry);
            ctx.status(201).json(lines);
        }
    }

    /** The claim's comment lines, oldest first. */
    static List<String> of(Connection c, long claimId) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, by_user, on_date, body FROM claim_comment WHERE claim_id = ? ORDER BY id")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.add(line(rs));
                }
            }
        }
        return lines;
    }

    private static String line(ResultSet rs) throws SQLException {
        return rs.getString(2) + " on " + rs.getDate(3).toLocalDate() + ": " + rs.getString(4);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
