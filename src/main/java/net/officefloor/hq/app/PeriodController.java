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
     * was fixed before carried figures were). {@code openings} each person's opening balance pasted for
     * it, summed, by person id (a person missing: none); it adds to their live carried figure.
     * {@code locked} tells whether a steward has locked it: a locked period cannot be reopened.
     */
    public record Period(String name, String from, String to, boolean closed, String closedTotal,
            Map<String, String> closedDue, boolean soft, Integer cap, Map<String, String> closedCarried,
            Map<String, String> openings, boolean locked) {
        Period(String name, String from, String to, boolean closed, String closedTotal,
                Map<String, String> closedDue, boolean soft, Integer cap, Map<String, String> closedCarried,
                Map<String, String> openings) {
            this(name, from, to, closed, closedTotal, closedDue, soft, cap, closedCarried, openings, false);
        }
    }

    /** Each person's opening balances pasted for the period, summed, by person id. */
    static Map<String, String> openings(Connection c, long periodId) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, SUM(amount) FROM period_opening WHERE period_id = ? GROUP BY person_id ORDER BY person_id")) {
            ps.setLong(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(Long.toString(rs.getLong(1)), ClaimController.money(rs.getBigDecimal(2)));
                }
            }
        }
        return out;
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
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(all(c, sheet));
        }
    }

    /** The sheet's periods as sent to the screen, by from-date. */
    private static List<Period> all(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, from_date, to_date, closed, closed_total, id, soft, claim_cap, locked FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    boolean closed = rs.getBoolean(4);
                    boolean soft = rs.getBoolean(7);
                    long id = rs.getLong(6);
                    out.add(new Period(rs.getString(1), rs.getDate(2).toLocalDate().toString(),
                            rs.getDate(3).toLocalDate().toString(), closed,
                            ClaimController.money(rs.getBigDecimal(5)),
                            closed || soft ? closedDue(c, id) : null, soft,
                            rs.getObject(8, Integer.class), closed || soft ? closedCarried(c, id) : null,
                            openings(c, id), rs.getBoolean(9)));
                }
            }
        }
        return out;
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
            return new Period(name, from.toString(), to.toString(), false, null, null, false, cap, null, Map.of());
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
            // A generate is a bulk action: a viewer's goes through with nothing made.
            if (RoleController.viewer(c, sheet, by)) {
                return new Generated(0, List.of());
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

    /** The answer to a rollover: how many periods of the new year were made, and the sheet's periods as stored now. */
    public record RolledOver(int made, List<Period> periods) {
    }

    /**
     * POST /api/sheets/{id}/periods/rollover — rolls fiscal year {@code year} over: makes the twelve
     * periods of the next fiscal year exactly as {@link #generateFy} does, then adds each person's open
     * figure at the end of the old year's last period (the figures of their claims that count, due by a
     * date in a period of the old year, OPEN or PENDING at that period's end) to their carried figure for
     * the new year's first period (only when this rollover made that period), writing OPENING_SET for each,
     * records the rollover (so the last one can be undone) and writes ROLLOVER, then soft-closes every period
     * of the old year still open, in start-date order, writing PERIOD_SOFT_CLOSED for each. A steward only
     * (403 for anyone else); a year that is not four digits is refused (400), as is one with no periods (409).
     */
    public static void rollover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        GenerateFyInput body = ctx.bodyAsClass(GenerateFyInput.class);
        String raw = body == null || body.year() == null ? "" : body.year().trim();
        if (!raw.matches("\\d{4}")) {
            throw new BadRequestResponse("The fiscal year must be yyyy");
        }
        int year = Integer.parseInt(raw);
        RolledOver out = Audit.held(() -> Database.transaction(c -> {
            Rollup.before(c, sheet);
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only a steward may roll the year over");
            }
            YearMonth oldFirst = YearMonth.of(year, SettingController.fiscalStartMonth(c, sheet));
            LocalDate oldFrom = oldFirst.atDay(1);
            LocalDate oldTo = oldFirst.plusMonths(11).atEndOfMonth();
            LocalDate lastTo = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT MAX(to_date) FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ?")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(oldFrom));
                ps.setDate(3, Date.valueOf(oldTo));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getDate(1) != null) {
                        lastTo = rs.getDate(1).toLocalDate();
                    }
                }
            }
            if (lastTo == null) {
                throw new ConflictResponse("FY" + year + " has no periods");
            }
            Map<Long, BigDecimal> open = Rollup.openAtYearEnd(c, sheet, oldFrom, oldTo, lastTo);
            YearMonth newFirst = oldFirst.plusMonths(12);
            LocalDate newFrom = newFirst.atDay(1);
            LocalDate newTo = newFirst.plusMonths(11).atEndOfMonth();
            Generated made = monthly(c, sheet, by, newFrom, newTo);
            long rolloverId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO rollover (sheet_id, fy, made_by, made_on) VALUES (?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setInt(2, year);
                ps.setString(3, by);
                ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    rolloverId = keys.getLong(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET rollover_id = ? WHERE sheet_id = ? AND name = ?")) {
                for (Period p : made.periods()) {
                    ps.setLong(1, rolloverId);
                    ps.setString(2, sheet);
                    ps.setString(3, p.name());
                    ps.executeUpdate();
                }
            }
            // Opening balances go only into a first period this rollover made itself.
            Long firstId = null;
            String firstName = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ? ORDER BY from_date LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(newFrom));
                ps.setDate(3, Date.valueOf(newTo));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        firstId = rs.getLong(1);
                        firstName = rs.getString(2);
                    }
                }
            }
            final String madeFirst = firstName;
            if (firstId != null && made.periods().stream().anyMatch(p -> p.name().equals(madeFirst))) {
                try (PreparedStatement people = c.prepareStatement(
                        "SELECT id, name FROM person WHERE sheet_id = ? AND merged_into IS NULL AND transferred_to IS NULL ORDER BY list_pos, id");
                        PreparedStatement ins = c.prepareStatement(
                                "INSERT INTO period_opening (sheet_id, period_id, person_id, amount, rollover_id) VALUES (?, ?, ?, ?, ?)")) {
                    people.setString(1, sheet);
                    try (ResultSet rs = people.executeQuery()) {
                        while (rs.next()) {
                            BigDecimal amount = open.get(rs.getLong(1));
                            if (amount == null || amount.signum() == 0) {
                                continue;
                            }
                            amount = amount.setScale(2, java.math.RoundingMode.HALF_UP);
                            ins.setString(1, sheet);
                            ins.setLong(2, firstId);
                            ins.setLong(3, rs.getLong(1));
                            ins.setBigDecimal(4, amount);
                            ins.setLong(5, rolloverId);
                            ins.executeUpdate();
                            Audit.change("OPENING_SET", sheet, by, "name=" + rs.getString(2), "period=" + firstName,
                                    "amount=" + ClaimController.money(amount));
                        }
                    }
                }
            }
            Audit.change("ROLLOVER", sheet, by, "fy=FY" + year, "periods=" + made.made());
            // Every period of the old year still open is soft-closed, in start-date order.
            record Open(long id, String name, LocalDate from, LocalDate to) {
            }
            List<Open> stillOpen = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? AND from_date >= ? AND from_date <= ?"
                            + " AND closed = FALSE AND soft = FALSE ORDER BY from_date, id")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(oldFrom));
                ps.setDate(3, Date.valueOf(oldTo));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        stillOpen.add(new Open(rs.getLong(1), rs.getString(2),
                                rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate()));
                    }
                }
            }
            for (Open p : stillOpen) {
                String shown = fixFigures(c, sheet, p.from(), p.to(), p.id(), true);
                Audit.change("PERIOD_SOFT_CLOSED", sheet, by, "period=" + p.name(), "total=" + shown);
            }
            return new RolledOver(made.made(), all(c, sheet));
        }));
        ctx.json(out);
    }

    /** The answer to undoing a rollover: the sheet's periods as stored now. */
    public record RolloverUndone(List<Period> periods) {
    }

    /**
     * POST /api/sheets/{id}/periods/rollover/undo — undoes the sheet's last rollover: removes the
     * periods it generated and the opening balances it set, and writes ROLLOVER_UNDONE. Refused (409)
     * when there is no rollover to undo (none, or the last one is already undone), when the sheet's
     * today is not the one it was made on, or when a claim now belongs to a period it generated; 403
     * for anyone but the steward who made it.
     */
    public static void undoRollover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        RolloverUndone out = Audit.held(() -> Database.transaction(c -> {
            Rollup.before(c, sheet);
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
                throw new ConflictResponse("The last rollover is already undone");
            }
            if (!madeBy.equals(by) || !RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only the steward who made the rollover may undo it");
            }
            if (!madeOn.equals(SheetController.today(c, sheet))) {
                throw new ConflictResponse("A rollover can be undone only on the day it was made");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM claim cl JOIN period p ON p.sheet_id = cl.sheet_id"
                            + " AND cl.due_by >= p.from_date AND cl.due_by <= p.to_date"
                            + " WHERE p.sheet_id = ? AND p.rollover_id = ? AND cl.status <> 'DELETED' LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        throw new ConflictResponse("A claim belongs to a period the rollover made");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM period_opening WHERE sheet_id = ? AND (rollover_id = ?"
                            + " OR period_id IN (SELECT id FROM period WHERE sheet_id = ? AND rollover_id = ?))")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.setString(3, sheet);
                ps.setLong(4, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM period WHERE sheet_id = ? AND rollover_id = ?")) {
                ps.setString(1, sheet);
                ps.setLong(2, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE rollover SET undone = TRUE WHERE id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
            Audit.change("ROLLOVER_UNDONE", sheet, by, "fy=FY" + fy);
            return new RolloverUndone(all(c, sheet));
        }));
        ctx.json(out);
    }

    /**
     * POST /api/sheets/{id}/periods/generate-quarters — makes the four calendar quarters of {@code year}
     * as periods named yyyy-Q1 to yyyy-Q4, each as the period form would add it; a quarter whose name is
     * taken or whose days overlap a period on the sheet is left out. A year that is not four digits is
     * refused (400).
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        GenerateFyInput body = ctx.bodyAsClass(GenerateFyInput.class);
        String raw = body == null || body.year() == null ? "" : body.year().trim();
        if (!raw.matches("\\d{4}")) {
            throw new BadRequestResponse("The year must be yyyy");
        }
        int year = Integer.parseInt(raw);
        Generated out = Database.transaction(c -> {
            Rollup.before(c, sheet);
            List<Period> made = new ArrayList<>();
            for (int q = 1; q <= 4; q++) {
                YearMonth first = YearMonth.of(year, q * 3 - 2);
                makeIfFree(c, sheet, by, year + "-Q" + q, first.atDay(1), first.plusMonths(2).atEndOfMonth(), made);
            }
            return new Generated(made.size(), made);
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
            makeIfFree(c, sheet, by, m.toString(), m.atDay(1), m.atEndOfMonth(), made);
        }
        return new Generated(made.size(), made);
    }

    /**
     * Adds the period {@code name} from {@code first} to {@code last} as the period form would (no cap),
     * appending it to {@code made}; leaves it out when its name is taken or its days overlap a period
     * on the sheet.
     */
    private static void makeIfFree(Connection c, String sheet, String by, String name, LocalDate first,
            LocalDate last, List<Period> made) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND (name = ? OR (from_date <= ? AND to_date >= ?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setDate(3, Date.valueOf(last));
            ps.setDate(4, Date.valueOf(first));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return;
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
        made.add(new Period(name, first.toString(), last.toString(), false, null, null, false, null, null, Map.of()));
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
            return new Period(name, from.toString(), to.toString(), true, shown, closedDue(c, periodId), false, cap, closedCarried(c, periodId), openings(c, periodId));
        });
        ctx.json(find(sheet, name));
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
            return new Period(name, from.toString(), to.toString(), false, shown, closedDue(c, periodId), true, cap, closedCarried(c, periodId), openings(c, periodId));
        });
        ctx.json(find(sheet, name));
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
                    "SELECT from_date, to_date, closed, id, soft, claim_cap, locked FROM period WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such period");
                    }
                    if (!rs.getBoolean(3) && !rs.getBoolean(5)) {
                        throw new ConflictResponse("The period is not closed");
                    }
                    if (rs.getBoolean("locked")) {
                        throw new ConflictResponse("The period is locked");
                    }
                    from = rs.getDate(1).toLocalDate();
                    to = rs.getDate(2).toLocalDate();
                    periodId = rs.getLong(4);
                    cap = rs.getObject("claim_cap", Integer.class);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET closed = FALSE, soft = FALSE, closed_total = NULL, closed_pools = NULL WHERE sheet_id = ? AND name = ?"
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
            return new Period(name, from.toString(), to.toString(), false, null, null, false, cap, null, openings(c, periodId));
        });
        ctx.json(reopened);
    }

    /** The period of the sheet named {@code name} as sent to the screen; 404 when there is none. */
    private static Period find(String sheet, String name) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return all(c, sheet).stream().filter(p -> p.name().equals(name)).findFirst()
                    .orElseThrow(() -> new NotFoundResponse("No such period"));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/lock — locks a period, so it cannot be reopened, and writes
     * PERIOD_LOCKED; a steward only (403 for anyone else), refused (409) when it is already locked,
     * 404 when there is no such period.
     */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/unlock — unlocks a locked period and writes
     * PERIOD_UNLOCKED; a steward only (403 for anyone else), refused (409) when it is not locked,
     * 404 when there is no such period.
     */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    private static void setLocked(Context ctx, boolean locked) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String name = ctx.pathParam("name");
        String by = SessionController.user(ctx);
        Database.transaction(c -> {
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, sheet, by))) {
                throw new ForbiddenResponse("Only a steward may " + (locked ? "lock" : "unlock") + " a period");
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT locked FROM period WHERE sheet_id = ? AND name = ?")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundResponse("No such period");
                    }
                    if (rs.getBoolean(1) == locked) {
                        throw new ConflictResponse(locked ? "The period is already locked" : "The period is not locked");
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET locked = ? WHERE sheet_id = ? AND name = ? AND locked = ?")) {
                ps.setBoolean(1, locked);
                ps.setString(2, sheet);
                ps.setString(3, name);
                ps.setBoolean(4, !locked);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The period was changed by someone else");
                }
            }
            Audit.change(locked ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED", sheet, by, "period=" + name);
            return null;
        });
        ctx.json(find(sheet, name));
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
     * by a soft close, together with every pool member's cut as it stands now (see
     * {@link PoolController#fixedNow}), and marks it closed, or soft-closed when {@code soft}; returns
     * its total as shown.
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
            java.util.Set<Long> ids = new java.util.TreeSet<>(dues.keySet());
            ids.addAll(carried.keySet());
            for (Long id : ids) {
                BigDecimal due = dues.getOrDefault(id, BigDecimal.ZERO.setScale(2));
                total = total.add(due);
                ps.setLong(1, periodId);
                ps.setLong(2, id);
                ps.setBigDecimal(3, due);
                ps.setBigDecimal(4, carried.getOrDefault(id, BigDecimal.ZERO.setScale(2)));
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = ?, soft = ?, closed_total = ?, closed_pools = ? WHERE id = ? AND closed = FALSE")) {
            ps.setBoolean(1, !soft);
            ps.setBoolean(2, soft);
            ps.setBigDecimal(3, total);
            ps.setString(4, PoolController.fixedNow(c, sheet));
            ps.setLong(5, periodId);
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

    /** The body of an openings paste: lines of {@code name,period,amount}. */
    public record OpeningsInput(String text) {
    }

    /** What an openings paste did: how many lines went through, and the sheet's periods as stored now. */
    public record OpeningsImported(int count, List<Period> periods) {
    }

    private static final java.util.regex.Pattern AMOUNT = java.util.regex.Pattern.compile("\\d+\\.\\d{2}");

    /**
     * POST /api/sheets/{id}/openings-import — per pasted line of {@code name,period,amount} (a person on
     * the sheet by name or alias, a period on the sheet by name, an amount of two decimals, 0.00 or
     * more): adds the amount to the person's carried figure for that period, writing OPENING_SET. Every
     * line is checked first; when any fails nothing is stored and nothing is written to the audit file.
     */
    public static void importOpenings(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        OpeningsInput body = ctx.bodyAsClass(OpeningsInput.class);
        String text = body == null || body.text() == null ? "" : body.text();
        List<String[]> lines = new ArrayList<>();
        for (String raw : text.split("\\r?\\n")) {
            if (raw.isBlank()) {
                continue;
            }
            String[] parts = raw.split(",", -1);
            if (parts.length != 3) {
                throw new BadRequestResponse("Each line must be name,period,amount");
            }
            for (int i = 0; i < 3; i++) {
                parts[i] = parts[i].trim();
            }
            if (parts[0].isEmpty() || parts[1].isEmpty() || !AMOUNT.matcher(parts[2]).matches()) {
                throw new BadRequestResponse("Each line must be name,period,amount (two decimals, 0.00 or more)");
            }
            lines.add(parts);
        }
        if (lines.isEmpty()) {
            throw new BadRequestResponse("Paste at least one line of name,period,amount");
        }
        OpeningsImported done = Audit.held(() -> Database.transaction(c -> {
            Rollup.before(c, sheet); // 404 when the sheet does not exist; locks it for the whole paste
            List<PersonController.Person> people = new ArrayList<>();
            List<Long> periodIds = new ArrayList<>();
            for (String[] line : lines) {
                PersonController.Person person = PersonController.byName(c, sheet, line[0]);
                if (person == null) {
                    throw new BadRequestResponse("No person " + line[0] + " on the sheet");
                }
                Long periodId = null;
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM period WHERE sheet_id = ? AND name = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, line[1]);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            periodId = rs.getLong(1);
                        }
                    }
                }
                if (periodId == null) {
                    throw new BadRequestResponse("No period " + line[1] + " on the sheet");
                }
                people.add(person);
                periodIds.add(periodId);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period_opening (sheet_id, period_id, person_id, amount) VALUES (?, ?, ?, ?)")) {
                for (int i = 0; i < lines.size(); i++) {
                    BigDecimal amount = new BigDecimal(lines.get(i)[2]);
                    ps.setString(1, sheet);
                    ps.setLong(2, periodIds.get(i));
                    ps.setLong(3, people.get(i).id());
                    ps.setBigDecimal(4, amount);
                    ps.executeUpdate();
                    Audit.change("OPENING_SET", sheet, by, "name=" + people.get(i).name(), "period=" + lines.get(i)[1],
                            "amount=" + ClaimController.money(amount));
                }
            }
            return new OpeningsImported(lines.size(), all(c, sheet));
        }));
        ctx.status(201).json(done);
    }
}
