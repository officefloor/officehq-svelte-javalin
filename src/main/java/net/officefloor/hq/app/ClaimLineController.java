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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A DRAFT claim's lines: a label, a whole quantity of at least 1 and a unit amount with up to two decimals, listed
 * in the order they were added. A claim with lines takes as its amount the quantities times the unit amounts added
 * up. Adding a line counts as editing the claim: it is refused for a claim that is not a DRAFT, in a closed period,
 * or locked by another user's editor, and the user who adds it last edited the claim.
 */
public final class ClaimLineController {

    private static final Pattern QTY = Pattern.compile("\\d+");
    private static final Pattern UNIT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private ClaimLineController() {
    }

    /** A line as the screen shows it: on which claim, its label, quantity and unit amount (two decimals). */
    record Line(long id, long claimId, String label, int qty, String unit) {
    }

    /** A line asked for: who adds it, on which sheet, and its label, quantity and unit amount as typed. */
    record AddLine(String sheet, String user, String label, String qty, String unit) {
    }

    /** GET /api/sheets/{sheet}/claim-lines -> every line on the sheet's claims, oldest first. */
    public static void list(Context ctx) throws SQLException {
        List<Line> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT l.id, l.claim_id, l.label, l.qty, l.unit FROM claim_line l JOIN claim c ON c.id = l.claim_id"
                                + " WHERE c.sheet_id = ? ORDER BY l.id")) {
            ps.setString(1, ctx.pathParam("sheet"));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.add(new Line(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getInt(4),
                            ClaimController.money(rs.getBigDecimal(5))));
                }
            }
        }
        ctx.json(lines);
    }

    /** Whether the claim has any lines (its amount is then theirs, not typed). */
    static boolean hasLines(Connection c, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim_line WHERE claim_id = ?")) {
            ps.setLong(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * POST /api/claims/{id}/lines {sheet, user, label, qty, unit} -> {line, amount}. The label is trimmed and must not
     * be empty; the quantity is a whole number of at least 1; the unit amount has up to two decimals. The claim's
     * amount becomes its lines' total. A refusal (400, 404, 409) writes nothing.
     */
    public static void add(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        AddLine body = ctx.bodyAsClass(AddLine.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        String label = trimmed(body.label());
        String qtyText = trimmed(body.qty());
        String unitText = trimmed(body.unit());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        if (label.isEmpty() || label.length() > 255) {
            throw new BadRequestResponse("A line needs a label of at most 255 characters");
        }
        if (!QTY.matcher(qtyText).matches() || qtyText.length() > 9 || Integer.parseInt(qtyText) < 1) {
            throw new BadRequestResponse("The quantity must be a whole number of at least 1");
        }
        if (!UNIT.matcher(unitText).matches() || unitText.length() > 15) {
            throw new BadRequestResponse("The unit amount must be a number with up to two decimals");
        }
        int qty = Integer.parseInt(qtyText);
        BigDecimal unit = new BigDecimal(unitText).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup rollup = Rollup.of(c, sheet);
                String personName;
                String date;
                String number;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, c.status, c.claim_date, c.claim_number, c.due_by, c.locked_by FROM claim c JOIN person p ON p.id = c.person_id"
                                + " WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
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
                        String lockedBy = rs.getString(6);
                        if (!status.equals("DRAFT")) {
                            throw new ConflictResponse("A " + status + " claim cannot gain a line");
                        }
                        if (lockedBy != null && !lockedBy.equals(user)) {
                            throw new ConflictResponse("The claim is being edited by " + lockedBy);
                        }
                        PeriodController.refuseIfClosed(c, sheet, rs.getDate(5).toLocalDate());
                    }
                }
                long lineId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO claim_line (claim_id, label, qty, unit) VALUES (?, ?, ?, ?)",
                        PreparedStatement.RETURN_GENERATED_KEYS)) {
                    ps.setLong(1, id);
                    ps.setString(2, label);
                    ps.setInt(3, qty);
                    ps.setBigDecimal(4, unit);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        lineId = keys.getLong(1);
                    }
                }
                BigDecimal amount;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COALESCE(SUM(qty * unit), 0) FROM claim_line WHERE claim_id = ?")) {
                    ps.setLong(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        amount = rs.getBigDecimal(1).setScale(2);
                    }
                }
                // Adding a line edits the claim: its amount is the lines' total, and the user last edited it.
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET amount = ?, edited_by = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, amount);
                    ps.setString(2, user);
                    ps.setLong(3, id);
                    ps.executeUpdate();
                }
                ClaimLog.version(c, sheet, id);
                String shownAmount = ClaimController.money(amount);
                Audit.record("CLAIM_LINE_ADDED sheet=" + sheet + " by=" + user + " person=" + personName
                        + " amount=" + shownAmount + " date=" + date + (number == null ? "" : " number=" + number)
                        + " label=" + label + " qty=" + qty + " unit=" + ClaimController.money(unit));
                rollup.audit(c, sheet, user);
                c.commit();
                ctx.json(Map.of("line", new Line(lineId, id, label, qty, ClaimController.money(unit)), "amount", shownAmount));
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
