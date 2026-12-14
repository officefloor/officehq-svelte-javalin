package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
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
import java.util.Map;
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

    private static final Pattern PCT = Pattern.compile("\\d{1,5}(\\.\\d{1,2})?");

    private RateController() {
    }

    public record RateForm(String grade, String rate, String from, String to) {
    }

    /**
     * A grade's rate as the screen shows it: two decimals, its from-date (null: from the start) and its
     * to-date (null: until the grade's next rate), and how many versions it has had (null where not known).
     * {@code seq} is set on a forward-only rate (saved with a from-date on or after the sheet's today): it
     * applies only to claims whose seq is greater. {@code older} are the versions it replaced that may
     * still apply to claims added before it, newest first, down to the first one that applies to all.
     */
    public record Rate(String grade, String rate, String from, String to, Integer version, Long seq,
            List<Rate> older) {
        public Rate(String grade, String rate, String from, String to) {
            this(grade, rate, from, to, null, null, List.of());
        }

        public Rate(String grade, String rate, String from, String to, Integer version) {
            this(grade, rate, from, to, version, null, List.of());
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

    public record WithdrawForm(String grade, String from) {
    }

    /**
     * Withdraws a rate's newest version for a grade and from-date (null: from the start); only a steward
     * may (403). The version before it, when there is one, applies again; with none the rate is gone.
     * Refused (404) when the sheet has no such rate. Audits RATE_WITHDRAWN and the rollup.
     */
    public static void withdraw(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        WithdrawForm form = ctx.bodyAsClass(WithdrawForm.class);
        String grade = form == null || form.grade() == null ? "" : form.grade().trim();
        String fromText = date(form == null ? null : form.from());
        Date from = fromText == null ? null : Date.valueOf(fromText);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can withdraw a rate");
            }
            int deleted;
            Rollup.Snapshot before = Rollup.snapshot(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM grade_rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from);
                deleted = ps.executeUpdate();
            }
            if (deleted == 0) {
                throw new NotFoundResponse("No such rate on this sheet");
            }
            Integer version = null;
            BigDecimal restoredRate = null;
            Date restoredTo = null;
            Long restoredSeq = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT version, rate, to_date, saved_seq FROM grade_rate_version WHERE sheet_id = ? AND grade = ?"
                            + " AND from_date IS NOT DISTINCT FROM ? ORDER BY version DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, from);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        version = rs.getInt(1);
                        restoredRate = rs.getBigDecimal(2);
                        restoredTo = rs.getDate(3);
                        restoredSeq = rs.getObject(4) == null ? null : rs.getLong(4);
                    }
                }
            }
            if (version != null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM grade_rate_version WHERE sheet_id = ? AND grade = ?"
                                + " AND from_date IS NOT DISTINCT FROM ? AND version = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setDate(3, from);
                    ps.setInt(4, version);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO grade_rate (sheet_id, grade, rate, from_date, to_date, version, saved_seq)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setBigDecimal(3, restoredRate);
                    ps.setDate(4, from);
                    ps.setDate(5, restoredTo);
                    ps.setInt(6, version);
                    ps.setObject(7, restoredSeq);
                    ps.executeUpdate();
                }
                History.rate(c, sheet, grade, restoredRate, from, restoredTo, restoredSeq);
            } else {
                History.rateGone(c, sheet, grade, from);
            }
            List<String> fields = new ArrayList<>(List.of("grade=" + grade));
            if (fromText != null) {
                fields.add("from=" + fromText);
            }
            Audit.change("RATE_WITHDRAWN", sheet, user, fields.toArray(String[]::new));
            Rollup.audit(c, sheet, user, before);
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
            List<String> grades = RetiredGrades.all(c, sheet);
            for (int i = 0; i < parsed.size(); i++) {
                if (!grades.contains(parsed.get(i).grade())) {
                    throw new BadRequestResponse("Rate " + (i + 1) + ": a grade is one of the sheet's grades");
                }
            }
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
        RetiredGrades.requireKnown(c, sheet, rate.grade());
        Rollup.Snapshot before = Rollup.snapshot(c, sheet);
        Date from = rate.from() == null ? null : Date.valueOf(rate.from());
        Date to = rate.to() == null ? null : Date.valueOf(rate.to());
        // forward-only: a from-date on or after the sheet's today applies only to claims added after now
        Long savedSeq = from != null && !from.toLocalDate().isBefore(SheetController.today(c, sheet))
                ? nextSeq(c) : null;
        int version = 1;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO grade_rate_version (sheet_id, grade, from_date, version, rate, to_date, saved_seq)"
                        + " SELECT sheet_id, grade, from_date, version, rate, to_date, saved_seq FROM grade_rate"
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
                "INSERT INTO grade_rate (sheet_id, grade, rate, from_date, to_date, version, saved_seq)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, rate.grade());
            ps.setBigDecimal(3, new BigDecimal(rate.rate()));
            ps.setDate(4, from);
            ps.setDate(5, to);
            ps.setInt(6, version);
            ps.setObject(7, savedSeq);
            ps.executeUpdate();
        }
        History.rate(c, sheet, rate.grade(), new BigDecimal(rate.rate()), from, to, savedSeq);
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

    /** The next place in the order of changes that claims and forward-only rates are ordered by. */
    static long nextSeq(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT NEXT VALUE FOR PUBLIC.change_seq");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /**
     * Whether a rate version applies to a claim: one with no saved seq applies to every claim; a
     * forward-only one only to a claim added after it was saved (a claim with no seq: as if added now).
     */
    static boolean appliesTo(Long savedSeq, Long claimSeq) {
        return savedSeq == null || claimSeq == null || claimSeq > savedSeq;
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
        if (!RetiredGrades.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("A grade is one of the sheet's grades");
        }
        String text = ctx.queryParam("rate") == null ? "" : ctx.queryParam("rate").trim();
        if (!PCT.matcher(text).matches()) {
            throw new BadRequestResponse("A rate is a percent of 0.00 or more with up to two decimals");
        }
        BigDecimal candidate = new BigDecimal(text).setScale(2);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            RetiredGrades.requireKnown(c, sheet, grade);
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
        if (!RetiredGrades.CODE.matcher(grade).matches()) {
            throw new BadRequestResponse("A grade is one of the sheet's grades");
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
                "SELECT grade, rate, from_date, to_date, version, saved_seq FROM " + table + " WHERE sheet_id = ?"
                        + " ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Long seq = rs.getObject(6) == null ? null : rs.getLong(6);
                    out.add(new Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            text(rs.getDate(3)), text(rs.getDate(4)), rs.getInt(5), seq, List.of()));
                }
            }
        }
        for (int i = 0; i < out.size(); i++) {
            Rate r = out.get(i);
            if (r.seq() != null) {
                out.set(i, new Rate(r.grade(), r.rate(), r.from(), r.to(), r.version(), r.seq(),
                        older(c, table + "_version", sheet, r.grade(), r.from())));
            }
        }
        return out;
    }

    /** The older versions of a rate that may still apply to some claim: newest first, through the first that applies to all. */
    private static List<Rate> older(Connection c, String table, String sheet, String grade, String from)
            throws SQLException {
        List<Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT rate, to_date, version, saved_seq FROM " + table + " WHERE sheet_id = ? AND grade = ?"
                        + " AND from_date IS NOT DISTINCT FROM ? ORDER BY version DESC")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, from == null ? null : Date.valueOf(from));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Long seq = rs.getObject(4) == null ? null : rs.getLong(4);
                    out.add(new Rate(grade, rs.getBigDecimal(1).setScale(2).toPlainString(), from,
                            text(rs.getDate(2)), rs.getInt(3), seq, List.of()));
                    if (seq == null) {
                        break;
                    }
                }
            }
        }
        return out;
    }

    private static String text(Date date) {
        return date == null ? null : date.toLocalDate().toString();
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
            for (String ancestor : SheetController.rateSources(c, sheet)) {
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
        return rateFor(c, sheet, grade, date, null);
    }

    /**
     * {@link #rateOn} as it applies to a claim with a seq (null: the rate in force): a forward-only rate
     * version saved after the claim was added is passed over, for the version it replaced or else the
     * rate of an earlier from-date.
     */
    static BigDecimal rateFor(Connection c, String sheet, String grade, LocalDate date, Long claimSeq)
            throws SQLException {
        BigDecimal own = ownRateOn(c, "grade_rate", sheet, grade, date, claimSeq);
        return own != null ? own : inheritedRateOn(c, sheet, grade, date, claimSeq);
    }

    /**
     * The rate for a grade in force on a date taken from the sheet's ancestors: the parent's own, else
     * its parent's, up to three levels up; null when none has one. The parent is not dated, so the
     * ancestors' rates are read as they stand now; while the sheet is shown as of a date, as they stood at
     * the end of it.
     */
    static BigDecimal inheritedRateOn(Connection c, String sheet, String grade, LocalDate date, Long claimSeq)
            throws SQLException {
        LocalDate asOf = AsOf.date();
        if (asOf != null) {
            // shown as of a date: the ancestors' rates as they stood at its end
            return History.inheritedRateOn(c, sheet, grade, date, asOf, claimSeq);
        }
        for (String ancestor : SheetController.rateSources(c, sheet)) {
            BigDecimal inherited = ownRateOn(c, "PUBLIC.grade_rate", ancestor, grade, date, claimSeq);
            if (inherited != null) {
                return inherited;
            }
        }
        return null;
    }

    /** The rate a sheet itself has in a rate table for a grade in force on a date (none taken from a parent), or null. */
    private static BigDecimal ownRateOn(Connection c, String table, String sheet, String grade, LocalDate date,
            Long claimSeq) throws SQLException {
        if (claimSeq == null) {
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
        // every version, latest from-date first and newest first within it: the first that applies wins
        String cols = "rate, to_date, from_date, version, saved_seq";
        String where = " WHERE sheet_id = ? AND grade = ? AND (from_date IS NULL OR from_date <= ?)";
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + cols + " FROM " + table + where + " UNION ALL SELECT " + cols + " FROM " + table
                        + "_version" + where + " ORDER BY from_date DESC NULLS LAST, version DESC")) {
            for (int i = 0; i < 2; i++) {
                ps.setString(1 + 3 * i, sheet);
                ps.setString(2 + 3 * i, grade);
                ps.setDate(3 + 3 * i, Date.valueOf(date));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Long savedSeq = rs.getObject(5) == null ? null : rs.getLong(5);
                    if (!appliesTo(savedSeq, claimSeq)) {
                        continue;
                    }
                    Date to = rs.getDate(2);
                    return to != null && to.toLocalDate().isBefore(date) ? null : rs.getBigDecimal(1);
                }
                return null;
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
