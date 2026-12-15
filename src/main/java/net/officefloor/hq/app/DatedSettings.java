package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A sheet's dated settings: the floor, the late percent, the terms (the sheet's and each grade's), the
 * clerk limit and the cap, each recorded from a from-date. The value in force on a date is the one whose
 * from-date is the latest on or before it; before every from-date, the sheet's starting value (its own
 * columns, and {@code grade_terms}). A blank recorded value means none.
 */
final class DatedSettings {

    private final LocalDate today;
    private final Map<String, String> start;
    private final Map<String, TreeMap<LocalDate, String>> recorded;
    /** The policy versions, in the order made: each one's from-date (null: none, it counts always). */
    private final List<LocalDate> versions;
    /** The policy versions, in the order made: each one's from-date, key and value. */
    private final List<Version> versionLines;

    /** A policy version as the screen shows it: its from-date (null: none), the setting changed and its value. */
    record Version(String from, String key, String value) {
    }

    /** The policy settings: every change to one of them is a new policy version. */
    static final java.util.Set<String> POLICY_KEYS = java.util.Set.of(SettingsController.ROUNDING, SettingsController.FLOOR,
            SettingsController.CAP, SettingsController.TERMS, SettingsController.LATE_PCT, SettingsController.CLERK_LIMIT);

    private DatedSettings(LocalDate today, Map<String, String> start, Map<String, TreeMap<LocalDate, String>> recorded, List<Version> versions) {
        this.today = today;
        this.start = start;
        this.recorded = recorded;
        this.versionLines = versions;
        this.versions = new ArrayList<>();
        for (Version v : versions) {
            this.versions.add(v.from() == null ? null : LocalDate.parse(v.from()));
        }
    }

    /** The from-dates of the policy versions (from the setting log) made while the sheet's today was on or before {@code day} (null: every one), in the order made. */
    private static List<Version> versions(Connection c, String sheet, LocalDate day) throws SQLException {
        List<Version> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting FROM setting_log WHERE sheet_id = ?" + (day == null ? "" : " AND made_on <= ?") + " ORDER BY id")) {
            ps.setString(1, sheet);
            if (day != null) {
                ps.setDate(2, Date.valueOf(day));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (POLICY_KEYS.contains(rs.getString(1))) {
                        list.add(new Version(rs.getDate(2) == null ? null : rs.getDate(2).toLocalDate().toString(),
                                rs.getString(1), rs.getString(3)));
                    }
                }
            }
        }
        return list;
    }

    /** The current policy version: how many versions have been made. */
    int policyVersion() {
        return versions.size();
    }

    /** The policy version in force on {@code date}: the number of versions whose from-date is on or before it (one with none counts always). */
    int policyVersionOn(LocalDate date) {
        int n = 0;
        for (LocalDate from : versions) {
            if (from == null || (date != null && !from.isAfter(date))) {
                n++;
            }
        }
        return n;
    }

    /** The policy versions' from-dates (null: none), in the order made, as text for the screen. */
    List<String> policyVersions() {
        List<String> list = new ArrayList<>();
        for (LocalDate d : versions) {
            list.add(d == null ? null : d.toString());
        }
        return list;
    }

    /** The policy versions, in the order made (the first is version 1). */
    List<Version> policyVersionLines() {
        return versionLines;
    }

    /** The sheet's dated settings as stored now. */
    static DatedSettings of(Connection c, String sheet) throws SQLException {
        LocalDate today = null;
        Map<String, String> start = new HashMap<>();
        start.put(SettingsController.FLOOR, "1.00");
        start.put(SettingsController.LATE_PCT, "0.00");
        start.put(SettingsController.TERMS, "14");
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT today, due_floor, late_pct, terms, due_cap, clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    today = rs.getDate(1) == null ? null : rs.getDate(1).toLocalDate();
                    start.put(SettingsController.FLOOR, text(rs.getBigDecimal(2)));
                    start.put(SettingsController.LATE_PCT, text(rs.getBigDecimal(3)));
                    start.put(SettingsController.TERMS, String.valueOf(rs.getInt(4)));
                    start.put(SettingsController.CAP, text(rs.getBigDecimal(5)));
                    start.put(SettingsController.CLERK_LIMIT, text(rs.getBigDecimal(6)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT grade, days FROM grade_terms WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    start.put(SettingsController.TERMS_PREFIX + rs.getString(1), String.valueOf(rs.getInt(2)));
                }
            }
        }
        Map<String, TreeMap<LocalDate, String>> recorded = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting FROM setting_value WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    recorded.computeIfAbsent(rs.getString(1), k -> new TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getString(3));
                }
            }
        }
        return new DatedSettings(today, start, recorded, versions(c, sheet, null));
    }

    /**
     * The sheet's dated settings as they stood at the end of {@code day}: only the values saved while the
     * sheet's today was on or before it count (the latest saved for a key and from-date), and {@code day}
     * stands in for the sheet's today.
     */
    static DatedSettings asOf(Connection c, String sheet, LocalDate day) throws SQLException {
        DatedSettings now = of(c, sheet);
        Map<String, TreeMap<LocalDate, String>> recorded = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting FROM setting_log WHERE sheet_id = ? AND made_on <= ? ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(day));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    recorded.computeIfAbsent(rs.getString(1), k -> new TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getString(3));
                }
            }
        }
        return new DatedSettings(day, now.start, recorded, versions(c, sheet, day));
    }

    /** Record {@code value} (blank for none) for {@code key} from {@code from}, replacing a value already recorded from that date. */
    static void record(Connection c, String sheet, String key, LocalDate from, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO setting_value (sheet_id, setting_key, from_date, setting) KEY (sheet_id, setting_key, from_date)"
                        + " VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, Date.valueOf(from));
            ps.setString(4, value == null ? "" : value);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO setting_log (sheet_id, setting_key, from_date, setting, made_on)"
                        + " VALUES (?, ?, ?, ?, (SELECT s.today FROM sheet s WHERE s.id = ?))")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, Date.valueOf(from));
            ps.setString(4, value == null ? "" : value);
            ps.setString(5, sheet);
            ps.executeUpdate();
        }
    }

    /** A value of a setting from a date; {@code from} is null for the starting value (before every from-date). */
    record Entry(String from, String value) {
    }

    /** A money setting's values as the screen gets them: its starting value, then each recorded value by from-date (two decimals). */
    List<Entry> series(String key, String fallback) {
        List<Entry> list = new ArrayList<>();
        String first = start.get(key);
        list.add(new Entry(null, first == null || first.isEmpty() ? fallback : first));
        for (Map.Entry<LocalDate, String> e : recorded.getOrDefault(key, new TreeMap<>()).entrySet()) {
            list.add(new Entry(e.getKey().toString(), e.getValue().isEmpty() ? fallback : e.getValue()));
        }
        return list;
    }

    LocalDate today() {
        return today;
    }

    /** The value of {@code key} in force on {@code date} (the starting value when none is recorded on or before it); null for none. */
    String on(String key, LocalDate date) {
        TreeMap<LocalDate, String> dated = recorded.get(key);
        String v = start.get(key);
        if (dated != null && date != null) {
            Map.Entry<LocalDate, String> e = dated.floorEntry(date);
            if (e != null) {
                v = e.getValue();
            }
        }
        return v == null || v.isEmpty() ? null : v;
    }

    BigDecimal floorOn(LocalDate date) {
        String v = on(SettingsController.FLOOR, date);
        return v == null ? new BigDecimal("1.00") : new BigDecimal(v);
    }

    BigDecimal latePctOn(LocalDate date) {
        String v = on(SettingsController.LATE_PCT, date);
        return v == null ? BigDecimal.ZERO.setScale(2) : new BigDecimal(v);
    }

    int termsOn(LocalDate date) {
        String v = on(SettingsController.TERMS, date);
        return v == null ? 14 : Integer.parseInt(v);
    }

    /** The terms of {@code grade} on {@code date}: its own terms in force then, else the sheet's. */
    int termsOf(String grade, LocalDate date) {
        String v = grade == null ? null : on(SettingsController.TERMS_PREFIX + grade, date);
        return v == null ? termsOn(date) : Integer.parseInt(v);
    }

    /** A grade's own terms in force on {@code date}; null when it uses the sheet's terms. */
    String gradeTermsOn(String grade, LocalDate date) {
        return on(SettingsController.TERMS_PREFIX + grade, date);
    }

    /** The grace days of {@code grade} in force on {@code date} (a claim's date); null for none. */
    Integer graceOf(String grade, LocalDate date) {
        String v = grade == null ? null : on(SettingsController.GRACE_PREFIX + grade, date);
        return v == null ? null : Integer.valueOf(v);
    }

    /**
     * The date a claim's overdue and late charge count from: its due-by plus the grace days of its person's grade
     * in force on its date ({@code grade}, the grade in force on {@code date}), in force on that date; the due-by when none.
     */
    LocalDate gracedDueBy(String grade, LocalDate date, LocalDate dueBy) {
        Integer grace = graceOf(grade, date);
        return grace == null ? dueBy : dueBy.plusDays(grace);
    }

    /** The cap in force on the sheet's today; null for none. */
    BigDecimal capToday() {
        return capOn(today);
    }

    /** The cap in force on {@code date}; null for none. */
    BigDecimal capOn(LocalDate date) {
        String v = on(SettingsController.CAP, date);
        return v == null ? null : new BigDecimal(v);
    }

    /** The clerk limit in force on the sheet's today; null for none. */
    BigDecimal clerkLimitToday() {
        return clerkLimitOn(today);
    }

    /** The clerk limit in force on {@code date}; null for none. */
    BigDecimal clerkLimitOn(LocalDate date) {
        String v = on(SettingsController.CLERK_LIMIT, date);
        return v == null ? null : new BigDecimal(v);
    }

    /**
     * The clerk limit in force on {@code date} (a claim's date) for a claim whose person's grade is {@code grade}: the
     * grade's own limit in force then when one is set, else the sheet's; null for none.
     */
    BigDecimal clerkLimitOf(String grade, LocalDate date) {
        String v = grade == null ? null : on(SettingsController.CLERK_LIMIT_PREFIX + grade, date);
        return v == null || v.isEmpty() ? clerkLimitOn(date) : new BigDecimal(v);
    }

    /** The proof threshold in force on {@code date} (a claim's date); null for none. */
    BigDecimal proofThresholdOn(LocalDate date) {
        String v = on(SettingsController.PROOF_THRESHOLD, date);
        return v == null ? null : new BigDecimal(v);
    }

    /**
     * The proof threshold in force for a claim dated {@code date} whose person's grade on that date is {@code grade}:
     * the grade's own threshold in force on that date when one is set, else the sheet's; null for none.
     */
    BigDecimal proofThresholdOf(String grade, LocalDate date) {
        String v = grade == null ? null : on(SettingsController.PROOF_THRESHOLD_PREFIX + grade, date);
        return v == null || v.isEmpty() ? proofThresholdOn(date) : new BigDecimal(v);
    }

    /** The proof threshold in force on the sheet's today; null for none. */
    BigDecimal proofThresholdToday() {
        return proofThresholdOn(today);
    }

    /** The note threshold in force on {@code date} (a claim's date); null for none. */
    BigDecimal noteThresholdOn(LocalDate date) {
        String v = on(SettingsController.NOTE_THRESHOLD, date);
        return v == null ? null : new BigDecimal(v);
    }

    /** The review threshold in force on {@code date} (a claim's date); null for none. */
    BigDecimal reviewThresholdOn(LocalDate date) {
        String v = on(SettingsController.REVIEW_THRESHOLD, date);
        return v == null ? null : new BigDecimal(v);
    }

    private static String text(BigDecimal d) {
        return d == null ? "" : d.setScale(2).toPlainString();
    }
}
