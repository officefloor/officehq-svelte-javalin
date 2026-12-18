package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HttpResponseException;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Periods on a sheet: a name (unique on the sheet, without regard to case) and a from and to date,
 * both inclusive; no two periods on a sheet overlap. A period can be closed, which fixes its
 * due-total and refuses any change to a claim dated inside it. A claim belongs to the period whose dates
 * contain its date, or to none; the front end works that, and each period's due-total, out from
 * the periods listed here.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /**
     * A period as the front end sees it; dates are YYYY-MM-DD. A closed period has its due-total
     * fixed as it was when it was closed (two decimals); an open one has none (null).
     */
    public record Period(long id, String name, String from, String to, boolean closed, String closedTotal) {
    }

    /** The request body of an add. */
    public record PeriodBody(String name, String from, String to) {
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(periods(c, sheet));
        }
    }

    /** POST /api/sheets/{id}/periods — add a period; answers every period as it now is. */
    public static void add(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        PeriodBody body = ctx.bodyAsClass(PeriodBody.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a period needs a name");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            LocalDate today = SheetController.today(c, sheet); // refuses a sheet that was never loaded
            // A blank from-date takes the sheet's today.
            LocalDate from = body.from() == null || body.from().isBlank() ? today : date(body.from(), "from");
            LocalDate to = date(body.to(), "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("the to-date must be on or after the from-date");
            }
            c.setAutoCommit(false);
            try {
                // Lock the sheet's row so two users adding overlapping periods at once cannot both
                // pass the overlap check.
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
                            throw new ConflictResponse("the name is already in use on this sheet");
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
                            throw new ConflictResponse("the period overlaps another period");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.executeUpdate();
                }
                Audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name
                        + " from=" + from + " to=" + to);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/close — close a period, fixing its due-total as it is
     * now: the sum of the figures of the counting (OPEN or SETTLED) claims dated in it. Closing a
     * period already closed is refused (409) and writes nothing. Answers every period as it now is.
     */
    public static void close(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                String name;
                LocalDate from;
                LocalDate to;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, from_date, to_date, closed FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (rs.getBoolean(4)) {
                            throw new ConflictResponse("the period is already closed");
                        }
                        name = rs.getString(1);
                        from = rs.getDate(2).toLocalDate();
                        to = rs.getDate(3).toLocalDate();
                    }
                }
                BigDecimal total = dueTotal(c, sheet, from, to);
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET closed = TRUE, closed_total = ? WHERE id = ? AND sheet_id = ? AND closed = FALSE")) {
                    ps.setBigDecimal(1, total);
                    ps.setLong(2, periodId);
                    ps.setString(3, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the period is already closed");
                    }
                }
                Audit.record("PERIOD_CLOSED sheet=" + sheet + " by=" + user + " period=" + name
                        + " total=" + total.toPlainString());
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{periodId}/reopen — reopen a closed period, by a steward only
     * (anyone else is refused with 403). Its fixed due-total is dropped, so it is live again.
     * Reopening a period that is not closed is refused (409). A refusal writes nothing. Answers
     * every period as it now is.
     */
    public static void reopen(Context ctx) throws SQLException {
        String user = SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long periodId = ctx.pathParamAsClass("periodId", Long.class).get();
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, sheet, user))) {
                    throw new ForbiddenResponse("only a steward may reopen a period");
                }
                String name;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name, closed FROM period WHERE id = ? AND sheet_id = ? FOR UPDATE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("no such period");
                        }
                        if (!rs.getBoolean(2)) {
                            throw new ConflictResponse("the period is not closed");
                        }
                        name = rs.getString(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE period SET closed = FALSE, closed_total = NULL WHERE id = ? AND sheet_id = ? AND closed = TRUE")) {
                    ps.setLong(1, periodId);
                    ps.setString(2, sheet);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("the period is not closed");
                    }
                }
                Audit.record("PERIOD_REOPENED sheet=" + sheet + " by=" + user + " period=" + name);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
            ctx.json(periods(c, sheet));
        }
    }

    /** A period's due-total as the front end works it out: the figures of the counting claims in it. */
    private static BigDecimal dueTotal(Connection c, String sheet, LocalDate from, LocalDate to) throws SQLException {
        BigDecimal sum = BigDecimal.ZERO.setScale(2);
        Map<String, List<StatementController.Rate>> rates = StatementController.ratesByGrade(c, sheet);
        Map<Long, List<PersonController.GradeFrom>> grades = PersonController.gradesByPerson(c, sheet);
        BigDecimal floor = SettingsController.floor(c, sheet);
        StatementController.Late late = StatementController.late(c, sheet);
        Map<Long, List<PersonController.Hold>> holds = PersonController.holdsByPerson(c, sheet);
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM person WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            Map<Long, List<ClaimController.Claim>> claims = ClaimController.claimsByPerson(c, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<PersonController.GradeFrom> personGrades = grades.getOrDefault(rs.getLong(1), List.of());
                    for (ClaimController.Claim claim : claims.getOrDefault(rs.getLong(1), List.of())) {
                        if (!PersonController.countsLive(claim, holds.getOrDefault(rs.getLong(1), List.of()))) {
                            continue;
                        }
                        LocalDate date = LocalDate.parse(claim.date());
                        if (date.isBefore(from) || date.isAfter(to)) {
                            continue;
                        }
                        BigDecimal figure = StatementController.due(claim, rates, personGrades, floor, late);
                        if (figure != null) {
                            sum = sum.add(figure);
                        }
                    }
                }
            }
        }
        return sum.setScale(2);
    }

    /**
     * Refuses (423) a change to a claim dated inside a closed period of the sheet. Called by every
     * claim change before it writes anything.
     */
    static void requireOpenOn(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM period WHERE sheet_id = ? AND closed = TRUE AND from_date <= ? AND to_date >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            ps.setDate(3, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new HttpResponseException(423, "the claim is dated in the closed period " + rs.getString(1));
                }
            }
        }
    }

    private static List<Period> periods(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date, closed, closed_total FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal total = rs.getBigDecimal(6);
                    out.add(new Period(rs.getLong(1), rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getDate(4).toLocalDate().toString(),
                            rs.getBoolean(5), total == null ? null : total.setScale(2).toPlainString()));
                }
            }
        }
        return out;
    }

    private static LocalDate date(String raw, String which) {
        try {
            return LocalDate.parse(raw == null ? "" : raw.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("the " + which + "-date must be a date, YYYY-MM-DD");
        }
    }
}
