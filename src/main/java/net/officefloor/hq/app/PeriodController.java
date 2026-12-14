package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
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
 * The sheet's periods: a name (unique on the sheet, without regard to case) and a from and to date,
 * inclusive, with no two periods overlapping. A claim belongs to the period whose dates contain its
 * due-by (as fixed when it was added), or to none; the screen works that out, and each open period's due-total, from these dates.
 * A closed period keeps the due-total it had when it was closed, and no claim due by a day in it can be
 * added, edited, opened, settled or voided (refused with 423 Locked). A steward can reopen a closed
 * period, which makes its due-total live again. Closing also fixes each person's due-total for the
 * period (a person added later has none: 0.00), and the period's fixed due-total is their sum.
 * A period can instead be soft-closed: its figures are fixed the same way, but its claims can still be
 * added, edited, opened, settled and voided (a claim added then is a late entry). A soft-closed period
 * can be closed, fixing its figures afresh, or reopened by a steward.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /** {@code cap} is the most OPEN or PENDING claims a person may have in the period; blank for none. */
    public record PeriodForm(String name, String from, String to, String cap) {
    }

    /**
     * A period as the screen shows it: its name and its from and to dates (YYYY-MM-DD), whether it is
     * closed, the due-total fixed when it was closed (null while open), and the due-total fixed for
     * each person then, by person id (empty while open).
     */
    public record Period(long id, String name, String from, String to, boolean closed, String closedTotal,
            Map<Long, String> personTotals, boolean soft, Integer cap, Map<Long, String> personCarried,
            Map<Long, String> openings, boolean locked) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(periods(c, sheet));
        }
    }

    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PeriodForm form = ctx.bodyAsClass(PeriodForm.class);
        String name = form == null || form.name() == null ? "" : form.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A period needs a name");
        }
        LocalDate from = date(form.from(), "from");
        LocalDate to = date(form.to(), "to");
        if (from.isAfter(to)) {
            throw new BadRequestResponse("A period's from-date is on or before its to-date");
        }
        Integer cap = cap(form.cap());
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            // serialise period changes on the sheet, so two overlapping adds cannot both pass
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            for (Period p : periods(c, sheet)) {
                if (p.name().equalsIgnoreCase(name)) {
                    throw new ConflictResponse("A period of that name is already on the sheet");
                }
                if (!from.isAfter(LocalDate.parse(p.to())) && !to.isBefore(LocalDate.parse(p.from()))) {
                    throw new ConflictResponse("The period overlaps " + p.name());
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
            if (cap == null) {
                Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + from, "to=" + to);
            } else {
                Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + from, "to=" + to, "cap=" + cap);
            }
            ctx.json(periods(c, sheet));
        });
    }

    public record GenerateForm(String from, String to) {
    }

    /** The result of generating periods: how many were made, and the sheet's periods now. */
    public record Generated(int made, List<Period> periods) {
    }

    /**
     * Generate one period per calendar month from the from-date's month to the to-date's month, each
     * from the first to the last day of its month and named yyyy-mm. A month whose name is already a
     * period, or whose days overlap one, is left out. A blank date is the sheet's today; a to-date
     * before the from-date is refused (400).
     */
    public static void generate(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        GenerateForm form = ctx.bodyAsClass(GenerateForm.class);
        String fromText = form == null || form.from() == null ? "" : form.from().trim();
        String toText = form == null || form.to() == null ? "" : form.to().trim();
        LocalDate parsedFrom = fromText.isEmpty() ? null : date(fromText, "from");
        LocalDate parsedTo = toText.isEmpty() ? null : date(toText, "to");
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            LocalDate today = SheetController.today(c, sheet);
            LocalDate from = parsedFrom == null ? today : parsedFrom;
            LocalDate to = parsedTo == null ? today : parsedTo;
            if (to.isBefore(from)) {
                throw new BadRequestResponse("The to-date is before the from-date");
            }
            int made = SettingsController.isViewer(c, sheet, user) ? 0
                    : generateMonths(c, sheet, user, YearMonth.from(from), YearMonth.from(to));
            ctx.json(new Generated(made, periods(c, sheet)));
        });
    }

    /**
     * Make one period per calendar month from the first month to the last, each from the first to the
     * last day of its month and named yyyy-mm, leaving out a month whose name is already a period or
     * whose days overlap one; returns how many were made. The caller holds the sheet's period lock.
     */
    private static int generateMonths(Connection c, String sheet, String user, YearMonth firstMonth, YearMonth lastMonth)
            throws SQLException {
        List<Period> existing = periods(c, sheet);
        int made = 0;
        for (YearMonth m = firstMonth; !m.isAfter(lastMonth); m = m.plusMonths(1)) {
            if (addIfFree(c, sheet, user, existing, m.toString(), m.atDay(1), m.atEndOfMonth())) {
                made++;
            }
        }
        return made;
    }

    /**
     * Add a period as the period form would, unless its name is already a period or its days overlap
     * one (in {@code existing}, which it is added to); returns whether it was made.
     */
    private static boolean addIfFree(Connection c, String sheet, String user, List<Period> existing, String name,
            LocalDate first, LocalDate last) throws SQLException {
        {
            boolean clash = false;
            for (Period p : existing) {
                if (p.name().equalsIgnoreCase(name)
                        || (!first.isAfter(LocalDate.parse(p.to())) && !last.isBefore(LocalDate.parse(p.from())))) {
                    clash = true;
                    break;
                }
            }
            if (clash) {
                return false;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(first));
                ps.setDate(4, Date.valueOf(last));
                ps.executeUpdate();
            }
            Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + first, "to=" + last);
            existing.add(new Period(0, name, first.toString(), last.toString(), false, null, new LinkedHashMap<>(), false, null, new LinkedHashMap<>(), new LinkedHashMap<>(), false));
            return true;
        }
    }

    public record FiscalYearForm(String year) {
    }

    /**
     * Generate a fiscal year's twelve monthly periods exactly as {@link #generate} does: the fiscal
     * year FY&lt;yyyy&gt; starts on the first of the sheet's fiscal start month in calendar year yyyy. A
     * blank year is the fiscal year the sheet's today falls in; anything but a four-digit year is
     * refused (400).
     */
    public static void generateFiscalYear(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        FiscalYearForm form = ctx.bodyAsClass(FiscalYearForm.class);
        String yearText = form == null || form.year() == null ? "" : form.year().trim();
        if (!yearText.isEmpty() && !yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("A fiscal year is a four-digit year (YYYY)");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            int startMonth = SettingsController.fiscalStartMonth(c, sheet);
            int year = yearText.isEmpty() ? fiscalYear(SheetController.today(c, sheet), startMonth)
                    : Integer.parseInt(yearText);
            YearMonth first = YearMonth.of(year, startMonth);
            int made = generateMonths(c, sheet, user, first, first.plusMonths(11));
            ctx.json(new Generated(made, periods(c, sheet)));
        });
    }

    /** What a rollover reports: how many periods it made, and the sheet's periods after. */
    public record RolledOver(int made, List<Period> periods) {
    }

    /**
     * Roll a fiscal year over; only a steward may (403). The next fiscal year's twelve monthly periods
     * are generated exactly as {@link #generateFiscalYear} does, and each person's open figure at the
     * end of the old year's last period (the due of their claims that count which belong to a period
     * of the old year and were OPEN or PENDING at that period's end) is added to their carried figure
     * for the new year's first period as an opening balance. The old year is the four-digit year given
     * (else 400) and must have periods (a period lying within its dates), else 409.
     */
    public static void rollover(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        FiscalYearForm form = ctx.bodyAsClass(FiscalYearForm.class);
        String yearText = form == null || form.year() == null ? "" : form.year().trim();
        if (!yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("A fiscal year is a four-digit year (YYYY)");
        }
        int year = Integer.parseInt(yearText);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can roll the year over");
            }
            int startMonth = SettingsController.fiscalStartMonth(c, sheet);
            YearMonth oldFirst = YearMonth.of(year, startMonth);
            LocalDate oldStart = oldFirst.atDay(1);
            LocalDate oldEnd = oldFirst.plusMonths(11).atEndOfMonth();
            List<LocalDate[]> oldPeriods = new ArrayList<>();
            for (Period p : periods(c, sheet)) {
                LocalDate pf = LocalDate.parse(p.from());
                LocalDate pt = LocalDate.parse(p.to());
                if (!pf.isBefore(oldStart) && !pt.isAfter(oldEnd)) {
                    oldPeriods.add(new LocalDate[] {pf, pt});
                }
            }
            if (oldPeriods.isEmpty()) {
                throw new ConflictResponse("FY" + year + " has no periods to roll over");
            }
            LocalDate lastEnd = oldPeriods.stream().map(p -> p[1]).max(LocalDate::compareTo).get();

            // each person's open figure at the end of the old year's last period, worked out before generating
            Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
            Map<Long, List<PersonGrades.GradeFrom>> grades = PersonGrades.bySheet(c, sheet);
            Map<Long, List<PersonHolds.Hold>> holds = PersonHolds.bySheet(c, sheet);
            Map<Long, LocalDate> retiredFrom = PersonController.retiredBySheet(c, sheet);
            LocalDate today = SheetController.today(c, sheet);
            Map<Long, BigDecimal> open = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long person = rs.getLong(1);
                        BigDecimal total = BigDecimal.ZERO.setScale(2);
                        for (ClaimController.Claim claim : claims.getOrDefault(person, List.of())) {
                            LocalDate dueBy = LocalDate.parse(claim.dueBy());
                            if (oldPeriods.stream().noneMatch(p -> !dueBy.isBefore(p[0]) && !dueBy.isAfter(p[1]))) {
                                continue;
                            }
                            String then = claim.statusAsOf(lastEnd);
                            if (!"OPEN".equals(then) && !"PENDING".equals(then)) {
                                continue;
                            }
                            if (!claim.countsAt(lastEnd, holds.getOrDefault(person, List.of()),
                                    PersonController.retiredOn(retiredFrom.get(person), today))) {
                                continue;
                            }
                            BigDecimal figure = ClaimController.due(c, sheet, grades.getOrDefault(person, List.of()), claim);
                            if (figure != null) {
                                total = total.add(figure);
                            }
                        }
                        open.put(person, total.setScale(2));
                    }
                }
            }

            YearMonth newFirst = oldFirst.plusYears(1);
            java.util.Set<Long> before = new java.util.HashSet<>();
            for (Period p : periods(c, sheet)) {
                before.add(p.id());
            }
            int made = generateMonths(c, sheet, user, newFirst, newFirst.plusMonths(11));
            long rolloverId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rollover (sheet_id, fy, made_by, made_on) VALUES (?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setInt(2, year);
                ps.setString(3, user);
                ps.setDate(4, Date.valueOf(today));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    rolloverId = keys.getLong(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO rollover_period (rollover_id, period_id) VALUES (?, ?)")) {
                for (Period p : periods(c, sheet)) {
                    if (!before.contains(p.id())) {
                        ps.setLong(1, rolloverId);
                        ps.setLong(2, p.id());
                        ps.executeUpdate();
                    }
                }
            }
            LocalDate newStart = newFirst.atDay(1);
            LocalDate newEnd = newFirst.plusMonths(11).atEndOfMonth();
            Period first = null;
            for (Period p : periods(c, sheet)) {
                LocalDate pf = LocalDate.parse(p.from());
                if (!pf.isBefore(newStart) && !LocalDate.parse(p.to()).isAfter(newEnd)) {
                    first = p;
                    break;
                }
            }
            if (first == null) {
                throw new ConflictResponse("FY" + (year + 1) + " has no period to carry the open figures into");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO opening_balance (sheet_id, person_id, period_id, amount) VALUES (?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
                    PreparedStatement link = c.prepareStatement(
                            "INSERT INTO rollover_opening (rollover_id, opening_id) VALUES (?, ?)")) {
                for (Map.Entry<Long, BigDecimal> e : open.entrySet()) {
                    // a first period this rollover did not generate already carries the old year's figures
                    if (e.getValue().signum() == 0 || before.contains(first.id())) {
                        continue;
                    }
                    ps.setString(1, sheet);
                    ps.setLong(2, e.getKey());
                    ps.setLong(3, first.id());
                    ps.setBigDecimal(4, e.getValue());
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        link.setLong(1, rolloverId);
                        link.setLong(2, keys.getLong(1));
                        link.executeUpdate();
                    }
                    Audit.change("OPENING_SET", sheet, user, "name=" + PersonController.person(c, sheet, e.getKey()).name(),
                            "period=" + first.name(), "amount=" + e.getValue().toPlainString());
                }
            }
            Audit.change("ROLLOVER", sheet, user, "fy=FY" + year, "periods=" + made);
            // every period of the old year still open is soft-closed, in start-date order, as a soft close would
            List<Object[]> stillOpen = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND closed = FALSE"
                            + " AND from_date >= ? AND to_date <= ? ORDER BY from_date, id FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(oldStart));
                ps.setDate(3, Date.valueOf(oldEnd));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        stillOpen.add(new Object[] {rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                                rs.getDate(4).toLocalDate()});
                    }
                }
            }
            for (Object[] p : stillOpen) {
                long pid = (Long) p[0];
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                    ps.setLong(1, pid);
                    ps.executeUpdate();
                }
                fix(c, sheet, user, pid, (String) p[1], (LocalDate) p[2], (LocalDate) p[3], false, true);
            }
            ctx.json(new RolledOver(made, periods(c, sheet)));
        });
    }

    /**
     * Undo the sheet's last rollover: only the steward who made it may (403), only on the sheet-today it
     * was made and only once (409), and not once a claim belongs to (is due by a day in) a period it
     * generated (409). The periods it generated are removed and the opening balances it set taken back.
     */
    public static void rolloverUndo(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                throw new ForbiddenResponse("Only a steward can undo a rollover");
            }
            long id;
            int fy;
            String madeBy;
            LocalDate madeOn;
            boolean undone;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, fy, made_by, made_on, undone FROM rollover WHERE sheet_id = ? ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new ConflictResponse("There is no rollover to undo");
                    }
                    id = rs.getLong(1);
                    fy = rs.getInt(2);
                    madeBy = rs.getString(3);
                    madeOn = rs.getDate(4).toLocalDate();
                    undone = rs.getBoolean(5);
                }
            }
            if (undone) {
                throw new ConflictResponse("The last rollover has already been undone");
            }
            if (!madeBy.equals(user)) {
                throw new ForbiddenResponse("Only " + madeBy + ", who made the last rollover, can undo it");
            }
            if (!madeOn.equals(SheetController.today(c, sheet))) {
                throw new ConflictResponse("A rollover can only be undone on the day it was made (" + madeOn + ")");
            }
            List<Long> generated = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT period_id FROM rollover_period WHERE rollover_id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        generated.add(rs.getLong(1));
                    }
                }
            }
            List<LocalDate[]> spans = new ArrayList<>();
            for (Period p : periods(c, sheet)) {
                if (generated.contains(p.id())) {
                    spans.add(new LocalDate[] {LocalDate.parse(p.from()), LocalDate.parse(p.to())});
                }
            }
            for (List<ClaimController.Claim> list : ClaimController.bySheet(c, sheet).values()) {
                for (ClaimController.Claim claim : list) {
                    if (claim.dueBy() == null) {
                        continue;
                    }
                    LocalDate dueBy = LocalDate.parse(claim.dueBy());
                    if (spans.stream().anyMatch(s -> !dueBy.isBefore(s[0]) && !dueBy.isAfter(s[1]))) {
                        throw new ConflictResponse("A claim now belongs to a period the rollover generated");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM opening_balance WHERE id IN (SELECT opening_id FROM rollover_opening WHERE rollover_id = ?)")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            for (String sql : new String[] {
                    "DELETE FROM opening_balance WHERE period_id IN (SELECT period_id FROM rollover_period WHERE rollover_id = ?)",
                    "DELETE FROM period_person_total WHERE period_id IN (SELECT period_id FROM rollover_period WHERE rollover_id = ?)",
                    "DELETE FROM period WHERE id IN (SELECT period_id FROM rollover_period WHERE rollover_id = ?)",
                    "UPDATE rollover SET undone = TRUE WHERE id = ?"}) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
            }
            Audit.change("ROLLOVER_UNDONE", sheet, user, "fy=FY" + fy);
            ctx.json(new RolledOver(generated.size(), periods(c, sheet)));
        });
    }

    /**
     * Generate the four calendar quarters of a year as periods named yyyy-Q1 to yyyy-Q4, each as the
     * period form would add it: a quarter whose name is already a period, or whose days overlap one,
     * is left out. A blank year is the calendar year of the sheet's today; anything but a four-digit
     * year is refused (400).
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        FiscalYearForm form = ctx.bodyAsClass(FiscalYearForm.class);
        String yearText = form == null || form.year() == null ? "" : form.year().trim();
        if (!yearText.isEmpty() && !yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("A year is a four-digit year (YYYY)");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            int year = yearText.isEmpty() ? SheetController.today(c, sheet).getYear() : Integer.parseInt(yearText);
            List<Period> existing = periods(c, sheet);
            int made = 0;
            for (int q = 1; q <= 4; q++) {
                YearMonth start = YearMonth.of(year, 3 * q - 2);
                if (addIfFree(c, sheet, user, existing, year + "-Q" + q, start.atDay(1),
                        start.plusMonths(2).atEndOfMonth())) {
                    made++;
                }
            }
            ctx.json(new Generated(made, periods(c, sheet)));
        });
    }

    /** The fiscal year (by the calendar year its first day falls in) that a date falls in. */
    static int fiscalYear(LocalDate date, int startMonth) {
        return date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1;
    }

    /**
     * Close a period, fixing its due-total as it stands now; refused (409) when already closed. A
     * soft-closed period can be closed, which fixes its figures afresh.
     */
    public static void close(Context ctx) throws SQLException {
        close(ctx, false);
    }

    /**
     * Soft-close an open period, fixing its figures as a close does while its claims stay changeable;
     * refused (409) when already closed or soft-closed.
     */
    public static void softClose(Context ctx) throws SQLException {
        close(ctx, true);
    }

    private static void close(Context ctx, boolean soft) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("periodId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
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
                    if (!SettingsController.allowed(c, sheet, user, "close")) {
                        throw new ForbiddenResponse("Your role may not close a period");
                    }
                    if (rs.getBoolean(4) && (soft || !rs.getBoolean(5))) {
                        throw new ConflictResponse(rs.getBoolean(5) ? "The period is already soft-closed"
                                : "The period is already closed");
                    }
                    name = rs.getString(1);
                    from = rs.getDate(2).toLocalDate();
                    to = rs.getDate(3).toLocalDate();
                }
            }
            // closing a soft-closed period fixes its figures afresh
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            fix(c, sheet, user, id, name, from, to, false, soft);
            ctx.json(periods(c, sheet));
        });
    }

    /**
     * Close an open period as a close by hand does: fix each person's due-total for it and its own,
     * with its PERIOD_CLOSED record ({@code auto=yes} at its end when closed by a today change).
     */
    private static void fix(Connection c, String sheet, String user, long id, String name, LocalDate from,
            LocalDate to, boolean auto, boolean soft) throws SQLException {
        Map<Long, BigDecimal> perPerson = dueTotals(c, sheet, from, to);
        Map<Long, BigDecimal> carried = carried(c, sheet, id, from, to);
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, total, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : perPerson.entrySet()) {
                total = total.add(e.getValue());
                ps.setLong(1, id);
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue());
                ps.setBigDecimal(4, carried.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2)));
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = TRUE, soft = ?, closed_total = ?, pool_cuts = ? WHERE id = ? AND sheet_id = ?")) {
            ps.setBoolean(1, soft);
            ps.setBigDecimal(2, total);
            ps.setString(3, Pools.frozenCuts(c, sheet, name));
            ps.setLong(4, id);
            ps.setString(5, sheet);
            ps.executeUpdate();
        }
        if (soft) {
            Audit.change("PERIOD_SOFT_CLOSED", sheet, user, "period=" + name, "total=" + total.toPlainString());
        } else if (auto) {
            Audit.change("PERIOD_CLOSED", sheet, user, "period=" + name, "total=" + total.toPlainString(), "auto=yes");
        } else {
            Audit.change("PERIOD_CLOSED", sheet, user, "period=" + name, "total=" + total.toPlainString());
        }
    }

    /**
     * Close, in order of their to-dates, every open period whose to-date plus the sheet's grace days
     * is before its today; nothing when the grace days are off.
     */
    static void autoClose(Connection c, String sheet, String user) throws SQLException {
        Integer grace = SettingsController.graceDays(c, sheet);
        if (grace == null) {
            return;
        }
        LocalDate today = SheetController.today(c, sheet);
        record Open(long id, String name, LocalDate from, LocalDate to) {
        }
        List<Open> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND closed = FALSE"
                        + " ORDER BY to_date, id FOR UPDATE")) {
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
        for (Open p : due) {
            fix(c, sheet, user, p.id(), p.name(), p.from(), p.to(), true, false);
        }
    }

    /**
     * Reopen a closed period, so its due-total is live again; only a steward may (403), and only a
     * closed period (409).
     */
    public static void reopen(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("periodId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, closed, locked FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such period on this sheet");
                    }
                    if (!SettingsController.allowed(c, sheet, user, "reopen")) {
                        throw new ForbiddenResponse("Your role may not reopen a period");
                    }
                    if (rs.getBoolean(3)) {
                        throw new HttpResponseException(HttpStatus.LOCKED.getCode(), "The period is locked");
                    }
                    if (!rs.getBoolean(2)) {
                        throw new ConflictResponse("The period is not closed");
                    }
                    name = rs.getString(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET closed = FALSE, soft = FALSE, closed_total = NULL, pool_cuts = NULL WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                ps.executeUpdate();
            }
            Audit.change("PERIOD_REOPENED", sheet, user, "period=" + name);
            ctx.json(periods(c, sheet));
        });
    }

    /** Lock a period, so it cannot be reopened; only a steward may (403), and not a locked one (409). */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /** Unlock a locked period; only a steward may (403), and only a locked one (409). */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    private static void setLocked(Context ctx, boolean lock) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        long id = ctx.pathParamAsClass("periodId", Long.class).get();
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, locked FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such period on this sheet");
                    }
                    if (!SettingsController.roleOf(c, sheet, user).equals(SettingsController.STEWARD)) {
                        throw new ForbiddenResponse("Only a steward can lock or unlock a period");
                    }
                    if (rs.getBoolean(2) == lock) {
                        throw new ConflictResponse(lock ? "The period is already locked" : "The period is not locked");
                    }
                    name = rs.getString(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET locked = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBoolean(1, lock);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Audit.change(lock ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED", sheet, user, "period=" + name);
            ctx.json(periods(c, sheet));
        });
    }

    /**
     * Refuse (423 Locked) a claim change touching a date inside a closed period. The period row is
     * locked so a change cannot slip past a close happening at the same moment.
     */
    /** The name of the sheet's period whose dates contain a date, or null when it is in none. */
    static String periodName(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Whether a date is inside a soft-closed period of the sheet. */
    static boolean softClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ? AND closed AND soft")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    static void refuseIfClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, closed, soft FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getBoolean(2) && !rs.getBoolean(3)) {
                        throw new HttpResponseException(HttpStatus.LOCKED.getCode(),
                                "The claim's date is in the closed period " + rs.getString(1));
                    }
                }
            }
        }
    }

    /**
     * Each person's due-total for a period as the screen shows it, by person id: the due shown now of
     * their claims due by a day in it that counted at the end of its last day.
     */
    private static Map<Long, BigDecimal> dueTotals(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        Map<Long, List<PersonGrades.GradeFrom>> grades = PersonGrades.bySheet(c, sheet);
        Map<Long, List<PersonHolds.Hold>> holds = PersonHolds.bySheet(c, sheet);
        Map<Long, LocalDate> retiredFrom = PersonController.retiredBySheet(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal total = BigDecimal.ZERO.setScale(2);
                    for (ClaimController.Claim claim : claims.getOrDefault(rs.getLong(1), List.of())) {
                        LocalDate date = LocalDate.parse(claim.dueBy());
                        if (date.isBefore(from) || date.isAfter(to) || !claim.countsAt(to, holds.getOrDefault(rs.getLong(1), List.of()),
                                PersonController.retiredOn(retiredFrom.get(rs.getLong(1)), today))) {
                            continue;
                        }
                        BigDecimal figure = ClaimController.due(c, sheet, grades.getOrDefault(rs.getLong(1), List.of()), claim);
                        if (figure != null) {
                            total = total.add(figure);
                        }
                    }
                    out.put(rs.getLong(1), total.setScale(2));
                }
            }
        }
        return out;
    }

    /**
     * Each person's carried figure for a period as the screen shows it, by person id: the due shown now
     * of their claims that count which belong to a period ending before this one starts and were still
     * OPEN or PENDING at the end of this period's last day, plus their opening balances for it.
     */
    private static Map<Long, BigDecimal> carried(Connection c, String sheet, long periodId, LocalDate from, LocalDate to)
            throws SQLException {
        Map<Long, BigDecimal> openings = OpeningBalances.bySheet(c, sheet).getOrDefault(periodId, Map.of());
        Map<Long, List<ClaimController.Claim>> claims = ClaimController.bySheet(c, sheet);
        Map<Long, List<PersonGrades.GradeFrom>> grades = PersonGrades.bySheet(c, sheet);
        Map<Long, List<PersonHolds.Hold>> holds = PersonHolds.bySheet(c, sheet);
        Map<Long, LocalDate> retiredFrom = PersonController.retiredBySheet(c, sheet);
        LocalDate today = SheetController.today(c, sheet);
        List<LocalDate[]> earlier = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT from_date, to_date FROM period WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate pt = rs.getDate(2).toLocalDate();
                    if (pt.isBefore(from)) {
                        earlier.add(new LocalDate[] {rs.getDate(1).toLocalDate(), pt});
                    }
                }
            }
        }
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY list_pos, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long person = rs.getLong(1);
                    BigDecimal total = BigDecimal.ZERO.setScale(2);
                    for (ClaimController.Claim claim : claims.getOrDefault(person, List.of())) {
                        LocalDate dueBy = LocalDate.parse(claim.dueBy());
                        boolean before = earlier.stream().anyMatch(p -> !dueBy.isBefore(p[0]) && !dueBy.isAfter(p[1]));
                        if (!before) {
                            continue;
                        }
                        String then = claim.statusAsOf(to);
                        if (!"OPEN".equals(then) && !"PENDING".equals(then)) {
                            continue;
                        }
                        if (!claim.countsAt(to, holds.getOrDefault(person, List.of()),
                                PersonController.retiredOn(retiredFrom.get(person), today))) {
                            continue;
                        }
                        BigDecimal figure = ClaimController.due(c, sheet, grades.getOrDefault(person, List.of()), claim);
                        if (figure != null) {
                            total = total.add(figure);
                        }
                    }
                    total = total.add(openings.getOrDefault(person, BigDecimal.ZERO));
                    out.put(person, total.setScale(2));
                }
            }
        }
        return out;
    }

    /** A period's claim cap: a whole number of at least 1, or null when blank (no cap); else 400. */
    private static Integer cap(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return null;
        }
        if (!t.matches("\\d{1,6}") || Integer.parseInt(t) < 1) {
            throw new BadRequestResponse("A period's claim cap is a whole number of at least 1");
        }
        return Integer.parseInt(t);
    }

    /**
     * Refuse (409) opening a claim of a person, due by a day, when the period containing that day
     * caps open claims and the person already has that many OPEN or PENDING claims in it. The
     * caller has locked the period row (see {@link #refuseIfClosed}).
     */
    static void refuseIfCapped(Connection c, String sheet, long personId, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, p.claim_cap, (SELECT COUNT(*) FROM claim cl WHERE cl.sheet_id = p.sheet_id"
                        + " AND cl.person_id = ? AND cl.status IN ('OPEN', 'PENDING')"
                        + " AND cl.due_by >= p.from_date AND cl.due_by <= p.to_date)"
                        + " FROM period p WHERE p.sheet_id = ? AND p.from_date <= ? AND p.to_date >= ?"
                        + " AND p.claim_cap IS NOT NULL")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(dueBy));
            ps.setDate(4, Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getInt(3) >= rs.getInt(2)) {
                        throw new ConflictResponse("The person already has " + rs.getInt(2)
                                + " open claims in the period " + rs.getString(1));
                    }
                }
            }
        }
    }

    private static LocalDate date(String text, String which) {
        try {
            return LocalDate.parse(text == null ? "" : text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A period's " + which + "-date is YYYY-MM-DD");
        }
    }

    static List<Period> periods(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date, closed, closed_total, soft, claim_cap, locked FROM period WHERE sheet_id = ? ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Period(rs.getLong(1), rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getDate(4).toLocalDate().toString(), rs.getBoolean(5),
                            rs.getBigDecimal(6) == null ? null : rs.getBigDecimal(6).setScale(2).toPlainString(),
                            new LinkedHashMap<>(), rs.getBoolean(7), (Integer) rs.getObject(8, Integer.class),
                            new LinkedHashMap<>(), new LinkedHashMap<>(), rs.getBoolean(9)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT t.period_id, t.person_id, t.total, t.carried FROM period_person_total t JOIN period p ON p.id = t.period_id"
                        + " WHERE p.sheet_id = ? ORDER BY t.person_id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    for (Period p : out) {
                        if (p.id() == rs.getLong(1)) {
                            p.personTotals().put(rs.getLong(2), rs.getBigDecimal(3).setScale(2).toPlainString());
                            if (rs.getBigDecimal(4) != null) {
                                p.personCarried().put(rs.getLong(2), rs.getBigDecimal(4).setScale(2).toPlainString());
                            }
                        }
                    }
                }
            }
        }
        Map<Long, Map<Long, BigDecimal>> openings = OpeningBalances.bySheet(c, sheet);
        for (Period p : out) {
            openings.getOrDefault(p.id(), Map.of()).forEach((person, amount) ->
                    p.openings().put(person, amount.setScale(2).toPlainString()));
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
