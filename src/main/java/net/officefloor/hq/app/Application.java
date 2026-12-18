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

            // A viewer can change nothing: every change to a sheet is refused before its handler.
            config.routes.before("/api/sheets/{id}/*", SettingsController::refuseViewer);
            // An archived sheet can change no more: every change to it is refused before its handler.
            config.routes.before("/api/sheets/{id}/*", SheetController::refuseArchived);
            // A screen showing the sheet as of a date can change nothing: every change from it is refused before its handler.
            config.routes.before("/api/sheets/{id}/*", AsOfView::refuseChanges);

            // REST endpoints.
            config.routes.post("/api/sheets/{id}/load", SheetController::load);
            config.routes.post("/api/sheets/{id}/today", SheetController::setToday);
            config.routes.get("/api/sheets/{id}/locale", LocaleController::get);
            config.routes.post("/api/sheets/{id}/locale", LocaleController::set);
            config.routes.post("/api/sheets/{id}/archive", SheetController::archive);
            config.routes.post("/api/sheets/{id}/clone", CloneController::cloneSheet);
            config.routes.get("/api/sheets/{id}/people", PersonController::list);
            config.routes.get("/api/sheets/{id}/audit", AuditController::list);
            config.routes.get("/api/sheets/{id}/activity", AuditController::activity);
            config.routes.post("/api/sheets/{id}/people", PersonController::add);
            config.routes.post("/api/sheets/{id}/people/{personId}", PersonController::update);
            config.routes.post("/api/sheets/{id}/people/{personId}/grade", PersonController::setGrade);
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", PersonController::retire);
            config.routes.post("/api/sheets/{id}/people/{personId}/unretire", PersonController::unretire);
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", PersonController::hold);
            config.routes.post("/api/sheets/{id}/people/{personId}/flag", PersonController::flag);
            config.routes.post("/api/sheets/{id}/people/{personId}/approver", PersonController::approver);
            config.routes.post("/api/sheets/{id}/people/{personId}/move", PersonController::move);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge", MergeController::merge);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge-undo", MergeController::undo);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer", TransferController::transfer);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer-undo", TransferController::undo);
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", WatchController::toggle);
            config.routes.get("/api/sheets/{id}/watches", WatchController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", StatementController::take);
            config.routes.post("/api/sheets/{id}/people/{personId}/unstate", StatementController::cancel);
            config.routes.get("/api/sheets/{id}/patrons", PatronController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", PatronController::add);
            config.routes.get("/api/sheets/{id}/aliases", AliasController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/aliases", AliasController::add);
            config.routes.post("/api/sheets/{id}/quick-add", QuickAddController::add);
            config.routes.post("/api/sheets/{id}/paste-claims", PasteController::paste);
            config.routes.post("/api/sheets/{id}/import-people", PersonController::importPeople);
            config.routes.get("/api/sheets/{id}/claims", ClaimController::list);
            config.routes.get("/api/sheets/{id}/claims/{claimId}/timeline", AuditController::timeline);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", ClaimController::add);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims/from-template", ClaimController::fromTemplate);
            config.routes.get("/api/sheets/{id}/plans", PlanController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/plans", PlanController::add);
            config.routes.post("/api/sheets/{id}/plans/generate", PlanController::generate);
            config.routes.post("/api/sheets/{id}/plans/{planId}/pause", PlanController::pause);
            config.routes.post("/api/sheets/{id}/plans/{planId}/resume", PlanController::resume);
            config.routes.post("/api/sheets/{id}/plans/{planId}/amount", PlanController::changeAmount);
            config.routes.get("/api/sheets/{id}/templates", TemplateController::list);
            config.routes.post("/api/sheets/{id}/templates", TemplateController::save);
            config.routes.get("/api/sheets/{id}/pools", PoolController::list);
            config.routes.post("/api/sheets/{id}/pools", PoolController::add);
            config.routes.get("/api/sheets/{id}/pools/history", PoolController::history);
            config.routes.post("/api/sheets/{id}/pools/{poolId}/members", PoolController::addMember);
            config.routes.get("/api/sheets/{id}/crews", CrewController::list);
            config.routes.post("/api/sheets/{id}/crews", CrewController::add);
            config.routes.post("/api/sheets/{id}/crews/{crewId}/members", CrewController::addMember);
            config.routes.post("/api/sheets/{id}/claims/{claimId}", ClaimController::update);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/amount", ClaimController::updateAmount);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", ClaimController::reassign);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/share", ClaimController::share);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", ClaimController::defer);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/waive", ClaimController::waive);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/review-assign", ClaimController::assignReview);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/hold", ClaimController::hold);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/redate", ClaimController::redate);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/due-by", ClaimController::setDueBy);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", ClaimController::addProof);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/comment", ClaimController::addComment);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lines", ClaimController::addLine);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", ClaimController::split);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/settle-part", ClaimController::settlePart);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/remind", ClaimController::remind);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lock", ClaimController::lock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/unlock", ClaimController::unlock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", ClaimController::changeStatus);
            config.routes.post("/api/sheets/{id}/bulk-open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/bulk-settle", ClaimController::bulkSettle);
            config.routes.post("/api/sheets/{id}/bulk-reassign", ClaimController::bulkReassign);
            config.routes.post("/api/sheets/{id}/bulk-redate", ClaimController::bulkRedate);
            config.routes.post("/api/sheets/{id}/bulk-void", ClaimController::bulkVoid);
            config.routes.post("/api/sheets/{id}/bulk-grade", PersonController::bulkGrade);
            config.routes.post("/api/sheets/{id}/bulk-retire", PersonController::bulkRetire);
            config.routes.post("/api/sheets/{id}/bulk-hold", PersonController::bulkHold);
            config.routes.get("/api/sheets/{id}/rates", RateController::list);
            config.routes.post("/api/sheets/{id}/rates", RateController::set);
            config.routes.post("/api/sheets/{id}/rates/import", RateController::importRates);
            config.routes.post("/api/sheets/{id}/rates/withdraw", RateController::withdraw);
            config.routes.get("/api/sheets/{id}/rates/preview", RateController::preview);
            config.routes.get("/api/sheets/{id}/rates/inherited", RateController::inherited);
            config.routes.get("/api/sheets/{id}/settings", SettingsController::get);
            config.routes.post("/api/sheets/{id}/settings", SettingsController::set);
            config.routes.get("/api/sheets/{id}/policy-versions", SettingsController::policyVersions);
            config.routes.post("/api/sheets/{id}/roles", SettingsController::setRole);
            config.routes.get("/api/sheets/{id}/my-role", SettingsController::myRole);
            config.routes.get("/api/sheets/{id}/delegations", DelegationController::list);
            config.routes.post("/api/sheets/{id}/delegations", DelegationController::add);
            config.routes.get("/api/sheets/{id}/tags", ClaimController::tags);
            config.routes.get("/api/sheets/{id}/settle-batch", ClaimController::settleBatch);
            config.routes.get("/api/sheets/{id}/notes", NoteController::list);
            config.routes.post("/api/sheets/{id}/notes", NoteController::add);
            config.routes.get("/api/sheets/{id}/void-reasons", VoidReasonController::list);
            config.routes.post("/api/sheets/{id}/void-reasons", VoidReasonController::add);
            config.routes.get("/api/sheets/{id}/grades", GradeController::list);
            config.routes.post("/api/sheets/{id}/grades", GradeController::add);
            config.routes.post("/api/sheets/{id}/grades/retire", GradeController::retire);
            config.routes.post("/api/sheets/{id}/grades/merge", GradeController::merge);
            config.routes.get("/api/sheets/{id}/holidays", HolidayController::list);
            config.routes.post("/api/sheets/{id}/holidays", HolidayController::add);
            config.routes.get("/api/sheets/{id}/periods", PeriodController::list);
            config.routes.get("/api/sheets/{id}/consolidated", ConsolidatedController::get);
            config.routes.get("/api/sheets/{id}/compare", ConsolidatedController::compare);
            config.routes.get("/api/sheets/{id}/duplicates", DuplicateController::list);
            config.routes.get("/api/sheets/{id}/search", SearchController::search);
            config.routes.get("/api/sheets/{id}/tree-people", SearchController::treePeople);
            config.routes.post("/api/sheets/{id}/periods", PeriodController::add);
            config.routes.post("/api/sheets/{id}/periods/generate", PeriodController::generate);
            config.routes.post("/api/sheets/{id}/openings/import", OpeningController::importOpenings);
            config.routes.post("/api/sheets/{id}/periods/generate-fy", PeriodController::generateFy);
            config.routes.post("/api/sheets/{id}/periods/generate-quarters", PeriodController::generateQuarters);
            config.routes.post("/api/sheets/{id}/periods/rollover", PeriodController::rollover);
            config.routes.post("/api/sheets/{id}/periods/rollover/undo", PeriodController::undoRollover);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/close", PeriodController::close);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/soft-close", PeriodController::softClose);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/reopen", PeriodController::reopen);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/lock", PeriodController::lock);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/unlock", PeriodController::unlock);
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
