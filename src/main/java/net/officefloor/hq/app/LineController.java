package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A DRAFT claim's lines: a label, a whole quantity (at least 1) and a unit amount (two decimals).
 * A claim with lines has as its amount the quantities times the unit amounts, added up.
 */
public final class LineController {

    private static final Pattern QTY = Pattern.compile("\\d+");
    private static final Pattern UNIT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private LineController() {
    }

    /**
     * POST /api/sheets/{id}/claims/{claimId}/lines with body {"label", "qty", "unit"}: adds a line to a
     * DRAFT claim, sets its amount to its lines' total, counts as an edit of it, and writes
     * CLAIM_LINE_ADDED naming the claim with its new amount, ending label=&lt;label&gt; qty=&lt;qty&gt;
     * unit=&lt;unit&gt;. Returns {"claim", "lines"}. Refused (400) for an empty label, a quantity not a
     * whole number of at least 1 or a unit amount not a number with up to two decimals; (409) for a
     * claim not a DRAFT or whose due-by is inside a closed period; (423) while another user's editor
     * holds it; (404) for no such claim.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        LineRequest req = ctx.bodyAsClass(LineRequest.class);
        String label = req == null || req.label() == null ? "" : req.label().trim().replaceAll("\\s+", " ");
        String qtyText = req == null || req.qty() == null ? "" : req.qty().trim();
        String unitText = req == null || req.unit() == null ? "" : req.unit().trim();
        if (label.isEmpty()) {
            throw new BadRequestResponse("a line needs a label");
        }
        if (!QTY.matcher(qtyText).matches() || qtyText.length() > 9 || Integer.parseInt(qtyText) < 1) {
            throw new BadRequestResponse("a line's quantity must be a whole number of at least 1");
        }
        if (!UNIT.matcher(unitText).matches()) {
            throw new BadRequestResponse("a line's unit amount must be a number with up to two decimals");
        }
        int qty = Integer.parseInt(qtyText);
        BigDecimal unit = new BigDecimal(unitText).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            long personId;
            LocalDate date;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, status, claim_date, due_by, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such claim");
                    }
                    personId = rs.getLong(1);
                    String status = rs.getString(2);
                    date = rs.getDate(3).toLocalDate();
                    ClaimController.refuseIfClosed(c, sheet, rs.getDate(4).toLocalDate());
                    ClaimController.refuseIfLockedByOther(c, rs.getString(5), user);
                    if (!status.equals("DRAFT")) {
                        c.rollback();
                        throw new ConflictResponse("a " + status + " claim cannot have lines added");
                    }
                }
            }
            PersonController.refuseIfRetired(c, sheet, personId, date);
            Rollup.Snapshot before = Rollup.take(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, claimId);
                ps.setString(3, label);
                ps.setInt(4, qty);
                ps.setBigDecimal(5, unit);
                ps.executeUpdate();
            }
            BigDecimal total = total(c, sheet, claimId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, total);
                ps.setString(2, user);
                ps.setLong(3, claimId);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            String[] fields = ClaimController.claimFields(c, sheet, claimId);
            fields = java.util.Arrays.copyOf(fields, fields.length + 6);
            fields[fields.length - 6] = "label";
            fields[fields.length - 5] = label;
            fields[fields.length - 4] = "qty";
            fields[fields.length - 3] = Integer.toString(qty);
            fields[fields.length - 2] = "unit";
            fields[fields.length - 1] = unit.toPlainString();
            Audit.commit(c, sheet, user, before, Audit.line("CLAIM_LINE_ADDED", sheet, user, fields));
            ctx.json(Map.of("claim", ClaimController.find(c, sheet, claimId),
                    "lines", bySheet(c, sheet).getOrDefault(claimId, List.of())));
        }
    }

    /** Whether the claim has any lines. */
    static boolean hasLines(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM claim_line WHERE sheet_id = ? AND claim_id = ? LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The claim's lines' quantities times unit amounts, added up. */
    private static BigDecimal total(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(SUM(qty * unit), 0) FROM claim_line WHERE sheet_id = ? AND claim_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBigDecimal(1).setScale(2);
            }
        }
    }

    /** Every claim's lines on a sheet, by claim id, each oldest first: {@code <label> <qty> x <unit>}. */
    public static Map<Long, List<String>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT claim_id, label, qty, unit FROM claim_line WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(
                            rs.getString(2) + " " + rs.getInt(3) + " x " + rs.getBigDecimal(4).setScale(2).toPlainString());
                }
            }
        }
        return out;
    }

    /** Body of a line. */
    public record LineRequest(String label, String qty, String unit) {
    }
}
