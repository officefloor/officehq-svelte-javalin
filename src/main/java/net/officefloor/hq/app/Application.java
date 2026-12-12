package net.officefloor.hq.app;

import io.javalin.Javalin;
import io.javalin.http.Context;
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

        Javalin.create(config -> {
            config.staticFiles.add("/static", Location.CLASSPATH);
            // Deep-link fallback: an unknown, non-API path returns index.html so a browser refresh
            // on a client route works.
            config.spaRoot.addHandler("/", Application::spa);

            // Readiness probe.
            config.routes.get("/actuator/health", Application::health);

            // A screen showing the sheet as of a date changes nothing, and reads the sheet as it stood then.
            config.routes.before("/api/sheets/{id}/*", AsOfController::before);
            config.routes.after("/api/*", AsOfController::after);
            // A viewer changes nothing on a sheet.
            config.routes.before("/api/sheets/{id}/*", RoleController::refuseViewer);
            // An archived sheet changes no more.
            config.routes.before("/api/sheets/{id}/*", SheetController::refuseArchived);
            // Who the signed-in user acts for under a delegation of the steward role (audit for=).
            config.routes.before("/api/sheets/{id}/*", RoleController::actingBefore);
            config.routes.after("/api/*", RoleController::actingAfter);

            // REST endpoints.
            config.routes.post("/api/signin", SessionController::signIn);
            config.routes.get("/api/locale", LocaleController::get);
            config.routes.post("/api/locale", LocaleController::set);
            config.routes.get("/api/columns", ColumnsController::get);
            config.routes.post("/api/columns", ColumnsController::set);
            config.routes.post("/api/sheets/{id}/load", SessionController::loadSheet);
            config.routes.post("/api/sheets/{id}/today", SheetController::setToday);
            config.routes.post("/api/sheets/{id}/archive", SheetController::archive);
            config.routes.post("/api/sheets/{id}/clone", CloneController::cloneSheet);
            config.routes.get("/api/sheets/{id}/people", PersonController::list);
            config.routes.get("/api/sheets/{id}/snapshots", PersonController::snapshotList);
            config.routes.post("/api/sheets/{id}/people", PersonController::add);
            config.routes.post("/api/sheets/{id}/people/{personId}", PersonController::update);
            config.routes.post("/api/sheets/{id}/people-bulk/grade", PersonController::bulkGrade);
            config.routes.post("/api/sheets/{id}/people-bulk/retire", PersonController::bulkRetire);
            config.routes.post("/api/sheets/{id}/people-bulk/hold", PersonController::bulkHold);
            config.routes.post("/api/sheets/{id}/people-import", PersonController::importPeople);
            config.routes.post("/api/sheets/{id}/people/{personId}/grade", PersonController::grade);
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", PersonController::retire);
            config.routes.post("/api/sheets/{id}/people/{personId}/unretire", PersonController::unretire);
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", PersonController::hold);
            config.routes.post("/api/sheets/{id}/people/{personId}/move", PersonController::move);
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", WatchController::watch);
            config.routes.get("/api/sheets/{id}/watches", WatchController::list);
            config.routes.get("/api/sheets/{id}/flags", FlagController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/flag", FlagController::flag);
            config.routes.get("/api/sheets/{id}/approvers", ApproverController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/approver", ApproverController::set);
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", PersonController::addPatron);
            config.routes.post("/api/sheets/{id}/people/{personId}/aliases", PersonController::addAlias);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge", PersonController::merge);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge/undo", PersonController::undoMerge);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer", TransferController::transfer);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer-undo", TransferController::undo);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", StatementController::take);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement/cancel", StatementController::cancel);
            config.routes.post("/api/sheets/{id}/quick-add", QuickAddController::add);
            config.routes.get("/api/sheets/{id}/claims", ClaimController::list);
            config.routes.get("/api/sheets/{id}/tags", ClaimController::usedTags);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", ClaimController::add);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims-from-template", TemplateController::addClaim);
            config.routes.get("/api/sheets/{id}/templates", TemplateController::list);
            config.routes.post("/api/sheets/{id}/templates", TemplateController::save);
            config.routes.post("/api/sheets/{id}/claims-paste", PasteController::paste);
            config.routes.get("/api/sheets/{id}/plans", PlanController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/plans", PlanController::add);
            config.routes.post("/api/sheets/{id}/plans/generate", PlanController::generate);
            config.routes.post("/api/sheets/{id}/plans/{planId}/pause", PlanController::pause);
            config.routes.post("/api/sheets/{id}/plans/{planId}/resume", PlanController::resume);
            config.routes.post("/api/sheets/{id}/plans/{planId}/amount", PlanController::changeAmount);
            config.routes.post("/api/sheets/{id}/claims-bulk/open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/claims-bulk/settle", ClaimController::bulkSettle);
            config.routes.post("/api/sheets/{id}/claims-bulk/reassign", ClaimController::bulkReassign);
            config.routes.post("/api/sheets/{id}/claims-bulk/redate", ClaimController::bulkRedate);
            config.routes.post("/api/sheets/{id}/claims-bulk/void", ClaimController::bulkVoid);
            config.routes.post("/api/sheets/{id}/claims/{claimId}", ClaimController::update);
            config.routes.get("/api/sheets/{id}/claims/{claimId}/timeline", ClaimController::timeline);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", ClaimController::reassign);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/resettle", ClaimController::resettle);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", ClaimController::defer);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/remind", ClaimController::remind);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/waive", ClaimController::waive);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/review-assign", ClaimController::assignReview);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/hold", ClaimController::hold);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/share", ShareController::share);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", ClaimController::addProof);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/comment", ClaimController::addComment);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/line", ClaimController::addLine);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", ClaimController::split);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/settle-part", ClaimController::settlePart);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/redate", ClaimController::redate);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/due-by", ClaimController::setDueBy);
            config.routes.get("/api/sheets/{id}/claim-locks", ClaimLockController::list);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lock", ClaimLockController::lock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/unlock", ClaimLockController::unlock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", ClaimController::changeStatus);
            config.routes.get("/api/sheets/{id}/rates", RateController::list);
            config.routes.post("/api/sheets/{id}/rates", RateController::set);
            config.routes.post("/api/sheets/{id}/rates-import", RateController::importRates);
            config.routes.post("/api/sheets/{id}/rates/withdraw", RateController::withdraw);
            config.routes.get("/api/sheets/{id}/rates/preview", RateController::preview);
            config.routes.get("/api/sheets/{id}/rates/inherited", RateController::inherited);
            config.routes.get("/api/sheets/{id}/search", SearchController::search);
            config.routes.get("/api/sheets/{id}/descendants/totals", SheetController::descendantTotals);
            config.routes.get("/api/sheets/{id}/grade-totals", SheetController::gradeTotals);
            config.routes.get("/api/sheets/{id}/roles", RoleController::list);
            config.routes.post("/api/sheets/{id}/roles", RoleController::set);
            config.routes.get("/api/sheets/{id}/delegations", RoleController::delegations);
            config.routes.post("/api/sheets/{id}/delegations", RoleController::delegate);
            config.routes.get("/api/sheets/{id}/settings", SettingController::list);
            config.routes.post("/api/sheets/{id}/settings", SettingController::set);
            config.routes.get("/api/sheets/{id}/grades", GradeController::list);
            config.routes.post("/api/sheets/{id}/grades", GradeController::add);
            config.routes.get("/api/sheets/{id}/grades/retired", GradeController::retiredList);
            config.routes.post("/api/sheets/{id}/grades/retired", GradeController::retire);
            config.routes.post("/api/sheets/{id}/grades/merge", PersonController::mergeGrades);
            config.routes.get("/api/sheets/{id}/holidays", HolidayController::list);
            config.routes.post("/api/sheets/{id}/holidays", HolidayController::add);
            config.routes.get("/api/sheets/{id}/audit", AuditController::list);
            config.routes.get("/api/sheets/{id}/activity", AuditController::activity);
            config.routes.get("/api/sheets/{id}/void-reasons", VoidReasonController::list);
            config.routes.post("/api/sheets/{id}/void-reasons", VoidReasonController::add);
            config.routes.get("/api/sheets/{id}/notes", NoteController::list);
            config.routes.post("/api/sheets/{id}/notes", NoteController::add);
            config.routes.get("/api/sheets/{id}/pools", PoolController::list);
            config.routes.get("/api/sheets/{id}/pools/history", PoolController::history);
            config.routes.post("/api/sheets/{id}/pools", PoolController::add);
            config.routes.post("/api/sheets/{id}/pools/{name}/members", PoolController::addMember);
            config.routes.get("/api/sheets/{id}/crews", CrewController::list);
            config.routes.post("/api/sheets/{id}/crews", CrewController::add);
            config.routes.post("/api/sheets/{id}/crews/{name}/members", CrewController::addMember);
            config.routes.get("/api/sheets/{id}/periods", PeriodController::list);
            config.routes.post("/api/sheets/{id}/periods", PeriodController::add);
            config.routes.post("/api/sheets/{id}/openings-import", PeriodController::importOpenings);
            config.routes.post("/api/sheets/{id}/periods/generate", PeriodController::generate);
            config.routes.post("/api/sheets/{id}/periods/generate-fy", PeriodController::generateFy);
            config.routes.post("/api/sheets/{id}/periods/rollover", PeriodController::rollover);
            config.routes.post("/api/sheets/{id}/periods/rollover/undo", PeriodController::undoRollover);
            config.routes.post("/api/sheets/{id}/periods/generate-quarters", PeriodController::generateQuarters);
            config.routes.post("/api/sheets/{id}/periods/{name}/close", PeriodController::close);
            config.routes.post("/api/sheets/{id}/periods/{name}/soft-close", PeriodController::softClose);
            config.routes.post("/api/sheets/{id}/periods/{name}/reopen", PeriodController::reopen);
            config.routes.post("/api/sheets/{id}/periods/{name}/lock", PeriodController::lock);
            config.routes.post("/api/sheets/{id}/periods/{name}/unlock", PeriodController::unlock);
        }).start(port);
    }

    private static void health(Context ctx) {
        ctx.json(Map.of("status", "UP"));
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
