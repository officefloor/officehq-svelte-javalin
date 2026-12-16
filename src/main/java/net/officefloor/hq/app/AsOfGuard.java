package net.officefloor.hq.app;

import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * A screen showing the sheet as of a date changes nothing. The client sends the as-of date it shows
 * in the X-As-Of header; this runs before every POST under a sheet except its load: a form
 * submission or action is refused (403) before it writes anything, while a bulk action goes
 * through with nothing done — every selected item refused.
 */
public final class AsOfGuard {

    /** The header carrying the signed-in user's as-of date (absent or blank: none set). */
    public static final String HEADER = "X-As-Of";

    private AsOfGuard() {
    }

    /** The bulk endpoints, by last path segment, and the name of their done count. */
    private static final Map<String, String> BULK = Map.of("bulk-open", "opened", "bulk-settle", "settled", "bulk-reassign", "reassigned", "bulk-retire", "retired", "bulk-redate", "redated", "bulk-void", "voided");

    public static void check(Context ctx) {
        if (!"POST".equalsIgnoreCase(ctx.method().name())) {
            return;
        }
        String path = ctx.path();
        if (path.endsWith("/load")) {
            return;
        }
        String asOf = ctx.header(HEADER);
        if (asOf == null || asOf.isBlank()) {
            return;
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
        throw new ForbiddenResponse("the sheet is shown as of a date: nothing may change until it is cleared");
    }
}
