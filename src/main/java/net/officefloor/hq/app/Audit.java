package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.io.IOException;
import java.net.URLDecoder;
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

    /** Events that only report figures: they never carry {@code for=}. */
    private static final java.util.Set<String> FIGURES_ONLY = java.util.Set.of("ROLLUP", "TOTALS", "ALERT");

    /** For the request on this thread: {sheet, user, steward they act for}; null when none. */
    private static final ThreadLocal<String[]> ACTING_FOR = new ThreadLocal<>();

    /** The request's user acts on the sheet under a delegation from the steward. */
    static void actingFor(String sheet, String user, String steward) {
        ACTING_FOR.set(new String[] {sheet, user, steward});
    }

    static void clearActingFor() {
        ACTING_FOR.remove();
    }

    /** Set on a thread trying a change it will roll back: its records are not written. */
    private static final ThreadLocal<Boolean> MUTED = ThreadLocal.withInitial(() -> false);

    /** Runs {@code body} with this thread's audit records dropped (a trial run that is rolled back). */
    static <T> T muted(java.util.concurrent.Callable<T> body) throws Exception {
        boolean was = MUTED.get();
        MUTED.set(true);
        try {
            return body.call();
        } finally {
            MUTED.set(was);
        }
    }

    /** Append one audit record. Tests assert the exact line(s) in the file. */
    public static synchronized void record(String entry) {
        if (MUTED.get()) {
            return;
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

    /**
     * Append the record of one change to a sheet: the event, then {@code sheet=<id>} and
     * {@code by=<user>}, then the fields (each {@code "key=value"}) in the order given, separated
     * by single spaces. Call it only once the change has gone through, so a refused change writes
     * no line.
     */
    public static void change(String event, String sheet, String user, String... fields) {
        StringBuilder line = new StringBuilder(event)
                .append(" sheet=").append(sheet)
                .append(" by=").append(user);
        for (String field : fields) {
            line.append(' ').append(field);
        }
        String[] acting = ACTING_FOR.get();
        if (acting != null && acting[0].equals(sheet) && acting[1].equals(user) && !FIGURES_ONLY.contains(event)) {
            line.append(" for=").append(acting[2]);
        }
        record(line.toString());
    }

    /** The signed-in user making the request: the front end sends it URI-encoded in X-User. */
    public static String user(Context ctx) {
        String raw = ctx.header("X-User");
        return raw == null ? "" : URLDecoder.decode(raw, StandardCharsets.UTF_8).trim();
    }

    /** Every record the file holds now, in the order written (empty when there is no file). */
    public static synchronized java.util.List<String> lines() {
        try {
            if (!Files.exists(FILE)) {
                return java.util.List.of();
            }
            return Files.readAllLines(FILE, StandardCharsets.UTF_8).stream()
                    .filter(l -> !l.isEmpty())
                    .toList();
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
