package net.officefloor.hq.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.util.List;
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

    /**
     * The events that only report figures (not a change of their own): they never carry the for= of
     * a delegation.
     */
    private static final Set<String> FIGURES_ONLY = Set.of("ROLLUP", "TOTALS", "ALERT");

    /**
     * Append one audit record ({@code EVENT sheet=<id> by=<user> ...}). Tests assert the exact line(s)
     * in the file. A change made by a user acting under a steward's delegation (DelegationController)
     * ends with {@code for=<the steward who delegated>}, except on a line that only reports figures.
     */
    public static synchronized void record(String entry) {
        if (AsOfView.schema() != null) {
            return; // a screen shown as of a date changes nothing, the audit file included
        }
        List<String> held = HELD.get();
        if (held != null) {
            held.add(entry + actingFor(entry));
            return;
        }
        write(entry + actingFor(entry));
    }

    /** The lines this thread is holding back while an all-or-nothing change runs (null when none). */
    private static final ThreadLocal<List<String>> HELD = new ThreadLocal<>();

    /** Work whose audit lines are held back until it is done. */
    interface Work<T> {
        T run() throws java.sql.SQLException;
    }

    /**
     * Runs work holding back every line it records: when it completes they are written, in order;
     * when it throws none is written.
     */
    static <T> T allOrNothing(Work<T> work) throws java.sql.SQLException {
        if (HELD.get() != null) {
            return work.run();
        }
        HELD.set(new java.util.ArrayList<>());
        List<String> held;
        T result;
        try {
            result = work.run();
            held = HELD.get();
        } finally {
            HELD.remove();
        }
        synchronized (Audit.class) {
            for (String line : held) {
                write(line);
            }
        }
        return result;
    }

    /** The " for=<steward>" suffix of a line, or "" when its user acts for no one. */
    private static String actingFor(String entry) {
        int space = entry.indexOf(' ');
        if (space < 0 || FIGURES_ONLY.contains(entry.substring(0, space))) {
            return "";
        }
        String sheet = field(entry, "sheet");
        String by = field(entry, "by");
        if (sheet == null || by == null) {
            return "";
        }
        try {
            String steward = DelegationController.delegatorOf(sheet, by);
            return steward == null ? "" : " for=" + steward;
        } catch (SQLException e) {
            throw new IllegalStateException("could not read the delegations", e);
        }
    }

    /** The value of a {@code name=value} field of a line, or null when it has none. */
    private static String field(String entry, String name) {
        String key = " " + name + "=";
        int at = entry.indexOf(key);
        if (at < 0) {
            return null;
        }
        int start = at + key.length();
        int end = entry.indexOf(' ', start);
        return entry.substring(start, end < 0 ? entry.length() : end);
    }

    private static void write(String entry) {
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

    /** Every line the audit file holds, in the order written (empty when there is no file yet). */
    public static synchronized List<String> lines() {
        try {
            if (!Files.exists(FILE)) {
                return List.of();
            }
            return Files.readAllLines(FILE, StandardCharsets.UTF_8);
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
