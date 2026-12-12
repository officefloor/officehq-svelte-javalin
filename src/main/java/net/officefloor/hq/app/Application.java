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

        // Schema is built from empty on every start (Flyway migrations in db/migration, and the
        // Java migrations listed here).
        Flyway.configure()
                .dataSource(Database.dataSource())
                .locations("classpath:db/migration")
                .javaMigrations(new V52__Claim_due_by_business_days(), new V58__Claim_terms(), new V122__Grade_added())
                .load()
                .migrate();

        Javalin.create(config -> {
            config.staticFiles.add("/static", Location.CLASSPATH);
            // Deep-link fallback: an unknown, non-API path returns index.html so a browser refresh
            // on a client route works.
            config.spaRoot.addHandler("/", Application::spa);

            // Readiness probe.
            config.routes.get("/actuator/health", Application::health);

            // A viewer may change nothing: every change to a sheet is refused for one.
            config.routes.before("/api/sheets/{id}/*", SheetController::refuseViewer);

            // An archived sheet may not be changed: every change to it is refused.
            config.routes.before("/api/sheets/{id}/*", SheetController::refuseArchived);

            // A screen shown as of a date may change nothing: every change is refused while it is set.
            config.routes.before("/api/sheets/{id}/*", AsOf::refuseChange);

            // Whom a user acting under a steward's delegation acts for, for their audit lines.
            config.routes.before("/api/sheets/{id}/*", Delegations::bind);
            config.routes.after("/api/sheets/{id}/*", Delegations::unbind);

            // The signed-in user's own locale (not a change to any sheet).
            config.routes.get("/api/user/locale", UserLocaleController::get);
            config.routes.post("/api/user/locale", UserLocaleController::save);

            // The signed-in user's own choice of people-list columns (not a change to any sheet).
            config.routes.get("/api/user/columns", UserColumnsController::get);
            config.routes.post("/api/user/columns", UserColumnsController::save);

            // REST endpoints.
            config.routes.post("/api/sheets/{id}/load", SheetController::load);
            config.routes.post("/api/sheets/{id}/today", SheetController::setToday);
            config.routes.post("/api/sheets/{id}/archive", SheetController::archive);
            config.routes.post("/api/sheets/{id}/clone", CloneController::cloneSheet);
            config.routes.get("/api/sheets/{id}/audit", AuditController::list);
            config.routes.get("/api/sheets/{id}/activity", AuditController::activity);
            config.routes.get("/api/sheets/{id}/descendants", ConsolidatedController::descendants);
            config.routes.get("/api/sheets/{id}/grade-dues", CompareController::gradeDues);
            config.routes.get("/api/sheets/{id}/search", SearchController::search);
            config.routes.get("/api/sheets/{id}/tree-people", SearchController::treePeople);
            config.routes.get("/api/sheets/{id}/duplicates", DuplicatesController::list);
            config.routes.get("/api/sheets/{id}/policy-versions", PolicyController::list);
            config.routes.get("/api/sheets/{id}/people", PersonController::list);
            config.routes.post("/api/sheets/{id}/people", PersonController::add);
            config.routes.post("/api/sheets/{id}/quick-add", QuickAddController::add);
            config.routes.post("/api/sheets/{id}/paste-claims", PasteController::paste);
            config.routes.post("/api/sheets/{id}/openings", OpeningController::paste);
            config.routes.post("/api/sheets/{id}/import-people", ImportPeopleController::importPeople);
            config.routes.post("/api/sheets/{id}/people/grade", PersonController::bulkGrade);
            config.routes.post("/api/sheets/{id}/people/retire", PersonController::bulkRetire);
            config.routes.post("/api/sheets/{id}/people/hold", PersonController::bulkHold);
            config.routes.put("/api/sheets/{id}/people/{personId}", PersonController::update);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", PersonController::statement);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement/cancel", PersonController::cancelStatement);
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", PersonController::retire);
            config.routes.post("/api/sheets/{id}/people/{personId}/unretire", PersonController::unretire);
            config.routes.post("/api/sheets/{id}/people/{personId}/flag", PersonController::flag);
            config.routes.post("/api/sheets/{id}/people/{personId}/approver", PersonController::setApprover);
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", PersonController::hold);
            config.routes.post("/api/sheets/{id}/people/{personId}/move", PersonController::move);
            config.routes.post("/api/sheets/{id}/people/{personId}/aliases", PersonController::addAlias);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge", MergeController::merge);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge-undo", MergeController::undo);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer", TransferController::transfer);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer-undo", TransferController::undo);
            config.routes.get("/api/sheets/{id}/patrons", PatronController::list);
            config.routes.get("/api/sheets/{id}/watches", WatchController::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", WatchController::set);
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", PatronController::add);
            config.routes.get("/api/sheets/{id}/claims", ClaimController::list);
            config.routes.get("/api/sheets/{id}/tags", ClaimController::tags);
            config.routes.post("/api/sheets/{id}/claims-open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/claims-settle", ClaimController::bulkSettle);
            config.routes.post("/api/sheets/{id}/claims-reassign", ClaimController::bulkReassign);
            config.routes.post("/api/sheets/{id}/claims-redate", ClaimController::bulkRedate);
            config.routes.post("/api/sheets/{id}/claims-void", ClaimController::bulkVoid);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", ClaimController::add);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims/from-template", TemplateController::addClaim);
            config.routes.put("/api/sheets/{id}/claims/{claimId}", ClaimController::update);
            config.routes.put("/api/sheets/{id}/claims/{claimId}/person", ClaimController::reassign);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/resettle", ClaimController::resettle);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", ClaimController::defer);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/remind", ClaimController::remind);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/waive", ClaimController::waive);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/hold", ClaimController::hold);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/shares", ClaimController::share);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", ClaimController::addProof);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", ClaimController::split);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/settle-part", ClaimController::settlePart);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/redate", ClaimController::redate);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/due-by", ClaimController::setDueBy);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/review-assign", ClaimController::assignReview);
            config.routes.get("/api/sheets/{id}/comments", CommentController::list);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/comments", CommentController::add);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lines", ClaimController::addLine);
            config.routes.get("/api/sheets/{id}/claims/{claimId}/timeline", AuditController::claimTimeline);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lock", ClaimController::lock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/unlock", ClaimController::unlock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", ClaimController::changeStatus);
            config.routes.get("/api/sheets/{id}/grades", GradeController::list);
            config.routes.post("/api/sheets/{id}/grades", GradeController::add);
            config.routes.post("/api/sheets/{id}/grades/retire", GradeController::retire);
            config.routes.post("/api/sheets/{id}/grades/merge", GradeController::merge);
            config.routes.get("/api/sheets/{id}/rates", RateController::list);
            config.routes.get("/api/sheets/{id}/rates/inherited", RateController::inherited);
            config.routes.post("/api/sheets/{id}/rates", RateController::set);
            config.routes.post("/api/sheets/{id}/rates/preview", RateController::preview);
            config.routes.post("/api/sheets/{id}/rates/import", RateController::importRates);
            config.routes.post("/api/sheets/{id}/rates/withdraw", RateController::withdraw);
            config.routes.get("/api/sheets/{id}/settings", SettingsController::get);
            config.routes.post("/api/sheets/{id}/settings", SettingsController::save);
            config.routes.post("/api/sheets/{id}/roles", SettingsController::setRole);
            config.routes.get("/api/sheets/{id}/my-role", SettingsController::myRole);
            config.routes.post("/api/sheets/{id}/delegations", Delegations::delegate);
            config.routes.get("/api/sheets/{id}/holidays", HolidayController::list);
            config.routes.post("/api/sheets/{id}/holidays", HolidayController::add);
            config.routes.get("/api/sheets/{id}/void-reasons", VoidReasonController::list);
            config.routes.post("/api/sheets/{id}/void-reasons", VoidReasonController::add);
            config.routes.get("/api/sheets/{id}/notes", NoteController::list);
            config.routes.post("/api/sheets/{id}/notes", NoteController::add);
            config.routes.get("/api/sheets/{id}/pools", PoolController::list);
            config.routes.post("/api/sheets/{id}/pools", PoolController::add);
            config.routes.post("/api/sheets/{id}/pools/{poolId}/members", PoolController::addMember);
            config.routes.get("/api/sheets/{id}/crews", CrewController::list);
            config.routes.post("/api/sheets/{id}/crews", CrewController::add);
            config.routes.post("/api/sheets/{id}/crews/{crewId}/members", CrewController::addMember);
            config.routes.get("/api/sheets/{id}/plans", PlanController::list);
            config.routes.post("/api/sheets/{id}/plans/generate", PlanController::generate);
            config.routes.post("/api/sheets/{id}/plans/{planId}/pause", PlanController::pause);
            config.routes.post("/api/sheets/{id}/plans/{planId}/resume", PlanController::resume);
            config.routes.post("/api/sheets/{id}/plans/{planId}/amount", PlanController::changeAmount);
            config.routes.post("/api/sheets/{id}/people/{personId}/plans", PlanController::add);
            config.routes.get("/api/sheets/{id}/templates", TemplateController::list);
            config.routes.post("/api/sheets/{id}/templates", TemplateController::save);
            config.routes.get("/api/sheets/{id}/periods", PeriodController::list);
            config.routes.post("/api/sheets/{id}/periods", PeriodController::add);
            config.routes.post("/api/sheets/{id}/periods/generate", PeriodController::generate);
            config.routes.post("/api/sheets/{id}/periods/generate-fy", PeriodController::generateFy);
            config.routes.post("/api/sheets/{id}/periods/rollover", PeriodController::rollover);
            config.routes.post("/api/sheets/{id}/periods/rollover/undo", PeriodController::undoRollover);
            config.routes.post("/api/sheets/{id}/periods/generate-quarters", PeriodController::generateQuarters);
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
