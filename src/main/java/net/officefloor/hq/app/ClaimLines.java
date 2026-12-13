package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A DRAFT claim's lines: each a label, a whole quantity (at least 1) and a unit amount (two
 * decimals), shown on the claim in the order they were added as {@code <label> <qty> x <unit>}.
 * A claim with lines has as its amount the quantities times the unit amounts added up; adding a
 * line counts as editing the claim.
 */
public final class ClaimLines {

    private static final Pattern QTY = Pattern.compile("\\d{1,9}");

    private static final Pattern UNIT = Pattern.compile("\\d{1,15}(\\.\\d{1,2})?");

    private ClaimLines() {
    }

    public record LineForm(String label, String qty, String unit) {
    }

    /** A line added: the claim as it now is, with its lines. */
    public record LineResult(ClaimController.Claim claim, List<String> lines) {
    }

    /** Every claim's lines on the sheet, by claim id (a claim with none is left out). */
    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            Map<Long, List<String>> out = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT claim_id, label, qty, unit FROM claim_line WHERE sheet_id = ? ORDER BY seq")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                                .add(line(rs.getString(2), rs.getInt(3), rs.getBigDecimal(4)));
                    }
                }
            }
            ctx.json(out);
        }
    }

    /**
     * Add a line to a DRAFT claim: the claim's amount becomes its lines' total, written as
     * CLAIM_LINE_ADDED naming the claim with its new amount, ending {@code label=<label> qty=<qty>
     * unit=<unit>}. Refused (400) for a blank label, a quantity that is not a whole number of at
     * least 1 or a unit amount that is not a number with up to two decimals, (409) for a claim that
     * is not a DRAFT, (423) for a claim due in a closed period or locked by another user.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("claimId", Long.class).get();
        LineForm form = ctx.bodyAsClass(LineForm.class);
        String label = form == null || form.label() == null ? "" : form.label().trim();
        String qtyText = form == null || form.qty() == null ? "" : form.qty().trim();
        String unitText = form == null || form.unit() == null ? "" : form.unit().trim();
        if (label.isEmpty()) {
            throw new BadRequestResponse("A line needs a label");
        }
        if (!QTY.matcher(qtyText).matches() || Integer.parseInt(qtyText) < 1) {
            throw new BadRequestResponse("A quantity is a whole number of at least 1");
        }
        if (!UNIT.matcher(unitText).matches()) {
            throw new BadRequestResponse("A unit amount is a number with up to two decimals");
        }
        int qty = Integer.parseInt(qtyText);
        BigDecimal unit = new BigDecimal(unitText).setScale(2);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            String status;
            String dueBy;
            String lockedBy;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT status, due_by, locked_by FROM claim WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim on this sheet");
                    }
                    status = rs.getString(1);
                    dueBy = rs.getDate(2).toLocalDate().toString();
                    lockedBy = rs.getString(3);
                }
            }
            if (lockedBy != null && !lockedBy.equals(user)) {
                ctx.status(HttpStatus.LOCKED).json(Map.of("lockedBy", lockedBy));
                return;
            }
            if (!status.equals("DRAFT")) {
                throw new ConflictResponse("Only a DRAFT claim takes lines");
            }
            PeriodController.refuseIfClosed(c, sheet, java.time.LocalDate.parse(dueBy));
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim_line (sheet_id, claim_id, label, qty, unit) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setString(3, label);
                ps.setInt(4, qty);
                ps.setBigDecimal(5, unit);
                ps.executeUpdate();
            }
            BigDecimal amount = total(c, sheet, id);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, edited_by = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, amount);
                ps.setString(2, user);
                ps.setLong(3, id);
                ps.setString(4, sheet);
                ps.executeUpdate();
            }
            ClaimController.Claim claim = ClaimController.one(c, sheet, id);
            List<String> fields = new ArrayList<>();
            fields.add("person=" + personName(c, sheet, claim.personId()));
            fields.add("amount=" + claim.amount());
            fields.add("date=" + claim.date());
            fields.add("label=" + label);
            fields.add("qty=" + qty);
            fields.add("unit=" + unit.toPlainString());
            Audit.change("CLAIM_LINE_ADDED", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            ctx.json(new LineResult(claim, of(c, sheet, id)));
        });
    }

    /** The total of a claim's lines (null: it has none). */
    static BigDecimal total(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*), SUM(qty * unit) FROM claim_line WHERE sheet_id = ? AND claim_id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 0 ? null : rs.getBigDecimal(2).setScale(2);
            }
        }
    }

    /** A claim's lines, in the order they were added. */
    static List<String> of(Connection c, String sheet, long claimId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT label, qty, unit FROM claim_line WHERE sheet_id = ? AND claim_id = ? ORDER BY seq")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(line(rs.getString(1), rs.getInt(2), rs.getBigDecimal(3)));
                }
            }
        }
        return out;
    }

    private static String line(String label, int qty, BigDecimal unit) {
        return label + " " + qty + " x " + unit.setScale(2).toPlainString();
    }

    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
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
