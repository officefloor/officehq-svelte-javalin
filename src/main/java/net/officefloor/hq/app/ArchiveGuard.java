package net.officefloor.hq.app;

import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * An archived sheet changes no more. Runs before every POST under a sheet except its load: a form
 * submission or action is refused (403) before it writes anything, while a bulk action goes
 * through with nothing done — every selected item refused.
 */
public final class ArchiveGuard {

    private ArchiveGuard() {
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
        try (Connection c = Database.dataSource().getConnection()) {
            if (!SheetController.archived(c, sheet)) {
                return;
            }
        }
        String last = path.substring(path.lastIndexOf('/') + 1);
        String doneKey = BULK.get(last);
        if (doneKey != null) {
            ClaimController.BulkRequest req = ctx.bodyAsClass(ClaimController.BulkRequest.class);
            int refused = new LinkedHashSet<>(req == null || req.ids() == null ? List.of() : req.ids()).size();
            ctx.json(Map.of(doneKey, 0, "refused", refused, "claims", List.of()));
            ctx.skipRemainingHandlers();
            return;
        }
        throw new ForbiddenResponse("the sheet is archived: nothing on it may change");
    }
}
