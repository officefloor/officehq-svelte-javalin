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
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The periods of a sheet: a name unique on the sheet and a from and to date, both inclusive. No two
 * periods of a sheet overlap.
 */
public final class PeriodController {

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private PeriodController() {
    }

    /** GET /api/sheets/{id}/periods — every period on the sheet, earliest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Map<String, Object>> periods = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, from_date, to_date, closed, closed_total, soft_closed, claim_cap, locked FROM period WHERE sheet_id = ? "
                                + "ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                            rs.getDate(4).toLocalDate(), rs.getBoolean(5), rs.getBigDecimal(6), rs.getBoolean(7),
                            (Integer) rs.getObject(8), rs.getBoolean(9)));
                }
            }
            Map<Long, Map<String, String>> fixed = new LinkedHashMap<>();
            Map<Long, Map<String, String>> fixedCarried = new LinkedHashMap<>();
            try (PreparedStatement fps = c.prepareStatement(
                    "SELECT t.period_id, t.person_id, t.due, t.carried FROM period_person_total t "
                            + "JOIN period p ON p.id = t.period_id WHERE p.sheet_id = ? ORDER BY t.person_id")) {
                fps.setString(1, sheet);
                try (ResultSet rs = fps.executeQuery()) {
                    while (rs.next()) {
                        fixed.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                .put(Long.toString(rs.getLong(2)), rs.getBigDecimal(3).setScale(2).toPlainString());
                        BigDecimal carried = rs.getBigDecimal(4);
                        if (carried != null) {
                            fixedCarried.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                    .put(Long.toString(rs.getLong(2)), carried.setScale(2).toPlainString());
                        }
                    }
                }
            }
            Map<Long, Map<String, String>> openings = new LinkedHashMap<>();
            try (PreparedStatement ops = c.prepareStatement(
                    "SELECT period_id, person_id, amount FROM period_opening WHERE sheet_id = ? ORDER BY person_id")) {
                ops.setString(1, sheet);
                try (ResultSet rs = ops.executeQuery()) {
                    while (rs.next()) {
                        openings.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                                .put(Long.toString(rs.getLong(2)), rs.getBigDecimal(3).setScale(2).toPlainString());
                    }
                }
            }
            for (Map<String, Object> p : periods) {
                p.put("personOpening", openings.getOrDefault((Long) p.get("id"), Map.of()));
                if (Boolean.TRUE.equals(p.get("closed")) || Boolean.TRUE.equals(p.get("soft"))) {
                    p.put("personTotals", fixed.getOrDefault((Long) p.get("id"), Map.of()));
                    p.put("personCarried", fixedCarried.getOrDefault((Long) p.get("id"), Map.of()));
                }
            }
        }
        ctx.json(periods);
    }

    /**
     * POST /api/sheets/{id}/periods {name, from, to} — adds a period. Refused (400) when a field is
     * missing or bad or from is after to, and (409) when the name is in use or the dates overlap
     * another period of the sheet.
     */
    public static void add(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("The name is too long");
        }
        LocalDate from = date(text(body.get("from")), "from");
        LocalDate to = date(text(body.get("to")), "to");
        if (from.isAfter(to)) {
            throw new BadRequestResponse("The from-date must be on or before the to-date");
        }
        // The cap on each person's OPEN or PENDING claims in the period: a whole number from 1, or blank.
        String capText = text(body.get("cap"));
        Integer cap = null;
        if (!capText.isEmpty()) {
            if (!capText.matches("\\d{1,6}") || Integer.parseInt(capText) < 1) {
                throw new BadRequestResponse("The cap must be a whole number of at least 1");
            }
            cap = Integer.parseInt(capText);
        }
        long id;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Locks the sheet row so two additions cannot both pass the checks below.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM period WHERE sheet_id = ? AND name = ?")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("That name is already in use on this sheet");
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
                            throw new ConflictResponse("The dates overlap another period");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date, claim_cap) VALUES (?, ?, ?, ?, ?)",
                        new String[] {"ID"})) {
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
                // Written only once the change has been accepted; committed after the record is kept.
                List<String> fields = new ArrayList<>(List.of("period=" + name, "from=" + from, "to=" + to));
                if (cap != null) {
                    fields.add("cap=" + cap);
                }
                Audit.change("PERIOD_ADDED", sheet, user, fields.toArray(new String[0]));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(period(id, name, from, to, false, null, false, cap));
    }

    /**
     * POST /api/sheets/{id}/periods/generate {from, to} — adds one period per calendar month from the
     * from-date's month to the to-date's month, each from the first to the last day of its month and
     * named yyyy-mm. A month whose name is in use, or whose days overlap a period of the sheet, is left
     * out; a viewer makes none. A blank date is the sheet's today. Refused (400) when a date is bad or to is before from.
     * Answers {made}: how many periods were added.
     */
    public static void generate(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String fromText = text(body.get("from"));
        String toText = text(body.get("to"));
        int made = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                LocalDate today = SheetController.today(c, sheet);
                LocalDate from = fromText.isEmpty() ? today : date(fromText, "from");
                LocalDate to = toText.isEmpty() ? today : date(toText, "to");
                if (to.isBefore(from)) {
                    throw new BadRequestResponse("The to-date must be on or after the from-date");
                }
                // A viewer may make no period: each month is skipped, as one in use would be.
                if (!SettingsController.isViewer(c, sheet, user)) {
                    made = generateMonths(c, sheet, user, YearMonth.from(from), YearMonth.from(to));
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("made", made));
    }

    /**
     * Adds one period per calendar month from {@code first} to {@code last} inside the caller's
     * transaction (the sheet row locked), named yyyy-mm, leaving out a month whose name is in use or
     * whose days overlap a period of the sheet. Answers how many were added.
     */
    private static int generateMonths(Connection c, String sheet, String user, YearMonth firstMonth,
            YearMonth lastMonth) throws SQLException {
        int made = 0;
        for (YearMonth m = firstMonth; !m.isAfter(lastMonth); m = m.plusMonths(1)) {
            if (generateOne(c, sheet, user, m.toString(), m.atDay(1), m.atEndOfMonth())) {
                made++;
            }
        }
        return made;
    }

    /**
     * Adds one generated period inside the caller's transaction (the sheet row locked), as the period
     * form would add it, unless its name is in use or its days overlap a period of the sheet. Answers
     * whether it was added.
     */
    private static boolean generateOne(Connection c, String sheet, String user, String name, LocalDate first,
            LocalDate last) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM period WHERE sheet_id = ? AND (name = ? OR (from_date <= ? AND to_date >= ?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            ps.setDate(3, Date.valueOf(last));
            ps.setDate(4, Date.valueOf(first));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return false;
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
        Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + first, "to=" + last);
        return true;
    }

    /**
     * POST /api/sheets/{id}/periods/generate-quarters {year} — adds the four calendar quarters of the
     * year, named {year}-Q1 to {year}-Q4, leaving out a quarter whose name is in use or whose days
     * overlap a period of the sheet. Refused (400) when the year is not a four-digit year. Answers
     * {made}.
     */
    public static void generateQuarters(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String yearText = text(body.get("year"));
        if (!yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("The year must be a year, yyyy");
        }
        int year = Integer.parseInt(yearText);
        int made = 0;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                for (int q = 1; q <= 4; q++) {
                    YearMonth first = YearMonth.of(year, q * 3 - 2);
                    if (generateOne(c, sheet, user, year + "-Q" + q, first.atDay(1),
                            first.plusMonths(2).atEndOfMonth())) {
                        made++;
                    }
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("made", made));
    }

    /**
     * POST /api/sheets/{id}/periods/generate-fy {year} — adds the twelve monthly periods of fiscal
     * year FY{year} (from the sheet's fiscal start month of that year), exactly as {@link #generate}
     * does. Refused (400) when the year is not a four-digit year. Answers {made}.
     */
    public static void generateFiscalYear(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String yearText = text(body.get("year"));
        if (!yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("The year must be a year, yyyy");
        }
        int year = Integer.parseInt(yearText);
        int made;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                YearMonth first = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
                made = generateMonths(c, sheet, user, first, first.plusMonths(11));
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("made", made));
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/close — closes a period, fixing its due-total at this
     * moment. Refused (409) when it is already closed.
     */
    public static void close(Context ctx) throws SQLException {
        close(ctx, false);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/soft-close — soft-closes an open period, fixing its
     * due-total and each person's figure at this moment while claims dated inside it stay changeable.
     * Refused (409) when it is already closed or soft-closed.
     */
    public static void softClose(Context ctx) throws SQLException {
        close(ctx, true);
    }

    private static void close(Context ctx, boolean soft) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        long id;
        try {
            id = Long.parseLong(ctx.pathParam("periodId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such period");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Locks the sheet row so no claim changes while the total is fixed.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                if (!SettingsController.allowed(c, sheet, user, "close")) {
                    throw new ForbiddenResponse("Your role may not close a period");
                }
                Map<String, Object> closed = closePeriod(c, sheet, user, id, false, soft);
                c.commit();
                ctx.json(closed);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Closes an open period inside the caller's transaction (the sheet row locked), fixing each
     * person's due and the period's total at this moment, and writes PERIOD_CLOSED ({@code auto=yes}
     * at its end when closed by the grace days). Refused (409) when it is already closed.
     */
    static Map<String, Object> closePeriod(Connection c, String sheet, String user, long id, boolean auto)
            throws SQLException {
        return closePeriod(c, sheet, user, id, auto, false);
    }

    /**
     * Closes (or, when {@code soft}, soft-closes) a period inside the caller's transaction. A
     * soft-closed period may be closed, fixing its figures afresh; a soft close needs an open period.
     */
    static Map<String, Object> closePeriod(Connection c, String sheet, String user, long id, boolean auto,
            boolean soft) throws SQLException {
        String name;
        LocalDate from;
        LocalDate to;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, from_date, to_date, closed, soft_closed FROM period WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such period");
                }
                if (rs.getBoolean(4) || (soft && rs.getBoolean(5))) {
                    throw new ConflictResponse("The period is already closed");
                }
                name = rs.getString(1);
                from = rs.getDate(2).toLocalDate();
                to = rs.getDate(3).toLocalDate();
            }
        }
        // Fixes each person's figure for the period too (afresh, after a soft close); the total is their sum.
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
        Map<Long, BigDecimal> byPerson = Rollup.periodDueByPerson(c, sheet, from, to);
        Map<Long, BigDecimal> carriedByPerson = Rollup.periodCarriedByPerson(c, sheet, from, to);
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        Map<String, String> personTotals = new LinkedHashMap<>();
        Map<String, String> personCarried = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO period_person_total (period_id, person_id, due, carried) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<Long, BigDecimal> e : byPerson.entrySet()) {
                BigDecimal carried = carriedByPerson.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2));
                ps.setLong(1, id);
                ps.setLong(2, e.getKey());
                ps.setBigDecimal(3, e.getValue());
                ps.setBigDecimal(4, carried);
                ps.addBatch();
                total = total.add(e.getValue());
                personTotals.put(Long.toString(e.getKey()), e.getValue().toPlainString());
                personCarried.put(Long.toString(e.getKey()), carried.toPlainString());
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period SET closed = ?, soft_closed = ?, closed_total = ? WHERE id = ? AND sheet_id = ? AND closed = FALSE")) {
            ps.setBoolean(1, !soft);
            ps.setBoolean(2, soft);
            ps.setBigDecimal(3, total);
            ps.setLong(4, id);
            ps.setString(5, sheet);
            if (ps.executeUpdate() == 0) {
                throw new ConflictResponse("The period is already closed");
            }
        }
        PoolController.fixCuts(c, sheet, id);
        if (soft) {
            Audit.change("PERIOD_SOFT_CLOSED", sheet, user, "period=" + name, "total=" + total.toPlainString());
        } else if (auto) {
            Audit.change("PERIOD_CLOSED", sheet, user, "period=" + name, "total=" + total.toPlainString(), "auto=yes");
        } else {
            Audit.change("PERIOD_CLOSED", sheet, user, "period=" + name, "total=" + total.toPlainString());
        }
        Map<String, Object> closed = period(id, name, from, to, !soft, total, soft, capOf(c, id), lockedOf(c, id));
        closed.put("personTotals", personTotals);
        closed.put("personCarried", personCarried);
        return closed;
    }

    /**
     * Closes, inside the caller's transaction, every open period whose to-date plus the sheet's grace
     * days is before {@code today}, in order of their to-dates. Nothing when the grace days are blank.
     * A soft-closed period is left as it is: its fixed figures stay until it is closed by hand.
     */
    static void autoClose(Connection c, String sheet, String user, LocalDate today) throws SQLException {
        Integer grace = SettingsController.graceDays(c, sheet);
        if (grace == null) {
            return;
        }
        List<Long> due = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, to_date FROM period WHERE sheet_id = ? AND closed = FALSE AND soft_closed = FALSE ORDER BY to_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getDate(2).toLocalDate().plusDays(grace).isBefore(today)) {
                        due.add(rs.getLong(1));
                    }
                }
            }
        }
        for (long id : due) {
            closePeriod(c, sheet, user, id, true);
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/reopen — reopens a closed period, making its due-total
     * live again. Only a steward may reopen (403); refused (409) when the period is not closed.
     */
    public static void reopen(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        long id;
        try {
            id = Long.parseLong(ctx.pathParam("periodId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such period");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                if (!SettingsController.allowed(c, sheet, user, "reopen")) {
                    throw new ForbiddenResponse("Your role may not reopen a period");
                }
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed, soft_closed, locked FROM period WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such period");
                        }
                        if (rs.getBoolean(6)) {
                            throw new ConflictResponse("The period is locked", Map.of("reason", "PERIOD_LOCKED"));
                        }
                        if (!rs.getBoolean(4) && !rs.getBoolean(5)) {
                            throw new ConflictResponse("The period is not closed");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET closed = FALSE, soft_closed = FALSE, closed_total = NULL "
                                + "WHERE id = ? AND sheet_id = ? AND (closed OR soft_closed)")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("The period is not closed");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM period_person_total WHERE period_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
                PoolController.unfixCuts(c, id);
                Audit.change("PERIOD_REOPENED", sheet, user, "period=" + name);
                c.commit();
                ctx.json(period(id, name, from, to, false, null, false, capOf(c, id)));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/lock — a steward locks a period: while locked it cannot
     * be reopened. Refused (403) for anyone else and (409) when it is already locked.
     */
    public static void lock(Context ctx) throws SQLException {
        setLocked(ctx, true);
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/unlock — a steward unlocks a locked period. Refused
     * (403) for anyone else and (409) when it is not locked.
     */
    public static void unlock(Context ctx) throws SQLException {
        setLocked(ctx, false);
    }

    private static void setLocked(Context ctx, boolean locked) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        long id;
        try {
            id = Long.parseLong(ctx.pathParam("periodId"));
        } catch (NumberFormatException e) {
            throw new NotFoundResponse("No such period");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    ps.executeQuery().close();
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can " + (locked ? "lock" : "unlock") + " a period",
                            Map.of("reason", "NOT_STEWARD"));
                }
                Map<String, Object> result;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, from_date, to_date, closed, closed_total, soft_closed, claim_cap, locked "
                                + "FROM period WHERE id = ? AND sheet_id = ?")) {
                    ps.setLong(1, id);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such period");
                        }
                        if (rs.getBoolean(9) == locked) {
                            throw new ConflictResponse(locked ? "The period is already locked" : "The period is not locked",
                                    Map.of("reason", locked ? "PERIOD_LOCKED" : "PERIOD_NOT_LOCKED"));
                        }
                        result = period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                                rs.getDate(4).toLocalDate(), rs.getBoolean(5), rs.getBigDecimal(6), rs.getBoolean(7),
                                (Integer) rs.getObject(8), locked);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET locked = ? WHERE id = ? AND sheet_id = ? AND locked = ?")) {
                    ps.setBoolean(1, locked);
                    ps.setLong(2, id);
                    ps.setString(3, sheet);
                    ps.setBoolean(4, !locked);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse(locked ? "The period is already locked" : "The period is not locked");
                    }
                }
                Audit.change(locked ? "PERIOD_LOCKED" : "PERIOD_UNLOCKED", sheet, user, "period=" + result.get("name"));
                c.commit();
                ctx.json(result);
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * Refuses (409) a change to a claim whose due-by is {@code date} (the claim's period is the one its
     * due-by falls in) when a closed period of the sheet contains that date.
     */
    static void refuseIfClosed(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new ConflictResponse("The period " + rs.getString(1) + " is closed",
                            Map.of("reason", "PERIOD_CLOSED"));
                }
            }
        }
    }

    /** Whether the period is locked: while locked it cannot be reopened. */
    private static boolean lockedOf(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT locked FROM period WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** The period's cap on each person's OPEN or PENDING claims in it, or null for none. */
    private static Integer capOf(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT claim_cap FROM period WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? (Integer) rs.getObject(1) : null;
            }
        }
    }

    /**
     * Refuses (409) opening a claim of {@code personId} whose due-by is {@code dueBy} (the claim's
     * period is the one its due-by falls in) when that period has a cap and the person already has
     * that many OPEN or PENDING claims in it.
     */
    static void refuseOverCap(Connection c, String sheet, long personId, LocalDate dueBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT p.name, p.claim_cap, (SELECT COUNT(*) FROM claim cl WHERE cl.sheet_id = p.sheet_id "
                        + "AND cl.person_id = ? AND cl.status IN ('OPEN', 'PENDING') "
                        + "AND cl.due_by >= p.from_date AND cl.due_by <= p.to_date) "
                        + "FROM period p WHERE p.sheet_id = ? AND p.claim_cap IS NOT NULL "
                        + "AND p.from_date <= ? AND p.to_date >= ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            ps.setDate(3, Date.valueOf(dueBy));
            ps.setDate(4, Date.valueOf(dueBy));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(3) >= rs.getInt(2)) {
                    throw new ConflictResponse("The person already has " + rs.getInt(2)
                            + " open claims in the period " + rs.getString(1), Map.of("reason", "PERIOD_CAP"));
                }
            }
        }
    }

    /** Whether a soft-closed period of the sheet contains {@code date}. */
    static boolean softClosedAt(Connection c, String sheet, LocalDate date) throws SQLException {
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

    private static LocalDate date(String value, String which) {
        try {
            return LocalDate.parse(value, ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + "-date must be a date, yyyy-mm-dd");
        }
    }

    private static final java.util.regex.Pattern AMOUNT = java.util.regex.Pattern.compile("\\d{1,12}\\.\\d{2}");

    /** An opening balance as checked: the person, the period and the amount. */
    private record Opening(long personId, String personName, long periodId, String periodName, BigDecimal amount) {
    }

    /**
     * POST /api/sheets/{id}/periods/openings {text} — lines of {@code name,period,amount}: a person on
     * the sheet by name or alias, a period on the sheet by name and an amount of two decimals, 0.00 or
     * more (blank lines are skipped). Every line is checked before anything is written, so one bad line
     * refuses the whole paste (400); then each adds its amount to the person's opening balance for the
     * period, counted in their carried figure for it, with an OPENING_SET record. Answers {set}.
     */
    public static void importOpenings(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String pasted = body.get("text") == null ? "" : body.get("text").toString();
        int set;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                List<Opening> entries = new ArrayList<>();
                int n = 0;
                for (String l : pasted.split("\\r?\\n|\\r")) {
                    n++;
                    if (l.isBlank()) {
                        continue;
                    }
                    String[] parts = l.split(",", -1);
                    if (parts.length != 3) {
                        throw new BadRequestResponse("Line " + n + ": give name,period,amount");
                    }
                    String name = parts[0].trim();
                    String periodName = parts[1].trim();
                    String amountText = parts[2].trim();
                    Map<String, Object> person = name.isEmpty() ? null : PersonController.findByName(c, sheet, name);
                    if (person == null) {
                        throw new BadRequestResponse("Line " + n + ": no person " + name + " on the sheet");
                    }
                    Long periodId = null;
                    try (PreparedStatement ps = c.prepareStatement("SELECT id FROM period WHERE sheet_id = ? AND name = ?")) {
                        ps.setString(1, sheet);
                        ps.setString(2, periodName);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                periodId = rs.getLong(1);
                            }
                        }
                    }
                    if (periodId == null) {
                        throw new BadRequestResponse("Line " + n + ": no period " + periodName + " on the sheet");
                    }
                    if (!AMOUNT.matcher(amountText).matches()) {
                        throw new BadRequestResponse("Line " + n + ": the amount must have two decimals, 0.00 or more");
                    }
                    entries.add(new Opening(((Number) person.get("id")).longValue(), (String) person.get("name"),
                            periodId, periodName, new BigDecimal(amountText).setScale(2)));
                }
                if (entries.isEmpty()) {
                    throw new BadRequestResponse("Paste at least one line");
                }
                for (Opening e : entries) {
                    addOpening(c, sheet, e);
                }
                c.commit();
                set = entries.size();
                for (Opening e : entries) {
                    Audit.change("OPENING_SET", sheet, user, "name=" + e.personName(), "period=" + e.periodName(),
                            "amount=" + e.amount().toPlainString());
                }
            } catch (RuntimeException | SQLException ex) {
                c.rollback();
                throw ex;
            }
        }
        ctx.json(Map.of("set", set));
    }

    /** Adds an opening balance to the person's for the period, inside the caller's transaction. */
    private static void addOpening(Connection c, String sheet, Opening e) throws SQLException {
        int updated;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE period_opening SET amount = amount + ? WHERE period_id = ? AND person_id = ?")) {
            ps.setBigDecimal(1, e.amount());
            ps.setLong(2, e.periodId());
            ps.setLong(3, e.personId());
            updated = ps.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period_opening (period_id, person_id, sheet_id, amount) VALUES (?, ?, ?, ?)")) {
                ps.setLong(1, e.periodId());
                ps.setLong(2, e.personId());
                ps.setString(3, sheet);
                ps.setBigDecimal(4, e.amount());
                ps.executeUpdate();
            }
        }
    }

    /**
     * POST /api/sheets/{id}/periods/rollover {year} — rolls fiscal year FY{year} over: generates the
     * twelve monthly periods of FY{year+1} exactly as {@link #generateFiscalYear} does, then adds each
     * person's open figure at the end of the old year's last period (the dues of their claims that
     * count, belonging to a period of the old year, OPEN or PENDING at that period's end) to their
     * opening balance for the new year's first period with OPENING_SET records (unless the year has
     * already been rolled over and not undone), keeps the rollover so it can be undone, and writes ROLLOVER;
     * then soft-closes every period of the old year still open, in start-date order (PERIOD_SOFT_CLOSED).
     * Refused when the year is not yyyy (400), the caller is not a steward (403) or the old year has
     * no periods (409). Answers {made}.
     */
    public static void rollover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String yearText = text(body.get("year"));
        if (!yearText.matches("\\d{4}")) {
            throw new BadRequestResponse("The year must be a year, yyyy");
        }
        int year = Integer.parseInt(yearText);
        int made;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can roll the year over", Map.of("reason", "NOT_STEWARD"));
                }
                YearMonth oldFirst = YearMonth.of(year, SettingsController.fiscalStartMonth(c, sheet));
                LocalDate oldFrom = oldFirst.atDay(1);
                LocalDate oldTo = oldFirst.plusMonths(11).atEndOfMonth();
                // The old year's periods are those starting inside it; its last one ends last.
                LocalDate lastEnd = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT MAX(to_date) FROM period WHERE sheet_id = ? AND from_date BETWEEN ? AND ?")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(oldFrom));
                    ps.setDate(3, Date.valueOf(oldTo));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getDate(1) != null) {
                            lastEnd = rs.getDate(1).toLocalDate();
                        }
                    }
                }
                if (lastEnd == null) {
                    throw new ConflictResponse("FY" + year + " has no periods");
                }
                Map<Long, BigDecimal> open = Rollup.openAtEndByPerson(c, sheet, oldFrom, oldTo, lastEnd);
                YearMonth newFirst = oldFirst.plusMonths(12);
                long lastId = maxPeriodId(c, sheet);
                made = generateMonths(c, sheet, user, newFirst, newFirst.plusMonths(11));
                // The new year's first period: the earliest one starting inside it.
                Long periodId = null;
                String periodName = null;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name FROM period WHERE sheet_id = ? AND from_date BETWEEN ? AND ? "
                                + "ORDER BY from_date, id LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(newFirst.atDay(1)));
                    ps.setDate(3, Date.valueOf(newFirst.plusMonths(11).atEndOfMonth()));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            periodId = rs.getLong(1);
                            periodName = rs.getString(2);
                        }
                    }
                }
                // A year already rolled over (and not undone) has had its open figures carried once.
                boolean carried;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM rollover WHERE sheet_id = ? AND fy = ? AND NOT undone")) {
                    ps.setString(1, sheet);
                    ps.setInt(2, year);
                    try (ResultSet rs = ps.executeQuery()) {
                        carried = rs.next();
                    }
                }
                List<Opening> entries = new ArrayList<>();
                if (periodId != null && !carried) {
                    Map<Long, String> names = new LinkedHashMap<>();
                    try (PreparedStatement ps = c.prepareStatement("SELECT id, name FROM person WHERE sheet_id = ?")) {
                        ps.setString(1, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                names.put(rs.getLong(1), rs.getString(2));
                            }
                        }
                    }
                    for (Map.Entry<Long, BigDecimal> e : open.entrySet()) {
                        if (e.getValue().signum() > 0) {
                            entries.add(new Opening(e.getKey(), names.get(e.getKey()), periodId, periodName,
                                    e.getValue().setScale(2)));
                        }
                    }
                }
                for (Opening e : entries) {
                    addOpening(c, sheet, e);
                }
                recordRollover(c, sheet, user, year, lastId, entries);
                // Held so the soft closes below are written after ROLLOVER, and only once committed.
                Audit.hold();
                try {
                    for (Opening e : entries) {
                        Audit.change("OPENING_SET", sheet, user, "name=" + e.personName(), "period=" + e.periodName(),
                                "amount=" + e.amount().toPlainString());
                    }
                    Audit.change("ROLLOVER", sheet, user, "fy=FY" + year, "periods=" + made);
                    // Soft-closes every period of the old year still open, in start-date order.
                    List<Long> stillOpen = new ArrayList<>();
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT id FROM period WHERE sheet_id = ? AND from_date BETWEEN ? AND ? "
                                    + "AND closed = FALSE AND soft_closed = FALSE ORDER BY from_date, id")) {
                        ps.setString(1, sheet);
                        ps.setDate(2, Date.valueOf(oldFrom));
                        ps.setDate(3, Date.valueOf(oldTo));
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                stillOpen.add(rs.getLong(1));
                            }
                        }
                    }
                    for (long id : stillOpen) {
                        closePeriod(c, sheet, user, id, false, true);
                    }
                    c.commit();
                } catch (RuntimeException | SQLException e) {
                    Audit.discard();
                    throw e;
                }
                Audit.release();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("made", made));
    }

    /** The sheet's highest period id (0 for none): every period added after it has a higher one. */
    private static long maxPeriodId(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(id), 0) FROM period WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /**
     * Keeps a rollover inside its transaction, so it can be undone: the periods it generated (those
     * of the sheet with an id above {@code lastId}) and the opening balances it set.
     */
    private static void recordRollover(Connection c, String sheet, String user, int year, long lastId,
            List<Opening> entries) throws SQLException {
        List<String> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM period WHERE sheet_id = ? AND id > ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, lastId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(Long.toString(rs.getLong(1)));
                }
            }
        }
        List<String> openings = new ArrayList<>();
        for (Opening e : entries) {
            openings.add(e.periodId() + ":" + e.personId() + ":" + e.amount().toPlainString());
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rollover (sheet_id, made_by, made_on, fy, period_ids, openings) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            ps.setDate(3, Date.valueOf(SheetController.today(c, sheet)));
            ps.setInt(4, year);
            ps.setString(5, String.join(",", ids));
            ps.setString(6, String.join(";", openings));
            ps.executeUpdate();
        }
    }

    /**
     * POST /api/sheets/{id}/periods/rollover/undo — undoes the sheet's last rollover: removes the
     * periods it generated and takes back the opening balances it set, and writes ROLLOVER_UNDONE.
     * Refused (409) when there is no rollover to undo (none, or the last one already undone), when the
     * sheet's today is not the day it was made, when the caller is not the steward who made it (403),
     * or when a claim belongs to a period it generated (its date or due-by falls in one).
     */
    public static void undoRollover(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (sheet.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        int year;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new BadRequestResponse("Load the sheet first");
                        }
                    }
                }
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("Only a steward can undo a rollover", Map.of("reason", "NOT_STEWARD"));
                }
                long rolloverId;
                String madeBy;
                LocalDate madeOn;
                String periodIds;
                String openings;
                boolean undone;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id, made_by, made_on, fy, period_ids, openings, undone FROM rollover "
                                + "WHERE sheet_id = ? ORDER BY id DESC LIMIT 1")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new ConflictResponse("There is no rollover to undo");
                        }
                        rolloverId = rs.getLong(1);
                        madeBy = rs.getString(2);
                        madeOn = rs.getDate(3).toLocalDate();
                        year = rs.getInt(4);
                        periodIds = rs.getString(5);
                        openings = rs.getString(6);
                        undone = rs.getBoolean(7);
                    }
                }
                if (undone) {
                    throw new ConflictResponse("The last rollover is already undone");
                }
                if (!madeBy.equals(user)) {
                    throw new ForbiddenResponse("Only " + madeBy + " can undo their rollover", Map.of("reason", "NOT_MADE_BY"));
                }
                if (!madeOn.equals(SheetController.today(c, sheet))) {
                    throw new ConflictResponse("A rollover can only be undone on the day it was made");
                }
                List<Long> ids = new ArrayList<>();
                for (String id : periodIds.split(",")) {
                    if (!id.isBlank()) {
                        ids.add(Long.parseLong(id.trim()));
                    }
                }
                for (long id : ids) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT 1 FROM claim cl JOIN period p ON p.id = ? "
                                    + "WHERE cl.sheet_id = ? AND (cl.due_by BETWEEN p.from_date AND p.to_date "
                                    + "OR cl.claim_date BETWEEN p.from_date AND p.to_date) LIMIT 1")) {
                        ps.setLong(1, id);
                        ps.setString(2, sheet);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                throw new ConflictResponse("A claim belongs to a period the rollover generated");
                            }
                        }
                    }
                }
                // Take back the opening balances first: one on a generated period goes with it below.
                for (String o : openings.split(";")) {
                    if (o.isBlank()) {
                        continue;
                    }
                    String[] f = o.split(":");
                    long periodId = Long.parseLong(f[0]);
                    long personId = Long.parseLong(f[1]);
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE period_opening SET amount = amount - ? WHERE period_id = ? AND person_id = ?")) {
                        ps.setBigDecimal(1, new BigDecimal(f[2]));
                        ps.setLong(2, periodId);
                        ps.setLong(3, personId);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM period_opening WHERE period_id = ? AND person_id = ? AND amount = 0")) {
                        ps.setLong(1, periodId);
                        ps.setLong(2, personId);
                        ps.executeUpdate();
                    }
                }
                for (long id : ids) {
                    for (String sql : List.of("DELETE FROM period_opening WHERE period_id = ?",
                            "DELETE FROM period_person_total WHERE period_id = ?",
                            "DELETE FROM period_pool_cut WHERE period_id = ?",
                            "DELETE FROM period WHERE id = ?")) {
                        try (PreparedStatement ps = c.prepareStatement(sql)) {
                            ps.setLong(1, id);
                            ps.executeUpdate();
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE rollover SET undone = TRUE WHERE id = ?")) {
                    ps.setLong(1, rolloverId);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        Audit.change("ROLLOVER_UNDONE", sheet, user, "fy=FY" + year);
        ctx.json(Map.of("undone", true));
    }

    private static Map<String, Object> period(long id, String name, LocalDate from, LocalDate to, boolean closed,
            BigDecimal closedTotal, boolean soft, Integer cap) {
        return period(id, name, from, to, closed, closedTotal, soft, cap, false);
    }

    private static Map<String, Object> period(long id, String name, LocalDate from, LocalDate to, boolean closed,
            BigDecimal closedTotal, boolean soft, Integer cap, boolean locked) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("from", from.toString());
        m.put("to", to.toString());
        m.put("closed", closed);
        m.put("soft", soft);
        m.put("closedTotal", closedTotal == null ? null : closedTotal.setScale(2).toPlainString());
        m.put("cap", cap);
        m.put("locked", locked);
        return m;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
