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

            // REST endpoints. Every change to a sheet's data is Rollup.tracked: its audit lines
            // are followed by the figures it moved. Every change is Viewer.guard-ed: a viewer is
            // refused it (the bulk actions instead go through with every selected item refused).
            // A change made under a delegation of the steward role names whom it was made for.
            config.routes.before("/api/sheets/{id}/*", DelegationController.BEFORE);
            config.routes.after("/api/sheets/{id}/*", DelegationController.AFTER);
            config.routes.get("/api/sheets/{id}/delegations", DelegationController::get);
            config.routes.post("/api/sheets/{id}/delegations", Viewer.guard(DelegationController::create));
            config.routes.post("/api/sheets/{id}/load", SheetController::load);
            config.routes.post("/api/sheets/{id}/today", Viewer.guard(Rollup.tracked(SheetController::setToday)));
            config.routes.get("/api/sheets/{id}/people", PersonController::list);
            config.routes.post("/api/sheets/{id}/people", Viewer.guard(Rollup.tracked(PersonController::create)));
            config.routes.post("/api/sheets/{id}/people/{personId}", Viewer.guard(Rollup.tracked(PersonController::update)));
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", Viewer.guard(Rollup.tracked(PersonController::statement)));
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", Viewer.guard(Rollup.tracked(PersonController::retire)));
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", Viewer.guard(Rollup.tracked(PersonController::hold)));
            config.routes.post("/api/sheets/{id}/people/{personId}/watch", Viewer.guard(Rollup.tracked(PersonController::watch)));
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", Viewer.guard(Rollup.tracked(PersonController::addPatron)));
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", Viewer.guard(Rollup.tracked(ClaimController::create)));
            // Not Rollup.tracked: it takes the lock and records each opening's figures itself.
            config.routes.post("/api/sheets/{id}/claims/open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/claims/settle", ClaimController::bulkSettle);
            config.routes.post("/api/sheets/{id}/claims/paste", Viewer.guard(Rollup.tracked(PasteController::paste)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}", Viewer.guard(Rollup.tracked(ClaimController::update)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/resettle", Viewer.guard(Rollup.tracked(ClaimController::resettle)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", Viewer.guard(Rollup.tracked(ClaimController::defer)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", Viewer.guard(ClaimController::addProof));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/split", Viewer.guard(Rollup.tracked(ClaimController::split)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", Viewer.guard(Rollup.tracked(ClaimController::reassign)));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", Viewer.guard(Rollup.tracked(ClaimController::changeStatus)));
            // Not Rollup.tracked: it takes the lock and records its figures itself.
            config.routes.post("/api/sheets/{id}/quick-add", Viewer.guard(QuickAddController::create));
            config.routes.get("/api/sheets/{id}/rates", RateController::list);
            config.routes.post("/api/sheets/{id}/rates", Viewer.guard(Rollup.tracked(RateController::set)));
            config.routes.get("/api/sheets/{id}/settings", SettingsController::get);
            config.routes.post("/api/sheets/{id}/settings", Viewer.guard(Rollup.tracked(SettingsController::save)));
            config.routes.post("/api/sheets/{id}/roles", Viewer.guard(Rollup.tracked(SettingsController::setRole)));
            config.routes.get("/api/sheets/{id}/periods", PeriodController::list);
            config.routes.post("/api/sheets/{id}/periods", Viewer.guard(Rollup.tracked(PeriodController::create)));
            config.routes.post("/api/sheets/{id}/periods/generate", Viewer.guard(Rollup.tracked(PeriodController::generate)));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/close", Viewer.guard(Rollup.tracked(PeriodController::close)));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/reopen", Viewer.guard(Rollup.tracked(PeriodController::reopen)));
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
