package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The audit viewer: the sheet's lines exactly as the audit file holds them, newest first,
 * optionally only those about one person (carrying {@code name=} or {@code person=} that name).
 */
public final class AuditController {

    /** A word that starts a field of a record: {@code key=}. */
    private static final Pattern FIELD = Pattern.compile("[a-z][a-z0-9-]*=.*");

    private AuditController() {
    }

    public static void list(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        String filter = norm(ctx.queryParam("filter"));
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            Map<String, List<String>> fields = fields(line);
            if (!fields.getOrDefault("sheet", List.of()).contains(sheet)) {
                continue;
            }
            if (!filter.isEmpty() && !about(fields, filter)) {
                continue;
            }
            out.add(line);
        }
        Collections.reverse(out);
        ctx.json(Map.of("lines", out));
    }

    private static boolean about(Map<String, List<String>> fields, String name) {
        for (String key : List.of("name", "person")) {
            for (String value : fields.getOrDefault(key, List.of())) {
                if (norm(value).equals(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A record's fields, key to values; a value runs up to the next {@code key=} word. */
    private static Map<String, List<String>> fields(String line) {
        Map<String, List<String>> fields = new java.util.LinkedHashMap<>();
        String[] words = line.split(" ");
        String key = null;
        StringBuilder value = new StringBuilder();
        for (int i = 1; i < words.length; i++) {
            String w = words[i];
            if (FIELD.matcher(w).matches()) {
                if (key != null) {
                    fields.computeIfAbsent(key, k -> new ArrayList<>()).add(value.toString());
                }
                int eq = w.indexOf('=');
                key = w.substring(0, eq);
                value = new StringBuilder(w.substring(eq + 1));
            } else if (key != null) {
                value.append(' ').append(w);
            }
        }
        if (key != null) {
            fields.computeIfAbsent(key, k -> new ArrayList<>()).add(value.toString());
        }
        return fields;
    }

    /** A name as names are compared: surrounding spaces and case ignored. */
    private static String norm(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }
}
