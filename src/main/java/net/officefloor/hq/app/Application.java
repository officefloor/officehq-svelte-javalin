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

            // REST endpoints. Every change is wrapped with Rollup.tracked, so its rollup lines
            // follow it in the audit.
            config.routes.post("/api/sheets/{id}/load", SheetController::load);
            config.routes.post("/api/sheets/{id}/today", Rollup.tracked(SheetController::setToday));
            config.routes.get("/api/sheets/{id}/people", PersonController::list);
            config.routes.post("/api/sheets/{id}/people", Rollup.tracked(PersonController::add));
            config.routes.post("/api/sheets/{id}/people/{personId}", Rollup.tracked(PersonController::update));
            config.routes.post("/api/sheets/{id}/people/{personId}/retire", Rollup.tracked(PersonController::retire));
            config.routes.post("/api/sheets/{id}/people/{personId}/hold", Rollup.tracked(PersonController::hold));
            config.routes.post("/api/sheets/{id}/people/{personId}/patrons", Rollup.tracked(PersonController::addPatron));
            config.routes.post("/api/sheets/{id}/people/{personId}/claims", Rollup.tracked(ClaimController::add));
            config.routes.post("/api/sheets/{id}/people/{personId}/statement", Rollup.tracked(StatementController::take));
            // Quick-add holds the rollup lock itself: it is two changes (a person, a claim) in one.
            config.routes.post("/api/sheets/{id}/quick-add", ClaimController::quickAdd);
            config.routes.post("/api/sheets/{id}/paste-claims", Rollup.tracked(ClaimController::paste));
            config.routes.post("/api/sheets/{id}/claims/{claimId}", Rollup.tracked(ClaimController::update));
            // Registered before the status changes, whose {action} would match it too.
            config.routes.post("/api/sheets/{id}/claims/{claimId}/reassign", Rollup.tracked(ClaimController::reassign));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/defer", Rollup.tracked(ClaimController::defer));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/resettle", Rollup.tracked(ClaimController::resettle));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/proof", Rollup.tracked(ClaimController::addProof));
            config.routes.post("/api/sheets/{id}/claims/{claimId}/{action}", Rollup.tracked(ClaimController::changeStatus));
            // Bulk open holds the rollup lock itself: each claim it opens is a change of its own.
            config.routes.post("/api/sheets/{id}/bulk-open", ClaimController::bulkOpen);
            config.routes.post("/api/sheets/{id}/bulk-settle", ClaimController::bulkSettle);
            config.routes.get("/api/sheets/{id}/rates", RateController::list);
            config.routes.post("/api/sheets/{id}/rates", Rollup.tracked(RateController::set));
            config.routes.get("/api/sheets/{id}/settings", SettingsController::list);
            config.routes.post("/api/sheets/{id}/settings", Rollup.tracked(SettingsController::save));
            config.routes.post("/api/sheets/{id}/roles", Rollup.tracked(SettingsController::setRole));
            config.routes.get("/api/sheets/{id}/periods", PeriodController::list);
            config.routes.post("/api/sheets/{id}/periods", Rollup.tracked(PeriodController::add));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/close", Rollup.tracked(PeriodController::close));
            config.routes.post("/api/sheets/{id}/periods/{periodId}/reopen", Rollup.tracked(PeriodController::reopen));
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
