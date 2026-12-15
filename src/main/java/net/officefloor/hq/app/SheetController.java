package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.NotFoundResponse;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * The sheet's own "today". Every decision that depends on the date, and every default date, must
 * use {@link #today(String)} and never the real clock.
 */
public final class SheetController {

    private SheetController() {
    }

    record SetToday(String id, String user, String today) {
    }

    /** The sheet's today; the sheet must exist. */
    public static LocalDate today(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /** The default date of a new claim on the sheet: its entry date while set, else its today. */
    public static LocalDate entryDate(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return entryDate(c, sheet);
        }
    }

    /** The default date of a new claim on the sheet, read on {@code c}: its entry date while set, else its today. */
    static LocalDate entryDate(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(entry_date, today) FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /** POST /api/sheets/today {id, user, today} -> {id, today}. */
    public static void setToday(Context ctx) throws SQLException {
        SetToday body = ctx.bodyAsClass(SetToday.class);
        String id = trimmed(body.id());
        String user = trimmed(body.user());
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        LocalDate today;
        try {
            today = LocalDate.parse(trimmed(body.today()));
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Today must be a date (YYYY-MM-DD)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.allowed(c, id, user, SettingsController.PERM_TODAY)) {
                    throw new ForbiddenResponse("The user's role may not change the sheet's today");
                }
                Rollup rollup = Rollup.of(c, id);
                boolean changed = false;
                LocalDate dayLeft = null;
                // A change of today closes every claim editor: their locks are released.
                try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
                    ps.setString(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && (rs.getDate(1) == null || !rs.getDate(1).toLocalDate().equals(today))) {
                            ClaimController.releaseLocks(c, id);
                            changed = true;
                            dayLeft = rs.getDate(1) == null ? null : rs.getDate(1).toLocalDate();
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                    ps.setDate(1, Date.valueOf(today));
                    ps.setString(2, id);
                    if (ps.executeUpdate() == 0) {
                        throw new NotFoundResponse("No such sheet");
                    }
                }
                // Each person's due-total as it stood on the day being left, before any period closes; the
                // user acts for whom they acted for on that day.
                if (changed) {
                    rollup.snapshot(c, id, user, dayLeft);
                }
                // The user acts as a steward by the new today.
                DelegationController.noteActingFor(c, id, user);
                // With grace days set, the periods now past their grace are closed, as by hand.
                PeriodController.autoClose(c, id, user, today);
                // Changing today has no line of its own; only the figures it moves are audited.
                rollup.audit(c, id, user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("id", id, "today", today.toString()));
    }

    record Archive(String id, String user) {
    }

    /** Whether the sheet is archived; a sheet that does not exist is not. */
    public static boolean archived(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** Whether the sheet is archived; a blank or unknown sheet is not. */
    public static boolean archived(String sheet) throws SQLException {
        if (sheet == null || sheet.isBlank()) {
            return false;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            return archived(c, sheet.trim());
        }
    }

    /**
     * POST /api/sheets/archive {id, user} -> {id, archived}. Only a steward archives the sheet; an
     * archived sheet refuses every change (archiving it again among them, by {@link #refuseArchived}).
     */
    public static void archive(Context ctx) throws SQLException {
        Archive body = ctx.bodyAsClass(Archive.class);
        String id = trimmed(body.id());
        String user = trimmed(body.user());
        if (id.isEmpty() || user.isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            try {
                if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, id, user))) {
                    throw new ConflictResponse("Only a steward may archive the sheet");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE sheet SET archived = TRUE WHERE id = ? AND archived = FALSE")) {
                    ps.setString(1, id);
                    if (ps.executeUpdate() == 0) {
                        throw new ConflictResponse("The sheet is archived");
                    }
                }
                Audit.record("SHEET_ARCHIVED sheet=" + id + " by=" + user);
                c.commit();
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        }
        ctx.json(Map.of("id", id, "archived", true));
    }

    /**
     * Before every change: an archived sheet changes no more, so a POST on one is refused (409) before it
     * writes anything. Signing in and loading a sheet change nothing and pass; a bulk action goes through
     * and refuses each selected item itself.
     */
    public static void refuseArchived(Context ctx) throws SQLException {
        if (!"POST".equals(ctx.method().name())) {
            return;
        }
        String path = ctx.path();
        if (path.equals("/api/signin") || path.equals("/api/sheets/load") || path.startsWith("/api/claims/bulk-") || path.equals("/api/people/bulk-grade") || path.equals("/api/people/bulk-retire")) {
            return;
        }
        Map<?, ?> body;
        try {
            body = ctx.bodyAsClass(Map.class);
        } catch (RuntimeException e) {
            return; // the handler refuses a malformed body itself
        }
        if (body == null) {
            return;
        }
        Object sheet = body.get("sheet");
        if (sheet == null) {
            sheet = body.get("id");
        }
        if (sheet instanceof String s && archived(s)) {
            throw new ConflictResponse("The sheet is archived");
        }
    }

    private static String trimmed(String s) {
        return s == null ? "" : s.trim();
    }
}
