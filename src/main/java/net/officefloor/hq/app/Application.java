package net.officefloor.hq.app;

import io.javalin.Javalin;
import io.javalin.http.ConflictResponse;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.HandlerType;
import java.sql.Connection;
import io.javalin.http.staticfiles.Location;
import java.io.InputStream;
import java.util.Map;
import org.flywaydb.core.Flyway;

/**
 * Javalin host: migrates the in-memory H2 schema with Flyway, serves the SPA from static/ and the
 * app's REST endpoints under /api/. Every endpoint is registered here, as
 * {@code config.routes.get("/api/...", XController::method)} with a static handler method.
 */
public class Application {

    public static void main(String[] args) {
        int port = port(args);

        // Schema is built from empty on every start (Flyway migrations in db/migration).
        Flyway.configure()
                .dataSource(Database.dataSource())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        // Every change to a sheet's rows is kept with the sheet's today, so it can be seen as it stood on a past date.
        try {
            History.install(Database.dataSource());
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }

        Javalin.create(config -> {
            config.staticFiles.add("/static", Location.CLASSPATH);
            // Deep-link fallback: an unknown, non-API path returns index.html so a browser refresh
            // on a client route works.
            config.spaRoot.addHandler("/", Application::spa);

            // Readiness probe.
            config.routes.get("/actuator/health", Application::health);

            // While the signed-in user's screen shows the sheet as of a date, every change is refused
            // (409) before it runs, writing nothing; reads see the sheet as it stood then.
            config.routes.before("/api/sheets/{id}/*", Application::refuseAsOf);
            // A viewer may change nothing: every change on a sheet is refused (403) before it runs,
            // writing nothing. Loading a sheet is not a change; a bulk action goes through, refusing
            // each selected claim by its own rules (a viewer's role is allowed no action); a viewer's
            // bulk grade goes through and grades nobody, their bulk retire retires nobody, their bulk hold
            // holds nobody, and their plan generate and period generate go through and make nothing.
            config.routes.before("/api/sheets/{id}/*", Application::refuseViewer);
            // An archived sheet stays visible and refuses every change (409) before it runs, writing
            // nothing. A bulk action goes through, refusing each selected claim.
            config.routes.before("/api/sheets/{id}/*", Application::refuseArchived);
            // A change by a user acting under a delegation of the steward role is recorded for the
            // steward who delegated.
            config.routes.before("/api/sheets/{id}/*", Application::delegation);
            config.routes.after("/api/sheets/{id}/*", ctx -> Audit.actingFor(null));

            // REST endpoints. Every change is wrapped with Rollup.tracked, so its rollup lines
            // follow it in the audit.
            // The signed-in user's own preferences, kept per user across sheets.
            config.routes.get("/api/user/locale", UserController::locale);
            config.routes.post("/api/user/locale", UserController::setLocale);
            config.routes.get("/api/user/columns", UserController::columns);
            config.routes.post("/api/user/columns", UserController::setColumns);
            config.routes.post("/api/sheets/{id}/load", SheetController::load);
            config.routes.post("/api/sheets/{id}/archive", Rollup.tracked(SheetController::archive));
            config.routes.post("/api/sheets/{id}/today", Rollup.tracked(SheetController::setToday));
            // Clone holds the rollup locks of both sheets itself: it changes two sheets at once.
            config.routes.post("/api/sheets/{id}/clone", SheetCloneController::cloneSheet);
            config.routes.get("/api/sheets/{id}/descendants", SheetController::descendants);
            config.routes.get("/api/sheets/{id}/compare", SheetController::compare);
            config.routes.get("/api/sheets/{id}/snapshots/compare", SnapshotController::compare);
            config.routes.get("/api/sheets/{id}/search", SearchController::search);
            config.routes.get("/api/sheets/{id}/tree-people", SearchController::treePeople);
            config.routes.get("/api/sheets/{id}/people", PersonController::list);
            config.routes.post("/api/sheets/{id}/people", Rollup.tracked(PersonController::add));
            config.routes.post("/api/sheets/{id}/people/{personId}", Rollup.tracked(PersonController::update));
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", Rollup.tracked(PersonController::retire));
            config.routes.post("/api/sheets/{id}/people/{personId}/unretire", Rollup.tracked(PersonController::unretire));
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", Rollup.tracked(PersonController::hold));
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", Rollup.tracked(PersonController::watch));
            config.routes.post("/api/sheets/{id}/people/{personId}/flag", Rollup.tracked(PersonController::flag));
            config.routes.post("/api/sheets/{id}/people/{personId}/approver", Rollup.tracked(PersonController::setApprover));
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", Rollup.tracked(PersonController::addPatron));
            config.routes.post("/api/sheets/{id}/people/{personId}/aliases", Rollup.tracked(PersonController::addAlias));
            config.routes.post("/api/sheets/{id}/people/{personId}/merge", Rollup.tracked(PersonController::merge));
            config.routes.post("/api/sheets/{id}/people/{personId}/merge-undo", Rollup.tracked(PersonController::mergeUndo));
            config.routes.post("/api/sheets/{id}/people/{personId}/move", Rollup.tracked(PersonController::move));
            // Transfer holds the rollup locks of both sheets itself: it changes two sheets at once.
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer", PersonController::transfer);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer-undo", PersonController::transferUndo);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", Rollup.tracked(ClaimController::add));
            config.routes.post("/api/sheets/{id}/people/{personId}/claims/from-template", Rollup.tracked(ClaimController::fromTemplate));
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", Rollup.tracked(StatementController::take));
            config.routes.post("/api/sheets/{id}/people/{personId}/statement/cancel", Rollup.tracked(StatementController::cancel));
            // Quick-add holds the rollup lock itself: it is two changes (a person, a claim) in one.
            config.routes.post("/api/sheets/{id}/quick-add", ClaimController::quickAdd);
            config.routes.get("/api/sheets/{id}/tags", ClaimController::tagsUsed);
            config.routes.post("/api/sheets/{id}/paste-claims", ClaimController::paste); // holds the rollup lock itself
            config.routes.post("/api/sheets/{id}/claims/{claimId}", Rollup.tracked(ClaimController::update));
            // Registered before the status changes, whose {action} would match it too.
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lock", ClaimController::lock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/unlock", ClaimController::unlock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/redate", Rollup.tracked(ClaimController::redate));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/due-by", Rollup.tracked(ClaimController::setDueBy));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", Rollup.tracked(ClaimController::reassign));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", Rollup.tracked(ClaimController::defer));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/remind", Rollup.tracked(ClaimController::remind));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/waive", Rollup.tracked(ClaimController::waive));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/review-assign", ClaimController::assignReview);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/hold", Rollup.tracked(ClaimController::hold));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", Rollup.tracked(ClaimController::split));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/settle-part", ClaimController::settlePart);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/resettle", Rollup.tracked(ClaimController::resettle));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", Rollup.tracked(ClaimController::addProof));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/comment", Rollup.tracked(ClaimController::addComment));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/line", Rollup.tracked(ClaimController::addLine));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/share", Rollup.tracked(ClaimController::share));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", Rollup.tracked(ClaimController::changeStatus));
            // Bulk open holds the rollup lock itself: each claim it opens is a change of its own.
            config.routes.post("/api/sheets/{id}/bulk-open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/bulk-settle", ClaimController::bulkSettle);
            config.routes.post("/api/sheets/{id}/bulk-reassign", ClaimController::bulkReassign);
            config.routes.post("/api/sheets/{id}/bulk-redate", ClaimController::bulkRedate);
            config.routes.post("/api/sheets/{id}/bulk-void", ClaimController::bulkVoid);
            // Bulk grade holds the rollup lock itself: each person it grades is a change of its own.
            config.routes.post("/api/sheets/{id}/bulk-grade", PersonController::bulkGrade);
            config.routes.post("/api/sheets/{id}/bulk-retire", PersonController::bulkRetire);
            config.routes.post("/api/sheets/{id}/bulk-hold", PersonController::bulkHold);
            config.routes.post("/api/sheets/{id}/import-people", PersonController::importPeople);
            config.routes.get("/api/sheets/{id}/grades", GradeController::list);
            config.routes.post("/api/sheets/{id}/grades", GradeController::add);
            config.routes.post("/api/sheets/{id}/grades/retire", GradeController::retire);
            // A grade merge holds the rollup lock itself: each person it moves is written step by step.
            config.routes.post("/api/sheets/{id}/grades/merge", GradeController::merge);
            config.routes.get("/api/sheets/{id}/rates", RateController::list);
            config.routes.post("/api/sheets/{id}/rates", Rollup.tracked(RateController::set));
            config.routes.post("/api/sheets/{id}/rates/withdraw", Rollup.tracked(RateController::withdraw));
            config.routes.post("/api/sheets/{id}/import-rates", RateController::importRates);
            config.routes.get("/api/sheets/{id}/settings", SettingsController::list);
            config.routes.get("/api/sheets/{id}/policy-versions", SettingsController::policyVersionList);
            config.routes.post("/api/sheets/{id}/settings", Rollup.tracked(SettingsController::save));
            config.routes.post("/api/sheets/{id}/roles", Rollup.tracked(SettingsController::setRole));
            config.routes.get("/api/sheets/{id}/role", SettingsController::myRole);
            config.routes.get("/api/sheets/{id}/delegations", DelegationController::list);
            config.routes.post("/api/sheets/{id}/delegations", Rollup.tracked(DelegationController::add));
            config.routes.get("/api/sheets/{id}/holidays", HolidayController::list);
            config.routes.post("/api/sheets/{id}/holidays", Rollup.tracked(HolidayController::add));
            config.routes.get("/api/sheets/{id}/void-reasons", VoidReasonController::list);
            config.routes.get("/api/sheets/{id}/notes", NoteController::list);
            config.routes.post("/api/sheets/{id}/notes", Rollup.tracked(NoteController::add));
            config.routes.get("/api/sheets/{id}/audit", AuditController::list);
            config.routes.get("/api/sheets/{id}/activity", AuditController::activity);
            config.routes.get("/api/sheets/{id}/claims/{claimId}/timeline", AuditController::timeline);
            config.routes.post("/api/sheets/{id}/void-reasons", Rollup.tracked(VoidReasonController::add));
            config.routes.get("/api/sheets/{id}/pools", PoolController::list);
            config.routes.post("/api/sheets/{id}/pools", Rollup.tracked(PoolController::add));
            config.routes.post("/api/sheets/{id}/pools/{poolId}/members", Rollup.tracked(PoolController::addMember));
            config.routes.get("/api/sheets/{id}/crews", CrewController::list);
            config.routes.post("/api/sheets/{id}/crews", Rollup.tracked(CrewController::add));
            config.routes.post("/api/sheets/{id}/crews/{crewId}/members", Rollup.tracked(CrewController::addMember));
            config.routes.get("/api/sheets/{id}/plans", PlanController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/plans", Rollup.tracked(PlanController::add));
            config.routes.post("/api/sheets/{id}/plans/generate", Rollup.tracked(PlanController::generate));
            config.routes.post("/api/sheets/{id}/plans/{planId}/pause", Rollup.tracked(PlanController::pause));
            config.routes.post("/api/sheets/{id}/plans/{planId}/resume", Rollup.tracked(PlanController::resume));
            config.routes.post("/api/sheets/{id}/plans/{planId}/amount", Rollup.tracked(PlanController::changeAmount));
            config.routes.get("/api/sheets/{id}/templates", TemplateController::list);
            config.routes.post("/api/sheets/{id}/templates", Rollup.tracked(TemplateController::save));
            config.routes.get("/api/sheets/{id}/periods", PeriodController::list);
            config.routes.post("/api/sheets/{id}/periods", Rollup.tracked(PeriodController::add));
            config.routes.post("/api/sheets/{id}/periods/generate", Rollup.tracked(PeriodController::generate));
            config.routes.post("/api/sheets/{id}/openings", PeriodController::importOpenings);
            config.routes.post("/api/sheets/{id}/periods/generate-fy", Rollup.tracked(PeriodController::generateFy));
            config.routes.post("/api/sheets/{id}/periods/rollover", Rollup.tracked(PeriodController::rollover));
            config.routes.post("/api/sheets/{id}/periods/rollover/undo", Rollup.tracked(PeriodController::undoRollover));
            config.routes.post("/api/sheets/{id}/periods/generate-quarters", Rollup.tracked(PeriodController::generateQuarters));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/close", Rollup.tracked(PeriodController::close));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/soft-close", Rollup.tracked(PeriodController::softClose));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/reopen", Rollup.tracked(PeriodController::reopen));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/lock", PeriodController::lock);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/unlock", PeriodController::unlock);
        }).start(port);
    }

    private static void health(Context ctx) {
        ctx.json(Map.of("status", "UP"));
    }

    private static void refuseAsOf(Context ctx) {
        if (ctx.method() != HandlerType.POST || ctx.path().endsWith("/load")) {
            return;
        }
        if (SheetController.asOf(ctx) != null) {
            throw new ConflictResponse("the screen shows the sheet as of a date: it may not be changed");
        }
    }

    private static void refuseViewer(Context ctx) throws java.sql.SQLException {
        if (ctx.method() != HandlerType.POST) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.endsWith("/bulk-open") || path.endsWith("/bulk-settle")
                || path.endsWith("/bulk-reassign") || path.endsWith("/bulk-redate") || path.endsWith("/bulk-void") || path.endsWith("/bulk-grade")
                || path.endsWith("/bulk-retire") || path.endsWith("/bulk-hold") || path.endsWith("/plans/generate") || path.endsWith("/periods/generate")) {
            return;
        }
        String user = ctx.header(SheetController.USER_HEADER);
        if (user == null || user.isBlank()) {
            return; // the handler refuses a request that is not signed in
        }
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            if (SettingsController.isViewer(c, sheet, user.trim())) {
                throw new ForbiddenResponse("a viewer may change nothing on this sheet");
            }
        }
    }

    private static void refuseArchived(Context ctx) throws java.sql.SQLException {
        if (ctx.method() != HandlerType.POST) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load") || path.endsWith("/bulk-open") || path.endsWith("/bulk-settle")
                || path.endsWith("/bulk-reassign") || path.endsWith("/bulk-redate") || path.endsWith("/bulk-void")) {
            return;
        }
        String sheet = SheetController.sheetId(ctx);
        try (Connection c = Database.dataSource().getConnection()) {
            if (SheetController.archived(c, sheet)) {
                throw new ConflictResponse("the sheet is archived: it may not be changed");
            }
        }
    }

    private static void delegation(Context ctx) throws java.sql.SQLException {
        Audit.actingFor(null);
        if (ctx.method() != HandlerType.POST) {
            return;
        }
        String user = ctx.header(SheetController.USER_HEADER);
        String sheet = ctx.pathParam("id").trim();
        if (user == null || user.isBlank() || sheet.isEmpty()) {
            return;
        }
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SettingsController.STEWARD.equals(SettingsController.ownRoleOf(c, sheet, user.trim()))) {
                Audit.actingFor(DelegationController.delegator(c, sheet, user.trim()));
            }
        }
    }

    private static void spa(Context ctx) {
        if (ctx.path().startsWith("/api/")) {
            ctx.status(404);
            return;
        }
        InputStream index = Application.class.getResourceAsStream("/static/index.html");
        if (index == null) {
            ctx.status(404);
            return;
        }
        ctx.contentType("text/html").result(index);
    }

    private static int port(String[] args) {
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--port") && i + 1 < args.length) {
                return Integer.parseInt(args[i + 1]);
            }
            if (args[i].startsWith("--port=")) {
                return Integer.parseInt(args[i].substring("--port=".length()));
            }
        }
        String env = System.getenv("PORT");
        return env == null || env.isBlank() ? 3000 : Integer.parseInt(env);
    }
}
