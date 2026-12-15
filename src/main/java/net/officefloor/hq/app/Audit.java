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

    /** Lines that only report figures: they carry no for=. */
    private static final java.util.Set<String> REPORTS = java.util.Set.of("ROLLUP", "TOTALS", "ALERT");

    private record ActingFor(String sheet, String user, String forUser) {
    }

    /** Who the user of the change this thread handles acts for, on which sheet; null when for no one. */
    private static final ThreadLocal<ActingFor> ACTING_FOR = new ThreadLocal<>();

    private Audit() {
    }

    /**
     * Notes that, for the change this thread now handles, {@code user} acts on {@code sheet} for
     * {@code forUser} (the steward who delegated); null for no one. Every line of the change by that
     * user on that sheet, other than a line that only reports figures, then ends with for=.
     */
    static void actingFor(String sheet, String user, String forUser) {
        if (forUser == null) {
            ACTING_FOR.remove();
        } else {
            ACTING_FOR.set(new ActingFor(sheet, user, forUser));
        }
    }

    /** Whether this thread answers a read of an as-of view, which writes nothing to the audit file. */
    private static final ThreadLocal<Boolean> MUTED = ThreadLocal.withInitial(() -> false);

    /** Mutes (true) or unmutes the audit file for the request this thread handles. */
    static void mute(boolean on) {
        MUTED.set(on);
    }

    /** The lines this thread's change holds back until it is kept; null when lines are written as they come. */
    private static final ThreadLocal<java.util.List<String>> HELD = new ThreadLocal<>();

    /** Holds back the lines this thread's change writes from now on, until {@link #release()} or {@link #discard()}. */
    static void hold() {
        HELD.set(new java.util.ArrayList<>());
    }

    /** Writes the lines held back, in order, and writes lines as they come again. */
    static void release() {
        java.util.List<String> held = HELD.get();
        HELD.remove();
        if (held != null) {
            for (String line : held) {
                write(line);
            }
        }
    }

    /** Drops the lines held back (the change was refused), and writes lines as they come again. */
    static void discard() {
        HELD.remove();
    }

    /** Append one audit record. Tests assert the exact line(s) in the file. */
    public static void record(String entry) {
        if (MUTED.get()) {
            return;
        }
        java.util.List<String> held = HELD.get();
        if (held != null) {
            held.add(withFor(entry));
            return;
        }
        write(withFor(entry));
    }

    private static String withFor(String entry) {
        ActingFor a = ACTING_FOR.get();
        if (a == null) {
            return entry;
        }
        String[] parts = entry.split(" ");
        if (parts.length < 3 || REPORTS.contains(parts[0])) {
            return entry;
        }
        String sheet = null;
        String by = null;
        for (String p : parts) {
            if (sheet == null && p.startsWith("sheet=")) {
                sheet = p.substring("sheet=".length());
            } else if (by == null && p.startsWith("by=")) {
                by = p.substring("by=".length());
            }
        }
        return a.sheet().equals(sheet) && a.user().equals(by) ? entry + " for=" + a.forUser() : entry;
    }

    private static synchronized void write(String entry) {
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

    /** Every line the audit file holds now, in the order written; none when there is no file. */
    public static synchronized java.util.List<String> lines() {
        try {
            return Files.exists(FILE) ? Files.readAllLines(FILE, StandardCharsets.UTF_8) : java.util.List.of();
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
