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

    /** Append one audit record. Tests assert the exact line(s) in the file. */
    public static synchronized void record(String entry) {
        entry = onBehalf(entry);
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
     * Commits the connection's transaction and appends its record, under the same lock, so the
     * lines follow the order the changes reach the store. A change refused before this point
     * (validation, conflict, not found) is rolled back by the caller and writes no line.
     */
    public static synchronized void commit(java.sql.Connection c, String entry) throws java.sql.SQLException {
        c.commit();
        record(entry);
    }

    /**
     * Commits a change and appends its records in order, under the same lock, with no figures
     * worked out here: the caller gives every line.
     */
    public static synchronized void commit(java.sql.Connection c, java.util.List<String> entries)
            throws java.sql.SQLException {
        c.commit();
        for (String entry : entries) {
            record(entry);
        }
    }

    /**
     * Commits a change and appends its record (none when {@code entry} is null), followed by the
     * ROLLUP and TOTALS lines for the figures it moved from {@code before}, the snapshot taken
     * before the change wrote anything.
     */
    public static synchronized void commit(java.sql.Connection c, String sheet, String user,
            Rollup.Snapshot before, String entry) throws java.sql.SQLException {
        Rollup.Snapshot after = Rollup.take(c, sheet);
        c.commit();
        if (entry != null) {
            record(entry);
        }
        for (String line : Rollup.lines(sheet, user, before, after)) {
            record(line);
        }
    }

    /**
     * Commits a change and appends its records in order, followed by the ROLLUP and TOTALS lines for
     * the figures it moved from {@code before}.
     */
    public static synchronized void commit(java.sql.Connection c, String sheet, String user,
            Rollup.Snapshot before, java.util.List<String> entries) throws java.sql.SQLException {
        Rollup.Snapshot after = Rollup.take(c, sheet);
        c.commit();
        for (String entry : entries) {
            record(entry);
        }
        for (String line : Rollup.lines(sheet, user, before, after)) {
            record(line);
        }
    }

    /**
     * Commits a change that writes to two sheets in one transaction and appends, for each sheet in
     * turn, its record followed by the ROLLUP and TOTALS lines for the figures it moved there.
     */
    public static synchronized void commitTwo(java.sql.Connection c, String user,
            String sheet, Rollup.Snapshot before, String entry,
            String other, Rollup.Snapshot otherBefore, String otherEntry) throws java.sql.SQLException {
        commitTwo(c, user, sheet, before, entry, other, otherBefore, java.util.List.of(otherEntry));
    }

    /** As the other commitTwo, the other sheet writing several records (in order) before its figures. */
    public static synchronized void commitTwo(java.sql.Connection c, String user,
            String sheet, Rollup.Snapshot before, String entry,
            String other, Rollup.Snapshot otherBefore, java.util.List<String> otherEntries)
            throws java.sql.SQLException {
        Rollup.Snapshot after = Rollup.take(c, sheet);
        Rollup.Snapshot otherAfter = Rollup.take(c, other);
        c.commit();
        record(entry);
        for (String line : Rollup.lines(sheet, user, before, after)) {
            record(line);
        }
        for (String otherEntry : otherEntries) {
            record(otherEntry);
        }
        for (String line : Rollup.lines(other, user, otherBefore, otherAfter)) {
            record(line);
        }
    }

    /**
     * Commits a change made of several steps in one transaction and appends, for each step in
     * order, its record followed by the ROLLUP and TOTALS lines for the figures that step moved.
     * {@code before} holds the snapshot taken before each step wrote anything; the figures after
     * the last step are taken here.
     */
    public static synchronized void commitSteps(java.sql.Connection c, String sheet, String user,
            java.util.List<Rollup.Snapshot> before, java.util.List<String> entries) throws java.sql.SQLException {
        Rollup.Snapshot after = Rollup.take(c, sheet);
        c.commit();
        for (int i = 0; i < entries.size(); i++) {
            Rollup.Snapshot next = i + 1 < before.size() ? before.get(i + 1) : after;
            record(entries.get(i));
            for (String line : Rollup.lines(sheet, user, before.get(i), next)) {
                record(line);
            }
        }
    }

    /**
     * As {@link #commitGroups}, then the ROLLUP and TOTALS lines for the figures the whole change
     * moved from {@code whole}, the snapshot taken before its first step wrote anything.
     */
    public static synchronized void commitGroupsThenWhole(java.sql.Connection c, String sheet, String user,
            Rollup.Snapshot whole, java.util.List<Rollup.Snapshot> before,
            java.util.List<java.util.List<String>> entries) throws java.sql.SQLException {
        Rollup.Snapshot after = Rollup.take(c, sheet);
        commitGroups(c, sheet, user, before, entries);
        for (String line : Rollup.lines(sheet, user, whole, after)) {
            record(line);
        }
    }

    /**
     * As {@link #commitSteps}, each step writing several records (in order) before its figures.
     */
    public static synchronized void commitGroups(java.sql.Connection c, String sheet, String user,
            java.util.List<Rollup.Snapshot> before, java.util.List<java.util.List<String>> entries)
            throws java.sql.SQLException {
        Rollup.Snapshot after = Rollup.take(c, sheet);
        c.commit();
        for (int i = 0; i < entries.size(); i++) {
            Rollup.Snapshot next = i + 1 < before.size() ? before.get(i + 1) : after;
            for (String entry : entries.get(i)) {
                record(entry);
            }
            for (String line : Rollup.lines(sheet, user, before.get(i), next)) {
                record(line);
            }
        }
    }

    /**
     * One record: the event, then sheet=&lt;id&gt; and by=&lt;user&gt;, then each field as
     * key=value, separated by single spaces. Fields come as alternating key, value pairs.
     */
    public static String line(String event, String sheet, String user, String... fields) {
        StringBuilder sb = new StringBuilder(event).append(" sheet=").append(sheet).append(" by=").append(user);
        for (int i = 0; i + 1 < fields.length; i += 2) {
            sb.append(' ').append(fields[i]).append('=').append(fields[i + 1]);
        }
        return sb.toString();
    }

    /** The lines that only report figures: they never carry for=. */
    private static final java.util.Set<String> FIGURES = java.util.Set.of("ROLLUP", "TOTALS", "ALERT", "SNAPSHOT", "SCORE");

    /**
     * A change's line made by a user acting as a steward by delegation (one covering the sheet's
     * today as the store holds it now) ends with for=&lt;the steward who delegated&gt;; a line that
     * only reports figures does not.
     */
    private static String onBehalf(String entry) {
        String[] parts = entry.split(" ", 4);
        if (parts.length < 3 || FIGURES.contains(parts[0])
                || !parts[1].startsWith("sheet=") || !parts[2].startsWith("by=")) {
            return entry;
        }
        String sheet = parts[1].substring("sheet=".length());
        String user = parts[2].substring("by=".length());
        try (java.sql.Connection c = Database.dataSource().getConnection()) {
            String delegator = SettingsController.delegator(c, sheet, user);
            return delegator == null ? entry : entry + " for=" + delegator;
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every record the file holds now, in file order (none when there is no file yet). */
    public static synchronized java.util.List<String> read() {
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
