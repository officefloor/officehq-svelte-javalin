package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The audit viewer: reads back what the audit file holds for a sheet. It is not a second record —
 * every line it shows is a line of the file, exactly as written, newest first.
 */
public final class AuditController {

    private AuditController() {
    }

    /**
     * GET /api/sheets/{sheet}/audit?name=... -> ["line", ...] newest first. With a name, only the lines
     * carrying name=&lt;name&gt; or person=&lt;name&gt;, compared as names are (case and surrounding
     * spaces ignored).
     */
    public static void list(Context ctx) {
        String sheet = ctx.pathParam("sheet").trim();
        String filter = ctx.queryParam("name");
        String key = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            String[] parts = line.split(" ");
            if (!carries(parts, "sheet", sheet)) {
                continue;
            }
            if (!key.isEmpty() && !aboutName(parts, key)) {
                continue;
            }
            out.add(line);
        }
        java.util.Collections.reverse(out);
        ctx.json(out);
    }

    private static boolean carries(String[] parts, String field, String value) {
        for (String p : parts) {
            if (p.equals(field + "=" + value)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a name= or person= field of the line names {@code key} (a name may run over spaces). */
    private static boolean aboutName(String[] parts, String key) {
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i];
            String value;
            if (p.startsWith("name=")) {
                value = p.substring("name=".length());
            } else if (p.startsWith("person=")) {
                value = p.substring("person=".length());
            } else {
                continue;
            }
            StringBuilder v = new StringBuilder(value);
            for (int j = i + 1; j < parts.length && !parts[j].matches("[A-Za-z][A-Za-z0-9_-]*=.*"); j++) {
                v.append(' ').append(parts[j]);
            }
            if (v.toString().trim().toLowerCase(Locale.ROOT).equals(key)
                    || value.trim().toLowerCase(Locale.ROOT).equals(key)) {
                return true;
            }
        }
        return false;
    }
}
