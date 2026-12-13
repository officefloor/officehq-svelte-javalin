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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * The sheet's periods: a name (unique on the sheet, without regard to case) and a from and to date,
 * inclusive, with no two periods overlapping. A claim belongs to the period whose dates contain its
 * date, or to none; the screen works that out, and each period's due-total, from these dates.
 */
public final class PeriodController {

    private PeriodController() {
    }

    public record PeriodForm(String name, String from, String to) {
    }

    /** A period as the screen shows it: its name and its from and to dates (YYYY-MM-DD). */
    public record Period(long id, String name, String from, String to) {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            ctx.json(periods(c, sheet));
        }
    }

    public static void add(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        PeriodForm form = ctx.bodyAsClass(PeriodForm.class);
        String name = form == null || form.name() == null ? "" : form.name().trim();
        if (name.isEmpty()) {
            throw new BadRequestResponse("A period needs a name");
        }
        LocalDate from = date(form.from(), "from");
        LocalDate to = date(form.to(), "to");
        if (from.isAfter(to)) {
            throw new BadRequestResponse("A period's from-date is on or before its to-date");
        }
        Database.inTransaction(c -> {
            SheetController.ensure(c, sheet, user);
            // serialise period changes on the sheet, so two overlapping adds cannot both pass
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
                ps.setString(1, sheet);
                ps.executeQuery().close();
            }
            for (Period p : periods(c, sheet)) {
                if (p.name().equalsIgnoreCase(name)) {
                    throw new ConflictResponse("A period of that name is already on the sheet");
                }
                if (!from.isAfter(LocalDate.parse(p.to())) && !to.isBefore(LocalDate.parse(p.from()))) {
                    throw new ConflictResponse("The period overlaps " + p.name());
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
            Audit.change("PERIOD_ADDED", sheet, user, "period=" + name, "from=" + from, "to=" + to);
            ctx.json(periods(c, sheet));
        });
    }

    private static LocalDate date(String text, String which) {
        try {
            return LocalDate.parse(text == null ? "" : text.trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("A period's " + which + "-date is YYYY-MM-DD");
        }
    }

    private static List<Period> periods(Connection c, String sheet) throws SQLException {
        List<Period> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, name, from_date, to_date FROM period WHERE sheet_id = ? ORDER BY from_date, id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Period(rs.getLong(1), rs.getString(2),
                            rs.getDate(3).toLocalDate().toString(), rs.getDate(4).toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }
}
