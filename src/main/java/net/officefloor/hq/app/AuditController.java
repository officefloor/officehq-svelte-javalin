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

/**
 * The audit viewer: the sheet's lines of the audit file, read from the file as it holds them (it
 * keeps no record of its own), newest first. With a name it keeps only the lines about that
 * person, those carrying {@code name=<the name>} or {@code person=<the name>}, the name compared as
 * the store compares names (trimmed, without regard to case). When that name is a person on the sheet
 * who was transferred here, the lines about them from the sheet they came from follow, newest first,
 * as that sheet's file holds them: those written up to their transfer here. With a name, the
 * lines about that person on each of the sheet's descendants (see {@link ConsolidatedController})
 * come after the sheet's own, each sheet's newest first, the sheets in order of id, and before the
 * lines from the sheet the person came from.
 */
public final class AuditController {

    private AuditController() {
    }

    /** GET /api/sheets/{id}/audit?name=... -> [line] newest first. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        String name = ctx.queryParam("name");
        String wanted = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        String sheetField = " sheet=" + id + " ";
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            if (line.contains(sheetField) && (wanted.isEmpty() || about(line, wanted))) {
                out.add(line);
            }
        }
        Collections.reverse(out);
        if (!wanted.isEmpty()) {
            List<String> descendants;
            try (Connection c = Database.live().getConnection()) {
                descendants = new ArrayList<>(ConsolidatedController.descendants(c, id));
            }
            Collections.sort(descendants);
            for (String d : descendants) {
                out.addAll(sheetLines(d, wanted));
            }
            String origin = originOf(id, wanted);
            if (origin != null) {
                out.addAll(fromOrigin(origin, id, wanted));
            }
        }
        ctx.json(out);
    }

    /**
     * GET /api/sheets/{id}/claims/{claimId}/timeline -> [line] newest first: the sheet's audit lines
     * about the claim, as the file holds them. For a claim with a number, those carrying
     * {@code number=<its number>}; for a claim without one, those naming its person, amount and date
     * together (and no number, which would make them about a numbered claim).
     */
    public static void claimTimeline(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        long claimId;
        try {
            claimId = Long.parseLong(ctx.pathParam("claimId"));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("claim id must be a number");
        }
        ClaimController.Claim claim;
        String person;
        try (Connection c = Database.dataSource().getConnection()) {
            claim = ClaimController.find(c, id, claimId);
            person = ClaimController.personName(c, id, claim.personId());
        }
        String sheetField = " sheet=" + id + " ";
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            if (!line.contains(sheetField)) {
                continue;
            }
            boolean about = claim.number() != null
                    ? carries(line, " number=" + claim.number())
                    : carries(line, " person=" + person) && carries(line, " amount=" + claim.amount())
                            && carries(line, " date=" + claim.date()) && !line.contains(" number=");
            if (about) {
                out.add(line);
            }
        }
        Collections.reverse(out);
        ctx.json(out);
    }

    /**
     * GET /api/sheets/{id}/activity -> ["user EVENT count"]: for every user and every event in the
     * sheet's lines of the audit file, how many lines that user wrote of that event, sorted by user
     * then event.
     */
    public static void activity(Context ctx) {
        SessionController.user(ctx);
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        String sheetField = " sheet=" + id + " ";
        java.util.TreeMap<String, java.util.TreeMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : Audit.lines()) {
            if (!line.contains(sheetField)) {
                continue;
            }
            int space = line.indexOf(' ');
            String by = valueOf(line, "by");
            if (space <= 0 || by == null) {
                continue;
            }
            counts.computeIfAbsent(by, k -> new java.util.TreeMap<>())
                    .merge(line.substring(0, space), 1, Integer::sum);
        }
        List<String> out = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> out.add(user + " " + event + " " + n)));
        ctx.json(out);
    }

    /** The value of a line's first {@code name=value} field, or null when it has none. */
    private static String valueOf(String line, String name) {
        String key = " " + name + "=";
        int at = line.indexOf(key);
        if (at < 0) {
            return null;
        }
        int start = at + key.length();
        int end = line.indexOf(' ', start);
        return line.substring(start, end < 0 ? line.length() : end);
    }

    /** A sheet's lines about the person, newest first. */
    private static List<String> sheetLines(String sheet, String wanted) {
        String sheetField = " sheet=" + sheet + " ";
        List<String> out = new ArrayList<>();
        for (String line : Audit.lines()) {
            if (line.contains(sheetField) && about(line, wanted)) {
                out.add(line);
            }
        }
        Collections.reverse(out);
        return out;
    }

    /** The sheet the person of this name on the sheet came from, or null when not transferred here. */
    private static String originOf(String sheet, String wanted) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT origin_sheet FROM person"
                        + " WHERE sheet_id = ? AND name_key = ? AND origin_sheet IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.setString(2, wanted);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * The origin sheet's lines about the person, newest first, up to (and with) the last line
     * recording their transfer to this sheet.
     */
    private static List<String> fromOrigin(String origin, String sheet, String wanted) {
        String sheetField = " sheet=" + origin + " ";
        List<String> lines = new ArrayList<>();
        int transferAt = -1;
        for (String line : Audit.lines()) {
            if (line.contains(sheetField) && about(line, wanted)) {
                lines.add(line);
                if (line.startsWith("PERSON_TRANSFERRED ") && carries(line, " to=" + sheet)) {
                    transferAt = lines.size();
                }
            }
        }
        List<String> out = new ArrayList<>(transferAt < 0 ? lines : lines.subList(0, transferAt));
        Collections.reverse(out);
        return out;
    }

    /** Whether a line carries name=<wanted> or person=<wanted> (wanted is trimmed, lower case). */
    private static boolean about(String line, String wanted) {
        String lower = line.toLowerCase(Locale.ROOT);
        return carries(lower, " name=" + wanted) || carries(lower, " person=" + wanted);
    }

    private static boolean carries(String line, String field) {
        int from = 0;
        while (true) {
            int at = line.indexOf(field, from);
            if (at < 0) {
                return false;
            }
            int end = at + field.length();
            if (end == line.length() || line.charAt(end) == ' ') {
                return true;
            }
            from = at + 1;
        }
    }
}
