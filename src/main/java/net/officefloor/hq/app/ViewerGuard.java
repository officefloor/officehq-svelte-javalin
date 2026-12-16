package net.officefloor.hq.app;

import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * A viewer sees every screen and figure and changes nothing. Runs before every POST under a sheet
 * except its load: a viewer's form submission or action is refused (403) before it writes
 * anything, while a bulk action goes through with nothing done — every selected item refused.
 */
public final class ViewerGuard {

    private ViewerGuard() {
    }

    /** The bulk endpoints, by last path segment, and the name of their done count. */
    private static final Map<String, String> BULK = Map.of("bulk-open", "opened", "bulk-settle", "settled", "bulk-reassign", "reassigned", "bulk-retire", "retired", "bulk-redate", "redated", "bulk-void", "voided");

    public static void check(Context ctx) throws SQLException {
        if (!"POST".equalsIgnoreCase(ctx.method().name())) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load")) {
            return;
        }
        String sheet = ctx.pathParam("id").trim();
        String user = Session.user(ctx);
        String role;
        try (Connection c = Database.dataSource().getConnection()) {
            role = SettingsController.role(c, sheet, user);
        }
        if (!"viewer".equals(role)) {
            return;
        }
        String last = path.substring(path.lastIndexOf('/') + 1);
        if ("bulk-grade".equals(last)) {
            // The bulk grade goes through with no one changed.
            ctx.json(Map.of("changed", 0, "people", List.of()));
            ctx.skipRemainingHandlers();
            return;
        }
        if ("bulk-hold".equals(last)) {
            // The bulk hold goes through with no one held.
            ctx.json(Map.of("held", 0, "people", List.of()));
            ctx.skipRemainingHandlers();
            return;
        }
        if (path.endsWith("/plans/generate")) {
            // Generating the plans' claims goes through with none made.
            try (Connection c = Database.dataSource().getConnection()) {
                SheetController.today(c, sheet); // 404 when the sheet was never loaded
                ctx.json(new PlanController.Generated(0, PlanController.bySheet(c, sheet), PersonController.list(c, sheet)));
            }
            ctx.skipRemainingHandlers();
            return;
        }
        if (path.endsWith("/periods/generate") || path.endsWith("/periods/generate-fy")
                || path.endsWith("/periods/generate-quarters")) {
            // Generating periods goes through with none made.
            try (Connection c = Database.dataSource().getConnection()) {
                SheetController.today(c, sheet); // 404 when the sheet was never loaded
                ctx.json(new PeriodController.Generated(0, PeriodController.bySheet(c, sheet)));
            }
            ctx.skipRemainingHandlers();
            return;
        }
        String doneKey = BULK.get(last);
        if (doneKey != null) {
            ClaimController.BulkRequest req = ctx.bodyAsClass(ClaimController.BulkRequest.class);
            int refused = new LinkedHashSet<>(req == null || req.ids() == null ? List.of() : req.ids()).size();
            ctx.json(Map.of(doneKey, 0, "refused", refused, "claims", List.of()));
            ctx.skipRemainingHandlers();
            return;
        }
        throw new ForbiddenResponse("a viewer may change nothing on this sheet");
    }
}
