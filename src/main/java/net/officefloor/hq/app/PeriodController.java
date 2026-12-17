package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The periods of a sheet: a name (unique on the sheet, without regard to case) and a from and to
 * date (yyyy-mm-dd), both inclusive, from on or before to. No two periods on a sheet overlap. A
 * claim belongs to the period whose dates contain its date, or to none. Periods are listed by
 * from-date.
 */
public final class PeriodController {

    private PeriodController() {
    }

    record Period(long id, String name, String from, String to) {
    }

    /** GET /api/sheets/{id}/periods — the sheet's periods, by from-date. */
    public static void list(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        SheetController.user(ctx);
        List<Period> periods = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    periods.add(new Period(rs.getLong(1), rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getDate(4).toLocalDate().toString()));
                }
            }
        }
        ctx.json(periods);
    }

    /** POST /api/sheets/{id}/periods {name, from, to} — add a period; a bad or overlapping one is refused. */
    public static void add(Context ctx) throws SQLException {
        String sheet = sheetId(ctx);
        String user = SheetController.user(ctx);
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        Object rawName = body.get("name");
        String name = rawName == null ? "" : rawName.toString().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("name required");
        }
        if (name.length() > 200) {
            throw new BadRequestResponse("name too long");
        }
        Object rawFrom = body.get("from");
        Object rawTo = body.get("to");
        String fromText = rawFrom == null ? "" : rawFrom.toString().trim();
        String toText = rawTo == null ? "" : rawTo.toString().trim();
        Period period = Database.transaction(c -> {
            Rollup.before(c, sheet); // locks the sheet, so periods are added one at a time
            LocalDate from = fromText.isEmpty() ? SheetController.today(c, sheet) : date(fromText, "from");
            LocalDate to = date(toText, "to");
            if (to.isBefore(from)) {
                throw new BadRequestResponse("to must be on or after from");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT name_key = LOWER(?), from_date <= ? AND to_date >= ? FROM period WHERE sheet_id = ?")) {
                ps.setString(1, name);
                ps.setDate(2, java.sql.Date.valueOf(to));
                ps.setDate(3, java.sql.Date.valueOf(from));
                ps.setString(4, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getBoolean(1)) {
                            throw new ConflictResponse("that name is already in use on this sheet");
                        }
                        if (rs.getBoolean(2)) {
                            throw new ConflictResponse("the period overlaps another");
                        }
                    }
                }
            }
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO period (sheet_id, name, from_date, to_date) VALUES (?, ?, ?, ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sheet);
                ps.setString(2, name);
                ps.setDate(3, java.sql.Date.valueOf(from));
                ps.setDate(4, java.sql.Date.valueOf(to));
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            Audit.recordAndCommit(c, Audit.change("PERIOD_ADDED", sheet, user,
                    "period=" + name, "from=" + from, "to=" + to));
            return new Period(id, name, from.toString(), to.toString());
        });
        ctx.json(period);
    }

    private static LocalDate date(String text, String field) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse(field + " must be a date (yyyy-mm-dd)");
        }
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }
}
