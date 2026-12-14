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
 */
public final class SettingController {

    static final String CLERK_LIMIT = "clerk-limit";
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
        } else {
            throw new BadRequestResponse("no such setting");
        }
        SheetController.today(sheet); // refuses an unknown sheet
        try (Connection c = Database.dataSource().getConnection()) {
            synchronized (Audit.class) {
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

    private static String sheetId(Context ctx) {
        String id = ctx.pathParam("id").trim();
        if (id.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        return id;
    }
}
