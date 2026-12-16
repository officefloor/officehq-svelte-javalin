package net.officefloor.hq.app;

import io.javalin.http.Context;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The sheet's duplicate claims: for each person, date and amount with two or more claims (VOID and
 * DELETED claims left out), one line "&lt;name&gt; &lt;date&gt; &lt;amount&gt; x&lt;count&gt;",
 * people in list order, then by date, then by amount.
 */
public final class DuplicateController {

    private DuplicateController() {
    }

    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        Session.user(ctx);
        List<String> lines = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, cl.claim_date, cl.amount, COUNT(*) FROM claim cl "
                                + "JOIN person p ON p.id = cl.person_id "
                                + "WHERE cl.sheet_id = ? AND cl.status NOT IN ('VOID', 'DELETED') "
                                + "GROUP BY p.position, p.id, p.name, cl.claim_date, cl.amount HAVING COUNT(*) >= 2 "
                                + "ORDER BY p.position, p.id, cl.claim_date, cl.amount")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.add(rs.getString(1) + " " + rs.getDate(2).toLocalDate() + " "
                            + rs.getBigDecimal(3).setScale(2).toPlainString() + " x" + rs.getLong(4));
                }
            }
        }
        ctx.json(Map.of("lines", lines));
    }
}
