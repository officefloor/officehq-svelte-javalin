package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sheet's settings: {@code clerk-limit}, two decimals or blank (no limit); {@code floor}, two
 * decimals (1.00 to start), the least a claim's live due can be.
 */
public final class SettingController {

    public static final String CLERK_LIMIT = "clerk-limit";
    public static final String FLOOR = "floor";
    private static final Pattern MONEY = Pattern.compile("\\d{1,10}(\\.\\d{1,2})?|\\.\\d{1,2}");

    private SettingController() {
    }

    public record Setting(String key, String value) {
    }

    /** GET /api/sheets/{id}/settings — each setting's value ('' when blank), by key. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Map<String, String> out = new HashMap<>();
        try (Connection c = Database.dataSource().getConnection()) {
            BigDecimal limit = clerkLimit(c, sheet);
            out.put(CLERK_LIMIT, limit == null ? "" : limit.toPlainString());
            out.put(FLOOR, floor(c, sheet).toPlainString());
        }
        ctx.json(out);
    }

    /** POST /api/sheets/{id}/settings — sets one setting. */
    public static void set(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        String by = SessionController.user(ctx);
        Setting body = ctx.bodyAsClass(Setting.class);
        String key = body == null || body.key() == null ? "" : body.key().trim();
        String raw = body == null || body.value() == null ? "" : body.value().trim();
        String column;
        BigDecimal amount;
        if (CLERK_LIMIT.equals(key)) {
            if (!raw.isEmpty() && !MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The clerk limit must be 0.00 or more, with up to two decimals, or blank");
            }
            column = "clerk_limit";
            amount = raw.isEmpty() ? null : new BigDecimal(raw).setScale(2);
        } else if (FLOOR.equals(key)) {
            if (!MONEY.matcher(raw).matches()) {
                throw new BadRequestResponse("The floor must be 0.00 or more, with up to two decimals");
            }
            column = "floor_due";
            amount = new BigDecimal(raw).setScale(2);
        } else {
            throw new BadRequestResponse("No such setting");
        }
        String value = amount == null ? "" : amount.toPlainString();
        Database.transaction(c -> {
            // The floor moves live dues, so the change audits the figures it moved.
            Rollup.Snapshot before = Rollup.before(c, sheet);
            try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET " + column + " = ? WHERE id = ?")) {
                ps.setBigDecimal(1, amount);
                ps.setString(2, sheet);
                if (ps.executeUpdate() == 0) {
                    throw new NotFoundResponse("No such sheet");
                }
            }
            Audit.change("SETTING_CHANGED", sheet, by, "key=" + key, "value=" + value);
            before.audit(c, by);
            return null;
        });
        ctx.json(new Setting(key, value));
    }

    /** The sheet's floor, two decimals: the least a claim's live due can be. */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT floor_due FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                return rs.getBigDecimal(1).setScale(2);
            }
        }
    }

    /** The sheet's clerk limit, two decimals; null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NotFoundResponse("No such sheet");
                }
                BigDecimal v = rs.getBigDecimal(1);
                return v == null ? null : v.setScale(2);
            }
        }
    }
}
