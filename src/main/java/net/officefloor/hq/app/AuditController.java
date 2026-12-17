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
 * When that person was transferred here, the lines about them from the sheet they came from
 * follow, newest first, each as that sheet's file holds it. With a name, the lines about them on
 * the sheet's descendants come between the two: each sheet's newest first, the sheets by id.
 */
public final class AuditController {

    /** A word that starts a field of a record: {@code key=}. */
    private static final Pattern FIELD = Pattern.compile("[a-z][a-z0-9-]*=.*");

    private AuditController() {
    }

    public static void list(Context ctx) throws java.sql.SQLException {
        String sheet = ctx.pathParam("id").trim();
        String filter = norm(ctx.queryParam("filter"));
        List<String> all = Audit.lines();
        List<String> out = lines(all, sheet, filter);
        if (!filter.isEmpty()) {
            for (String descendant : descendants(sheet)) {
                out.addAll(lines(all, descendant, filter));
            }
            String origin = originOf(sheet, filter);
            if (origin != null) {
                out.addAll(lines(all, origin, filter));
            }
        }
        ctx.json(Map.of("lines", out));
    }

    /**
     * GET /api/sheets/{id}/claims/{claimId}/timeline — the audit lines about one claim, newest
     * first, each as the file holds it: those carrying its number ({@code number=}), or, for a
     * claim with no number, those naming its person, amount and date together (and no number).
     */
    public static void timeline(Context ctx) throws java.sql.SQLException {
        String sheet = ctx.pathParam("id").trim();
        long claimId;
        try {
            claimId = Long.parseLong(ctx.pathParam("claimId").trim());
        } catch (NumberFormatException e) {
            throw new io.javalin.http.NotFoundResponse("no such claim");
        }
        String number;
        String person;
        String amount;
        String date;
        try (java.sql.Connection c = Database.dataSource().getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(
                     "SELECT c.number, p.name, c.amount, c.claim_date FROM claim c JOIN person p ON p.id = c.person_id"
                             + " WHERE c.sheet_id = ? AND c.id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("no such claim");
                }
                number = rs.getString(1);
                person = rs.getString(2);
                amount = rs.getBigDecimal(3).setScale(2).toPlainString();
                date = rs.getDate(4).toLocalDate().toString();
            }
        }
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            Map<String, List<String>> fields = fields(line);
            if (!fields.getOrDefault("sheet", List.of()).contains(sheet)) {
                continue;
            }
            List<String> numbers = fields.getOrDefault("number", List.of());
            boolean about = number != null && !number.isEmpty()
                    ? numbers.contains(number)
                    : numbers.isEmpty()
                            && fields.getOrDefault("person", List.of()).stream().anyMatch(v -> norm(v).equals(norm(person)))
                            && fields.getOrDefault("amount", List.of()).contains(amount)
                            && fields.getOrDefault("date", List.of()).contains(date);
            if (about) {
                out.add(line);
            }
        }
        Collections.reverse(out);
        ctx.json(Map.of("lines", out));
    }

    /**
     * GET /api/sheets/{id}/activity — how many records of each event each user wrote to the
     * sheet's audit file: one line {@code <user> <EVENT> <count>}, sorted by user then event.
     */
    public static void activity(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        java.util.SortedMap<String, java.util.SortedMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : Audit.lines()) {
            Map<String, List<String>> fields = fields(line);
            if (!fields.getOrDefault("sheet", List.of()).contains(sheet)) {
                continue;
            }
            List<String> by = fields.getOrDefault("by", List.of());
            if (by.isEmpty()) {
                continue;
            }
            String event = line.split(" ", 2)[0];
            counts.computeIfAbsent(by.get(0), u -> new java.util.TreeMap<>()).merge(event, 1, Integer::sum);
        }
        List<String> out = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> out.add(user + " " + event + " " + n)));
        ctx.json(Map.of("lines", out));
    }

    /** Every sheet below this one (its children, their children ...), by id; never the sheet itself. */
    private static List<String> descendants(String sheet) throws java.sql.SQLException {
        java.util.Set<String> found = new java.util.TreeSet<>();
        java.util.Deque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        try (java.sql.Connection c = Database.dataSource().getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
            while (!todo.isEmpty()) {
                ps.setString(1, todo.pop());
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (!child.equals(sheet) && found.add(child)) {
                            todo.add(child);
                        }
                    }
                }
            }
        }
        return new ArrayList<>(found);
    }

    /** The sheet the person named by the filter on this sheet was transferred from; null when none. */
    private static String originOf(String sheet, String name) throws java.sql.SQLException {
        try (java.sql.Connection c = Database.dataSource().getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(
                     "SELECT origin_sheet FROM person WHERE sheet_id = ? AND name_key = LOWER(TRIM(?))")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's lines, newest first, only those about the named person when a name is given. */
    private static List<String> lines(List<String> all, String sheet, String filter) {
        List<String> out = new ArrayList<>();
        for (String line : all) {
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
        return out;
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
