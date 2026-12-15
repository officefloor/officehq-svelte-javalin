package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's periods: a name unique on the sheet (without regard to case) and a from and to date,
 * inclusive, with no two periods overlapping. A claim belongs to the period whose dates contain its
 * date, or to none.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /**
     * A period as the screen shows it: dates as YYYY-MM-DD; {@code total} is the due-total fixed when it
     * was closed (two decimals), null while it is open; {@code people} each person's due-total fixed then
     * (by person id; a person not in it has 0.00), empty while it is open. {@code soft} is whether it is
     * soft-closed: its figures are fixed as for a close, but claims dated in it can still be changed
     * ({@code closed} is then false). {@code carried} is each person's carried figure fixed with their
     * due-total (by person id; a person not in it has 0.00), empty while it is open. {@code locked} is
     * whether a steward has locked it: a locked period cannot be reopened. {@code cuts} is each pool member's
     * cut fixed when it was closed or soft-closed (by pool name, then member key), empty while it is open.
     */
    record Period(long id, String name, String from, String to, boolean closed, String total,
            Map<Long, String> people, boolean soft, Integer cap, Map<Long, String> carried, Map<Long, String> openings,
            boolean locked, Map<String, Map<String, String>> cuts) {

        Period(long id, String name, String from, String to, boolean closed, String total, Map<Long, String> people,
                boolean soft, Integer cap, Map<Long, String> carried, Map<Long, String> openings, boolean locked) {
            this(id, name, from, to, closed, total, people, soft, cap, carried, openings, locked, Map.of());
        }

        Period(long id, String name, String from, String to, boolean closed, String total, Map<Long, String> people,
                boolean soft, Integer cap, Map<Long, String> carried, Map<Long, String> openings) {
            this(id, name, from, to, closed, total, people, soft, cap, carried, openings, false);
        }

        Period(long id, String name, String from, String to, boolean closed, String total, Map<Long, String> people,
                boolean soft, Integer cap, Map<Long, String> carried) {
            this(id, name, from, to, closed, total, people, soft, cap, carried, Map.of());
        }

        Period(long id, String name, String from, String to, boolean closed, String total, Map<Long, String> people,
                boolean soft, Integer cap) {
            this(id, name, from, to, closed, total, people, soft, cap, Map.of());
        }

        /** A period not soft-closed. */
        Period(long id, String name, String from, String to, boolean closed, String total, Map<Long, String> people) {
            this(id, name, from, to, closed, total, people, false, null);
        }

        Period(long id, String name, String from, String to, boolean closed, String total, Map<Long, String> people,
                boolean soft) {
            this(id, name, from, to, closed, total, people, soft, null);
        }
    }

    record ClosePeriod(String sheet, String user) {
    }

    record AddPeriod(String sheet, String user, String name, String from, String to, String cap) {
    }

    /** GET /api/sheets/{sheet}/periods -> [{id, name, from, to}] by from-date. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("sheet");
        List<Period> periods = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, from_date, to_date, closed, closed_total, soft, claim_cap, locked FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            Map<Long, Map<String, Map<String, String>>> cuts = PoolCuts.fixed(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(new Period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getBoolean(5), total(rs.getBigDecimal(6)),
                            new LinkedHashMap<>(), rs.getBoolean(7), (Integer) rs.getObject(8), new LinkedHashMap<>(), new LinkedHashMap<>(),
                            rs.getBoolean(9), cuts.getOrDefault(rs.getLong(1), Map.of())));
                }
            }
            try (PreparedStatement ps2 = c.prepareStatement(
                    "SELECT t.period_id, t.person_id, t.total, t.carried FROM period_person_total t JOIN period p ON p.id = t.period_id "
                            + "WHERE p.sheet_id = ? ORDER BY t.person_id")) {
                ps2.setString(1, sheet);
                try (ResultSet rs = ps2.executeQuery()) {
                    while (rs.next()) {
                        long periodId = rs.getLong(1);
                        for (Period p : periods) {
                            if (p.id() == periodId) {
                                p.people().put(rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)));
                                p.carried().put(rs.getLong(2), ClaimController.money(rs.getBigDecimal(4)));
                            }
                        }
                    }
                }
            }
            try (PreparedStatement ps3 = c.prepareStatement(
                    "SELECT o.period_id, o.person_id, SUM(o.amount) FROM opening_balance o JOIN period p ON p.id = o.period_id "
                            + "WHERE p.sheet_id = ? GROUP BY o.period_id, o.person_id ORDER BY o.person_id")) {
                ps3.setString(1, sheet);
                try (ResultSet rs = ps3.executeQuery()) {
                    while (rs.next()) {
                        long periodId = rs.getLong(1);
                        for (Period p : periods) {
                            if (p.id() == periodId) {
                                p.openings().put(rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)));
                            }
                        }
                    }
                }
            }
        }
        ctx.json(periods);
    }

    /**
     * POST /api/periods {sheet, user, name, from, to} -> {id, name, from, to}; refused (400) for a blank
     * name or a bad date or a from after its to, and (409) for a name already on the sheet or dates
     * that overlap another period.
     */
    public static void add(Context ctx) throws SQLException {
        AddPeriod body = ctx.bodyAsClass(AddPeriod.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String name = trimmed(body.name());
        if (name.isEmpty()) {
            throw new BadRequestResponse("A period needs a name");
        }
        LocalDate from = date(body.from(), "from");
        LocalDate to = date(body.to(), "to");
        if (from.isAfter(to)) {
            throw new BadRequestResponse("The from-date must be on or before the to-date");
        }
        Integer cap = cap(body.cap());
        SheetController.today(sheet); // the sheet must exist
        long id;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Lock the sheet's row, so two adds on one sheet are checked one at a time.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM period WHERE sheet_id = ? AND (name_key = LOWER(?) OR (from_date <= ? AND to_date >= ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(to));
                    ps.setDate(4, Date.valueOf(from));
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) > 0) {
                            throw new ConflictResponse("The name is taken, or the dates overlap another period");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) VALUES (?, ?, ?, ?, ?)",
                        PreparedStatement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.setObject(5, cap);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                Audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name + " from=" + from
                        + " to=" + to + (cap == null ? "" : " cap=" + cap));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(new Period(id, name, from.toString(), to.toString(), false, null, Map.of(), false, cap));
    }

    /** A period's cap on open claims per person: blank for none, else a whole number of at least 1. */
    private static Integer cap(String text) {
        String t = trimmed(text);
        if (t.isEmpty()) {
            return null;
        }
        if (!t.matches("\\d{1,9}") || Integer.parseInt(t) < 1) {
            throw new BadRequestResponse("The cap must be a whole number of at least 1, or blank for none");
        }
        return Integer.parseInt(t);
    }

    /**
     * Refuse (409) opening a claim of {@code personId} due by {@code dueBy} when the period containing that
     * date has a cap and the person already has that many OPEN or PENDING claims due by a date in it; within
     * the caller's transaction, after it has locked the sheet's row.
     */
    static void refuseIfCapped(Connection c, String sheet, long personId, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, p.claim_cap, (SELECT COUNT(*) FROM claim k WHERE k.sheet_id = p.sheet_id AND k.person_id = ? "
                        + "AND k.status IN ('OPEN', 'PENDING') AND k.due_by >= p.from_date AND k.due_by <= p.to_date) "
                        + "FROM period p WHERE p.sheet_id = ? AND p.claim_cap IS NOT NULL AND p.from_date <= ? AND p.to_date >= ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(dueBy));
            ps.setDate(4, Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(3) >= rs.getInt(2)) {
                    throw new ConflictResponse("The person already has " + rs.getInt(2) + " open claims in the period "
                            + rs.getString(1));
                }
            }
        }
    }

    record GeneratePeriods(String sheet, String user, String from, String to) {
    }

    /**
     * POST /api/periods/generate {sheet, user, from, to} -> [period], the periods made: one per calendar
     * month from the from-date's month to the to-date's month, each from its first to its last day and
     * named yyyy-mm, each audited as PERIOD_ADDED. A month whose name is already a period on the sheet, or
     * whose days overlap one, is left out. A blank date is the sheet's today. Refused (400) for a bad date
     * or a to-date before the from-date. A viewer makes none: the answer
     * is an empty list and nothing is written.
     */
    public static void generate(Context ctx) throws SQLException {
        GeneratePeriods body = ctx.bodyAsClass(GeneratePeriods.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate today = SheetController.today(sheet); // the sheet must exist
        LocalDate from = trimmed(body.from()).isEmpty() ? today : date(body.from(), "from");
        LocalDate to = trimmed(body.to()).isEmpty() ? today : date(body.to(), "to");
        if (to.isBefore(from)) {
            throw new BadRequestResponse("The to-date must be on or after the from-date");
        }
        if (SettingsController.isViewer(sheet, user)) {
            // a viewer makes nothing: every month is refused, and nothing is written
            ctx.json(List.of());
            return;
        }
        ctx.json(generateMonths(sheet, user, YearMonth.from(from), YearMonth.from(to), null));
    }

    record GenerateFiscalYear(String sheet, String user, String year) {
    }

    /**
     * POST /api/periods/generate-fy {sheet, user, year} -> [period], the periods made: the fiscal year
     * FY{year}'s twelve months, from the sheet's fiscal start month of that year, exactly as the month
     * generator makes them. Refused (400) for a year that is not four digits.
     */
    public static void generateFiscalYear(Context ctx) throws SQLException {
        GenerateFiscalYear body = ctx.bodyAsClass(GenerateFiscalYear.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String text = trimmed(body.year());
        if (!text.matches("\\d{4}")) {
            throw new BadRequestResponse("The fiscal year must be a year (YYYY)");
        }
        int year = Integer.parseInt(text);
        SheetController.today(sheet); // the sheet must exist
        ctx.json(generateMonths(sheet, user, null, null, year));
    }

    /**
     * Makes one period per month from {@code first} to {@code last}, or, given a fiscal {@code year}, the
     * twelve months of that fiscal year by the sheet's start month (read under the sheet's lock).
     */
    private static List<Period> generateMonths(String sheet, String user, YearMonth first, YearMonth last, Integer year)
            throws SQLException {
        return generateSpans(sheet, user, c -> {
            YearMonth start = first;
            YearMonth end = last;
            if (year != null) {
                start = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
                end = start.plusMonths(11);
            }
            List<Span> spans = new ArrayList<>();
            for (YearMonth m = start; !m.isAfter(end); m = m.plusMonths(1)) {
                spans.add(new Span(m.toString(), m.atDay(1), m.atEndOfMonth()));
            }
            return spans;
        });
    }

    record GenerateQuarters(String sheet, String user, String year) {
    }

    /**
     * POST /api/periods/generate-quarters {sheet, user, year} -> [period], the periods made: the four
     * calendar quarters of {year}, named yyyy-Q1 to yyyy-Q4, each as the period form adds it and audited as
     * PERIOD_ADDED. A quarter whose name is already a period on the sheet, or whose days overlap one, is
     * left out. Refused (400) for a year that is not four digits.
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        GenerateQuarters body = ctx.bodyAsClass(GenerateQuarters.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String text = trimmed(body.year());
        if (!text.matches("\\d{4}")) {
            throw new BadRequestResponse("The year must be a year (YYYY)");
        }
        int year = Integer.parseInt(text);
        SheetController.today(sheet); // the sheet must exist
        ctx.json(generateSpans(sheet, user, c -> {
            List<Span> spans = new ArrayList<>();
            for (int q = 1; q <= 4; q++) {
                YearMonth first = YearMonth.of(year, 3 * q - 2);
                spans.add(new Span(year + "-Q" + q, first.atDay(1), first.plusMonths(2).atEndOfMonth()));
            }
            return spans;
        }));
    }

    /** A period to generate: its name and its first and last day. */
    private record Span(String name, LocalDate from, LocalDate to) {
    }

    /** Works out the spans to generate, within the generator's transaction (after the sheet's row is locked). */
    @FunctionalInterface
    private interface Spans {
        List<Span> of(Connection c) throws SQLException;
    }

    /**
     * Adds each span as a period, in order, leaving out one whose name is taken or whose days overlap a
     * period on the sheet (including one just made); each made is audited as PERIOD_ADDED.
     */
    private static List<Period> generateSpans(String sheet, String user, Spans spans) throws SQLException {
        List<Period> made;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                made = addSpans(c, sheet, user, spans.of(c), Audit::record);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        return made;
    }

    /** Receives an audit record. */
    @FunctionalInterface
    private interface Recorder {
        void record(String line);
    }

    /**
     * Within the caller's transaction (after it has locked the sheet's row), adds each span as a period, in
     * order, leaving out one whose name is taken or whose days overlap a period on the sheet (including one
     * just made); each made is passed to {@code audit} as PERIOD_ADDED.
     */
    private static List<Period> addSpans(Connection c, String sheet, String user, List<Span> spans, Recorder audit)
            throws SQLException {
        List<Period> made = new ArrayList<>();
        for (Span span : spans) {
            String name = span.name();
            LocalDate start = span.from();
            LocalDate end = span.to();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM period WHERE sheet_id = ? AND (name_key = LOWER(?) OR (from_date <= ? AND to_date >= ?))")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(end));
                ps.setDate(4, Date.valueOf(start));
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getInt(1) > 0) {
                        continue;
                    }
                }
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(start));
                ps.setDate(4, Date.valueOf(end));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name + " from=" + start
                    + " to=" + end);
            made.add(new Period(id, name, start.toString(), end.toString(), false, null, Map.of()));
        }
        return made;
    }

    /** The twelve monthly spans of fiscal year FY{year}, from the sheet's fiscal start month of that year. */
    private static List<Span> fiscalYearSpans(Connection c, String sheet, int year) throws SQLException {
        YearMonth start = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
        List<Span> spans = new ArrayList<>();
        for (YearMonth m = start; !m.isAfter(start.plusMonths(11)); m = m.plusMonths(1)) {
            spans.add(new Span(m.toString(), m.atDay(1), m.atEndOfMonth()));
        }
        return spans;
    }

    record Rollover(String sheet, String user, String year) {
    }

    /**
     * POST /api/periods/rollover {sheet, user, year} -> {made}: rolls fiscal year FY{year} over. It generates
     * FY{year+1}'s twelve periods exactly as the fiscal year generator does; then each person's open figure at
     * the end of the old year's last period (the figures of their claims that count, due by a date in a period
     * of the old year, and OPEN or PENDING at that period's end) is added to their carried figure for the new
     * year's first period as an opening balance, audited as OPENING_SET (unless the year was rolled over before and that rollover was not undone); then ROLLOVER fy=FY{year} periods=made
     * is written, and every period of the old year still open is soft-closed in start-date order, each as a
     * soft close would (PERIOD_SOFT_CLOSED). Refused (400) for a year that is not four digits, (403) for a user who is not a steward,
     * and (409) for a year with no periods (or a new year left with none).
     */
    public static void rollover(Context ctx) throws SQLException {
        Rollover body = ctx.bodyAsClass(Rollover.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        String text = trimmed(body.year());
        if (!text.matches("\\d{4}")) {
            throw new BadRequestResponse("The fiscal year must be a year (YYYY)");
        }
        int year = Integer.parseInt(text);
        SheetController.today(sheet); // the sheet must exist
        List<String> audits = new ArrayList<>();
        int made;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward may roll the year over");
                }
                YearMonth oldStart = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
                LocalDate oldFrom = oldStart.atDay(1);
                LocalDate oldTo = oldStart.plusMonths(11).atEndOfMonth();
                LocalDate oldEnd = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT MAX(to_date) FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ?")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(oldFrom));
                    ps.setDate(3, Date.valueOf(oldTo));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getDate(1) != null) {
                            oldEnd = rs.getDate(1).toLocalDate();
                        }
                    }
                }
                if (oldEnd == null) {
                    throw new ConflictResponse("The fiscal year FY" + year + " has no periods");
                }
                List<Period> generated = addSpans(c, sheet, user, fiscalYearSpans(c, sheet, year + 1), audits::add);
                made = generated.size();
                long rolloverId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rollover (sheet_id, made_by, made_on, fy) VALUES (?, ?, (SELECT today FROM sheet WHERE id = ?), ?)",
                        PreparedStatement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setString(2, user);
                    ps.setString(3, sheet);
                    ps.setInt(4, year);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        rolloverId = keys.getLong(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rollover_period (rollover_id, period_id) VALUES (?, ?)")) {
                    for (Period p : generated) {
                        ps.setLong(1, rolloverId);
                        ps.setLong(2, p.id());
                        ps.executeUpdate();
                    }
                }
                long firstId;
                String firstName;
                LocalDate newFrom = oldTo.plusDays(1);
                LocalDate newTo = YearMonth.from(newFrom).plusMonths(11).atEndOfMonth();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ? ORDER BY from_date LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(newFrom));
                    ps.setDate(3, Date.valueOf(newTo));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("The fiscal year FY" + (year + 1) + " has no periods");
                        }
                        firstId = rs.getLong(1);
                        firstName = rs.getString(2);
                    }
                }
                boolean carriedBefore;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM rollover WHERE sheet_id = ? AND fy = ? AND NOT undone AND id <> ?")) {
                    ps.setString(1, sheet);
                    ps.setInt(2, year);
                    ps.setLong(3, rolloverId);
                    try (ResultSet rs = ps.executeQuery()) {
                        carriedBefore = rs.next();
                    }
                }
                // a year rolled over before (and not undone) has carried its open figures already
                Map<Long, BigDecimal> open = carriedBefore ? Map.of()
                        : Rollup.yearEndOpenByPerson(c, sheet, oldFrom, oldTo, oldEnd);
                Map<Long, String> names = new LinkedHashMap<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM person WHERE sheet_id = ?")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            names.put(rs.getLong(1), rs.getString(2));
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO opening_balance (sheet_id, period_id, person_id, amount) VALUES (?, ?, ?, ?)",
                        PreparedStatement.RETURN_GENERATED_KEYS);
                        PreparedStatement link = c.prepareStatement(
                                "INSERT INTO rollover_opening (rollover_id, opening_id) VALUES (?, ?)")) {
                    for (Map.Entry<Long, BigDecimal> e : open.entrySet()) {
                        if (e.getValue().signum() <= 0) {
                            continue;
                        }
                        ps.setString(1, sheet);
                        ps.setLong(2, firstId);
                        ps.setLong(3, e.getKey());
                        ps.setBigDecimal(4, e.getValue());
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            link.setLong(1, rolloverId);
                            link.setLong(2, keys.getLong(1));
                            link.executeUpdate();
                        }
                        audits.add("OPENING_SET sheet=" + sheet + " by=" + user + " name=" + names.get(e.getKey())
                                + " period=" + firstName + " amount=" + ClaimController.money(e.getValue()));
                    }
                }
                audits.add("ROLLOVER sheet=" + sheet + " by=" + user + " fy=FY" + year + " periods=" + made);
                // every period of the old year still open is soft-closed, in start-date order
                record Open(long id, String name, LocalDate from, LocalDate to) {
                }
                List<Open> stillOpen = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ?"
                                + " AND NOT closed AND NOT soft ORDER BY from_date, id FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(oldFrom));
                    ps.setDate(3, Date.valueOf(oldTo));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            stillOpen.add(new Open(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                                    rs.getDate(4).toLocalDate()));
                        }
                    }
                }
                for (Open p : stillOpen) {
                    closeWithin(c, sheet, user, p.id(), p.name(), p.from(), p.to(), false, true, new LinkedHashMap<>(),
                            new LinkedHashMap<>(), audits::add);
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        audits.forEach(Audit::record);
        ctx.json(Map.of("made", made));
    }

    record RolloverUndo(String sheet, String user) {
    }

    /**
     * POST /api/periods/rollover/undo {sheet, user} -> {fy}: undoes the sheet's last rollover. The periods it
     * generated are removed and the opening balances it set are taken back; audited as ROLLOVER_UNDONE
     * fy=FY{year}. Refused (403) for anyone but the steward who made it, and (409) when there is no rollover
     * left to undo, the sheet's today is no longer the day it was made, or a claim now belongs to (is dated
     * in) one of the periods it generated.
     */
    public static void rolloverUndo(Context ctx) throws SQLException {
        RolloverUndo body = ctx.bodyAsClass(RolloverUndo.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        SheetController.today(sheet); // the sheet must exist
        String audit;
        int fy;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                LocalDate today;
                try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        today = rs.getDate(1).toLocalDate();
                    }
                }
                long id;
                String madeBy;
                LocalDate madeOn;
                boolean undone;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, made_by, made_on, fy, undone FROM rollover WHERE sheet_id = ? ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("There is no rollover to undo");
                        }
                        id = rs.getLong(1);
                        madeBy = rs.getString(2);
                        madeOn = rs.getDate(3).toLocalDate();
                        fy = rs.getInt(4);
                        undone = rs.getBoolean(5);
                    }
                }
                if (undone) {
                    throw new ConflictResponse("The last rollover has already been undone");
                }
                if (!madeBy.equals(user)
                        || !SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only the steward who made the rollover may undo it");
                }
                if (!madeOn.equals(today)) {
                    throw new ConflictResponse("A rollover can only be undone on the day it was made");
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM claim cl JOIN period p ON p.sheet_id = cl.sheet_id"
                        + " AND cl.claim_date BETWEEN p.from_date AND p.to_date"
                        + " JOIN rollover_period rp ON rp.period_id = p.id WHERE rp.rollover_id = ? AND cl.sheet_id = ? LIMIT 1")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("A claim now belongs to a period the rollover generated");
                        }
                    }
                }
                update(c, "DELETE FROM opening_balance WHERE id IN (SELECT opening_id FROM rollover_opening WHERE rollover_id = ?)", id);
                update(c, "DELETE FROM opening_balance WHERE period_id IN (SELECT period_id FROM rollover_period WHERE rollover_id = ?)", id);
                update(c, "DELETE FROM period_pool_cut WHERE period_id IN (SELECT period_id FROM rollover_period WHERE rollover_id = ?)", id);
                update(c, "DELETE FROM period_person_total WHERE period_id IN (SELECT period_id FROM rollover_period WHERE rollover_id = ?)", id);
                update(c, "DELETE FROM period WHERE id IN (SELECT period_id FROM rollover_period WHERE rollover_id = ?)", id);
                update(c, "UPDATE rollover SET undone = TRUE WHERE id = ?", id);
                audit = "ROLLOVER_UNDONE sheet=" + sheet + " by=" + user + " fy=FY" + fy;
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        Audit.record(audit);
        ctx.json(Map.of("fy", "FY" + fy));
    }

    private static void update(Connection c, String sql, Long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            if (id == null) {
                ps.setNull(1, java.sql.Types.BIGINT);
            } else {
                ps.setLong(1, id);
            }
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/periods/{id}/close {sheet, user} -> the period, closed with its due-total fixed at this
     * moment; refused (409) for a period already closed.
     */
    public static void close(Context ctx) throws SQLException {
        closeOrSoft(ctx, false);
    }

    /**
     * POST /api/periods/{id}/soft-close {sheet, user} -> the period, soft-closed: its due-total and each
     * person's figure for it fixed at this moment, while claims dated in it can still be changed; audited
     * as PERIOD_SOFT_CLOSED. Refused (403) as a close is, and (409) for a period already closed or
     * soft-closed.
     */
    public static void softClose(Context ctx) throws SQLException {
        closeOrSoft(ctx, true);
    }

    private static void closeOrSoft(Context ctx, boolean soft) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        ClosePeriod body = ctx.bodyAsClass(ClosePeriod.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Lock the sheet's row, so the total is taken while no claim or rate on it changes.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, soft FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such period on this sheet");
                        }
                        if (rs.getBoolean(4) || (soft && rs.getBoolean(5))) {
                            throw new ConflictResponse("The period is already closed");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                if (!SettingsController.allowed(c, sheet, user, SettingsController.PERM_CLOSE)) {
                    throw new ForbiddenResponse("The user's role may not close a period");
                }
                Map<Long, String> people = new LinkedHashMap<>();
                Map<Long, String> carried = new LinkedHashMap<>();
                BigDecimal total = closeWithin(c, sheet, user, id, name, from, to, false, soft, people, carried);
                Map<String, Map<String, String>> cuts = PoolCuts.fixed(c, sheet).getOrDefault(id, Map.of());
                c.commit();
                ctx.json(new Period(id, name, from.toString(), to.toString(), !soft, ClaimController.money(total), people,
                        soft, null, carried, Map.of(), false, cuts));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Closes (or, with {@code soft}, soft-closes) the open or soft-closed period within the caller's
     * transaction, after it has locked the sheet's row: fixes each person's due-total and the period's
     * total afresh at this moment and audits PERIOD_CLOSED (with auto=yes at its end for a close made by a
     * change of the sheet's today), or PERIOD_SOFT_CLOSED for a soft close. Fills {@code people} with each
     * person's fixed due-total and {@code carried} with their fixed carried figure, and returns the total.
     */
    static BigDecimal closeWithin(Connection c, String sheet, String user, long id, String name, LocalDate from,
            LocalDate to, boolean auto, boolean soft, Map<Long, String> people, Map<Long, String> carried) throws SQLException {
        return closeWithin(c, sheet, user, id, name, from, to, auto, soft, people, carried, Audit::record);
    }

    /** As {@link #closeWithin(Connection, String, String, long, String, LocalDate, LocalDate, boolean, boolean, Map, Map)}, passing its audit record to {@code audit}. */
    private static BigDecimal closeWithin(Connection c, String sheet, String user, long id, String name, LocalDate from,
            LocalDate to, boolean auto, boolean soft, Map<Long, String> people, Map<Long, String> carried, Recorder audit)
            throws SQLException {
        // A soft-closed period's figures are taken afresh: its period_person_total rows go first, and the
        // live figures are computed with the period treated as open.
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET soft = FALSE, closed_total = NULL WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
        Map<Long, BigDecimal> byPerson = Rollup.periodDueByPerson(c, sheet, from, to);
        Map<Long, BigDecimal> carriedBy = Rollup.periodCarriedByPerson(c, sheet, from, to);
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, total, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : byPerson.entrySet()) {
                total = total.add(e.getValue());
                people.put(e.getKey(), ClaimController.money(e.getValue()));
                ps.setLong(1, id);
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue());
                BigDecimal kept = carriedBy.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2));
                carried.put(e.getKey(), ClaimController.money(kept));
                ps.setBigDecimal(4, kept);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = ?, soft = ?, closed_total = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBoolean(1, !soft);
            ps.setBoolean(2, soft);
            ps.setBigDecimal(3, total);
            ps.setLong(4, id);
            ps.setString(5, sheet);
            ps.executeUpdate();
        }
        // Every pool member's cut as it stands at this moment is fixed for the period.
        PoolCuts.fix(c, sheet, id);
        audit.record((soft ? "PERIOD_SOFT_CLOSED" : "PERIOD_CLOSED") + " sheet=" + sheet + " by=" + user + " period=" + name + " total="
                + ClaimController.money(total) + (auto ? " auto=yes" : ""));
        return total;
    }

    /**
     * After the sheet's today is set to {@code today}, within the caller's transaction (the sheet's row
     * locked): closes, in order of their to-dates, every open period (not a soft-closed one: its figures stay as fixed) whose to-date plus the sheet's grace
     * days is before {@code today}, each as a close by hand by {@code user} would. Grace days off: none.
     * The close follows the sheet's grace days, not the permission matrix: it is made whoever moved today.
     */
    static void autoClose(Connection c, String sheet, String user, LocalDate today) throws SQLException {
        Integer grace = SettingsController.graceDays(c, sheet);
        if (grace == null) {
            return;
        }
        record Open(long id, String name, LocalDate from, LocalDate to) {
        }
        List<Open> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND NOT closed AND NOT soft "
                        + "ORDER BY to_date, id FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate to = rs.getDate(4).toLocalDate();
                    if (to.plusDays(grace).isBefore(today)) {
                        due.add(new Open(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), to));
                    }
                }
            }
        }
        if (due.isEmpty()) {
            return;
        }
        for (Open p : due) {
            closeWithin(c, sheet, user, p.id(), p.name(), p.from(), p.to(), true, false, new LinkedHashMap<>(), new LinkedHashMap<>());
        }
    }

    record LockedPeriod(long id, String name, boolean locked) {
    }

    /**
     * POST /api/periods/{id}/lock {sheet, user} -> {id, name, locked}: the period locked, recorded as
     * PERIOD_LOCKED; refused (403) for a user who is not a steward, and (409) for a period already locked.
     */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /**
     * POST /api/periods/{id}/unlock {sheet, user} -> {id, name, locked}: the period unlocked, recorded as
     * PERIOD_UNLOCKED; refused (403) for a user who is not a steward, and (409) for a period not locked.
     */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    private static void setLocked(Context ctx, boolean lock) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        ClosePeriod body = ctx.bodyAsClass(ClosePeriod.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, locked FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such period on this sheet");
                        }
                        if (rs.getBoolean(2) == lock) {
                            throw new ConflictResponse(lock ? "The period is already locked" : "The period is not locked");
                        }
                        name = rs.getString(1);
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward may " + (lock ? "lock" : "unlock") + " a period");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET locked = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setBoolean(1, lock);
                    ps.setLong(2, id);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Audit.record((lock ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED") + " sheet=" + sheet + " by=" + user
                        + " period=" + name);
                c.commit();
                ctx.json(new LockedPeriod(id, name, lock));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/periods/{id}/reopen {sheet, user} -> the period, open again with its due-total live;
     * refused (403) for a user whose role the permission matrix does not let reopen (by default: a steward only), and (409) for a period neither closed nor soft-closed, or locked.
     */
    public static void reopen(Context ctx) throws SQLException {
        long id = ctx.pathParamAsClass("id", Long.class).get();
        ClosePeriod body = ctx.bodyAsClass(ClosePeriod.class);
        String sheet = trimmed(body.sheet());
        String user = trimmed(body.user());
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, soft, locked FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such period on this sheet");
                        }
                        if (!rs.getBoolean(4) && !rs.getBoolean(5)) {
                            throw new ConflictResponse("The period is not closed");
                        }
                        if (rs.getBoolean(6)) {
                            throw new ConflictResponse("The period is locked");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                if (!SettingsController.allowed(c, sheet, user, SettingsController.PERM_REOPEN)) {
                    throw new ForbiddenResponse("The user's role may not reopen a period");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET closed = FALSE, soft = FALSE, closed_total = NULL WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
                PoolCuts.clear(c, id);
                Audit.record("PERIOD_REOPENED sheet=" + sheet + " by=" + user + " period=" + name);
                c.commit();
                ctx.json(new Period(id, name, from.toString(), to.toString(), false, null, Map.of()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Refuse (409) a change to a claim due by {@code date} (its period follows its due-by) when a closed period on the sheet contains it;
     * within the caller's transaction, after it has locked the sheet's row.
     */
    static void refuseIfClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    // no rollback here: the caller undoes its work (a plan generator only to its savepoint)
                    throw new ConflictResponse("The claim's due-by is in the closed period " + rs.getString(1));
                }
            }
        }
    }

    /**
     * Whether a soft-closed period on the sheet contains {@code date}, the due-by a claim is fixed with: a claim added then is a late entry.
     */
    static boolean softClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM period WHERE sheet_id = ? AND soft AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) > 0;
            }
        }
    }

    private static String total(BigDecimal d) {
        return d == null ? null : ClaimController.money(d);
    }

    private static LocalDate date(String text, String which) {
        try {
            return LocalDate.parse(trimmed(text));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + "-date must be a date (YYYY-MM-DD)");
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
