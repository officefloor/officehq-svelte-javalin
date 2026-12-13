package net.officefloor.hq.app;

import io.javalin.http.Context;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The audit viewer: lists a sheet's audit lines exactly as the audit file holds them, newest
 * first, optionally only those about one person. It reads the file; it keeps no record of its own.
 */
public final class AuditController {

    /** The start of a field: a space, then a key, then '='. */
    private static final Pattern FIELD = Pattern.compile(" ([a-z][a-z0-9-]*)=");

    private AuditController() {
    }

    /** GET /api/sheets/{id}/audit?name=... */
    public static void list(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        String name = ctx.queryParam("name");
        String want = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            if (!sheet.equals(field(line, "sheet").orElse(null))) {
                continue;
            }
            if (!want.isEmpty() && !about(line, want)) {
                continue;
            }
            out.add(line);
        }
        java.util.Collections.reverse(out);
        ctx.json(out);
    }

    /** Whether the line carries name=<want> or person=<want>, compared as names are compared. */
    private static boolean about(String line, String want) {
        for (String[] f : fields(line)) {
            if ((f[0].equals("name") || f[0].equals("person"))
                    && f[1].trim().toLowerCase(Locale.ROOT).equals(want)) {
                return true;
            }
        }
        return false;
    }

    private static java.util.Optional<String> field(String line, String key) {
        for (String[] f : fields(line)) {
            if (f[0].equals(key)) {
                return java.util.Optional.of(f[1]);
            }
        }
        return java.util.Optional.empty();
    }

    /** The line's key=value fields; a value runs up to the next field (so it may hold spaces). */
    private static List<String[]> fields(String line) {
        List<String[]> out = new ArrayList<>();
        Matcher m = FIELD.matcher(line);
        String key = null;
        int start = -1;
        while (m.find()) {
            if (key != null) {
                out.add(new String[] {key, line.substring(start, m.start())});
            }
            key = m.group(1);
            start = m.end();
        }
        if (key != null) {
            out.add(new String[] {key, line.substring(start)});
        }
        return out;
    }
}
