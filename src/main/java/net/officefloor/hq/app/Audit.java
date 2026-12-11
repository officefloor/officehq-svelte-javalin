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

    /** Remove the audit file. */
    public static synchronized void clear() {
        try {
            Files.deleteIfExists(FILE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
