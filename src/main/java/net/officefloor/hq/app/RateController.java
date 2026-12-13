package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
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
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The sheet's rates for each grade: a percent with two decimals, set through the rate form, each
 * with an optional from-date (none: in force from the beginning of time). A claim uses the rate of
 * its person's grade whose from-date is the latest on or before the claim's date; with none, its
 * due is n/a. A claim's due (its amount times that rate, divided by 100, rounded to cents by the sheet's policy date)
 * is worked out on screen from these rates, except a settled claim's, which is fixed when it is
 * settled (see ClaimController). A rate may also carry a to-date (on or after its from-date): it
 * applies through it, and a claim dated after it with no later rate in force has due n/a. Setting a rate for a grade and from-date already set
 * keeps the value it replaces as an older version and adds a new one; the rate in force is the newest.
 */
public final class RateController {

    private static final Set<String> GRADES = Set.of("A", "B", "C");
    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    public record RateForm(String grade, String rate, String from, String to) {
    }

    /**
     * A grade's rate as the screen shows it: two decimals, its from-date (null: from the start) and its
     * to-date (null: until the grade's next rate), and how many versions it has had (null where not known).
     */
    public record Rate(String grade, String rate, String from, String to, Integer version) {
        public Rate(String grade, String rate, String from, String to) {
            this(grade, rate, from, to, null);
        }
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(rates(c, sheet));
        }
    }

    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        Rate rate = validate(ctx.bodyAsClass(RateForm.class));
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            apply(c, sheet, user, rate);
            ctx.json(rates(c, sheet));
        });
    }

    public record ImportForm(String text) {
    }

    /** What an import reports: how many rates were set, and the sheet's rates after. */
    public record Imported(int set, List<Rate> rates) {
    }

    /**
     * Sets rates pasted as lines of grade,rate,from,to (from and to may be absent or blank; blank lines
     * are skipped). Every line is checked by the rate form's rules first; if any fails, nothing is set.
     * Otherwise each is set in order exactly as the rate form would set it.
     */
    public static void importRates(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        ImportForm form = ctx.bodyAsClass(ImportForm.class);
        String text = form == null || form.text() == null ? "" : form.text();
        List<Rate> parsed = new ArrayList<>();
        int number = 0;
        for (String line : text.split("\\r?\\n")) {
            number++;
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",", -1);
            if (parts.length < 2 || parts.length > 4) {
                throw new BadRequestResponse("Line " + number + ": expected grade,rate,from,to");
            }
            try {
                parsed.add(validate(new RateForm(parts[0], parts[1],
                        parts.length > 2 ? parts[2] : null, parts.length > 3 ? parts[3] : null)));
            } catch (HttpResponseException e) {
                throw new BadRequestResponse("Line " + number + ": " + e.getMessage());
            }
        }
        if (parsed.isEmpty()) {
            throw new BadRequestResponse("No rates to import");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            for (Rate rate : parsed) {
                apply(c, sheet, user, rate);
            }
            ctx.json(new Imported(parsed.size(), rates(c, sheet)));
        });
    }

    /**
     * Sets one checked rate as the rate form does: one for the same grade and from-date is kept as an
     * older version and the new one becomes the newest; audits RATE_SET and the rollup.
     */
    private static void apply(Connection c, String sheet, String user, Rate rate) throws SQLException {
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        Date from = rate.from() == null ? null : Date.valueOf(rate.from());
        Date to = rate.to() == null ? null : Date.valueOf(rate.to());
        int version = 1;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO grade_rate_version (sheet_id, grade, from_date, version, rate, to_date)"
                        + " SELECT sheet_id, grade, from_date, version, rate, to_date FROM grade_rate"
                        + " WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setDate(3, from);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version FROM grade_rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setDate(3, from);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    version = rs.getInt(1) + 1;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM grade_rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setDate(3, from);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO grade_rate (sheet_id, grade, rate, from_date, to_date, version) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setBigDecimal(3, new BigDecimal(rate.rate()));
            ps.setDate(4, from);
            ps.setDate(5, to);
            ps.setInt(6, version);
            ps.executeUpdate();
        }
        History.rate(c, sheet, rate.grade(), new BigDecimal(rate.rate()), from, to);
        List<String> fields = new ArrayList<>(List.of("grade=" + rate.grade(), "rate=" + rate.rate()));
        if (rate.from() != null) {
            fields.add("from=" + rate.from());
        }
        if (rate.to() != null) {
            fields.add("to=" + rate.to());
        }
        Audit.change("RATE_SET", sheet, user, fields.toArray(String[]::new));
        Rollup.audit(c, sheet, user, before);
    }

    /** What a preview of a candidate rate reports: how many claims' due would change, and by how much in all. */
    public record Preview(int count, String diff) {
    }

    /**
     * Previews a candidate rate for a grade as if in force on every date: the OPEN and PENDING claims
     * of people on that grade on the claim's date whose due would differ, and the sum of new due minus
     * current due. A claim bound by a statement keeps its figure; a settled claim is not counted.
     * Nothing is saved or audited.
     */
    public static void preview(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        String grade = ctx.queryParam("grade") == null ? "" : ctx.queryParam("grade").trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        String text = ctx.queryParam("rate") == null ? "" : ctx.queryParam("rate").trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("A rate is a percent of 0.00 or more with up to two decimals");
        }
        BigDecimal candidate = new BigDecimal(text).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
            Map<Long, List<PersonGrades.GradeFrom>> gradesBySheet = PersonGrades.bySheet(c, sheet);
            int count = 0;
            BigDecimal diff = BigDecimal.ZERO.setScale(2);
            for (Map.Entry<Long, List<ClaimController.Claim>> e : claims.entrySet()) {
                List<PersonGrades.GradeFrom> grades = gradesBySheet.getOrDefault(e.getKey(), List.of());
                for (ClaimController.Claim claim : e.getValue()) {
                    if (!claim.open() || claim.bound()
                            || !grade.equals(PersonGrades.on(grades, LocalDate.parse(claim.date())))) {
                        continue;
                    }
                    BigDecimal now = ClaimController.due(c, sheet, grades, claim);
                    BigDecimal then = ClaimController.due(c, sheet, grades, claim, grade, candidate);
                    boolean differs = now == null || then == null ? now != then : now.compareTo(then) != 0;
                    if (differs) {
                        count++;
                        diff = diff.add((then == null ? BigDecimal.ZERO : then)
                                .subtract(now == null ? BigDecimal.ZERO : now));
                    }
                }
            }
            ctx.json(new Preview(count, diff.setScale(2).toPlainString()));
        }
    }

    private static Rate validate(RateForm form) {
        String grade = form == null || form.grade() == null ? "" : form.grade().trim();
        if (!GRADES.contains(grade)) {
            throw new BadRequestResponse("A grade is one of A, B or C");
        }
        String rate = form.rate() == null ? "" : form.rate().trim();
        if (!PCT.matcher(rate).matches()) {
            throw new BadRequestResponse("A rate is a percent of 0.00 or more with up to two decimals");
        }
        String from = date(form.from());
        String to = date(form.to());
        if (to != null && from != null && to.compareTo(from) < 0) {
            throw new HttpResponseException(422, "A to-date is on or after the from-date");
        }
        return new Rate(grade, new BigDecimal(rate).setScale(2).toPlainString(), from, to);
    }

    private static String date(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(trimmed).toString();
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
    }

    private static List<Rate> rates(Connection c, String sheet) throws SQLException {
        return rates(c, "grade_rate", sheet);
    }

    private static List<Rate> rates(Connection c, String table, String sheet) throws SQLException {
        List<Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, rate, from_date, to_date, version FROM " + table + " WHERE sheet_id = ?"
                        + " ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Date to = rs.getDate(4);
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString(), rs.getInt(5)));
                }
            }
        }
        return out;
    }

    /**
     * The rates of the sheet's ancestors as the screen uses them: the parent's own rates first, then its
     * parent's, up to {@link SheetController#MAX_ANCESTORS} levels up (as they stood at the end of the as-of
     * date while one is shown). A grade with no rate of the sheet's
     * own in force on a date takes the first of these that has one.
     */
    public static void inherited(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            List<List<Rate>> out = new ArrayList<>();
            LocalDate asOf = AsOf.date();
            for (String ancestor : SheetController.ancestors(c, sheet)) {
                out.add(asOf != null ? History.ratesStood(c, ancestor, asOf)
                        : rates(c, "PUBLIC.grade_rate", ancestor));
            }
            ctx.json(out);
        }
    }

    /**
     * The rate for a grade in force on a date (the latest from-date on or before it), or null; null too
     * when that rate's to-date is before the date. With none of the sheet's own in force, the
     * parent's rate for the grade and date is used, then the parent's parent, up to three levels up.
     */
    static BigDecimal rateOn(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        BigDecimal own = ownRateOn(c, "grade_rate", sheet, grade, date);
        return own != null ? own : inheritedRateOn(c, sheet, grade, date);
    }

    /**
     * The rate for a grade in force on a date taken from the sheet's ancestors: the parent's own, else
     * its parent's, up to three levels up; null when none has one. The parent is not dated, so the
     * ancestors' rates are read as they stand now; while the sheet is shown as of a date, as they stood at
     * the end of it.
     */
    static BigDecimal inheritedRateOn(Connection c, String sheet, String grade, LocalDate date) throws SQLException {
        LocalDate asOf = AsOf.date();
        if (asOf != null) {
            // shown as of a date: the ancestors' rates as they stood at its end
            return History.inheritedRateOn(c, sheet, grade, date, asOf);
        }
        for (String ancestor : SheetController.ancestors(c, sheet)) {
            BigDecimal inherited = ownRateOn(c, "PUBLIC.grade_rate", ancestor, grade, date);
            if (inherited != null) {
                return inherited;
            }
        }
        return null;
    }

    /** The rate a sheet itself has in a rate table for a grade in force on a date (none taken from a parent), or null. */
    private static BigDecimal ownRateOn(Connection c, String table, String sheet, String grade, LocalDate date)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT rate, to_date FROM " + table + " WHERE sheet_id = ? AND grade = ?"
                        + " AND (from_date IS NULL OR from_date <= ?) ORDER BY from_date DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Date to = rs.getDate(2);
                return to != null && to.toLocalDate().isBefore(date) ? null : rs.getBigDecimal(1);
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
