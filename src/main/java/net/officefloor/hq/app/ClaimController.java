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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A person's claims: each has an amount (required, a number with up to two decimals, 0.00 or
 * more), a date (blank takes the sheet's today) and a note (may be empty). Listed newest first.
 */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");

    private ClaimController() {
    }

    /** POST /api/sheets/{id}/people/{personId}/claims — adds a claim to the person. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        ClaimRequest body = ctx.bodyAsClass(ClaimRequest.class);
        try (Connection c = Database.dataSource().getConnection()) {
            Valid v = valid(c, sheet, body);
            String person;
            try (PreparedStatement check = c.prepareStatement(
                    "SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
                check.setLong(1, personId);
                check.setString(2, sheet);
                try (ResultSet rs = check.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such person");
                    }
                    person = rs.getString(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note) VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, v.amount());
                ps.setDate(4, Date.valueOf(v.date()));
                ps.setString(5, v.note());
                ps.executeUpdate();
                audit("CLAIM_ADDED", sheet, Audit.user(ctx), person, v);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ctx.status(201).json(new Claim(keys.getLong(1), personId,
                            v.amount().toPlainString(), v.date().toString(), v.note()));
                }
            }
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId} — replaces the claim's amount, date and note. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ClaimRequest body = ctx.bodyAsClass(ClaimRequest.class);
        try (Connection c = Database.dataSource().getConnection()) {
            Valid v = valid(c, sheet, body);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, v.amount());
                ps.setDate(2, Date.valueOf(v.date()));
                ps.setString(3, v.note());
                ps.setLong(4, claimId);
                ps.setString(5, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such claim");
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT c.person_id, p.name FROM claim c JOIN person p ON p.id = c.person_id WHERE c.id = ?")) {
                ps.setLong(1, claimId);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    audit("CLAIM_EDITED", sheet, Audit.user(ctx), rs.getString(2), v);
                    ctx.json(new Claim(claimId, rs.getLong(1),
                            v.amount().toPlainString(), v.date().toString(), v.note()));
                }
            }
        }
    }

    /** The sheet's claims grouped by person, each list newest first. */
    static Map<Long, List<Claim>> claimsBySheet(Connection c, String sheet) throws SQLException {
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

    private static Valid valid(Connection c, String sheet, ClaimRequest body) throws SQLException {
        String amount = body == null || body.amount() == null ? "" : body.amount().trim();
        String date = body == null || body.date() == null ? "" : body.date().trim();
        String note = body == null || body.note() == null ? "" : body.note().trim();
        if (amount.isEmpty()) {
            throw new BadRequestResponse("Enter an amount.");
        }
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("Enter an amount of 0.00 or more, with up to two decimals.");
        }
        LocalDate day;
        if (date.isEmpty()) {
            day = SheetController.today(c, sheet);
        } else {
            try {
                day = LocalDate.parse(date);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Enter the date as YYYY-MM-DD.");
            }
        }
        return new Valid(new BigDecimal(amount).setScale(2), day, note);
    }

    /** Records a claim change: amounts with two decimals, as the screen shows them; dates yyyy-mm-dd. */
    private static void audit(String event, String sheet, String user, String person, Valid v) {
        Audit.change(event, sheet, user, "person=" + person,
                "amount=" + v.amount().setScale(2).toPlainString(), "date=" + v.date());
    }

    private record Valid(BigDecimal amount, LocalDate date, String note) {
    }

    public record ClaimRequest(String amount, String date, String note) {
    }

    public record Claim(long id, long personId, String amount, String date, String note) {
    }
}
