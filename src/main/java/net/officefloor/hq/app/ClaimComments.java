package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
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
 * A claim's comments: each kept with the user who wrote it and the sheet's today when it was
 * written, shown on the claim in the order they were written as {@code <user> on <date>: <text>}.
 */
public final class ClaimComments {

    private ClaimComments() {
    }

    public record CommentForm(String text) {
    }

    /** Every claim's comment lines on the sheet, by claim id (a claim with none is left out). */
    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            Map<Long, List<String>> out = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT claim_id, by_user, on_date, text FROM claim_comment WHERE sheet_id = ? ORDER BY seq")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                                .add(line(rs.getString(2), rs.getDate(3).toLocalDate(), rs.getString(4)));
                    }
                }
            }
            ctx.json(out);
        }
    }

    /**
     * Comment a claim (the text trimmed): written as COMMENT_ADDED naming the claim, ending
     * {@code text=<text>}; answers the claim's comment lines. Refused (400) for a blank text,
     * (404) for a claim not on the sheet.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        CommentForm form = ctx.bodyAsClass(CommentForm.class);
        String text = form == null || form.text() == null ? "" : form.text().trim();
        if (text.isEmpty()) {
            throw new BadRequestResponse("A comment cannot be blank");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            LocalDate today = SheetController.today(c, sheet);
            List<String> fields = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT p.name, cl.amount, cl.claim_date, cl.number FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    fields.add("person=" + rs.getString(1));
                    fields.add("amount=" + rs.getBigDecimal(2).setScale(2).toPlainString());
                    fields.add("date=" + rs.getDate(3).toLocalDate());
                    if (rs.getString(4) != null) {
                        fields.add("number=" + rs.getString(4));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_comment (sheet_id, claim_id, by_user, on_date, text) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setString(3, user);
                ps.setDate(4, Date.valueOf(today));
                ps.setString(5, text);
                ps.executeUpdate();
            }
            fields.add("text=" + text);
            Audit.change("COMMENT_ADDED", sheet, user, fields.toArray(String[]::new));
            ctx.json(of(c, sheet, id));
        });
    }

    /** A claim's comment lines, in the order they were written. */
    static List<String> of(Connection c, String sheet, long claimId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT by_user, on_date, text FROM claim_comment WHERE sheet_id = ? AND claim_id = ? ORDER BY seq")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(line(rs.getString(1), rs.getDate(2).toLocalDate(), rs.getString(3)));
                }
            }
        }
        return out;
    }

    private static String line(String user, LocalDate on, String text) {
        return user + " on " + on + ": " + text;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
