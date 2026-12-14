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
        try {
            AsOf.init();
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

            // A viewer may change nothing: every change to a sheet is refused before its handler.
            config.routes.before("/api/sheets/*", SettingsController::refuseViewer);
            // An archived sheet may not be changed: every change to it is refused before its handler.
            config.routes.before("/api/sheets/*", SheetController::refuseArchived);

            // A screen showing the sheet as of a date: its reads are served as the sheet stood then,
            // its changes are refused; after every change the sheet is kept as it stands under its today.
            config.routes.before("/api/sheets/*", AsOf::before);
            config.routes.after("/api/sheets/*", AsOf::after);
            config.routes.after("/api/sheets/*", AsOf::afterChange);
            // A screen previewing a date: its reads work out every figure as if that were the sheet's today.
            config.routes.before("/api/sheets/*", Preview::before);
            config.routes.after("/api/sheets/*", Preview::after);

            // REST endpoints.
            config.routes.post("/api/signin", SessionController::signIn);
            config.routes.get("/api/me/locale", SessionController::locale);
            config.routes.put("/api/me/locale", SessionController::setLocale);
            config.routes.get("/api/sheets/{id}", SheetController::load);
            config.routes.post("/api/sheets/{id}/today", SheetController::setToday);
            config.routes.post("/api/sheets/{id}/archive", SheetController::archive);
            config.routes.post("/api/sheets/{id}/clone", SheetClone::cloneSheet);
            config.routes.get("/api/sheets/{id}/descendants", SheetController::descendants);
            config.routes.get("/api/sheets/{id}/grade-totals", SheetController::gradeTotals);
            config.routes.get("/api/sheets/{id}/search", SheetController::search);
            config.routes.get("/api/sheets/{id}/tree-export", SheetController::treeExport);
            config.routes.get("/api/sheets/{id}/rates", RateController::list);
            config.routes.put("/api/sheets/{id}/rates", RateController::set);
            config.routes.post("/api/sheets/{id}/rates/import", RateController::importRates);
            config.routes.post("/api/sheets/{id}/rates/withdraw", RateController::withdraw);
            config.routes.get("/api/sheets/{id}/rates/preview", RateController::preview);
            config.routes.get("/api/sheets/{id}/rates/inherited", RateController::inherited);
            config.routes.get("/api/sheets/{id}/settings", SettingsController::get);
            config.routes.get("/api/sheets/{id}/policy-versions", SettingsController::policyLines);
            config.routes.get("/api/sheets/{id}/my-role", SettingsController::myRole);
            config.routes.put("/api/sheets/{id}/settings", SettingsController::save);
            config.routes.put("/api/sheets/{id}/roles", SettingsController::setRole);
            config.routes.get("/api/sheets/{id}/delegations", Delegations::list);
            config.routes.post("/api/sheets/{id}/delegations", Delegations::delegate);
            config.routes.get("/api/sheets/{id}/holidays", Holidays::list);
            config.routes.get("/api/sheets/{id}/audit", Audit::view);
            config.routes.get("/api/sheets/{id}/activity", Audit::activity);
            config.routes.get("/api/sheets/{id}/snapshot-compare", SnapshotCompare::compare);
            config.routes.post("/api/sheets/{id}/holidays", Holidays::add);
            config.routes.get("/api/sheets/{id}/notes", SheetNotes::list);
            config.routes.post("/api/sheets/{id}/notes", SheetNotes::add);
            config.routes.get("/api/sheets/{id}/void-reasons", VoidReasons::list);
            config.routes.post("/api/sheets/{id}/void-reasons", VoidReasons::add);
            config.routes.get("/api/sheets/{id}/grades", RetiredGrades::list);
            config.routes.post("/api/sheets/{id}/grades", RetiredGrades::add);
            config.routes.post("/api/sheets/{id}/grades/retire", RetiredGrades::retire);
            config.routes.post("/api/sheets/{id}/grades/merge", PersonController::mergeGrade);
            config.routes.get("/api/sheets/{id}/pools", Pools::list);
            config.routes.get("/api/sheets/{id}/pools/history", Pools::history);
            config.routes.post("/api/sheets/{id}/pools", Pools::add);
            config.routes.post("/api/sheets/{id}/pools/{name}/members", Pools::addMember);
            config.routes.get("/api/sheets/{id}/crews", Crews::list);
            config.routes.post("/api/sheets/{id}/crews", Crews::add);
            config.routes.post("/api/sheets/{id}/crews/{name}/members", Crews::addMember);
            config.routes.get("/api/sheets/{id}/templates", ClaimTemplates::list);
            config.routes.put("/api/sheets/{id}/templates", ClaimTemplates::save);
            config.routes.get("/api/sheets/{id}/periods", PeriodController::list);
            config.routes.post("/api/sheets/{id}/periods", PeriodController::add);
            config.routes.post("/api/sheets/{id}/openings/import", OpeningBalances::importOpenings);
            config.routes.post("/api/sheets/{id}/periods/generate", PeriodController::generate);
            config.routes.post("/api/sheets/{id}/periods/generate-fy", PeriodController::generateFiscalYear);
            config.routes.post("/api/sheets/{id}/periods/generate-quarters", PeriodController::generateQuarters);
            config.routes.post("/api/sheets/{id}/periods/rollover", PeriodController::rollover);
            config.routes.post("/api/sheets/{id}/periods/rollover/undo", PeriodController::rolloverUndo);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/close", PeriodController::close);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/soft-close", PeriodController::softClose);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/reopen", PeriodController::reopen);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/lock", PeriodController::lock);
            config.routes.post("/api/sheets/{id}/periods/{periodId}/unlock", PeriodController::unlock);
            config.routes.get("/api/sheets/{id}/people", PersonController::list);
            config.routes.get("/api/sheets/{id}/tags", ClaimController::tags);
            config.routes.get("/api/sheets/{id}/comments", ClaimComments::list);
            config.routes.get("/api/sheets/{id}/duplicate-claims", DuplicateClaims::list);
            config.routes.get("/api/sheets/{id}/claim-lines", ClaimLines::list);
            config.routes.get("/api/sheets/{id}/claim-shares", ClaimShares::list);
            config.routes.get("/api/sheets/{id}/settle-batches", ClaimController::settleBatches);
            config.routes.post("/api/sheets/{id}/people", PersonController::add);
            config.routes.post("/api/sheets/{id}/quick-add", PersonController::quickAdd);
            config.routes.post("/api/sheets/{id}/import-people", PersonController::importPeople);
            config.routes.put("/api/sheets/{id}/people/{personId}", PersonController::update);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", ClaimController::add);
            config.routes.post("/api/sheets/{id}/people/{personId}/claims/from-template", ClaimTemplates::addClaim);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", PersonController::statement);
            config.routes.post("/api/sheets/{id}/people/{personId}/statement/cancel", PersonController::cancelStatement);
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", PersonController::retire);
            config.routes.post("/api/sheets/{id}/people/{personId}/unretire", PersonController::unretire);
            config.routes.post("/api/sheets/{id}/people/{personId}/move", PersonController::move);
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", PersonController::hold);
            config.routes.post("/api/sheets/{id}/people/{personId}/grade", PersonController::inlineGrade);
            config.routes.get("/api/sheets/{id}/watches", PersonWatches::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", PersonWatches::set);
            config.routes.get("/api/sheets/{id}/flags", PersonFlags::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/flag", PersonFlags::flag);
            config.routes.get("/api/sheets/{id}/approvers", PersonApprovers::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/approver", PersonApprovers::set);
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", PersonController::addPatron);
            config.routes.post("/api/sheets/{id}/people/{personId}/aliases", PersonAliases::add);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge", PersonMerge::merge);
            config.routes.post("/api/sheets/{id}/people/{personId}/merge-undo", MergeUndo::undo);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer", PersonTransfer::transfer);
            config.routes.post("/api/sheets/{id}/people/{personId}/transfer-undo", PersonTransfer::undo);
            config.routes.get("/api/sheets/{id}/plans", Plans::list);
            config.routes.post("/api/sheets/{id}/people/{personId}/plans", Plans::add);
            config.routes.post("/api/sheets/{id}/plans/generate", Plans::generate);
            config.routes.post("/api/sheets/{id}/plans/{planId}/pause", Plans::pause);
            config.routes.post("/api/sheets/{id}/plans/{planId}/resume", Plans::resume);
            config.routes.post("/api/sheets/{id}/plans/{planId}/amount", Plans::changeAmount);
            config.routes.post("/api/sheets/{id}/paste-claims", ClaimController::paste);
            config.routes.post("/api/sheets/{id}/bulk-grade", PersonController::bulkGrade);
            config.routes.post("/api/sheets/{id}/bulk-retire", PersonController::bulkRetire);
            config.routes.post("/api/sheets/{id}/bulk-hold", PersonController::bulkHold);
            config.routes.post("/api/sheets/{id}/bulk-open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/bulk-settle", ClaimController::bulkSettle);
            config.routes.post("/api/sheets/{id}/bulk-reassign", ClaimController::bulkReassign);
            config.routes.post("/api/sheets/{id}/bulk-redate", ClaimController::bulkRedate);
            config.routes.post("/api/sheets/{id}/bulk-void", ClaimController::bulkVoid);
            config.routes.get("/api/sheets/{id}/claims/{claimId}/timeline", Audit::claimTimeline);
            config.routes.put("/api/sheets/{id}/claims/{claimId}", ClaimController::update);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lock", ClaimController::lock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/unlock", ClaimController::unlock);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", ClaimController::reassign);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/resettle", ClaimController::resettle);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", ClaimController::defer);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", ClaimController::addProof);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", ClaimController::split);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/settle-part", ClaimController::settlePart);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/redate", ClaimController::redate);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/due-by", ClaimController::setDueBy);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/remind", ClaimController::remind);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/waive", ClaimController::waive);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/hold", ClaimController::hold);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/review-assign", ClaimController::assignReview);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/comments", ClaimComments::add);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/lines", ClaimLines::add);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/shares", ClaimShares::add);
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}",ClaimController::changeStatus);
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
