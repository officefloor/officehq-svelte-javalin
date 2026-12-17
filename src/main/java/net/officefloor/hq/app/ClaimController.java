package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Claims a person on a sheet has made. A claim has an amount (required; a number with up to two
 * decimals, 0.00 or more), a date (the sheet's today when none is given) and a note (may be
 * empty). Claims are listed newest first. Amounts travel as strings with two decimals.
 *
 * <p>A claim has a status: it starts as DRAFT, can be opened (OPEN) and then settled (SETTLED);
 * a DRAFT or OPEN claim can be voided (VOID). SETTLED and VOID are final. A status change that is
 * not allowed is refused (409) and writes nothing.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private ClaimController() {
    }

    record Claim(long id, long personId, String amount, String date, String note, String status) {
    }

    /** GET /api/sheets/{id}/claims — every claim on the sheet, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Claim> claims = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, person_id, amount, claim_date, note, status FROM claim WHERE sheet_id = ? ORDER BY id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5), rs.getString(6)));
                }
            }
        }
        ctx.json(claims);
    }

    /** POST /api/sheets/{id}/people/{personId}/claims {amount, date, note} — add a claim. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        Claim claim = Database.transaction(c -> {
            Fields f = fields(ctx, SheetController.today(c, sheet));
            String person = personName(c, sheet, personId);
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note) VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, f.amount());
                ps.setDate(4, Date.valueOf(f.date()));
                ps.setString(5, f.note());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.recordAndCommit(c, f.audit("CLAIM_ADDED", sheet, user, person));
            return f.toClaim(id, personId, "DRAFT");
        });
        ctx.status(201).json(claim);
    }

    /** POST /api/sheets/{id}/claims/{claimId} {amount, date, note} — edit a claim. */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Claim claim = Database.transaction(c -> {
            Fields f = fields(ctx, SheetController.today(c, sheet));
            long personId;
            String person;
            String status;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, p.name, c.status FROM claim c JOIN person p ON p.id = c.person_id "
                            + "WHERE c.id = ? AND c.sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    personId = rs.getLong(1);
                    person = rs.getString(2);
                    status = rs.getString(3);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, f.amount());
                ps.setDate(2, Date.valueOf(f.date()));
                ps.setString(3, f.note());
                ps.setLong(4, claimId);
                ps.setString(5, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("no such claim on this sheet");
                }
            }
            Audit.recordAndCommit(c, f.audit("CLAIM_EDITED", sheet, user, person));
            return f.toClaim(claimId, personId, status);
        });
        ctx.json(claim);
    }

    /** A status change: the statuses it may start from, the status it leads to and its audit event. */
    private enum Transition {
        OPEN(List.of("DRAFT"), "OPEN", "CLAIM_OPENED"),
        SETTLE(List.of("OPEN"), "SETTLED", "CLAIM_SETTLED"),
        VOID(List.of("DRAFT", "OPEN"), "VOID", "CLAIM_VOIDED");

        final List<String> from;
        final String to;
        final String event;

        Transition(List<String> from, String to, String event) {
            this.from = from;
            this.to = to;
            this.event = event;
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId}/{action} — open, settle or void a claim. */
    public static void changeStatus(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        Transition t;
        try {
            t = Transition.valueOf(ctx.pathParam("action").toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new NotFoundResponse("no such claim action");
        }
        Claim claim = Database.transaction(c -> {
            Claim current;
            String person;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, c.amount, c.claim_date, c.note, c.status, p.name FROM claim c "
                            + "JOIN person p ON p.id = c.person_id WHERE c.id = ? AND c.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim on this sheet");
                    }
                    current = new Claim(claimId, rs.getLong(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getString(4), rs.getString(5));
                    person = rs.getString(6);
                }
            }
            if (!t.from.contains(current.status())) {
                throw new ConflictResponse("a " + current.status() + " claim cannot be changed to " + t.to);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET status = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setString(1, t.to);
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, current.status());
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the claim's status changed meanwhile");
                }
            }
            Audit.recordAndCommit(c, Audit.change(t.event, sheet, user,
                    "person=" + person, "amount=" + current.amount(), "date=" + current.date()));
            return new Claim(claimId, current.personId(), current.amount(), current.date(), current.note(), t.to);
        });
        ctx.json(claim);
    }

    /** The name of a person on the sheet; refused when there is no such person. */
    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person on this sheet");
                }
                return rs.getString(1);
            }
        }
    }

    private record Fields(BigDecimal amount, LocalDate date, String note) {
        Claim toClaim(long id, long personId, String status) {
            return new Claim(id, personId, amount.toPlainString(), date.toString(), note, status);
        }

        /** The audit record of this claim's change: who it is for, its amount and its date. */
        String audit(String event, String sheet, String user, String person) {
            return Audit.change(event, sheet, user,
                    "person=" + person, "amount=" + amount.toPlainString(), "date=" + date);
        }
    }

    private static Fields fields(Context ctx, LocalDate today) {
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawAmount = body.get("amount");
        String amountText = rawAmount == null ? "" : rawAmount.toString().trim();
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("amount must be a number of 0.00 or more with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        if (amount.precision() > 14) {
            throw new BadRequestResponse("amount is too large");
        }
        Object rawDate = body.get("date");
        String dateText = rawDate == null ? "" : rawDate.toString().trim();
        LocalDate date;
        if (dateText.isEmpty()) {
            date = today;
        } else {
            try {
                date = LocalDate.parse(dateText);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("date must be a date (yyyy-mm-dd)");
            }
        }
        Object rawNote = body.get("note");
        String note = rawNote == null ? "" : rawNote.toString().strip();
        if (note.length() > 2000) {
            throw new BadRequestResponse("note is too long");
        }
        return new Fields(amount, date, note);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
