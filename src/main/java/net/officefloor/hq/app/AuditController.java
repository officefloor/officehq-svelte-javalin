package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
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
     * (case and surrounding spaces ignored), followed by the lines about the name of each of the
     * sheet's descendants (the sheets that have it as a parent, their children and so on), sheet by
     * sheet in order of id, each newest first. When a person of that name on this sheet was brought here
     * by a transfer, this sheet's lines are followed by the lines about them from the sheet they came
     * from (up to the line of that transfer), newest first, as that sheet's lines are held.
     */
    public static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        String raw = ctx.queryParam("name");
        String name = raw == null ? "" : key(raw);
        List<String> all = Audit.lines();
        List<String> out = linesOf(all, sheet, name, null);
        if (!name.isEmpty()) {
            for (String descendant : descendants(sheet)) {
                out.addAll(linesOf(all, descendant, name, null));
            }
            for (String[] origin : origins(sheet, name)) {
                String transferred = "PERSON_TRANSFERRED sheet=" + origin[1] + " ";
                String toHere = " to=" + sheet;
                out.addAll(linesOf(all, origin[1], key(origin[0]),
                        line -> line.startsWith(transferred) && (line + " ").contains(toHere + " ")));
            }
        }
        ctx.json(out);
    }

    /**
     * The sheet's lines (about the name, when one is given), newest first. With a last-line test, only
     * the lines up to and including the latest line passing it (none when no line passes).
     */
    private static List<String> linesOf(List<String> all, String sheet, String name,
            java.util.function.Predicate<String> last) {
        String mark = " sheet=" + sheet + " ";
        List<String> out = new ArrayList<>();
        int end = -1;
        for (String line : all) {
            if ((line + " ").contains(mark) && (name.isEmpty() || about(line, name))) {
                out.add(line);
                if (last != null && last.test(line)) {
                    end = out.size();
                }
            }
        }
        if (last != null) {
            out = end < 0 ? new ArrayList<>() : new ArrayList<>(out.subList(0, end));
        }
        Collections.reverse(out);
        return out;
    }

    /** Any key=value field; its value runs up to the next " key=" field or the line's end. */
    private static final Pattern FIELD =
            Pattern.compile(" ([A-Za-z][A-Za-z0-9_-]*)=(.*?)(?= [A-Za-z][A-Za-z0-9_-]*=|$)");

    /**
     * GET /api/sheets/{id}/claims/{claimId}/timeline — the sheet's audit lines about the claim, newest
     * first, as the file holds them: for a numbered claim the lines carrying number=&lt;its number&gt;;
     * for a claim with no number the lines carrying no number that name its person, amount and date
     * together.
     */
    public static void timeline(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        long claimId;
        try {
            claimId = Long.parseLong(ctx.pathParam("claimId"));
        } catch (NumberFormatException e) {
            throw new io.javalin.http.NotFoundResponse("no such claim");
        }
        String number;
        String person;
        String amount;
        String date;
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT cl.claim_number, p.name, cl.amount, cl.claim_date FROM claim cl "
                                + "JOIN person p ON p.id = cl.person_id WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("no such claim");
                }
                number = rs.getString(1);
                person = key(rs.getString(2));
                amount = rs.getBigDecimal(3).setScale(2).toPlainString();
                date = rs.getDate(4).toLocalDate().toString();
            }
        }
        String mark = " sheet=" + sheet + " ";
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            if (!(line + " ").contains(mark)) {
                continue;
            }
            java.util.Map<String, List<String>> fields = fields(line);
            List<String> numbers = fields.getOrDefault("number", List.of());
            boolean about;
            if (number != null) {
                about = numbers.contains(number);
            } else {
                about = numbers.isEmpty()
                        && fields.getOrDefault("person", List.of()).stream().anyMatch(v -> key(v).equals(person))
                        && fields.getOrDefault("amount", List.of()).contains(amount)
                        && fields.getOrDefault("date", List.of()).contains(date);
            }
            if (about) {
                out.add(line);
            }
        }
        Collections.reverse(out);
        ctx.json(out);
    }

    /**
     * GET /api/sheets/{id}/activity — the sheet's activity: for every user and every event in the
     * sheet's audit lines, one line {@code <user> <EVENT> <count>}, sorted by user then event.
     */
    public static void activity(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = SheetController.sheetId(ctx);
        String mark = " sheet=" + sheet + " ";
        java.util.TreeMap<String, java.util.TreeMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : Audit.lines()) {
            if (!(line + " ").contains(mark)) {
                continue;
            }
            java.util.Map<String, List<String>> fields = fields(line);
            if (!fields.getOrDefault("sheet", List.of()).contains(sheet)) {
                continue;
            }
            List<String> by = fields.getOrDefault("by", List.of());
            int space = line.indexOf(' ');
            if (by.isEmpty() || space <= 0) {
                continue;
            }
            counts.computeIfAbsent(by.get(0), k -> new java.util.TreeMap<>())
                    .merge(line.substring(0, space), 1, Integer::sum);
        }
        List<String> out = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> out.add(user + " " + event + " " + n)));
        ctx.json(out);
    }

    /** The line's fields: each key with its values, in order. */
    private static java.util.Map<String, List<String>> fields(String line) {
        java.util.Map<String, List<String>> out = new java.util.HashMap<>();
        Matcher m = FIELD.matcher(line);
        while (m.find()) {
            out.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(m.group(2));
        }
        return out;
    }

    /** The name and origin sheet of each person of the name on the sheet who was brought there by a transfer. */
    private static List<String[]> origins(String sheet, String name) throws SQLException {
        List<String[]> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT name, origin_sheet FROM person WHERE sheet_id = ? AND name_key = ? "
                                + "AND origin_sheet IS NOT NULL ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new String[] {rs.getString(1), rs.getString(2)});
                }
            }
        }
        return out;
    }

    /** Every sheet below the sheet in the tree of parents, in order of id; never the sheet itself. */
    private static List<String> descendants(String sheet) throws SQLException {
        java.util.Map<String, List<String>> children = new java.util.HashMap<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT id, parent_id FROM sheet WHERE parent_id IS NOT NULL");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                children.computeIfAbsent(rs.getString(2), k -> new ArrayList<>()).add(rs.getString(1));
            }
        }
        java.util.Set<String> seen = new java.util.TreeSet<>();
        java.util.Deque<String> todo = new java.util.ArrayDeque<>(List.of(sheet));
        while (!todo.isEmpty()) {
            for (String child : children.getOrDefault(todo.pop(), List.of())) {
                if (!child.equals(sheet) && seen.add(child)) {
                    todo.push(child);
                }
            }
        }
        return new ArrayList<>(seen);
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
