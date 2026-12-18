package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The audit viewer: reads the sheet's lines from the audit file exactly as it holds them. It is a
 * view of the file, not a second record.
 */
public final class AuditController {

    /** A name= or person= field; its value runs up to the next " key=" field or the line's end. */
    private static final Pattern NAME_FIELD =
            Pattern.compile(" (?:name|person)=(.*?)(?= [A-Za-z][A-Za-z0-9_-]*=|$)");

    private AuditController() {
    }

    /**
     * GET /api/sheets/{id}/audit?name= — the sheet's audit lines, newest first. With a name, only
     * the lines carrying name=&lt;name&gt; or person=&lt;name&gt;, compared as names are compared
     * (case and surrounding spaces ignored).
     */
    public static void list(Context ctx) {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        String raw = ctx.queryParam("name");
        String name = raw == null ? "" : key(raw);
        String mark = " sheet=" + sheet + " ";
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            if ((line + " ").contains(mark) && (name.isEmpty() || about(line, name))) {
                out.add(line);
            }
        }
        java.util.Collections.reverse(out);
        ctx.json(out);
    }

    private static boolean about(String line, String name) {
        Matcher m = NAME_FIELD.matcher(line);
        while (m.find()) {
            if (key(m.group(1)).equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static String key(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }
}
