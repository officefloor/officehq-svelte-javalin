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

    /** Lines that only report figures: they never carry the {@code for=} of a delegation. */
    private static final java.util.Set<String> FIGURES = java.util.Set.of("ROLLUP", "TOTALS", "ALERT");

    /** Who the request's user acts for on a sheet, under a delegation of the steward role. */
    private record Acting(String sheet, String user, String forUser) {
    }

    private static final ThreadLocal<Acting> ACTING = new ThreadLocal<>();

    /**
     * Records, for the current request, that {@code user} acts on {@code sheet} for the steward
     * {@code forUser} who delegated the role ({@code null}: on their own account). Each change line
     * that user writes on the sheet then ends with {@code for=<forUser>}.
     */
    static void actingFor(String sheet, String user, String forUser) {
        if (forUser == null) {
            ACTING.remove();
        } else {
            ACTING.set(new Acting(sheet, user, forUser));
        }
    }

    /** Ends the current request's delegation context. */
    static void endActing() {
        ACTING.remove();
    }

    /** While set, this thread's records are held here instead of written (see {@link #held}). */
    private static final ThreadLocal<java.util.List<String>> HELD = new ThreadLocal<>();

    /** Work whose audit records are held until it is done. */
    @FunctionalInterface
    public interface HeldWork<T> {
        T run() throws java.sql.SQLException;
    }

    /**
     * Runs {@code work} holding back every record it makes: they are written, in order, only once
     * it returns normally; if it throws (a refusal), they are dropped and nothing is written.
     */
    public static <T> T held(HeldWork<T> work) throws java.sql.SQLException {
        java.util.List<String> outer = HELD.get();
        java.util.List<String> lines = new java.util.ArrayList<>();
        HELD.set(lines);
        T result;
        try {
            result = work.run();
        } finally {
            if (outer == null) {
                HELD.remove();
            } else {
                HELD.set(outer);
            }
        }
        for (String line : lines) {
            record(line);
        }
        return result;
    }

    /** Append one audit record. Tests assert the exact line(s) in the file. */
    public static void record(String entry) {
        java.util.List<String> held = HELD.get();
        if (held != null) {
            held.add(entry);
            return;
        }
        write(entry);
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

    /**
     * Append one record of a change to a sheet: {@code <event> sheet=<sheet> by=<user>} followed by
     * the fields ({@code key=value}), all separated by single spaces.
     */
    public static void change(String event, String sheet, String by, String... fields) {
        StringBuilder line = new StringBuilder(event).append(" sheet=").append(sheet).append(" by=").append(by);
        for (String field : fields) {
            line.append(' ').append(field);
        }
        Acting acting = ACTING.get();
        if (acting != null && !FIGURES.contains(event) && acting.sheet().equals(sheet) && acting.user().equals(by)) {
            line.append(" for=").append(acting.forUser());
        }
        record(line.toString());
    }

    /**
     * The records the file holds for {@code sheet} (those carrying {@code sheet=<sheet>}), exactly as
     * written, in file order. Reads the file itself: the viewer keeps no copy of its own.
     */
    public static synchronized java.util.List<String> linesOf(String sheet) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (!Files.exists(FILE)) {
            return out;
        }
        String mark = " sheet=" + sheet + " ";
        try {
            for (String line : Files.readAllLines(FILE, StandardCharsets.UTF_8)) {
                if ((line + " ").contains(mark)) {
                    out.add(line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
