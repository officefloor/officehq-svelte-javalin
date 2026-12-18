package net.officefloor.hq.app;

import io.javalin.http.Context;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Duplicate claims: for each person, each date and amount with two or more claims (VOID and DELETED
 * claims left out), with how many. People in list order, then by date, then by amount. While the
 * screen shows an as-of date, the sheet is read as it stood then.
 */
public final class DuplicateController {

    private DuplicateController() {
    }

    record Duplicate(long personId, String name, String date, String amount, int count) {
    }

    /** GET /api/sheets/{id}/duplicates — the duplicate claims of the sheet. */
    public static void list(Context ctx) throws SQLException {
        String sheet = ctx.pathParam("id").trim();
        List<Duplicate> out = new ArrayList<>();
        try (Connection c = Database.read(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT p.id, p.name, c.claim_date, c.amount, COUNT(*) FROM claim c "
                             + "JOIN person p ON p.id = c.person_id "
                             + "WHERE c.sheet_id = ? AND c.status NOT IN ('VOID', 'DELETED') "
                             + "GROUP BY p.id, p.name, p.list_position, c.claim_date, c.amount HAVING COUNT(*) >= 2 "
                             + "ORDER BY p.list_position, p.id, c.claim_date, c.amount")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Duplicate(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                            ClaimController.money(rs.getBigDecimal(4)), rs.getInt(5)));
                }
            }
        }
        ctx.json(out);
    }
}
