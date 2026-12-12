package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/** A sheet's own "today", which every date decision and default date in the sheet uses. */
public final class SheetController {

    private SheetController() {
    }

    public record TodayChange(String date) {
    }

    /**
     * The sheet's today. Use this — never {@code LocalDate.now()} — wherever the app needs the date
     * for a sheet.
     */
    public static LocalDate today(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /** POST /api/sheets/{id}/today — sets the sheet's today to {@code date} (yyyy-MM-dd). */
    public static void setToday(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        TodayChange body = ctx.bodyAsClass(TodayChange.class);
        String raw = body == null || body.date() == null ? "" : body.date().trim();
        LocalDate date;
        try {
            date = LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A date (yyyy-mm-dd) is required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.setString(2, id);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundResponse("No such sheet");
            }
        }
        ctx.json(Map.of("id", id, "today", date.toString()));
    }
}
