package net.officefloor.hq.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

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

    /** The sheet and user of the request being handled, set per request thread. */
    private record Actor(String sheet, String user) {
    }

    private static final ThreadLocal<Actor> ACTOR = new ThreadLocal<>();

    /** Lines that only report figures: they never name the steward a change was made for. */
    private static final java.util.Set<String> REPORTS = java.util.Set.of("ROLLUP", "TOTALS", "ALERT");

    /** Sets the sheet and user whose changes this thread's request makes. */
    static void setActor(String sheet, String user) {
        ACTOR.set(new Actor(sheet, user));
    }

    static void clearActor() {
        ACTOR.remove();
    }

    /** Lines held back on this thread while an all-or-nothing change runs (null when none is held). */
    private static final ThreadLocal<java.util.List<String>> HELD = new ThreadLocal<>();

    /** Holds back this thread's audit lines until {@link #release()} writes them or {@link #discard()} drops them. */
    static void hold() {
        HELD.set(new java.util.ArrayList<>());
    }

    /** Writes the held lines in the order they were recorded and stops holding. */
    static void release() {
        java.util.List<String> held = HELD.get();
        HELD.remove();
        if (held != null) {
            held.forEach(Audit::record);
        }
    }

    /** Drops the held lines and stops holding. */
    static void discard() {
        HELD.remove();
    }

    /** Append one audit record. Tests assert the exact line(s) in the file. */
    public static void record(String entry) {
        java.util.List<String> held = HELD.get();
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
     * given fields (each already {@code key=value}), separated by single spaces.
     */
    public static void change(String event, String sheet, String user, String... fields) {
        StringBuilder line = new StringBuilder(event)
                .append(" sheet=").append(sheet)
                .append(" by=").append(user);
        for (String field : fields) {
            line.append(' ').append(field);
        }
        String delegator = delegatorFor(event, sheet, user);
        if (delegator != null) {
            line.append(" for=").append(delegator);
        }
        record(line.toString());
    }

    /**
     * The steward a change line is made for: the one who delegated the steward role to the user
     * making the request, while the sheet's today is inside that delegation. Null otherwise, and
     * for a line that only reports figures.
     */
    private static String delegatorFor(String event, String sheet, String user) {
        Actor actor = ACTOR.get();
        if (REPORTS.contains(event) || actor == null || !actor.sheet().equals(sheet) || !actor.user().equals(user)) {
            return null;
        }
        try (java.sql.Connection c = Database.dataSource().getConnection()) {
            return DelegationController.delegator(c, sheet, user);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every line the audit file holds now, oldest first (empty when there is no file). */
    public static synchronized java.util.List<String> lines() {
        try {
            if (!Files.exists(FILE)) {
                return java.util.List.of();
            }
            return Files.readAllLines(FILE, StandardCharsets.UTF_8).stream().filter(l -> !l.isEmpty()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
