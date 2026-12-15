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
import java.sql.Statement;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's periods: each a name (required, stored trimmed, unique on the sheet without regard to
 * case) and a from and to date, inclusive, from on or before to; no two periods of a sheet overlap.
 * A claim belongs to the period containing its due-by (as fixed at its creation). Which period a claim belongs to, and each open period's due-total, the screen works out from the
 * periods and claims it loads. A period can be closed: closing fixes its due-total at that moment
 * (later rate changes do not alter it), and no claim due by a date inside a closed period can be added,
 * edited, opened, settled or voided. A steward can reopen a closed period: its due-total is live
 * again and its claims can be changed again. Closing also fixes each person's due-total for the
 * period (the period's due-total is their sum); a person added later has 0.00 for it. A period can
 * instead be soft-closed: its figures are fixed the same way, but its claims can still be changed; a
 * claim added while it is soft-closed is a late entry. Closing or soft-closing also fixes every pool
 * member's cut for the period as it stands then (period_pool_cut); reopening drops them. A
 * soft-closed period can be closed (fixing the
 * figures afresh) or reopened.
 */
public final class PeriodController {

    private PeriodController() {
    }

    record PeriodInput(String name, String from, String to, String cap) {
    }

    /**
     * A period as the client sees it: dates are yyyy-mm-dd; closedTotal is the due-total fixed when
     * it was closed (null while open); closedTotals each person's due-total for it fixed then, by
     * person id (empty while open); closedCarried each person's carried figure for it fixed then, by
     * person id (empty while open).
     */
    record Period(long id, String name, String from, String to, boolean closed, String closedTotal,
            Map<Long, String> closedTotals, boolean softClosed, Integer cap, Map<Long, String> closedCarried,
            boolean locked, Map<String, Map<String, String>> closedCuts) {

        Period(long id, String name, String from, String to, boolean closed, String closedTotal,
                Map<Long, String> closedTotals, boolean softClosed, Integer cap, Map<Long, String> closedCarried,
                boolean locked) {
            this(id, name, from, to, closed, closedTotal, closedTotals, softClosed, cap, closedCarried, locked,
                    new LinkedHashMap<>());
        }
    }

    /** GET /api/sheets/{id}/periods -> [{id, name, from, to, closed, closedTotal, closedTotals}] by from-date. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(periods(c, sheet));
        }
    }

    /** One period of the sheet as the client sees it. */
    private static Period one(Connection c, String sheet, long periodId) throws SQLException {
        return periods(c, sheet).stream().filter(p -> p.id() == periodId).findFirst()
                .orElseThrow(() -> new NotFoundResponse("no such period"));
    }

    /** The sheet's periods as the client sees them, by from-date. */
    private static List<Period> periods(Connection c, String sheet) throws SQLException {
        List<Period> periods = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date, closed, closed_total, soft_closed, claim_cap, locked FROM period WHERE sheet_id = ? "
                        + "ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(new Period(rs.getLong(1), rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getDate(4).toLocalDate().toString(),
                            rs.getBoolean(5), ClaimController.moneyOrNull(rs.getBigDecimal(6)),
                            new LinkedHashMap<>(), rs.getBoolean(7), (Integer) rs.getObject(8), new LinkedHashMap<>(), rs.getBoolean(9)));
                }
            }
            try (PreparedStatement totals = c.prepareStatement(
                    "SELECT t.period_id, t.person_id, t.total, t.carried FROM period_person_total t"
                            + " JOIN period p ON p.id = t.period_id WHERE p.sheet_id = ? ORDER BY t.person_id")) {
                totals.setString(1, sheet);
                try (ResultSet rs = totals.executeQuery()) {
                    while (rs.next()) {
                        long periodId = rs.getLong(1);
                        for (Period p : periods) {
                            if (p.id() == periodId) {
                                p.closedTotals().put(rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)));
                                p.closedCarried().put(rs.getLong(2), ClaimController.money(rs.getBigDecimal(4)));
                            }
                        }
                    }
                }
            }
            try (PreparedStatement cuts = c.prepareStatement(
                    "SELECT t.period_id, t.pool_name, t.member_key, t.cut FROM period_pool_cut t"
                            + " JOIN period p ON p.id = t.period_id WHERE p.sheet_id = ?")) {
                cuts.setString(1, sheet);
                try (ResultSet rs = cuts.executeQuery()) {
                    while (rs.next()) {
                        long periodId = rs.getLong(1);
                        for (Period p : periods) {
                            if (p.id() == periodId) {
                                p.closedCuts().computeIfAbsent(rs.getString(2), k -> new LinkedHashMap<>())
                                        .put(rs.getString(3), ClaimController.money(rs.getBigDecimal(4)));
                            }
                        }
                    }
                }
            }
        }
        return periods;
    }

    /**
     * POST /api/sheets/{id}/periods {name, from, to} -> {id, name, from, to}. Refused (400) with a
     * bad name or dates or from after to, (409) when the name is taken or the dates overlap a period.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PeriodInput in = ctx.bodyAsClass(PeriodInput.class);
        String name = in == null || in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a period needs a name");
        }
        LocalDate from = SheetController.parseDate(in.from());
        LocalDate to = SheetController.parseDate(in.to());
        if (from == null || to == null) {
            throw new BadRequestResponse("from and to must be dates yyyy-mm-dd");
        }
        if (from.isAfter(to)) {
            throw new BadRequestResponse("from must be on or before to");
        }
        String capText = in.cap() == null ? "" : in.cap().trim();
        Integer cap = null;
        if (!capText.isEmpty()) {
            if (!capText.matches("[0-9]{1,6}") || Integer.parseInt(capText) < 1) {
                throw new BadRequestResponse("a cap is a whole number of at least 1");
            }
            cap = Integer.valueOf(capText);
        }
        SheetController.today(sheet); // refuses an unknown sheet
        long id;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM period WHERE sheet_id = ? AND (name_key = LOWER(?)"
                                + " OR (from_date <= ? AND to_date >= ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(to));
                    ps.setDate(4, Date.valueOf(from));
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) > 0) {
                            throw new ConflictResponse("that name is taken or those dates overlap a period");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) VALUES (?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.setObject(5, cap, java.sql.Types.INTEGER);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                Audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name
                        + " from=" + from + " to=" + to + (cap == null ? "" : " cap=" + cap));
            }
        }
        ctx.status(201).json(new Period(id, name, from.toString(), to.toString(), false, null, Map.of(), false, cap, Map.of(), false));
    }

    record GenerateInput(String from, String to) {
    }

    record Generated(int made, List<Period> periods) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate {from, to} -> {made, periods}. Makes one period per
     * calendar month from from's month to to's month, each from its first to its last day and named
     * yyyy-mm, each written as PERIOD_ADDED; a month whose name is taken or whose days overlap a
     * period is left out. Refused (400) with bad dates or to before from.
     */
    public static void generate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        GenerateInput in = ctx.bodyAsClass(GenerateInput.class);
        LocalDate from = in == null ? null : SheetController.parseDate(in.from());
        LocalDate to = in == null ? null : SheetController.parseDate(in.to());
        if (from == null || to == null) {
            throw new BadRequestResponse("from and to must be dates yyyy-mm-dd");
        }
        if (to.isBefore(from)) {
            throw new BadRequestResponse("to must be on or after from");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        if (RoleController.isViewer(sheet, user) || SheetController.isArchived(sheet)) {
            ctx.json(new Generated(0, List.of())); // a viewer (or an archived sheet) makes none
            return;
        }
        ctx.json(generateMonths(sheet, user, YearMonth.from(from), YearMonth.from(to)));
    }

    record GenerateFiscalYearInput(String year) {
    }

    private static final java.util.regex.Pattern YEAR = java.util.regex.Pattern.compile("\\d{4}");

    /**
     * POST /api/sheets/{id}/periods/generate-fy {year} -> {made, periods}. Makes the twelve monthly
     * periods of fiscal year FY<year> (from the fiscal-start-month of that calendar year) exactly as
     * generate does. Refused (400) unless the year is four digits.
     */
    public static void generateFiscalYear(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        GenerateFiscalYearInput in = ctx.bodyAsClass(GenerateFiscalYearInput.class);
        String text = in == null || in.year() == null ? "" : in.year().trim();
        if (!YEAR.matcher(text).matches()) {
            throw new BadRequestResponse("a fiscal year is a year yyyy");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        int startMonth;
        try (Connection c = Database.dataSource().getConnection()) {
            startMonth = SettingController.fiscalStartMonth(c, sheet);
        }
        YearMonth first = YearMonth.of(Integer.parseInt(text), startMonth);
        ctx.json(generateMonths(sheet, user, first, first.plusMonths(11)));
    }

    record GenerateQuartersInput(String year) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate-quarters {year} -> {made, periods}. Makes the four
     * calendar quarters of the year, named yyyy-Q1 to yyyy-Q4 (Q1 January to March, and so on), each
     * as the period form adds it and written as PERIOD_ADDED; a quarter whose name is taken or whose
     * days overlap a period is left out. Refused (400) unless the year is four digits.
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        GenerateQuartersInput in = ctx.bodyAsClass(GenerateQuartersInput.class);
        String text = in == null || in.year() == null ? "" : in.year().trim();
        if (!YEAR.matcher(text).matches()) {
            throw new BadRequestResponse("a year is yyyy");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        int year = Integer.parseInt(text);
        List<Range> quarters = new ArrayList<>();
        for (int q = 1; q <= 4; q++) {
            YearMonth start = YearMonth.of(year, q * 3 - 2);
            quarters.add(new Range(year + "-Q" + q, start.atDay(1), start.plusMonths(2).atEndOfMonth()));
        }
        ctx.json(generateRanges(sheet, user, quarters));
    }

    record RolloverInput(String year) {
    }

    /**
     * POST /api/sheets/{id}/periods/rollover {year} -> {made, periods}. Rolls fiscal year FY<year>
     * over: makes the next fiscal year's twelve periods exactly as generate-fy does, then for each
     * person their open figure at the end of the old year's last period (the figures as shown now of
     * their claims belonging to a period of the old year, OPEN or PENDING at that period's end and
     * counting then, see countsAtEnd) is added to their carried figure for the new year's first period
     * as an opening balance (OPENING_SET, for those with more than 0.00), then ROLLOVER fy=FY<year>
     * periods=<made> is written, then every period of the old year still open (neither closed nor
     * soft-closed) is soft-closed in start-date order, each as soft-close does (PERIOD_SOFT_CLOSED).
     * Rolling over again a year already rolled over (and not undone) sets
     * no opening balances a second time. A period is of the fiscal year its from-date falls in. Refused (400)
     * unless the year is four digits, (403) unless the user is a steward, (409) when the old year has
     * no periods.
     */
    public static void rollover(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        RolloverInput in = ctx.bodyAsClass(RolloverInput.class);
        String text = in == null || in.year() == null ? "" : in.year().trim();
        if (!YEAR.matcher(text).matches()) {
            throw new BadRequestResponse("a fiscal year is a year yyyy");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        int year = Integer.parseInt(text);
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can roll the year over");
                }
                int startMonth = SettingController.fiscalStartMonth(c, sheet);
                YearMonth oldFirst = YearMonth.of(year, startMonth);
                LocalDate oldStart = oldFirst.atDay(1);
                LocalDate oldEnd = oldFirst.plusMonths(11).atEndOfMonth();
                LocalDate lastEnd = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT MAX(to_date) FROM period WHERE sheet_id = ? AND from_date BETWEEN ? AND ?")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(oldStart));
                    ps.setDate(3, Date.valueOf(oldEnd));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getDate(1) != null) {
                            lastEnd = rs.getDate(1).toLocalDate();
                        }
                    }
                }
                if (lastEnd == null) {
                    throw new ConflictResponse("fiscal year FY" + year + " has no periods");
                }
                LocalDate end = lastEnd;
                Generated result = Audit.allOrNothing(() -> {
                    c.setAutoCommit(false);
                    try {
                        Map<Long, BigDecimal> open = figures(c, sheet, end,
                                "EXISTS (SELECT 1 FROM period op WHERE op.sheet_id = claim.sheet_id"
                                        + " AND op.from_date <= claim.due_by AND op.to_date >= claim.due_by"
                                        + " AND op.from_date BETWEEN ? AND ?)", oldStart, oldEnd, true);
                        YearMonth newFirst = oldFirst.plusYears(1);
                        List<Range> months = new ArrayList<>();
                        for (YearMonth m = newFirst; !m.isAfter(newFirst.plusMonths(11)); m = m.plusMonths(1)) {
                            months.add(new Range(m.toString(), m.atDay(1), m.atEndOfMonth()));
                        }
                        boolean rolledBefore;
                        try (PreparedStatement ps = c.prepareStatement(
                                "SELECT COUNT(*) FROM rollover WHERE sheet_id = ? AND fy = ? AND NOT undone")) {
                            ps.setString(1, sheet);
                            ps.setInt(2, year);
                            try (ResultSet rs = ps.executeQuery()) {
                                rs.next();
                                rolledBefore = rs.getInt(1) > 0;
                            }
                        }
                        Generated made = generateRanges(c, sheet, user, months);
                        long rolloverId;
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO rollover (sheet_id, fy, made_by, made_on) VALUES (?, ?, ?, ?)",
                                Statement.RETURN_GENERATED_KEYS)) {
                            ps.setString(1, sheet);
                            ps.setInt(2, year);
                            ps.setString(3, user);
                            ps.setDate(4, Date.valueOf(SheetController.today(sheet)));
                            ps.executeUpdate();
                            try (ResultSet rs = ps.getGeneratedKeys()) {
                                rs.next();
                                rolloverId = rs.getLong(1);
                            }
                        }
                        try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO rollover_period (rollover_id, period_id) VALUES (?, ?)")) {
                            for (Period p : made.periods()) {
                                ps.setLong(1, rolloverId);
                                ps.setLong(2, p.id());
                                ps.executeUpdate();
                            }
                        }
                        Long firstId = null;
                        String firstName = null;
                        try (PreparedStatement ps = c.prepareStatement(
                                "SELECT id, name FROM period WHERE sheet_id = ? AND from_date BETWEEN ? AND ?"
                                        + " ORDER BY from_date LIMIT 1")) {
                            ps.setString(1, sheet);
                            ps.setDate(2, Date.valueOf(newFirst.atDay(1)));
                            ps.setDate(3, Date.valueOf(newFirst.plusMonths(11).atEndOfMonth()));
                            try (ResultSet rs = ps.executeQuery()) {
                                if (rs.next()) {
                                    firstId = rs.getLong(1);
                                    firstName = rs.getString(2);
                                }
                            }
                        }
                        if (firstId != null && !rolledBefore) {
                            try (PreparedStatement ps = c.prepareStatement(
                                    "INSERT INTO opening_balance (sheet_id, person_id, period_id, amount) VALUES (?, ?, ?, ?)",
                                    Statement.RETURN_GENERATED_KEYS);
                                    PreparedStatement link = c.prepareStatement(
                                            "INSERT INTO rollover_opening (rollover_id, opening_id) VALUES (?, ?)")) {
                                for (Map.Entry<Long, BigDecimal> e : open.entrySet()) {
                                    if (e.getValue().signum() <= 0) {
                                        continue;
                                    }
                                    BigDecimal amount = e.getValue().setScale(2, java.math.RoundingMode.HALF_UP);
                                    ps.setString(1, sheet);
                                    ps.setLong(2, e.getKey());
                                    ps.setLong(3, firstId);
                                    ps.setBigDecimal(4, amount);
                                    ps.executeUpdate();
                                    try (ResultSet rs = ps.getGeneratedKeys()) {
                                        rs.next();
                                        link.setLong(1, rolloverId);
                                        link.setLong(2, rs.getLong(1));
                                        link.executeUpdate();
                                    }
                                    Audit.record("OPENING_SET sheet=" + sheet + " by=" + user + " name="
                                            + PersonController.find(c, sheet, e.getKey()).name() + " period=" + firstName
                                            + " amount=" + ClaimController.money(amount));
                                }
                            }
                        }
                        Audit.record("ROLLOVER sheet=" + sheet + " by=" + user + " fy=FY" + year
                                + " periods=" + made.made());
                        // soft-closes every still-open period of the old year, in start-date order
                        List<Range> stillOpen = new ArrayList<>();
                        List<Long> stillOpenIds = new ArrayList<>();
                        try (PreparedStatement ps = c.prepareStatement(
                                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ?"
                                        + " AND from_date BETWEEN ? AND ? AND NOT closed AND NOT soft_closed"
                                        + " ORDER BY from_date, id")) {
                            ps.setString(1, sheet);
                            ps.setDate(2, Date.valueOf(oldStart));
                            ps.setDate(3, Date.valueOf(oldEnd));
                            try (ResultSet rs = ps.executeQuery()) {
                                while (rs.next()) {
                                    stillOpenIds.add(rs.getLong(1));
                                    stillOpen.add(new Range(rs.getString(2), rs.getDate(3).toLocalDate(),
                                            rs.getDate(4).toLocalDate()));
                                }
                            }
                        }
                        for (int i = 0; i < stillOpen.size(); i++) {
                            Range r = stillOpen.get(i);
                            fix(c, sheet, user, stillOpenIds.get(i), r.name(), r.first(), r.last(), true, false);
                        }
                        c.commit();
                        return made;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                });
                ctx.json(result);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/rollover/undo -> {periods}. Undoes the sheet's last rollover:
     * the periods it generated are removed (with any figures fixed for them and opening balances on
     * them) and the opening balances it set are taken back, then ROLLOVER_UNDONE fy=FY<year> is
     * written; responds with the sheet's periods as they now are. Refused (403) unless the user is a
     * steward and made that rollover, (409) when there is no rollover, it is already undone, it was
     * made on another sheet-today, or a claim belongs to one of the periods it generated.
     */
    public static void undoRollover(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        LocalDate today = SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward can undo a rollover");
                }
                long id;
                int fy;
                String madeBy;
                LocalDate madeOn;
                boolean undone;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, fy, made_by, made_on, undone FROM rollover WHERE sheet_id = ?"
                                + " ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("there is no rollover to undo");
                        }
                        id = rs.getLong(1);
                        fy = rs.getInt(2);
                        madeBy = rs.getString(3);
                        madeOn = rs.getDate(4).toLocalDate();
                        undone = rs.getBoolean(5);
                    }
                }
                if (undone) {
                    throw new ConflictResponse("the last rollover is already undone");
                }
                if (!madeBy.equals(user)) {
                    throw new ForbiddenResponse("only " + madeBy + " who made the last rollover can undo it");
                }
                if (!madeOn.equals(today)) {
                    throw new ConflictResponse("a rollover can only be undone on the day it was made");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM claim JOIN period p ON p.sheet_id = claim.sheet_id"
                                + " AND p.from_date <= claim.due_by AND p.to_date >= claim.due_by"
                                + " WHERE claim.sheet_id = ? AND p.id IN"
                                + " (SELECT period_id FROM rollover_period WHERE rollover_id = ?)")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) > 0) {
                            throw new ConflictResponse("a claim belongs to a period the rollover made");
                        }
                    }
                }
                Audit.allOrNothing(() -> {
                    c.setAutoCommit(false);
                    try {
                        String periods = "(SELECT period_id FROM rollover_period WHERE rollover_id = ?)";
                        for (String sql : new String[] {
                                "DELETE FROM opening_balance WHERE sheet_id = ? AND id IN"
                                        + " (SELECT opening_id FROM rollover_opening WHERE rollover_id = ?)",
                                "DELETE FROM opening_balance WHERE sheet_id = ? AND period_id IN " + periods,
                                "DELETE FROM period_person_total WHERE period_id IN (SELECT id FROM period"
                                        + " WHERE sheet_id = ? AND id IN " + periods + ")",
                                "DELETE FROM period_pool_cut WHERE period_id IN (SELECT id FROM period"
                                        + " WHERE sheet_id = ? AND id IN " + periods + ")",
                                "DELETE FROM period WHERE sheet_id = ? AND id IN " + periods,
                                "UPDATE rollover SET undone = TRUE WHERE sheet_id = ? AND id = ?" }) {
                            try (PreparedStatement ps = c.prepareStatement(sql)) {
                                ps.setString(1, sheet);
                                ps.setLong(2, id);
                                ps.executeUpdate();
                            }
                        }
                        Audit.record("ROLLOVER_UNDONE sheet=" + sheet + " by=" + user + " fy=FY" + fy);
                        c.commit();
                        return null;
                    } catch (RuntimeException | SQLException e) {
                        c.rollback();
                        throw e;
                    } finally {
                        c.setAutoCommit(true);
                    }
                });
            }
        }
        list(ctx);
    }

    /** A period to generate: its name and its first and last days. */
    private record Range(String name, LocalDate first, LocalDate last) {
    }

    /** Makes one period per month from first to last (see generate). */
    private static Generated generateMonths(String sheet, String user, YearMonth firstMonth, YearMonth lastMonth)
            throws SQLException {
        List<Range> months = new ArrayList<>();
        for (YearMonth m = firstMonth; !m.isAfter(lastMonth); m = m.plusMonths(1)) {
            months.add(new Range(m.toString(), m.atDay(1), m.atEndOfMonth()));
        }
        return generateRanges(sheet, user, months);
    }

    /** Makes a period for each range in order, leaving out one whose name is taken or whose days overlap a period. */
    private static Generated generateRanges(String sheet, String user, List<Range> ranges) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return generateRanges(c, sheet, user, ranges);
        }
    }

    /** As generateRanges, on a connection the caller holds. */
    private static Generated generateRanges(Connection c, String sheet, String user, List<Range> ranges)
            throws SQLException {
        List<Period> made = new ArrayList<>();
        {
            synchronized (Audit.class) {
                for (Range r : ranges) {
                    String name = r.name();
                    LocalDate first = r.first();
                    LocalDate last = r.last();
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT COUNT(*) FROM period WHERE sheet_id = ? AND (name_key = LOWER(?)"
                                    + " OR (from_date <= ? AND to_date >= ?))")) {
                        ps.setString(1, sheet);
                        ps.setString(2, name);
                        ps.setDate(3, Date.valueOf(last));
                        ps.setDate(4, Date.valueOf(first));
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            if (rs.getInt(1) > 0) {
                                continue;
                            }
                        }
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, sheet);
                        ps.setString(2, name);
                        ps.setDate(3, Date.valueOf(first));
                        ps.setDate(4, Date.valueOf(last));
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            keys.next();
                            made.add(new Period(keys.getLong(1), name, first.toString(), last.toString(), false,
                                    null, Map.of(), false, null, Map.of(), false));
                        }
                    }
                    Audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name
                            + " from=" + first + " to=" + last);
                }
            }
        }
        return new Generated(made.size(), made);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/close -> period. Fixes the period's due-total as it
     * stands now: the figures of its claims that were OPEN, PENDING or SETTLED at the end of its last day (settled due, otherwise stated due,
     * otherwise live at the grade's rate; n/a skipped), and each person's share of it (every person
     * on the sheet, 0.00 with none). Refused (403) unless the user's role may close (perm-close;
     * standing rule: clerk and steward), (409) when already closed.
     */
    public static void close(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed FROM period WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (!SettingController.permitted(c, sheet, user, "close")) {
                            throw new ForbiddenResponse("your role cannot close a period");
                        }
                        if (rs.getBoolean(4)) {
                            throw new ConflictResponse("the period is already closed");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                ctx.json(closeNow(c, sheet, user, periodId, name, from, to, false));
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/soft-close -> period. Fixes the period's due-total and
     * each person's figure for it as close does, but its claims can still be added, edited, opened,
     * settled and voided (a claim added meanwhile is a late entry). Writes PERIOD_SOFT_CLOSED. Refused
     * (403) unless the user's role may close (perm-close), (409) when already soft-closed or closed.
     */
    public static void softClose(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, soft_closed FROM period WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (!SettingController.permitted(c, sheet, user, "close")) {
                            throw new ForbiddenResponse("your role cannot close a period");
                        }
                        if (rs.getBoolean(4) || rs.getBoolean(5)) {
                            throw new ConflictResponse("the period is already closed");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                ctx.json(fix(c, sheet, user, periodId, name, from, to, true, false));
            }
        }
    }

    /**
     * Closes an open period as it stands now (see close), writing PERIOD_CLOSED, with auto=yes at its
     * end when closed by a today change. The caller holds the Audit lock.
     */
    private static Period closeNow(Connection c, String sheet, String user, long periodId, String name,
            LocalDate from, LocalDate to, boolean auto) throws SQLException {
        return fix(c, sheet, user, periodId, name, from, to, false, auto);
    }

    /**
     * Fixes a period's figures as they stand now, dropping any fixed before (a soft close's), and marks
     * it closed or soft-closed, writing PERIOD_CLOSED or PERIOD_SOFT_CLOSED. The caller holds the Audit lock.
     */
    private static Period fix(Connection c, String sheet, String user, long periodId, String name,
            LocalDate from, LocalDate to, boolean soft, boolean auto) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
        Map<String, Map<String, String>> shownCuts = fixCuts(c, sheet, periodId);
        Map<Long, BigDecimal> perPerson = dueTotals(c, sheet, from, to);
        Map<Long, BigDecimal> carried = carriedTotals(c, sheet, from, to);
        // with each person's opening balance for the period
        OpeningController.openings(c, sheet, periodId).forEach((person, amount) -> carried.computeIfPresent(person, (k, v) -> v.add(amount)));
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        Map<Long, String> shown = new LinkedHashMap<>();
        Map<Long, String> shownCarried = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, total, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : perPerson.entrySet()) {
                BigDecimal personCarried = carried.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2));
                total = total.add(e.getValue());
                shown.put(e.getKey(), ClaimController.money(e.getValue()));
                shownCarried.put(e.getKey(), ClaimController.money(personCarried));
                ps.setLong(1, periodId);
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue());
                ps.setBigDecimal(4, personCarried);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = ?, soft_closed = ?, closed_total = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBoolean(1, !soft);
            ps.setBoolean(2, soft);
            ps.setBigDecimal(3, total);
            ps.setLong(4, periodId);
            ps.setString(5, sheet);
            ps.executeUpdate();
        }
        Audit.record((soft ? "PERIOD_SOFT_CLOSED" : "PERIOD_CLOSED") + " sheet=" + sheet + " by=" + user + " period=" + name
                + " total=" + ClaimController.money(total) + (auto ? " auto=yes" : ""));
        return new Period(periodId, name, from.toString(), to.toString(), true, ClaimController.money(total), shown, soft,
                capOf(c, periodId), shownCarried, lockedOf(c, periodId), shownCuts);
    }

    /**
     * Fixes every pool member's cut for a period as the cuts stand now (PoolController.cuts), dropping
     * any fixed before; returns them as shown, by pool name and member key. A pool showing no cuts has
     * none. The caller holds the Audit lock.
     */
    private static Map<String, Map<String, String>> fixCuts(Connection c, String sheet, long periodId)
            throws SQLException {
        dropCuts(c, periodId);
        Map<String, Map<String, String>> shown = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_pool_cut (period_id, pool_name, member_key, cut) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<String, Map<String, BigDecimal>> pool : PoolController.cuts(c, sheet).entrySet()) {
                Map<String, String> cuts = new LinkedHashMap<>();
                for (Map.Entry<String, BigDecimal> e : pool.getValue().entrySet()) {
                    ps.setLong(1, periodId);
                    ps.setString(2, pool.getKey());
                    ps.setString(3, e.getKey());
                    ps.setBigDecimal(4, e.getValue());
                    ps.executeUpdate();
                    cuts.put(e.getKey(), ClaimController.money(e.getValue()));
                }
                shown.put(pool.getKey(), cuts);
            }
        }
        return shown;
    }

    /** Drops the cuts fixed for a period. */
    private static void dropCuts(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_pool_cut WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
    }

    /**
     * After the sheet's today has changed: closes every open period whose to-date plus the sheet's
     * grace days is before today, in order of their to-dates, each as a close by hand would (auto=yes).
     * Nothing when grace days are off. The caller holds the Audit lock.
     */
    static void autoClose(Connection c, String sheet, String user, LocalDate today) throws SQLException {
        Integer grace = SettingController.graceDays(c, sheet);
        if (grace == null) {
            return;
        }
        record Due(long id, String name, LocalDate from, LocalDate to) {
        }
        List<Due> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND NOT closed AND NOT soft_closed "
                        + "AND DATEADD('DAY', ?, to_date) < ? ORDER BY to_date")) {
            ps.setString(1, sheet);
            ps.setInt(2, grace);
            ps.setDate(3, Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.add(new Due(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                            rs.getDate(4).toLocalDate()));
                }
            }
        }
        for (Due d : due) {
            closeNow(c, sheet, user, d.id(), d.name(), d.from(), d.to(), true);
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/lock -> period. Locks the period (a locked period cannot
     * be reopened), writing PERIOD_LOCKED. Refused (403) unless the user is a steward, (409) when the
     * period is already locked.
     */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/unlock -> period. Unlocks a locked period, writing
     * PERIOD_UNLOCKED. Refused (403) unless the user is a steward, (409) when the period is not locked.
     */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    private static void setLocked(Context ctx, boolean lock) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, locked FROM period WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, user))) {
                            throw new ForbiddenResponse("only a steward can lock or unlock a period");
                        }
                        if (rs.getBoolean(2) == lock) {
                            throw new ConflictResponse(lock ? "the period is already locked" : "the period is not locked");
                        }
                        name = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET locked = ? WHERE id = ? AND sheet_id = ?")) {
                    ps.setBoolean(1, lock);
                    ps.setLong(2, periodId);
                    ps.setString(3, sheet);
                    ps.executeUpdate();
                }
                Audit.record((lock ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED") + " sheet=" + sheet + " by=" + user
                        + " period=" + name);
            }
            ctx.json(one(c, sheet, periodId));
        }
    }

    /** Whether a period is locked. */
    private static boolean lockedOf(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT locked FROM period WHERE id = ?")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/reopen -> period. Makes a closed period's due-total
     * live again (its fixed figure is dropped) and lets its claims be changed again. Refused (403)
     * unless the user's role may reopen (perm-reopen; standing rule: a steward), (409) when the period is not closed.
     */
    public static void reopen(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, soft_closed, locked FROM period WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (!SettingController.permitted(c, sheet, user, "reopen")) {
                            throw new ForbiddenResponse("your role cannot reopen a period");
                        }
                        if (!rs.getBoolean(4) && !rs.getBoolean(5)) {
                            throw new ConflictResponse("the period is not closed");
                        }
                        if (rs.getBoolean(6)) {
                            throw new ConflictResponse("the period is locked");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM period_person_total WHERE period_id = ?")) {
                    ps.setLong(1, periodId);
                    ps.executeUpdate();
                }
                dropCuts(c, periodId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET closed = FALSE, soft_closed = FALSE, closed_total = NULL WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.record("PERIOD_REOPENED sheet=" + sheet + " by=" + user + " period=" + name);
                ctx.json(new Period(periodId, name, from.toString(), to.toString(), false, null, Map.of(), false,
                        capOf(c, periodId), Map.of(), false));
            }
        }
    }

    /**
     * The columns on claim (unaliased) a claim's counting toward a period is decided by: the status it
     * had at the end of the period's last day (the one parameter) as its status log records it (null
     * when it was added after), whether it is deferred now, and whether the sheet's today has reached its person's retirement date.
     */
    private static final String AT_END = "(SELECT l.status FROM claim_log l WHERE l.claim_id = claim.id"
            + " AND (l.on_date IS NULL OR l.on_date <= ?) ORDER BY l.id DESC LIMIT 1), " + ClaimController.DEFERRED
            + ", " + Rollup.RETIRED_REACHED;

    /**
     * Whether a claim counts toward a period by the status it had at the end of the period's last
     * day: OPEN, PENDING or SETTLED then; left out when deferred now, or when OPEN or PENDING then, OPEN or
     * PENDING now, unbound by a statement, and the sheet's today has reached its person's retirement
     * date, as the live rules say. A hold leaves nothing out.
     */
    private static boolean countsAtEnd(String status, String now, boolean deferred, boolean stated,
            boolean retired) {
        if (status == null || deferred) {
            return false;
        }
        boolean liveNow = "OPEN".equals(now) || "PENDING".equals(now);
        if (retired && !stated && liveNow && ("OPEN".equals(status) || "PENDING".equals(status))) {
            return false;
        }
        return switch (status) {
            case "SETTLED", "PENDING", "OPEN" -> true;
            default -> false;
        };
    }

    /**
     * Each person's due-total of the claims due by a date from..to that count as of the end of to (see
     * countsAtEnd), each at its figure as shown now, as the screen works it out:
     * every person on the sheet, in their list positions (0.00 with none).
     */
    private static Map<Long, BigDecimal> dueTotals(Connection c, String sheet, LocalDate from, LocalDate to)
            throws SQLException {
        return figures(c, sheet, to, "due_by BETWEEN ? AND ?", from, to, false);
    }

    /**
     * Each person's carried figure for a period from..to: the figures as shown now of their claims
     * belonging to a period of the sheet (by due-by) ending before from, that were still OPEN or
     * PENDING at the end of to by the status log and count then (see countsAtEnd), as the screen
     * works it out: every person on the sheet, in their list positions (0.00 with none).
     */
    private static Map<Long, BigDecimal> carriedTotals(Connection c, String sheet, LocalDate from, LocalDate to)
            throws SQLException {
        return figures(c, sheet, to, "due_by < ? AND EXISTS (SELECT 1 FROM period op WHERE op.sheet_id = claim.sheet_id"
                + " AND op.from_date <= claim.due_by AND op.to_date >= claim.due_by AND op.to_date < ?)", from, from, true);
    }

    /**
     * Each person's sum of the figures as shown now of their claims matching where (on claim,
     * unaliased, with two date parameters) that count as of the end of end (see countsAtEnd); only
     * those OPEN or PENDING then when live: every person on the sheet, in their list positions.
     */
    private static Map<Long, BigDecimal> figures(Connection c, String sheet, LocalDate end, String where,
            LocalDate first, LocalDate second, boolean live) throws SQLException {
        LocalDate to = end;
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY position")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    totals.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                }
            }
        }
        SettingController.Late late = SettingController.late(c, sheet);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, amount, claim_date, settled_due, stated_due, status, " + SettingController.ROUND_DATE
                        + ", due_by, stated, stated_na, " + AT_END + ", id AS claim_id, waived FROM claim "
                        + "WHERE sheet_id = ? AND " + where)) {
            ps.setDate(1, Date.valueOf(to));
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(first));
            ps.setDate(4, Date.valueOf(second));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (live && !"OPEN".equals(rs.getString(11)) && !"PENDING".equals(rs.getString(11))) {
                        continue;
                    }
                    if (!countsAtEnd(rs.getString(11), rs.getString(6), rs.getBoolean(12), rs.getBoolean(9),
                            rs.getBoolean(13))) {
                        continue;
                    }
                    BigDecimal settled = rs.getBigDecimal(4);
                    BigDecimal stated = rs.getBigDecimal(5);
                    // a SETTLED claim keeps the figure frozen when it was settled; one settled with no figure (n/a) stays live
                    boolean frozen = settled != null;
                    BigDecimal figure = frozen ? settled
                            : stated != null ? stated
                            : ClaimController.boundNa(rs.getString(6), rs.getBoolean(9), rs.getBoolean(10)) ? null
                            : ClaimController.currentDue(c, sheet, rs.getLong(1), rs.getLong("claim_id"), rs.getBigDecimal(2),
                                    rs.getDate(3).toLocalDate(), rs.getDate(7).toLocalDate());
                    // a figure a statement bound has its late charge in it already
                    if (!frozen && stated == null) {
                        figure = late.withCharge(rs.getString(6), rs.getBoolean("waived"), rs.getLong(1), rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), rs.getDate(8).toLocalDate(), figure);
                    }
                    if (figure != null) {
                        totals.merge(rs.getLong(1), figure, BigDecimal::add);
                    }
                }
            }
        }
        return totals;
    }

    /**
     * After a claim has been added: when its due-by (as fixed at its creation) falls inside a
     * soft-closed period of the sheet, marks it a late entry and answers true.
     */
    static boolean markLateEntry(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE claim SET late_entry = TRUE WHERE id = ? AND sheet_id = ? AND EXISTS (SELECT 1 FROM period p"
                        + " WHERE p.sheet_id = ? AND p.soft_closed AND p.from_date <= claim.due_by AND p.to_date >= claim.due_by)")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            ps.setString(3, sheet);
            return ps.executeUpdate() > 0;
        }
    }

    /** Refused (409) when the date (a claim's due-by) falls inside a closed period of the sheet. */
    static void refuseIfClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("the period " + rs.getString(1) + " is closed");
                }
            }
        }
    }

    /** The period's cap on each person's OPEN or PENDING claims in it; null with none. */
    static Integer capOf(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT claim_cap FROM period WHERE id = ?")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? (Integer) rs.getObject(1) : null;
            }
        }
    }

    /**
     * Refuses (409) opening a claim of the person due by the date when the period containing that
     * date has a cap and the person already has that many OPEN or PENDING claims due within it.
     */
    static void refuseIfCapped(Connection c, String sheet, long personId, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, p.claim_cap, (SELECT COUNT(*) FROM claim cl WHERE cl.sheet_id = p.sheet_id"
                        + " AND cl.person_id = ? AND cl.status IN ('OPEN', 'PENDING')"
                        + " AND cl.due_by >= p.from_date AND cl.due_by <= p.to_date)"
                        + " FROM period p WHERE p.sheet_id = ? AND p.claim_cap IS NOT NULL"
                        + " AND p.from_date <= ? AND p.to_date >= ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(dueBy));
            ps.setDate(4, Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getInt(3) >= rs.getInt(2)) {
                    throw new ConflictResponse("the person already has " + rs.getInt(2)
                            + " open claims in the period " + rs.getString(1));
                }
            }
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
