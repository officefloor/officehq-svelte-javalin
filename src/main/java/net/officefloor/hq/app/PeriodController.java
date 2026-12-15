package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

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

    /** The sheet's periods, by from-date. */
    public static List<Period> bySheet(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Period(rs.getString(1), rs.getDate(2).toLocalDate().toString(),
                            rs.getDate(3).toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** A period: its name and inclusive from and to dates, yyyy-MM-dd. */
    public record Period(String name, String from, String to) {
    }

    /** Body of a period add; {@code from} blank is the sheet's today. */
    public record PeriodRequest(String name, String from, String to) {
    }
}
