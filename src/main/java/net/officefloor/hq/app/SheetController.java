package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * Sheets: a sheet is chosen by its id. Loading an id that was never used starts an empty sheet;
 * loading it again re-reads what the store holds for it.
 *
 * <p>Each sheet has its own "today" ({@link #today(Connection, String)}): every decision that
 * depends on the date, and every default date, uses it and never the real clock. It starts as the
 * real date when the sheet is first loaded.
 */
public final class SheetController {

    /** The signed-in user's name, sent by the SPA on every request. */
    public static final String USER_HEADER = "X-User";

    private SheetController() {
    }

    /**
     * The sheet as the screen shows it; {@code floor} is the least a claim's live due can be, and
     * {@code terms} the days after its date by which a claim is due, and {@code latePct} the late
     * percent, each as in force on the sheet's today; {@code dated} every dated setting value recorded;
     * {@code lastBatch} the number of the sheet's last bulk settle batch (0: none); {@code parent}
     * the parent sheet's id, blank for none; {@code reviewSla} the review SLA in days, blank for none;
     * {@code pendingSla} the pending SLA in days, blank for none; {@code policyVersions} the from-date
     * of each policy version in the order made (null: none), their count the current version.
     */
    public record Sheet(String id, String today, String floor, int terms, String latePct, String policyDate, String cap,
            Map<String, List<DatedSettings.Value>> dated, boolean archived, int lastBatch, String parent, int fiscalStartMonth,
            String reviewSla, String scoreMid, String scoreHigh, String sheetToday, List<String> grades, String pendingSla,
            List<String> policyVersions) {
    }

    /**
     * The sheet as the store holds it now: its floor, terms, late percent and cap as in force on its
     * today, and every dated setting value recorded ({@code dated}, by key).
     */
    private static Sheet sheet(Connection c, String id) throws SQLException {
        return sheet(c, id, null);
    }

    /**
     * The sheet as {@link #sheet(Connection, String)}, with {@code sheetToday} the sheet's real today
     * (null: its today as read through {@code c}).
     */
    private static Sheet sheet(Connection c, String id, LocalDate sheetToday) throws SQLException {
        LocalDate today = today(c, id);
        DatedSettings dated = DatedSettings.of(c, id);
        BigDecimal cap = dated.capOn(today);
        return new Sheet(id, today.toString(), dated.floorOn(today).toPlainString(), dated.termsOn(today),
                dated.latePctOn(today).toPlainString(), SettingsController.policyDate(c, id),
                cap == null ? "" : cap.toPlainString(), dated.history(), isArchived(c, id),
                ClaimController.lastBatch(c, id), java.util.Objects.requireNonNullElse(Parents.parentOf(c, id), ""),
                SettingsController.fiscalStartMonth(c, id),
                SettingsController.reviewSla(c, id) == null ? "" : String.valueOf(SettingsController.reviewSla(c, id)),
                SettingsController.scoreThreshold(c, id, "score_mid"), SettingsController.scoreThreshold(c, id, "score_high"),
                (sheetToday == null ? today : sheetToday).toString(), Grades.all(c, id),
                SettingsController.pendingSla(c, id) == null ? "" : String.valueOf(SettingsController.pendingSla(c, id)),
                DatedSettings.policyVersions(c, id));
    }

    /** Body of POST /api/sheets/{id}/today. */
    public record TodayRequest(String today) {
    }

    /**
     * Body of POST /api/sheets/{id}/load: the today of the sheet the screen showed, which a sheet
     * started by the load begins on; blank for the real date.
     */
    public record LoadRequest(String today) {
    }

    /** POST /api/sheets/{id}/load — load (creating when new) the sheet with this id. */
    public static void load(Context ctx) throws SQLException {
        String user = user(ctx);
        String id = sheetId(ctx);
        LoadRequest body = ctx.body().isBlank() ? null : ctx.bodyAsClass(LoadRequest.class);
        LocalDate startOn = LocalDate.now();
        if (body != null && body.today() != null && !body.today().isBlank()) {
            try {
                startOn = LocalDate.parse(body.today().trim());
            } catch (DateTimeParseException e) {
                throw new BadRequestResponse("Today must be a date (YYYY-MM-DD)");
            }
        }
        LocalDate sheetToday;
        try (Connection c = Database.dataSource().getConnection()) {
            start(c, id, user, startOn);
            sheetToday = today(c, id);
        }
        // The sheet as the user's screen shows it: as it stands now, or as of the screen's as-of date,
        // its figures on the screen's preview date when one is set.
        try (Connection c = AsOf.connection(ctx, id)) {
            ctx.json(sheet(c, id, AsOf.of(ctx) == null ? sheetToday : null));
        }
    }

    /** Starts the sheet with this id, empty, as the user's, unless it has been started already. */
    static void start(Connection c, String id, String user) throws SQLException {
        start(c, id, user, LocalDate.now());
    }

    /**
     * Starts the sheet with this id, empty, as the user's, with {@code today} as its today, unless it
     * has been started already.
     */
    static void start(Connection c, String id, String user, LocalDate today) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet (id, created_by, today) "
                        + "SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM sheet WHERE id = ?)")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.setDate(3, Date.valueOf(today));
            ps.setString(4, id);
            ps.executeUpdate();
        } catch (SQLIntegrityConstraintViolationException alreadyStarted) {
            // Another user started the same sheet at the same moment: it exists now, as wanted.
        }
    }

    /** POST /api/sheets/{id}/today — change the sheet's today. */
    public static void setToday(Context ctx) throws SQLException {
        String user = user(ctx);
        String id = sheetId(ctx);
        TodayRequest body = ctx.bodyAsClass(TodayRequest.class);
        LocalDate today;
        try {
            today = LocalDate.parse(body == null || body.today() == null ? "" : body.today().trim());
        } catch (DateTimeParseException e) {
            throw new BadRequestResponse("Today must be a date (YYYY-MM-DD)");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, id);
            if (!SettingsController.allowed(c, id, user, "today")) {
                throw new io.javalin.http.ForbiddenResponse("Your role may not change the sheet's today");
            }
            Rollup.Snapshot before = Rollup.take(c, id);
            LocalDate was = today(c, id);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET today = ? WHERE id = ?")) {
                ps.setDate(1, Date.valueOf(today));
                ps.setString(2, id);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            // A change of today releases every claim's editor lock.
            if (!today.equals(was)) {
                ClaimController.releaseLocks(c, id);
            }
            // No record of its own: a SNAPSHOT of each person's due-total on the day being left, the periods it closes automatically, then the figures it moves.
            List<String> lines = new java.util.ArrayList<>();
            if (!today.equals(was)) {
                if (SettingsController.scoreLog(c, id)) {
                    lines.addAll(Rollup.scoreLines(before, id, user));
                }
                lines.addAll(Rollup.snapshotLines(before, id, user));
                Rollup.keepSnapshots(c, before, id, was, today);
            }
            lines.addAll(PeriodController.autoClose(c, id, user, today));
            lines.addAll(Rollup.lines(before, Rollup.take(c, id), id, user));
            Audit.commitAndRecord(c, lines);
            ctx.json(sheet(c, id));
        }
    }

    /**
     * POST /api/sheets/{id}/archive — a steward archives the sheet: it stays visible and every
     * change to it is refused from then on. Anyone else, or an archived sheet, is refused.
     */
    public static void archive(Context ctx) throws SQLException {
        String user = user(ctx);
        String id = sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            Rollup.lockSheet(c, id);
            if (!SettingsController.STEWARD.equals(SettingsController.roleOf(c, id, user))) {
                c.rollback();
                throw new io.javalin.http.ForbiddenResponse("Only a steward can archive the sheet");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE sheet SET archived = TRUE WHERE id = ? AND archived = FALSE")) {
                ps.setString(1, id);
                if (ps.executeUpdate() == 0) {
                    c.rollback();
                    throw new io.javalin.http.ConflictResponse("The sheet is archived already");
                }
            }
            Audit.commitAndRecord(c, List.of("SHEET_ARCHIVED sheet=" + id + " by=" + user));
            ctx.json(sheet(c, id));
        }
    }

    /** Whether the sheet is archived: then every change to it is refused. */
    static boolean isArchived(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT archived FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * Before every change to a sheet: an archived sheet may not be changed, so every form
     * submission or action on it is refused, writing nothing. Loading a sheet is not a change; the
     * bulk status changes go through with every selected claim refused (see ClaimController).
     */
    static void refuseArchived(Context ctx) throws SQLException {
        String method = ctx.method().name();
        if (method.equals("GET") || method.equals("HEAD") || method.equals("OPTIONS")) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.endsWith("/claims-open") || path.endsWith("/claims-settle")
                || path.endsWith("/people/grade") || path.endsWith("/people/retire") || path.endsWith("/people/hold") || path.endsWith("/rates/preview")
                || path.endsWith("/plans/generate")) {
            return;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            if (isArchived(c, ctx.pathParam("id").trim())) {
                throw new io.javalin.http.ConflictResponse("The sheet is archived: it can not be changed");
            }
        }
    }

    /** The sheet's today: use this, never the real clock, for anything that depends on the date. */
    static LocalDate today(Connection c, String sheetId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getDate(1).toLocalDate();
            }
        }
    }

    /** A new claim's default date: the sheet's entry date while it is set, else the sheet's today. */
    static LocalDate entryDefault(Connection c, String sheetId) throws SQLException {
        LocalDate today = today(c, sheetId); // refuses an unknown sheet
        LocalDate entry = SettingsController.entryDate(c, sheetId);
        return entry != null ? entry : today;
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        return id;
    }

    /** The signed-in user's name; a request without one is refused. */
    static String user(Context ctx) {
        String user = ctx.header(USER_HEADER);
        if (user == null || user.isBlank()) {
            throw new BadRequestResponse("Sign in first");
        }
        return user.trim();
    }

    /**
     * Before every change to a sheet: a viewer may change nothing, so a viewer's form submission or
     * action is refused, writing nothing. Loading a sheet is not a change; the bulk status changes
     * go through for a viewer with every selected claim refused (see ClaimController).
     */
    static void refuseViewer(Context ctx) throws java.sql.SQLException {
        String method = ctx.method().name();
        if (method.equals("GET") || method.equals("HEAD") || method.equals("OPTIONS")) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.endsWith("/claims-open") || path.endsWith("/claims-settle")
                || path.endsWith("/claims-void")
                || path.endsWith("/people/grade") || path.endsWith("/people/retire") || path.endsWith("/people/hold") || path.endsWith("/rates/preview")
                || path.endsWith("/plans/generate")) {
            return;
        }
        String user = ctx.header(USER_HEADER);
        if (user == null || user.isBlank()) {
            return;
        }
        String sheet = ctx.pathParam("id");
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user.trim())) {
                throw new io.javalin.http.ForbiddenResponse("A viewer can change nothing");
            }
        }
    }
}
