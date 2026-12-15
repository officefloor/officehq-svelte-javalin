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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The sheet's periods: each a name unique on the sheet and an inclusive from and to date, no two
 * overlapping. A claim belongs to the period whose dates contain its date, or to none.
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
                    "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, Date.valueOf(from));
                ps.setDate(4, Date.valueOf(to));
                ps.executeUpdate();
            }
            Audit.commit(c, Audit.line("PERIOD_ADDED", sheet, user,
                    "period", name, "from", from.toString(), "to", to.toString()));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/close: closes a period, fixing its due-total as it is now
     * (the dues of the counted claims dated inside it). Refused (404/409, writing nothing) when
     * there is no such period or it is already closed. Returns all periods.
     */
    public static void close(Context ctx) throws SQLException {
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
            long id;
            String periodName;
            LocalDate from;
            LocalDate to;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, from_date, to_date, closed FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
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
                    id = rs.getLong(1);
                    periodName = rs.getString(2);
                    from = rs.getDate(3).toLocalDate();
                    to = rs.getDate(4).toLocalDate();
                }
            }
            BigDecimal total = BigDecimal.ZERO.setScale(2);
            Map<Long, List<PersonController.Hold>> holds = PersonController.holdsBySheet(c, sheet);
            for (Map.Entry<Long, List<ClaimController.Claim>> e : ClaimController.bySheet(c, sheet).entrySet()) {
                for (ClaimController.Claim claim : e.getValue()) {
                    if (!PersonController.countsLive(claim, holds.getOrDefault(e.getKey(), List.of()))) {
                        continue;
                    }
                    LocalDate date = LocalDate.parse(claim.date());
                    if (date.isBefore(from) || date.isAfter(to)) {
                        continue;
                    }
                    BigDecimal d = ClaimController.dueNow(c, sheet, claim);
                    if (d != null) {
                        total = total.add(d);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE period SET closed = TRUE, closed_total = ? WHERE id = ? AND closed = FALSE")) {
                ps.setBigDecimal(1, total);
                ps.setLong(2, id);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the period is already closed");
                }
            }
            Audit.commit(c, Audit.line("PERIOD_CLOSED", sheet, user,
                    "period", periodName, "total", total.setScale(2).toPlainString()));
            ctx.json(bySheet(c, sheet));
        }
    }

    /**
     * POST /api/sheets/{id}/periods/{name}/reopen: reopens a closed period, by a steward only; its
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
            if (!SettingsController.role(c, sheet, user).equals("steward")) {
                c.rollback();
                throw new ForbiddenResponse("only a steward can reopen a period");
            }
            long id;
            String periodName;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, name, closed FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        c.rollback();
                        throw new NotFoundResponse("no such period");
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
                    "UPDATE period SET closed = FALSE, closed_total = NULL WHERE id = ? AND closed = TRUE")) {
                ps.setLong(1, id);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new ConflictResponse("the period is not closed");
                }
            }
            Audit.commit(c, Audit.line("PERIOD_REOPENED", sheet, user, "period", periodName));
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

    /** The sheet's periods, by from-date. */
    public static List<Period> bySheet(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, from_date, to_date, closed, closed_total FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Period(rs.getString(1), rs.getDate(2).toLocalDate().toString(),
                            rs.getDate(3).toLocalDate().toString(), rs.getBoolean(4),
                            ClaimController.money(rs.getBigDecimal(5))));
                }
            }
        }
        return out;
    }

    /**
     * A period: its name and inclusive from and to dates, yyyy-MM-dd; whether it is closed, and the
     * due-total fixed when it was closed (two decimals; null while open).
     */
    public record Period(String name, String from, String to, boolean closed, String closedTotal) {
    }

    /** Body of a period add; {@code from} blank is the sheet's today. */
    public record PeriodRequest(String name, String from, String to) {
    }
}
