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
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A person's claims: an amount (0.00 or more, up to two decimals), a date and a note. */
public final class ClaimController {

    private static final Pattern AMOUNT = Pattern.compile("\\d+(\\.\\d{1,2})?");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.99");
    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private ClaimController() {
    }

    /** GET /api/sheets/{id}/claims — every claim on the sheet, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> claims = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, person_id, amount, claim_date, note, status FROM claim "
                                + "WHERE sheet_id = ? ORDER BY id DESC")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claims.add(claim(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3),
                            rs.getDate(4).toLocalDate(), rs.getString(5), rs.getString(6)));
                }
            }
        }
        ctx.json(claims);
    }

    /** POST /api/sheets/{id}/people/{personId}/claims {amount, date, note} — adds a claim. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long personId = id(ctx.pathParam("personId"), "No such person");
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            String personName = personName(c, sheet, personId);
            Fields f = fields(ctx, c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO claim (sheet_id, person_id, amount, claim_date, note) VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setLong(2, personId);
                ps.setBigDecimal(3, f.amount);
                ps.setDate(4, Date.valueOf(f.date));
                ps.setString(5, f.note);
                ps.executeUpdate();
                long id;
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
                // Written only once the change has been accepted; committed after the record is kept.
                audit("CLAIM_ADDED", sheet, user, personName, f);
                c.commit();
                ctx.json(claim(id, personId, f.amount, f.date, f.note, "DRAFT"));
            }
        }
    }

    /** POST /api/sheets/{id}/claims/{claimId} {amount, date, note} — edits a claim. */
    public static void update(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            long personId;
            String personName;
            String status;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, p.name, cl.status FROM claim cl JOIN person p ON p.id = cl.person_id "
                            + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    personId = rs.getLong(1);
                    personName = rs.getString(2);
                    status = rs.getString(3);
                }
            }
            Fields f = fields(ctx, c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET amount = ?, claim_date = ?, note = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBigDecimal(1, f.amount);
                ps.setDate(2, Date.valueOf(f.date));
                ps.setString(3, f.note);
                ps.setLong(4, claimId);
                ps.setString(5, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such claim");
                }
            }
            audit("CLAIM_EDITED", sheet, user, personName, f);
            c.commit();
            ctx.json(claim(claimId, personId, f.amount, f.date, f.note, status));
        }
    }

    /** The status each action moves a claim to, and the statuses it may move from. */
    private record Transition(String to, Set<String> from, String event) {
    }

    private static final Map<String, Transition> TRANSITIONS = Map.of(
            "open", new Transition("OPEN", Set.of("DRAFT"), "CLAIM_OPENED"),
            "settle", new Transition("SETTLED", Set.of("OPEN"), "CLAIM_SETTLED"),
            "void", new Transition("VOID", Set.of("DRAFT", "OPEN"), "CLAIM_VOIDED"));

    /** POST /api/sheets/{id}/claims/{claimId}/{action} — opens, settles or voids a claim. */
    public static void changeStatus(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        long claimId = id(ctx.pathParam("claimId"), "No such claim");
        Transition t = TRANSITIONS.get(ctx.pathParam("action"));
        if (t == null) {
            throw new NotFoundResponse("No such action");
        }
        String user = text(ctx.header("X-User"));
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            long personId;
            String personName;
            Fields f;
            String status;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cl.person_id, p.name, cl.amount, cl.claim_date, cl.note, cl.status "
                            + "FROM claim cl JOIN person p ON p.id = cl.person_id "
                            + "WHERE cl.id = ? AND cl.sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, claimId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such claim");
                    }
                    personId = rs.getLong(1);
                    personName = rs.getString(2);
                    f = new Fields(rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5));
                    status = rs.getString(6);
                }
            }
            if (!t.from().contains(status)) {
                throw new ConflictResponse("A " + status + " claim cannot be moved to " + t.to());
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE claim SET status = ? WHERE id = ? AND sheet_id = ? AND status = ?")) {
                ps.setString(1, t.to());
                ps.setLong(2, claimId);
                ps.setString(3, sheet);
                ps.setString(4, status);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The claim was changed by someone else");
                }
            }
            audit(t.event(), sheet, user, personName, f);
            c.commit();
            ctx.json(claim(claimId, personId, f.amount, f.date, f.note, t.to()));
        }
    }

    private record Fields(BigDecimal amount, LocalDate date, String note) {
    }

    private static Fields fields(Context ctx, Connection c, String sheet) throws SQLException {
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String amountText = text(body.get("amount"));
        if (amountText.isEmpty()) {
            throw new BadRequestResponse("An amount is required");
        }
        if (!AMOUNT.matcher(amountText).matches()) {
            throw new BadRequestResponse("The amount must be 0.00 or more, with up to two decimals");
        }
        BigDecimal amount = new BigDecimal(amountText).setScale(2);
        if (amount.compareTo(MAX_AMOUNT) > 0) {
            throw new BadRequestResponse("The amount is too large");
        }
        String dateText = text(body.get("date"));
        LocalDate date;
        if (dateText.isEmpty()) {
            date = SheetController.today(c, sheet);
        } else {
            try {
                date = LocalDate.parse(dateText, ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The date must be yyyy-mm-dd");
            }
        }
        String note = text(body.get("note"));
        if (note.length() > 2000) {
            throw new BadRequestResponse("The note is too long");
        }
        return new Fields(amount, date, note);
    }

    /** The name of a person on the sheet; refuses a person not on it. */
    private static String personName(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such person");
                }
                return rs.getString(1);
            }
        }
    }

    private static void audit(String event, String sheet, String user, String person, Fields f) {
        Audit.change(event, sheet, user, "person=" + person,
                "amount=" + f.amount.setScale(2).toPlainString(), "date=" + f.date);
    }

    private static long id(String value, String missing) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new NotFoundResponse(missing);
        }
    }

    private static String sheet(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty() || text(ctx.header("X-User")).isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return sheet;
    }

    private static Map<String, Object> claim(long id, long personId, BigDecimal amount, LocalDate date, String note,
            String status) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("personId", personId);
        m.put("amount", amount.setScale(2).toPlainString());
        m.put("date", date.toString());
        m.put("note", note);
        m.put("status", status);
        return m;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
