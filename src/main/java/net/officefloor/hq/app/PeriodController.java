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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sheet's periods: a name (unique on the sheet, without regard to case) and a from and to
 * date, both inclusive; no two periods on a sheet overlap. A blank from-date takes the sheet's
 * today. Dates travel as YYYY-MM-DD.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /**
     * A period as the screen shows it. {@code closedTotal} is its due-total fixed when it was closed
     * (null while it is open), and {@code personTotals} each person's due-total for it fixed then, by
     * person id (empty while it is open; a person added since has none, so 0.00). A soft-closed period
     * ({@code soft}) has its figures fixed in the same way, but is not closed: claims dated in it may
     * still change. {@code personCarried} is each person's carried figure for it fixed at the same
     * time, by person id (empty while it is open; a person added since has none, so 0.00).
     * {@code personOpenings} is each person's opening balance pasted for it, by person id (none: 0.00),
     * which an open period's carried figure includes. A {@code locked} period, locked by a steward,
     * cannot be reopened until it is unlocked.
     */
    public record Period(long id, String name, String from, String to, boolean closed, String closedTotal,
                         Map<Long, String> personTotals, boolean soft, Integer cap, Map<Long, String> personCarried,
                         Map<Long, String> personOpenings, boolean locked) {

        /** A period that is not locked. */
        public Period(long id, String name, String from, String to, boolean closed, String closedTotal,
                      Map<Long, String> personTotals, boolean soft, Integer cap, Map<Long, String> personCarried,
                      Map<Long, String> personOpenings) {
            this(id, name, from, to, closed, closedTotal, personTotals, soft, cap, personCarried, personOpenings, false);
        }

        /** This period, locked or unlocked. */
        Period withLocked(boolean lock) {
            return new Period(id, name, from, to, closed, closedTotal, personTotals, soft, cap, personCarried,
                    personOpenings, lock);
        }

        /** A period with no opening balances. */
        public Period(long id, String name, String from, String to, boolean closed, String closedTotal,
                      Map<Long, String> personTotals, boolean soft, Integer cap, Map<Long, String> personCarried) {
            this(id, name, from, to, closed, closedTotal, personTotals, soft, cap, personCarried, Map.of());
        }

        /** A period with no carried figures fixed. */
        public Period(long id, String name, String from, String to, boolean closed, String closedTotal,
                      Map<Long, String> personTotals, boolean soft, Integer cap) {
            this(id, name, from, to, closed, closedTotal, personTotals, soft, cap, Map.of());
        }

        /** A period that is not soft-closed. */
        public Period(long id, String name, String from, String to, boolean closed, String closedTotal,
                      Map<Long, String> personTotals, Integer cap) {
            this(id, name, from, to, closed, closedTotal, personTotals, false, cap);
        }
    }

    /** Body of POST /api/sheets/{id}/periods. */
    public record PeriodRequest(String name, String from, String to, String cap) {
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = sheetId(ctx);
        List<Period> periods = new ArrayList<>();
        try (Connection c = AsOf.connection(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + PERIOD_COLUMNS + " FROM period WHERE sheet_id = ? ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(periodOf(rs));
                }
            }
            Map<Long, Map<Long, String>> fixed = new HashMap<>();
            Map<Long, Map<Long, String>> carried = new HashMap<>();
            try (PreparedStatement totals = c.prepareStatement(
                    "SELECT t.period_id, t.person_id, t.total, t.carried FROM period_person_total t "
                            + "JOIN period p ON p.id = t.period_id WHERE p.sheet_id = ? ORDER BY t.person_id")) {
                totals.setString(1, sheet);
                try (ResultSet rs = totals.executeQuery()) {
                    while (rs.next()) {
                        fixed.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                .put(rs.getLong(2), ClaimController.plain(rs.getBigDecimal(3)));
                        BigDecimal kept = rs.getBigDecimal(4);
                        if (kept != null) {
                            carried.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                    .put(rs.getLong(2), ClaimController.plain(kept));
                        }
                    }
                }
            }
            Map<Long, Map<Long, String>> openings = new HashMap<>();
            try (PreparedStatement sums = c.prepareStatement(
                    "SELECT period_id, person_id, SUM(amount) FROM period_opening WHERE sheet_id = ? "
                            + "GROUP BY period_id, person_id ORDER BY person_id")) {
                sums.setString(1, sheet);
                try (ResultSet rs = sums.executeQuery()) {
                    while (rs.next()) {
                        openings.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                .put(rs.getLong(2), ClaimController.plain(rs.getBigDecimal(3).setScale(2)));
                    }
                }
            }
            periods.replaceAll(p -> new Period(p.id(), p.name(), p.from(), p.to(), p.closed(), p.closedTotal(),
                    fixed.getOrDefault(p.id(), Map.of()), p.soft(), p.cap(),
                    carried.getOrDefault(p.id(), Map.of()), openings.getOrDefault(p.id(), Map.of()), p.locked()));
        }
        ctx.json(periods);
    }

    /** POST /api/sheets/{id}/periods — add a period. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        PeriodRequest body = ctx.bodyAsClass(PeriodRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A period needs a name");
        }
        LocalDate to = date(body.to(), "A to-date is a date as YYYY-MM-DD");
        if (to == null) {
            throw new BadRequestResponse("A period needs a to-date");
        }
        Integer cap = cap(body.cap());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            LocalDate from = date(body.from(), "A from-date is a date as YYYY-MM-DD");
            if (from == null) {
                from = SheetController.today(c, sheet);
            }
            if (from.isAfter(to)) {
                c.rollback();
                throw new BadRequestResponse("A period's from-date is on or before its to-date");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM period WHERE sheet_id = ? AND (name_key = ? OR (from_date <= ? AND to_date >= ?))")) {
                ps.setString(1, sheet);
                ps.setString(2, name.toLowerCase());
                ps.setDate(3, Date.valueOf(to));
                ps.setDate(4, Date.valueOf(from));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        c.rollback();
                        throw new ConflictResponse(rs.getString(1).equalsIgnoreCase(name)
                                ? "That name is already in use on this sheet"
                                : "That period overlaps period " + rs.getString(1));
                    }
                }
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) VALUES (?, ?, ?, ?, ?)",
                    new String[] {"id"})) {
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
            List<String> fields = new ArrayList<>(List.of("period=" + name, "from=" + from, "to=" + to));
            if (cap != null) {
                fields.add("cap=" + cap);
            }
            Audit.commitAndRecord(c, Audit.entry("PERIOD_ADDED", sheet, user, fields.toArray(new String[0])));
            ctx.json(new Period(id, name, from.toString(), to.toString(), false, null, Map.of(), cap));
        }
    }

    /** Body of POST /api/sheets/{id}/periods/generate. */
    public record GenerateRequest(String from, String to) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate — one period per calendar month from the from-date's
     * month to the to-date's month, each from the first to the last day of its month and named
     * yyyy-mm. A month whose name is already a period, or whose days overlap a period on the sheet,
     * is left out. A blank date takes the sheet's today; a to-date before the from-date is refused
     * (400). Answers the periods made, in month order.
     */
    public static void generate(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        GenerateRequest body = ctx.bodyAsClass(GenerateRequest.class);
        LocalDate fromDate = date(body == null ? null : body.from(), "A from-date is a date as YYYY-MM-DD");
        LocalDate toDate = date(body == null ? null : body.to(), "A to-date is a date as YYYY-MM-DD");
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            if (fromDate == null) {
                fromDate = today;
            }
            if (toDate == null) {
                toDate = today;
            }
            if (toDate.isBefore(fromDate)) {
                c.rollback();
                throw new BadRequestResponse("The to-date is on or after the from-date");
            }
            List<Period> made = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            makeMonths(c, sheet, user, YearMonth.from(fromDate), YearMonth.from(toDate), made, lines);
            Audit.commitAndRecord(c, lines);
            ctx.json(made);
        }
    }

    /** Body of POST /api/sheets/{id}/periods/generate-fy. */
    public record GenerateFyRequest(String year) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate-fy — the fiscal year FY&lt;year&gt;'s twelve monthly
     * periods, from its first month (the sheet's fiscal year start month of that year), made exactly
     * as {@link #generate} makes them. A year that is not a whole number of four digits is refused
     * (400). Answers the periods made, in month order.
     */
    public static void generateFy(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        GenerateFyRequest body = ctx.bodyAsClass(GenerateFyRequest.class);
        String text = body == null || body.year() == null ? "" : body.year().trim();
        if (!text.matches("\\d{4}")) {
            throw new BadRequestResponse("A fiscal year is a year as YYYY");
        }
        int year = Integer.parseInt(text);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            SheetController.today(c, sheet); // refuses an unknown sheet
            YearMonth first = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
            List<Period> made = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            makeMonths(c, sheet, user, first, first.plusMonths(11), made, lines);
            Audit.commitAndRecord(c, lines);
            ctx.json(made);
        }
    }

    /** Body of POST /api/sheets/{id}/periods/rollover. */
    public record RolloverRequest(String year) {
    }

    /** A rollover done: how many periods it made. */
    public record Rollover(int made, List<Period> periods) {
    }

    /**
     * POST /api/sheets/{id}/periods/rollover — a steward rolls the fiscal year FY&lt;year&gt; over: the
     * next fiscal year's twelve periods are made exactly as {@link #generateFy} makes them, and each
     * person's open figure at the end of the old year's last period ({@link Rollup#openAtEnd}) is added
     * to their opening balance for the new year's first period (OPENING_SET, one per person with an
     * open figure above 0.00) unless the year has already been rolled over (and not undone); then ROLLOVER fy=FY&lt;year&gt; periods=&lt;made&gt;;
     * then every old-year period still open (not closed, not soft-closed) is soft-closed, in start-date
     * order, as a soft close would (PERIOD_SOFT_CLOSED). A year that is not
     * YYYY is refused (400), anyone but a steward (403), a year with no periods (409).
     */
    public static void rollover(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        RolloverRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(RolloverRequest.class);
        String text = body == null || body.year() == null ? "" : body.year().trim();
        if (!text.matches("\\d{4}")) {
            throw new BadRequestResponse("A fiscal year is a year as YYYY");
        }
        int year = Integer.parseInt(text);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                SheetController.today(c, sheet); // refuses an unknown sheet
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward may roll the year over");
                }
                YearMonth oldFirst = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
                LocalDate oldFrom = oldFirst.atDay(1);
                LocalDate oldTo = oldFirst.plusMonths(11).atEndOfMonth();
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
                    throw new ConflictResponse("FY" + year + " has no periods");
                }
                Map<Long, BigDecimal> open = Rollup.openAtEnd(c, sheet, oldFrom, oldTo, oldEnd);
                YearMonth newFirst = oldFirst.plusMonths(12);
                List<Period> made = new ArrayList<>();
                List<String> lines = new ArrayList<>();
                makeMonths(c, sheet, user, newFirst, newFirst.plusMonths(11), made, lines);
                Long firstId = null;
                String firstName = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ? "
                                + "ORDER BY from_date LIMIT 1")) {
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
                List<Long> openingIds = new ArrayList<>();
                boolean rolledBefore;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM rollover WHERE sheet_id = ? AND fy = ? AND NOT undone")) {
                    ps.setString(1, sheet);
                    ps.setInt(2, year);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        rolledBefore = rs.getLong(1) > 0;
                    }
                }
                if (firstId != null && !rolledBefore) {
                    try (PreparedStatement ins = c.prepareStatement(
                            "INSERT INTO period_opening (sheet_id, period_id, person_id, amount) VALUES (?, ?, ?, ?)",
                            java.sql.Statement.RETURN_GENERATED_KEYS);
                         PreparedStatement name = c.prepareStatement("SELECT name FROM person WHERE id = ?")) {
                        for (Map.Entry<Long, BigDecimal> e : open.entrySet()) {
                            BigDecimal amount = e.getValue().setScale(2, java.math.RoundingMode.HALF_UP);
                            if (amount.signum() <= 0) {
                                continue;
                            }
                            ins.setString(1, sheet);
                            ins.setLong(2, firstId);
                            ins.setLong(3, e.getKey());
                            ins.setBigDecimal(4, amount);
                            ins.executeUpdate();
                            try (ResultSet keys = ins.getGeneratedKeys()) {
                                keys.next();
                                openingIds.add(keys.getLong(1));
                            }
                            name.setLong(1, e.getKey());
                            String personName;
                            try (ResultSet rs = name.executeQuery()) {
                                rs.next();
                                personName = rs.getString(1);
                            }
                            lines.add(Audit.entry("OPENING_SET", sheet, user, "name=" + personName,
                                    "period=" + firstName, "amount=" + amount.toPlainString()));
                        }
                    }
                }
                logRollover(c, sheet, user, year, made, openingIds);
                lines.add(Audit.entry("ROLLOVER", sheet, user, "fy=FY" + year, "periods=" + made.size()));
                List<Period> stillOpen = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT " + PERIOD_COLUMNS
                        + " FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ? "
                        + "AND NOT closed AND NOT soft ORDER BY from_date, id")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(oldFrom));
                    ps.setDate(3, Date.valueOf(oldTo));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            stillOpen.add(periodOf(rs));
                        }
                    }
                }
                for (Period period : stillOpen) {
                    BigDecimal total = fix(c, sheet, period, new LinkedHashMap<>(), new LinkedHashMap<>(), true);
                    lines.add(Audit.entry("PERIOD_SOFT_CLOSED", sheet, user,
                            "period=" + period.name(), "total=" + total.toPlainString()));
                }
                Audit.commitAndRecord(c, lines);
                ctx.json(new Rollover(made.size(), made));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Keeps a rollover just made, with the periods it made and the openings it set, so it can be undone. */
    private static void logRollover(Connection c, String sheet, String user, int year, List<Period> made,
                                    List<Long> openingIds) throws SQLException {
        long id;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rollover (sheet_id, fy, made_by, made_on) VALUES (?, ?, ?, ?)",
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setInt(2, year);
            ps.setString(3, user);
            ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rollover_period (rollover_id, period_id) VALUES (?, ?)")) {
            for (Period p : made) {
                ps.setLong(1, id);
                ps.setLong(2, p.id());
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rollover_opening (rollover_id, opening_id) VALUES (?, ?)")) {
            for (Long o : openingIds) {
                ps.setLong(1, id);
                ps.setLong(2, o);
                ps.executeUpdate();
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/rollover/undo — the steward who made the sheet's last rollover
     * undoes it, on the same sheet-today it was made: the periods it made are removed and the opening
     * balances it set are taken back; then ROLLOVER_UNDONE fy=FY&lt;old year&gt;. Refused when there is
     * no rollover to undo or the sheet's today has moved on (409), when the user is not the steward
     * who made it (403), or when a claim is dated in a period it made (409).
     */
    public static void undoRollover(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                Rollup.lockSheet(c, sheet);
                LocalDate today = SheetController.today(c, sheet); // refuses an unknown sheet
                long id;
                int fy;
                String by;
                LocalDate on;
                boolean undone;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, fy, made_by, made_on, undone FROM rollover WHERE sheet_id = ? "
                                + "ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("There is no rollover to undo");
                        }
                        id = rs.getLong(1);
                        fy = rs.getInt(2);
                        by = rs.getString(3);
                        on = rs.getDate(4).toLocalDate();
                        undone = rs.getBoolean(5);
                    }
                }
                if (undone) {
                    throw new ConflictResponse("The last rollover is already undone");
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))
                        || !by.equals(user)) {
                    throw new ForbiddenResponse("Only the steward who rolled the year over may undo it");
                }
                if (!on.equals(today)) {
                    throw new ConflictResponse("A rollover can be undone only on the day it was made");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM claim cl JOIN period p ON p.sheet_id = cl.sheet_id "
                                + "AND cl.claim_date BETWEEN p.from_date AND p.to_date "
                                + "JOIN rollover_period rp ON rp.period_id = p.id "
                                + "WHERE cl.sheet_id = ? AND rp.rollover_id = ?")) {
                    ps.setString(1, sheet);
                    ps.setLong(2, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getLong(1) > 0) {
                            throw new ConflictResponse("A claim belongs to a period the rollover made");
                        }
                    }
                }
                String[] deletes = {
                        "DELETE FROM period_opening WHERE id IN "
                                + "(SELECT opening_id FROM rollover_opening WHERE rollover_id = ?)",
                        "DELETE FROM period_opening WHERE period_id IN "
                                + "(SELECT period_id FROM rollover_period WHERE rollover_id = ?)",
                        "DELETE FROM period_person_total WHERE period_id IN "
                                + "(SELECT period_id FROM rollover_period WHERE rollover_id = ?)",
                        "DELETE FROM period WHERE id IN "
                                + "(SELECT period_id FROM rollover_period WHERE rollover_id = ?)",
                        "UPDATE rollover SET undone = TRUE WHERE id = ?"
                };
                for (String sql : deletes) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setLong(1, id);
                        ps.executeUpdate();
                    }
                }
                Audit.commitAndRecord(c, Audit.entry("ROLLOVER_UNDONE", sheet, user, "fy=FY" + fy));
                ctx.status(204);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Makes one period per calendar month from {@code from} to {@code last}, each named yyyy-mm, leaving
     * out a month whose name is taken or whose days overlap a period; adds each made to {@code made} and
     * its PERIOD_ADDED line to {@code lines}. Within the caller's transaction.
     */
    private static void makeMonths(Connection c, String sheet, String user, YearMonth from, YearMonth last,
                                   List<Period> made, List<String> lines) throws SQLException {
        for (YearMonth month = from; !month.isAfter(last); month = month.plusMonths(1)) {
            makeIfFree(c, sheet, user, month.toString(), month.atDay(1), month.atEndOfMonth(), made, lines);
        }
    }

    /** Body of POST /api/sheets/{id}/periods/generate-quarters. */
    public record GenerateQuartersRequest(String year) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate-quarters — the four calendar quarters of the year typed,
     * named yyyy-Q1 to yyyy-Q4, each as the period form would add it: a quarter whose name is taken or
     * whose days overlap a period is left out. A year that is not a whole number of four digits is
     * refused (400). Answers the periods made, in quarter order.
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        GenerateQuartersRequest body = ctx.bodyAsClass(GenerateQuartersRequest.class);
        String text = body == null || body.year() == null ? "" : body.year().trim();
        if (!text.matches("\\d{4}")) {
            throw new BadRequestResponse("A year is a year as YYYY");
        }
        int year = Integer.parseInt(text);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            SheetController.today(c, sheet); // refuses an unknown sheet
            List<Period> made = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            for (int q = 1; q <= 4; q++) {
                YearMonth first = YearMonth.of(year, q * 3 - 2);
                makeIfFree(c, sheet, user, year + "-Q" + q, first.atDay(1), first.plusMonths(2).atEndOfMonth(),
                        made, lines);
            }
            Audit.commitAndRecord(c, lines);
            ctx.json(made);
        }
    }

    /**
     * Makes the period {@code name} from {@code first} to {@code end} unless its name is taken or its
     * days overlap a period; adds it to {@code made} and its PERIOD_ADDED line to {@code lines}. Within
     * the caller's transaction.
     */
    private static void makeIfFree(Connection c, String sheet, String user, String name, LocalDate first,
                                   LocalDate end, List<Period> made, List<String> lines) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND (name_key = ? OR (from_date <= ? AND to_date >= ?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name.toLowerCase());
            ps.setDate(3, Date.valueOf(end));
            ps.setDate(4, Date.valueOf(first));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                new String[] {"id"})) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setDate(3, Date.valueOf(first));
            ps.setDate(4, Date.valueOf(end));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                made.add(new Period(keys.getLong(1), name, first.toString(), end.toString(), false, null,
                        Map.of(), null));
            }
        }
        lines.add(Audit.entry("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + first, "to=" + end));
    }

    private static final String PERIOD_COLUMNS = "id, name, from_date, to_date, closed, closed_total, soft, claim_cap, locked";

    private static Period periodOf(ResultSet rs) throws SQLException {
        return new Period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                rs.getDate(4).toLocalDate().toString(), rs.getBoolean(5), ClaimController.plain(rs.getBigDecimal(6)), Map.of(),
                rs.getBoolean(7), rs.getObject(8, Integer.class)).withLocked(rs.getBoolean(9));
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/close — close a period, fixing its due-total as it is
     * now; later rate changes leave it be. A soft-closed period may be closed, its figures fixed
     * afresh. Closing a closed period is refused (409).
     */
    public static void close(Context ctx) throws SQLException {
        closeOrSoftClose(ctx, false);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/soft-close — soft-close an open period: its due-total
     * and every person's figure for it are fixed as for a close, but claims dated in it may still be
     * added and changed (an added one is a late entry). Allowed to the roles that may close a period;
     * soft-closing a closed or soft-closed period is refused (409).
     */
    public static void softClose(Context ctx) throws SQLException {
        closeOrSoftClose(ctx, true);
    }

    private static void closeOrSoftClose(Context ctx, boolean soft) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Period period = find(c, sheet, id);
            if (!SettingsController.allowed(c, sheet, user, "close")) {
                c.rollback();
                throw new ForbiddenResponse("Your role may not close a period");
            }
            if (period.closed()) {
                c.rollback();
                throw new ConflictResponse("Period " + period.name() + " is already closed");
            }
            if (soft && period.soft()) {
                c.rollback();
                throw new ConflictResponse("Period " + period.name() + " is already soft-closed");
            }
            Map<Long, String> personTotals = new LinkedHashMap<>();
            Map<Long, String> personCarried = new LinkedHashMap<>();
            BigDecimal total = fix(c, sheet, period, personTotals, personCarried, soft);
            Audit.commitAndRecord(c, Audit.entry(soft ? "PERIOD_SOFT_CLOSED" : "PERIOD_CLOSED", sheet, user,
                    "period=" + period.name(), "total=" + total.toPlainString()));
            ctx.json(new Period(id, period.name(), period.from(), period.to(), !soft, total.toPlainString(),
                    personTotals, soft, period.cap(), personCarried).withLocked(period.locked()));
        }
    }

    /** The period {@code id} on the sheet; refused (404, rolled back) when there is none. */
    private static Period find(Connection c, String sheet, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + PERIOD_COLUMNS + " FROM period WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    c.rollback();
                    throw new NotFoundResponse("No such period");
                }
                return periodOf(rs);
            }
        }
    }

    /**
     * Closes (or, with {@code soft}, soft-closes) a period that is not closed: fixes each person's
     * due-total for it as it is now (put into {@code personTotals}), replacing any fixed at a soft
     * close, its due-total, which it returns, and every pool member's cut as it is now (see
     * {@link PoolController#frozenCuts}). Within the caller's transaction.
     */
    private static BigDecimal fix(Connection c, String sheet, Period period, Map<Long, String> personTotals,
                                  Map<Long, String> personCarried, boolean soft) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
            ps.setLong(1, period.id());
            ps.executeUpdate();
        }
        Map<Long, BigDecimal> figures = Rollup.periodTotals(c, sheet, LocalDate.parse(period.from()),
                LocalDate.parse(period.to()));
        Map<Long, BigDecimal> carried = Rollup.periodCarried(c, sheet, LocalDate.parse(period.from()),
                LocalDate.parse(period.to()));
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, total, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> figure : figures.entrySet()) {
                total = total.add(figure.getValue());
                personTotals.put(figure.getKey(), figure.getValue().toPlainString());
                ps.setLong(1, period.id());
                ps.setLong(2, figure.getKey());
                ps.setBigDecimal(3, figure.getValue());
                BigDecimal kept = carried.getOrDefault(figure.getKey(), BigDecimal.ZERO.setScale(2));
                personCarried.put(figure.getKey(), kept.toPlainString());
                ps.setBigDecimal(4, kept);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = ?, soft = ?, closed_total = ?, pool_cuts = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBoolean(1, !soft);
            ps.setBoolean(2, soft);
            ps.setBigDecimal(3, total);
            ps.setString(4, PoolController.frozenCuts(c, sheet));
            ps.setLong(5, period.id());
            ps.setString(6, sheet);
            ps.executeUpdate();
        }
        return total;
    }

    /**
     * When the sheet's today is changed to {@code today}: with grace days set, closes every open (not soft-closed)
     * period whose to-date plus the grace days is before it, in order of their to-dates, as a close
     * by hand would. Within the caller's transaction, after the new today is set; returns the
     * PERIOD_CLOSED lines (auto=yes), in order.
     */
    static List<String> autoClose(Connection c, String sheet, String user, LocalDate today) throws SQLException {
        Integer grace = SettingsController.graceDays(c, sheet);
        List<String> lines = new ArrayList<>();
        if (grace == null) {
            return lines;
        }
        List<Period> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + PERIOD_COLUMNS
                + " FROM period WHERE sheet_id = ? AND NOT closed AND NOT soft AND to_date < ? ORDER BY to_date, id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(today.minusDays(grace)));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.add(periodOf(rs));
                }
            }
        }
        for (Period period : due) {
            BigDecimal total = fix(c, sheet, period, new LinkedHashMap<>(), new LinkedHashMap<>(), false);
            lines.add(Audit.entry("PERIOD_CLOSED", sheet, user,
                    "period=" + period.name(), "total=" + total.toPlainString(), "auto=yes"));
        }
        return lines;
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/reopen — reopen a closed or soft-closed period, by a steward only
     * (anyone else is refused, 403). Its fixed due-total is dropped, so the period totals its
     * claims' current figures again, and its pool members' fixed cuts are dropped, so they are live again. Reopening a period neither closed nor soft-closed is refused (409).
     */
    public static void reopen(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Period period;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + PERIOD_COLUMNS + " FROM period WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("No such period");
                    }
                    period = periodOf(rs);
                }
            }
            if (!SettingsController.allowed(c, sheet, user, "reopen")) {
                c.rollback();
                throw new ForbiddenResponse("Your role may not reopen a period");
            }
            if (!period.closed() && !period.soft()) {
                c.rollback();
                throw new ConflictResponse("Period " + period.name() + " is not closed");
            }
            if (period.locked()) {
                c.rollback();
                throw new ConflictResponse("Period " + period.name() + " is locked");
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET closed = FALSE, soft = FALSE, closed_total = NULL, pool_cuts = NULL "
                            + "WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry("PERIOD_REOPENED", sheet, user, "period=" + period.name()));
            ctx.json(new Period(id, period.name(), period.from(), period.to(), false, null, Map.of(), period.cap()));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/lock — lock a period, by a steward only (anyone else
     * is refused, 403); a locked period cannot be reopened. Locking a locked period is refused (409).
     */
    public static void lock(Context ctx) throws SQLException {
        lockOrUnlock(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/unlock — unlock a locked period, by a steward only
     * (anyone else is refused, 403). Unlocking a period that is not locked is refused (409).
     */
    public static void unlock(Context ctx) throws SQLException {
        lockOrUnlock(ctx, false);
    }

    private static void lockOrUnlock(Context ctx, boolean lock) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, sheet);
            Period period = find(c, sheet, id);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("Only a steward may " + (lock ? "lock" : "unlock") + " a period");
            }
            if (period.locked() == lock) {
                c.rollback();
                throw new ConflictResponse("Period " + period.name() + (lock ? " is already locked" : " is not locked"));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET locked = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBoolean(1, lock);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.commitAndRecord(c, Audit.entry(lock ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED", sheet, user,
                    "period=" + period.name()));
            ctx.json(period.withLocked(lock));
        }
    }

    /**
     * Refuses (409) a change to a claim whose due-by is {@code date} (a claim belongs to the period
     * containing its due-by) when a closed period contains that date.
     * Rolls the transaction back first.
     */
    static void refuseIfClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String name = rs.getString(1);
                    c.rollback();
                    throw new ConflictResponse("Period " + name + " is closed");
                }
            }
        }
    }

    /** Whether a soft-closed period on the sheet contains {@code date}. */
    static boolean softClosedOn(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND soft AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** A cap as typed: a whole number of at least 1; null when blank or absent; anything else refused (400). */
    private static Integer cap(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String t = text.trim();
        if (!t.matches("\\d{1,9}") || Integer.parseInt(t) < 1) {
            throw new BadRequestResponse("A cap is a whole number of at least 1");
        }
        return Integer.parseInt(t);
    }

    /**
     * Refuses (409) opening a claim of the person due by {@code dueBy} when the period containing
     * that date has a cap and the person already has that many OPEN or PENDING claims due by a day in
     * it. Rolls the transaction back first.
     */
    static void refuseIfCapped(Connection c, String sheet, long personId, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, p.claim_cap, (SELECT COUNT(*) FROM claim k WHERE k.sheet_id = p.sheet_id "
                        + "AND k.person_id = ? AND k.status IN ('OPEN', 'PENDING') "
                        + "AND k.due_by >= p.from_date AND k.due_by <= p.to_date) "
                        + "FROM period p WHERE p.sheet_id = ? AND p.claim_cap IS NOT NULL "
                        + "AND p.from_date <= ? AND p.to_date >= ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(dueBy));
            ps.setDate(4, Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(3) >= rs.getInt(2)) {
                    String name = rs.getString(1);
                    int cap = rs.getInt(2);
                    c.rollback();
                    throw new ConflictResponse("This person already has " + cap
                            + " open or pending claims in period " + name);
                }
            }
        }
    }

    /** A date as YYYY-MM-DD; null when blank or absent. */
    private static LocalDate date(String text, String message) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(message);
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
