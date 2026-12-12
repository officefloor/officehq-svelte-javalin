package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Map;

/** Sign-in and sheet loading. The signed-in user is sent by the client in the X-User header. */
public final class SheetController {

    private SheetController() {
    }

    /** POST /api/signin {name} — there is no password; the trimmed name is the user. */
    public static void signIn(Context ctx) {
        String name = text(ctx.bodyAsClass(Map.class).get("name"));
        if (name.isEmpty()) {
            throw new BadRequestResponse("A name is required");
        }
        ctx.json(Map.of("user", name));
    }

    /** POST /api/sheets/{id}/load — loads a sheet, starting an empty one if never used. */
    public static void load(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO sheet (id, created_by) KEY (id) "
                                + "SELECT ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setString(3, id);
            ps.executeUpdate();
            // Shown as of a date, the sheet is as it stood then, and the as-of date is its today.
            LocalDate asOf = AsOf.requested(ctx);
            if (asOf != null) {
                ctx.json(Map.of("id", id, "today", asOf.toString(), "archived", AsOf.read(id, asOf, a -> isArchived(a, id))));
                return;
            }
            ctx.json(Map.of("id", id, "today", today(c, id).toString(), "archived", isArchived(c, id)));
        }
    }

    /** POST /api/sheets/{id}/archive — a steward archives the sheet; anyone else, or a second archive, is refused. */
    public static void archive(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, id, user))) {
                throw new ForbiddenResponse("Only a steward can archive the sheet", Map.of("reason", "NOT_STEWARD"));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE sheet SET archived = TRUE WHERE id = ? AND archived = FALSE")) {
                ps.setString(1, id);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("The sheet is already archived", Map.of("reason", "ARCHIVED"));
                }
            }
            Audit.change("SHEET_ARCHIVED", id, user);
            c.commit();
        }
        ctx.json(Map.of("id", id, "archived", true));
    }

    /** Whether a sheet is archived: everything on it stays visible and every change is refused. */
    static boolean isArchived(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** Refuses (409, reason ARCHIVED) any change to an archived sheet. */
    static void refuseArchived(Connection c, String sheetId) throws SQLException {
        if (isArchived(c, sheetId)) {
            throw new ConflictResponse("The sheet is archived", Map.of("reason", "ARCHIVED"));
        }
    }

    /** POST /api/sheets/{id}/today {today} — sets the sheet's today (yyyy-MM-dd). */
    public static void setToday(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String user = text(ctx.header("X-User"));
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate date = parseDate(text(ctx.bodyAsClass(Map.class).get("today")));
        if (date == null) {
            throw new BadRequestResponse("Today must be a date as yyyy-mm-dd");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            // Setting today has no audit line of its own; the figures it moves are told.
            Rollup.Snapshot before = Rollup.before(c, id);
            boolean changed = !date.equals(today(c, id));
            // A change of today releases every claim lock on the sheet (open editors are closed).
            if (changed) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND locked_by IS NOT NULL")) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, id);
                if (ps.executeUpdate() == 0) {
                    throw new BadRequestResponse("Load the sheet first");
                }
            }
            // Each person's due-total as it stood on the day being left (taken before the change), told
            // before any period closes and before the figures the change moves.
            if (changed) {
                Rollup.snapshot(id, user, before);
            }
            // Periods past their grace days close now, before the figures the change moves are told.
            PeriodController.autoClose(c, id, user, date);
            Rollup.audit(c, id, user, before);
            c.commit();
        }
        ctx.json(Map.of("id", id, "today", date.toString()));
    }

    /**
     * The sheet's today: the date set on the sheet, or the real date when none has been set.
     * Every date decision and default date on a sheet must use this, never the real clock.
     */
    public static LocalDate today(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    return rs.getDate(1).toLocalDate();
                }
            }
        }
        return LocalDate.now();
    }

    private static final DateTimeFormatter ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private static LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value, ISO_DATE);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
