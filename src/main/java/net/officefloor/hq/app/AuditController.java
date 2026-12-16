package net.officefloor.hq.app;

import io.javalin.http.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The audit viewer: reads the sheet's lines back from the audit file, newest first. */
public final class AuditController {

    /** A name= or person= field: its value runs up to the next " key=" or the end of the line. */
    private static final Pattern PERSON_FIELD = Pattern.compile("(?:^| )(?:name|person)=(.*?)(?= [a-z][a-z0-9-]*=|$)");

    private AuditController() {
    }

    public static void list(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        String filter = ctx.queryParam("name");
        String key = filter == null || filter.isBlank() ? null : PersonController.nameKey(filter);
        List<String> lines = new ArrayList<>();
        for (String line : Audit.read()) {
            String[] parts = line.split(" ", 3);
            if (parts.length < 2 || !parts[1].equals("sheet=" + sheet)) {
                continue;
            }
            if (key != null && !about(line, key)) {
                continue;
            }
            lines.add(line);
        }
        Collections.reverse(lines);
        ctx.json(Map.of("lines", lines));
    }

    private static boolean about(String line, String key) {
        Matcher m = PERSON_FIELD.matcher(line);
        while (m.find()) {
            if (PersonController.nameKey(m.group(1)).equals(key)) {
                return true;
            }
        }
        return false;
    }
}
