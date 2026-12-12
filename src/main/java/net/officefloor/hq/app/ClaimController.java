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
import java.util.List;
import java.util.regex.Pattern;

/** A person's claims: an amount (0.00 or more, up to two decimals), a date and a note. */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");

    private ClaimController() {
    }

    public record ClaimInput(String amount, String date, String note) {
    }

    /** A claim as sent to the screen; {@code amount} is a string with two decimals. */
    public record Claim(long id, long personId, String amount, String date, String note) {
    }

    private record Valid(BigDecimal amount, LocalDate date, String note) {
    }

    /** GET /api/sheets/{id}/claims — every claim on the sheet, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Claim> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, amount, claim_date, note FROM claim WHERE sheet_id = ? ORDER BY id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getString(5)));
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/people/{personId}/claims — adds a claim; a blank date is the sheet's today. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long personId = ctx.pathParamAsClass("personId", Long.class).get();
        ClaimInput body = ctx.bodyAsClass(ClaimInput.class);
        try (Connection c = Database.dataSource().getConnection()) {
            Valid in = valid(body, SheetController.today(c, sheet));
            requirePerson(c, sheet, personId);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note) VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, in.amount());
                ps.setDate(4, Date.valueOf(in.date()));
                ps.setString(5, in.note());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    ctx.status(201).json(claim(keys.getLong(1), personId, in));
                }
            }
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId} — saves a claim's amount, date and note. */
    public static void update(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        ClaimInput body = ctx.bodyAsClass(ClaimInput.class);
        try (Connection c = Database.dataSource().getConnection()) {
            Valid in = valid(body, SheetController.today(c, sheet));
            long personId;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id FROM claim WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    personId = rs.getLong(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, in.amount());
                ps.setDate(2, Date.valueOf(in.date()));
                ps.setString(3, in.note());
                ps.setLong(4, claimId);
                ps.setString(5, sheet);
                ps.executeUpdate();
            }
            ctx.json(claim(claimId, personId, in));
        }
    }

    private static Claim claim(long id, long personId, Valid in) {
        return new Claim(id, personId, in.amount().toPlainString(), in.date().toString(), in.note());
    }

    private static Valid valid(ClaimInput in, LocalDate today) {
        String amount = in == null || in.amount() == null ? "" : in.amount().trim();
        String date = in == null || in.date() == null ? "" : in.date().trim();
        String note = in == null || in.note() == null ? "" : in.note().trim();
        if (!AMOUNT.matcher(amount).matches()) {
            throw new BadRequestResponse("The amount must be 0.00 or more, with up to two decimals");
        }
        LocalDate d;
        try {
            d = date.isEmpty() ? today : LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The date must be yyyy-mm-dd");
        }
        return new Valid(new BigDecimal(amount).setScale(2), d, note);
    }

    private static void requirePerson(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
            }
        }
    }
}
