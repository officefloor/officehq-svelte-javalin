package net.officefloor.hq.app;

import io.javalin.http.Context;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The audit viewer: lists a sheet's audit lines exactly as the audit file holds them, newest
 * first, optionally only those about one person (then also those of the sheet's descendants). It reads the file; it keeps no record of its own.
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
        List<String> all = Audit.lines();
        List<String> out = linesOf(all, sheet, want);
        // Filtered by a name: then the matching lines of the sheet's descendants, each sheet's newest first, sheets by id.
        if (!want.isEmpty()) {
            for (String d : descendantsOf(sheet)) {
                out.addAll(linesOf(all, d, want));
            }
        }
        // A person transferred here: after this sheet's lines come those about them from the sheet they came from.
        String from = want.isEmpty() ? null : transferredFrom(sheet, want);
        if (from != null) {
            out.addAll(linesOf(all, from, want));
        }
        ctx.json(out);
    }

    /**
     * GET /api/sheets/{id}/claims/{claimId}/timeline: the sheet's audit lines about one claim, newest
     * first, as the file holds them. A numbered claim's are those carrying number=<its number>; a
     * claim with no number's are those (carrying no number) naming its person, amount and date together.
     */
    public static void timeline(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        long claimId;
        try {
            claimId = Long.parseLong(ctx.pathParam("claimId"));
        } catch (NumberFormatException e) {
            throw new io.javalin.http.NotFoundResponse("No such claim");
        }
        String number;
        String person;
        String amount;
        String date;
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT c.number, c.amount, c.claim_date, p.name FROM claim c JOIN person p ON p.id = c.person_id "
                             + "WHERE c.sheet_id = ? AND c.id = ?")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("No such claim");
                }
                number = rs.getString(1);
                amount = rs.getBigDecimal(2).setScale(2).toPlainString();
                date = rs.getDate(3).toLocalDate().toString();
                person = rs.getString(4).trim().toLowerCase(Locale.ROOT);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        List<String> out = new ArrayList<>();
        for (String line : linesOf(Audit.lines(), sheet, "")) {
            java.util.Optional<String> lineNumber = field(line, "number");
            if (number != null) {
                if (lineNumber.isPresent() && lineNumber.get().trim().equals(number)) {
                    out.add(line);
                }
            } else if (lineNumber.isEmpty() && about(line, person)
                    && amount.equals(field(line, "amount").map(String::trim).orElse(null))
                    && date.equals(field(line, "date").map(String::trim).orElse(null))) {
                out.add(line);
            }
        }
        ctx.json(out);
    }

    /**
     * GET /api/sheets/{id}/activity: for every user and event in the sheet's audit lines, one line
     * {@code <user> <EVENT> <count>}, sorted by user then event. It reads the file; it records nothing.
     */
    public static void activity(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        java.util.Map<String, java.util.Map<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : linesOf(Audit.lines(), sheet, "")) {
            int space = line.indexOf(' ');
            String event = space < 0 ? line : line.substring(0, space);
            String user = field(line, "by").map(String::trim).orElse(null);
            if (user == null || user.isEmpty() || event.isEmpty()) {
                continue;
            }
            counts.computeIfAbsent(user, u -> new java.util.TreeMap<>()).merge(event, 1, Integer::sum);
        }
        List<String> out = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> out.add(user + " " + event + " " + n)));
        ctx.json(out);
    }

    /** The sheet's lines, newest first, only those about the person when one is wanted. */
    private static List<String> linesOf(List<String> all, String sheet, String want) {
        List<String> out = new ArrayList<>();
        for (String line : all) {
            if (!sheet.equals(field(line, "sheet").orElse(null))) {
                continue;
            }
            if (!want.isEmpty() && !about(line, want)) {
                continue;
            }
            out.add(line);
        }
        java.util.Collections.reverse(out);
        return out;
    }

    /** The sheet's descendants (children, their children, and so on; the sheet itself left out), by id. */
    private static List<String> descendantsOf(String sheet) {
        java.util.Set<String> seen = new java.util.TreeSet<>();
        java.util.Deque<String> todo = new java.util.ArrayDeque<>();
        todo.add(sheet);
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
            while (!todo.isEmpty()) {
                ps.setString(1, todo.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1);
                        if (!child.equals(sheet) && seen.add(child)) {
                            todo.add(child);
                        }
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return new ArrayList<>(seen);
    }

    /** The sheet the person of that name on this sheet was transferred from (null when none). */
    private static String transferredFrom(String sheet, String want) {
        try (Connection c = Database.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT transferred_from FROM person WHERE sheet_id = ? AND name_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, want);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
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
