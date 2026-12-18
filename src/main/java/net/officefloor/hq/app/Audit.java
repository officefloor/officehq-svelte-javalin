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

    /** The steward the current request's user acts for under a delegation; null when none. */
    private static final ThreadLocal<String> ACTING_FOR = new ThreadLocal<>();

    /**
     * Set (or, with null, clear) the steward the current request's user acts for under a
     * delegation: every record of the change then ends with {@code for=<steward>}, except the
     * lines that only report figures (ROLLUP, TOTALS, ALERT).
     */
    static void actingFor(String steward) {
        if (steward == null) {
            ACTING_FOR.remove();
        } else {
            ACTING_FOR.set(steward);
        }
    }

    private static boolean reportsFigures(String entry) {
        return entry.startsWith("ROLLUP ") || entry.startsWith("TOTALS ") || entry.startsWith("ALERT ");
    }

    /** Append one audit record. Tests assert the exact line(s) in the file. */
    public static synchronized void record(String entry) {
        String steward = ACTING_FOR.get();
        if (steward != null && !reportsFigures(entry)) {
            entry = entry + " for=" + steward;
        }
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

    /** Every line the audit file holds now, in file order; none when there is no file. */
    public static synchronized java.util.List<String> lines() {
        try {
            if (!Files.exists(FILE)) {
                return java.util.List.of();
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
