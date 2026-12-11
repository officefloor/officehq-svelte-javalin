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

    /** Remove the audit file. */
    public static synchronized void clear() {
        try {
            Files.deleteIfExists(FILE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
