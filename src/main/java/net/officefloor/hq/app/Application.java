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

            // A viewer, or anyone on an archived sheet, changes nothing: refused before any sheet endpoint
            // that writes.
            config.routes.before("/api/sheets/{id}/*", RoleController::refuseViewer);
            // A screen shown as of a date (AsOfView) changes nothing: every change is refused, and every
            // read below is answered from the sheet as it stood then.
            config.routes.before("/api/sheets/{id}/*", AsOfView::refuseChange);

            // REST endpoints.
            config.routes.post("/api/signin", SessionController::signIn);
            config.routes.get("/api/user/locale", SessionController::getLocale);
            config.routes.put("/api/user/locale", SessionController::setLocale);
            config.routes.get("/api/user/columns/{sheet}", ColumnController::get);
            config.routes.put("/api/user/columns/{sheet}", ColumnController::set);
            config.routes.get("/api/sheets/{id}", SheetController::load);
            config.routes.post("/api/sheets/{id}/today", SheetController::setToday);
            config.routes.post("/api/sheets/{id}/archive", SheetController::archive);
            config.routes.post("/api/sheets/{id}/clone", CloneController::cloneSheet);
            config.routes.get("/api/sheets/{id}/people", AsOfView.wrap(PersonController::list));
            config.routes.post("/api/sheets/{id}/people", PersonController::add);
            config.routes.post("/api/sheets/{id}/people/grade", PersonController::bulkGrade);
            config.routes.post("/api/sheets/{id}/people/retire", PersonController::bulkRetire);
            config.routes.post("/api/sheets/{id}/people/hold", PersonController::bulkHold);
            config.routes.post("/api/sheets/{id}/people/import", PersonController::importPeople);
            config.routes.put("/api/sheets/{id}/people/{personId}", PersonController::update);
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", PersonController::retire);
            config.routes.post("/api/sheets/{id}/people/{personId}/grade", PersonController::grade);
            config.routes.post("/api/sheets/{id}/people/{personId}/unretire", PersonController::unretire);
            config.routes.post("/api/sheets/{id}/people/{personId}/move", PersonController::move);
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", PersonController::hold);
            config.routes.post("/api/sheets/{id}/people/{personId}/flag", PersonController::flag);
            config.routes.post("/api/sheets/{id}/people/{personId}/approver", PersonController::approver);
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", WatchController::set);
            config.routes.get("/api/sheets/{id}/watches", AsOfView.wrap(WatchController::list));
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", PersonController::addPatron);
            config.routes.post("/api/sheets/{id}/people/{personId}/aliases", PersonController::addAlias);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge", PersonController::merge);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge-undo", PersonController::mergeUndo);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer", TransferController::transfer);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer-undo", TransferController::undo);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", StatementController::take);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement/cancel", StatementController::cancel);
            config.routes.post("/api/sheets/{id}/quick-add", QuickAddController::add);
            config.routes.get("/api/sheets/{id}/claims", AsOfView.wrap(ClaimController::list));
            config.routes.get("/api/sheets/{id}/tags", AsOfView.wrap(ClaimController::tags));
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", ClaimController::add);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims/template", TemplateController::addClaim);
            config.routes.get("/api/sheets/{id}/templates", AsOfView.wrap(TemplateController::list));
            config.routes.get("/api/sheets/{id}/pools", AsOfView.wrap(PoolController::list));
            config.routes.get("/api/sheets/{id}/pool-history", PoolController::history);
            config.routes.post("/api/sheets/{id}/pools", PoolController::add);
            config.routes.post("/api/sheets/{id}/pool-members", PoolController::addMember);
            config.routes.get("/api/sheets/{id}/crews", AsOfView.wrap(CrewController::list));
            config.routes.post("/api/sheets/{id}/crews", CrewController::add);
            config.routes.post("/api/sheets/{id}/crew-members", CrewController::addMember);
            config.routes.post("/api/sheets/{id}/templates", TemplateController::save);
            config.routes.put("/api/sheets/{id}/claims/{claimId}", ClaimController::update);
            config.routes.post("/api/sheets/{id}/claims/paste", PasteController::paste);
            config.routes.get("/api/sheets/{id}/openings", AsOfView.wrap(OpeningController::list));
            config.routes.post("/api/sheets/{id}/openings/import", OpeningController::importOpenings);
            config.routes.post("/api/sheets/{id}/claims/open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/claims/settle", ClaimController::bulkSettle);
            config.routes.post("/api/sheets/{id}/claims/reassign", ClaimController::bulkReassign);
            config.routes.post("/api/sheets/{id}/claims/redate", ClaimController::bulkRedate);
            config.routes.post("/api/sheets/{id}/claims/void", ClaimController::bulkVoid);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", ClaimController::reassign);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/resettle", ClaimController::resettle);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", ClaimController::defer);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", ClaimController::addProof);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/comments", ClaimController::addComment);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lines", ClaimController::addLine);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", ClaimController::split);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/settle-part", ClaimController::settlePart);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/redate", ClaimController::redate);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/due-by", ClaimController::setDueBy);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lock", ClaimController::lock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/remind", ClaimController::remind);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/waive", ClaimController::waive);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/assign-review", ClaimController::assignReview);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/hold", ClaimController::hold);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/shares", ClaimController::share);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/unlock", ClaimController::unlock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", ClaimController::changeStatus);
            config.routes.get("/api/sheets/{id}/plans", AsOfView.wrap(PlanController::list));
            config.routes.post("/api/sheets/{id}/people/{personId}/plans", PlanController::add);
            config.routes.post("/api/sheets/{id}/plans/generate", PlanController::generate);
            config.routes.post("/api/sheets/{id}/plans/{planId}/pause", PlanController::pause);
            config.routes.post("/api/sheets/{id}/plans/{planId}/resume", PlanController::resume);
            config.routes.post("/api/sheets/{id}/plans/{planId}/amount", PlanController::changeAmount);
            config.routes.get("/api/sheets/{id}/rates", AsOfView.wrap(RateController::list));
            config.routes.put("/api/sheets/{id}/rates", RateController::set);
            config.routes.post("/api/sheets/{id}/rates/import", RateController::importRates);
            config.routes.post("/api/sheets/{id}/rates/withdraw", RateController::withdraw);
            config.routes.get("/api/sheets/{id}/descendants/figures", ConsolidatedController::figures);
            config.routes.get("/api/sheets/{id}/tree/people", ConsolidatedController::treePeople);
            config.routes.get("/api/sheets/{id}/grade-due-totals", ConsolidatedController::gradeDueTotals);
            config.routes.get("/api/sheets/{id}/search", SearchController::search);
            config.routes.get("/api/sheets/{id}/rates/inherited", AsOfView.wrap(RateController::inherited));
            config.routes.get("/api/sheets/{id}/roles", AsOfView.wrap(RoleController::list));
            config.routes.put("/api/sheets/{id}/roles", RoleController::set);
            config.routes.get("/api/sheets/{id}/roles/mine", AsOfView.wrap(RoleController::mine));
            config.routes.get("/api/sheets/{id}/delegations", AsOfView.wrap(DelegationController::list));
            config.routes.post("/api/sheets/{id}/delegations", DelegationController::add);
            config.routes.get("/api/sheets/{id}/settings", AsOfView.wrap(SettingController::list));
            config.routes.put("/api/sheets/{id}/settings", SettingController::set);
            config.routes.get("/api/sheets/{id}/policy", AsOfView.wrap(SettingController::policy));
            config.routes.get("/api/sheets/{id}/holidays", AsOfView.wrap(HolidayController::list));
            config.routes.post("/api/sheets/{id}/holidays", HolidayController::add);
            config.routes.get("/api/sheets/{id}/grades", AsOfView.wrap(GradeController::list));
            config.routes.post("/api/sheets/{id}/grades", GradeController::add);
            config.routes.post("/api/sheets/{id}/grades/retire", GradeController::retire);
            config.routes.post("/api/sheets/{id}/grades/merge", GradeController::merge);
            config.routes.get("/api/sheets/{id}/void-reasons", AsOfView.wrap(VoidReasonController::list));
            config.routes.post("/api/sheets/{id}/void-reasons", VoidReasonController::add);
            config.routes.get("/api/sheets/{id}/notes", NoteController::list);
            config.routes.post("/api/sheets/{id}/notes", NoteController::add);
            config.routes.get("/api/sheets/{id}/audit", AuditController::list);
            config.routes.get("/api/sheets/{id}/activity", AuditController::activity);
            config.routes.get("/api/sheets/{id}/duplicates", AsOfView.wrap(DuplicateController::list));
            config.routes.get("/api/sheets/{id}/snapshot-compare", AsOfView.wrap(SnapshotCompareController::compare));
            config.routes.get("/api/sheets/{id}/claims/{claimId}/timeline", AuditController::claimTimeline);
            config.routes.get("/api/sheets/{id}/periods", AsOfView.wrap(PeriodController::list));
            config.routes.post("/api/sheets/{id}/periods", PeriodController::add);
            config.routes.post("/api/sheets/{id}/periods/generate", PeriodController::generate);
            config.routes.post("/api/sheets/{id}/periods/generate-fy", PeriodController::generateFiscalYear);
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
