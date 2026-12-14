package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's settings, by key; each value may be blank. clerk-limit: the highest due a clerk may
 * settle, an amount 0.00 or more with up to two decimals (kept with two); blank means no limit.
 * floor: the least a claim's live due can be, an amount with up to two decimals (kept with two); it
 * starts at 1.00 and cannot be blank. Changing it moves the live figures, so it records the rollup.
 * terms: the number of days after a claim's date it is due by, a whole number 0 or more; it starts
 * at 14 and cannot be blank. An OPEN claim whose due-by is before the sheet's today is overdue.
 */
public final class SettingController {

    static final String CLERK_LIMIT = "clerk-limit";
    static final String FLOOR = "floor";
    static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");
    static final String TERMS = "terms";
    static final int DEFAULT_TERMS = 14;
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
        if (CLERK_LIMIT.equals(key)) {
            if (text.isEmpty()) {
                value = null;
            } else if (AMOUNT.matcher(text).matches()) {
                value = new BigDecimal(text).setScale(2).toPlainString();
            } else {
                throw new BadRequestResponse("clerk-limit must be an amount 0.00 or more with up to two decimals, or blank");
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

    /** A live due raised to the floor; null (no rate) stays null. */
    static BigDecimal floored(BigDecimal due, BigDecimal floor) {
        return due == null ? null : due.max(floor);
    }

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
