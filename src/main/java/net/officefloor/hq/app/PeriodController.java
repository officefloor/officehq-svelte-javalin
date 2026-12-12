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
                        "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(period(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                            rs.getDate(4).toLocalDate()));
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
                        "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                        new String[] {"ID"})) {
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
                // Written only once the change has been accepted; committed after the record is kept.
                Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + from, "to=" + to);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(period(id, name, from, to));
    }

    private static LocalDate date(String value, String which) {
        try {
            return LocalDate.parse(value, ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("The " + which + "-date must be a date, yyyy-mm-dd");
        }
    }

    private static Map<String, Object> period(long id, String name, LocalDate from, LocalDate to) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("from", from.toString());
        m.put("to", to.toString());
        return m;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
