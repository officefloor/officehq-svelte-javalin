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
 * The sheet's duplicate claims: for each person, date and amount with two or more claims (VOID and
 * DELETED claims left out), one line {@code <name> <date> <amount> x<count>}, people in list order,
 * then by date, then by amount. It reads the sheet; it records nothing.
 */
public final class DuplicateClaims {

    private DuplicateClaims() {
    }

    public static void list(Context ctx) throws SQLException {
        String user = SessionController.user(ctx);
        String sheet = ctx.pathParam("id").trim();
        if (sheet.isEmpty()) {
            throw new BadRequestResponse("A sheet id is required");
        }
        try (Connection c = Database.dataSource().getConnection()) {
            SheetController.ensure(c, sheet, user);
            List<String> lines = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT p.name, cl.claim_date, cl.amount, COUNT(*) FROM claim cl JOIN person p ON p.id = cl.person_id"
                            + " WHERE cl.sheet_id = ? AND p.sheet_id = ? AND cl.status NOT IN ('VOID', 'DELETED')"
                            + " GROUP BY p.list_pos, p.id, p.name, cl.claim_date, cl.amount HAVING COUNT(*) >= 2"
                            + " ORDER BY p.list_pos, p.id, cl.claim_date, cl.amount")) {
                ps.setString(1, sheet);
                ps.setString(2, sheet);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        lines.add(rs.getString(1) + " " + rs.getDate(2).toLocalDate() + " "
                                + rs.getBigDecimal(3).setScale(2).toPlainString() + " x" + rs.getLong(4));
                    }
                }
            }
            ctx.json(lines);
        }
    }
}
