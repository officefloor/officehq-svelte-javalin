package net.officefloor.hq.app;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Handler;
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

            // REST endpoints. Every change to a sheet's data is Rollup.tracked: its audit lines
            // are followed by the figures it moved. Every change goes through change(): a viewer is
            // refused it, and so is anyone on an archived sheet (the bulk actions instead go
            // through with every selected item refused).
            // While a screen shows the sheet as of a date (AsOf), every read is answered as it stood
            // then (AsOf.view) and every change is refused (AsOf.guard).
            // A change made under a delegation of the steward role names whom it was made for.
            // The acting user's own locale: not a sheet's, and not audited.
            config.routes.get("/api/me/locale", LocaleController::get);
            config.routes.post("/api/me/locale", LocaleController::set);
            config.routes.before("/api/sheets/{id}/*", DelegationController.BEFORE);
            config.routes.after("/api/sheets/{id}/*", DelegationController.AFTER);
            // Reads the audit file as it stands: not a record of its own, and not shown as of a date.
            config.routes.get("/api/sheets/{id}/audit", AuditController::list);
            config.routes.get("/api/sheets/{id}/claims/{claimId}/timeline", AuditController::timeline);
            config.routes.get("/api/sheets/{id}/activity", AuditController::activity);
            config.routes.get("/api/sheets/{id}/delegations", AsOf.view(DelegationController::get));
            config.routes.post("/api/sheets/{id}/delegations", change(DelegationController::create));
            config.routes.post("/api/sheets/{id}/load", AsOf.view(SheetController::load));
            config.routes.post("/api/sheets/{id}/archive", change(Archive::archive));
            // Not Rollup.tracked: it takes both sheets' locks and records the clone's figures itself.
            config.routes.post("/api/sheets/{id}/clone", change(CloneController::cloneSheet));
            config.routes.post("/api/sheets/{id}/today", change(Rollup.tracked(SheetController::setToday)));
            config.routes.get("/api/sheets/{id}/search", AsOf.view(SearchController::search));
            config.routes.get("/api/sheets/{id}/tree-people", AsOf.view(SearchController::treePeople));
            config.routes.get("/api/sheets/{id}/compare", AsOf.view(SheetController::compare));
            config.routes.get("/api/sheets/{id}/holidays", AsOf.view(HolidayController::get));
            config.routes.get("/api/sheets/{id}/grades", AsOf.view(GradeController::get));
            // Not Rollup.tracked: retiring a grade moves no figure.
            config.routes.post("/api/sheets/{id}/grades/retire", change(GradeController::retire));
            config.routes.post("/api/sheets/{id}/grades", change(GradeController::add));
            // Rollup.tracked, and each person's figures recorded after their own change as well.
            // Not Rollup.tracked: it takes the lock and records each person's figures itself.
            config.routes.post("/api/sheets/{id}/grades/merge", change(GradeController::merge));
            config.routes.get("/api/sheets/{id}/tags", AsOf.view(ClaimController::tags));
            config.routes.post("/api/sheets/{id}/holidays", change(Rollup.tracked(HolidayController::create)));
            // Read from the store as it is now, filtered by the as-of date itself (NoteController.get).
            config.routes.get("/api/sheets/{id}/notes", NoteController::get);
            // Not Rollup.tracked: a note moves no figure.
            config.routes.post("/api/sheets/{id}/notes", change(NoteController::create));
            config.routes.get("/api/sheets/{id}/void-reasons", AsOf.view(VoidReasonController::get));
            config.routes.post("/api/sheets/{id}/void-reasons", change(VoidReasonController::create));
            config.routes.get("/api/sheets/{id}/pools", AsOf.view(PoolController::get));
            // Not Rollup.tracked: a pool moves no figure.
            config.routes.post("/api/sheets/{id}/pools", change(PoolController::create));
            config.routes.post("/api/sheets/{id}/pools/{poolId}/members", change(PoolController::addMember));
            config.routes.get("/api/sheets/{id}/crews", AsOf.view(CrewController::get));
            // Not Rollup.tracked: a crew moves no figure.
            config.routes.post("/api/sheets/{id}/crews", change(CrewController::create));
            config.routes.post("/api/sheets/{id}/crews/{crewId}/members", change(CrewController::addMember));
            config.routes.get("/api/sheets/{id}/templates", AsOf.view(TemplateController::get));
            // Not Rollup.tracked: a template moves no figure.
            config.routes.post("/api/sheets/{id}/templates", change(TemplateController::save));
            config.routes.get("/api/sheets/{id}/plans", AsOf.view(PlanController::list));
            // Not Rollup.tracked: a plan moves no figure until its claims are generated.
            config.routes.post("/api/sheets/{id}/people/{personId}/plans", change(PlanController::create));
            // Like a bulk action, a viewer's generate goes through and makes nothing (PlanController.generate).
            config.routes.post("/api/sheets/{id}/plans/{planId}/pause", change(PlanController::pause));
            config.routes.post("/api/sheets/{id}/plans/{planId}/resume", change(PlanController::resume));
            // Rollup.tracked: the plan's DRAFT claims take its new amount.
            config.routes.post("/api/sheets/{id}/plans/{planId}/amount", change(Rollup.tracked(PlanController::changeAmount)));
            config.routes.post("/api/sheets/{id}/plans/generate", AsOf.guard(Archive.guard(Rollup.tracked(PlanController::generate))));
            config.routes.get("/api/sheets/{id}/people", AsOf.view(PersonController::list));
            config.routes.get("/api/sheets/{id}/shares", AsOf.view(ShareController::list));
            config.routes.post("/api/sheets/{id}/people", change(Rollup.tracked(PersonController::create)));
            // Not Rollup.tracked: it takes the lock and records each person's figures itself.
            config.routes.post("/api/sheets/{id}/people/grade", AsOf.guard(PersonController::bulkGrade));
            // Not Rollup.tracked: it takes the lock and records each person's figures itself.
            config.routes.post("/api/sheets/{id}/people/retire", AsOf.guard(PersonController::bulkRetire));
            // Not Rollup.tracked: it takes the lock and records each person's figures itself.
            config.routes.post("/api/sheets/{id}/people/hold", AsOf.guard(PersonController::bulkHold));
            // Not Rollup.tracked: it takes the lock and records each person's figures itself.
            config.routes.post("/api/sheets/{id}/people/import", change(PersonController::importPeople));
            config.routes.post("/api/sheets/{id}/people/{personId}", change(Rollup.tracked(PersonController::update)));
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", change(Rollup.tracked(PersonController::statement)));
            config.routes.post("/api/sheets/{id}/people/{personId}/unstate", change(Rollup.tracked(PersonController::unstate)));
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", change(Rollup.tracked(PersonController::retire)));
            config.routes.post("/api/sheets/{id}/people/{personId}/unretire", change(Rollup.tracked(PersonController::unretire)));
            // Not Rollup.tracked: a move changes no figure, only the order the people are listed in.
            config.routes.post("/api/sheets/{id}/people/{personId}/move", change(PersonController::move));
            config.routes.post("/api/sheets/{id}/people/{personId}/flag", change(PersonController::flag));
            config.routes.post("/api/sheets/{id}/people/{personId}/approver", change(PersonController::setApprover));
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", change(Rollup.tracked(PersonController::hold)));
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", change(Rollup.tracked(PersonController::watch)));
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", change(Rollup.tracked(PersonController::addPatron)));
            config.routes.post("/api/sheets/{id}/people/{personId}/aliases", change(PersonController::addAlias));
            config.routes.post("/api/sheets/{id}/people/{personId}/merge", change(Rollup.tracked(PersonController::merge)));
            config.routes.post("/api/sheets/{id}/people/{personId}/merge-undo", change(Rollup.tracked(MergeController::undo)));
            // Not Rollup.tracked: it takes both sheets' locks and records each sheet's figures itself.
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer", change(TransferController::transfer));
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer-undo", change(TransferController::undo));
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", change(Rollup.tracked(ClaimController::create)));
            config.routes.post("/api/sheets/{id}/people/{personId}/claims/template", change(Rollup.tracked(TemplateController::addClaim)));
            // Not Rollup.tracked: it takes the lock and records each opening's figures itself.
            config.routes.post("/api/sheets/{id}/claims/open", AsOf.guard(ClaimController::bulkOpen));
            config.routes.post("/api/sheets/{id}/claims/settle", AsOf.guard(ClaimController::bulkSettle));
            config.routes.post("/api/sheets/{id}/claims/reassign", AsOf.guard(ClaimController::bulkReassign));
            config.routes.post("/api/sheets/{id}/claims/redate", AsOf.guard(ClaimController::bulkRedate));
            config.routes.post("/api/sheets/{id}/claims/void", AsOf.guard(ClaimController::bulkVoid));
            // Not Rollup.tracked: it takes the lock and records each line's figures itself.
            config.routes.post("/api/sheets/{id}/claims/paste", change(PasteController::paste));
            config.routes.post("/api/sheets/{id}/claims/{claimId}", change(Rollup.tracked(ClaimController::update)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/resettle", change(Rollup.tracked(ClaimController::resettle)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", change(Rollup.tracked(ClaimController::defer)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/hold", change(Rollup.tracked(ClaimController::hold)));
            // Not Rollup.tracked: a reminder moves no figure.
            // Not Rollup.tracked: assigning a review moves no figure.
            config.routes.post("/api/sheets/{id}/claims/{claimId}/review-assign", change(ClaimController::assignReview));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/waive", change(Rollup.tracked(ClaimController::waive)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/remind", change(ClaimController::remind));
            // Not Rollup.tracked: a comment moves no figure.
            config.routes.post("/api/sheets/{id}/claims/{claimId}/comments", change(ClaimController::addComment));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lines", change(Rollup.tracked(ClaimController::addLine)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/shares", change(Rollup.tracked(ShareController::share)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", change(ClaimController::addProof));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", change(Rollup.tracked(ClaimController::split)));
            // Not Rollup.tracked: it takes the lock and records the split's figures, then the settle's.
            config.routes.post("/api/sheets/{id}/claims/{claimId}/settle-part", change(ClaimController::settlePart));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/redate", change(Rollup.tracked(ClaimController::redate)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/due-by", change(Rollup.tracked(ClaimController::setDueBy)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", change(Rollup.tracked(ClaimController::reassign)));
            // Not Rollup.tracked: a claim's lock moves no figure and writes no audit line.
            config.routes.post("/api/sheets/{id}/claims/{claimId}/edit", change(ClaimController::lock));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/cancel", ClaimController::unlock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", change(Rollup.tracked(ClaimController::changeStatus)));
            // Not Rollup.tracked: it takes the lock and records its figures itself.
            config.routes.post("/api/sheets/{id}/quick-add", change(QuickAddController::create));
            config.routes.get("/api/sheets/{id}/rates", AsOf.view(RateController::list));
            config.routes.get("/api/sheets/{id}/rates/inherited", AsOf.view(RateController::inherited));
            config.routes.post("/api/sheets/{id}/rates", change(Rollup.tracked(RateController::set)));
            config.routes.post("/api/sheets/{id}/rates/withdraw", change(Rollup.tracked(RateController::withdraw)));
            // Not Rollup.tracked: it takes the lock and records each rate's figures itself.
            config.routes.post("/api/sheets/{id}/rates/import", change(RateController::importRates));
            config.routes.get("/api/sheets/{id}/settings", AsOf.view(SettingsController::get));
            config.routes.get("/api/sheets/{id}/policy", AsOf.view(SettingsController::policy));
            config.routes.post("/api/sheets/{id}/settings", change(Rollup.tracked(SettingsController::save)));
            config.routes.post("/api/sheets/{id}/roles", change(Rollup.tracked(SettingsController::setRole)));
            config.routes.get("/api/sheets/{id}/periods", AsOf.view(PeriodController::list));
            config.routes.post("/api/sheets/{id}/periods", change(Rollup.tracked(PeriodController::create)));
            config.routes.post("/api/sheets/{id}/periods/generate", change(Rollup.tracked(PeriodController::generate)));
            config.routes.post("/api/sheets/{id}/periods/generate-fy", change(Rollup.tracked(PeriodController::generateFiscalYear)));
            config.routes.post("/api/sheets/{id}/periods/rollover", change(Rollup.tracked(PeriodController::rollover)));
            config.routes.post("/api/sheets/{id}/periods/rollover/undo", change(Rollup.tracked(PeriodController::undoRollover)));
            config.routes.post("/api/sheets/{id}/periods/generate-quarters", change(Rollup.tracked(PeriodController::generateQuarters)));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/close", change(Rollup.tracked(PeriodController::close)));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/soft-close", change(Rollup.tracked(PeriodController::softClose)));
            // Not Rollup.tracked: an opening balance moves no rollup figure.
            config.routes.post("/api/sheets/{id}/openings/import", change(OpeningController::importOpenings));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/reopen", change(Rollup.tracked(PeriodController::reopen)));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/lock", change(PeriodController::lock));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/unlock", change(PeriodController::unlock));
        }).start(port);
    }

    /** A change to a sheet: refused while shown as of a date, for a viewer, and on an archived sheet. */
    private static Handler change(Handler handler) {
        return AsOf.guard(Viewer.guard(Archive.guard(handler)));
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
