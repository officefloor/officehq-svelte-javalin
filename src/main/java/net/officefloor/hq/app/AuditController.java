package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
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
     * spaces ignored). When the name is of a person transferred to the sheet, the lines about them from
     * the sheet they came from follow (up to the line of their transfer here), newest first, each as
     * that sheet's file holds it — and so on, for a sheet they had come to by transfer in turn. With a name,
     * the matching lines of the sheet's descendants come between: each sheet's newest first, sheets by id.
     */
    public static void list(Context ctx) throws java.sql.SQLException {
        String sheet = ctx.pathParam("sheet").trim();
        String filter = ctx.queryParam("name");
        String key = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        List<String> all = Audit.lines();
        List<String> own = about(all, sheet, key, all.size());
        List<String> out = new ArrayList<>(own);
        if (!key.isEmpty()) {
            // the lines about them on each of the sheet's descendants, sheets by id
            for (String d : descendants(sheet)) {
                out.addAll(about(all, d, key, all.size()));
            }
            Set<String> seen = new HashSet<>();
            seen.add(sheet);
            String at = sheet;
            List<String> here = own;
            while (true) {
                // the newest transfer line here (past, on an earlier sheet, the one of their leaving it):
                // when it says they came from another sheet, they did
                String from = null;
                for (int i = at.equals(sheet) ? 0 : 1; i < here.size(); i++) {
                    String[] parts = here.get(i).split(" ");
                    if (parts[0].equals("PERSON_TRANSFERRED")) {
                        from = valueOf(parts, "from");
                        break;
                    }
                }
                if (from == null || !seen.add(from)) {
                    break;
                }
                // that sheet's lines about them, up to its line of their transfer to this one
                int end = -1;
                for (int i = all.size() - 1; i >= 0; i--) {
                    String[] parts = all.get(i).split(" ");
                    if (parts[0].equals("PERSON_TRANSFERRED") && carries(parts, "sheet", from)
                            && carries(parts, "to", at) && aboutName(parts, key)) {
                        end = i + 1;
                        break;
                    }
                }
                if (end < 0) {
                    break;
                }
                here = about(all, from, key, end);
                out.addAll(here);
                at = from;
            }
        }
        ctx.json(out);
    }

    /** The sheet's descendants (at any depth, as named now in the store), in id order. */
    private static List<String> descendants(String sheet) throws java.sql.SQLException {
        boolean scratch = Database.usingScratch();
        Database.useScratch(false);
        try (java.sql.Connection c = Database.store().getConnection()) {
            List<String> ds = new ArrayList<>(Rollup.descendants(c, sheet));
            java.util.Collections.sort(ds);
            return ds;
        } finally {
            Database.useScratch(scratch);
        }
    }

    /** The first {@code end} lines of the file for {@code sheet} (about {@code key}, when not blank), newest first. */
    private static List<String> about(List<String> all, String sheet, String key, int end) {
        List<String> out = new ArrayList<>();
        for (int i = end - 1; i >= 0; i--) {
            String line = all.get(i);
            String[] parts = line.split(" ");
            if (!carries(parts, "sheet", sheet)) {
                continue;
            }
            if (!key.isEmpty() && !aboutName(parts, key)) {
                continue;
            }
            out.add(line);
        }
        return out;
    }

    private static String valueOf(String[] parts, String field) {
        for (String p : parts) {
            if (p.startsWith(field + "=")) {
                return p.substring(field.length() + 1);
            }
        }
        return null;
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

    /**
     * GET /api/sheets/{sheet}/claims/{id}/timeline -> ["line", ...] newest first: the claim's timeline, each
     * line exactly as the file holds it. A numbered claim's lines are those carrying number=&lt;its number&gt;;
     * a claim with no number has the lines (themselves carrying no number) that name its person, amount and
     * date together.
     */
    public static void timeline(Context ctx) throws java.sql.SQLException {
        String sheet = ctx.pathParam("sheet").trim();
        long id = ctx.pathParamAsClass("id", Long.class).get();
        String number;
        String person;
        String amount;
        String date;
        try (java.sql.Connection c = Database.dataSource().getConnection();
                java.sql.PreparedStatement ps = c.prepareStatement(
                        "SELECT c.claim_number, p.name, c.amount, c.claim_date FROM claim c JOIN person p ON p.id = c.person_id"
                                + " WHERE c.id = ? AND c.sheet_id = ?")) {
            ps.setLong(1, id);
            ps.setString(2, sheet);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("No such claim on this sheet");
                }
                number = rs.getString(1);
                person = rs.getString(2);
                amount = ClaimController.money(rs.getBigDecimal(3));
                date = rs.getDate(4).toLocalDate().toString();
            }
        }
        List<String> all = Audit.lines();
        List<String> out = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0; i--) {
            String line = all.get(i);
            String[] parts = line.split(" ");
            if (!carries(parts, "sheet", sheet)) {
                continue;
            }
            boolean ours;
            if (number != null && !number.isEmpty()) {
                ours = carries(parts, "number", number);
            } else {
                ours = valueOf(parts, "number") == null && person.trim().equals(fieldValue(parts, "person"))
                        && carries(parts, "amount", amount) && carries(parts, "date", date);
            }
            if (ours) {
                out.add(line);
            }
        }
        ctx.json(out);
    }

    /** The value of the line's first {@code field}= field, run over spaces up to the next field; null when absent. */
    private static String fieldValue(String[] parts, String field) {
        for (int i = 1; i < parts.length; i++) {
            if (parts[i].startsWith(field + "=")) {
                StringBuilder v = new StringBuilder(parts[i].substring(field.length() + 1));
                for (int j = i + 1; j < parts.length && !parts[j].matches("[A-Za-z][A-Za-z0-9_-]*=.*"); j++) {
                    v.append(' ').append(parts[j]);
                }
                return v.toString().trim();
            }
        }
        return null;
    }

    /**
     * GET /api/sheets/{sheet}/activity -> ["&lt;user&gt; &lt;EVENT&gt; &lt;count&gt;", ...]: for every user
     * and every event in the sheet's lines of the audit file, how many lines that user wrote of that event,
     * sorted by user then event. It records nothing.
     */
    public static void activity(Context ctx) {
        String sheet = ctx.pathParam("sheet").trim();
        java.util.TreeMap<String, java.util.TreeMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : Audit.lines()) {
            String[] parts = line.split(" ");
            if (parts.length < 2 || !carries(parts, "sheet", sheet)) {
                continue;
            }
            String by = valueOf(parts, "by");
            if (by == null || by.isEmpty()) {
                continue;
            }
            counts.computeIfAbsent(by, k -> new java.util.TreeMap<>()).merge(parts[0], 1, Integer::sum);
        }
        List<String> out = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> out.add(user + " " + event + " " + n)));
        ctx.json(out);
    }
}
