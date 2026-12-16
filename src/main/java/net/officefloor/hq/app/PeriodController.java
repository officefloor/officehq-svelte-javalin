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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The sheet's periods: each a name unique on the sheet and an inclusive from and to date, no two
 * overlapping. A claim belongs to the period whose dates contain its due-by, or to none.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /**
     * POST /api/sheets/{id}/periods with body {"name", "from", "to"}: adds a period (a blank
     * from-date is the sheet's today). Refused (400/409, writing nothing) when the name is blank or
     * taken, the from-date is after the to-date, or it overlaps a period already there. Returns all
     * periods.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        PeriodRequest req = ctx.bodyAsClass(PeriodRequest.class);
        String name = req == null || req.name() == null ? "" : req.name().strip();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a period needs a name");
        }
        if (name.length() > 200 || name.chars().anyMatch(Character::isWhitespace)) {
            throw new BadRequestResponse("a period's name is one word of up to 200 characters");
        }
        LocalDate to = SheetController.parseDate(req.to());
        Integer cap = parseCap(req.cap());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            LocalDate from = req.from() == null || req.from().isBlank() ? today : SheetController.parseDate(req.from());
            if (from.isAfter(to)) {
                c.rollback();
                throw new BadRequestResponse("a period's from-date must be on or before its to-date");
            }
            // Lock the sheet's row so two overlapping periods cannot both be added.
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
                        c.rollback();
                        throw new ConflictResponse("there is already a period named " + name);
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
                        c.rollback();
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
                ps.setObject(5, cap, java.sql.Types.INTEGER);
                ps.executeUpdate();
            }
            String[] fields = cap == null
                    ? new String[] {"period", name, "from", from.toString(), "to", to.toString()}
                    : new String[] {"period", name, "from", from.toString(), "to", to.toString(), "cap", cap.toString()};
            Audit.commit(c, Audit.line("PERIOD_ADDED", sheet, user, fields));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/generate with body {"from", "to"}: adds one period per calendar
     * month from the from-date's month to the to-date's month (a blank from-date is the sheet's
     * today), each named yyyy-mm and running from the first to the last day of its month. A month
     * whose name is already a period, or whose days overlap one, is left out; the others are still
     * made, each written as PERIOD_ADDED. Refused (400, writing nothing) when the to-date is before
     * the from-date. Returns how many were made and all periods.
     */
    public static void generate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        GenerateRequest req = ctx.bodyAsClass(GenerateRequest.class);
        LocalDate to = SheetController.parseDate(req == null ? null : req.to());
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            LocalDate from = req.from() == null || req.from().isBlank() ? today : SheetController.parseDate(req.from());
            if (to.isBefore(from)) {
                c.rollback();
                throw new BadRequestResponse("the to-date must be on or after the from-date");
            }
            generateMonths(ctx, c, sheet, user, YearMonth.from(from), YearMonth.from(to));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/generate-fy with body {"year"}: generates the twelve monthly
     * periods of fiscal year FY&lt;year&gt; (from the sheet's fiscal start month of that calendar year)
     * exactly as {@link #generate} does. Refused (400, writing nothing) when the year is not a
     * four-digit year. Returns how many were made and all periods.
     */
    public static void generateFy(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        FyRequest req = ctx.bodyAsClass(FyRequest.class);
        String text = req == null || req.year() == null ? "" : req.year().trim();
        if (!text.matches("[0-9]{4}")) {
            throw new BadRequestResponse("the fiscal year must be a four-digit year");
        }
        int year = Integer.parseInt(text);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            YearMonth first = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
            generateMonths(ctx, c, sheet, user, first, first.plusMonths(11));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/generate-quarters with body {"year"}: adds the four calendar
     * quarters of the year, named &lt;yyyy&gt;-Q1 to &lt;yyyy&gt;-Q4, each as the period form would add it;
     * a quarter whose name is already a period, or whose days overlap one, is left out. Refused
     * (400, writing nothing) when the year is not a four-digit year. Returns how many were made and
     * all periods.
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        FyRequest req = ctx.bodyAsClass(FyRequest.class);
        String text = req == null || req.year() == null ? "" : req.year().trim();
        if (!text.matches("[0-9]{4}")) {
            throw new BadRequestResponse("the year must be a four-digit year");
        }
        int year = Integer.parseInt(text);
        List<Span> spans = new ArrayList<>();
        for (int q = 1; q <= 4; q++) {
            YearMonth first = YearMonth.of(year, q * 3 - 2);
            spans.add(new Span(year + "-Q" + q, first.atDay(1), first.plusMonths(2).atEndOfMonth()));
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            generateSpans(ctx, c, sheet, user, spans);
        }
    }

    /** A period to generate: its name and days. */
    private record Span(String name, LocalDate start, LocalDate end) {
    }

    /**
     * Adds one monthly period per month from {@code first} to {@code last}, as {@link #generateSpans}.
     */
    private static void generateMonths(Context ctx, Connection c, String sheet, String user, YearMonth first, YearMonth last)
            throws SQLException {
        generateSpans(ctx, c, sheet, user, months(first, last));
    }

    /**
     * Adds each span as a period, leaving out one whose name is already a period or whose days
     * overlap one, commits with a PERIOD_ADDED line for each and answers how many were made and
     * all periods.
     */
    private static void generateSpans(Context ctx, Connection c, String sheet, String user, List<Span> spans)
            throws SQLException {
        List<String> lines = insertSpans(c, sheet, user, spans);
        synchronized (Audit.class) {
            c.commit();
            for (String line : lines) {
                Audit.record(line);
            }
        }
        ctx.json(new Generated(lines.size(), bySheet(c, sheet)));
    }

    /**
     * Inserts each span as a period, leaving out one whose name is already a period or whose days
     * overlap one, holding the sheet's row lock, without committing. Returns the PERIOD_ADDED line
     * of each made.
     */
    private static List<String> insertSpans(Connection c, String sheet, String user, List<Span> spans)
            throws SQLException {
        return insertSpans(c, sheet, user, spans, null);
    }

    /** As {@link #insertSpans(Connection, String, String, List)}, marking each made with a rollover. */
    private static List<String> insertSpans(Connection c, String sheet, String user, List<Span> spans, Long rollover)
            throws SQLException {
        // Lock the sheet's row so periods added meanwhile cannot overlap the generated ones.
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            ps.executeQuery().close();
        }
        List<String> lines = new ArrayList<>();
        for (Span span : spans) {
            String name = span.name();
            LocalDate start = span.start();
            LocalDate end = span.end();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM period WHERE sheet_id = ? AND (name_key = LOWER(?) OR (from_date <= ? AND to_date >= ?))")) {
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
                    "INSERT INTO period (sheet_id, name, from_date, to_date, rollover_id) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(start));
                ps.setDate(4, Date.valueOf(end));
                ps.setObject(5, rollover);
                ps.executeUpdate();
            }
            lines.add(Audit.line("PERIOD_ADDED", sheet, user,
                    "period", name, "from", start.toString(), "to", end.toString()));
        }
        return lines;
    }

    /** The monthly spans from {@code first} to {@code last}. */
    private static List<Span> months(YearMonth first, YearMonth last) {
        List<Span> spans = new ArrayList<>();
        for (YearMonth m = first; !m.isAfter(last); m = m.plusMonths(1)) {
            spans.add(new Span(m.toString(), m.atDay(1), m.atEndOfMonth())); // yyyy-MM
        }
        return spans;
    }

    /**
     * POST /api/sheets/{id}/periods/rollover with body {"year"}: by a steward only, rolls fiscal
     * year FY&lt;year&gt; over. Generates the next fiscal year's twelve monthly periods exactly as
     * {@link #generateFy} does; then, for each person, their open figure at the end of the old
     * year's last period (the dues of their claims that count, whose due-by is inside a period of
     * the old year, OPEN or PENDING at the end of that last period) is added to their carried
     * figure for the new year's first period (OPENING_SET, none for a figure of 0.00); then
     * ROLLOVER fy=FY&lt;year&gt; periods=&lt;made&gt;; then every period of the old year still open is
     * soft-closed, in start-date order, as a soft close would (PERIOD_SOFT_CLOSED each). A rollover
     * that made no periods sets no openings.
     * Each rollover is recorded (its maker and sheet-today) so the last can be undone. A period is of the fiscal year its from-date falls
     * in. Refused (400/403/409, writing nothing) when the year is not a four-digit year, the user is
     * not a steward, or the old year has no periods. Returns how many periods were made and all
     * periods.
     */
    public static void rollover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        FyRequest req = ctx.bodyAsClass(FyRequest.class);
        String text = req == null || req.year() == null ? "" : req.year().trim();
        if (!text.matches("[0-9]{4}")) {
            throw new BadRequestResponse("the fiscal year must be a four-digit year");
        }
        int year = Integer.parseInt(text);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            // Lock the sheet's row so claim changes and periods added meanwhile do not interleave.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward may roll the year over");
            }
            int startMonth = SettingsController.fiscalStartMonth(c, sheet);
            String fy = "FY" + year;
            List<LocalDate[]> old = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LocalDate from = rs.getDate(1).toLocalDate();
                        if (fy.equals(ClaimController.fiscalYear(from, startMonth))) {
                            old.add(new LocalDate[] {from, rs.getDate(2).toLocalDate()});
                        }
                    }
                }
            }
            if (old.isEmpty()) {
                c.rollback();
                throw new ConflictResponse("fiscal year " + fy + " has no periods");
            }
            LocalDate end = old.stream().map(s -> s[1]).max(LocalDate::compareTo).orElseThrow();
            // Each person's open figure at the end of the old year's last period, worked out
            // before the new periods are added.
            Map<Long, String> people = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM person WHERE sheet_id = ? ORDER BY position, id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        people.put(rs.getLong(1), rs.getString(2));
                    }
                }
            }
            Map<Long, BigDecimal> open = new LinkedHashMap<>();
            Map<Long, List<PersonController.Hold>> holds = PersonController.countingHoldsBySheet(c, sheet);
            for (Map.Entry<Long, List<ClaimController.Claim>> e : ClaimController.bySheet(c, sheet).entrySet()) {
                for (ClaimController.Claim claim : e.getValue()) {
                    if (!PersonController.countsAsOf(claim, holds.getOrDefault(e.getKey(), List.of()), end)) {
                        continue;
                    }
                    String status = PersonController.statusAsOf(claim, end);
                    if (!"OPEN".equals(status) && !"PENDING".equals(status)) {
                        continue;
                    }
                    LocalDate date = LocalDate.parse(claim.dueBy());
                    if (old.stream().noneMatch(s -> !date.isBefore(s[0]) && !date.isAfter(s[1]))) {
                        continue;
                    }
                    BigDecimal d = ClaimController.dueNow(c, sheet, claim);
                    if (d != null) {
                        open.merge(e.getKey(), d, BigDecimal::add);
                    }
                }
            }
            long rolloverId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rollover (sheet_id, fy, made_by, made_on) VALUES (?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, fy);
                ps.setString(3, user);
                ps.setDate(4, Date.valueOf(today));
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    rolloverId = rs.getLong(1);
                }
            }
            YearMonth first = YearMonth.of(year + 1, startMonth);
            List<String> lines = new ArrayList<>(
                    insertSpans(c, sheet, user, months(first, first.plusMonths(11)), rolloverId));
            int made = lines.size();
            // The new year's first period: the earliest period of the next fiscal year.
            String nextFy = "FY" + (year + 1);
            Long firstId = null;
            String firstName = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, from_date FROM period WHERE sheet_id = ? ORDER BY from_date")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (nextFy.equals(ClaimController.fiscalYear(rs.getDate(3).toLocalDate(), startMonth))) {
                            firstId = rs.getLong(1);
                            firstName = rs.getString(2);
                            break;
                        }
                    }
                }
            }
            // A rollover that made no periods (the next year is there already) sets no openings.
            if (firstId != null && made > 0) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO person_opening (sheet_id, person_id, period_id, amount, rollover_id) VALUES (?, ?, ?, ?, ?)")) {
                    for (Map.Entry<Long, String> p : people.entrySet()) {
                        BigDecimal amount = open.get(p.getKey());
                        if (amount == null || amount.signum() <= 0) {
                            continue;
                        }
                        amount = amount.setScale(2, java.math.RoundingMode.HALF_UP);
                        ps.setString(1, sheet);
                        ps.setLong(2, p.getKey());
                        ps.setLong(3, firstId);
                        ps.setBigDecimal(4, amount);
                        ps.setLong(5, rolloverId);
                        ps.addBatch();
                        lines.add(Audit.line("OPENING_SET", sheet, user, "name", p.getValue(),
                                "period", firstName, "amount", amount.toPlainString()));
                    }
                    ps.executeBatch();
                }
            }
            lines.add(Audit.line("ROLLOVER", sheet, user, "fy", fy, "periods", Integer.toString(made)));
            // Every period of the old year still open is soft-closed, in start-date order, as a
            // soft close would.
            record Open(long id, String name, LocalDate from, LocalDate to) {
            }
            List<Open> stillOpen = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND closed = FALSE AND soft_closed = FALSE ORDER BY from_date, id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LocalDate from = rs.getDate(3).toLocalDate();
                        if (fy.equals(ClaimController.fiscalYear(from, startMonth))) {
                            stillOpen.add(new Open(rs.getLong(1), rs.getString(2), from, rs.getDate(4).toLocalDate()));
                        }
                    }
                }
            }
            for (Open o : stillOpen) {
                BigDecimal total = closeLocked(c, sheet, o.id(), o.from(), o.to(), true);
                lines.add(Audit.line("PERIOD_SOFT_CLOSED", sheet, user,
                        "period", o.name(), "total", total.setScale(2).toPlainString()));
            }
            Audit.commit(c, lines);
            ctx.json(new Generated(made, bySheet(c, sheet)));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/rollover/undo: undoes the sheet's last rollover, removing the
     * periods it generated and the opening balances it set; then ROLLOVER_UNDONE fy=&lt;old FY&gt;.
     * Refused (403/409, writing nothing) when there is no rollover to undo (none made, or the last
     * already undone), the user is not the steward who made it, the sheet's today is not the day it
     * was made, or a claim (other than a deleted one) now belongs to one of the periods it generated.
     * Returns all periods.
     */
    public static void undoRollover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            LocalDate today = SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            long id;
            String fy;
            String by;
            LocalDate on;
            boolean undone;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, fy, made_by, made_on, undone FROM rollover WHERE sheet_id = ? ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("there is no rollover to undo");
                    }
                    id = rs.getLong(1);
                    fy = rs.getString(2);
                    by = rs.getString(3);
                    on = rs.getDate(4).toLocalDate();
                    undone = rs.getBoolean(5);
                }
            }
            if (undone) {
                c.rollback();
                throw new ConflictResponse("the last rollover is already undone");
            }
            if (!by.equals(user) || !"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("only the steward who made the rollover may undo it");
            }
            if (!on.equals(today)) {
                c.rollback();
                throw new ConflictResponse("a rollover can only be undone on the day it was made");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM claim k JOIN period p ON p.sheet_id = k.sheet_id "
                            + "WHERE p.rollover_id = ? AND k.sheet_id = ? AND k.status <> 'DELETED' "
                            + "AND k.due_by BETWEEN p.from_date AND p.to_date LIMIT 1")) {
                ps.setLong(1, id);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        c.rollback();
                        throw new ConflictResponse("a claim belongs to a period the rollover generated");
                    }
                }
            }
            for (String sql : new String[] {
                    "DELETE FROM person_opening WHERE sheet_id = ? AND rollover_id = ?",
                    "DELETE FROM person_opening WHERE sheet_id = ? AND period_id IN (SELECT id FROM period WHERE rollover_id = ?)",
                    "DELETE FROM period_person_total WHERE period_id IN (SELECT id FROM period WHERE sheet_id = ? AND rollover_id = ?)",
                    "DELETE FROM period_pool_cut WHERE period_id IN (SELECT id FROM period WHERE sheet_id = ? AND rollover_id = ?)",
                    "DELETE FROM period WHERE sheet_id = ? AND rollover_id = ?",
                    "UPDATE rollover SET undone = TRUE WHERE sheet_id = ? AND id = ?"}) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, sheet);
                    ps.setLong(2, id);
                    ps.executeUpdate();
                }
            }
            Audit.commit(c, List.of(Audit.line("ROLLOVER_UNDONE", sheet, user, "fy", fy)));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/close: closes a period (open or soft-closed), fixing its
     * due-total as it is now (the dues of the claims whose due-by is inside it that counted at the end of its
     * last day). Refused (403/404/409, writing nothing) when the user's role may not close, there is
     * no such period or it is already closed. Returns all periods.
     */
    public static void close(Context ctx) throws SQLException {
        close(ctx, false);
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/soft-close: soft-closes an open period, fixing its
     * due-total and every person's figure for it as a close does, while claims whose due-by is inside it can
     * still be added, edited and change status. Refused (403/404/409, writing nothing) when the
     * user's role may not close, there is no such period or it is closed or soft-closed already.
     * Returns all periods.
     */
    public static void softClose(Context ctx) throws SQLException {
        close(ctx, true);
    }

    private static void close(Context ctx, boolean soft) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        String name = ctx.pathParam("name").strip();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            // Lock the sheet's row so a claim change and the close do not interleave.
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (!SettingsController.allowed(c, sheet, user, "close")) {
                c.rollback();
                throw new ForbiddenResponse("your role may not close a period");
            }
            long id;
            String periodName;
            LocalDate from;
            LocalDate to;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, from_date, to_date, closed, soft_closed FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such period");
                    }
                    if (rs.getBoolean(5)) {
                        c.rollback();
                        throw new ConflictResponse("the period is already closed");
                    }
                    if (soft && rs.getBoolean(6)) {
                        c.rollback();
                        throw new ConflictResponse("the period is already soft-closed");
                    }
                    id = rs.getLong(1);
                    periodName = rs.getString(2);
                    from = rs.getDate(3).toLocalDate();
                    to = rs.getDate(4).toLocalDate();
                }
            }
            BigDecimal total = closeLocked(c, sheet, id, from, to, soft);
            Audit.commit(c, Audit.line(soft ? "PERIOD_SOFT_CLOSED" : "PERIOD_CLOSED", sheet, user,
                    "period", periodName, "total", total.setScale(2).toPlainString()));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * Closes (or, with {@code soft}, soft-closes) a period not closed, on a connection whose
     * transaction holds the sheet's row lock: fixes each person's figure for it and its due-total
     * (the dues of the claims whose due-by is inside it that counted at the end of its last day), replacing
     * any fixed by an earlier soft close. Returns the total.
     */
    static BigDecimal closeLocked(Connection c, String sheet, long id, LocalDate from, LocalDate to) throws SQLException {
        return closeLocked(c, sheet, id, from, to, false);
    }

    static BigDecimal closeLocked(Connection c, String sheet, long id, LocalDate from, LocalDate to, boolean soft)
            throws SQLException {
        // Every person's figure for the period, fixed now; the period's total is their sum.
        Map<Long, BigDecimal> figures = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ? ORDER BY position, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    figures.put(rs.getLong(1), BigDecimal.ZERO.setScale(2));
                }
            }
        }
        // Every person's carried figure, fixed now too: the dues of their counted claims due in a
        // period ending before this one starts and still OPEN or PENDING at the end of its last day.
        Map<Long, BigDecimal> carried = new LinkedHashMap<>();
        for (Long person : figures.keySet()) {
            carried.put(person, BigDecimal.ZERO.setScale(2));
        }
        List<LocalDate[]> spans = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    spans.add(new LocalDate[] {rs.getDate(1).toLocalDate(), rs.getDate(2).toLocalDate()});
                }
            }
        }
        Map<Long, List<PersonController.Hold>> holds = PersonController.countingHoldsBySheet(c, sheet);
        for (Map.Entry<Long, List<ClaimController.Claim>> e : ClaimController.bySheet(c, sheet).entrySet()) {
            for (ClaimController.Claim claim : e.getValue()) {
                if (!PersonController.countsAsOf(claim, holds.getOrDefault(e.getKey(), List.of()), to)) {
                    continue;
                }
                LocalDate date = LocalDate.parse(claim.dueBy());
                boolean inside = !date.isBefore(from) && !date.isAfter(to);
                boolean carries = false;
                if (!inside) {
                    LocalDate[] span = spans.stream()
                            .filter(s -> !date.isBefore(s[0]) && !date.isAfter(s[1])).findFirst().orElse(null);
                    String status = PersonController.statusAsOf(claim, to);
                    carries = span != null && span[1].isBefore(from)
                            && ("OPEN".equals(status) || "PENDING".equals(status));
                }
                if (!inside && !carries) {
                    continue;
                }
                BigDecimal d = ClaimController.dueNow(c, sheet, claim);
                if (d != null) {
                    (inside ? figures : carried).merge(e.getKey(), d, BigDecimal::add);
                }
            }
        }
        // The opening balances pasted for the period are part of each person's carried figure.
        for (Map.Entry<String, String> e : openings(c, id).entrySet()) {
            Long person = Long.parseLong(e.getKey());
            if (carried.containsKey(person)) {
                carried.merge(person, new BigDecimal(e.getValue()), BigDecimal::add);
            }
        }
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        for (BigDecimal f : figures.values()) {
            total = total.add(f);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = ?, soft_closed = ?, closed_total = ? WHERE id = ? AND closed = FALSE")) {
            ps.setBoolean(1, !soft);
            ps.setBoolean(2, soft);
            ps.setBigDecimal(3, total);
            ps.setLong(4, id);
            if (ps.executeUpdate() == 0) {
                c.rollback();
                throw new ConflictResponse("the period is already closed");
            }
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, total, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : figures.entrySet()) {
                ps.setLong(1, id);
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue().setScale(2));
                ps.setBigDecimal(4, carried.get(e.getKey()).setScale(2));
                ps.addBatch();
            }
            ps.executeBatch();
        }
        // Every pool member's cut, fixed now as it stands at this moment.
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_pool_cut WHERE period_id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_pool_cut (period_id, pool_name, member_key, cut) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<String, Map<String, Long>> pool : PoolController.cutsNow(c, sheet).entrySet()) {
                for (Map.Entry<String, Long> cut : pool.getValue().entrySet()) {
                    ps.setLong(1, id);
                    ps.setString(2, pool.getKey());
                    ps.setString(3, cut.getKey());
                    ps.setBigDecimal(4, BigDecimal.valueOf(cut.getValue(), 2));
                    ps.addBatch();
                }
            }
            ps.executeBatch();
        }
        return total;
    }

    /**
     * Closes, in order of their to-dates, every open period of the sheet (not a soft-closed one: its
     * figures stay as fixed) whose to-date plus the sheet's grace days is before its today (none
     * while the grace days are off), as a close by hand would. The caller holds the sheet's row lock. Returns the PERIOD_CLOSED line of each, with
     * auto=yes at its end.
     */
    static List<String> autoClose(Connection c, String sheet, String user) throws SQLException {
        List<String> lines = new ArrayList<>();
        Integer grace = SettingsController.graceDays(c, sheet);
        if (grace == null) {
            return lines;
        }
        LocalDate today = SheetController.today(c, sheet);
        record Due(long id, String name, LocalDate from, LocalDate to) {
        }
        List<Due> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND closed = FALSE AND soft_closed = FALSE ORDER BY to_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate to = rs.getDate(4).toLocalDate();
                    if (to.plusDays(grace).isBefore(today)) {
                        due.add(new Due(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), to));
                    }
                }
            }
        }
        for (Due d : due) {
            BigDecimal total = closeLocked(c, sheet, d.id(), d.from(), d.to());
            lines.add(Audit.line("PERIOD_CLOSED", sheet, user,
                    "period", d.name(), "total", total.setScale(2).toPlainString(), "auto", "yes"));
        }
        return lines;
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/reopen: reopens a closed or soft-closed period, by a steward only; its
     * due-total is live again (the fixed figure is dropped). Refused (403/404/409, writing nothing)
     * when the user is not a steward, there is no such period or it is not closed. Returns all
     * periods.
     */
    public static void reopen(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        String name = ctx.pathParam("name").strip();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (!SettingsController.allowed(c, sheet, user, "reopen")) {
                c.rollback();
                throw new ForbiddenResponse("your role may not reopen a period");
            }
            long id;
            String periodName;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, closed OR soft_closed, locked FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such period");
                    }
                    if (rs.getBoolean(4)) {
                        c.rollback();
                        throw new ConflictResponse("the period is locked");
                    }
                    if (!rs.getBoolean(3)) {
                        c.rollback();
                        throw new ConflictResponse("the period is not closed");
                    }
                    id = rs.getLong(1);
                    periodName = rs.getString(2);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET closed = FALSE, soft_closed = FALSE, closed_total = NULL WHERE id = ? AND (closed OR soft_closed)")) {
                ps.setLong(1, id);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the period is not closed");
                }
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_pool_cut WHERE period_id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("PERIOD_REOPENED", sheet, user, "period", periodName));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/lock: locks a period, by a steward only; a locked period
     * cannot be reopened. Refused (403/404/409, writing nothing) when the user is not a steward,
     * there is no such period or it is already locked. Returns all periods.
     */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/unlock: unlocks a locked period, by a steward only.
     * Refused (403/404/409, writing nothing) when the user is not a steward, there is no such
     * period or it is not locked. Returns all periods.
     */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    private static void setLocked(Context ctx, boolean lock) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        String name = ctx.pathParam("name").strip();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            SheetController.today(c, sheet); // 404 when the sheet was never loaded
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            if (!"steward".equals(SettingsController.role(c, sheet, user))) {
                c.rollback();
                throw new ForbiddenResponse("only a steward may " + (lock ? "lock" : "unlock") + " a period");
            }
            long id;
            String periodName;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, locked FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such period");
                    }
                    if (rs.getBoolean(3) == lock) {
                        c.rollback();
                        throw new ConflictResponse(lock ? "the period is already locked" : "the period is not locked");
                    }
                    id = rs.getLong(1);
                    periodName = rs.getString(2);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET locked = ? WHERE id = ? AND locked = ?")) {
                ps.setBoolean(1, lock);
                ps.setLong(2, id);
                ps.setBoolean(3, !lock);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse(lock ? "the period is already locked" : "the period is not locked");
                }
            }
            Audit.commit(c, Audit.line(lock ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED", sheet, user, "period", periodName));
            ctx.json(bySheet(c, sheet));
        }
    }

    /** Whether a closed period on the sheet contains {@code date}. */
    public static boolean closedOn(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND closed AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Whether a soft-closed period on the sheet contains {@code date}. */
    public static boolean softClosedOn(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND soft_closed AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The sheet's periods, by from-date. */
    /**
     * A period's cap on open claims per person: null when blank; refused (400) unless a whole
     * number of at least 1.
     */
    private static Integer parseCap(String text) {
        String t = text == null ? "" : text.strip();
        if (t.isEmpty()) {
            return null;
        }
        if (!t.matches("[0-9]{1,6}") || Integer.parseInt(t) < 1) {
            throw new BadRequestResponse("a period's cap is a whole number of at least 1, or blank for none");
        }
        return Integer.parseInt(t);
    }

    /**
     * Refuses (409) opening a claim of {@code person} whose due-by is {@code dueBy} when the period
     * containing it has a cap and the person already has that many OPEN or PENDING claims whose
     * due-by is inside it.
     */
    public static void refuseIfCapped(Connection c, String sheet, long person, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, p.claim_cap, (SELECT COUNT(*) FROM claim k WHERE k.sheet_id = p.sheet_id AND k.person_id = ? "
                        + "AND k.status IN ('OPEN', 'PENDING') AND k.due_by BETWEEN p.from_date AND p.to_date) "
                        + "FROM period p WHERE p.sheet_id = ? AND p.from_date <= ? AND p.to_date >= ? AND p.claim_cap IS NOT NULL")) {
            ps.setLong(1, person);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(dueBy));
            ps.setDate(4, Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(3) >= rs.getInt(2)) {
                    c.rollback();
                    throw new ConflictResponse("the person already has " + rs.getInt(2)
                            + " open claims in period " + rs.getString(1));
                }
            }
        }
    }

    public static List<Period> bySheet(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date, closed, closed_total, soft_closed, claim_cap, locked FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    out.add(new Period(rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                            rs.getDate(4).toLocalDate().toString(), rs.getBoolean(5),
                            ClaimController.money(rs.getBigDecimal(6)), personTotals(c, id, "total"), rs.getBoolean(7),
                            (Integer) rs.getObject(8), personTotals(c, id, "carried"), openings(c, id), rs.getBoolean(9),
                            poolCuts(c, id), id));
                }
            }
        }
        return out;
    }

    /** The people's figures fixed when the period was closed, by person id (empty while open). */
    private static Map<String, String> personTotals(Connection c, long period, String column) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, " + column + " FROM period_person_total WHERE period_id = ? ORDER BY person_id")) {
            ps.setLong(1, period);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(Long.toString(rs.getLong(1)), ClaimController.money(rs.getBigDecimal(2)));
                }
            }
        }
        return out;
    }

    /** The pool members' cuts fixed when the period was closed, by pool name then member key (empty while open). */
    private static Map<String, Map<String, String>> poolCuts(Connection c, long period) throws SQLException {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT pool_name, member_key, cut FROM period_pool_cut WHERE period_id = ? ORDER BY pool_name, member_key")) {
            ps.setLong(1, period);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getString(1), k -> new LinkedHashMap<>())
                            .put(rs.getString(2), ClaimController.money(rs.getBigDecimal(3)));
                }
            }
        }
        return out;
    }

    /** The opening balances pasted for the period, added up by person id (two decimals). */
    static Map<String, String> openings(Connection c, long period) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, SUM(amount) FROM person_opening WHERE period_id = ? GROUP BY person_id ORDER BY person_id")) {
            ps.setLong(1, period);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(Long.toString(rs.getLong(1)), ClaimController.money(rs.getBigDecimal(2)));
                }
            }
        }
        return out;
    }

    /**
     * A period: its name and inclusive from and to dates, yyyy-MM-dd; whether it is closed, and the
     * due-total fixed when it was closed (two decimals; null while open), and each person's figure
     * fixed then, by person id (empty while open; a person added later has none and shows 0.00),
     * and whether it is soft-closed (its figures fixed as for a close, its claims still changeable),
     * and each person's carried figure fixed then, by person id (empty while open), and each
     * person's opening balances pasted for it, added up, by person id (part of the carried figure),
     * and whether a steward has locked it (a locked period cannot be reopened), and each pool
     * member's cut fixed when it was closed or soft-closed, by pool name then member key (empty
     * while open; a pool that showed no cuts then has none), and its id (ids rise in the order
     * periods are added).
     */
    public record Period(String name, String from, String to, boolean closed, String closedTotal,
            Map<String, String> personTotals, boolean softClosed, Integer cap, Map<String, String> personCarried,
            Map<String, String> personOpenings, boolean locked, Map<String, Map<String, String>> poolCuts,
            long id) {
    }

    /** Body of a fiscal year generate: the calendar year its first day falls in. */
    public record FyRequest(String year) {
    }

    /** Body of a period generate; {@code from} blank is the sheet's today. */
    public record GenerateRequest(String from, String to) {
    }

    /** The answer to a generate: how many periods were made, and all periods. */
    public record Generated(int made, List<Period> periods) {
    }

    /** Body of a period add; {@code from} blank is the sheet's today. */
    public record PeriodRequest(String name, String from, String to, String cap) {
    }
}
