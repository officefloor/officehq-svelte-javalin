package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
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
 * The audit viewer: reads back what the audit file holds for a sheet, newest first. It is not a
 * second record — it only reads the file. With a name, only the lines about that person: those
 * carrying {@code name=<name>} or {@code person=<name>}, compared as names are (case and
 * surrounding spaces ignored); these are followed by the lines about them on each of the sheet's
 * descendants (each sheet's newest first, the sheets by id); when that person was transferred here, these are followed by the
 * lines about them from the sheet they came from, newest first, as that sheet's file holds them
 * (up to their transfer here — a later namesake there is someone else).
 */
public final class AuditController {

    private AuditController() {
    }

    /** A name= or person= field; its value runs up to the next " key=" field or the line's end. */
    private static final Pattern PERSON_FIELD = Pattern.compile(" (?:name|person)=(.*?)(?= [^ =]+=|$)");

    /** GET /api/sheets/{id}/audit?name=... — the sheet's audit lines, newest first. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        SheetController.user(ctx);
        String raw = ctx.queryParam("name");
        String name = raw == null ? "" : key(raw);
        List<String> lines = new ArrayList<>();
        for (String line : Audit.lines(sheet)) {
            if (name.isEmpty() || about(line, name)) {
                lines.add(line);
            }
        }
        Collections.reverse(lines);
        if (!name.isEmpty()) {
            List<String> descendants;
            try (Connection c = Database.dataSource().getConnection()) {
                descendants = ConsolidatedController.descendants(c, sheet);
            }
            Collections.sort(descendants);
            for (String d : descendants) {
                List<String> theirs = new ArrayList<>();
                for (String line : Audit.lines(d)) {
                    if (about(line, name)) {
                        theirs.add(line);
                    }
                }
                Collections.reverse(theirs);
                lines.addAll(theirs);
            }
            String origin = origin(ctx, sheet, name);
            if (origin != null) {
                lines.addAll(fromOrigin(origin, sheet, name));
            }
        }
        ctx.json(lines);
    }

    /**
     * GET /api/sheets/{id}/activity — for every user and every event in the sheet's audit file, one
     * line {@code <user> <EVENT> <count>}, sorted by user then event.
     */
    public static void activity(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        SheetController.user(ctx);
        java.util.TreeMap<String, java.util.TreeMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : Audit.lines(sheet)) {
            String[] parts = line.split(" ", 4);
            if (parts.length < 3 || !parts[2].startsWith("by=")) {
                continue;
            }
            String user = parts[2].substring("by=".length());
            counts.computeIfAbsent(user, u -> new java.util.TreeMap<>()).merge(parts[0], 1, Integer::sum);
        }
        List<String> lines = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> lines.add(user + " " + event + " " + n)));
        ctx.json(lines);
    }

    /** The sheet the named person on this sheet was transferred from; null when none was. */
    private static String origin(Context ctx, String sheet, String name) throws SQLException {
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT origin_sheet FROM person WHERE sheet_id = ? AND name_key = ? AND origin_sheet IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The origin sheet's lines about the person, newest first, up to their transfer to this sheet. */
    private static List<String> fromOrigin(String origin, String sheet, String name) {
        List<String> about = new ArrayList<>();
        int transfer = -1;
        for (String line : Audit.lines(origin)) {
            if (about(line, name)) {
                about.add(line);
                if (line.startsWith("PERSON_TRANSFERRED ")
                        && TO.matcher(line).results().anyMatch(r -> r.group(1).equals(sheet))) {
                    transfer = about.size();
                }
            }
        }
        List<String> out = new ArrayList<>(transfer < 0 ? about : about.subList(0, transfer));
        Collections.reverse(out);
        return out;
    }

    /** A to= field; its value runs up to the next " key=" field or the line's end. */
    private static final Pattern TO = Pattern.compile(" to=(.*?)(?= [^ =]+=|$)");

    private static boolean about(String line, String name) {
        Matcher m = PERSON_FIELD.matcher(line);
        while (m.find()) {
            if (key(m.group(1)).equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** A line's key=value field; its value runs up to the next " key=" field or the line's end. */
    private static final Pattern FIELD = Pattern.compile(" ([^ =]+)=(.*?)(?= [^ =]+=|$)");

    /**
     * GET /api/sheets/{id}/claims/{claimId}/timeline — the audit lines about a claim, newest first,
     * exactly as the file holds them: those carrying its number ({@code number=<its number>}); for a
     * claim with no number, the lines (with no number of their own) naming its person, amount and
     * date together.
     */
    public static void timeline(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id required");
        }
        SheetController.user(ctx);
        long claimId = ctx.pathParamAsClass("claimId", Long.class).get();
        String number;
        String person;
        String amount;
        String date;
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT c.number, p.name, c.amount, c.claim_date FROM claim c JOIN person p ON p.id = c.person_id"
                             + " WHERE c.id = ? AND c.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("no such claim on this sheet");
                }
                number = rs.getString(1);
                person = key(rs.getString(2));
                amount = rs.getBigDecimal(3).setScale(2).toPlainString();
                date = rs.getDate(4).toLocalDate().toString();
            }
        }
        List<String> lines = new ArrayList<>();
        for (String line : Audit.lines(sheet)) {
            List<String> numbers = values(line, "number");
            boolean about = number != null
                    ? numbers.contains(number)
                    : numbers.isEmpty()
                            && values(line, "person").stream().anyMatch(v -> key(v).equals(person))
                            && values(line, "amount").contains(amount)
                            && values(line, "date").contains(date);
            if (about) {
                lines.add(line);
            }
        }
        Collections.reverse(lines);
        ctx.json(lines);
    }

    /** The values a line gives a field. */
    private static List<String> values(String line, String field) {
        List<String> out = new ArrayList<>();
        Matcher m = FIELD.matcher(line);
        while (m.find()) {
            if (m.group(1).equals(field)) {
                out.add(m.group(2));
            }
        }
        return out;
    }

    private static String key(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }
}
