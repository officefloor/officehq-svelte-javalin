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
 * Duplicate claims: for each person, date and amount with two or more claims (VOID and DELETED
 * claims left out), one line; people in list order, then by date, then by amount.
 */
final class DuplicatesController {

    private DuplicatesController() {
    }

    /** One group of duplicate claims; {@code date} YYYY-MM-DD, {@code amount} two decimals. */
    record Duplicate(long personId, String name, String date, String amount, int count) {
    }

    /** GET /api/sheets/{id}/duplicates — the sheet's duplicate claims. */
    static void list(Context ctx) throws SQLException {
        SheetController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        List<Duplicate> found = new ArrayList<>();
        try (Connection c = AsOf.connection(ctx, sheet);
             PreparedStatement ps = c.prepareStatement(
                     "SELECT p.id, p.name, cl.claim_date, cl.amount, COUNT(*) FROM claim cl"
                             + " JOIN person p ON p.id = cl.person_id"
                             + " WHERE cl.sheet_id = ? AND cl.status NOT IN ('VOID', 'DELETED')"
                             + " GROUP BY p.id, p.name, p.list_pos, cl.claim_date, cl.amount"
                             + " HAVING COUNT(*) >= 2"
                             + " ORDER BY p.list_pos, p.id, cl.claim_date, cl.amount")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    found.add(new Duplicate(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate().toString(),
                            rs.getBigDecimal(4).setScale(2).toPlainString(), rs.getInt(5)));
                }
            }
        }
        ctx.json(found);
    }
}
