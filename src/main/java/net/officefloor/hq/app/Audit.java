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
        record(onBehalf(c, entry));
        c.commit();
    }

    /** Finish a change whose records are several lines (none at all is allowed), in order. */
    public static synchronized void recordAndCommit(Connection c, java.util.List<String> entries) throws SQLException {
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (String entry : entries) {
            lines.add(onBehalf(c, entry));
        }
        for (String line : lines) {
            record(line);
        }
        c.commit();
    }

    /** The lines that only report figures, never marked as made on a steward's behalf. */
    private static final java.util.Set<String> REPORTS = java.util.Set.of("ROLLUP", "TOTALS", "ALERT", "NOTIFY");

    /**
     * A change's line as written: when its user acts as a steward by a delegation in force on the
     * sheet's today, it ends with {@code for=<the delegating steward>} — but for the lines that
     * only report figures.
     */
    private static String onBehalf(Connection c, String entry) throws SQLException {
        if (entry.startsWith(RESOLVED)) {
            return entry.substring(RESOLVED.length());
        }
        String[] parts = entry.split(" ");
        if (parts.length < 3 || REPORTS.contains(parts[0])
                || !parts[1].startsWith("sheet=") || !parts[2].startsWith("by=")) {
            return entry;
        }
        String delegator = DelegationController.delegator(c, parts[1].substring("sheet=".length()),
                parts[2].substring("by=".length()));
        return delegator == null ? entry : entry + " for=" + delegator;
    }

    /** Marks a line whose {@code for=} was already settled by {@link #onBehalfNow}. */
    private static final String RESOLVED = "\u0001";

    /**
     * A change's line marked as made on a steward's behalf by the delegation in force on the sheet's
     * today as it is now, for a line made before the change moves the sheet's today (a snapshot of
     * the day being left). Pass it to {@link #recordAndCommit} like any line.
     */
    public static String onBehalfNow(Connection c, String entry) throws SQLException {
        return RESOLVED + onBehalf(c, entry);
    }

    /**
     * The lines the file holds now for a sheet (its second field is {@code sheet=<id>}), exactly
     * as written, in file order. Reads under the audit lock so no half-written line is seen.
     */
    public static synchronized java.util.List<String> lines(String sheet) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (!Files.exists(FILE)) {
            return out;
        }
        try {
            for (String line : Files.readAllLines(FILE, StandardCharsets.UTF_8)) {
                String[] parts = line.split(" ", 3);
                if (parts.length >= 2 && parts[1].equals("sheet=" + sheet)) {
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
