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
 * The sheet's periods: a name (unique on the sheet) and a from and to date, both inclusive. No two
 * periods on a sheet overlap. A claim belongs to the period whose dates contain its due-by (as fixed when it was created), or to none.
 */
public final class PeriodController {

    private PeriodController() {
    }

    public record PeriodInput(String name, String from, String to, String cap) {
    }

    /**
     * A period as sent to the screen; {@code from} and {@code to} are yyyy-mm-dd. {@code closedTotal}
     * is the due-total fixed when it was closed (two decimals), or null while it is open;
     * {@code closedDue} each person's due-total for it fixed when it was closed, by person id (a
     * person missing from it was added later: 0.00), or null while it is open. {@code soft} tells
     * whether it is soft-closed: its figures are fixed as for a closed one, but its claims can still
     * change ({@code closed} is false). {@code cap} is the most OPEN or PENDING claims a person may
     * have in it, or null for no cap. {@code closedCarried} each person's carried figure for it fixed
     * with {@code closedDue} (a person missing from it: 0.00), or null while it is open (or when it
     * was fixed before carried figures were).
     */
    public record Period(String name, String from, String to, boolean closed, String closedTotal,
            Map<String, String> closedDue, boolean soft, Integer cap, Map<String, String> closedCarried) {
    }

    /** Each person's carried figure fixed when the period was closed, by person id; null when it kept none. */
    private static Map<String, String> closedCarried(Connection c, long periodId) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, carried FROM period_person_due WHERE period_id = ? ORDER BY person_id")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal carried = rs.getBigDecimal(2);
                    if (carried == null) {
                        return null;
                    }
                    out.put(Long.toString(rs.getLong(1)), ClaimController.money(carried));
                }
            }
        }
        return out;
    }

    /** Each person's due-total fixed when the period was closed, by person id. */
    private static Map<String, String> closedDue(Connection c, long periodId) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, due FROM period_person_due WHERE period_id = ? ORDER BY person_id")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(Long.toString(rs.getLong(1)), ClaimController.money(rs.getBigDecimal(2)));
                }
            }
        }
        return out;
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Period> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, closed_total, id, soft, claim_cap FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    boolean closed = rs.getBoolean(4);
                    boolean soft = rs.getBoolean(7);
                    out.add(new Period(rs.getString(1), rs.getDate(2).toLocalDate().toString(),
                            rs.getDate(3).toLocalDate().toString(), closed,
                            ClaimController.money(rs.getBigDecimal(5)),
                            closed || soft ? closedDue(c, rs.getLong(6)) : null, soft,
                            rs.getObject(8, Integer.class), closed || soft ? closedCarried(c, rs.getLong(6)) : null));
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/periods — adds a period; refused when its name is taken or it overlaps another. */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        PeriodInput body = ctx.bodyAsClass(PeriodInput.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Type the period's name");
        }
        LocalDate from = date(body.from(), "from");
        LocalDate to = date(body.to(), "to");
        if (to.isBefore(from)) {
            throw new BadRequestResponse("The to-date must be on or after the from-date");
        }
        Integer cap = cap(body.cap());
        Period added = Database.transaction(c -> {
            // Locks the sheet's row (404 when there is none), so periods are added one at a time.
            Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name FROM period WHERE sheet_id = ? AND (name = ? OR (from_date <= ? AND to_date >= ?))")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(to));
                ps.setDate(4, Date.valueOf(from));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse(rs.getString(1).equals(name)
                                ? "A period with that name is already on the sheet"
                                : "The period overlaps " + rs.getString(1));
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
            if (cap == null) {
                Audit.change("PERIOD_ADDED", sheet, by, "period=" + name, "from=" + from, "to=" + to);
            } else {
                Audit.change("PERIOD_ADDED", sheet, by, "period=" + name, "from=" + from, "to=" + to, "cap=" + cap);
            }
            return new Period(name, from.toString(), to.toString(), false, null, null, false, cap, null);
        });
        ctx.status(201).json(added);
    }

    public record GenerateInput(String from, String to) {
    }

    /** The answer to a generate: how many periods were made, and those periods. */
    public record Generated(int made, List<Period> periods) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate — makes one period per calendar month from the from-date's
     * month to the to-date's month, each from the first to the last day of its month and named yyyy-mm;
     * a month whose name is taken or whose days overlap a period on the sheet is left out. A blank date
     * is the sheet's today; a to-date before the from-date is refused (400).
     */
    public static void generate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        GenerateInput body = ctx.bodyAsClass(GenerateInput.class);
        String rawFrom = body == null ? null : body.from();
        String rawTo = body == null ? null : body.to();
        Generated out = Database.transaction(c -> {
            Rollup.before(c, sheet);
            LocalDate today = null;
            if (rawFrom == null || rawFrom.isBlank() || rawTo == null || rawTo.isBlank()) {
                today = SheetController.today(c, sheet);
            }
            LocalDate from = rawFrom == null || rawFrom.isBlank() ? today : date(rawFrom, "from");
            LocalDate to = rawTo == null || rawTo.isBlank() ? today : date(rawTo, "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("The to-date must be on or after the from-date");
            }
            return monthly(c, sheet, by, from, to);
        });
        ctx.json(out);
    }

    public record GenerateFyInput(String year) {
    }

    /**
     * POST /api/sheets/{id}/periods/generate-fy — makes the twelve monthly periods of fiscal year
     * {@code year} (FY<yyyy>: the one whose first day, the first of the sheet's fiscal start month, falls
     * in that calendar year) exactly as {@link #generate} does; a year that is not four digits is refused (400).
     */
    public static void generateFy(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        GenerateFyInput body = ctx.bodyAsClass(GenerateFyInput.class);
        String raw = body == null || body.year() == null ? "" : body.year().trim();
        if (!raw.matches("\\d{4}")) {
            throw new BadRequestResponse("The fiscal year must be yyyy");
        }
        int year = Integer.parseInt(raw);
        Generated out = Database.transaction(c -> {
            Rollup.before(c, sheet);
            YearMonth first = YearMonth.of(year, SettingController.fiscalStartMonth(c, sheet));
            return monthly(c, sheet, by, first.atDay(1), first.plusMonths(11).atEndOfMonth());
        });
        ctx.json(out);
    }

    /**
     * Makes one period per calendar month from {@code from}'s month to {@code to}'s month, each from the
     * first to the last day of its month and named yyyy-mm, leaving out a month whose name is taken or
     * whose days overlap a period on the sheet.
     */
    private static Generated monthly(Connection c, String sheet, String by, LocalDate from, LocalDate to)
            throws SQLException {
        List<Period> made = new ArrayList<>();
        for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)); m = m.plusMonths(1)) {
            String name = m.toString();
            LocalDate first = m.atDay(1);
            LocalDate last = m.atEndOfMonth();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM period WHERE sheet_id = ? AND (name = ? OR (from_date <= ? AND to_date >= ?))")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(last));
                ps.setDate(4, Date.valueOf(first));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        continue;
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(first));
                ps.setDate(4, Date.valueOf(last));
                ps.executeUpdate();
            }
            Audit.change("PERIOD_ADDED", sheet, by, "period=" + name, "from=" + first, "to=" + last);
            made.add(new Period(name, first.toString(), last.toString(), false, null, null, false, null, null));
        }
        return new Generated(made.size(), made);
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/close — closes a period, fixing its due-total as it is now;
     * refused (409) when it is already closed, 404 when there is no such period.
     */
    public static void close(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String name = ctx.pathParam("name");
        String by = SessionController.user(ctx);
        Period closed = Database.transaction(c -> {
            Rollup.before(c, sheet);
            if (!RoleController.allowed(c, sheet, by, "close")) {
                throw new ForbiddenResponse("Your role may not close a period");
            }
            LocalDate from;
            LocalDate to;
            long periodId;
            Integer cap;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT from_date, to_date, closed, id, claim_cap FROM period WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such period");
                    }
                    if (rs.getBoolean(3)) {
                        throw new ConflictResponse("The period is already closed");
                    }
                    from = rs.getDate(1).toLocalDate();
                    to = rs.getDate(2).toLocalDate();
                    periodId = rs.getLong(4);
                    cap = rs.getObject("claim_cap", Integer.class);
                }
            }
            String shown = fix(c, sheet, by, name, from, to, periodId, false);
            return new Period(name, from.toString(), to.toString(), true, shown, closedDue(c, periodId), false, cap, closedCarried(c, periodId));
        });
        ctx.json(closed);
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/soft-close — soft-closes an open period, fixing its due-total
     * and each person's figure for it as they are now, while its claims can still change; refused (403)
     * for a role that may not close a period, (409) when it is already closed or soft-closed, 404 when
     * there is no such period.
     */
    public static void softClose(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String name = ctx.pathParam("name");
        String by = SessionController.user(ctx);
        Period soft = Database.transaction(c -> {
            Rollup.before(c, sheet);
            if (!RoleController.allowed(c, sheet, by, "close")) {
                throw new ForbiddenResponse("Your role may not close a period");
            }
            LocalDate from;
            LocalDate to;
            long periodId;
            Integer cap;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT from_date, to_date, closed, id, soft, claim_cap FROM period WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such period");
                    }
                    if (rs.getBoolean(3) || rs.getBoolean(5)) {
                        throw new ConflictResponse("The period is already closed");
                    }
                    from = rs.getDate(1).toLocalDate();
                    to = rs.getDate(2).toLocalDate();
                    periodId = rs.getLong(4);
                    cap = rs.getObject("claim_cap", Integer.class);
                }
            }
            String shown = fixFigures(c, sheet, from, to, periodId, true);
            Audit.change("PERIOD_SOFT_CLOSED", sheet, by, "period=" + name, "total=" + shown);
            return new Period(name, from.toString(), to.toString(), false, shown, closedDue(c, periodId), true, cap, closedCarried(c, periodId));
        });
        ctx.json(soft);
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/reopen — reopens a closed period, so its due-total is live
     * again; a steward only (403 for anyone else), refused (409) when it is not closed, 404 when there
     * is no such period.
     */
    public static void reopen(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String name = ctx.pathParam("name");
        String by = SessionController.user(ctx);
        Period reopened = Database.transaction(c -> {
            Rollup.before(c, sheet);
            if (!RoleController.allowed(c, sheet, by, "reopen")) {
                throw new ForbiddenResponse("Your role may not reopen a period");
            }
            LocalDate from;
            LocalDate to;
            long periodId;
            Integer cap;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT from_date, to_date, closed, id, soft, claim_cap FROM period WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such period");
                    }
                    if (!rs.getBoolean(3) && !rs.getBoolean(5)) {
                        throw new ConflictResponse("The period is not closed");
                    }
                    from = rs.getDate(1).toLocalDate();
                    to = rs.getDate(2).toLocalDate();
                    periodId = rs.getLong(4);
                    cap = rs.getObject("claim_cap", Integer.class);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET closed = FALSE, soft = FALSE, closed_total = NULL WHERE sheet_id = ? AND name = ?"
                            + " AND (closed = TRUE OR soft = TRUE)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The period was changed by someone else");
                }
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_due WHERE period_id = ?")) {
                ps.setLong(1, periodId);
                ps.executeUpdate();
            }
            Audit.change("PERIOD_REOPENED", sheet, by, "period=" + name);
            return new Period(name, from.toString(), to.toString(), false, null, null, false, cap, null);
        });
        ctx.json(reopened);
    }

    /**
     * Closes an open or soft-closed period, fixing each person's due-total for it afresh as it is now
     * (the period's own is their sum), and writes PERIOD_CLOSED ({@code auto=yes} at its end when closed
     * by a today change); returns the period's total as shown.
     */
    private static String fix(Connection c, String sheet, String by, String name, LocalDate from, LocalDate to,
            long periodId, boolean auto) throws SQLException {
        String shown = fixFigures(c, sheet, from, to, periodId, false);
        if (auto) {
            Audit.change("PERIOD_CLOSED", sheet, by, "period=" + name, "total=" + shown, "auto=yes");
        } else {
            Audit.change("PERIOD_CLOSED", sheet, by, "period=" + name, "total=" + shown);
        }
        return shown;
    }

    /**
     * Fixes each person's due-total and carried figure for a period that is not closed as they are now, replacing any fixed
     * by a soft close, and marks it closed, or soft-closed when {@code soft}; returns its total as shown.
     */
    private static String fixFigures(Connection c, String sheet, LocalDate from, LocalDate to, long periodId,
            boolean soft) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_due WHERE period_id = ?")) {
            ps.setLong(1, periodId);
            ps.executeUpdate();
        }
        Map<Long, BigDecimal> dues = Rollup.dueBetweenByPerson(c, sheet, from, to);
        Map<Long, BigDecimal> carried = Rollup.carriedByPerson(c, sheet, from, to);
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_due (period_id, person_id, due, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : dues.entrySet()) {
                total = total.add(e.getValue());
                ps.setLong(1, periodId);
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue());
                ps.setBigDecimal(4, carried.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2)));
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = ?, soft = ?, closed_total = ? WHERE id = ? AND closed = FALSE")) {
            ps.setBoolean(1, !soft);
            ps.setBoolean(2, soft);
            ps.setBigDecimal(3, total);
            ps.setLong(4, periodId);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The period was changed by someone else");
            }
        }
        return ClaimController.money(total);
    }

    /**
     * After the sheet's today is set to {@code today}: closes every open period whose to-date plus the
     * sheet's grace days is before it, in order of their to-dates; nothing when grace days are off. A
     * soft-closed period keeps the figures fixed at its soft close until it is closed by hand.
     */
    static void autoClose(Connection c, String sheet, String by, LocalDate today) throws SQLException {
        Integer grace = SettingController.graceDays(c, sheet);
        if (grace == null) {
            return;
        }
        record Due(long id, String name, LocalDate from, LocalDate to) {
        }
        List<Due> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND NOT closed AND NOT soft ORDER BY to_date")) {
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
        for (Due p : due) {
            fix(c, sheet, by, p.name(), p.from(), p.to(), p.id(), true);
        }
    }

    /** Refuses (409) a change to a claim due by {@code date} when a closed period on the sheet contains it. */
    static void requireOpen(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("The claim's due-by is in the closed period " + rs.getString(1));
                }
            }
        }
    }

    /** Whether a soft-closed period on the sheet contains {@code date}. */
    static boolean softClosed(Connection c, String sheet, LocalDate date) throws SQLException {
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

    /** A period's cap as typed: blank for none, else a whole number of at least 1 (400 otherwise). */
    private static Integer cap(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (!s.matches("\\d{1,9}") || Integer.parseInt(s) < 1) {
            throw new BadRequestResponse("The cap must be a whole number of at least 1");
        }
        return Integer.parseInt(s);
    }

    /**
     * Refuses (409) opening a claim of the person due by {@code dueBy} when the period holding it has a
     * cap and the person already has that many OPEN or PENDING claims due by a date in it.
     */
    static void requireUnderCap(Connection c, String sheet, long personId, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, p.claim_cap, (SELECT COUNT(*) FROM claim cl WHERE cl.sheet_id = p.sheet_id"
                        + " AND cl.person_id = ? AND cl.status IN ('OPEN', 'PENDING')"
                        + " AND cl.due_by BETWEEN p.from_date AND p.to_date)"
                        + " FROM period p WHERE p.sheet_id = ? AND p.claim_cap IS NOT NULL"
                        + " AND p.from_date <= ? AND p.to_date >= ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(dueBy));
            ps.setDate(4, Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(3) >= rs.getInt(2)) {
                    throw new ConflictResponse("The person already has " + rs.getInt(2)
                            + " open claims in the period " + rs.getString(1));
                }
            }
        }
    }

    private static LocalDate date(String raw, String which) {
        try {
            return LocalDate.parse(raw == null ? "" : raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + "-date must be yyyy-mm-dd");
        }
    }
}
