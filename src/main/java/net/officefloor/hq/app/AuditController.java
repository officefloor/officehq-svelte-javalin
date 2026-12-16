package net.officefloor.hq.app;

import io.javalin.http.Context;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The audit viewer: reads the sheet's lines back from the audit file, newest first. Filtered by the
 * name of a person transferred here, the lines about them from the sheet they came from follow,
 * newest first, as that sheet's lines hold them. Filtered by a name, the matching lines of the
 * sheet's descendants come between the two: each sheet's newest first, the sheets by id.
 */
public final class AuditController {

    /** A name= or person= field: its value runs up to the next " key=" or the end of the line. */
    private static final Pattern PERSON_FIELD = Pattern.compile("(?:^| )(?:name|person)=(.*?)(?= [a-z][a-z0-9-]*=|$)");

    private AuditController() {
    }

    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        String filter = ctx.queryParam("name");
        String key = filter == null || filter.isBlank() ? null : PersonController.nameKey(filter);
        List<String> all = Audit.read();
        List<String> lines = lines(all, sheet, key);
        if (key != null) {
            for (String descendant : descendants(sheet)) {
                lines.addAll(lines(all, descendant, key));
            }
            String origin = origin(sheet, key);
            if (origin != null) {
                lines.addAll(lines(all, origin, key));
            }
        }
        ctx.json(Map.of("lines", lines));
    }

    /**
     * The sheet's activity: for every user and every event in the sheet's audit lines, one line
     * "&lt;user&gt; &lt;EVENT&gt; &lt;count&gt;", sorted by user then event.
     */
    public static void activity(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        java.util.TreeMap<String, java.util.TreeMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : Audit.read()) {
            String[] parts = line.split(" ", 4);
            if (parts.length < 3 || !parts[1].equals("sheet=" + sheet) || !parts[2].startsWith("by=")) {
                continue;
            }
            String user = parts[2].substring("by=".length());
            counts.computeIfAbsent(user, u -> new java.util.TreeMap<>()).merge(parts[0], 1, Integer::sum);
        }
        List<String> lines = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> lines.add(user + " " + event + " " + n)));
        ctx.json(Map.of("lines", lines));
    }

    /** Every sheet below the sheet (children, their children, and so on), ordered by id. */
    private static List<String> descendants(String sheet) throws SQLException {
        java.util.TreeSet<String> found = new java.util.TreeSet<>();
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE parent_id = ?")) {
            while (!todo.isEmpty()) {
                ps.setString(1, todo.poll());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String id = rs.getString(1);
                        if (!id.equals(sheet) && found.add(id)) {
                            todo.add(id);
                        }
                    }
                }
            }
        }
        return new ArrayList<>(found);
    }

    /** The sheet the person of this name (or alias) on the sheet was transferred from, or null. */
    private static String origin(String sheet, String key) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, p.origin_sheet, a.alias FROM person p LEFT JOIN person_alias a "
                                + "ON a.sheet_id = p.sheet_id AND a.person_id = p.id "
                                + "WHERE p.sheet_id = ? AND p.origin_sheet IS NOT NULL")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String alias = rs.getString(3);
                    if (PersonController.nameKey(rs.getString(1)).equals(key)
                            || (alias != null && PersonController.nameKey(alias).equals(key))) {
                        return rs.getString(2);
                    }
                }
            }
        }
        return null;
    }

    /** The sheet's lines (those about the person of the key, when one is given), newest first. */
    private static List<String> lines(List<String> all, String sheet, String key) {
        List<String> lines = new ArrayList<>();
        for (String line : all) {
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
        return lines;
    }

    /** A field's value on a line: it runs up to the next " key=" or the end of the line. */
    private static String field(String line, String name) {
        Matcher m = Pattern.compile("(?:^| )" + Pattern.quote(name) + "=(.*?)(?= [a-z][a-z0-9-]*=|$)").matcher(line);
        return m.find() ? m.group(1) : null;
    }

    /**
     * A claim's timeline: the sheet's lines about it, newest first, as the file holds them. A
     * numbered claim's are those carrying its number; an unnumbered claim's are those naming its
     * person, amount and date together (and carrying no number, which belongs to another claim).
     */
    public static void claimTimeline(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        long claimId;
        try {
            claimId = Long.parseLong(ctx.pathParam("claimId"));
        } catch (NumberFormatException e) {
            throw new io.javalin.http.NotFoundResponse("no such claim");
        }
        String number;
        String amount;
        String date;
        String person;
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT cl.claim_number, cl.amount, cl.claim_date, p.name FROM claim cl "
                                + "JOIN person p ON p.id = cl.person_id AND p.sheet_id = cl.sheet_id "
                                + "WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("no such claim");
                }
                number = rs.getString(1);
                amount = rs.getBigDecimal(2).toPlainString();
                date = rs.getDate(3).toLocalDate().toString();
                person = rs.getString(4);
            }
        }
        List<String> lines = new ArrayList<>();
        for (String line : lines(Audit.read(), sheet, null)) {
            String lineNumber = field(line, "number");
            boolean ours = number != null
                    ? number.equals(lineNumber)
                    : lineNumber == null && person.equals(field(line, "person"))
                            && amount.equals(field(line, "amount")) && date.equals(field(line, "date"));
            if (ours) {
                lines.add(line);
            }
        }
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
