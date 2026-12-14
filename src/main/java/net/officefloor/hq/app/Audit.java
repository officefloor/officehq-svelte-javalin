package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Audit sink: appends one record per line to a KNOWN FILE (the AUDIT_FILE environment variable,
 * default .run/audit.log) so tests can assert side-effects by reading that file — the second
 * test-assertion channel alongside the UI. The file path + one-record-per-line format is a stable
 * contract, like data-testid: features may be rewritten as long as they keep emitting the agreed
 * records.
 *
 * Call {@code Audit.record(...)} from any feature that must record an audit entry. Each write
 * flushes (append + SYNC) so a test reads the record immediately.
 */
public final class Audit {

    private static final Path FILE = Path.of(
            System.getenv().getOrDefault("AUDIT_FILE", ".run/audit.log"));

    private Audit() {
    }

    /** The records held back by a running {@link #deferred} block on this thread (null: none). */
    private static final ThreadLocal<List<String>> HELD = new ThreadLocal<>();

    /** Work whose audit records are held back until it completes. */
    public interface Work {
        void run() throws SQLException;
    }

    /**
     * Run the work with its audit records held back: appended in order once it completes, dropped
     * when it throws.
     */
    public static void deferred(Work work) throws SQLException {
        List<String> outer = HELD.get();
        List<String> held = new ArrayList<>();
        HELD.set(held);
        try {
            work.run();
        } finally {
            HELD.set(outer);
        }
        for (String entry : held) {
            record(entry);
        }
    }

    /** Append one audit record. Tests assert the exact line(s) in the file. */
    public static void record(String entry) {
        List<String> held = HELD.get();
        if (held != null) {
            held.add(entry);
            return;
        }
        append(entry);
    }

    private static synchronized void append(String entry) {
        try {
            Path parent = FILE.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(FILE, entry + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.SYNC);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Append one change record: the event, then {@code sheet=<id>} and {@code by=<user>}, then the
     * given {@code key=value} fields in order, separated by single spaces.
     */
    public static void change(String event, String sheet, String user, String... fields) {
        StringBuilder line = new StringBuilder(event).append(" sheet=").append(sheet).append(" by=").append(user);
        for (String field : fields) {
            line.append(' ').append(field);
        }
        if (!REPORTS.contains(event)) {
            String steward = delegatorOf(sheet, user);
            if (steward != null) {
                line.append(" for=").append(steward);
            }
        }
        record(line.toString());
    }

    /** The lines that only report figures: never marked with the steward a change was made for. */
    private static final Set<String> REPORTS = Set.of("ROLLUP", "TOTALS", "ALERT");

    /** The steward who delegated the role to the user for the sheet's today, read in the running transaction. */
    private static String delegatorOf(String sheet, String user) {
        try {
            Connection c = Database.current();
            if (c != null) {
                return Delegations.delegatorOf(c, sheet, user);
            }
            try (Connection own = Database.dataSource().getConnection()) {
                return Delegations.delegatorOf(own, sheet, user);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The audit viewer: the sheet's lines exactly as the file holds them, newest first; with a name
     * in {@code name}, only the lines about that person ({@code name=} or {@code person=} it, compared
     * as names are compared: trimmed, without regard to case), followed by the lines about that name
     * of each of the sheet's descendants (sheets by id, each newest first), followed, when that person came to
     * the sheet by a transfer, by the lines about them from the sheet they came from, newest first,
     * as that sheet's lines are held. It reads the file; it records nothing.
     */
    public static void view(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        String filter = ctx.queryParam("name");
        String name = filter == null ? "" : filter;
        List<String> shown = new ArrayList<>(lines(sheet, name));
        if (!name.isBlank()) {
            for (String descendant : descendantsOf(sheet)) {
                shown.addAll(lines(descendant, name));
            }
            String[] origin = originOf(sheet, name);
            if (origin != null) {
                shown.addAll(lines(origin[0], origin[1]));
            }
        }
        ctx.json(shown);
    }

    /**
     * A claim's timeline: the sheet's audit lines about the claim, newest first, exactly as the file
     * holds them. For a numbered claim, the lines carrying its number ({@code number=<its number>});
     * for a claim with no number, the lines naming its person, amount and date together (and no number,
     * which would be another claim's). It reads the
     * file; it records nothing.
     */
    public static void claimTimeline(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        long claimId;
        try {
            claimId = Long.parseLong(ctx.pathParam("claimId"));
        } catch (NumberFormatException e) {
            throw new BadRequestResponse("A claim id is required");
        }
        String number;
        String amount;
        String date;
        String person;
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT cl.number, cl.amount, cl.claim_date, p.name"
                        + " FROM claim cl JOIN person p ON p.id = cl.person_id"
                        + " WHERE cl.id = ? AND cl.sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new io.javalin.http.NotFoundResponse("No such claim on this sheet");
                }
                number = rs.getString(1);
                amount = rs.getBigDecimal(2).setScale(2).toPlainString();
                date = rs.getDate(3).toLocalDate().toString();
                person = rs.getString(4);
            }
        }
        List<String> shown = new ArrayList<>();
        for (String line : lines(sheet, "")) {
            boolean about = number != null && !number.isBlank()
                    ? carries(line, "number=", number)
                    : field(line, "person=", person) && carries(line, "amount=", amount)
                            && carries(line, "date=", date) && !line.contains(" number=");
            if (about) {
                shown.add(line);
            }
        }
        ctx.json(shown);
    }

    /**
     * The sheet's activity: for every user and every event in the sheet's audit lines, one line
     * {@code <user> <EVENT> <count>}, sorted by user then event. It reads the file; it records nothing.
     */
    public static void activity(Context ctx) {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        java.util.TreeMap<String, java.util.TreeMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : lines(sheet, "")) {
            int space = line.indexOf(' ');
            String event = space < 0 ? line : line.substring(0, space);
            String user = value(line, "by=");
            if (user == null) {
                continue;
            }
            counts.computeIfAbsent(user, u -> new java.util.TreeMap<>()).merge(event, 1, Integer::sum);
        }
        List<String> shown = new ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> shown.add(user + " " + event + " " + n)));
        ctx.json(shown);
    }

    /** The value of the line's first field {@code key} (running to the next field); null when it has none. */
    private static String value(String line, String key) {
        int at = line.indexOf(" " + key);
        if (at < 0) {
            return null;
        }
        int start = at + 1 + key.length();
        java.util.regex.Matcher next = NEXT_FIELD.matcher(line);
        int end = next.find(start) ? next.start() : line.length();
        return line.substring(start, end);
    }

    /** Whether the line carries the field {@code key} whose value (running to the next field) is exactly the value. */
    private static boolean field(String line, String key, String value) {
        String k = " " + key;
        int at = line.indexOf(k);
        while (at >= 0) {
            int start = at + k.length();
            java.util.regex.Matcher next = NEXT_FIELD.matcher(line);
            int end = next.find(start) ? next.start() : line.length();
            if (line.substring(start, end).equals(value)) {
                return true;
            }
            at = line.indexOf(k, at + 1);
        }
        return false;
    }

    /** The sheet's descendants (children, their children, and so on), by id. */
    private static List<String> descendantsOf(String sheet) throws SQLException {
        try (Connection c = Database.dataSource().getConnection()) {
            List<String> out = new ArrayList<>(SheetController.descendantsOf(c, sheet));
            java.util.Collections.sort(out);
            return out;
        }
    }

    /** The sheet the named person came from and the name they had there; null when not transferred. */
    private static String[] originOf(String sheet, String name) throws SQLException {
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT origin_sheet, origin_name FROM person"
                        + " WHERE sheet_id = ? AND name_key = LOWER(?) AND origin_sheet IS NOT NULL")) {
            ps.setString(1, sheet);
            ps.setString(2, name.trim().toLowerCase(Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new String[] {rs.getString(1), rs.getString(2)} : null;
            }
        }
    }

    /** The sheet's audit lines, newest first, about the named person when a name is given. */
    static List<String> lines(String sheet, String name) {
        String wanted = name.trim().toLowerCase(Locale.ROOT);
        List<String> all;
        synchronized (Audit.class) {
            try {
                all = Files.exists(FILE) ? Files.readAllLines(FILE, StandardCharsets.UTF_8) : List.of();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        List<String> shown = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0; i--) {
            String line = all.get(i);
            if (!line.isEmpty() && carries(line, "sheet=", sheet)
                    && (wanted.isEmpty() || about(line, wanted))) {
                shown.add(line);
            }
        }
        return shown;
    }

    /** Whether the line carries the field {@code key} with exactly the value. */
    private static boolean carries(String line, String key, String value) {
        String field = " " + key + value;
        int at = line.indexOf(field);
        while (at >= 0) {
            int end = at + field.length();
            if (end == line.length() || line.charAt(end) == ' ') {
                return true;
            }
            at = line.indexOf(field, at + 1);
        }
        return false;
    }

    /** Whether the line names the person (lower-cased, trimmed) in a name= or person= field. */
    private static boolean about(String line, String wanted) {
        String lower = line.toLowerCase(Locale.ROOT);
        for (String key : new String[] {" name=", " person="}) {
            int at = lower.indexOf(key);
            while (at >= 0) {
                int start = at + key.length();
                // the value runs to the next " key=" field, so a name may hold spaces
                java.util.regex.Matcher next = NEXT_FIELD.matcher(lower);
                int end = next.find(start) ? next.start() : lower.length();
                if (lower.substring(start, end).trim().equals(wanted)) {
                    return true;
                }
                at = lower.indexOf(key, at + 1);
            }
        }
        return false;
    }

    private static final java.util.regex.Pattern NEXT_FIELD = java.util.regex.Pattern.compile(" [a-z][a-z0-9_-]*=");

    /** Remove the audit file. */
    public static synchronized void clear() {
        try {
            Files.deleteIfExists(FILE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
