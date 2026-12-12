package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A sheet's dated settings as the store holds them: for each key (floor, late-pct, terms, terms-A,
 * terms-B, terms-C, grace-A, grace-B, grace-C, clerk-limit, clerk-limit-A, clerk-limit-B, clerk-limit-C, cap, proof-threshold, proof-threshold-A, proof-threshold-B,
 * proof-threshold-C, note-threshold, review-threshold, rounding) the values recorded, each from a from-date. The value in force
 * on a date is the one with the latest from-date on or before it; before every from-date it is the
 * sheet's starting value (floor 1.00, late-pct 0.00, terms 14; none for the others). A value
 * recorded blank (null) is no clerk limit, a grade using the sheet's clerk limit, no cap, no proof threshold, a grade using the sheet's proof threshold, no note threshold, no review threshold, no rounding mode, a grade using the sheet's terms, or a grade with no grace days.
 */
final class DatedSettings {

    static final String FLOOR = "floor";
    static final String LATE_PCT = "late-pct";
    static final String TERMS = "terms";
    /** The prefix of a grade's grace days (grace-A, grace-B, grace-C). */
    static final String GRACE = "grace";
    static final String CLERK_LIMIT = "clerk-limit";
    static final String CAP = "cap";
    static final String PROOF_THRESHOLD = "proof-threshold";
    static final String NOTE_THRESHOLD = "note-threshold";
    static final String REVIEW_THRESHOLD = "review-threshold";
    static final String ROUNDING = "rounding";
    static final String HALF_UP = "half-up";
    static final String HALF_EVEN = "half-even";

    static final BigDecimal START_FLOOR = BigDecimal.ONE.setScale(2);
    static final BigDecimal START_LATE_PCT = BigDecimal.ZERO.setScale(2);
    static final int START_TERMS = 14;

    /** One recorded value: from {@code from} (YYYY-MM-DD); {@code value} null when blank. */
    public record Value(String from, String value) {
    }

    private final Map<String, TreeMap<LocalDate, String>> byKey;

    private DatedSettings(Map<String, TreeMap<LocalDate, String>> byKey) {
        this.byKey = byKey;
    }

    /** The sheet's dated settings as the store (and this transaction) holds them now. */
    static DatedSettings of(Connection c, String sheet) throws SQLException {
        Map<String, TreeMap<LocalDate, String>> byKey = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_key, from_date, setting_value FROM setting_value WHERE sheet_id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byKey.computeIfAbsent(rs.getString(1), k -> new TreeMap<>())
                            .put(rs.getDate(2).toLocalDate(), rs.getString(3));
                }
            }
        }
        return new DatedSettings(byKey);
    }

    /** Records {@code value} (null: blank) for {@code key} from {@code from}, replacing one already recorded from it. */
    static void record(Connection c, String sheet, String key, LocalDate from, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "MERGE INTO setting_value (sheet_id, setting_key, from_date, setting_value) "
                        + "KEY (sheet_id, setting_key, from_date) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, java.sql.Date.valueOf(from));
            ps.setString(4, value);
            ps.executeUpdate();
        }
    }

    /** The policy settings: every change to one of them is the sheet's next policy version. */
    static final java.util.Set<String> POLICY_KEYS = java.util.Set.of(ROUNDING, FLOOR, CAP, TERMS, LATE_PCT, CLERK_LIMIT);

    /**
     * Records the sheet's next policy version when {@code key} is a policy setting: its value from
     * {@code from} (null: counts on every date), set to {@code value} (null: blank).
     */
    static void recordVersion(Connection c, String sheet, String key, LocalDate from, String value) throws SQLException {
        if (!POLICY_KEYS.contains(key)) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO policy_version (sheet_id, setting_key, from_date, setting_value) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setObject(3, from == null ? null : java.sql.Date.valueOf(from), java.sql.Types.DATE);
            ps.setString(4, value);
            ps.executeUpdate();
        }
    }

    /**
     * The from-date (YYYY-MM-DD; null for none) of each of the sheet's policy versions, in the order
     * made: version n is the n-th. Their count is the current version number.
     */
    static List<String> policyVersions(Connection c, String sheet) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_date FROM policy_version WHERE sheet_id = ? ORDER BY id")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Date d = rs.getDate(1);
                    out.add(d == null ? null : d.toLocalDate().toString());
                }
            }
        }
        return out;
    }

    /** The value of {@code key} in force on {@code date}; null when blank or none is recorded on or before it. */
    private String on(String key, LocalDate date) {
        TreeMap<LocalDate, String> values = byKey.get(key);
        if (values == null) {
            return null;
        }
        Map.Entry<LocalDate, String> e = values.floorEntry(date);
        return e == null ? null : e.getValue();
    }

    /** The floor in force on {@code date}: the least a claim dated then can be due. */
    BigDecimal floorOn(LocalDate date) {
        String v = on(FLOOR, date);
        return v == null ? START_FLOOR : new BigDecimal(v).setScale(2);
    }

    /** The late percent in force on {@code date}. */
    BigDecimal latePctOn(LocalDate date) {
        String v = on(LATE_PCT, date);
        return v == null ? START_LATE_PCT : new BigDecimal(v).setScale(2);
    }

    /** The sheet's terms in force on {@code date}. */
    int termsOn(LocalDate date) {
        String v = on(TERMS, date);
        return v == null ? START_TERMS : Integer.parseInt(v);
    }

    /** The grade's own terms in force on {@code date}; null when it uses the sheet's terms then. */
    Integer gradeTermsOn(String grade, LocalDate date) {
        String v = grade == null ? null : on(TERMS + "-" + grade, date);
        return v == null ? null : Integer.valueOf(v);
    }

    /** The terms of {@code grade} in force on {@code date}: its own when it has them then, else the sheet's. */
    int termsOf(String grade, LocalDate date) {
        Integer own = gradeTermsOn(grade, date);
        return own == null ? termsOn(date) : own;
    }

    /** The grade's grace days in force on {@code date}; null when it has none then. */
    Integer graceOn(String grade, LocalDate date) {
        String v = grade == null ? null : on(GRACE + "-" + grade, date);
        return v == null ? null : Integer.valueOf(v);
    }

    /** The clerk limit in force on {@code date}; null for none. */
    BigDecimal clerkLimitOn(LocalDate date) {
        String v = on(CLERK_LIMIT, date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** The grade's own clerk limit in force on {@code date}; null when it has none then. */
    BigDecimal gradeClerkLimitOn(String grade, LocalDate date) {
        String v = grade == null ? null : on(CLERK_LIMIT + "-" + grade, date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The clerk limit in force on {@code date} for a claim whose person has {@code grade}: the grade's
     * own when one is set then, else the sheet's; null for none.
     */
    BigDecimal clerkLimitOf(String grade, LocalDate date) {
        BigDecimal own = gradeClerkLimitOn(grade, date);
        return own == null ? clerkLimitOn(date) : own;
    }

    /** The cap in force on {@code date}; null for none. */
    BigDecimal capOn(LocalDate date) {
        String v = on(CAP, date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * A person's cap: the one in force on the latest of the dates of their claims that count
     * ({@code latest}), or on {@code today} when none counts; null for none.
     */
    BigDecimal capOfLatest(LocalDate latest, LocalDate today) {
        return capOn(latest == null ? today : latest);
    }

    /** The proof threshold in force on {@code date}; null for none. */
    BigDecimal proofThresholdOn(LocalDate date) {
        String v = on(PROOF_THRESHOLD, date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** The grade's own proof threshold in force on {@code date}; null when it has none then. */
    BigDecimal gradeProofThresholdOn(String grade, LocalDate date) {
        String v = grade == null ? null : on(PROOF_THRESHOLD + "-" + grade, date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /**
     * The proof threshold in force on {@code date} for a claim whose person has {@code grade} then: the
     * grade's own when one is set, else the sheet's; null for none.
     */
    BigDecimal proofThresholdOf(String grade, LocalDate date) {
        BigDecimal own = gradeProofThresholdOn(grade, date);
        return own == null ? proofThresholdOn(date) : own;
    }

    /** The note threshold in force on {@code date}; null for none. */
    BigDecimal noteThresholdOn(LocalDate date) {
        String v = on(NOTE_THRESHOLD, date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** The review threshold in force on {@code date}; null for none. */
    BigDecimal reviewThresholdOn(LocalDate date) {
        String v = on(REVIEW_THRESHOLD, date);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** The rounding mode in force on {@code date}; null for none (the policy date decides). */
    java.math.RoundingMode roundingOn(LocalDate date) {
        String v = on(ROUNDING, date);
        if (HALF_UP.equals(v)) {
            return java.math.RoundingMode.HALF_UP;
        }
        if (HALF_EVEN.equals(v)) {
            return java.math.RoundingMode.HALF_EVEN;
        }
        return null;
    }

    /** Every recorded value by key, each key's from oldest to newest. */
    Map<String, List<Value>> history() {
        Map<String, List<Value>> out = new TreeMap<>();
        for (Map.Entry<String, TreeMap<LocalDate, String>> e : byKey.entrySet()) {
            List<Value> list = new ArrayList<>();
            for (Map.Entry<LocalDate, String> v : e.getValue().entrySet()) {
                list.add(new Value(v.getKey().toString(), v.getValue()));
            }
            out.put(e.getKey(), list);
        }
        return out;
    }
}
