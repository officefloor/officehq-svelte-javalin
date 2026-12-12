package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A sheet's settings: the role of each user name (clerk by default, or steward), the clerk limit, the floor and the terms. */
public final class SettingsController {

    static final String CLERK = "clerk";
    static final String STEWARD = "steward";
    private static final Set<String> ROLES = Set.of(CLERK, STEWARD);
    private static final Pattern LIMIT = Pattern.compile("\\d{1,12}(\\.\\d{1,2})?");
    private static final Pattern DAYS = Pattern.compile("\\d{1,4}");

    private SettingsController() {
    }

    /** GET /api/sheets/{id}/settings — {clerkLimit, floor, terms, roles: [{user, role}]}. */
    public static void get(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        try (Connection c = Database.dataSource().getConnection()) {
            List<Map<String, Object>> roles = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT user_name, role FROM sheet_role WHERE sheet_id = ? ORDER BY user_name")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        roles.add(role(rs.getString(1), rs.getString(2)));
                    }
                }
            }
            BigDecimal limit = clerkLimit(c, sheet);
            Map<String, Object> m = new HashMap<>();
            m.put("clerkLimit", limit == null ? null : limit.setScale(2).toPlainString());
            m.put("floor", floor(c, sheet).setScale(2).toPlainString());
            m.put("terms", terms(c, sheet));
            m.put("roles", roles);
            ctx.json(m);
        }
    }

    /** POST /api/sheets/{id}/roles {user, role} — assigns a role to a user name. */
    public static void setRole(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String by = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        String user = text(body.get("user"));
        String role = text(body.get("role"));
        if (user.isEmpty() || user.length() > 200) {
            throw new BadRequestResponse("A user name is required");
        }
        if (!ROLES.contains(role)) {
            throw new BadRequestResponse("The role must be clerk or steward");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            try (PreparedStatement ps = c.prepareStatement(
                    "MERGE INTO sheet_role (sheet_id, user_name, role) KEY (sheet_id, user_name) VALUES (?, ?, ?)")) {
                ps.setString(1, sheet);
                ps.setString(2, user);
                ps.setString(3, role);
                ps.executeUpdate();
            }
            Audit.change("ROLE_SET", sheet, by, "user=" + user, "role=" + role);
            c.commit();
        }
        ctx.json(role(user, role));
    }

    /**
     * POST /api/sheets/{id}/settings {clerkLimit?, floor?, terms?} — sets the settings the body carries:
     * the clerk limit (blank: no limit), the floor (blank: the default, 1.00) and the terms in days
     * (blank: the default, 14). Answers {clerkLimit, floor, terms}.
     */
    public static void save(Context ctx) throws SQLException {
        String sheet = sheet(ctx);
        String by = text(ctx.header("X-User"));
        Map<?, ?> body = ctx.bodyAsClass(Map.class);
        boolean setLimit = body.containsKey("clerkLimit");
        boolean setFloor = body.containsKey("floor");
        boolean setTerms = body.containsKey("terms");
        BigDecimal limit = null;
        if (setLimit) {
            String text = text(body.get("clerkLimit"));
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("The clerk limit must be 0.00 or more, with up to two decimals");
                }
                limit = new BigDecimal(text).setScale(2);
            }
        }
        BigDecimal floor = DEFAULT_FLOOR;
        if (setFloor) {
            String text = text(body.get("floor"));
            if (!text.isEmpty()) {
                if (!LIMIT.matcher(text).matches()) {
                    throw new BadRequestResponse("The floor must be 0.00 or more, with up to two decimals");
                }
                floor = new BigDecimal(text).setScale(2);
            }
        }
        int terms = DEFAULT_TERMS;
        if (setTerms) {
            String text = text(body.get("terms"));
            if (!text.isEmpty()) {
                if (!DAYS.matcher(text).matches()) {
                    throw new BadRequestResponse("The terms must be a whole number of days, 0 or more");
                }
                terms = Integer.parseInt(text);
            }
        }
        try (Connection c = Database.dataSource().getConnection()) {
            c.setAutoCommit(false);
            lockSheet(c, sheet);
            if (setLimit) {
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET clerk_limit = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, limit);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=clerk-limit",
                        "value=" + (limit == null ? "" : limit.toPlainString()));
            }
            if (setFloor) {
                // The floor moves every live due, so the figures it moves are told after it.
                Rollup.Snapshot before = Rollup.before(c, sheet);
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET floor = ? WHERE id = ?")) {
                    ps.setBigDecimal(1, floor);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=floor", "value=" + floor.toPlainString());
                Rollup.audit(c, sheet, by, before);
            }
            if (setTerms) {
                // The terms move no due, claimed or due-total figure: only the due-by of each claim.
                try (PreparedStatement ps = c.prepareStatement("UPDATE sheet SET terms = ? WHERE id = ?")) {
                    ps.setInt(1, terms);
                    ps.setString(2, sheet);
                    ps.executeUpdate();
                }
                Audit.change("SETTING_CHANGED", sheet, by, "key=terms", "value=" + terms);
            }
            BigDecimal nowLimit = clerkLimit(c, sheet);
            BigDecimal nowFloor = floor(c, sheet);
            int nowTerms = terms(c, sheet);
            c.commit();
            Map<String, Object> m = new HashMap<>();
            m.put("clerkLimit", nowLimit == null ? null : nowLimit.setScale(2).toPlainString());
            m.put("floor", nowFloor.setScale(2).toPlainString());
            m.put("terms", nowTerms);
            ctx.json(m);
        }
    }

    /** The floor of a sheet before it is ever set. */
    static final BigDecimal DEFAULT_FLOOR = new BigDecimal("1.00");

    /** The sheet's floor: a claim's live due is at least this figure. */
    static BigDecimal floor(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT floor FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                BigDecimal floor = rs.next() ? rs.getBigDecimal(1) : null;
                return floor == null ? DEFAULT_FLOOR : floor;
            }
        }
    }

    /** The terms of a sheet before they are ever set, in days. */
    static final int DEFAULT_TERMS = 14;

    /** The sheet's terms: a claim is due by its date plus this many days. */
    static int terms(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT terms FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : DEFAULT_TERMS;
            }
        }
    }

    /** The role of a user name on a sheet: clerk unless set otherwise. */
    static String roleOf(Connection c, String sheet, String user) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM sheet_role WHERE sheet_id = ? AND user_name = ?")) {
            ps.setString(1, sheet);
            ps.setString(2, user);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : CLERK;
            }
        }
    }

    /** The sheet's clerk limit, or null when there is none. */
    static BigDecimal clerkLimit(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT clerk_limit FROM sheet WHERE id = ?")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    private static void lockSheet(Connection c, String sheet) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM sheet WHERE id = ? FOR UPDATE")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new BadRequestResponse("Load the sheet first");
                }
            }
        }
    }

    private static Map<String, Object> role(String user, String role) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("user", user);
        m.put("role", role);
        return m;
    }

    private static String sheet(Context ctx) {
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty() || text(ctx.header("X-User")).isEmpty()) {
            throw new BadRequestResponse("A sheet id and a signed-in user are required");
        }
        return sheet;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
