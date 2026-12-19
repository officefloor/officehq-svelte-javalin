package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Periods on a sheet: a name (unique on the sheet, without regard to case) and a from and to date,
 * both inclusive; no two periods on a sheet overlap. A period can be closed, which fixes its
 * due-total and each person's due-total for it, and refuses any change to a claim whose due-by falls inside it.
 * It can instead be soft-closed, which fixes the same figures but leaves its claims open to change;
 * a claim added while its period is soft-closed is a late entry.
 * A claim belongs to the period whose dates
 * contain its date, or to none; the front end works that, and each period's due-total, out from
 * the periods listed here.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /**
     * A period as the front end sees it; dates are YYYY-MM-DD. A closed period has its due-total
     * fixed as it was when it was closed (two decimals); an open one has none (null). A closed period
     * also carries each person's due-total for it as fixed then (by person id; two decimals); a person
     * absent from it was added since and has 0.00. An open one has none (null). A soft-closed period
     * is not closed (claims due by a day in it can still change) but carries its figures fixed as they were
     * when it was soft-closed, as a closed one does.
     */
    public record Period(long id, String name, String from, String to, boolean closed, String closedTotal,
            Map<Long, String> closedPeople, boolean softClosed, Integer cap, Map<Long, String> closedCarried,
            Map<Long, String> openings, boolean locked) {
    }

    /** The request body of an add. */
    public record PeriodBody(String name, String from, String to, String cap) {
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = SheetController.reading(ctx, sheet)) {
            ctx.json(periods(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/periods — add a period; answers every period as it now is. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        PeriodBody body = ctx.bodyAsClass(PeriodBody.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a period needs a name");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
            // A blank from-date takes the sheet's today.
            LocalDate from = body.from() == null || body.from().isBlank() ? today : date(body.from(), "from");
            LocalDate to = date(body.to(), "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("the to-date must be on or after the from-date");
            }
            Integer cap = cap(body.cap());
            c.setAutoCommit(false);
            try {
                // Lock the sheet's row so two users adding overlapping periods at once cannot both
                // pass the overlap check.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("the name is already in use on this sheet");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(to));
                    ps.setDate(3, Date.valueOf(from));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("the period overlaps another period");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.setObject(5, cap);
                    ps.executeUpdate();
                }
                Audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name
                        + " from=" + from + " to=" + to + (cap == null ? "" : " cap=" + cap));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    /** The request body of a generate. */
    public record GenerateBody(String from, String to) {
    }

    /** The request body of an opening-balance paste: lines of name,period,amount. */
    public record OpeningsBody(String text) {
    }

    /** The answer to an opening-balance paste: how many lines went through, and every period as it now is. */
    public record OpeningsImported(int set, List<Period> periods) {
    }

    private static final java.util.regex.Pattern OPENING_AMOUNT = java.util.regex.Pattern.compile("[0-9]+\\.[0-9]{2}");

    /** An opening line that passed the checks. */
    private record Opening(long personId, String person, long periodId, String period, BigDecimal amount) {
    }

    /**
     * POST /api/sheets/{id}/openings — paste opening balances, one per line as name,period,amount: a
     * person on the sheet by name or alias (ignoring case), a period on the sheet by name (ignoring
     * case), and an amount of two decimals, 0.00 or more. Blank lines are skipped. Every line is checked
     * before any is stored; any failure refuses (400) the whole paste and writes nothing. Each line adds
     * its amount to the person's opening balance for the period (part of their carried figure for it),
     * audited as OPENING_SET. Answers how many lines went through and every period as it now is.
     */
    public static void importOpenings(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        OpeningsBody body = ctx.bodyAsClass(OpeningsBody.class);
        String text = body == null || body.text() == null ? "" : body.text();
        synchronized (Rollup.lock(sheet)) {
            try (Connection c = Database.dataSource().getConnection()) {
                SheetController.today(c, sheet); // refuses a sheet that was never loaded
                c.setAutoCommit(false);
                List<String> lines = new ArrayList<>();
                List<Opening> checked = new ArrayList<>();
                try {
                    try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                        ps.setString(1, sheet);
                        ps.executeQuery().close();
                    }
                    for (String line : text.split("\\r?\\n")) {
                        if (line.isBlank()) {
                            continue;
                        }
                        String[] f = line.split(",", -1);
                        if (f.length != 3) {
                            throw new BadRequestResponse("each line must be name,period,amount");
                        }
                        Object[] person = personNamed(c, sheet, f[0].trim());
                        if (person == null) {
                            throw new BadRequestResponse("no one on the sheet is named " + f[0].trim());
                        }
                        Object[] period = periodNamed(c, sheet, f[1].trim());
                        if (period == null) {
                            throw new BadRequestResponse("no period on the sheet is named " + f[1].trim());
                        }
                        String raw = f[2].trim();
                        if (!OPENING_AMOUNT.matcher(raw).matches()) {
                            throw new BadRequestResponse("the amount must be 0.00 or more, with two decimals");
                        }
                        checked.add(new Opening((Long) person[0], (String) person[1], (Long) period[0],
                                (String) period[1], new BigDecimal(raw).setScale(2)));
                    }
                    if (checked.isEmpty()) {
                        throw new BadRequestResponse("paste at least one line");
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "MERGE INTO period_opening t USING (VALUES (CAST(? AS BIGINT), CAST(? AS BIGINT), CAST(? AS DECIMAL(19, 2)))) s (period_id, person_id, amount)"
                                    + " ON t.period_id = s.period_id AND t.person_id = s.person_id"
                                    + " WHEN MATCHED THEN UPDATE SET t.amount = t.amount + s.amount"
                                    + " WHEN NOT MATCHED THEN INSERT (period_id, person_id, amount) VALUES (s.period_id, s.person_id, s.amount)")) {
                        for (Opening o : checked) {
                            ps.setLong(1, o.periodId());
                            ps.setLong(2, o.personId());
                            ps.setBigDecimal(3, o.amount());
                            ps.executeUpdate();
                            lines.add("OPENING_SET sheet=" + sheet + " by=" + user + " name=" + o.person()
                                    + " period=" + o.period() + " amount=" + o.amount().toPlainString());
                        }
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
                lines.forEach(Audit::record);
                ctx.json(new OpeningsImported(checked.size(), periods(c, sheet)));
            }
        }
    }

    /** The id and name of the person on the sheet with that name or alias (ignoring case), or null. */
    private static Object[] personNamed(Connection c, String sheet, String name) throws SQLException {
        if (name.isEmpty()) {
            return null;
        }
        Long id = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    id = rs.getLong(1);
                }
            }
        }
        if (id == null) {
            id = PersonController.personAliased(c, sheet, name);
        }
        if (id == null) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM person WHERE sheet_id = ? AND id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Object[] {id, rs.getString(1)} : null;
            }
        }
    }

    /** The id and name of the period on the sheet with that name (ignoring case), or null. */
    private static Object[] periodNamed(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Object[] {rs.getLong(1), rs.getString(2)} : null;
            }
        }
    }

    /** Each person's opening balance for each period of the sheet: by period id, then person id. */
    private static Map<Long, Map<Long, BigDecimal>> openings(Connection c, String sheet) throws SQLException {
        Map<Long, Map<Long, BigDecimal>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT o.period_id, o.person_id, o.amount FROM period_opening o JOIN period p ON p.id = o.period_id"
                        + " WHERE p.sheet_id = ? ORDER BY o.person_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new java.util.LinkedHashMap<>())
                            .put(rs.getLong(2), rs.getBigDecimal(3).setScale(2));
                }
            }
        }
        return out;
    }

    /** The answer to a generate: how many periods were made, and every period as it now is. */
    public record Generated(int made, List<Period> periods) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate — make one period per calendar month from the
     * from-date's month to the to-date's month, each from the first to the last day of its month and
     * named yyyy-mm, each audited as PERIOD_ADDED. A month whose name is already a period, or whose
     * days overlap a period on the sheet, is left out; the others are still made. A blank from-date
     * takes the sheet's today. A to-date before the from-date is refused (400) and writes nothing. A
     * viewer's generate goes through and makes nothing.
     */
    public static void generate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        GenerateBody body = ctx.bodyAsClass(GenerateBody.class);
        if (body == null) {
            throw new BadRequestResponse("a generate needs a to-date");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
            LocalDate from = body.from() == null || body.from().isBlank() ? today : date(body.from(), "from");
            LocalDate to = date(body.to(), "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("the to-date must be on or after the from-date");
            }
            // A viewer's generate goes through and makes nothing.
            int made = SettingsController.isViewer(c, sheet, user) ? 0
                    : generateMonths(c, sheet, user, java.time.YearMonth.from(from), java.time.YearMonth.from(to));
            ctx.json(new Generated(made, periods(c, sheet)));
        }
    }

    /** The request body of a fiscal year generate: the fiscal year's yyyy. */
    public record GenerateFyBody(String year) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate-fy — make the twelve monthly periods of fiscal year
     * FY&lt;yyyy&gt; (from the sheet's fiscal year start month of that year), exactly as a generate does.
     * A year that is not four digits is refused (400) and writes nothing.
     */
    public static void generateFy(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        GenerateFyBody body = ctx.bodyAsClass(GenerateFyBody.class);
        String raw = body == null || body.year() == null ? "" : body.year().trim();
        if (!raw.matches("[0-9]{4}") || Integer.parseInt(raw) < 1) {
            throw new BadRequestResponse("the fiscal year must be a year, yyyy");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            java.time.YearMonth first = java.time.YearMonth.of(Integer.parseInt(raw),
                    SettingsController.fiscalStartMonth(c, sheet));
            int made = generateMonths(c, sheet, user, first, first.plusMonths(11));
            ctx.json(new Generated(made, periods(c, sheet)));
        }
    }

    /** A period a generate would make: its name and its first and last day. */
    private record Span(String name, LocalDate from, LocalDate to) {
    }

    /**
     * Makes one period per calendar month from the first month to the last, each from the first to the
     * last day of its month and named yyyy-mm, as {@link #generateSpans} does. Answers how many were made.
     */
    private static int generateMonths(Connection c, String sheet, String user, java.time.YearMonth start,
            java.time.YearMonth last) throws SQLException {
        List<Span> spans = new ArrayList<>();
        for (java.time.YearMonth m = start; !m.isAfter(last); m = m.plusMonths(1)) {
            spans.add(new Span(String.format("%04d-%02d", m.getYear(), m.getMonthValue()), m.atDay(1), m.atEndOfMonth()));
        }
        return generateSpans(c, sheet, user, spans);
    }

    /**
     * Makes each period in turn, each audited as PERIOD_ADDED; one whose name is already a period, or
     * whose days overlap a period on the sheet (including one made before it here), is left out. In
     * one transaction; answers how many were made.
     */
    private static int generateSpans(Connection c, String sheet, String user, List<Span> spans) throws SQLException {
        int made;
        List<String> lines = new ArrayList<>();
        c.setAutoCommit(false);
        try {
            made = generateSpansIn(c, sheet, user, spans, lines);
            c.commit();
        } catch (RuntimeException | SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(true);
        }
        lines.forEach(Audit::record);
        return made;
    }

    /**
     * Makes each period in turn inside the caller's transaction, adding a PERIOD_ADDED line for each to
     * the lines given (for the caller to write once it commits); one whose name is already a period, or
     * whose days overlap a period on the sheet, is left out. Answers how many were made.
     */
    private static int generateSpansIn(Connection c, String sheet, String user, List<Span> spans, List<String> lines)
            throws SQLException {
        return generateSpansIn(c, sheet, user, spans, lines, new ArrayList<>());
    }

    /** As above, also collecting the id of each period made. */
    private static int generateSpansIn(Connection c, String sheet, String user, List<Span> spans, List<String> lines,
            List<Long> madeIds) throws SQLException {
        int made = 0;
        // Lock the sheet's row, as an add does, so the overlap checks hold.
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
        for (Span s : spans) {
            if (nameTaken(c, sheet, s.name()) || overlaps(c, sheet, s.from(), s.to())) {
                continue;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, s.name());
                ps.setDate(3, Date.valueOf(s.from()));
                ps.setDate(4, Date.valueOf(s.to()));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        madeIds.add(keys.getLong(1));
                    }
                }
            }
            lines.add("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + s.name()
                    + " from=" + s.from() + " to=" + s.to());
            made++;
        }
        return made;
    }

    /** The months from the first to the last as periods a generate would make, named yyyy-mm. */
    private static List<Span> monthSpans(java.time.YearMonth start, java.time.YearMonth last) {
        List<Span> spans = new ArrayList<>();
        for (java.time.YearMonth m = start; !m.isAfter(last); m = m.plusMonths(1)) {
            spans.add(new Span(String.format("%04d-%02d", m.getYear(), m.getMonthValue()), m.atDay(1), m.atEndOfMonth()));
        }
        return spans;
    }

    /** The request body of a rollover: the old fiscal year's yyyy. */
    public record RolloverBody(String year) {
    }

    /**
     * POST /api/sheets/{id}/periods/rollover — roll fiscal year FY&lt;yyyy&gt; over (a steward only;
     * 403 otherwise): makes the next fiscal year's twelve periods exactly as a fiscal year generate
     * does, then adds each person's open figure at the end of the old year's last period (the figures
     * of their counting claims due by a day in a period of the old year, OPEN or PENDING at that
     * period's end) to their opening balance for the new year's first period, each audited as
     * OPENING_SET (a person whose figure is 0.00 is left out), then audits ROLLOVER, then soft-closes every period of the old year still open, in start-date
     * order, each as a soft close would (PERIOD_SOFT_CLOSED). A year that is not
     * four digits is refused (400), a year with no periods (409); a refusal writes nothing. A period of
     * the old year is one whose from-date falls in it. A year already rolled over (and not undone) sets
     * no opening balances again. Each rollover is recorded (who, the sheet-today, the periods made and
     * the openings set) so the last one can be undone. Answers how many periods were made and every
     * period as it now is.
     */
    public static void rollover(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        RolloverBody body = ctx.bodyAsClass(RolloverBody.class);
        String raw = body == null || body.year() == null ? "" : body.year().trim();
        if (!raw.matches("[0-9]{4}") || Integer.parseInt(raw) < 1 || Integer.parseInt(raw) > 9998) {
            throw new BadRequestResponse("the fiscal year must be a year, yyyy");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                throw new io.javalin.http.ForbiddenResponse("only a steward may roll the year over");
            }
            java.time.YearMonth first = java.time.YearMonth.of(Integer.parseInt(raw),
                    SettingsController.fiscalStartMonth(c, sheet));
            LocalDate yearFrom = first.atDay(1);
            LocalDate yearTo = first.plusMonths(11).atEndOfMonth();
            java.time.YearMonth next = first.plusMonths(12);
            List<String> lines = new ArrayList<>();
            int made;
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                List<LocalDate[]> old = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT from_date, to_date FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ?")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(yearFrom));
                    ps.setDate(3, Date.valueOf(yearTo));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            old.add(new LocalDate[] {rs.getDate(1).toLocalDate(), rs.getDate(2).toLocalDate()});
                        }
                    }
                }
                if (old.isEmpty()) {
                    throw new ConflictResponse("FY" + raw + " has no periods");
                }
                LocalDate end = old.stream().map(q -> q[1]).max(LocalDate::compareTo).get();
                Map<Long, BigDecimal> open = openFigures(c, sheet, old, end);
                boolean rolledBefore;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM rollover WHERE sheet_id = ? AND fy = ? AND NOT undone")) {
                    ps.setString(1, sheet);
                    ps.setString(2, "FY" + raw);
                    try (ResultSet rs = ps.executeQuery()) {
                        rolledBefore = rs.next();
                    }
                }
                List<Long> madeIds = new ArrayList<>();
                made = generateSpansIn(c, sheet, user, monthSpans(next, next.plusMonths(11)), lines, madeIds);
                long rolloverId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rollover (sheet_id, fy, made_by, made_on) VALUES (?, ?, ?, ?)",
                        java.sql.Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setString(2, "FY" + raw);
                    ps.setString(3, user);
                    ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        rolloverId = keys.getLong(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rollover_period (rollover_id, period_id) VALUES (?, ?)")) {
                    for (long id : madeIds) {
                        ps.setLong(1, rolloverId);
                        ps.setLong(2, id);
                        ps.executeUpdate();
                    }
                }
                Object[] target = periodNamed(c, sheet, String.format("%04d-%02d", next.getYear(), next.getMonthValue()));
                if (target != null && !rolledBefore) {
                    Map<Long, String> names = new HashMap<>();
                    try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM person WHERE sheet_id = ?")) {
                        ps.setString(1, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                names.put(rs.getLong(1), rs.getString(2));
                            }
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "MERGE INTO period_opening t USING (VALUES (CAST(? AS BIGINT), CAST(? AS BIGINT), CAST(? AS DECIMAL(19, 2)))) s (period_id, person_id, amount)"
                                    + " ON t.period_id = s.period_id AND t.person_id = s.person_id"
                                    + " WHEN MATCHED THEN UPDATE SET t.amount = t.amount + s.amount"
                                    + " WHEN NOT MATCHED THEN INSERT (period_id, person_id, amount) VALUES (s.period_id, s.person_id, s.amount)")) {
                        for (Map.Entry<Long, BigDecimal> e : open.entrySet()) {
                            if (e.getValue().signum() <= 0) {
                                continue;
                            }
                            ps.setLong(1, (Long) target[0]);
                            ps.setLong(2, e.getKey());
                            ps.setBigDecimal(3, e.getValue());
                            ps.executeUpdate();
                            try (PreparedStatement log = c.prepareStatement(
                                    "INSERT INTO rollover_opening (rollover_id, period_id, person_id, amount) VALUES (?, ?, ?, ?)")) {
                                log.setLong(1, rolloverId);
                                log.setLong(2, (Long) target[0]);
                                log.setLong(3, e.getKey());
                                log.setBigDecimal(4, e.getValue());
                                log.executeUpdate();
                            }
                            lines.add("OPENING_SET sheet=" + sheet + " by=" + user + " name=" + names.get(e.getKey())
                                    + " period=" + target[1] + " amount=" + e.getValue().setScale(2).toPlainString());
                        }
                    }
                }
                lines.add("ROLLOVER sheet=" + sheet + " by=" + user + " fy=FY" + raw + " periods=" + made);
                // Every period of the old year still open is soft-closed, in start-date order.
                record Open(long id, String name, LocalDate from, LocalDate to) {
                }
                List<Open> stillOpen = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ?"
                                + " AND closed = FALSE AND soft_closed = FALSE ORDER BY from_date, id FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(yearFrom));
                    ps.setDate(3, Date.valueOf(yearTo));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            stillOpen.add(new Open(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                                    rs.getDate(4).toLocalDate()));
                        }
                    }
                }
                for (Open o : stillOpen) {
                    closeLocked(c, sheet, user, o.id(), o.name(), o.from(), o.to(), false, true, lines::add);
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            lines.forEach(Audit::record);
            ctx.json(new Generated(made, periods(c, sheet)));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/rollover/undo — undo the sheet's last rollover: removes the periods
     * it generated and takes back the amounts it added to opening balances, then audits ROLLOVER_UNDONE.
     * Refused (409) when there is no rollover to undo, when the last one was already undone, when the
     * sheet-today is no longer the day it was made, or when a claim now belongs to (is due by a day in,
     * or dated in) one of the periods it generated; refused (403) for anyone but the steward who made
     * it. A refusal writes nothing. Answers every period as it now is.
     */
    public static void undoRollover(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
            String line;
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                long rolloverId;
                String fy;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, fy, made_by, made_on, undone FROM rollover WHERE sheet_id = ? ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getBoolean(5)) {
                            throw new ConflictResponse("there is no rollover to undo");
                        }
                        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))
                                || !rs.getString(3).equals(user)) {
                            throw new io.javalin.http.ForbiddenResponse("only the steward who rolled over may undo it");
                        }
                        if (!rs.getDate(4).toLocalDate().equals(today)) {
                            throw new ConflictResponse("a rollover can only be undone on the day it was made");
                        }
                        rolloverId = rs.getLong(1);
                        fy = rs.getString(2);
                    }
                }
                List<Long> made = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT period_id FROM rollover_period WHERE rollover_id = ?")) {
                    ps.setLong(1, rolloverId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            made.add(rs.getLong(1));
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM claim k JOIN period p ON p.sheet_id = k.sheet_id WHERE k.sheet_id = ? AND p.id = ?"
                                + " AND ((k.due_by >= p.from_date AND k.due_by <= p.to_date)"
                                + " OR (k.claim_date >= p.from_date AND k.claim_date <= p.to_date))")) {
                    for (long id : made) {
                        ps.setString(1, sheet);
                        ps.setLong(2, id);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                throw new ConflictResponse("a claim belongs to a period the rollover made");
                            }
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period_opening t SET amount = amount - (SELECT o.amount FROM rollover_opening o"
                                + " WHERE o.rollover_id = ? AND o.period_id = t.period_id AND o.person_id = t.person_id)"
                                + " WHERE EXISTS (SELECT 1 FROM rollover_opening o WHERE o.rollover_id = ?"
                                + " AND o.period_id = t.period_id AND o.person_id = t.person_id)")) {
                    ps.setLong(1, rolloverId);
                    ps.setLong(2, rolloverId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM period_opening t WHERE amount = 0 AND EXISTS (SELECT 1 FROM rollover_opening o"
                                + " WHERE o.rollover_id = ? AND o.period_id = t.period_id AND o.person_id = t.person_id)")) {
                    ps.setLong(1, rolloverId);
                    ps.executeUpdate();
                }
                for (String sql : List.of(
                        "DELETE FROM period_opening WHERE period_id = ?",
                        "DELETE FROM period_person_total WHERE period_id = ?",
                        "DELETE FROM period_pool_cut WHERE period_id = ?",
                        "DELETE FROM claim_sequence WHERE period_id = ? AND sheet_id = ?",
                        "DELETE FROM period WHERE id = ? AND sheet_id = ?")) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        for (long id : made) {
                            ps.setLong(1, id);
                            if (sql.contains("sheet_id")) {
                                ps.setString(2, sheet);
                            }
                            ps.executeUpdate();
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE rollover SET undone = TRUE WHERE id = ?")) {
                    ps.setLong(1, rolloverId);
                    ps.executeUpdate();
                }
                line = "ROLLOVER_UNDONE sheet=" + sheet + " by=" + user + " fy=" + fy;
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            Audit.record(line);
            ctx.json(periods(c, sheet));
        }
    }

    /** The request body of a quarters generate: the calendar year's yyyy. */
    public record GenerateQuartersBody(String year) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate-quarters — make the four calendar quarters of a year as
     * periods named yyyy-Q1 to yyyy-Q4 (January to March, April to June, July to September, October to
     * December), each as an add would make it, audited as PERIOD_ADDED; a quarter whose name is in use
     * or whose days overlap a period is left out. A year that is not four digits is refused (400) and
     * writes nothing. Answers how many were made and every period as it now is.
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        GenerateQuartersBody body = ctx.bodyAsClass(GenerateQuartersBody.class);
        String raw = body == null || body.year() == null ? "" : body.year().trim();
        if (!raw.matches("[0-9]{4}") || Integer.parseInt(raw) < 1) {
            throw new BadRequestResponse("the year must be a year, yyyy");
        }
        int year = Integer.parseInt(raw);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.today(c, sheet); // refuses a sheet that was never loaded
            List<Span> spans = new ArrayList<>();
            for (int q = 1; q <= 4; q++) {
                java.time.YearMonth first = java.time.YearMonth.of(year, q * 3 - 2);
                spans.add(new Span(raw + "-Q" + q, first.atDay(1), first.plusMonths(2).atEndOfMonth()));
            }
            int made = generateSpans(c, sheet, user, spans);
            ctx.json(new Generated(made, periods(c, sheet)));
        }
    }

    private static boolean nameTaken(Connection c, String sheet, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean overlaps(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(to));
            ps.setDate(3, Date.valueOf(from));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/close — close a period, fixing its due-total as it is
     * now: the sum of the figures of the claims due by a day in it that counted (OPEN, PENDING or SETTLED) at
     * the end of its last day. Closing a period already closed is refused (409) and writes nothing.
     * Answers every period as it now is.
     */
    public static void close(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                SettingsController.requireAllowed(c, sheet, user, "close");
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (rs.getBoolean(4)) {
                            throw new ConflictResponse("the period is already closed");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                closeLocked(c, sheet, user, periodId, name, from, to, false, false);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    /**
     * Closes an open period whose row the caller holds locked, inside the caller's transaction:
     * fixes its due-total, each person's due-total for it and every pool member's cut as it stands
     * now, and audits PERIOD_CLOSED (with
     * auto=yes at its end when it was closed by a change of the sheet's today).
     */
    private static void closeLocked(Connection c, String sheet, String user, long periodId, String name,
            LocalDate from, LocalDate to, boolean auto, boolean soft) throws SQLException {
        closeLocked(c, sheet, user, periodId, name, from, to, auto, soft, Audit::record);
    }

    /** As above, handing the audit line to {@code audit} (so a caller may record it after commit). */
    private static void closeLocked(Connection c, String sheet, String user, long periodId, String name,
            LocalDate from, LocalDate to, boolean auto, boolean soft, java.util.function.Consumer<String> audit)
            throws SQLException {
        // A soft-closed period's figures are fixed afresh.
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
        Map<Long, BigDecimal> perPerson = dueTotals(c, sheet, from, to);
        Map<Long, BigDecimal> carried = carriedTotals(c, sheet, from, to);
        Map<Long, BigDecimal> opening = openings(c, sheet).getOrDefault(periodId, Map.of());
        for (Map.Entry<Long, BigDecimal> e : opening.entrySet()) {
            carried.merge(e.getKey(), e.getValue(), BigDecimal::add);
        }
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        for (BigDecimal t : perPerson.values()) {
            total = total.add(t);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = ?, soft_closed = ?, closed_total = ? WHERE id = ? AND sheet_id = ? AND closed = FALSE"
                        + (soft ? " AND soft_closed = FALSE" : ""))) {
            ps.setBoolean(1, !soft);
            ps.setBoolean(2, soft);
            ps.setBigDecimal(3, total);
            ps.setLong(4, periodId);
            ps.setString(5, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("the period is already closed");
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, total, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : perPerson.entrySet()) {
                ps.setLong(1, periodId);
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue());
                ps.setBigDecimal(4, carried.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2)));
                ps.addBatch();
            }
            ps.executeBatch();
        }
        PoolController.freezeCuts(c, sheet, periodId);
        audit.accept((soft ? "PERIOD_SOFT_CLOSED" : "PERIOD_CLOSED") + " sheet=" + sheet + " by=" + user + " period=" + name
                + " total=" + total.toPlainString() + (auto ? " auto=yes" : ""));
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/soft-close — soft-close an open period (by a role the
     * sheet allows to close): its due-total and each person's due-total for it are fixed as a close
     * fixes them, but claims due by a day in it can still be added and changed. Soft-closing a period already
     * closed or soft-closed is refused (409) and writes nothing. Audits PERIOD_SOFT_CLOSED. Answers
     * every period as it now is.
     */
    public static void softClose(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                SettingsController.requireAllowed(c, sheet, user, "close");
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, soft_closed FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (rs.getBoolean(4) || rs.getBoolean(5)) {
                            throw new ConflictResponse("the period is already closed");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                closeLocked(c, sheet, user, periodId, name, from, to, false, true);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    /** Whether the date falls inside a soft-closed period of the sheet. */
    static boolean softClosedOn(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND soft_closed = TRUE AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * Closes, inside the caller's transaction and after the sheet's today was set to {@code today},
     * every open period (not soft-closed: its figures stay as fixed) whose to-date plus the sheet's grace days is before it, in the order of their
     * to-dates, each as a close by hand would. Does nothing while the grace days are off.
     */
    static void autoClose(Connection c, String sheet, String user, LocalDate today) throws SQLException {
        Integer grace = SettingsController.graceDays(c, sheet);
        if (grace == null) {
            return;
        }
        record Due(long id, String name, LocalDate from, LocalDate to) {
        }
        List<Due> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND closed = FALSE AND soft_closed = FALSE AND to_date < ?"
                        + " ORDER BY to_date, id FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(today.minusDays(grace)));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.add(new Due(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                            rs.getDate(4).toLocalDate()));
                }
            }
        }
        for (Due d : due) {
            closeLocked(c, sheet, user, d.id(), d.name(), d.from(), d.to(), true, false);
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/reopen — reopen a closed period, by a steward only
     * (anyone else is refused with 403). Its fixed due-total and pool cuts are dropped, so it is live again. A
     * soft-closed period is reopened the same way. Reopening a period neither closed nor soft-closed
     * is refused (409). A refusal writes nothing. Answers
     * every period as it now is.
     */
    public static void reopen(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                SettingsController.requireAllowed(c, sheet, user, "reopen");
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, closed, soft_closed, locked FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (rs.getBoolean(4)) {
                            throw new ConflictResponse("the period is locked");
                        }
                        if (!rs.getBoolean(2) && !rs.getBoolean(3)) {
                            throw new ConflictResponse("the period is not closed");
                        }
                        name = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET closed = FALSE, soft_closed = FALSE, closed_total = NULL "
                                + "WHERE id = ? AND sheet_id = ? AND (closed = TRUE OR soft_closed = TRUE)")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the period is not closed");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                    ps.setLong(1, periodId);
                    ps.executeUpdate();
                }
                PoolController.thawCuts(c, periodId);
                Audit.record("PERIOD_REOPENED sheet=" + sheet + " by=" + user + " period=" + name);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/periods/{periodId}/lock — lock a period (see {@link #setLocked}). */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /** POST /api/sheets/{id}/periods/{periodId}/unlock — unlock a period (see {@link #setLocked}). */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    /**
     * Lock or unlock a period, by a steward only (anyone else is refused with 403). A locked period
     * cannot be reopened. Locking a locked period, or unlocking an unlocked one, is refused (409).
     * A refusal writes nothing. Answers every period as it now is.
     */
    private static void setLocked(Context ctx, boolean lock) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new io.javalin.http.ForbiddenResponse("only a steward can lock or unlock a period");
                }
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, locked FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (rs.getBoolean(2) == lock) {
                            throw new ConflictResponse(lock ? "the period is already locked" : "the period is not locked");
                        }
                        name = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET locked = ? WHERE id = ? AND sheet_id = ? AND locked = ?")) {
                    ps.setBoolean(1, lock);
                    ps.setLong(2, periodId);
                    ps.setString(3, sheet);
                    ps.setBoolean(4, !lock);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse(lock ? "the period is already locked" : "the period is not locked");
                    }
                }
                Audit.record((lock ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED") + " sheet=" + sheet + " by=" + user
                        + " period=" + name);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    /**
     * Each person's due-total for a period as the front end works it out (by person id, in the order
     * added): the figures now of their claims due by a day in it that counted by the status they had at the
     * end of the period's last day.
     */
    private static Map<Long, BigDecimal> dueTotals(Connection c, String sheet, LocalDate from, LocalDate to)
            throws SQLException {
        Map<Long, BigDecimal> out = new java.util.LinkedHashMap<>();
        Map<String, List<StatementController.Rate>> rates = StatementController.ratesByGrade(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, sheet);
        SettingsController.Dated floor = SettingsController.floor(c, sheet);
        StatementController.Late late = StatementController.late(c, sheet);
        Map<Long, List<PersonController.Hold>> holds = PersonController.holdsByPerson(c, sheet);
        java.util.Set<Long> retired = PersonController.retiredOn(c, sheet, late.today());
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
            ps.setString(1, sheet);
            Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsByPerson(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal sum = BigDecimal.ZERO.setScale(2);
                    List<PersonController.GradeFrom> personGrades = grades.getOrDefault(rs.getLong(1), List.of());
                    for (ClaimController.Claim claim : claims.getOrDefault(rs.getLong(1), List.of())) {
                        LocalDate dueBy = LocalDate.parse(claim.dueBy());
                        if (dueBy.isBefore(from) || dueBy.isAfter(to)) {
                            continue;
                        }
                        // counted by the status it had at the end of the period's last day
                        // by the live rules, except that a hold (or a retirement reached) leaves out only a claim still open now
                        String status = statusAt(claim, to);
                        if (status == null) {
                            continue;
                        }
                        boolean openNow = claim.status().equals("OPEN") || claim.status().equals("PENDING");
                        List<PersonController.Hold> personHolds = openNow
                                ? holds.getOrDefault(rs.getLong(1), List.of()) : List.of();
                        if (!PersonController.countsLive(withStatus(claim, status), personHolds,
                                openNow && retired.contains(rs.getLong(1)))) {
                            continue;
                        }
                        BigDecimal figure = StatementController.due(claim, rates, personGrades, floor, late);
                        if (figure != null) {
                            sum = sum.add(figure);
                        }
                    }
                    out.put(rs.getLong(1), sum.setScale(2));
                }
            }
        }
        return out;
    }

    /**
     * Each person's carried figure for a period as the front end works it out (by person id, in the
     * order added): the figures now of their counting claims that belong to a period ending before this
     * one starts and were still OPEN or PENDING at the end of this period's last day, under the same
     * live rules as the period figures.
     */
    private static Map<Long, BigDecimal> carriedTotals(Connection c, String sheet, LocalDate from, LocalDate to)
            throws SQLException {
        List<LocalDate[]> earlier = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM period WHERE sheet_id = ? AND to_date < ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(from));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    earlier.add(new LocalDate[] {rs.getDate(1).toLocalDate(), rs.getDate(2).toLocalDate()});
                }
            }
        }
        return openFigures(c, sheet, earlier, to);
    }

    /**
     * Each person's open figure (by person id, in the order added): the figures now of their counting
     * claims due by a day in one of the periods given (each a from and to date) that were still OPEN or
     * PENDING at the end of the day given, under the same live rules as the period figures.
     */
    private static Map<Long, BigDecimal> openFigures(Connection c, String sheet, List<LocalDate[]> earlier, LocalDate to)
            throws SQLException {
        Map<Long, BigDecimal> out = new java.util.LinkedHashMap<>();
        Map<String, List<StatementController.Rate>> rates = StatementController.ratesByGrade(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, sheet);
        SettingsController.Dated floor = SettingsController.floor(c, sheet);
        StatementController.Late late = StatementController.late(c, sheet);
        Map<Long, List<PersonController.Hold>> holds = PersonController.holdsByPerson(c, sheet);
        java.util.Set<Long> retired = PersonController.retiredOn(c, sheet, late.today());
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY list_order, id")) {
            ps.setString(1, sheet);
            Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsByPerson(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long personId = rs.getLong(1);
                    BigDecimal sum = BigDecimal.ZERO.setScale(2);
                    List<PersonController.GradeFrom> personGrades = grades.getOrDefault(personId, List.of());
                    for (ClaimController.Claim claim : claims.getOrDefault(personId, List.of())) {
                        LocalDate dueBy = LocalDate.parse(claim.dueBy());
                        if (earlier.stream().noneMatch(q -> !dueBy.isBefore(q[0]) && !dueBy.isAfter(q[1]))) {
                            continue;
                        }
                        String status = statusAt(claim, to);
                        if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
                            continue;
                        }
                        boolean openNow = claim.status().equals("OPEN") || claim.status().equals("PENDING");
                        List<PersonController.Hold> personHolds = openNow
                                ? holds.getOrDefault(personId, List.of()) : List.of();
                        if (!PersonController.countsLive(withStatus(claim, status), personHolds,
                                openNow && retired.contains(personId))) {
                            continue;
                        }
                        BigDecimal figure = StatementController.due(claim, rates, personGrades, floor, late);
                        if (figure != null) {
                            sum = sum.add(figure);
                        }
                    }
                    out.put(personId, sum.setScale(2));
                }
            }
        }
        return out;
    }

    private static final java.util.regex.Pattern LOG_LINE =
            java.util.regex.Pattern.compile("^(\\S+) by .* on (\\d{4}-\\d{2}-\\d{2}) due=.*$");

    /**
     * The status a claim had at the end of a day, as its status log records it (each line dated the
     * sheet's today when the change was made): the last line dated on or before the day; null when the
     * claim had not been added by then. A claim with no log (made before logs were kept) has its status now.
     */
    static String statusAt(ClaimController.Claim claim, LocalDate day) {
        if (claim.log().isEmpty()) {
            return claim.status();
        }
        String status = null;
        for (String line : claim.log()) {
            java.util.regex.Matcher m = LOG_LINE.matcher(line);
            if (m.matches() && !LocalDate.parse(m.group(2)).isAfter(day)) {
                status = m.group(1);
            }
        }
        return status;
    }

    private static ClaimController.Claim withStatus(ClaimController.Claim c, String status) {
        return new ClaimController.Claim(c.id(), c.personId(), c.amount(), c.date(), c.note(), status, c.number(),
                c.settledDue(), c.openedBy(), c.stated(), c.statedDue(), c.corrects(), c.correctsDate(), c.dueBy(),
                c.log(), c.deferredUntil(), c.deferred(), c.proofs(), c.splitFrom(), c.lockedBy(), c.lateEntry(), c.remindedOn(), c.grace(), c.ref(), c.tags(), c.voidReason(), c.comments(), c.editedBy(), c.settleBatch(), c.lines(), c.added(), c.reviewOn(), c.waived(), c.photoProofs(), c.held() && (c.status().equals("OPEN") || c.status().equals("PENDING")), c.shares(), c.reviewAssignee(), c.pendingOn());
    }

    /**
     * Refuses (423) a change to a claim whose due-by (for a claim about to be added, the due-by it
     * would be fixed with) falls inside a closed period of the sheet. Called by every claim change
     * before it writes anything.
     */
    static void requireOpenOn(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed = TRUE AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new HttpResponseException(423, "the claim falls due in the closed period " + rs.getString(1));
                }
            }
        }
    }

    private static List<Period> periods(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        Map<Long, Map<Long, String>> fixed = new HashMap<>();
        Map<Long, Map<Long, String>> fixedCarried = new HashMap<>();
        Map<Long, Map<Long, BigDecimal>> opening = openings(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT t.period_id, t.person_id, t.total, t.carried FROM period_person_total t"
                        + " JOIN period p ON p.id = t.period_id WHERE p.sheet_id = ? ORDER BY t.person_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    fixed.computeIfAbsent(rs.getLong(1), k -> new java.util.LinkedHashMap<>())
                            .put(rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString());
                    BigDecimal carried = rs.getBigDecimal(4); // null in a replay of a line fixed before it was kept
                    fixedCarried.computeIfAbsent(rs.getLong(1), k -> new java.util.LinkedHashMap<>())
                            .put(rs.getLong(2), (carried == null ? BigDecimal.ZERO : carried).setScale(2).toPlainString());
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date, closed, closed_total, soft_closed, claim_cap, locked FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal total = rs.getBigDecimal(6);
                    out.add(new Period(rs.getLong(1), rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getDate(4).toLocalDate().toString(),
                            rs.getBoolean(5), total == null ? null : total.setScale(2).toPlainString(),
                            rs.getBoolean(5) || rs.getBoolean(7) ? fixed.getOrDefault(rs.getLong(1), Map.of()) : null,
                            rs.getBoolean(7), rs.getObject(8, Integer.class),
                            rs.getBoolean(5) || rs.getBoolean(7) ? fixedCarried.getOrDefault(rs.getLong(1), Map.of()) : null,
                            openingStrings(opening.getOrDefault(rs.getLong(1), Map.of())), rs.getBoolean(9)));
                }
            }
        }
        return out;
    }

    private static Map<Long, String> openingStrings(Map<Long, BigDecimal> amounts) {
        Map<Long, String> out = new java.util.LinkedHashMap<>();
        amounts.forEach((k, v) -> out.put(k, v.setScale(2).toPlainString()));
        return out;
    }

    /** A typed cap on open claims per person: blank for none, else a whole number of at least 1 (400 otherwise). */
    private static Integer cap(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) {
            return null;
        }
        if (!t.matches("[0-9]{1,9}") || Integer.parseInt(t) < 1) {
            throw new BadRequestResponse("the cap must be a whole number of at least 1, or blank for none");
        }
        return Integer.parseInt(t);
    }

    /**
     * Refuses (409) opening a claim of a person whose due-by falls in a period with a cap on open
     * claims, when the person already has that many OPEN or PENDING claims due by a day in it. The
     * person's row is locked first, so two users opening claims of one person at once cannot both pass.
     */
    static void requireUnderCap(Connection c, String sheet, long personId, long claimId, LocalDate dueBy)
            throws SQLException {
        String name;
        int cap;
        LocalDate from;
        LocalDate to;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, claim_cap, from_date, to_date FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?"
                        + " AND claim_cap IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(dueBy));
            ps.setDate(3, Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                name = rs.getString(1);
                cap = rs.getInt(2);
                from = rs.getDate(3).toLocalDate();
                to = rs.getDate(4).toLocalDate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.executeQuery().close();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ? AND id <> ?"
                        + " AND status IN ('OPEN', 'PENDING') AND due_by >= ? AND due_by <= ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setLong(3, claimId);
            ps.setDate(4, Date.valueOf(from));
            ps.setDate(5, Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) >= cap) {
                    throw new ConflictResponse("this person already has " + cap
                            + " open claims in the period " + name);
                }
            }
        }
    }

    private static LocalDate date(String raw, String which) {
        try {
            return LocalDate.parse(raw == null ? "" : raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the " + which + "-date must be a date, YYYY-MM-DD");
        }
    }
}
