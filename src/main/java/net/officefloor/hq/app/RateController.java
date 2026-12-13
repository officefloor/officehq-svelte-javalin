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
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rates of each grade on a sheet: a percent with two decimals, from an optional from-date (none
 * means from the beginning of time) through an optional to-date (none means no end). One rate per
 * grade and from-date, kept as versions: setting it again keeps the replaced value as an older
 * version (rate_version) and the newest version, the one in force, on the rate row.
 */
public final class RateController {

    /** A grade has the form of one; whether it is one of the sheet's grades is checked against the store. */
    private static final java.util.function.Predicate<String> IS_GRADE = GradeController::isCode;
    private static final Pattern PCT = Pattern.compile("\\d{1,8}(\\.\\d{1,2})?");

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private RateController() {
    }

    /** GET /api/sheets/{id}/rates — every rate on the sheet, by grade then from-date (none first). */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> rates = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            Map<String, Integer> versions = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT grade, from_date, version FROM rate WHERE sheet_id = ?")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        versions.put(rs.getString(1) + "|" + rs.getDate(2), rs.getInt(3));
                    }
                }
            }
            List<Rollup.Rate> own = new ArrayList<>(Rollup.ownRates(c, sheet));
            own.sort(Comparator.comparing(Rollup.Rate::grade)
                    .thenComparing(Rollup.Rate::from, Comparator.nullsFirst(Comparator.naturalOrder())));
            for (Rollup.Rate r : own) {
                Map<String, Object> m = rate(r);
                m.put("version", versions.getOrDefault(r.grade() + "|" + (r.from() == null ? null : Date.valueOf(r.from())), 1));
                rates.add(m);
            }
        }
        ctx.json(rates);
    }

    /**
     * POST /api/sheets/{id}/rates {grade, pct, from, to} — sets a grade's rate from a date (blank: from the
     * beginning of time); when that grade and from-date already have one, the value replaced is kept as an
     * older version and the new one becomes the newest version.
     */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Entry e = check(body.get("grade"), body.get("pct"), body.get("from"), body.get("to"));
        int version;
        Map<String, Object> r;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                lockSheet(c, sheet);
                GradeController.refuseUnknown(c, sheet, e.grade());
                version = apply(c, sheet, user, e);
                r = rate(Rollup.ownRates(c, sheet).stream()
                        .filter(x -> x.grade().equals(e.grade()) && java.util.Objects.equals(x.from(), e.from()))
                        .findFirst().orElseThrow());
                c.commit();
            } catch (RuntimeException | SQLException ex) {
                c.rollback();
                throw ex;
            }
        }
        r.put("version", version);
        ctx.json(r);
    }

    /**
     * POST /api/sheets/{id}/rates/withdraw {grade, from} — a steward withdraws the newest version of a
     * grade and from-date (blank: from the beginning of time): the version before it, when there is one,
     * applies again; with none the rate is gone. Writes RATE_WITHDRAWN and the ROLLUP and TOTALS lines it
     * moved. Refused (403) for anyone but a steward, (400) when that grade and from-date have no rate.
     */
    public static void withdraw(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String grade = text(body.get("grade"));
        String fromText = text(body.get("from"));
        LocalDate fromDate = null;
        if (!fromText.isEmpty()) {
            try {
                fromDate = LocalDate.parse(fromText, ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be a date, yyyy-mm-dd");
            }
        }
        Date from = fromDate == null ? null : Date.valueOf(fromDate);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                lockSheet(c, sheet);
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new io.javalin.http.ForbiddenResponse("Only a steward can withdraw a rate",
                            Map.of("reason", "NOT_STEWARD"));
                }
                Long id = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, grade);
                    ps.setDate(3, from);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            id = rs.getLong(1);
                        }
                    }
                }
                if (id == null) {
                    throw new BadRequestResponse("That grade and from-date have no rate");
                }
                Rollup.Snapshot before = Rollup.before(c, sheet);
                Long previous = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id FROM rate_version WHERE rate_id = ? ORDER BY version DESC LIMIT 1")) {
                    ps.setLong(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            previous = rs.getLong(1);
                        }
                    }
                }
                if (previous != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE rate r SET (pct, to_date, after_claim, version) = "
                                    + "(SELECT v.pct, v.to_date, v.after_claim, v.version FROM rate_version v WHERE v.id = ?) "
                                    + "WHERE r.id = ?")) {
                        ps.setLong(1, previous);
                        ps.setLong(2, id);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM rate_version WHERE id = ?")) {
                        ps.setLong(1, previous);
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM rate WHERE id = ?")) {
                        ps.setLong(1, id);
                        ps.executeUpdate();
                    }
                }
                List<String> fields = new ArrayList<>(List.of("grade=" + grade));
                if (fromDate != null) {
                    fields.add("from=" + fromDate);
                }
                Audit.change("RATE_WITHDRAWN", sheet, user, fields.toArray(String[]::new));
                Rollup.audit(c, sheet, user, before);
                c.commit();
            } catch (RuntimeException | SQLException ex) {
                c.rollback();
                throw ex;
            }
        }
        ctx.json(Map.of("withdrawn", true));
    }

    /**
     * POST /api/sheets/{id}/rates/import {text} — lines of {@code grade,rate,from,to} (the dates may be
     * absent or blank; blank lines are skipped). Every line is checked by the rate form's rules before
     * anything is written, so one bad line refuses the whole import; then each is set in order exactly
     * as the form sets it. Answers {set}.
     */
    public static void importRates(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String pasted = body.get("text") == null ? "" : body.get("text").toString();
        List<Entry> entries = new ArrayList<>();
        int n = 0;
        for (String l : pasted.split("\\r?\\n|\\r")) {
            n++;
            if (l.isBlank()) {
                continue;
            }
            String[] parts = l.split(",", -1);
            if (parts.length < 2 || parts.length > 4) {
                throw new BadRequestResponse("Line " + n + ": give grade,rate,from,to");
            }
            try {
                entries.add(check(parts[0], parts[1], parts.length > 2 ? parts[2] : "", parts.length > 3 ? parts[3] : ""));
            } catch (BadRequestResponse e) {
                throw new BadRequestResponse("Line " + n + ": " + e.getMessage());
            }
        }
        if (entries.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                lockSheet(c, sheet);
                n = 0;
                for (Entry e : entries) {
                    n++;
                    if (!GradeController.isGrade(c, sheet, e.grade())) {
                        throw new BadRequestResponse("Line " + n + ": the grade " + e.grade() + " is not a grade on this sheet");
                    }
                }
                for (Entry e : entries) {
                    apply(c, sheet, user, e);
                }
                c.commit();
            } catch (RuntimeException | SQLException ex) {
                c.rollback();
                throw ex;
            }
        }
        ctx.json(Map.of("set", entries.size()));
    }

    /** A rate as checked by the form's rules. */
    private record Entry(String grade, BigDecimal pct, LocalDate from, LocalDate to) {
    }

    /** Checks a rate by the form's rules: refuses it with a 400 when it breaks one. */
    private static Entry check(Object gradeValue, Object pctValue, Object fromValue, Object toValue) {
        String grade = text(gradeValue);
        String pctText = text(pctValue);
        if (!IS_GRADE.test(grade)) {
            throw new BadRequestResponse("The grade must be one of the sheet's grades");
        }
        if (!PCT.matcher(pctText).matches()) {
            throw new BadRequestResponse("The rate must be a percent, 0.00 or more, with up to two decimals");
        }
        String fromText = text(fromValue);
        LocalDate from = null;
        if (!fromText.isEmpty()) {
            try {
                from = LocalDate.parse(fromText, ISO_DATE);
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("The from-date must be a date, yyyy-mm-dd");
            }
        }
        String toText = text(toValue);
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
        return new Entry(grade, new BigDecimal(pctText).setScale(2), from, to);
    }

    /** Locks the sheet row so two settings of the same grade and from-date cannot both insert. */
    private static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("Load the sheet first");
                }
            }
        }
    }

    /**
     * Sets a checked rate as a new version of its grade and from-date (the one already set, if any, kept
     * as an older version), and writes its RATE_SET record and the ROLLUP and TOTALS lines it moved.
     * Answers the new version's number. The caller commits.
     */
    private static int apply(Connection c, String sheet, String user, Entry e) throws SQLException {
        Rollup.Snapshot before = Rollup.before(c, sheet);
        Date from = e.from() == null ? null : Date.valueOf(e.from());
        Date to = e.to() == null ? null : Date.valueOf(e.to());
        // Saved with a from-date on or after the sheet's today: forward-only, for claims added from now on.
        Long after = e.from() != null && !e.from().isBefore(SheetController.today(c, sheet)) ? lastClaim(c) : null;
        Long id = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, e.grade());
            ps.setDate(3, from);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    id = rs.getLong(1);
                }
            }
        }
        if (id != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate_version (rate_id, version, pct, to_date, after_claim, sheet_id) "
                            + "SELECT id, version, pct, to_date, after_claim, sheet_id FROM rate WHERE id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE rate SET pct = ?, to_date = ?, after_claim = ?, version = version + 1 WHERE id = ?")) {
                ps.setBigDecimal(1, e.pct());
                ps.setDate(2, to);
                ps.setObject(3, after);
                ps.setLong(4, id);
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rate (sheet_id, grade, pct, from_date, to_date, after_claim) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, e.grade());
                ps.setBigDecimal(3, e.pct());
                ps.setDate(4, from);
                ps.setDate(5, to);
                ps.setObject(6, after);
                ps.executeUpdate();
            }
        }
        List<String> fields = new ArrayList<>(List.of("grade=" + e.grade(), "rate=" + e.pct().toPlainString()));
        if (e.from() != null) {
            fields.add("from=" + e.from());
        }
        if (e.to() != null) {
            fields.add("to=" + e.to());
        }
        Audit.change("RATE_SET", sheet, user, fields.toArray(String[]::new));
        Rollup.audit(c, sheet, user, before);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT version FROM rate WHERE sheet_id = ? AND grade = ? AND from_date IS NOT DISTINCT FROM ?")) {
            ps.setString(1, sheet);
            ps.setString(2, e.grade());
            ps.setDate(3, from);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 1;
            }
        }
    }

    /**
     * The highest claim id in the store (0 for none): a forward-only rate saved now is used only by
     * claims with a greater id, which are the claims added after it, by any path, on any sheet.
     */
    private static long lastClaim(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(id), 0) FROM claim");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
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

    /** The sheet a sheet was cloned from, or null when it was not cloned. */
    static String clonedFrom(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cloned_from FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The sheets whose rates the sheet falls back on, nearest first: its parents (at most
     * {@link #MAX_LEVELS}), then, when it was cloned, the sheet it was cloned from followed by that
     * sheet's own fallbacks, and so on. A sheet is listed once; the sheet itself never.
     */
    static List<String> ancestors(Connection c, String sheet) throws SQLException {
        List<String> found = new ArrayList<>();
        String from = sheet;
        while (from != null) {
            String at = from;
            for (int levels = 0; levels < MAX_LEVELS; levels++) {
                String parent = parentOf(c, at);
                if (parent == null || parent.equals(sheet) || found.contains(parent)) {
                    break;
                }
                found.add(parent);
                at = parent;
            }
            String source = clonedFrom(c, from);
            if (source == null || source.equals(sheet) || found.contains(source)) {
                break;
            }
            found.add(source);
            from = source;
        }
        return found;
    }

    /**
     * GET /api/sheets/{id}/rates/inherited — the rates of the sheet's ancestors, nearest first (its parents up to
     * three levels up, then its clone source and that sheet's own), each a list as {@link #list} gives; as of the screen's as-of date when it has one.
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
                    shown.add(rate(r));
                }
                levels.add(shown);
            }
        }
        ctx.json(levels);
    }

    /**
     * A rate as the screen has it, with what tells which claims use which version: {@code after} (null
     * when its newest version applies to every claim; for a forward-only one, only claims with a
     * greater id use it) and {@code older}, its replaced versions newest first, each {pct, to, after}.
     */
    private static Map<String, Object> rate(Rollup.Rate r) {
        Map<String, Object> m = rate(r.grade(), r.pct(), r.from(), r.to());
        m.put("after", r.after());
        List<Map<String, Object>> older = new ArrayList<>();
        for (Rollup.Version v : r.older()) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("pct", v.pct().setScale(2).toPlainString());
            o.put("to", v.to() == null ? null : v.to().toString());
            o.put("after", v.after());
            older.add(o);
        }
        m.put("older", older);
        return m;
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
