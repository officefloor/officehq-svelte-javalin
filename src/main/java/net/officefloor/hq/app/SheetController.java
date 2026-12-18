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
 * Sheets: a sheet is chosen by id. Loading an id that was never used starts an empty sheet.
 * The signed-in user is sent in the {@code X-User} header.
 *
 * <p>Each sheet has its own "today" ({@link #today(Connection, String)}). Every decision that
 * depends on the date, and every default date, uses it and never the real clock; the real date
 * is read only once, when the sheet is created.
 */
public final class SheetController {

    private SheetController() {
    }

    /** POST /api/sheets/{id}/load — load (creating on first use) the sheet with this id. */
    public static void load(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        String user = user(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet (id, created_by, today) KEY (id) "
                            + "SELECT ?, ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
                ps.setString(1, id);
                ps.setString(2, user);
                ps.setDate(3, Date.valueOf(LocalDate.now()));
                ps.setString(4, id);
                ps.executeUpdate();
            }
        }
        // The screen's as-of date shows whether the sheet was archived then; its today stays the sheet's.
        LocalDate today;
        try (Connection c = Database.dataSource().getConnection()) {
            today = today(c, id);
        }
        try (Connection c = Database.read(ctx, id)) {
            ctx.json(view(id, today, archived(c, id)));
        }
    }

    /** POST /api/sheets/{id}/today {today: "yyyy-mm-dd"} — change the sheet's today. */
    public static void setToday(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        String user = user(ctx);
        Object raw = ctx.bodyAsClass(Map.class).get("today");
        LocalDate today;
        try {
            today = LocalDate.parse(raw == null ? "" : raw.toString().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("today must be a date (yyyy-mm-dd)");
        }
        // A SNAPSHOT line per person (when the day changes), then the auto closes' lines, then the rollup lines when figures move with the date.
        Database.transaction(c -> {
            Rollup.Snapshot before = Rollup.before(c, id);
            // The permission matrix's today entry, else the standing rule (anyone but a viewer).
            SettingsController.refuseUnlessAllowed(c, id, user, "today");
            boolean changed = !today.equals(today(c, id));
            // A change of today first snapshots each person's due-total on the day being left, in list order.
            java.util.List<String> lines = new java.util.ArrayList<>();
            LocalDate leaving = today(c, id);
            // While the score log is on, each person's score on the day being left comes first, in list order.
            if (changed && SettingsController.scoreLog(c, id)) {
                for (Rollup.Figures f : before.people().values()) {
                    lines.add(Audit.onBehalfNow(c, Audit.change("SCORE", id, user, "name=" + f.name(), "score=" + f.score())));
                }
            }
            if (changed) {
                for (Map.Entry<Long, Rollup.Figures> e : before.people().entrySet()) {
                    Rollup.Figures f = e.getValue();
                    // Made on the day being left: on a steward's behalf by the delegation in force then.
                    lines.add(Audit.onBehalfNow(c, Audit.change("SNAPSHOT", id, user, "name=" + f.name(), "due-total=" + f.dueTotal())));
                }
            }
            // A change of today releases every claim lock on the sheet (the open editors close).
            if (changed) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET locked_by = NULL WHERE sheet_id = ? AND locked_by IS NOT NULL")) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setString(2, id);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("load the sheet first");
                }
            }
            // The snapshots are stored once the day has moved on: they are part of the change of today, so
            // the sheet as it stood at the end of the day being left (an as-of view) does not show them.
            if (changed) {
                for (Map.Entry<Long, Rollup.Figures> e : before.people().entrySet()) {
                    PersonController.snapshot(c, id, e.getKey(), leaving, e.getValue().dueTotal());
                }
            }
            // Periods past their grace days close first; their lines come before the rollup lines.
            lines.addAll(PeriodController.autoClose(c, id, user, today));
            lines.addAll(Rollup.lines(c, id, user, before));
            Audit.recordAndCommit(c, lines);
            return null;
        });
        boolean archived;
        try (Connection c = Database.dataSource().getConnection()) {
            archived = archived(c, id);
        }
        ctx.json(view(id, today, archived));
    }

    /**
     * POST /api/sheets/{id}/archive — a steward archives the sheet: from then on everything stays
     * visible and every change to it is refused ({@link #refuseArchived}). Anyone else is refused
     * (403), and so is archiving a sheet already archived (409).
     */
    public static void archive(Context ctx) throws SQLException {
        String id = sheetId(ctx);
        String user = user(ctx);
        LocalDate today = Database.transaction(c -> {
            LocalDate t = today(c, id);
            if (!SettingsController.STEWARD.equals(SettingsController.role(c, id, user))) {
                throw new ForbiddenResponse("only a steward can archive the sheet");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE sheet SET archived = TRUE WHERE id = ? AND archived = FALSE")) {
                ps.setString(1, id);
                if (ps.executeUpdate() == 0) {
                    throw new ConflictResponse("the sheet is archived");
                }
            }
            Audit.recordAndCommit(c, Audit.change("SHEET_ARCHIVED", id, user));
            return t;
        });
        ctx.json(view(id, today, true));
    }

    /**
     * Before every change to a sheet (any POST under /api/sheets/{id}/ but the load and the bulk
     * actions): refuse (409) a change to an archived sheet, before anything is read or written. A
     * bulk action on an archived sheet goes through with every chosen claim refused instead.
     */
    public static void refuseArchived(Context ctx) throws SQLException {
        if (!ctx.method().name().equals("POST")) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.endsWith("/locale") || path.endsWith("/bulk-open") || path.endsWith("/bulk-settle") || path.endsWith("/bulk-redate") || path.endsWith("/bulk-void")) {
            return;
        }
        String id = ctx.pathParam("id").trim();
        boolean archived;
        try (Connection c = Database.dataSource().getConnection()) {
            archived = archived(c, id);
        }
        if (archived) {
            throw new ConflictResponse("the sheet is archived: nothing on it can be changed");
        }
    }

    /** Whether a sheet with the id has been loaded. */
    static boolean exists(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Whether the sheet is archived; false for a sheet not yet loaded. */
    static boolean archived(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** The sheet's today: the date every date-dependent rule and default date uses. */
    static LocalDate today(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("load the sheet first");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    private static Map<String, Object> view(String id, LocalDate today, boolean archived) {
        return Map.of("id", id, "today", today.toString(), "archived", archived);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        return id;
    }

    /** The signed-in user's name, from the X-User header; refused when missing. */
    static String user(Context ctx) {
        String user = ctx.header("X-User");
        if (user == null || user.isBlank()) {
            throw new BadRequestResponse("sign in first");
        }
        return user.trim();
    }
}
