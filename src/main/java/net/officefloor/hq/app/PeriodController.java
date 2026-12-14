package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's periods: each a name (required, stored trimmed, unique on the sheet without regard to
 * case) and a from and to date, inclusive, from on or before to; no two periods of a sheet overlap.
 * Which period a claim belongs to, and each period's due-total, the screen works out from the
 * periods and claims it loads.
 */
public final class PeriodController {

    private PeriodController() {
    }

    record PeriodInput(String name, String from, String to) {
    }

    /** A period as the client sees it: dates are yyyy-mm-dd. */
    record Period(long id, String name, String from, String to) {
    }

    /** GET /api/sheets/{id}/periods -> [{id, name, from, to}] by from-date. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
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

    /**
     * POST /api/sheets/{id}/periods {name, from, to} -> {id, name, from, to}. Refused (400) with a
     * bad name or dates or from after to, (409) when the name is taken or the dates overlap a period.
     */
    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PeriodInput in = ctx.bodyAsClass(PeriodInput.class);
        String name = in == null || in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("a period needs a name");
        }
        LocalDate from = SheetController.parseDate(in.from());
        LocalDate to = SheetController.parseDate(in.to());
        if (from == null || to == null) {
            throw new BadRequestResponse("from and to must be dates yyyy-mm-dd");
        }
        if (from.isAfter(to)) {
            throw new BadRequestResponse("from must be on or before to");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        long id;
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM period WHERE sheet_id = ? AND (name_key = LOWER(?)"
                                + " OR (from_date <= ? AND to_date >= ?))")) {
                    ps.setString(1, sheet);
                    ps.setString(2, name);
                    ps.setDate(3, Date.valueOf(to));
                    ps.setDate(4, Date.valueOf(from));
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) > 0) {
                            throw new ConflictResponse("that name is taken or those dates overlap a period");
                        }
                    }
                }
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
                Audit.record("PERIOD_ADDED sheet=" + sheet + " by=" + user + " period=" + name
                        + " from=" + from + " to=" + to);
            }
        }
        ctx.status(201).json(new Period(id, name, from.toString(), to.toString()));
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
