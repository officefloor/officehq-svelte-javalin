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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's periods: a name (unique on the sheet, without regard to case) and a from and to date,
 * both inclusive. No two periods overlap. A claim belongs to the period whose dates contain its
 * due-by (fixed at creation), or to none. Listed by from-date.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Period> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, from_date, to_date, closed, closed_total, soft, claim_cap, locked FROM period WHERE sheet_id = ? ORDER BY from_date, id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new Period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                                rs.getDate(4).toLocalDate().toString(), rs.getBoolean(5),
                                ClaimController.money(rs.getBigDecimal(6)), new LinkedHashMap<>(), new LinkedHashMap<>(), rs.getBoolean(7),
                                (Integer) rs.getObject(8), new LinkedHashMap<>(), rs.getBoolean(9), new LinkedHashMap<>()));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT t.period_id, t.person_id, t.total, t.carried FROM period_person_total t JOIN period p ON p.id = t.period_id"
                            + " WHERE p.sheet_id = ? AND p.closed ORDER BY t.person_id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long periodId = rs.getLong(1);
                        for (Period period : out) {
                            if (period.id() == periodId) {
                                period.personTotals().put(String.valueOf(rs.getLong(2)),
                                        ClaimController.money(rs.getBigDecimal(3)));
                                period.personCarried().put(String.valueOf(rs.getLong(2)),
                                        ClaimController.money(rs.getBigDecimal(4)));
                            }
                        }
                    }
                }
            }
            for (Period period : out) {
                period.personOpenings().putAll(openingsOf(c, period.id()));
                if (period.closed()) {
                    period.poolCuts().putAll(PoolCuts.fixed(c, period.id()));
                }
            }
        }
        ctx.json(out);
    }

    /**
     * POST /api/sheets/{id}/periods — body {@code {"name": ..., "from": ..., "to": ..., "cap": ...}}
     * adds a period. The cap, the most OPEN or PENDING claims a person may have in it, is a whole
     * number of at least 1, or blank for none.
     */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        PeriodRequest body = ctx.bodyAsClass(PeriodRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        String rawCap = body == null || body.cap() == null ? "" : body.cap().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter a period name.");
        }
        Integer cap = cap(rawCap);
        LocalDate from;
        LocalDate to;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Locks the sheet's row until commit, so two periods added at once cannot overlap;
                // 404 when the sheet does not exist.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                from = rawFrom.isEmpty() ? SheetController.today(c, sheet) : date(rawFrom, "from-date");
                if (rawTo.isEmpty()) {
                    throw new BadRequestResponse("Enter the to-date.");
                }
                to = date(rawTo, "to-date");
                if (to.isBefore(from)) {
                    throw new BadRequestResponse("The to-date must be on or after the from-date.");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("There is already a period named " + rs.getString(1) + ".");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ? ORDER BY from_date LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(to));
                    ps.setDate(3, Date.valueOf(from));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("The period overlaps period " + rs.getString(1) + ".");
                        }
                    }
                }
                long id;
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
                c.commit();
                if (cap == null) {
                    Audit.change("PERIOD_ADDED", sheet, Audit.user(ctx), "period=" + name, "from=" + from, "to=" + to);
                } else {
                    Audit.change("PERIOD_ADDED", sheet, Audit.user(ctx), "period=" + name, "from=" + from, "to=" + to,
                            "cap=" + cap);
                }
                ctx.status(201).json(new Period(id, name, from.toString(), to.toString(), false, null, Map.of(), Map.of(), false, cap, Map.of(), false, Map.of()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/generate — body {@code {"from": ..., "to": ...}} adds one period
     * per calendar month from the from-date's month to the to-date's month, each from the first to
     * the last day of its month and named yyyy-mm. A month whose name is already a period, or whose
     * days overlap a period on the sheet, is left out. Blank dates take the sheet's today; a to-date
     * before the from-date is refused (400). Answers {@code {"made": n, "periods": [...]}}.
     */
    public static void generate(Context ctx) throws SQLException {
        PeriodRequest body = ctx.bodyAsClass(PeriodRequest.class);
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        generate(ctx, (c, sheet) -> {
            LocalDate today = rawFrom.isEmpty() || rawTo.isEmpty() ? SheetController.today(c, sheet) : null;
            LocalDate from = rawFrom.isEmpty() ? today : date(rawFrom, "from-date");
            LocalDate to = rawTo.isEmpty() ? today : date(rawTo, "to-date");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("The to-date must be on or after the from-date.");
            }
            return new YearMonth[] {YearMonth.from(from), YearMonth.from(to)};
        });
    }

    /**
     * POST /api/sheets/{id}/periods/generate-fy — body {@code {"year": yyyy}} generates the twelve
     * monthly periods of fiscal year FY&lt;yyyy&gt; (from the sheet's fiscal year start month in that
     * calendar year), exactly as {@link #generate(Context)} does. A year that is not four digits is
     * refused (400). Answers {@code {"made": n, "periods": [...]}}.
     */
    public static void generateFiscalYear(Context ctx) throws SQLException {
        FiscalYearRequest body = ctx.bodyAsClass(FiscalYearRequest.class);
        String rawYear = body == null || body.year() == null ? "" : body.year().trim();
        if (!rawYear.matches("\\d{4}")) {
            throw new BadRequestResponse("Enter the fiscal year as YYYY.");
        }
        int year = Integer.parseInt(rawYear);
        generate(ctx, (c, sheet) -> {
            YearMonth first = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
            return new YearMonth[] {first, first.plusMonths(11)};
        });
    }

    /** The first and last month to generate, worked out on the generate's transaction. */
    private interface Months {
        YearMonth[] of(Connection c, String sheet) throws SQLException;
    }

    /** One period a generate would add: its name and its first and last day. */
    private record Span(String name, LocalDate from, LocalDate to) {
    }

    /** The periods to generate, worked out on the generate's transaction. */
    private interface Spans {
        List<Span> of(Connection c, String sheet) throws SQLException;
    }

    /**
     * POST /api/sheets/{id}/periods/generate-quarters — body {@code {"year": yyyy}} adds the four
     * calendar quarters of that year, named yyyy-Q1 to yyyy-Q4, each from the first day of its first
     * month to the last day of its third. A quarter whose name is already a period, or whose days
     * overlap a period on the sheet, is left out. A year that is not four digits is refused (400).
     * Answers {@code {"made": n, "periods": [...]}}.
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        FiscalYearRequest body = ctx.bodyAsClass(FiscalYearRequest.class);
        String rawYear = body == null || body.year() == null ? "" : body.year().trim();
        if (!rawYear.matches("\\d{4}")) {
            throw new BadRequestResponse("Enter the year as YYYY.");
        }
        int year = Integer.parseInt(rawYear);
        generateSpans(ctx, (c, sheet) -> {
            List<Span> spans = new ArrayList<>();
            for (int q = 1; q <= 4; q++) {
                YearMonth first = YearMonth.of(year, q * 3 - 2);
                spans.add(new Span(year + "-Q" + q, first.atDay(1), first.plusMonths(2).atEndOfMonth()));
            }
            return spans;
        });
    }

    /**
     * Adds one period per calendar month over the months given, each from the first to the last day
     * of its month and named yyyy-mm, leaving out a month whose name is already a period or whose
     * days overlap one, and answers {@code {"made": n, "periods": [...]}}.
     */
    private static void generate(Context ctx, Months months) throws SQLException {
        generateSpans(ctx, (c, sheet) -> {
            List<Span> spans = new ArrayList<>();
            YearMonth[] range = months.of(c, sheet);
            for (YearMonth m = range[0]; !m.isAfter(range[1]); m = m.plusMonths(1)) {
                spans.add(new Span(m.toString(), m.atDay(1), m.atEndOfMonth()));
            }
            return spans;
        });
    }

    /**
     * Adds the periods given, in order, leaving out one whose name is already a period or whose days
     * overlap one, and answers {@code {"made": n, "periods": [...]}}.
     */
    private static void generateSpans(Context ctx, Spans spans) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                List<Period> made = insert(c, sheet, spans.of(c, sheet));
                c.commit();
                for (Period p : made) {
                    Audit.change("PERIOD_ADDED", sheet, user, "period=" + p.name(), "from=" + p.from(), "to=" + p.to());
                }
                ctx.json(new Generated(made.size(), made));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * Adds the periods given, in order, on the connection's transaction, leaving out one whose name
     * is already a period or whose days overlap one; answers the periods made.
     */
    private static List<Period> insert(Connection c, String sheet, List<Span> spans) throws SQLException {
        List<Period> made = new ArrayList<>();
        for (Span span : spans) {
            String name = span.name();
            LocalDate start = span.from();
            LocalDate end = span.to();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM period WHERE sheet_id = ? AND (name_key = LOWER(?) OR (from_date <= ? AND to_date >= ?)) LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(end));
                ps.setDate(4, Date.valueOf(start));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        continue;
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(start));
                ps.setDate(4, Date.valueOf(end));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    made.add(new Period(keys.getLong(1), name, start.toString(), end.toString(), false, null, Map.of(), Map.of(), false, null, Map.of(), false, Map.of()));
                }
            }
        }
        return made;
    }

    /**
     * POST /api/sheets/{id}/periods/rollover — body {@code {"year": yyyy}} rolls fiscal year
     * FY&lt;yyyy&gt; over: it generates the twelve periods of the next fiscal year exactly as
     * {@link #generateFiscalYear(Context)} does, and adds each person's open figure at the end of the
     * old year's last period (the due of their claims that count, belonging to a period of the old
     * year, OPEN or PENDING at that period's end) to their opening for the new year's first period
     * (OPENING_SET) when this rollover generated that period, then writes ROLLOVER (recording the
     * rollover so {@link #undoRollover(Context)} can take it back), then soft-closes every period of
     * the old year still open, in start-date order, as a soft close would (PERIOD_SOFT_CLOSED). Only a steward (403); a year that is not four digits, or
     * one with no periods (a period belongs to the fiscal year its from-date falls in), is refused
     * (400). Answers {@code {"made": n, "periods": [...]}}.
     */
    public static void rollover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        FiscalYearRequest body = ctx.bodyAsClass(FiscalYearRequest.class);
        String rawYear = body == null || body.year() == null ? "" : body.year().trim();
        if (!rawYear.matches("\\d{4}")) {
            throw new BadRequestResponse("Enter the fiscal year as YYYY.");
        }
        int year = Integer.parseInt(rawYear);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward may roll the year over.");
                }
                YearMonth oldFirst = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
                LocalDate oldStart = oldFirst.atDay(1);
                LocalDate oldEnd = oldFirst.plusMonths(11).atEndOfMonth();
                List<LocalDate[]> old = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT from_date, to_date FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ? ORDER BY to_date")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(oldStart));
                    ps.setDate(3, Date.valueOf(oldEnd));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            old.add(new LocalDate[] {rs.getDate(1).toLocalDate(), rs.getDate(2).toLocalDate()});
                        }
                    }
                }
                if (old.isEmpty()) {
                    throw new BadRequestResponse("The fiscal year FY" + year + " has no periods.");
                }
                LocalDate lastEnd = old.get(old.size() - 1)[1];
                // Each person's open figure at the end of the old year's last period, in list order.
                Map<Long, BigDecimal> open = new LinkedHashMap<>();
                Map<Long, String> names = new LinkedHashMap<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY COALESCE(list_pos, id), id")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            open.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                            names.put(rs.getLong(1), rs.getString(2));
                        }
                    }
                }
                Map<Long, List<PersonController.Hold>> holds = PersonController.countingHoldsBySheet(c, sheet, SheetController.today(c, sheet));
                ClaimController.Late late = ClaimController.late(c, sheet);
                for (Map.Entry<Long, List<ClaimController.Claim>> entry : ClaimController.claimsBySheet(c, sheet).entrySet()) {
                    if (!open.containsKey(entry.getKey())) {
                        continue;
                    }
                    for (ClaimController.Claim claim : entry.getValue()) {
                        LocalDate day = LocalDate.parse(claim.dueBy());
                        if (!ClaimController.countsAtEnd(claim, lastEnd, holds.getOrDefault(entry.getKey(), List.of()))) {
                            continue;
                        }
                        String status = ClaimController.statusAt(claim, lastEnd);
                        if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
                            continue;
                        }
                        if (old.stream().noneMatch(sp -> !day.isBefore(sp[0]) && !day.isAfter(sp[1]))) {
                            continue;
                        }
                        BigDecimal figure = ClaimController.withLate(ClaimController.figureOf(c, sheet, claim), late, claim);
                        if (figure != null) {
                            open.merge(entry.getKey(), figure, BigDecimal::add);
                        }
                    }
                }
                // The next fiscal year's periods, generated as the fiscal year generator does.
                YearMonth newFirst = oldFirst.plusMonths(12);
                List<Span> spans = new ArrayList<>();
                for (YearMonth m = newFirst; !m.isAfter(newFirst.plusMonths(11)); m = m.plusMonths(1)) {
                    spans.add(new Span(m.toString(), m.atDay(1), m.atEndOfMonth()));
                }
                List<Period> made = insert(c, sheet, spans);
                Long firstId = null;
                String firstName = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ? ORDER BY from_date, id LIMIT 1")) {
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
                long rolloverId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO rollover (sheet_id, fy, by_user, made_on) VALUES (?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setInt(2, year);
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
                    for (Period p : made) {
                        ps.setLong(1, rolloverId);
                        ps.setLong(2, p.id());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                List<Long> opened = new ArrayList<>();
                // Openings go only into a first period this rollover generated: a rollover that made
                // nothing (the new year is already there) carries nothing again.
                final Long first = firstId;
                if (first != null && made.stream().anyMatch(p -> p.id() == first)) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO period_opening (sheet_id, period_id, person_id, amount, by_user, rollover_id) VALUES (?, ?, ?, ?, ?, ?)")) {
                        for (Map.Entry<Long, BigDecimal> e : open.entrySet()) {
                            if (e.getValue().signum() == 0) {
                                continue;
                            }
                            ps.setString(1, sheet);
                            ps.setLong(2, firstId);
                            ps.setLong(3, e.getKey());
                            ps.setBigDecimal(4, e.getValue());
                            ps.setString(5, user);
                            ps.setLong(6, rolloverId);
                            ps.addBatch();
                            opened.add(e.getKey());
                        }
                        ps.executeBatch();
                    }
                }
                // Every period of the old year still open is soft-closed, in start-date order, as a
                // soft close would.
                List<Object[]> stillOpen = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ?"
                                + " AND NOT closed ORDER BY from_date, id FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(oldStart));
                    ps.setDate(3, Date.valueOf(oldEnd));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            stillOpen.add(new Object[] {rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate()});
                        }
                    }
                }
                List<Period> softClosed = new ArrayList<>();
                for (Object[] p : stillOpen) {
                    softClosed.add(fix(c, sheet, (Long) p[0], (String) p[1], (LocalDate) p[2], (LocalDate) p[3], true));
                }
                c.commit();
                for (Period p : made) {
                    Audit.change("PERIOD_ADDED", sheet, user, "period=" + p.name(), "from=" + p.from(), "to=" + p.to());
                }
                for (Long person : opened) {
                    Audit.change("OPENING_SET", sheet, user, "name=" + names.get(person), "period=" + firstName,
                            "amount=" + ClaimController.money(open.get(person)));
                }
                Audit.change("ROLLOVER", sheet, user, "fy=FY" + year, "periods=" + made.size());
                for (Period p : softClosed) {
                    Audit.change("PERIOD_SOFT_CLOSED", sheet, user, "period=" + p.name(), "total=" + p.closedTotal());
                }
                ctx.json(new Generated(made.size(), made));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/rollover/undo — undoes the sheet's last rollover: removes the
     * periods it generated and the opening balances it set, marks it undone and writes
     * ROLLOVER_UNDONE. Refused when there is no rollover to undo or the last one is already undone
     * (409), when the user is not a steward or not the one who made it (403), when the sheet's today
     * is not the day it was made (409), and when a claim belongs to (has its due-by in) one of the
     * periods it generated (409).
     */
    public static void undoRollover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward may undo a rollover.");
                }
                long rolloverId;
                int year;
                String by;
                LocalDate madeOn;
                boolean undone;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, fy, by_user, made_on, undone FROM rollover WHERE sheet_id = ? ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("There is no rollover to undo.");
                        }
                        rolloverId = rs.getLong(1);
                        year = rs.getInt(2);
                        by = rs.getString(3);
                        madeOn = rs.getDate(4).toLocalDate();
                        undone = rs.getBoolean(5);
                    }
                }
                if (undone) {
                    throw new ConflictResponse("The last rollover has already been undone.");
                }
                if (!by.equals(user)) {
                    throw new ForbiddenResponse("Only " + by + ", who made the last rollover, may undo it.");
                }
                if (!madeOn.equals(SheetController.today(c, sheet))) {
                    throw new ConflictResponse("A rollover can only be undone on the day it was made (" + madeOn + ").");
                }
                List<Long> periodIds = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT period_id FROM rollover_period WHERE rollover_id = ?")) {
                    ps.setLong(1, rolloverId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            periodIds.add(rs.getLong(1));
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name FROM period p JOIN claim cl ON cl.sheet_id = p.sheet_id"
                                + " AND cl.due_by >= p.from_date AND cl.due_by <= p.to_date"
                                + " WHERE p.id = ? LIMIT 1")) {
                    for (Long id : periodIds) {
                        ps.setLong(1, id);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                throw new ConflictResponse("A claim belongs to period " + rs.getString(1)
                                        + ", which the rollover generated.");
                            }
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_opening WHERE rollover_id = ?")) {
                    ps.setLong(1, rolloverId);
                    ps.executeUpdate();
                }
                for (String sql : new String[] {
                        "DELETE FROM period_opening WHERE period_id = ?",
                        "DELETE FROM period_person_total WHERE period_id = ?",
                        "DELETE FROM period_pool_cut WHERE period_id = ?",
                        "DELETE FROM period WHERE id = ?"}) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        for (Long id : periodIds) {
                            ps.setLong(1, id);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE rollover SET undone = TRUE WHERE id = ?")) {
                    ps.setLong(1, rolloverId);
                    ps.executeUpdate();
                }
                c.commit();
                Audit.change("ROLLOVER_UNDONE", sheet, user, "fy=FY" + year);
                ctx.json(Map.of("removed", periodIds.size()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /** The periods a generate made, in month order. */
    public record Generated(int made, List<Period> periods) {
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/close — closes the period, fixing its due-total at
     * that moment: the figures, as shown then, of its claims that counted (open or settled) at the end
     * of its last day by their status logs. Closing a closed period is
     * refused (409).
     */
    public static void close(Context ctx) throws SQLException {
        close(ctx, false);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/soft-close — soft-closes an open period: its
     * due-total and every person's figure for it are fixed as for a close, but claims whose due-by is inside
     * it can still be added, edited, opened, settled and voided. Soft-closing a period that is
     * closed or soft-closed is refused (409). A soft-closed period can be closed (fixing the figures
     * afresh) or reopened.
     */
    public static void softClose(Context ctx) throws SQLException {
        close(ctx, true);
    }

    private static void close(Context ctx, boolean soft) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, soft FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such period");
                        }
                        if (!SettingsController.allowed(c, sheet, Audit.user(ctx), "close")) {
                            throw new ForbiddenResponse("Your role may not close a period on this sheet.");
                        }
                        if (rs.getBoolean(4) && (soft || !rs.getBoolean(5))) {
                            throw new ConflictResponse("The period " + rs.getString(1) + " is already "
                                    + (rs.getBoolean(5) ? "soft-closed." : "closed."));
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                Period closed = fix(c, sheet, periodId, name, from, to, soft);
                c.commit();
                Audit.change(soft ? "PERIOD_SOFT_CLOSED" : "PERIOD_CLOSED", sheet, Audit.user(ctx), "period=" + name, "total=" + closed.closedTotal());
                ctx.json(closed);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * Closes the open period, fixing its due-total at this moment (see {@link #close(Context)}),
     * on the connection's transaction; the caller commits and writes PERIOD_CLOSED.
     */
    private static Period fix(Connection c, String sheet, long periodId, String name, LocalDate from, LocalDate to,
            boolean soft) throws SQLException {
        // A soft-closed period closed again: its figures are fixed afresh.
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        Map<Long, BigDecimal> byPerson = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY COALESCE(list_pos, id)")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byPerson.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                }
            }
        }
        Map<Long, BigDecimal> carriedBy = new LinkedHashMap<>();
        for (Long person : byPerson.keySet()) {
            carriedBy.put(person, BigDecimal.ZERO.setScale(2));
        }
        // The sheet's periods' dates, to find the period each claim belongs to (by its due-by).
        List<LocalDate[]> spans = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT from_date, to_date FROM period WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    spans.add(new LocalDate[] {rs.getDate(1).toLocalDate(), rs.getDate(2).toLocalDate()});
                }
            }
        }
        Map<Long, List<PersonController.Hold>> holds = PersonController.countingHoldsBySheet(c, sheet, SheetController.today(c, sheet));
        ClaimController.Late late = ClaimController.late(c, sheet);
        for (Map.Entry<Long, List<ClaimController.Claim>> entry : ClaimController.claimsBySheet(c, sheet).entrySet()) {
            for (ClaimController.Claim claim : entry.getValue()) {
                LocalDate day = LocalDate.parse(claim.dueBy());
                if (!ClaimController.countsAtEnd(claim, to, holds.getOrDefault(entry.getKey(), List.of()))) {
                    continue;
                }
                boolean inside = !day.isBefore(from) && !day.isAfter(to);
                // Carried: it belongs to a period ending before this one starts and was still OPEN or
                // PENDING at the end of this one's last day.
                String status = ClaimController.statusAt(claim, to);
                boolean carried = ("OPEN".equals(status) || "PENDING".equals(status)) && spans.stream()
                        .anyMatch(sp -> !day.isBefore(sp[0]) && !day.isAfter(sp[1]) && sp[1].isBefore(from));
                if (!inside && !carried) {
                    continue;
                }
                BigDecimal figure = ClaimController.withLate(ClaimController.figureOf(c, sheet, claim), late, claim);
                if (figure == null) {
                    continue;
                }
                if (inside) {
                    total = total.add(figure);
                    byPerson.merge(entry.getKey(), figure, BigDecimal::add);
                }
                if (carried && carriedBy.containsKey(entry.getKey())) {
                    carriedBy.merge(entry.getKey(), figure, BigDecimal::add);
                }
            }
        }
        // Each person's opening balance for it is part of their carried figure.
        for (Map.Entry<String, String> o : openingsOf(c, periodId).entrySet()) {
            Long person = Long.valueOf(o.getKey());
            if (carriedBy.containsKey(person)) {
                carriedBy.merge(person, new BigDecimal(o.getValue()), BigDecimal::add);
            }
        }
        // Every pool member's cut, as it stands at this moment.
        PoolCuts.fix(c, sheet, periodId);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = TRUE, soft = ?, closed_total = ? WHERE id = ?")) {
            ps.setBoolean(1, soft);
            ps.setBigDecimal(2, total);
            ps.setLong(3, periodId);
            ps.executeUpdate();
        }
        Map<String, String> personTotals = new LinkedHashMap<>();
        Map<String, String> personCarried = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, total, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : byPerson.entrySet()) {
                BigDecimal carried = carriedBy.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2));
                ps.setLong(1, periodId);
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue());
                ps.setBigDecimal(4, carried);
                ps.addBatch();
                personTotals.put(String.valueOf(e.getKey()), ClaimController.money(e.getValue()));
                personCarried.put(String.valueOf(e.getKey()), ClaimController.money(carried));
            }
            ps.executeBatch();
        }
        return new Period(periodId, name, from.toString(), to.toString(), true, ClaimController.money(total), personTotals, personCarried, soft, capOf(c, periodId), openingsOf(c, periodId), lockedOf(c, periodId), PoolCuts.fixed(c, periodId));
    }

    /**
     * Auto close, on the connection's transaction after the sheet's today is set: when the sheet
     * has grace days, every open period whose to-date plus the grace days is before the new today
     * is closed, in order of their to-dates, as a close by hand would. Returns the closed periods,
     * in that order; the caller commits and writes PERIOD_CLOSED ... auto=yes for each.
     */
    static List<Period> autoClose(Connection c, String sheet, LocalDate today) throws SQLException {
        Integer grace = SettingsController.graceDays(c, sheet);
        List<Period> out = new ArrayList<>();
        if (grace == null) {
            return out;
        }
        List<Object[]> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND NOT closed ORDER BY to_date, id FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate to = rs.getDate(4).toLocalDate();
                    if (to.plusDays(grace).isBefore(today)) {
                        due.add(new Object[] {rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), to});
                    }
                }
            }
        }
        for (Object[] p : due) {
            out.add(fix(c, sheet, (Long) p[0], (String) p[1], (LocalDate) p[2], (LocalDate) p[3], false));
        }
        return out;
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/reopen — reopens a closed period, making its
     * due-total live again. Only a steward may reopen (403 otherwise); reopening a period that is
     * not closed is refused (409).
     */
    public static void reopen(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        String user = Audit.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, locked FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such period");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                        if (!SettingsController.allowed(c, sheet, user, "reopen")) {
                            throw new ForbiddenResponse("Your role may not reopen a period on this sheet.");
                        }
                        if (!rs.getBoolean(4)) {
                            throw new ConflictResponse("The period " + name + " is not closed.");
                        }
                        if (rs.getBoolean(5)) {
                            throw new ConflictResponse("The period " + name + " is locked; unlock it before reopening.");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                    ps.setLong(1, periodId);
                    ps.executeUpdate();
                }
                PoolCuts.clear(c, periodId);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET closed = FALSE, soft = FALSE, closed_total = NULL WHERE id = ?")) {
                    ps.setLong(1, periodId);
                    ps.executeUpdate();
                }
                c.commit();
                Audit.change("PERIOD_REOPENED", sheet, user, "period=" + name);
                ctx.json(new Period(periodId, name, from.toString(), to.toString(), false, null, Map.of(), Map.of(), false, capOf(c, periodId), openingsOf(c, periodId), false, Map.of()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/lock — locks the period, so it cannot be reopened.
     * Only a steward may lock (403 otherwise); locking a locked period is refused (409).
     */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/unlock — unlocks a locked period. Only a steward may
     * unlock (403 otherwise); unlocking a period that is not locked is refused (409).
     */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    private static void setLocked(Context ctx, boolean lock) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        String user = Audit.user(ctx);
        String name;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, locked FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such period");
                        }
                        name = rs.getString(1);
                        if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                            throw new ForbiddenResponse("Only a steward may " + (lock ? "lock" : "unlock") + " a period.");
                        }
                        if (rs.getBoolean(2) == lock) {
                            throw new ConflictResponse("The period " + name + (lock ? " is already locked." : " is not locked."));
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE period SET locked = ? WHERE id = ?")) {
                    ps.setBoolean(1, lock);
                    ps.setLong(2, periodId);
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
        Audit.change(lock ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED", sheet, user, "period=" + name);
        list(ctx);
    }

    /** Whether the period is locked. */
    static boolean lockedOf(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT locked FROM period WHERE id = ?")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** Refuses (409) a change to a claim whose due-by (the day) is inside a closed period of the sheet. */
    static void refuseIfClosed(Connection c, String sheet, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed AND NOT soft AND from_date <= ? AND to_date >= ? LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            ps.setDate(3, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("The claim's due-by is in closed period " + rs.getString(1) + ".");
                }
            }
        }
    }

    /** Whether the day (a claim's due-by) falls inside a soft-closed period of the sheet. */
    static boolean softClosed(Connection c, String sheet, LocalDate day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND closed AND soft AND from_date <= ? AND to_date >= ? LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            ps.setDate(3, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The period's cap on open claims per person, or null for none. */
    private static Integer capOf(Connection c, long periodId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT claim_cap FROM period WHERE id = ?")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? (Integer) rs.getObject(1) : null;
            }
        }
    }

    /** A cap as entered: blank for none, else a whole number of at least 1 (400 otherwise). */
    private static Integer cap(String raw) {
        if (raw.isEmpty()) {
            return null;
        }
        if (!raw.matches("\\d{1,9}") || Integer.parseInt(raw) < 1) {
            throw new BadRequestResponse("Enter the cap as a whole number of at least 1, or leave it blank.");
        }
        return Integer.parseInt(raw);
    }

    /**
     * Refuses (409) opening a claim of the person whose due-by (the day) is inside a period with a
     * cap, while the person already has that many OPEN or PENDING claims whose due-by is inside it.
     * The period's row is locked until commit, so two openings at once cannot both pass the cap.
     */
    static void refuseIfCapped(Connection c, String sheet, long personId, LocalDate day) throws SQLException {
        String name;
        LocalDate from;
        LocalDate to;
        int cap;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, from_date, to_date, claim_cap FROM period WHERE sheet_id = ? AND claim_cap IS NOT NULL"
                        + " AND from_date <= ? AND to_date >= ? ORDER BY from_date LIMIT 1 FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            ps.setDate(3, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                name = rs.getString(1);
                from = rs.getDate(2).toLocalDate();
                to = rs.getDate(3).toLocalDate();
                cap = rs.getInt(4);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM claim WHERE sheet_id = ? AND person_id = ? AND status IN ('OPEN', 'PENDING')"
                        + " AND due_by >= ? AND due_by <= ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(from));
            ps.setDate(4, Date.valueOf(to));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getInt(1) >= cap) {
                    throw new ConflictResponse("The person already has " + cap + " open or pending claim"
                            + (cap == 1 ? "" : "s") + " in period " + name + ", its cap.");
                }
            }
        }
    }

    private static LocalDate date(String raw, String what) {
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the " + what + " as YYYY-MM-DD.");
        }
    }

    public record PeriodRequest(String name, String from, String to, String cap) {
    }

    public record FiscalYearRequest(String year) {
    }

    /**
     * A period: its dates, both inclusive, as YYYY-MM-DD; when closed, its fixed due-total and each
     * person's fixed due-total for it, by person id (a person added later has none: 0.00); its cap
     * on OPEN or PENDING claims per person, or null for none; when closed (or soft-closed), every
     * pool member's cut fixed at closing, by pool id (a crew's id negated) then member key.
     */
    public record Period(long id, String name, String from, String to, boolean closed, String closedTotal,
            Map<String, String> personTotals, Map<String, String> personCarried, boolean soft, Integer cap,
            Map<String, String> personOpenings, boolean locked, Map<String, Map<String, String>> poolCuts) {
    }

    /** Each person's opening balance for the period (the sum of their pasted lines), by person id. */
    static Map<String, String> openingsOf(Connection c, long periodId) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, SUM(amount) FROM period_opening WHERE period_id = ? GROUP BY person_id ORDER BY person_id")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(String.valueOf(rs.getLong(1)), ClaimController.money(rs.getBigDecimal(2)));
                }
            }
        }
        return out;
    }
}
