package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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

/**
 * The rates of each grade on a sheet: a percent with two decimals, from an optional from-date (none
 * means from the beginning of time) through an optional to-date (none means no end). One rate per
 * grade and from-date.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,4}(\\.\\d{1,2})?");

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private RateController() {
    }

    /** GET /api/sheets/{id}/rates — every rate on the sheet, by grade then from-date (none first). */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT grade, pct, from_date, to_date FROM rate WHERE sheet_id = ? ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    rates.add(rate(rs.getString(1), rs.getBigDecimal(2), from == null ? null : from.toLocalDate(),
                            to == null ? null : to.toLocalDate()));
                }
            }
        }
        ctx.json(rates);
    }

    /**
     * POST /api/sheets/{id}/rates {grade, pct, from, to} — sets a grade's rate from a date (blank: from the
     * beginning of time), replacing the rate already set for that grade and from-date.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String grade = text(body.get("grade"));
        String pctText = text(body.get("pct"));
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("The grade must be A, B or C");
        }
        if (!PCT.matcher(pctText).matches()) {
            throw new BadRequestResponse("The rate must be a percent, 0.00 or more, with up to two decimals");
        }
        String fromText = text(body.get("from"));
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            try {
                from = LocalDate.parse(fromText, ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be a date, yyyy-mm-dd");
            }
        }
        String toText = text(body.get("to"));
        LocalDate to = null;
        if (!toText.isEmpty()) {
            try {
                to = LocalDate.parse(toText, ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The to-date must be a date, yyyy-mm-dd");
            }
            if (from != null && to.isBefore(from)) {
                throw new BadRequestResponse("The to-date must not be before the from-date");
            }
        }
        BigDecimal pct = new BigDecimal(pctText).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // Locks the sheet row so two settings of the same grade and from-date cannot both insert.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BadRequestResponse("Load the sheet first");
                    }
                }
            }
            Rollup.Snapshot before = Rollup.before(c, sheet);
            int updated;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE rate SET pct = ?, to_date = ? WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setBigDecimal(1, pct);
                ps.setDate(2, to == null ? null : Date.valueOf(to));
                ps.setString(3, sheet);
                ps.setString(4, grade);
                ps.setDate(5, from == null ? null : Date.valueOf(from));
                updated = ps.executeUpdate();
            }
            if (updated == 0) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setBigDecimal(3, pct);
                    ps.setDate(4, from == null ? null : Date.valueOf(from));
                    ps.setDate(5, to == null ? null : Date.valueOf(to));
                    ps.executeUpdate();
                }
            }
            // Written only once the change has been accepted; committed after the record is kept.
            List<String> fields = new ArrayList<>(List.of("grade=" + grade, "rate=" + pct.toPlainString()));
            if (from != null) {
                fields.add("from=" + from);
            }
            if (to != null) {
                fields.add("to=" + to);
            }
            Audit.change("RATE_SET", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
            c.commit();
        }
        ctx.json(rate(grade, pct, from, to));
    }

    /** How many levels up a sheet's rates are looked for: its parent, the parent's parent, and one more. */
    static final int MAX_LEVELS = 3;

    /** The sheet's parent sheet id, or null when it names none. */
    static String parentOf(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT parent_id FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's ancestors whose rates it falls back on, nearest first: at most {@link #MAX_LEVELS}. */
    static List<String> ancestors(Connection c, String sheet) throws SQLException {
        List<String> found = new ArrayList<>();
        String at = sheet;
        while (found.size() < MAX_LEVELS) {
            String parent = parentOf(c, at);
            if (parent == null || parent.equals(sheet) || found.contains(parent)) {
                break;
            }
            found.add(parent);
            at = parent;
        }
        return found;
    }

    /**
     * GET /api/sheets/{id}/rates/inherited — the rates of the sheet's ancestors, nearest first (up to
     * three levels up), each a list as {@link #list} gives; as of the screen's as-of date when it has one.
     */
    public static void inherited(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        LocalDate asOf = AsOf.requested(ctx);
        List<List<Map<String, Object>>> levels = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            for (String ancestor : ancestors(c, sheet)) {
                List<Rollup.Rate> theirs = asOf == null ? Rollup.ownRates(c, ancestor) : History.ratesAsOf(c, ancestor, asOf);
                List<Map<String, Object>> shown = new ArrayList<>();
                for (Rollup.Rate r : theirs) {
                    shown.add(rate(r.grade(), r.pct(), r.from(), r.to()));
                }
                levels.add(shown);
            }
        }
        ctx.json(levels);
    }

    private static Map<String, Object> rate(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("grade", grade);
        m.put("pct", pct.setScale(2).toPlainString());
        m.put("from", from == null ? null : from.toString());
        m.put("to", to == null ? null : to.toString());
        return m;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
