package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The history of the changes that feed a claim's figures, each kept with the sheet's today it was
 * made on (and, for a value later replaced, the sheet's today it was replaced on), so the figures
 * can be worked out as they stood at the end of a day: every change made while the sheet's today
 * was on or before that day counts, every later one does not. Only a statement taken as of a date
 * reads it; the live tables serve everything else.
 */
final class History {

    private History() {
    }

    /** "Stood as of a day": made on or before it and not replaced on or before it. */
    private static final String STOOD = " AND made_on <= ? AND (gone_on IS NULL OR gone_on > ?)";

    // ---- recording ----------------------------------------------------------------------------

    /** A rate set for a grade and from-date (null: from the start), replacing the one standing for them. */
    static void rate(Connection c, String sheet, String grade, BigDecimal rate, Date from, Date to, Long savedSeq)
            throws SQLException {
        Date today = Date.valueOf(SheetController.today(c, sheet));
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE rate_history SET gone_on = ? WHERE sheet_id = ? AND grade = ?"
                        + " AND from_date IS NOT DISTINCT FROM ? AND gone_on IS NULL")) {
            ps.setDate(1, today);
            ps.setString(2, sheet);
            ps.setString(3, grade);
            ps.setDate(4, from);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO rate_history (sheet_id, grade, rate, from_date, to_date, made_on, saved_seq)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setBigDecimal(3, rate);
            ps.setDate(4, from);
            ps.setDate(5, to);
            ps.setDate(6, today);
            ps.setObject(7, savedSeq);
            ps.executeUpdate();
        }
    }

    /** A rate for a grade and from-date (null: from the start) withdrawn with no version before it: it stands no more. */
    static void rateGone(Connection c, String sheet, String grade, Date from) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE rate_history SET gone_on = ? WHERE sheet_id = ? AND grade = ?"
                        + " AND from_date IS NOT DISTINCT FROM ? AND gone_on IS NULL")) {
            ps.setDate(1, Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(2, sheet);
            ps.setString(3, grade);
            ps.setDate(4, from);
            ps.executeUpdate();
        }
    }

    /** A dated setting's value (null: blank) from a date, replacing the one standing for it. */
    static void setting(Connection c, String sheet, String key, LocalDate from, String value) throws SQLException {
        Date today = Date.valueOf(SheetController.today(c, sheet));
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE setting_history SET gone_on = ? WHERE sheet_id = ? AND setting_key = ?"
                        + " AND from_date = ? AND gone_on IS NULL")) {
            ps.setDate(1, today);
            ps.setString(2, sheet);
            ps.setString(3, key);
            ps.setDate(4, Date.valueOf(from));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO setting_history (sheet_id, setting_key, from_date, setting, made_on) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, Date.valueOf(from));
            ps.setString(4, value);
            ps.setDate(5, today);
            ps.executeUpdate();
        }
    }

    /** A person's grade from a date (null: from the start), replacing the one standing for it. */
    static void grade(Connection c, String sheet, long personId, String grade, LocalDate from) throws SQLException {
        Date today = Date.valueOf(SheetController.today(c, sheet));
        Date f = from == null ? null : Date.valueOf(from);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE grade_history SET gone_on = ? WHERE sheet_id = ? AND person_id = ?"
                        + " AND from_date IS NOT DISTINCT FROM ? AND gone_on IS NULL")) {
            ps.setDate(1, today);
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.setDate(4, f);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO grade_history (sheet_id, person_id, grade, from_date, made_on) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setString(3, grade);
            ps.setDate(4, f);
            ps.setDate(5, today);
            ps.executeUpdate();
        }
    }

    /** A person's retirement date set now (null: unretired now). */
    static void retire(Connection c, String sheet, long personId, LocalDate from) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO retire_history (sheet_id, person_id, retired_from, made_on) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, from == null ? null : Date.valueOf(from));
            ps.setDate(4, Date.valueOf(SheetController.today(c, sheet)));
            ps.executeUpdate();
        }
    }

    /** A claim's statement binding as it is set now (unbound: stated false, figure null). */
    static void bind(Connection c, String sheet, long claimId, boolean stated, BigDecimal statedDue)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_bind (sheet_id, claim_id, stated, stated_due, made_on) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setBoolean(3, stated);
            ps.setBigDecimal(4, stated ? statedDue : null);
            ps.setDate(5, Date.valueOf(SheetController.today(c, sheet)));
            ps.executeUpdate();
        }
    }

    /** Every claim of a person unbound now. */
    static void unbindAll(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO claim_bind (sheet_id, claim_id, stated, stated_due, made_on)"
                        + " SELECT sheet_id, id, FALSE, NULL, ? FROM claim WHERE sheet_id = ? AND person_id = ?")) {
            ps.setDate(1, Date.valueOf(SheetController.today(c, sheet)));
            ps.setString(2, sheet);
            ps.setLong(3, personId);
            ps.executeUpdate();
        }
    }

    // ---- reading as of a day ------------------------------------------------------------------

    /** The rate for a grade in force on a date, as the rates stood at the end of a day; null: none. */
    static BigDecimal rateOn(Connection c, String sheet, String grade, LocalDate date, LocalDate asOf)
            throws SQLException {
        return rateFor(c, sheet, grade, date, asOf, null);
    }

    /**
     * {@link #rateOn} as it applies to a claim with a seq (null: the rate in force): a forward-only rate
     * saved after the claim was added is passed over (see {@link RateController#rateFor}).
     */
    static BigDecimal rateFor(Connection c, String sheet, String grade, LocalDate date, LocalDate asOf, Long claimSeq)
            throws SQLException {
        BigDecimal own = ownRateOn(c, "rate_history", sheet, grade, date, asOf, claimSeq);
        if (own != null) {
            return own;
        }
        return inheritedRateOn(c, sheet, grade, date, asOf, claimSeq);
    }

    /**
     * The rate for a grade in force on a date taken from the sheet's ancestors (the parent's, else its
     * parent's, up to three levels up), as their rates stood at the end of a day; null: none.
     */
    static BigDecimal inheritedRateOn(Connection c, String sheet, String grade, LocalDate date, LocalDate asOf,
            Long claimSeq) throws SQLException {
        for (String ancestor : SheetController.rateSources(c, sheet)) {
            BigDecimal inherited = ownRateOn(c, "PUBLIC.rate_history", ancestor, grade, date, asOf, claimSeq);
            if (inherited != null) {
                return inherited;
            }
        }
        return null;
    }

    /** Every rate of a sheet standing at the end of a day, read from the live history, by grade and from-date. */
    static List<RateController.Rate> ratesStood(Connection c, String sheet, LocalDate asOf) throws SQLException {
        List<RateController.Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, rate, from_date, to_date, saved_seq, id FROM PUBLIC.rate_history WHERE sheet_id = ?"
                        + STOOD + " ORDER BY grade, from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            ps.setDate(2, Date.valueOf(asOf));
            ps.setDate(3, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(3);
                    Long seq = rs.getObject(5) == null ? null : rs.getLong(5);
                    out.add(new RateController.Rate(rs.getString(1), rs.getBigDecimal(2).setScale(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString(), text(rs.getDate(4)), null, seq,
                            seq == null ? List.of() : olderStood(c, sheet, rs.getString(1), from, rs.getLong(6), asOf)));
                }
            }
        }
        return out;
    }

    /** The versions a forward-only rate replaced, made on or before a day: newest first, through the first that applies to all. */
    private static List<RateController.Rate> olderStood(Connection c, String sheet, String grade, Date from, long id,
            LocalDate asOf) throws SQLException {
        List<RateController.Rate> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT rate, to_date, saved_seq FROM PUBLIC.rate_history WHERE sheet_id = ? AND grade = ?"
                        + " AND from_date IS NOT DISTINCT FROM ? AND id < ? AND made_on <= ? ORDER BY id DESC")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, from);
            ps.setLong(4, id);
            ps.setDate(5, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Long seq = rs.getObject(3) == null ? null : rs.getLong(3);
                    out.add(new RateController.Rate(grade, rs.getBigDecimal(1).setScale(2).toPlainString(),
                            from == null ? null : from.toLocalDate().toString(), text(rs.getDate(2)), null, seq,
                            List.of()));
                    if (seq == null) {
                        break;
                    }
                }
            }
        }
        return out;
    }

    private static String text(Date date) {
        return date == null ? null : date.toLocalDate().toString();
    }

    private static BigDecimal ownRateOn(Connection c, String table, String sheet, String grade, LocalDate date,
            LocalDate asOf, Long claimSeq) throws SQLException {
        if (claimSeq != null) {
            // every version made by then, latest from-date first and newest first within it: the first that applies wins
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT rate, to_date, saved_seq FROM " + table + " WHERE sheet_id = ? AND grade = ?"
                            + " AND (from_date IS NULL OR from_date <= ?) AND made_on <= ?"
                            + " ORDER BY from_date DESC NULLS LAST, id DESC")) {
                ps.setString(1, sheet);
                ps.setString(2, grade);
                ps.setDate(3, Date.valueOf(date));
                ps.setDate(4, Date.valueOf(asOf));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Long savedSeq = rs.getObject(3) == null ? null : rs.getLong(3);
                        if (!RateController.appliesTo(savedSeq, claimSeq)) {
                            continue;
                        }
                        Date to = rs.getDate(2);
                        return to != null && to.toLocalDate().isBefore(date) ? null : rs.getBigDecimal(1);
                    }
                    return null;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT rate, to_date FROM " + table + " WHERE sheet_id = ? AND grade = ?"
                        + " AND (from_date IS NULL OR from_date <= ?)" + STOOD
                        + " ORDER BY from_date DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, grade);
            ps.setDate(3, Date.valueOf(date));
            ps.setDate(4, Date.valueOf(asOf));
            ps.setDate(5, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Date to = rs.getDate(2);
                return to != null && to.toLocalDate().isBefore(date) ? null : rs.getBigDecimal(1);
            }
        }
    }

    /**
     * A dated setting's value in force on a date, as the settings stood at the end of a day: present
     * with null for a blank; null when none was recorded on or before the date.
     */
    static Optional<String> settingOn(Connection c, String sheet, String key, LocalDate date, LocalDate asOf)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting FROM setting_history WHERE sheet_id = ? AND setting_key = ? AND from_date <= ?"
                        + STOOD + " ORDER BY from_date DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            ps.setDate(3, Date.valueOf(date));
            ps.setDate(4, Date.valueOf(asOf));
            ps.setDate(5, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : null;
            }
        }
    }

    /** A money setting in force on a date as it stood at the end of a day, else its starting value. */
    static BigDecimal moneyOn(Connection c, String sheet, String key, LocalDate date, LocalDate asOf,
            BigDecimal start) throws SQLException {
        Optional<String> v = settingOn(c, sheet, key, date, asOf);
        return v == null || v.isEmpty() ? start : new BigDecimal(v.get()).setScale(2);
    }

    /** A person's grades as they stood at the end of a day, earliest first. */
    static List<PersonGrades.GradeFrom> grades(Connection c, String sheet, long personId, LocalDate asOf)
            throws SQLException {
        List<PersonGrades.GradeFrom> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT grade, from_date FROM grade_history WHERE sheet_id = ? AND person_id = ?" + STOOD
                        + " ORDER BY from_date NULLS FIRST")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(asOf));
            ps.setDate(4, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date from = rs.getDate(2);
                    out.add(new PersonGrades.GradeFrom(rs.getString(1),
                            from == null ? null : from.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** A person's holds made on or before a day, in the order they were made. */
    static List<PersonHolds.Hold> holds(Connection c, String sheet, long personId, LocalDate asOf)
            throws SQLException {
        List<PersonHolds.Hold> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, from_date, to_date FROM person_hold WHERE sheet_id = ? AND person_id = ?"
                        + " AND (made_on IS NULL OR made_on <= ?) ORDER BY id")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Date to = rs.getDate(3);
                    out.add(new PersonHolds.Hold(rs.getLong(1), rs.getDate(2).toLocalDate().toString(),
                            to == null ? null : to.toLocalDate().toString()));
                }
            }
        }
        return out;
    }

    /** A person's retirement date as it stood at the end of a day; null: not retired then. */
    static LocalDate retiredFrom(Connection c, String sheet, long personId, LocalDate asOf) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retired_from FROM retire_history WHERE sheet_id = ? AND person_id = ? AND made_on <= ?"
                        + " ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, personId);
            ps.setDate(3, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                Date from = rs.next() ? rs.getDate(1) : null;
                return from == null ? null : from.toLocalDate();
            }
        }
    }

    /** A claim's statement binding as it stood at the end of a day. */
    record Binding(boolean stated, String statedDue) {
    }

    /** A claim's binding at the end of a day: the last change made on or before it (none: unbound). */
    static Binding binding(Connection c, String sheet, long claimId, LocalDate asOf) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT stated, stated_due FROM claim_bind WHERE sheet_id = ? AND claim_id = ? AND made_on <= ?"
                        + " ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setDate(3, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new Binding(false, null);
                }
                BigDecimal due = rs.getBigDecimal(2);
                return new Binding(rs.getBoolean(1), due == null ? null : due.setScale(2).toPlainString());
            }
        }
    }

    /** A claim's status at the end of a day and the due its log line recorded then (null: n/a). */
    record Status(String status, String due) {
    }

    /** A claim's status at the end of a day, by its status log; null when it was added after it. */
    static Status status(Connection c, String sheet, long claimId, LocalDate asOf) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT status, due FROM claim_log WHERE sheet_id = ? AND claim_id = ? AND on_date <= ?"
                        + " ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sheet);
            ps.setLong(2, claimId);
            ps.setDate(3, Date.valueOf(asOf));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                BigDecimal due = rs.getBigDecimal(2);
                return new Status(rs.getString(1), due == null ? null : due.setScale(2).toPlainString());
            }
        }
    }

    /** The sheet's today a claim was deferred on; null when never deferred. */
    static LocalDate deferredOn(Connection c, String sheet, long claimId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT deferred_on FROM claim WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, claimId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /** The sheet's today the person was added on; null when not known. */
    static LocalDate addedOn(Connection c, String sheet, long personId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT added_on FROM person WHERE id = ? AND sheet_id = ?")) {
            ps.setLong(1, personId);
            ps.setString(2, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }
}
