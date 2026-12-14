package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The audit viewer: the sheet's lines of the audit file, read from the file as it holds them (it
 * keeps no record of its own), newest first. With a name it keeps only the lines about that
 * person, those carrying {@code name=<the name>} or {@code person=<the name>}, the name compared as
 * the store compares names (trimmed, without regard to case).
 */
public final class AuditController {

    private AuditController() {
    }

    /** GET /api/sheets/{id}/audit?name=... -> [line] newest first. */
    public static void list(Context ctx) {
        SessionController.user(ctx);
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        String name = ctx.queryParam("name");
        String wanted = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        String sheetField = " sheet=" + id + " ";
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            if (line.contains(sheetField) && (wanted.isEmpty() || about(line, wanted))) {
                out.add(line);
            }
        }
        Collections.reverse(out);
        ctx.json(out);
    }

    /** Whether a line carries name=<wanted> or person=<wanted> (wanted is trimmed, lower case). */
    private static boolean about(String line, String wanted) {
        String lower = line.toLowerCase(Locale.ROOT);
        return carries(lower, " name=" + wanted) || carries(lower, " person=" + wanted);
    }

    private static boolean carries(String line, String field) {
        int from = 0;
        while (true) {
            int at = line.indexOf(field, from);
            if (at < 0) {
                return false;
            }
            int end = at + field.length();
            if (end == line.length() || line.charAt(end) == ' ') {
                return true;
            }
            from = at + 1;
        }
    }
}
