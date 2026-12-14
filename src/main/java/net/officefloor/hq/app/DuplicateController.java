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
 * The duplicate claims: for each person, date and amount with two or more claims (VOID and
 * DELETED claims left out), one line {@code <name> <date> <amount> x<count>}, people in list
 * order, then by date, then by amount.
 */
public final class DuplicateController {

    private DuplicateController() {
    }

    /** GET /api/sheets/{id}/duplicates -> ["<name> <date> <amount> x<count>", ...]. */
    public static void list(Context ctx) throws SQLException {
        SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("sheet id is required");
        }
        List<String> out = new ArrayList<>();
        try (Connection c = Database.dataSource().getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT p.name, c.claim_date, c.amount, COUNT(*) FROM claim c"
                                + " JOIN person p ON p.id = c.person_id"
                                + " WHERE c.sheet_id = ? AND c.status NOT IN ('VOID', 'DELETED')"
                                + " GROUP BY p.id, p.position, p.name, c.claim_date, c.amount"
                                + " HAVING COUNT(*) >= 2"
                                + " ORDER BY p.position, c.claim_date, c.amount")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1) + " " + rs.getDate(2).toLocalDate() + " "
                            + rs.getBigDecimal(3).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                            + " x" + rs.getLong(4));
                }
            }
        }
        ctx.json(out);
    }
}
