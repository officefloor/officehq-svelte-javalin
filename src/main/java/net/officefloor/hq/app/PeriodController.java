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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The periods of a sheet: a name (unique on the sheet, without regard to case) and a from and to
 * date (yyyy-mm-dd), both inclusive, from on or before to. No two periods on a sheet overlap. A
 * claim belongs to the period whose dates contain its due-by, or to none. Periods are listed by
 * from-date.
 *
 * <p>An open period's due-total, and each person's figure for it, count a claim due by a date in it by the
 * status its log records it had at the end of the period's last day (see
 * {@link Rollup#dueBetweenByPerson}), at its due as shown now.
 *
 * <p>A period can be closed: closing fixes its due-total at that moment (later rate changes do not
 * alter it), and with it each person's due-total for the period, for every person then on the sheet
 * (one added later has 0.00 for it), and each person's carried figure for it likewise
 * ({@link Rollup#carriedByPerson}), and writes PERIOD_CLOSED. No claim whose due-by is inside a closed period can be added, edited,
 * opened, settled or voided — each is refused (423) and writes nothing. When the sheet's grace days are
 * set, changing its today closes every open period whose to-date plus the grace days is before the new
 * today ({@link #autoClose}), each writing PERIOD_CLOSED with {@code auto=yes} at its end.
 *
 * <p>A closed period can be reopened, by a steward only (anyone else is refused, 403): its
 * due-total and its people's figures, carried figures included, are live again, and PERIOD_REOPENED is written.
 *
 * <p>Closing (or soft-closing) a period also fixes every pool member's cut for it as it stood at that
 * moment ({@link PoolController#fixed}): the screen's cut for the period shows that figure from then on,
 * even when the period was closed after its to-date. Reopening makes the cuts live again.
 *
 * <p>A period can instead be soft-closed: its figures are fixed as a close fixes them (writing
 * PERIOD_SOFT_CLOSED), but claims due by a date inside it can still be added, edited, opened, settled and
 * voided; a claim added meanwhile is a late entry (LATE_ENTRY after its CLAIM_ADDED). A soft-closed
 * period can be closed (fixing its figures afresh) or reopened like a closed one. Reopening an open period is refused (409).
 */
public final class PeriodController {

    private PeriodController() {
    }

    record Period(long id, String name, String from, String to,
            boolean closed, String closedTotal, // closedTotal: the due-total fixed when it was closed
            Map<Long, String> personTotals, // a closed period's figure fixed for each person, by person id; empty when open
            Map<Long, String> personCarried, // a closed period's carried figure fixed for each person, by person id; empty when open
            boolean soft, // soft-closed: its figures are fixed, but its claims can still change
            Integer cap, // the most OPEN or PENDING claims a person may have in it; null for no cap
            Map<Long, String> personOpening, // each person's opening figure pasted for it, by person id (none: absent)
            boolean locked) { // locked by a steward: it cannot be reopened until unlocked
        Period(long id, String name, String from, String to, boolean closed, String closedTotal,
                Map<Long, String> personTotals, Map<Long, String> personCarried, boolean soft, Integer cap,
                Map<Long, String> personOpening) {
            this(id, name, from, to, closed, closedTotal, personTotals, personCarried, soft, cap, personOpening, false);
        }
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Period> periods = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + COLUMNS + " FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(period(rs));
                }
            }
            Map<Long, Map<Long, String>> fixed = new HashMap<>();
            Map<Long, Map<Long, String>> fixedCarried = new HashMap<>();
            try (PreparedStatement fixedPs = c.prepareStatement(
                    "SELECT t.period_id, t.person_id, t.total, t.carried FROM period_person_total t "
                            + "JOIN period p ON p.id = t.period_id WHERE p.sheet_id = ?")) {
                fixedPs.setString(1, sheet);
                try (ResultSet rs = fixedPs.executeQuery()) {
                    while (rs.next()) {
                        fixed.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                .put(rs.getLong(2), ClaimController.money(rs.getBigDecimal(3)));
                        fixedCarried.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                .put(rs.getLong(2), ClaimController.money(rs.getBigDecimal(4)));
                    }
                }
            }
            for (int i = 0; i < periods.size(); i++) {
                Period p = periods.get(i);
                periods.set(i, new Period(p.id(), p.name(), p.from(), p.to(), p.closed(), p.closedTotal(),
                        p.closed() ? fixed.getOrDefault(p.id(), Map.of()) : Map.of(),
                        p.closed() ? fixedCarried.getOrDefault(p.id(), Map.of()) : Map.of(), p.soft(), p.cap(),
                        OpeningController.openings(c, p.id()), p.locked()));
            }
        }
        ctx.json(periods);
    }

    /**
     * POST /api/sheets/{id}/periods {name, from, to, cap} — add a period; a bad or overlapping one is refused.
     * The cap (blank for none) is a whole number of at least 1; PERIOD_ADDED gains cap=&lt;n&gt; at its end when given.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawName = body.get("name");
        String name = rawName == null ? "" : rawName.toString().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("name required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("name too long");
        }
        Object rawFrom = body.get("from");
        Object rawTo = body.get("to");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        String toText = rawTo == null ? "" : rawTo.toString().trim();
        Object rawCap = body.get("cap");
        String capText = rawCap == null ? "" : rawCap.toString().trim();
        Integer cap = null;
        if (!capText.isEmpty()) {
            if (!capText.matches("\\d{1,6}") || Integer.parseInt(capText) < 1) {
                throw new BadRequestResponse("the cap must be a whole number of at least 1, or blank for none");
            }
            cap = Integer.parseInt(capText);
        }
        Integer capValue = cap;
        Period period = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet, so periods are added one at a time
            LocalDate from = fromText.isEmpty() ? SheetController.today(c, sheet) : date(fromText, "from");
            LocalDate to = date(toText, "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("to must be on or after from");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name_key = LOWER(?), from_date <= ? AND to_date >= ? FROM period WHERE sheet_id = ?")) {
                ps.setString(1, name);
                ps.setDate(2, java.sql.Date.valueOf(to));
                ps.setDate(3, java.sql.Date.valueOf(from));
                ps.setString(4, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getBoolean(1)) {
                            throw new ConflictResponse("that name is already in use on this sheet");
                        }
                        if (rs.getBoolean(2)) {
                            throw new ConflictResponse("the period overlaps another");
                        }
                    }
                }
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date, open_cap) VALUES (?, ?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, java.sql.Date.valueOf(from));
                ps.setDate(4, java.sql.Date.valueOf(to));
                ps.setObject(5, capValue, java.sql.Types.INTEGER);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            String line = Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + from, "to=" + to);
            if (capValue != null) {
                line += " cap=" + capValue;
            }
            Audit.recordAndCommit(c, line);
            return new Period(id, name, from.toString(), to.toString(), false, null, Map.of(), Map.of(), false, capValue, Map.of());
        });
        ctx.json(period);
    }

    /**
     * POST /api/sheets/{id}/periods/generate {from, to} — add one period per calendar month from the
     * from-date's month to the to-date's month (from blank: the sheet's today), each running from the
     * first to the last day of its month and named yyyy-mm, each writing PERIOD_ADDED. A month whose
     * name is already in use, or whose days overlap a period on the sheet, is left out. A to-date
     * before the from-date is refused (400). Answers the periods made, by from-date.
     */
    public static void generate(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawFrom = body.get("from");
        Object rawTo = body.get("to");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        String toText = rawTo == null ? "" : rawTo.toString().trim();
        List<Period> made = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            LocalDate from = fromText.isEmpty() ? SheetController.today(c, sheet) : date(fromText, "from");
            LocalDate to = date(toText, "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("to must be on or after from");
            }
            if (SettingsController.isViewer(c, sheet, user)) {
                return List.<Period>of(); // a viewer's generate makes nothing
            }
            return months(c, sheet, user, java.time.YearMonth.from(from), java.time.YearMonth.from(to));
        });
        ctx.json(made);
    }

    /**
     * POST /api/sheets/{id}/periods/generate-fy {year} — generate the twelve monthly periods of the
     * fiscal year FY&lt;year&gt; (from the sheet's fiscal start month of that year) exactly as
     * {@link #generate} does. A year that is not four digits is refused (400). Answers the periods made.
     */
    public static void generateFy(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawYear = body.get("year");
        String yearText = rawYear == null ? "" : rawYear.toString().trim();
        if (!yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("the year must be four digits (yyyy)");
        }
        int year = Integer.parseInt(yearText);
        List<Period> made = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            java.time.YearMonth first = java.time.YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
            return months(c, sheet, user, first, first.plusMonths(11));
        });
        ctx.json(made);
    }

    record Rollover(int made) {
    }

    /**
     * POST /api/sheets/{id}/periods/rollover {year} — a steward rolls fiscal year FY&lt;year&gt; over: the
     * next fiscal year's twelve monthly periods are generated exactly as {@link #generateFy} does, and
     * each person's open figure at the end of the old year's last period (the figures of their claims
     * that counted then, belong to a period of the old year and were OPEN or PENDING then) is added to
     * their opening figure for the new year's first period, writing OPENING_SET for each (people with
     * 0.00 are left out; none are carried when the year was already rolled over and that rollover
     * not undone); then ROLLOVER fy=FY&lt;year&gt; periods=&lt;made&gt; is written, then every period of the old
     * year still open is soft-closed, by from-date, as {@link #softClose} would (PERIOD_SOFT_CLOSED), and the rollover is
     * kept in {@code rollover_log} so that it can be undone ({@link #undoRollover}). A year that is
     * not four digits is refused (400), anyone but a steward (403), a year with no periods (404).
     * Answers how many periods were made.
     */
    public static void rollover(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawYear = body.get("year");
        String yearText = rawYear == null ? "" : rawYear.toString().trim();
        if (!yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("the year must be four digits (yyyy)");
        }
        int year = Integer.parseInt(yearText);
        int made = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may roll the year over");
            }
            java.time.YearMonth first = java.time.YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
            LocalDate oldFrom = first.atDay(1);
            LocalDate oldTo = first.plusMonths(11).atEndOfMonth();
            LocalDate oldEnd;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT MAX(to_date) FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ?")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(oldFrom));
                ps.setDate(3, java.sql.Date.valueOf(oldTo));
                try (ResultSet rs = ps.executeQuery()) {
                    java.sql.Date d = rs.next() ? rs.getDate(1) : null;
                    if (d == null) {
                        throw new NotFoundResponse("FY" + year + " has no periods");
                    }
                    oldEnd = d.toLocalDate();
                }
            }
            Map<Long, BigDecimal> open = Rollup.openAtEndByPerson(c, sheet, oldFrom, oldTo, oldEnd);
            List<String> lines = new ArrayList<>();
            int count = 0;
            StringBuilder generatedIds = new StringBuilder();
            StringBuilder openingsSet = new StringBuilder();
            java.time.YearMonth next = first.plusMonths(12);
            for (java.time.YearMonth m = next; !m.isAfter(next.plusMonths(11)); m = m.plusMonths(1)) {
                String name = m.toString();
                LocalDate from = m.atDay(1);
                LocalDate to = m.atEndOfMonth();
                Period generated = addGenerated(c, sheet, name, from, to);
                if (generated != null) {
                    count++;
                    if (generatedIds.length() > 0) generatedIds.append(',');
                    generatedIds.append(generated.id());
                    lines.add(Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + from, "to=" + to));
                }
            }
            Long newId = null;
            String newName = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ? "
                            + "ORDER BY from_date FETCH FIRST 1 ROW ONLY")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(next.atDay(1)));
                ps.setDate(3, java.sql.Date.valueOf(next.plusMonths(11).atEndOfMonth()));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        newId = rs.getLong(1);
                        newName = rs.getString(2);
                    }
                }
            }
            boolean rolledAlready;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM rollover_log WHERE sheet_id = ? AND fy = ? AND NOT undone")) {
                ps.setString(1, sheet);
                ps.setInt(2, year);
                try (ResultSet rs = ps.executeQuery()) {
                    rolledAlready = rs.next() && rs.getLong(1) > 0;
                }
            }
            if (newId != null && !rolledAlready) { // a year rolled over (and not undone) is not carried twice
                Map<Long, String> names = new HashMap<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM person WHERE sheet_id = ?")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            names.put(rs.getLong(1), rs.getString(2));
                        }
                    }
                }
                for (Map.Entry<Long, BigDecimal> e : open.entrySet()) {
                    if (e.getValue().signum() <= 0) {
                        continue;
                    }
                    OpeningController.add(c, sheet, newId, e.getKey(), e.getValue());
                    if (openingsSet.length() > 0) openingsSet.append(';');
                    openingsSet.append(e.getKey()).append(':').append(newId).append(':').append(e.getValue().toPlainString());
                    lines.add(Audit.change("OPENING_SET", sheet, user, "name=" + names.get(e.getKey()),
                            "period=" + newName, "amount=" + ClaimController.money(e.getValue())));
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rollover_log (sheet_id, by_user, fy, made_on, period_ids, openings) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setInt(3, year);
                ps.setDate(4, java.sql.Date.valueOf(SheetController.today(c, sheet)));
                ps.setString(5, generatedIds.toString());
                ps.setString(6, openingsSet.toString());
                ps.executeUpdate();
            }
            lines.add(Audit.change("ROLLOVER", sheet, user, "fy=FY" + year, "periods=" + count));
            // every period of the old year still open is soft-closed, by start date, as a soft close would
            List<Period> stillOpen = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM period WHERE sheet_id = ? AND closed = FALSE "
                            + "AND from_date >= ? AND from_date <= ? ORDER BY from_date, id")) {
                ps.setString(1, sheet);
                ps.setDate(2, java.sql.Date.valueOf(oldFrom));
                ps.setDate(3, java.sql.Date.valueOf(oldTo));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        stillOpen.add(period(rs));
                    }
                }
            }
            for (Period p : stillOpen) {
                lines.add(fix(c, sheet, user, p, false, true).line());
            }
            Audit.recordAndCommit(c, lines);
            return count;
        });
        ctx.json(new Rollover(made));
    }

    /**
     * POST /api/sheets/{id}/periods/rollover/undo — the steward who made the sheet's last rollover
     * undoes it, on the sheet-today it was made: the periods it generated are removed and the opening
     * figures it added are taken back, and ROLLOVER_UNDONE fy=FY&lt;year&gt; is written. Refused when
     * there is no rollover to undo, or the last one is already undone (404), by anyone but its maker
     * (403), on a later sheet-today (409), or when a claim now belongs to a period it generated (409).
     */
    public static void undoRollover(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            long logId;
            String byUser;
            int fy;
            LocalDate madeOn;
            String periodIds;
            String openings;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, by_user, fy, made_on, period_ids, openings, undone FROM rollover_log "
                            + "WHERE sheet_id = ? ORDER BY id DESC FETCH FIRST 1 ROW ONLY")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || rs.getBoolean(7)) {
                        throw new NotFoundResponse("there is no rollover to undo");
                    }
                    logId = rs.getLong(1);
                    byUser = rs.getString(2);
                    fy = rs.getInt(3);
                    madeOn = rs.getDate(4).toLocalDate();
                    periodIds = rs.getString(5);
                    openings = rs.getString(6);
                }
            }
            if (!user.equals(byUser)
                    || !SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only the steward who rolled the year over may undo it");
            }
            if (!madeOn.equals(SheetController.today(c, sheet))) {
                throw new ConflictResponse("a rollover can be undone only on the day it was made");
            }
            List<Long> periods = new ArrayList<>();
            for (String id : periodIds.split(",")) {
                if (!id.isBlank()) periods.add(Long.parseLong(id.trim()));
            }
            for (long periodId : periods) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM claim k JOIN period p ON p.id = ? WHERE k.sheet_id = ? "
                                + "AND k.status <> 'DELETED' AND k.due_by BETWEEN p.from_date AND p.to_date")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getLong(1) > 0) {
                            throw new ConflictResponse("a claim belongs to a period the rollover made");
                        }
                    }
                }
            }
            for (String entry : openings.split(";")) {
                if (entry.isBlank()) continue;
                String[] f = entry.split(":");
                long personId = Long.parseLong(f[0]);
                long periodId = Long.parseLong(f[1]);
                OpeningController.add(c, sheet, periodId, personId, new BigDecimal(f[2]).negate());
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM period_person_opening WHERE period_id = ? AND person_id = ? AND amount = 0")) {
                    ps.setLong(1, periodId);
                    ps.setLong(2, personId);
                    ps.executeUpdate();
                }
            }
            for (long periodId : periods) {
                for (String sql : List.of("DELETE FROM period_person_opening WHERE period_id = ?",
                        "DELETE FROM period_person_total WHERE period_id = ?",
                        "DELETE FROM period WHERE id = ?")) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setLong(1, periodId);
                        ps.executeUpdate();
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE rollover_log SET undone = TRUE WHERE id = ?")) {
                ps.setLong(1, logId);
                ps.executeUpdate();
            }
            Audit.recordAndCommit(c, List.of(Audit.change("ROLLOVER_UNDONE", sheet, user, "fy=FY" + fy)));
            return null;
        });
        ctx.status(204);
    }

    /**
     * POST /api/sheets/{id}/periods/generate-quarters {year} — add the four calendar quarters of the
     * year as periods named yyyy-Q1 to yyyy-Q4, each running from the first day of its first month to
     * the last day of its third, each writing PERIOD_ADDED as the period form would. A quarter whose
     * name is already in use, or whose days overlap a period on the sheet, is left out. A year that is
     * not four digits is refused (400). Answers the periods made, by from-date.
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawYear = body.get("year");
        String yearText = rawYear == null ? "" : rawYear.toString().trim();
        if (!yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("the year must be four digits (yyyy)");
        }
        int year = Integer.parseInt(yearText);
        List<Period> made = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            List<Period> added = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            for (int q = 1; q <= 4; q++) {
                String name = year + "-Q" + q;
                LocalDate first = LocalDate.of(year, 3 * q - 2, 1);
                LocalDate last = java.time.YearMonth.of(year, 3 * q).atEndOfMonth();
                Period p = addGenerated(c, sheet, name, first, last);
                if (p != null) {
                    added.add(p);
                    lines.add(Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + first, "to=" + last));
                }
            }
            Audit.recordAndCommit(c, lines);
            return added;
        });
        ctx.json(made);
    }

    /**
     * Within the caller's transaction (the sheet locked): add a period named {@code name} from
     * {@code first} to {@code last}, unless its name is in use or its days overlap a period on the
     * sheet. Answers the period added, or null when left out.
     */
    private static Period addGenerated(Connection c, String sheet, String name, LocalDate first, LocalDate last)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND (name_key = LOWER(?) OR (from_date <= ? AND to_date >= ?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setDate(3, java.sql.Date.valueOf(last));
            ps.setDate(4, java.sql.Date.valueOf(first));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return null;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setDate(3, java.sql.Date.valueOf(first));
            ps.setDate(4, java.sql.Date.valueOf(last));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return new Period(keys.getLong(1), name, first.toString(), last.toString(), false, null, Map.of(), Map.of(), false, null, Map.of());
            }
        }
    }

    /**
     * Within the caller's transaction (the sheet locked): add one period per calendar month from
     * {@code firstMonth} to {@code lastMonth}, leaving out a month whose name is in use or whose days
     * overlap a period on the sheet; records their PERIOD_ADDED lines and commits. Answers the periods made.
     */
    private static List<Period> months(Connection c, String sheet, String user, java.time.YearMonth firstMonth,
            java.time.YearMonth lastMonth) throws SQLException {
        List<Period> added = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (java.time.YearMonth m = firstMonth; !m.isAfter(lastMonth); m = m.plusMonths(1)) {
            String name = m.toString();
            LocalDate first = m.atDay(1);
            LocalDate last = m.atEndOfMonth();
            Period p = addGenerated(c, sheet, name, first, last);
            if (p == null) {
                continue;
            }
            added.add(p);
            lines.add(Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + first, "to=" + last));
        }
        Audit.recordAndCommit(c, lines);
        return added;
    }

    private static final String COLUMNS = "id, name, from_date, to_date, closed, closed_total, soft, open_cap, locked";

    private static Period period(ResultSet rs) throws SQLException {
        return new Period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                rs.getDate(4).toLocalDate().toString(), rs.getBoolean(5), ClaimController.money(rs.getBigDecimal(6)),
                Map.of(), Map.of(), rs.getBoolean(7), (Integer) rs.getObject(8), Map.of(), rs.getBoolean(9));
    }

    /** POST /api/sheets/{id}/periods/{periodId}/close — close a period, fixing its due-total now. */
    public static void close(Context ctx) throws SQLException {
        closeOrSoft(ctx, false);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/soft-close — soft-close an open period: fix its
     * due-total and each person's figure for it now, as a close would, but leave its claims open to
     * change. Refused (409) when the period is closed or soft-closed already. Writes PERIOD_SOFT_CLOSED.
     */
    public static void softClose(Context ctx) throws SQLException {
        closeOrSoft(ctx, true);
    }

    /**
     * Close (or soft-close) a period. Closing a soft-closed period fixes its figures afresh; closing a
     * closed one, or soft-closing any closed or soft-closed one, is refused (409).
     */
    private static void closeOrSoft(Context ctx, boolean soft) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        Period period = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            SettingsController.refuseUnlessAllowed(c, sheet, user, "close");
            Period current;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM period WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, periodId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such period on this sheet");
                    }
                    current = period(rs);
                }
            }
            if (current.closed() && (soft || !current.soft())) {
                throw new ConflictResponse("the period is already closed");
            }
            if (current.closed()) { // closing a soft-closed period: its figures are fixed afresh
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                    ps.setLong(1, current.id());
                    ps.executeUpdate();
                }
            }
            Closed closed = fix(c, sheet, user, current, false, soft);
            Audit.recordAndCommit(c, closed.line());
            return closed.period();
        });
        ctx.json(period);
    }

    record Closed(Period period, String line) {
    }

    /**
     * Close an open period within the caller's transaction (the sheet locked): fix its due-total
     * and each person's figure for it now. Returns the closed period and its PERIOD_CLOSED line
     * ({@code auto=yes} at its end when closed by a today change), for the caller to record.
     */
    private static Closed fix(Connection c, String sheet, String user, Period current, boolean auto, boolean soft) throws SQLException {
        Map<Long, BigDecimal> byPerson = Rollup.dueBetweenByPerson(c, sheet,
                LocalDate.parse(current.from()), LocalDate.parse(current.to()));
        Map<Long, BigDecimal> carried = Rollup.carriedByPerson(c, sheet,
                LocalDate.parse(current.from()), LocalDate.parse(current.to()));
        Map<Long, BigDecimal> opening = OpeningController.amounts(c, current.id());
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        for (BigDecimal due : byPerson.values()) {
            total = total.add(due);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = TRUE, soft = ?, closed_total = ?, pools_fixed = ? WHERE id = ? AND sheet_id = ? AND (closed = FALSE OR soft = TRUE)")) {
            ps.setBoolean(1, soft);
            ps.setBigDecimal(2, total);
            ps.setString(3, PoolController.fixed(c, sheet, current.name(), LocalDate.parse(current.to())));
            ps.setLong(4, current.id());
            ps.setString(5, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("the period is already closed");
            }
        }
        Map<Long, String> personTotals = new LinkedHashMap<>();
        Map<Long, String> personCarried = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, total, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : byPerson.entrySet()) {
                BigDecimal personCarry = carried.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2))
                        .add(opening.getOrDefault(e.getKey(), BigDecimal.ZERO));
                ps.setLong(1, current.id());
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue());
                ps.setBigDecimal(4, personCarry);
                ps.addBatch();
                personTotals.put(e.getKey(), ClaimController.money(e.getValue()));
                personCarried.put(e.getKey(), ClaimController.money(personCarry));
            }
            ps.executeBatch();
        }
        String fixed = ClaimController.money(total);
        String line = Audit.change(soft ? "PERIOD_SOFT_CLOSED" : "PERIOD_CLOSED", sheet, user, "period=" + current.name(), "total=" + fixed);
        if (auto) {
            line += " auto=yes";
        }
        return new Closed(new Period(current.id(), current.name(), current.from(), current.to(), true, fixed, personTotals, personCarried, soft, current.cap(),
                OpeningController.openings(c, current.id()), current.locked()), line);
    }

    /**
     * After the sheet's today is changed to {@code today} (within its transaction): close every open
     * period whose to-date plus the grace days is before it, by to-date, as a close by hand would.
     * Returns their PERIOD_CLOSED lines, in order; none when the grace days are blank.
     */
    static List<String> autoClose(Connection c, String sheet, String user, LocalDate today) throws SQLException {
        List<String> lines = new ArrayList<>();
        Integer grace = SettingsController.graceDays(c, sheet);
        if (grace == null) {
            return lines;
        }
        List<Period> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " FROM period WHERE sheet_id = ? AND closed = FALSE AND DATEADD(DAY, ?, to_date) < ? ORDER BY to_date")) {
            ps.setString(1, sheet);
            ps.setInt(2, grace);
            ps.setDate(3, java.sql.Date.valueOf(today));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.add(period(rs));
                }
            }
        }
        for (Period p : due) {
            lines.add(fix(c, sheet, user, p, true, false).line());
        }
        return lines;
    }

    /** POST /api/sheets/{id}/periods/{periodId}/reopen — reopen a closed period (stewards only). */
    public static void reopen(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        Period period = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            SettingsController.refuseUnlessAllowed(c, sheet, user, "reopen");
            Period current;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM period WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, periodId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such period on this sheet");
                    }
                    current = period(rs);
                }
            }
            if (!current.closed()) {
                throw new ConflictResponse("the period is not closed");
            }
            if (current.locked()) {
                throw new HttpResponseException(HttpStatus.LOCKED.getCode(), "the period is locked");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET closed = FALSE, soft = FALSE, closed_total = NULL, pools_fixed = NULL WHERE id = ? AND sheet_id = ? AND closed = TRUE AND NOT locked")) {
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
            Audit.recordAndCommit(c, Audit.change("PERIOD_REOPENED", sheet, user, "period=" + current.name()));
            return new Period(current.id(), current.name(), current.from(), current.to(), false, null, Map.of(), Map.of(), false, current.cap(),
                    OpeningController.openings(c, current.id()));
        });
        ctx.json(period);
    }

    /** POST /api/sheets/{id}/periods/{periodId}/lock — a steward locks a period; locking a locked one is refused (409). */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /** POST /api/sheets/{id}/periods/{periodId}/unlock — a steward unlocks a locked period; else refused (409). */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    /**
     * Lock or unlock a period, by a steward only (anyone else is refused, 403). Writes PERIOD_LOCKED
     * or PERIOD_UNLOCKED. Answers the period as it now stands.
     */
    private static void setLocked(Context ctx, boolean lock) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        Period period = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, sheet, user))) {
                throw new ForbiddenResponse("only a steward may " + (lock ? "lock" : "unlock") + " a period");
            }
            String name;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name, locked FROM period WHERE id = ? AND sheet_id = ?")) {
                ps.setLong(1, periodId);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("no such period on this sheet");
                    }
                    name = rs.getString(1);
                    if (rs.getBoolean(2) == lock) {
                        throw new ConflictResponse(lock ? "the period is already locked" : "the period is not locked");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET locked = ? WHERE id = ? AND sheet_id = ?")) {
                ps.setBoolean(1, lock);
                ps.setLong(2, periodId);
                ps.setString(3, sheet);
                ps.executeUpdate();
            }
            Period saved = one(c, sheet, periodId);
            Audit.recordAndCommit(c, Audit.change(lock ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED", sheet, user, "period=" + name));
            return saved;
        });
        ctx.json(period);
    }

    /** One period of the sheet as the list shows it, with its fixed figures and openings. */
    private static Period one(Connection c, String sheet, long periodId) throws SQLException {
        Period p;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLUMNS + " FROM period WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, periodId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                p = period(rs);
            }
        }
        Map<Long, String> totals = new LinkedHashMap<>();
        Map<Long, String> carried = new LinkedHashMap<>();
        if (p.closed()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT person_id, total, carried FROM period_person_total WHERE period_id = ?")) {
                ps.setLong(1, periodId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        totals.put(rs.getLong(1), ClaimController.money(rs.getBigDecimal(2)));
                        carried.put(rs.getLong(1), ClaimController.money(rs.getBigDecimal(3)));
                    }
                }
            }
        }
        return new Period(p.id(), p.name(), p.from(), p.to(), p.closed(), p.closedTotal(), totals, carried, p.soft(), p.cap(),
                OpeningController.openings(c, periodId), p.locked());
    }

    /** Refuse (423) a change to a claim whose due-by ({@code date}) is inside a closed period of the sheet. */
    static void refuseIfClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed AND NOT soft AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(date));
            ps.setDate(3, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new HttpResponseException(HttpStatus.LOCKED.getCode(), "the period " + rs.getString(1) + " is closed");
                }
            }
        }
    }

    /**
     * Refuse (422) opening a claim of the person whose due-by ({@code dueBy}) is inside a period of
     * the sheet with a cap, when the person already has that many OPEN or PENDING claims in it.
     */
    static void refuseIfCapped(Connection c, String sheet, long personId, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, p.open_cap, (SELECT COUNT(*) FROM claim k WHERE k.sheet_id = p.sheet_id AND k.person_id = ? "
                        + "AND k.status IN ('OPEN', 'PENDING') AND k.due_by BETWEEN p.from_date AND p.to_date) "
                        + "FROM period p WHERE p.sheet_id = ? AND p.open_cap IS NOT NULL AND p.from_date <= ? AND p.to_date >= ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, java.sql.Date.valueOf(dueBy));
            ps.setDate(4, java.sql.Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(3) >= rs.getInt(2)) {
                    throw new HttpResponseException(422, "the period " + rs.getString(1) + " allows at most "
                            + rs.getInt(2) + " open claims per person");
                }
            }
        }
    }

    /** Whether the date is inside a soft-closed period of the sheet (a claim added with its due-by there is a late entry). */
    static boolean inSoftClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND closed AND soft AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, java.sql.Date.valueOf(date));
            ps.setDate(3, java.sql.Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static LocalDate date(String text, String field) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(field + " must be a date (yyyy-mm-dd)");
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
