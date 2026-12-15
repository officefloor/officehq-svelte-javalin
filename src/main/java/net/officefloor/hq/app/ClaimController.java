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
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** A person's claims: adding one and editing its amount, date and note. */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");

    private ClaimController() {
    }

    /** POST /api/sheets/{id}/people/{personId}/claims with body {"amount", "date", "note"}. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        ClaimRequest req = ctx.bodyAsClass(ClaimRequest.class);
        BigDecimal amount = amount(req);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate date = date(c, sheet, req);
            String person = personName(c, sheet, personId);
            String note = note(req);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note) VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, amount);
                ps.setDate(4, Date.valueOf(date));
                ps.setString(5, note);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    long id = keys.getLong(1);
                    Audit.commit(c, Audit.line("CLAIM_ADDED", sheet, user,
                            "person", person, "amount", amount.toPlainString(), "date", date.toString()));
                    ctx.json(new Claim(id, personId, amount.toPlainString(), date.toString(), note));
                }
            }
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId} with body {"amount", "date", "note"}: saves an edit. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ClaimRequest req = ctx.bodyAsClass(ClaimRequest.class);
        BigDecimal amount = amount(req);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate date = date(c, sheet, req);
            String note = note(req);
            long personId;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such claim");
                    }
                    personId = rs.getLong(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, amount);
                ps.setDate(2, Date.valueOf(date));
                ps.setString(3, note);
                ps.setLong(4, claimId);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("CLAIM_EDITED", sheet, user,
                    "person", personName(c, sheet, personId), "amount", amount.toPlainString(),
                    "date", date.toString()));
            ctx.json(new Claim(claimId, personId, amount.toPlainString(), date.toString(), note));
        }
    }

    /** Every claim on a sheet by person id, each person's newest first. */
    public static Map<Long, List<Claim>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<Claim>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, person_id, amount, claim_date, note FROM claim WHERE sheet_id = ? ORDER BY id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Claim claim = new Claim(rs.getLong(1), rs.getLong(2),
                            rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5));
                    out.computeIfAbsent(claim.personId(), k -> new ArrayList<>()).add(claim);
                }
            }
        }
        return out;
    }

    /** The name of a person on the sheet; a 404 when there is no such person. */
    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("no such person");
                }
                return rs.getString(1);
            }
        }
    }

    /** A number with up to two decimals, 0.00 or more, scaled to two decimals; or a 400. */
    private static BigDecimal amount(ClaimRequest req) {
        String text = req == null || req.amount() == null ? "" : req.amount().trim();
        if (!AMOUNT.matcher(text).matches()) {
            throw new BadRequestResponse("amount must be a number 0.00 or more with up to two decimals");
        }
        return new BigDecimal(text).setScale(2);
    }

    /** The date given, or the sheet's today when blank (404 when the sheet was never loaded). */
    private static LocalDate date(Connection c, String sheet, ClaimRequest req) throws SQLException {
        LocalDate today = SheetController.today(c, sheet);
        return req.date() == null || req.date().isBlank() ? today : SheetController.parseDate(req.date());
    }

    private static String note(ClaimRequest req) {
        return req.note() == null ? "" : req.note().strip();
    }

    /** Body of an add or an edit. */
    public record ClaimRequest(String amount, String date, String note) {
    }

    /** A claim as the screen shows it: the amount with two decimals, the date as yyyy-MM-dd. */
    public record Claim(long id, long personId, String amount, String date, String note) {
    }
}
