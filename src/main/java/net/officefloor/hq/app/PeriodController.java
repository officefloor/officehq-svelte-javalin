package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's periods: a name (unique on the sheet, without regard to case) and a from and to date,
 * both inclusive. No two periods overlap. A claim belongs to the period whose dates contain its
 * date, or to none. Listed by from-date.
 */
public final class PeriodController {

    private PeriodController() {
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Period> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                            rs.getDate(4).toLocalDate().toString()));
                }
            }
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/periods — body {@code {"name": ..., "from": ..., "to": ...}} adds a period. */
    public static void create(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        PeriodRequest body = ctx.bodyAsClass(PeriodRequest.class);
        String name = body == null || body.name() == null ? "" : body.name().trim();
        String rawFrom = body == null || body.from() == null ? "" : body.from().trim();
        String rawTo = body == null || body.to() == null ? "" : body.to().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("Enter a period name.");
        }
        LocalDate from;
        LocalDate to;
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                // Locks the sheet's row until commit, so two periods added at once cannot overlap;
                // 404 when the sheet does not exist.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                    ps.setString(1, sheet);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new NotFoundResponse("No such sheet");
                        }
                    }
                }
                from = rawFrom.isEmpty() ? SheetController.today(c, sheet) : date(rawFrom, "from-date");
                if (rawTo.isEmpty()) {
                    throw new BadRequestResponse("Enter the to-date.");
                }
                to = date(rawTo, "to-date");
                if (to.isBefore(from)) {
                    throw new BadRequestResponse("The to-date must be on or after the from-date.");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM period WHERE sheet_id = ? AND name_key = LOWER(?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("There is already a period named " + rs.getString(1) + ".");
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT name FROM period WHERE sheet_id = ? AND from_date <= ? AND to_date >= ? ORDER BY from_date LIMIT 1")) {
                    ps.setString(1, sheet);
                    ps.setDate(2, Date.valueOf(to));
                    ps.setDate(3, Date.valueOf(from));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            throw new ConflictResponse("The period overlaps period " + rs.getString(1) + ".");
                        }
                    }
                }
                long id;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setDate(4, Date.valueOf(to));
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        id = keys.getLong(1);
                    }
                }
                c.commit();
                Audit.change("PERIOD_ADDED", sheet, Audit.user(ctx), "period=" + name, "from=" + from, "to=" + to);
                ctx.status(201).json(new Period(id, name, from.toString(), to.toString()));
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private static LocalDate date(String raw, String what) {
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Enter the " + what + " as YYYY-MM-DD.");
        }
    }

    public record PeriodRequest(String name, String from, String to) {
    }

    /** A period: its dates, both inclusive, as YYYY-MM-DD. */
    public record Period(long id, String name, String from, String to) {
    }
}
