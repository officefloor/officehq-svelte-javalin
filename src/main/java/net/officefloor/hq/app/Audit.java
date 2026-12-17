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

    /** Append one audit record. Tests assert the exact line(s) in the file. */
    public static synchronized void record(String entry) {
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
     * The record for a change to a sheet: the event, then {@code sheet=<id>} and
     * {@code by=<user>}, then each field as given (already {@code key=value}), separated by
     * single spaces.
     */
    public static String change(String event, String sheet, String user, String... fields) {
        StringBuilder line = new StringBuilder(event).append(" sheet=").append(sheet).append(" by=").append(user);
        for (String field : fields) {
            line.append(' ').append(field);
        }
        return line.toString();
    }

    /**
     * Finish a change: append its record, then commit the connection's transaction. Done as the
     * last step of a change, after every rule has passed, so a refused change writes no record;
     * if the record cannot be written nothing is committed. Holding the audit lock across the
     * commit keeps the records in the order the changes happen.
     */
    public static synchronized void recordAndCommit(Connection c, String entry) throws SQLException {
        record(entry);
        c.commit();
    }

    /** Finish a change whose records are several lines (none at all is allowed), in order. */
    public static synchronized void recordAndCommit(Connection c, java.util.List<String> entries) throws SQLException {
        for (String entry : entries) {
            record(entry);
        }
        c.commit();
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
