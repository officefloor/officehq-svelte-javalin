package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The audit viewer: a sheet's audit lines as the audit file holds them, newest first, optionally
 * only those about one person (carrying {@code name=<name>} or {@code person=<name>}, the name
 * compared as names are compared: case and surrounding spaces ignored).
 */
public final class AuditController {

    private AuditController() {
    }

    /** GET /api/sheets/{id}/audit?name= — the sheet's audit lines, newest first. */
    public static void list(Context ctx) {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        String name = ctx.queryParam("name");
        String key = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        List<String> lines = Audit.linesOf(sheet);
        List<String> out = new ArrayList<>();
        if (key.isEmpty()) {
            out.addAll(lines);
        } else {
            Pattern about = Pattern.compile("(?:^| )(?:name|person)=" + Pattern.quote(key) + "(?: |$)");
            for (String line : lines) {
                if (about.matcher(line.toLowerCase(Locale.ROOT)).find()) {
                    out.add(line);
                }
            }
        }
        Collections.reverse(out);
        ctx.json(out);
    }
}
