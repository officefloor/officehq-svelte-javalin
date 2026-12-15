package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * A sheet's past: a copy of all its rows as they stood at the end of each today (see
 * {@code V41__sheet_snapshot.sql}), so that a figure can be worked out as of an earlier date by the
 * same code that works it out live, run on a connection whose schema is the copy. Call inside
 * {@code synchronized (Audit.class)}.
 */
final class SheetHistory {

    private SheetHistory() {
    }

    /** The sheet's tables, each with the condition (on the unaliased table) for the sheet's rows. */
    private static final String[][] TABLES = {
            {"sheet", "id = ?"},
            {"person", "sheet_id = ?"},
            {"person_grade", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_terms", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_hold", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_retirement", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_snapshot", "sheet_id = ?"},
            {"person_patron", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_watch", "person_id IN (SELECT id FROM PUBLIC.person WHERE sheet_id = ?)"},
            {"person_alias", "sheet_id = ?"},
            {"claim", "sheet_id = ?"},
            {"claim_log", "sheet_id = ?"},
            {"claim_comment", "sheet_id = ?"},
            {"claim_line", "sheet_id = ?"},
            {"claim_share", "sheet_id = ?"},
            {"claim_sequence", "sheet_id = ?"},
            {"rate", "sheet_id = ?"},
            {"rate_version", "sheet_id = ?"},
            {"statement", "sheet_id = ?"},
            {"period", "sheet_id = ?"},
            {"opening_balance", "sheet_id = ?"},
            {"period_person_total", "period_id IN (SELECT id FROM PUBLIC.period WHERE sheet_id = ?)"},
            {"period_pool_cut", "period_id IN (SELECT id FROM PUBLIC.period WHERE sheet_id = ?)"},
            {"sheet_role", "sheet_id = ?"},
            {"sheet_setting", "sheet_id = ?"},
            {"sheet_setting_dated", "sheet_id = ?"},
            {"policy_version", "sheet_id = ?"},
            {"sheet_delegation", "sheet_id = ?"},
            {"holiday", "sheet_id = ?"},
            {"sheet_tag", "sheet_id = ?"},
            {"void_reason", "sheet_id = ?"},
            {"grade_retired", "sheet_id = ?"},
            {"claim_template", "sheet_id = ?"},
            {"pool", "sheet_id = ?"},
            {"pool_member", "sheet_id = ?"},
            {"pool_pool", "sheet_id = ?"},
            {"crew", "sheet_id = ?"},
            {"crew_member", "sheet_id = ?"},
            {"plan", "sheet_id = ?"},
            {"plan_claim", "sheet_id = ?"},
            {"plan_pause", "sheet_id = ?"},
            {"plan_change", "sheet_id = ?"},
    };

    /**
     * Keeps the sheet as it stands now as its state at the end of asOf (the today it is leaving),
     * dropping the copies this one supersedes.
     */
    static void keep(Connection c, String sheet, LocalDate asOf) throws SQLException {
        List<String> superseded = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT schema_name FROM sheet_snapshot WHERE sheet_id = ? AND as_of >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    superseded.add(rs.getString(1));
                }
            }
        }
        try (Statement st = c.createStatement()) {
            for (String schema : superseded) {
                st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM sheet_snapshot WHERE sheet_id = ? AND as_of >= ?")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(asOf));
            ps.executeUpdate();
        }
        long id;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO sheet_snapshot (sheet_id, as_of) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(asOf));
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                id = rs.getLong(1);
            }
        }
        String schema = "SNAP_" + id;
        String literal = "'" + sheet.replace("'", "''") + "'";
        try (Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA " + schema);
            for (String[] t : TABLES) {
                st.execute("CREATE TABLE " + schema + "." + t[0] + " AS SELECT * FROM PUBLIC." + t[0]
                        + " WHERE " + t[1].replace("?", literal));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE sheet_snapshot SET schema_name = ? WHERE id = ?")) {
            ps.setString(1, schema);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }

    /**
     * The schema holding the sheet as it stood at the end of date (the latest-taken copy as of a date
     * on or before it), its today set to date; null when the sheet has no such copy.
     */
    static String asOf(Connection c, String sheet, LocalDate date) throws SQLException {
        String schema = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT schema_name FROM sheet_snapshot WHERE sheet_id = ? AND as_of <= ? "
                        + "AND schema_name IS NOT NULL ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(date));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    schema = rs.getString(1);
                }
            }
        }
        if (schema != null) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + schema + ".sheet SET today = ?")) {
                ps.setDate(1, Date.valueOf(date));
                ps.executeUpdate();
            }
        }
        return schema;
    }

    /** Names the sheet's views apart: each view is a schema of its own, dropped once read. */
    private static final java.util.concurrent.atomic.AtomicLong VIEWS = new java.util.concurrent.atomic.AtomicLong();

    /**
     * A schema of its own holding the sheet as it stood at the end of date, that date standing in for
     * its today: the sheet as it stands when date is on or after its today; otherwise the latest-taken
     * copy as of a date on or before date; otherwise the sheet with nothing on it yet. Drop it with
     * {@link #drop} once read. Null when there is no such sheet.
     */
    static String view(Connection c, String sheet, LocalDate date) throws SQLException {
        LocalDate today;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Date d = rs.getDate(1);
                today = d == null ? LocalDate.now() : d.toLocalDate();
            }
        }
        String source = null;
        if (!date.isBefore(today)) {
            source = "PUBLIC";
        } else {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT schema_name FROM PUBLIC.sheet_snapshot WHERE sheet_id = ? AND as_of <= ? "
                            + "AND schema_name IS NOT NULL ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, sheet);
                ps.setDate(2, Date.valueOf(date));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        source = rs.getString(1);
                    }
                }
            }
        }
        String schema = "ASOF_" + VIEWS.incrementAndGet();
        String literal = "'" + sheet.replace("'", "''") + "'";
        try (Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA " + schema);
            for (String[] t : TABLES) {
                String from = source == null
                        ? "PUBLIC." + t[0] + " WHERE FALSE"
                        : "PUBLIC".equals(source)
                                ? "PUBLIC." + t[0] + " WHERE " + t[1].replace("?", literal)
                                : source + "." + t[0];
                st.execute("CREATE TABLE " + schema + "." + t[0] + " AS SELECT * FROM " + from);
            }
            if (source == null) {
                // nothing had been done on the sheet yet: the sheet itself, before any change to it
                st.execute("INSERT INTO " + schema + ".sheet SELECT * FROM PUBLIC.sheet WHERE id = " + literal);
                st.execute("UPDATE " + schema + ".sheet SET archived = FALSE, last_claim_number = 0, last_settle_batch = NULL");
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + schema + ".sheet SET today = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.executeUpdate();
        }
        return schema;
    }

    /**
     * A schema of its own holding the sheet as it stands now (its current records), the preview date
     * standing in for its today, so that its figures are worked out as if today were that date. Drop
     * it with {@link #drop} once read. Null when there is no such sheet.
     */
    static String preview(Connection c, String sheet, LocalDate date) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM PUBLIC.sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
            }
        }
        String schema = "PREVIEW_" + VIEWS.incrementAndGet();
        String literal = "'" + sheet.replace("'", "''") + "'";
        try (Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA " + schema);
            for (String[] t : TABLES) {
                st.execute("CREATE TABLE " + schema + "." + t[0] + " AS SELECT * FROM PUBLIC." + t[0]
                        + " WHERE " + t[1].replace("?", literal));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + schema + ".sheet SET today = ?")) {
            ps.setDate(1, Date.valueOf(date));
            ps.executeUpdate();
        }
        return schema;
    }

    /** Drops a view made by {@link #view}. */
    static void drop(Connection c, String schema) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }
}
