package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's settings, by key; each value may be blank. clerk-limit: the highest due a clerk may
 * settle, an amount 0.00 or more with up to two decimals (kept with two); blank means no limit.
 * floor: the least a claim's live due can be, an amount with up to two decimals (kept with two); it
 * starts at 1.00 and cannot be blank. Changing it moves the live figures, so it records the rollup.
 * terms: the number of days after a claim's date it is due by, a whole number 0 or more; it starts
 * at 14 and cannot be blank. terms-A, terms-B, terms-C: the terms of a grade, a whole number 0 or more,
 * or blank for the sheet's terms. A claim's due-by is fixed when it is created: its date plus the
 * terms of its person's grade in force on its date; later changes to the terms or the claim's date do
 * not move it. An OPEN claim whose due-by is before the sheet's today is overdue.
 * late-pct: a percent with up to two decimals (kept with two); it starts at 0.00 and cannot be blank.
 * An overdue claim's due gains the late percent of its figure for every full 30 days it is overdue.
 * policy-date: a date yyyy-mm-dd, or blank for the sheet's today. A claim dated before the policy
 * date rounds half up; one dated on or after it rounds half to even (every rounding of its live
 * figures: the rate step and the late charge). A correction rounds by the date of the claim it
 * corrects.
 * period-numbering-from: a date yyyy-mm-dd, or blank for off. While it is a date and the sheet's today
 * is on or after it, a claim opened is numbered within its period (see ClaimController).
 * cap: the most a person's due-total can be, an amount 0.00 or more with up to two decimals (kept with
 * two); blank means no cap. A due-total above it shows the cap (n/a is not capped), and every sum of
 * due-totals adds the capped figure. Changing it moves the figures, so it records the rollup.
 */
public final class SettingController {

    static final String CLERK_LIMIT = "clerk-limit";
    static final String FLOOR = "floor";
    static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");
    static final String TERMS = "terms";
    static final int DEFAULT_TERMS = 14;
    /** The per-grade terms keys: terms-A, terms-B, terms-C. */
    static final List<String> GRADE_TERMS = List.of(TERMS + "-A", TERMS + "-B", TERMS + "-C");
    static final String LATE_PCT = "late-pct";
    static final BigDecimal DEFAULT_LATE_PCT = new BigDecimal("0.00");
    static final String POLICY_DATE = "policy-date";
    static final String PERIOD_NUMBERING_FROM = "period-numbering-from";
    static final String CAP = "cap";
    private static final Pattern DAYS = Pattern.compile("\\d{1,5}");
    private static final Pattern AMOUNT = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?");

    private SettingController() {
    }

    record SettingInput(String key, String value) {
    }

    record Setting(String key, String value) {
    }

    /** GET /api/sheets/{id}/settings -> {key: value-or-null} for every known key. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = sheetId(ctx);
        Map<String, String> settings = new LinkedHashMap<>();
        try (Connection c = Database.dataSource().getConnection()) {
            settings.put(CLERK_LIMIT, value(c, sheet, CLERK_LIMIT));
            settings.put(FLOOR, floor(c, sheet).toPlainString());
            settings.put(TERMS, String.valueOf(terms(c, sheet)));
            for (String key : GRADE_TERMS) {
                settings.put(key, value(c, sheet, key));
            }
            settings.put(LATE_PCT, latePct(c, sheet).toPlainString());
            settings.put(POLICY_DATE, value(c, sheet, POLICY_DATE));
            settings.put(PERIOD_NUMBERING_FROM, value(c, sheet, PERIOD_NUMBERING_FROM));
            settings.put(CAP, value(c, sheet, CAP));
        }
        ctx.json(settings);
    }

    /** PUT /api/sheets/{id}/settings {key, value} -> {key, value}: sets (or, blank, clears) a setting. */
    public static void set(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = sheetId(ctx);
        SettingInput in = ctx.bodyAsClass(SettingInput.class);
        String key = in == null || in.key() == null ? "" : in.key().trim();
        String text = in == null || in.value() == null ? "" : in.value().trim();
        String value;
        if (CLERK_LIMIT.equals(key) || CAP.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (AMOUNT.matcher(text).matches()) {
                value = new BigDecimal(text).setScale(2).toPlainString();
            } else {
                throw new BadRequestResponse(key + " must be an amount 0.00 or more with up to two decimals, or blank");
            }
        } else if (FLOOR.equals(key)) {
            if (AMOUNT.matcher(text).matches()) {
                value = new BigDecimal(text).setScale(2).toPlainString();
            } else {
                throw new BadRequestResponse("floor must be an amount 0.00 or more with up to two decimals");
            }
        } else if (TERMS.equals(key)) {
            if (DAYS.matcher(text).matches()) {
                value = String.valueOf(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse("terms must be a whole number of days, 0 or more");
            }
        } else if (GRADE_TERMS.contains(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (DAYS.matcher(text).matches()) {
                value = String.valueOf(Integer.parseInt(text));
            } else {
                throw new BadRequestResponse(key + " must be a whole number of days, 0 or more, or blank");
            }
        } else if (LATE_PCT.equals(key)) {
            if (AMOUNT.matcher(text).matches()) {
                value = new BigDecimal(text).setScale(2).toPlainString();
            } else {
                throw new BadRequestResponse("late-pct must be a percent 0.00 or more with up to two decimals");
            }
        } else if (POLICY_DATE.equals(key) || PERIOD_NUMBERING_FROM.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else {
                LocalDate date = SheetController.parseDate(text);
                if (date == null) {
                    throw new BadRequestResponse(key + " must be a date yyyy-mm-dd, or blank");
                }
                value = date.toString();
            }
        } else {
            throw new BadRequestResponse("no such setting");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
                Rollup.Snapshot before = Rollup.snapshot(c, sheet);
                try (PreparedStatement ps = c.prepareStatement(
                        "MERGE INTO sheet_setting (sheet_id, setting_key, setting_value) KEY (sheet_id, setting_key) "
                                + "VALUES (?, ?, ?)")) {
                    ps.setString(1, sheet);
                    ps.setString(2, key);
                    ps.setString(3, value);
                    ps.executeUpdate();
                }
                Audit.record("SETTING_CHANGED sheet=" + sheet + " by=" + user + " key=" + key
                        + " value=" + (value == null ? "" : value));
                Rollup.record(c, sheet, user, before);
            }
        }
        ctx.json(new Setting(key, value));
    }

    /** A setting's value on the sheet; null when blank. */
    static String value(Connection c, String sheet, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT setting_value FROM sheet_setting WHERE sheet_id = ? AND setting_key = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The sheet's clerk limit; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, CLERK_LIMIT);
        return v == null ? null : new BigDecimal(v);
    }

    /** The sheet's cap: the most a person's due-total can be; null when there is none. */
    static BigDecimal cap(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, CAP);
        return v == null ? null : new BigDecimal(v).setScale(2);
    }

    /** A due-total held to the cap; no cap (null) leaves it as it is. */
    static BigDecimal capped(BigDecimal dueTotal, BigDecimal cap) {
        return cap == null ? dueTotal : dueTotal.min(cap);
    }

    /** The sheet's floor: the least a claim's live due can be (1.00 until set). */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, FLOOR);
        return v == null ? DEFAULT_FLOOR : new BigDecimal(v).setScale(2);
    }

    /** The sheet's terms: the days after a claim's date it is due by (14 until set). */
    static int terms(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, TERMS);
        return v == null ? DEFAULT_TERMS : Integer.parseInt(v);
    }

    /**
     * The due-by a claim created now takes: its date plus the terms of its person's grade in force on
     * that date (terms-<grade>), or the sheet's terms when the grade has none of its own.
     */
    static LocalDate dueBy(Connection c, String sheet, long personId, LocalDate date) throws SQLException {
        String grade = PersonController.gradeOn(c, personId, date);
        String own = grade == null ? null : value(c, sheet, TERMS + "-" + grade);
        return date.plusDays(own != null ? Integer.parseInt(own) : terms(c, sheet));
    }

    /** The sheet's late percent (0.00 until set). */
    static BigDecimal latePct(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, LATE_PCT);
        return v == null ? DEFAULT_LATE_PCT : new BigDecimal(v).setScale(2);
    }

    /** Whether period numbering is on: the period-numbering-from setting is a date on or before the sheet's today. */
    static boolean periodNumbering(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, PERIOD_NUMBERING_FROM);
        if (v == null) {
            return false;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null && !rs.getDate(1).toLocalDate().isBefore(LocalDate.parse(v));
            }
        }
    }

    /**
     * How a claim rounds: half up when the date it rounds by (its own, or for a correction the date
     * of the claim it corrects) is before the policy date, half to even on or after it.
     */
    static RoundingMode rounding(LocalDate policy, LocalDate roundDate) {
        return policy != null && roundDate != null && roundDate.isBefore(policy) ? RoundingMode.HALF_UP
                : RoundingMode.HALF_EVEN;
    }

    /** The sheet's policy date: the policy-date setting, or the sheet's today when it is blank. */
    static LocalDate policyDate(Connection c, String sheet) throws SQLException {
        String v = value(c, sheet, POLICY_DATE);
        if (v != null) {
            return LocalDate.parse(v);
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null;
            }
        }
    }

    /**
     * The date a claim (unaliased, in a query on claim) rounds by: the date of the claim it corrects
     * for a correction, its own date otherwise.
     */
    static final String ROUND_DATE = "COALESCE((SELECT k.claim_date FROM claim k WHERE k.sheet_id = claim.sheet_id "
            + "AND k.person_id = claim.person_id AND k.claim_number = claim.corrects), claim.claim_date)";

    /**
     * What a claim's late charge is worked out from: the sheet's today and late percent, and the
     * policy date that decides its rounding. (A claim's due-by is its own, fixed when created.)
     */
    record Late(LocalDate today, BigDecimal pct, LocalDate policy) {

        /**
         * The late charge on an OPEN (or PENDING) claim's figure: the late percent of the figure for every full
         * 30 days its due-by is before today, rounded to cents by the claim's date
         * against the policy date (a correction has no late charge, so its own date serves). Zero
         * when the claim is not OPEN or PENDING, not overdue, or has no figure, and for a correction (whose
         * figure is below zero).
         */
        BigDecimal charge(String status, LocalDate claimDate, LocalDate dueBy, BigDecimal figure) {
            if (figure == null || today == null || !("OPEN".equals(status) || "PENDING".equals(status)) || figure.signum() < 0) {
                return BigDecimal.ZERO.setScale(2);
            }
            long days = ChronoUnit.DAYS.between(dueBy, today);
            long periods = days > 0 ? days / 30 : 0;
            return figure.multiply(pct).multiply(BigDecimal.valueOf(periods))
                    .divide(BigDecimal.valueOf(100), 2, rounding(policy, claimDate));
        }

        /** The figure with its late charge on top; null (no figure) stays null. */
        BigDecimal withCharge(String status, LocalDate claimDate, LocalDate dueBy, BigDecimal figure) {
            return figure == null ? null : figure.add(charge(status, claimDate, dueBy, figure));
        }
    }

    /** The sheet's late terms as they stand in the store now. */
    static Late late(Connection c, String sheet) throws SQLException {
        LocalDate today = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT today FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getDate(1) != null) {
                    today = rs.getDate(1).toLocalDate();
                }
            }
        }
        return new Late(today, latePct(c, sheet), policyDate(c, sheet));
    }

    /** A live due raised to the floor; null (no rate) stays null. A correction's due has no floor. */
    static BigDecimal floored(BigDecimal amount, BigDecimal due, BigDecimal floor) {
        return due == null || ClaimController.isCorrection(amount) ? due : due.max(floor);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
