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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
        String by = SessionController.user(ctx);
        Database.transaction(c -> {
            // A new today can move dues (rates in force today decide n/a) and overdue-totals (a claim
            // passing its due-by, or leaving overdue); it has no audit line of
            // its own, only the rollup of the figures it moved.
            Rollup.Snapshot before = Rollup.before(c, id); // 404 when the sheet does not exist
            if (!RoleController.allowed(c, id, by, "today")) {
                throw new ForbiddenResponse("Your role may not change the sheet's today");
            }
            LocalDate was = today(c, id);
            // Each person's due-total as it stood on the day being left, before the change takes effect.
            if (!date.equals(was)) {
                // While the score log is on, each person's score on the day being left comes first.
                if (SettingController.scoreLog(c, id)) {
                    before.auditScores(by);
                }
                before.auditSnapshot(c, by, was);
            }
            // What the sheet stores now is how it stood at the end of the old today.
            SheetHistory.record(c, id, was, date);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.setString(2, id);
                ps.executeUpdate();
            }
            // A new today releases every claim lock: open editors no longer hold their claims.
            if (!date.equals(was)) {
                ClaimLockController.releaseAll(c, id);
            }
            // A delegation of the steward role is judged by the new today.
            RoleController.act(c, id, by);
            // Periods past their grace days close now, before the rollup of the figures moved.
            PeriodController.autoClose(c, id, by, date);
            before.audit(c, by);
            return null;
        });
        ctx.json(Map.of("id", id, "today", date.toString()));
    }

    /** Whether the sheet is archived (false for a sheet that does not exist). */
    public static boolean archived(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** Whether the request's sheet is archived. */
    static boolean archived(Context ctx) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            return archived(c, ctx.pathParam("id").trim());
        }
    }

    /**
     * Before every change to a sheet: an archived sheet is refused (409) and nothing is written.
     * Loading a sheet is not a change; a bulk change goes through with nothing done (each bulk
     * handler counts every selected claim as refused).
     */
    public static void refuseArchived(Context ctx) throws SQLException {
        if (!"POST".equals(ctx.method().name())) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.contains("/claims-bulk/")) {
            return;
        }
        if (archived(ctx)) {
            throw new ConflictResponse("The sheet is archived");
        }
    }

    /** POST /api/sheets/{id}/archive — a steward archives the sheet; anyone else is refused (403). */
    public static void archive(Context ctx) throws SQLException {
        String id = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        Database.transaction(c -> {
            SheetController.today(c, id); // 404 when the sheet does not exist
            if (!RoleController.STEWARD.equals(RoleController.roleOf(c, id, by))) {
                throw new ForbiddenResponse("Only a steward can archive the sheet");
            }
            if (archived(c, id)) {
                throw new ConflictResponse("The sheet is archived");
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET archived = TRUE WHERE id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            Audit.change("SHEET_ARCHIVED", id, by);
            return null;
        });
        ctx.json(Map.of("id", id, "archived", true));
    }

    /**
     * The sheet's descendants: the sheets naming it as their parent, then theirs, and so on (each
     * once, the sheet itself never), nearest first.
     */
    static List<String> descendants(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(sheet));
        ArrayDeque<String> queue = new ArrayDeque<>(List.of(sheet));
        while (!queue.isEmpty()) {
            String at = queue.poll();
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ? ORDER BY id")) {
                ps.setString(1, at);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (seen.add(child)) {
                            out.add(child);
                            queue.add(child);
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * GET /api/sheets/{id}/descendants/totals — the figures of the sheet's descendants added up: how
     * many people, and each one's due- and overdue-total as that sheet shows it. The screen adds its
     * own figures for the consolidated ones.
     */
    public static void descendantTotals(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(Rollup.descendants(c, sheet));
        }
    }

    /**
     * GET /api/sheets/{id}/grade-totals — the sheet's summary due-total per grade, for comparing
     * another sheet with this one; 404 when the sheet does not exist.
     */
    public static void gradeTotals(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            ctx.json(Rollup.gradeDueTotals(c, sheet));
        }
    }
}
