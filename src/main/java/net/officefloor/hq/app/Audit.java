package net.officefloor.hq.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.SQLException;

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

    /**
     * The events that only report figures: they never say whom a delegated user acted for. A
     * SNAPSHOT is not one of them: it stands as the record of the today change that took it.
     */
    private static final java.util.Set<String> FIGURES = java.util.Set.of("ROLLUP", "TOTALS", "ALERT");

    /**
     * Append one audit record. Tests assert the exact line(s) in the file. A line of a change made
     * by a user acting under a steward's delegation ends with {@code for=<that steward>}, unless it
     * only reports figures.
     */
    public static synchronized void record(String entry) {
        entry = withActingFor(entry);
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

    private static String withActingFor(String entry) {
        String[] parts = entry.split(" ", 3);
        if (parts.length < 2 || FIGURES.contains(parts[0]) || !parts[1].startsWith("sheet=")) {
            return entry;
        }
        String steward = Delegations.actingFor(parts[1].substring("sheet=".length()));
        return steward == null ? entry : entry + " for=" + steward;
    }

    /**
     * Builds a record: the event, then {@code sheet=} and {@code by=}, then each field (given as
     * {@code name=value}), separated by single spaces.
     */
    public static String entry(String event, String sheet, String user, String... fields) {
        StringBuilder line = new StringBuilder(event).append(" sheet=").append(sheet).append(" by=").append(user);
        for (String field : fields) {
            line.append(' ').append(field);
        }
        return line.toString();
    }

    /**
     * Commits the connection's transaction and appends its record, together, so records are in the
     * order the changes are committed and a change that fails to commit writes no record.
     */
    public static synchronized void commitAndRecord(Connection c, String entry) throws SQLException {
        c.commit();
        record(entry);
    }

    /**
     * Commits the connection's transaction and appends its record followed by {@code more}, all
     * together, so no other change's records come between them.
     */
    public static synchronized void commitAndRecord(Connection c, String entry, java.util.List<String> more)
            throws SQLException {
        c.commit();
        record(entry);
        for (String line : more) {
            record(line);
        }
    }

    /** Commits the connection's transaction and appends {@code lines} (possibly none), together. */
    public static synchronized void commitAndRecord(Connection c, java.util.List<String> lines) throws SQLException {
        c.commit();
        lines.forEach(Audit::record);
    }

    /** A field's key at the start of a token: the word before its {@code =}. */
    private static final java.util.regex.Pattern FIELD = java.util.regex.Pattern.compile(" ([A-Za-z][A-Za-z0-9_-]*)=");

    /**
     * The sheet's lines exactly as the file holds them, newest first. With a name, only the lines
     * about that person: those carrying {@code name=} or {@code person=} that name, compared as names
     * are compared (case and surrounding spaces ignored). Reads the file; keeps nothing of its own.
     */
    public static synchronized java.util.List<String> read(String sheet, String name) {
        java.util.List<String> all;
        try {
            all = Files.exists(FILE) ? Files.readAllLines(FILE, StandardCharsets.UTF_8) : java.util.List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String key = name == null ? "" : name.strip().toLowerCase(java.util.Locale.ROOT);
        java.util.List<String> out = new java.util.ArrayList<>();
        for (int i = all.size() - 1; i >= 0; i--) {
            String line = all.get(i);
            String[] parts = line.split(" ", 3);
            if (parts.length < 2 || !parts[1].equals("sheet=" + sheet)) {
                continue;
            }
            if (key.isEmpty() || isAbout(line, key)) {
                out.add(line);
            }
        }
        return out;
    }

    /** Whether the line carries {@code name=} or {@code person=} the given (lower-cased, stripped) name. */
    private static boolean isAbout(String line, String key) {
        java.util.regex.Matcher m = FIELD.matcher(line);
        java.util.List<int[]> fields = new java.util.ArrayList<>();
        java.util.List<String> keys = new java.util.ArrayList<>();
        while (m.find()) {
            fields.add(new int[] { m.start(), m.end() });
            keys.add(m.group(1));
        }
        for (int i = 0; i < fields.size(); i++) {
            String k = keys.get(i);
            if (!k.equals("name") && !k.equals("person")) {
                continue;
            }
            int end = i + 1 < fields.size() ? fields.get(i + 1)[0] : line.length();
            String value = line.substring(fields.get(i)[1], end);
            if (value.strip().toLowerCase(java.util.Locale.ROOT).equals(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The sheet's lines about one claim exactly as the file holds them, newest first: with a number,
     * the lines carrying {@code number=} that number; without one, the lines carrying no number that
     * name the person (compared as names are compared), the amount and the date together.
     */
    public static synchronized java.util.List<String> readClaim(String sheet, String number, String person,
            String amount, String date) {
        String key = person == null ? "" : person.strip().toLowerCase(java.util.Locale.ROOT);
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String line : read(sheet, null)) {
            java.util.Map<String, String> f = fields(line);
            boolean about = number != null
                    ? number.equals(f.get("number"))
                    : !f.containsKey("number")
                            && f.containsKey("person")
                            && f.get("person").strip().toLowerCase(java.util.Locale.ROOT).equals(key)
                            && amount.equals(f.get("amount"))
                            && date.equals(f.get("date"));
            if (about) {
                out.add(line);
            }
        }
        return out;
    }

    /** The line's fields after its event, by key: the first value of each key. */
    private static java.util.Map<String, String> fields(String line) {
        java.util.regex.Matcher m = FIELD.matcher(line);
        java.util.List<int[]> spans = new java.util.ArrayList<>();
        java.util.List<String> keys = new java.util.ArrayList<>();
        while (m.find()) {
            spans.add(new int[] { m.start(), m.end() });
            keys.add(m.group(1));
        }
        java.util.Map<String, String> out = new java.util.HashMap<>();
        for (int i = 0; i < spans.size(); i++) {
            int end = i + 1 < spans.size() ? spans.get(i + 1)[0] : line.length();
            out.putIfAbsent(keys.get(i), line.substring(spans.get(i)[1], end));
        }
        return out;
    }

    /**
     * The sheet's activity: for every user and every event in the sheet's lines of the file, one
     * line {@code <user> <EVENT> <count>}, sorted by user then event.
     */
    public static synchronized java.util.List<String> activity(String sheet) {
        java.util.SortedMap<String, java.util.SortedMap<String, Integer>> counts = new java.util.TreeMap<>();
        for (String line : read(sheet, null)) {
            String[] parts = line.split(" ", 4);
            if (parts.length < 3 || !parts[2].startsWith("by=")) {
                continue;
            }
            String user = parts[2].substring("by=".length());
            counts.computeIfAbsent(user, u -> new java.util.TreeMap<>()).merge(parts[0], 1, Integer::sum);
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        counts.forEach((user, events) -> events.forEach((event, n) -> out.add(user + " " + event + " " + n)));
        return out;
    }

    /** Remove the audit file. */
    public static synchronized void clear() {
        try {
            Files.deleteIfExists(FILE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
