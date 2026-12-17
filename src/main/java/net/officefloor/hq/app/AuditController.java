package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The audit viewer: reads back what the audit file holds for a sheet, newest first. It is not a
 * second record — it only reads the file. With a name, only the lines about that person: those
 * carrying {@code name=<name>} or {@code person=<name>}, compared as names are (case and
 * surrounding spaces ignored).
 */
public final class AuditController {

    private AuditController() {
    }

    /** A name= or person= field; its value runs up to the next " key=" field or the line's end. */
    private static final Pattern PERSON_FIELD = Pattern.compile(" (?:name|person)=(.*?)(?= [^ =]+=|$)");

    /** GET /api/sheets/{id}/audit?name=... — the sheet's audit lines, newest first. */
    public static void list(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        SheetController.user(ctx);
        String raw = ctx.queryParam("name");
        String name = raw == null ? "" : key(raw);
        List<String> lines = new ArrayList<>();
        for (String line : Audit.lines(sheet)) {
            if (name.isEmpty() || about(line, name)) {
                lines.add(line);
            }
        }
        Collections.reverse(lines);
        ctx.json(lines);
    }

    private static boolean about(String line, String name) {
        Matcher m = PERSON_FIELD.matcher(line);
        while (m.find()) {
            if (key(m.group(1)).equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static String key(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }
}
