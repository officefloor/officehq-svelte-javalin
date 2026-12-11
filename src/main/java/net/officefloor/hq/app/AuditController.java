package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;

/** The audit viewer: shows the sheet's lines of the audit file, as the file holds them. */
public final class AuditController {

    private AuditController() {
    }

    /**
     * GET /api/sheets/{id}/audit?name= — the sheet's audit lines, newest first; with a name, only the
     * lines about that person.
     */
    public static void list(Context ctx) {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        ctx.json(Audit.read(sheet, ctx.queryParam("name")));
    }
}
