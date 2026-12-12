package net.officefloor.hq.app;

import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * The policy viewer: the sheet's policy versions, oldest first, each with the claims whose policy
 * version it is (a claim's version is how many versions take effect on or before its date; DELETED
 * claims left out).
 */
final class PolicyController {

    private PolicyController() {
    }

    /**
     * One policy version: {@code version} its number, {@code from} the date it takes effect from
     * (YYYY-MM-DD; blank for the start), {@code key} the setting, {@code value} the value set (blank
     * for none) and {@code claims} how many claims it is the policy version of.
     */
    record PolicyVersion(int version, String from, String key, String value, int claims) {
    }

    /** GET /api/sheets/{id}/policy-versions — the sheet's policy versions, oldest first. */
    static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        List<String[]> versions = new ArrayList<>();
        List<java.sql.Date> froms = new ArrayList<>();
        try (Connection c = AsOf.connection(ctx, sheet)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT setting_key, from_date, setting_value FROM policy_version WHERE sheet_id = ? ORDER BY id")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Date from = rs.getDate(2);
                        froms.add(from);
                        versions.add(new String[] {rs.getString(1), from == null ? "" : from.toLocalDate().toString(),
                                rs.getString(3) == null ? "" : rs.getString(3)});
                    }
                }
            }
            int[] counts = new int[versions.size()];
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT claim_date FROM claim WHERE sheet_id = ? AND status <> 'DELETED'")) {
                ps.setString(1, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Date date = rs.getDate(1);
                        int n = 0;
                        for (java.sql.Date from : froms) {
                            if (from == null || !from.after(date)) {
                                n++;
                            }
                        }
                        if (n > 0) {
                            counts[n - 1]++;
                        }
                    }
                }
            }
            List<PolicyVersion> out = new ArrayList<>();
            for (int i = 0; i < versions.size(); i++) {
                String[] v = versions.get(i);
                out.add(new PolicyVersion(i + 1, v[1], v[0], v[2], counts[i]));
            }
            ctx.json(out);
        }
    }
}
