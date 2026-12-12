package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Date;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's rates for each grade: a percent (0.00 or more, up to two decimals), in force from its
 * from-date (or, with none, from the beginning of time) until the grade's next from-date.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,7}(\\.\\d{1,2})?|\\.\\d{1,2}");

    private RateController() {
    }

    public record RateInput(String grade, String pct, String from) {
    }

    /**
     * A rate as sent to the screen; {@code pct} is a string with two decimals, {@code from} its
     * from-date (yyyy-mm-dd), or null when it applies from the beginning of time.
     */
    public record Rate(String grade, String pct, String from) {
    }

    /** GET /api/sheets/{id}/rates — the rates set on the sheet, by grade. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Rate> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, pct, from_date FROM rate WHERE sheet_id = ?"
                                + " ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString()));
                }
            }
        }
        ctx.json(out);
    }

    /**
     * POST /api/sheets/{id}/rates — sets the rate for a grade from a from-date (blank: from the
     * beginning of time), replacing the rate the grade already has for that from-date.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        RateInput body = ctx.bodyAsClass(RateInput.class);
        String grade = body == null || body.grade() == null ? "" : body.grade().trim();
        String raw = body == null || body.pct() == null ? "" : body.pct().trim();
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        if (!PCT.matcher(raw).matches()) {
            throw new BadRequestResponse("The rate must be a percent of 0.00 or more, with up to two decimals");
        }
        LocalDate from;
        try {
            from = rawFrom.isEmpty() ? null : LocalDate.parse(rawFrom);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The from-date must be yyyy-mm-dd");
        }
        BigDecimal pct = new BigDecimal(raw).setScale(2);
        Rate saved = Database.transaction(c -> {
            // Locks the sheet's row (404 when there is none), so two sets of the same rate at once
            // cannot both insert.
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
                ps.setDate(3, from == null ? null : Date.valueOf(from));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate (sheet_id, grade, pct, from_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setBigDecimal(3, pct);
                ps.setDate(4, from == null ? null : Date.valueOf(from));
                ps.executeUpdate();
            }
            Rate r = new Rate(grade, pct.toPlainString(), from == null ? null : from.toString());
            if (r.from() == null) {
                Audit.change("RATE_SET", sheet, by, "grade=" + r.grade(), "rate=" + r.pct());
            } else {
                Audit.change("RATE_SET", sheet, by, "grade=" + r.grade(), "rate=" + r.pct(), "from=" + r.from());
            }
            return r;
        });
        ctx.json(saved);
    }
}
