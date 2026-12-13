package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * Loading a sheet by id (an id never used before starts an empty sheet) and changing its today.
 * The sheet's today is the only "current date" in the app: use {@link #today(Connection, String)}
 * wherever a decision or a default depends on the date, never the real clock.
 */
public final class SheetController {

    private SheetController() {
    }

    public record TodayChange(String today) {
    }

    public static void load(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            ensure(c, id, user);
            ctx.json(view(id, today(c, id)));
        }
    }

    public static void setToday(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String id = sheetId(ctx);
        TodayChange body = ctx.bodyAsClass(TodayChange.class);
        LocalDate today = parseDate(body == null ? null : body.today());
        Database.inTransaction(c -> {
            ensure(c, id, user);
            Rollup.Snapshot before = Rollup.snapshot(c, id);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setString(2, id);
                ps.executeUpdate();
            }
            // periods past their grace days close, then the figures it moved (no record of its own)
            PeriodController.autoClose(c, id, user);
            Rollup.audit(c, id, user, before);
            ctx.json(view(id, today(c, id)));
        });
    }

    /** The sheet's today: the date every date-dependent rule and default date uses. */
    public static LocalDate today(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    return rs.getDate(1).toLocalDate();
                }
            }
        }
        throw new BadRequestResponse("Unknown sheet");
    }

    /** Create the sheet if it has never been used; a new sheet's today is the real date. */
    static void ensure(Connection c, String id, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }
        try (PreparedStatement ins = c.prepareStatement(
                "MERGE INTO sheet (id, created_by, today) KEY (id) VALUES (?, ?, ?)")) {
            ins.setString(1, id);
            ins.setString(2, user);
            ins.setDate(3, Date.valueOf(LocalDate.now()));
            ins.executeUpdate();
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            throw new BadRequestResponse("A date is required");
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Not a date (YYYY-MM-DD)");
        }
    }

    private static Map<String, Object> view(String id, LocalDate today) {
        return Map.of("id", id, "today", today.toString());
    }
}
