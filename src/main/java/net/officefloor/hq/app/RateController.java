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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's rates for each grade: a percent with two decimals, 0.00 or more, each with an optional
 * from-date (none applies from the beginning of time) and an optional to-date it applies through. A
 * claim uses the rate of its person's grade whose from-date is the latest on or before the claim's
 * date (none when that rate's to-date is before the claim's date); its due is its amount times that
 * rate, divided by 100, rounded half up to two decimals.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d+(\\.\\d{1,2})?|\\.\\d{1,2}");

    private RateController() {
    }

    /** GET /api/sheets/{id}/rates — the sheet's rates, by grade then from-date (undated first). */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Rate> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, pct, from_date, to_date FROM rate WHERE sheet_id = ? ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        ctx.json(out);
    }

    /**
     * POST /api/sheets/{id}/rates — body {@code {"grade": ..., "pct": ..., "from": ...}} sets the
     * grade's rate from the date (blank: from the beginning of time), replacing any rate the grade
     * already has for that from-date.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        RateRequest body = ctx.bodyAsClass(RateRequest.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        String raw = body == null || body.pct() == null ? "" : body.pct().trim();
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("Choose a grade: A, B or C.");
        }
        if (raw.isEmpty()) {
            throw new BadRequestResponse("Enter a rate.");
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("Enter a rate of 0.00 or more, with up to two decimals.");
        }
        LocalDate from = null;
        if (!rawFrom.isEmpty()) {
            try {
                from = LocalDate.parse(rawFrom);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Enter the from-date as YYYY-MM-DD.");
            }
        }
        LocalDate to = null;
        if (!rawTo.isEmpty()) {
            try {
                to = LocalDate.parse(rawTo);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Enter the to-date as YYYY-MM-DD.");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("The to-date cannot be before the from-date.");
            }
        }
        BigDecimal pct = new BigDecimal(raw).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Locks the sheet's row until commit, so two users setting the same grade and
                // from-date at once leave one rate, not two; 404 when the sheet does not exist.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setObject(3, from == null ? null : Date.valueOf(from), java.sql.Types.DATE);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setBigDecimal(3, pct);
                    ps.setObject(4, from == null ? null : Date.valueOf(from), java.sql.Types.DATE);
                    ps.setObject(5, to == null ? null : Date.valueOf(to), java.sql.Types.DATE);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
        List<String> fields = new ArrayList<>(List.of("grade=" + grade, "rate=" + pct.toPlainString()));
        if (from != null) {
            fields.add("from=" + from);
        }
        if (to != null) {
            fields.add("to=" + to);
        }
        Audit.change("RATE_SET", sheet, Audit.user(ctx), fields.toArray(String[]::new));
        ctx.json(new Rate(grade, pct.toPlainString(), from == null ? null : from.toString(),
                to == null ? null : to.toString()));
    }

    /** Whether the grade has a rate in force on the date (the latest from-date on or before it, not ended before it). */
    static boolean hasRate(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT to_date FROM rate WHERE sheet_id = ? AND grade = ? AND (from_date IS NULL OR from_date <= ?)"
                        + " ORDER BY from_date DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                Date to = rs.getDate(1);
                return to == null || !to.toLocalDate().isBefore(date);
            }
        }
    }

    public record RateRequest(String grade, String pct, String from, String to) {
    }

    /**
     * A rate; {@code from} is null for a rate that applies from the beginning of time, {@code to}
     * null for one that applies with no end (else it applies through that date).
     */
    public record Rate(String grade, String pct, String from, String to) {
    }
}
