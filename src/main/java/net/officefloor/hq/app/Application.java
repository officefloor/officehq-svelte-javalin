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
        // The scratch database an as-of view is read from has the same schema.
        Flyway.configure()
                .dataSource(Database.scratch())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        try (java.sql.Connection c = Database.scratch().getConnection();
                java.sql.Statement st = c.createStatement()) {
            st.execute("SET REFERENTIAL_INTEGRITY FALSE");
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

            // A screen viewing the sheet as of a date changes nothing; its reads come from that date.
            config.routes.before("/api/*", AsOfView::refuseChange);
            config.routes.before("/api/*", AsOfView::enter);
            config.routes.after("/api/*", AsOfView::leave);
            // A change that went through is kept as a snapshot of its sheet, for as-of views.
            config.routes.after("/api/*", AsOfView::record);
            // A viewer may change nothing: every change by one is refused before its handler runs.
            config.routes.before("/api/*", SettingsController::refuseViewer);
            // An archived sheet changes no more: every change on it is refused before its handler runs.
            config.routes.before("/api/*", SheetController::refuseArchived);
            // Who the signed-in user acts for while a delegation holds: their audit lines carry it.
            config.routes.before("/api/*", DelegationController::noteActingFor);
            config.routes.after("/api/*", ctx -> Audit.actingFor(null, null, null));

            // REST endpoints.
            config.routes.post("/api/signin", SessionController::signIn);
            config.routes.post("/api/sheets/load", SessionController::loadSheet);
            config.routes.post("/api/users/locale", SessionController::setLocale);
            config.routes.post("/api/users/columns", SessionController::setColumns);
            config.routes.post("/api/sheets/today", SheetController::setToday);
            config.routes.post("/api/sheets/archive", SheetController::archive);
            config.routes.post("/api/sheets/clone", SheetCloneController::cloneSheet);
            config.routes.get("/api/sheets/{sheet}/people", PersonController::list);
            config.routes.post("/api/people", PersonController::add);
            config.routes.post("/api/people/bulk-grade", PersonController::bulkGrade);
            config.routes.post("/api/people/bulk-retire", PersonController::bulkRetire);
            config.routes.post("/api/people/bulk-hold", PersonController::bulkHold);
            config.routes.post("/api/people/import", PersonController::importPeople);
            config.routes.post("/api/people/{id}", PersonController::update);
            config.routes.post("/api/people/{id}/grade", PersonController::rowGrade);
            config.routes.post("/api/people/{id}/retire", PersonController::retire);
            config.routes.post("/api/people/{id}/unretire", PersonController::unretire);
            config.routes.post("/api/people/{id}/hold", PersonController::hold);
            config.routes.post("/api/people/{id}/flag", PersonController::flag);
            config.routes.post("/api/people/{id}/approver", PersonController::setApprover);
            config.routes.post("/api/people/{id}/patrons", PersonController::addPatron);
            config.routes.post("/api/people/{id}/watch", PersonController::watch);
            config.routes.post("/api/people/{id}/move", PersonController::move);
            config.routes.post("/api/people/{id}/aliases", PersonController::addAlias);
            config.routes.post("/api/people/{id}/merge", PersonController::merge);
            config.routes.post("/api/people/{id}/merge-undo", PersonController::mergeUndo);
            config.routes.post("/api/people/{id}/transfer", PersonController::transfer);
            config.routes.post("/api/people/{id}/transfer-undo", PersonController::transferUndo);
            config.routes.post("/api/quick-add", QuickAddController::add);
            config.routes.get("/api/sheets/{sheet}/claims", ClaimController::list);
            config.routes.get("/api/sheets/{sheet}/tags", ClaimController::tags);
            config.routes.get("/api/sheets/{sheet}/claims/{id}/timeline", AuditController::timeline);
            config.routes.post("/api/people/{id}/claims", ClaimController::add);
            config.routes.post("/api/people/{id}/claims/from-template", ClaimController::addFromTemplate);
            config.routes.post("/api/people/{id}/statement", StatementController::take);
            config.routes.post("/api/people/{id}/unstate", StatementController::cancel);
            config.routes.post("/api/claims/bulk-open", ClaimController::bulkOpen);
            config.routes.post("/api/claims/paste", ClaimController::paste);
            config.routes.post("/api/claims/bulk-settle", ClaimController::bulkSettle);
            config.routes.get("/api/sheets/{sheet}/settle-batch", ClaimController::lastBatch);
            config.routes.get("/api/sheets/{sheet}/duplicates", ClaimController::duplicates);
            config.routes.post("/api/claims/bulk-reassign", ClaimController::bulkReassign);
            config.routes.post("/api/claims/bulk-redate", ClaimController::bulkRedate);
            config.routes.post("/api/claims/bulk-void", ClaimController::bulkVoid);
            config.routes.post("/api/claims/{id}/reassign", ClaimController::reassign);
            config.routes.post("/api/claims/{id}/defer", ClaimController::defer);
            config.routes.post("/api/claims/{id}/hold", ClaimController::hold);
            config.routes.post("/api/claims/{id}/remind", ClaimController::remind);
            config.routes.post("/api/claims/{id}/waive", ClaimController::waive);
            config.routes.post("/api/claims/{id}/proof", ClaimController::addProof);
            config.routes.post("/api/claims/{id}/resettle", ClaimController::resettle);
            config.routes.post("/api/claims/{id}/split", ClaimController::split);
            config.routes.post("/api/claims/{id}/settle-part", ClaimController::settlePart);
            config.routes.post("/api/claims/{id}/redate", ClaimController::redate);
            config.routes.post("/api/claims/{id}/due-by", ClaimController::setDueBy);
            config.routes.get("/api/sheets/{sheet}/comments", CommentController::list);
            config.routes.post("/api/claims/{id}/comments", CommentController::add);
            config.routes.get("/api/sheets/{sheet}/claim-lines", ClaimLineController::list);
            config.routes.post("/api/claims/{id}/lines", ClaimLineController::add);
            config.routes.get("/api/sheets/{sheet}/claim-shares", ClaimShareController::list);
            config.routes.post("/api/claims/{id}/shares", ClaimShareController::add);
            config.routes.get("/api/sheets/{sheet}/review-assignees", ReviewAssignController::list);
            config.routes.post("/api/claims/{id}/review-assign", ReviewAssignController::assign);
            config.routes.post("/api/claims/{id}/lock", ClaimController::lock);
            config.routes.post("/api/claims/{id}/unlock", ClaimController::unlock);
            config.routes.post("/api/claims/{id}", ClaimController::update);
            config.routes.post("/api/claims/{id}/{action}", ClaimController::changeStatus);
            config.routes.get("/api/sheets/{sheet}/plans", PlanController::list);
            config.routes.post("/api/people/{id}/plans", PlanController::add);
            config.routes.post("/api/plans/generate", PlanController::generate);
            config.routes.post("/api/plans/{id}/pause", PlanController::pause);
            config.routes.post("/api/plans/{id}/resume", PlanController::resume);
            config.routes.post("/api/plans/{id}/amount", PlanController::changeAmount);
            config.routes.get("/api/sheets/{sheet}/grades", GradeController::list);
            config.routes.post("/api/grades", GradeController::add);
            config.routes.post("/api/grades/retire", GradeController::retire);
            config.routes.post("/api/grades/merge", PersonController::mergeGrade);
            config.routes.get("/api/sheets/{sheet}/rates", RateController::list);
            config.routes.post("/api/rates", RateController::set);
            config.routes.post("/api/rates/import", RateController::importRates);
            config.routes.post("/api/rates/withdraw", RateController::withdraw);
            config.routes.get("/api/sheets/{sheet}/rates/preview", RateController::preview);
            config.routes.get("/api/sheets/{sheet}/rates/inherited", RateController::inherited);
            config.routes.get("/api/sheets/{sheet}/holidays", HolidayController::list);
            config.routes.post("/api/holidays", HolidayController::add);
            config.routes.get("/api/sheets/{sheet}/notes", NoteController::list);
            config.routes.post("/api/notes", NoteController::add);
            config.routes.get("/api/sheets/{sheet}/void-reasons", VoidReasonController::list);
            config.routes.post("/api/void-reasons", VoidReasonController::add);
            config.routes.get("/api/sheets/{sheet}/pools", PoolController::list);
            config.routes.get("/api/sheets/{sheet}/descendants", ConsolidatedController::descendants);
            config.routes.get("/api/sheets/{sheet}/tree-people", ConsolidatedController::treePeople);
            config.routes.get("/api/sheets/{sheet}/compare", CompareController::compare);
            config.routes.get("/api/sheets/{sheet}/search", SearchController::search);
            config.routes.post("/api/pools", PoolController::add);
            config.routes.post("/api/pool-members", PoolController::addMember);
            config.routes.get("/api/sheets/{sheet}/crews", CrewController::list);
            config.routes.post("/api/crews", CrewController::add);
            config.routes.post("/api/crew-members", CrewController::addMember);
            config.routes.get("/api/sheets/{sheet}/templates", TemplateController::list);
            config.routes.post("/api/templates", TemplateController::save);
            config.routes.get("/api/sheets/{sheet}/periods", PeriodController::list);
            config.routes.post("/api/periods", PeriodController::add);
            config.routes.post("/api/openings/paste", OpeningController::paste);
            config.routes.post("/api/periods/generate", PeriodController::generate);
            config.routes.post("/api/periods/generate-fy", PeriodController::generateFiscalYear);
            config.routes.post("/api/periods/generate-quarters", PeriodController::generateQuarters);
            config.routes.post("/api/periods/rollover", PeriodController::rollover);
            config.routes.post("/api/periods/rollover/undo", PeriodController::rolloverUndo);
            config.routes.post("/api/periods/{id}/close", PeriodController::close);
            config.routes.post("/api/periods/{id}/soft-close", PeriodController::softClose);
            config.routes.post("/api/periods/{id}/reopen", PeriodController::reopen);
            config.routes.post("/api/periods/{id}/lock", PeriodController::lock);
            config.routes.post("/api/periods/{id}/unlock", PeriodController::unlock);
            config.routes.get("/api/sheets/{sheet}/settings", SettingsController::get);
            config.routes.post("/api/roles", SettingsController::setRole);
            config.routes.post("/api/settings", SettingsController::setSetting);
            config.routes.post("/api/delegations", DelegationController::delegate);
            config.routes.get("/api/sheets/{sheet}/audit", AuditController::list);
            config.routes.get("/api/sheets/{sheet}/activity", AuditController::activity);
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
