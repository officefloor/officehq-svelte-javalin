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
        // The as-of copy has the same schema; it only ever holds one sheet as of a past date (AsOf).
        Flyway.configure()
                .dataSource(Database.asOfCopy())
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

            // A viewer may change nothing: every POST to a sheet by a viewer is refused, except
            // loading it, the bulk actions, which refuse each selected item themselves, and generating
            // the plans' claims, which makes nothing for a viewer (each claim is skipped, as one the form refuses),
            // and generating monthly periods, which likewise makes none for a viewer.
            // A screen showing the sheet as of a date may change nothing: every POST sent with an as-of
            // date is refused, except loading the sheet.
            config.routes.before("/api/sheets/{id}/*", AsOf::refuse);
            config.routes.before("/api/sheets/{id}/*", Application::refuseViewer);
            // An archived sheet may not be changed: every POST to it is refused, except loading it,
            // archiving (which refuses itself) and the bulk actions, which refuse each item themselves.
            config.routes.before("/api/sheets/{id}/*", Application::refuseArchived);
            // A change by a user acting as a steward by delegation names, on its audit lines, the
            // steward who delegated.
            config.routes.before("/api/sheets/{id}/*", Application::actingFor);
            config.routes.after("/api/sheets/{id}/*", ctx -> Audit.clearActor());
            // Whatever a change moved is kept in the history an as-of view reads.
            config.routes.after("/api/sheets/{id}/*", AsOf::recordAfter);

            // REST endpoints.
            config.routes.post("/api/signin", SheetController::signIn);
            config.routes.post("/api/locale", LocaleController::save);
            config.routes.post("/api/columns", ColumnsController::save);
            config.routes.post("/api/sheets/{id}/load", SheetController::load);
            config.routes.post("/api/sheets/{id}/today", SheetController::setToday);
            config.routes.post("/api/sheets/{id}/archive", SheetController::archive);
            config.routes.post("/api/sheets/{id}/clone", CloneController::cloneSheet);
            config.routes.get("/api/sheets/{id}/descendants", SheetController::descendants);
            config.routes.get("/api/sheets/{id}/compare/{other}", SheetController::compare);
            config.routes.get("/api/sheets/{id}/tree-search", SearchController::treeSearch);
            config.routes.get("/api/sheets/{id}/tree-export", SearchController::treeExport);
            config.routes.get("/api/sheets/{id}/snapshot-compare", SnapshotController::compare);
            config.routes.get("/api/sheets/{id}/people", AsOf.read(PersonController::list));
            config.routes.post("/api/sheets/{id}/people", PersonController::add);
            config.routes.post("/api/sheets/{id}/people/grade", PersonController::bulkGrade);
            config.routes.post("/api/sheets/{id}/people/retire", PersonController::bulkRetire);
            config.routes.post("/api/sheets/{id}/people/hold", PersonController::bulkHold);
            config.routes.post("/api/sheets/{id}/people/import", PersonController::importPeople);
            config.routes.post("/api/sheets/{id}/people/{personId}", PersonController::update);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", PersonController::statement);
            config.routes.post("/api/sheets/{id}/people/{personId}/unstate", PersonController::unstate);
            config.routes.post("/api/sheets/{id}/people/{personId}/grade", PersonController::inlineGrade);
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", PersonController::retire);
            config.routes.post("/api/sheets/{id}/people/{personId}/unretire", PersonController::unretire);
            config.routes.post("/api/sheets/{id}/people/{personId}/flag", PersonController::flag);
            config.routes.post("/api/sheets/{id}/people/{personId}/approver", PersonController::approver);
            config.routes.post("/api/sheets/{id}/people/{personId}/move", PersonController::move);
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", PersonController::hold);
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", PersonController::addPatron);
            config.routes.post("/api/sheets/{id}/people/{personId}/aliases", PersonController::addAlias);
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", PersonController::watch);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge", PersonController::merge);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge-undo", PersonController::mergeUndo);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer", PersonController::transfer);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer-undo", PersonController::transferUndo);
            config.routes.post("/api/sheets/{id}/quick-add", QuickAddController::add);
            config.routes.post("/api/sheets/{id}/paste", PasteController::paste);
            config.routes.get("/api/sheets/{id}/claims", AsOf.read(ClaimController::list));
            config.routes.get("/api/sheets/{id}/audit", AuditController::list);
            config.routes.get("/api/sheets/{id}/activity", AuditController::activity);
            config.routes.get("/api/sheets/{id}/claims/{claimId}/timeline", AuditController::timeline);
            config.routes.get("/api/sheets/{id}/tags", ClaimController::usedTags);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", ClaimController::add);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims/from-template", TemplateController::addClaim);
            config.routes.get("/api/sheets/{id}/templates", AsOf.read(TemplateController::list));
            config.routes.post("/api/sheets/{id}/templates", TemplateController::save);
            config.routes.get("/api/sheets/{id}/pools", AsOf.read(PoolController::list));
            config.routes.post("/api/sheets/{id}/pools", PoolController::add);
            config.routes.post("/api/sheets/{id}/pools/members", PoolController::addMember);
            config.routes.get("/api/sheets/{id}/crews", AsOf.read(CrewController::list));
            config.routes.post("/api/sheets/{id}/crews", CrewController::add);
            config.routes.post("/api/sheets/{id}/crews/members", CrewController::addMember);
            config.routes.post("/api/sheets/{id}/claims/open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/claims/settle", ClaimController::bulkSettle);
            config.routes.get("/api/sheets/{id}/claims/settle-batch", AsOf.read(ClaimController::lastSettleBatch));
            config.routes.post("/api/sheets/{id}/claims/reassign", ClaimController::bulkReassign);
            config.routes.post("/api/sheets/{id}/claims/redate", ClaimController::bulkRedate);
            config.routes.post("/api/sheets/{id}/claims/void", ClaimController::bulkVoid);
            config.routes.post("/api/sheets/{id}/claims/{claimId}", ClaimController::update);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lock", ClaimController::lock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/unlock", ClaimController::unlock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", ClaimController::reassign);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", ClaimController::split);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/settle-part", ClaimController::settlePart);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/review-assign", ClaimController::assignReview);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", ClaimController::changeStatus);
            config.routes.get("/api/sheets/{id}/plans", AsOf.read(PlanController::list));
            config.routes.post("/api/sheets/{id}/plans/generate", PlanController::generate);
            config.routes.post("/api/sheets/{id}/people/{personId}/plans", PlanController::add);
            config.routes.post("/api/sheets/{id}/plans/{planId}/pause", PlanController::pause);
            config.routes.post("/api/sheets/{id}/plans/{planId}/resume", PlanController::resume);
            config.routes.post("/api/sheets/{id}/plans/{planId}/amount", PlanController::changeAmount);
            config.routes.get("/api/sheets/{id}/grades", GradeController::list);
            config.routes.post("/api/sheets/{id}/grades", GradeController::add);
            config.routes.post("/api/sheets/{id}/grades/retire", GradeController::retire);
            config.routes.post("/api/sheets/{id}/grades/merge", GradeController::merge);
            config.routes.get("/api/sheets/{id}/rates", AsOf.read(RateController::list));
            // The ancestors' rates are read from the store itself: the as-of copy holds only this sheet.
            config.routes.get("/api/sheets/{id}/rates/inherited", RateController::inherited);
            config.routes.post("/api/sheets/{id}/rates", RateController::set);
            config.routes.post("/api/sheets/{id}/rates/import", RateController::importRates);
            config.routes.post("/api/sheets/{id}/rates/withdraw", RateController::withdraw);
            config.routes.get("/api/sheets/{id}/settings", AsOf.read(SettingsController::get));
            config.routes.post("/api/sheets/{id}/settings", SettingsController::save);
            config.routes.post("/api/sheets/{id}/roles", SettingsController::setRole);
            config.routes.post("/api/sheets/{id}/delegations", DelegationController::delegate);
            config.routes.get("/api/sheets/{id}/holidays", AsOf.read(HolidayController::list));
            config.routes.post("/api/sheets/{id}/holidays", HolidayController::add);
            config.routes.get("/api/sheets/{id}/notes", AsOf.read(NoteController::list));
            config.routes.post("/api/sheets/{id}/notes", NoteController::add);
            config.routes.get("/api/sheets/{id}/void-reasons", AsOf.read(VoidReasonController::list));
            config.routes.post("/api/sheets/{id}/void-reasons", VoidReasonController::add);
            config.routes.get("/api/sheets/{id}/periods", AsOf.read(PeriodController::list));
            config.routes.post("/api/sheets/{id}/periods", PeriodController::add);
            config.routes.post("/api/sheets/{id}/periods/generate", PeriodController::generate);
            config.routes.post("/api/sheets/{id}/periods/openings", PeriodController::importOpenings);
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

    private static final java.util.Set<String> VIEWER_PASSES = java.util.Set.of("load", "claims/open", "claims/settle", "claims/void", "claims/reassign", "claims/redate", "people/grade", "people/retire", "people/hold", "plans/generate", "periods/generate");

    private static void refuseViewer(Context ctx) throws java.sql.SQLException {
        if (!"POST".equalsIgnoreCase(ctx.method().name())) {
            return;
        }
        String sheet = ctx.pathParam("id").trim();
        String user = ctx.header("X-User") == null ? "" : ctx.header("X-User").trim();
        String prefix = "/api/sheets/";
        String rest = ctx.path().substring(prefix.length());
        rest = rest.indexOf('/') < 0 ? "" : rest.substring(rest.indexOf('/') + 1);
        if (sheet.isEmpty() || user.isEmpty() || VIEWER_PASSES.contains(rest)) {
            return;
        }
        try (java.sql.Connection c = Database.dataSource().getConnection()) {
            SettingsController.refuseViewer(c, sheet, user);
        }
    }

    private static final java.util.Set<String> ARCHIVED_PASSES = java.util.Set.of("load", "archive", "claims/open", "claims/settle", "claims/reassign", "claims/redate");

    private static void refuseArchived(Context ctx) throws java.sql.SQLException {
        if (!"POST".equalsIgnoreCase(ctx.method().name())) {
            return;
        }
        String sheet = ctx.pathParam("id").trim();
        String rest = ctx.path().substring("/api/sheets/".length());
        rest = rest.indexOf('/') < 0 ? "" : rest.substring(rest.indexOf('/') + 1);
        if (sheet.isEmpty() || ARCHIVED_PASSES.contains(rest)) {
            return;
        }
        try (java.sql.Connection c = Database.dataSource().getConnection()) {
            SheetController.refuseArchived(c, sheet);
        }
    }

    private static void actingFor(Context ctx) {
        Audit.clearActor();
        String user = ctx.header("X-User") == null ? "" : ctx.header("X-User").trim();
        Audit.setActor(ctx.pathParam("id").trim(), user);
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
