package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The audit viewer: a sheet's audit lines as the audit file holds them, newest first, optionally
 * only those about one person (carrying {@code name=<name>} or {@code person=<name>}, the name
 * compared as names are compared: case and surrounding spaces ignored). When that person arrived on
 * the sheet by a transfer, the lines about them from the sheet they came from follow, newest first,
 * up to their transfer to this sheet, and so on back through each sheet they came from. Filtered by
 * a name, the lines about that person on the sheet's descendants come between the two: each
 * sheet's newest first, the sheets in order of id.
 */
public final class AuditController {

    private AuditController() {
    }

    /** GET /api/sheets/{id}/audit?name= — the sheet's audit lines, newest first. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        String name = ctx.queryParam("name");
        String key = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (key.isEmpty()) {
            out.addAll(Audit.linesOf(sheet));
            Collections.reverse(out);
        } else {
            out.addAll(about(Audit.linesOf(sheet), key, null));
            out.addAll(Database.transaction(c -> {
                List<String> earlier = new ArrayList<>();
                List<String> below = new ArrayList<>(SheetController.descendants(c, sheet));
                Collections.sort(below);
                for (String child : below) {
                    earlier.addAll(about(Audit.linesOf(child), key, null));
                }
                Set<String> seen = new HashSet<>();
                seen.add(sheet);
                String here = sheet;
                String from = origin(c, sheet, key, null);
                while (from != null && seen.add(from)) {
                    earlier.addAll(about(Audit.linesOf(from), key, here));
                    String next = origin(c, from, key, here);
                    here = from;
                    from = next;
                }
                return earlier;
            }));
        }
        ctx.json(out);
    }

    /**
     * GET /api/sheets/{id}/activity — for every user and every event in the sheet's audit file, one
     * line {@code <user> <EVENT> <count>}, sorted by user then event.
     */
    public static void activity(Context ctx) {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        java.util.TreeMap<String, java.util.TreeMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : Audit.linesOf(sheet)) {
            String[] parts = line.split(" ");
            String by = null;
            for (int i = 1; i < parts.length; i++) {
                if (parts[i].startsWith("by=")) {
                    by = parts[i].substring(3);
                    break;
                }
            }
            if (by == null || by.isEmpty() || parts[0].isEmpty()) {
                continue;
            }
            counts.computeIfAbsent(by, k -> new java.util.TreeMap<>()).merge(parts[0], 1, Integer::sum);
        }
        List<String> out = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> out.add(user + " " + event + " " + n)));
        ctx.json(out);
    }

    /**
     * The lines about the person named {@code key}, newest first; with {@code to}, only those up to
     * (and including) the last line of their transfer to the sheet {@code to}.
     */
    private static List<String> about(List<String> lines, String key, String to) {
        Pattern about = Pattern.compile("(?:^| )(?:name|person)=" + Pattern.quote(key) + "(?: |$)");
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (about.matcher(line.toLowerCase(Locale.ROOT)).find()) {
                out.add(line);
            }
        }
        if (to != null) {
            String moved = " to=" + to + " ";
            for (int i = out.size() - 1; i >= 0; i--) {
                String line = out.get(i);
                if (line.startsWith("PERSON_TRANSFERRED ") && (line + " ").contains(moved)) {
                    out = new ArrayList<>(out.subList(0, i + 1));
                    break;
                }
            }
        }
        Collections.reverse(out);
        return out;
    }

    /**
     * The sheet the person named {@code key} came from by a transfer: the person on the sheet now
     * ({@code to} null), or the one who was transferred from it to the sheet {@code to}; null when
     * there is no such person or they did not arrive by a transfer.
     */
    private static String origin(Connection c, String sheet, String key, String to) throws SQLException {
        String sql = "SELECT transferred_from FROM person WHERE sheet_id = ? AND name_key = ? AND merged_into IS NULL"
                + (to == null ? " AND transferred_to IS NULL" : " AND transferred_to = ?") + " ORDER BY id DESC";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            if (to != null) {
                ps.setString(3, to);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }
}
