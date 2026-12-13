package net.officefloor.hq.app;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A person's statement lines: one per statement still standing (a cancelled one's row is gone),
 * oldest first by statement date (then in the order taken), each as
 * {@code <statement date> <due-total>} (due-total {@code n/a} when it had none). Statements a merge
 * or a transfer brought over are the person's own rows now, so they show among them by date.
 */
final class PersonStatements {

    private PersonStatements() {
    }

    /** Every person's statement lines on the sheet, oldest first. */
    static Map<Long, List<String>> bySheet(Connection c, String sheet) throws SQLException {
        Map<Long, List<String>> out = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, statement_date, stated_total FROM statement WHERE sheet_id = ?"
                        + " ORDER BY person_id, statement_date, seq")) {
            ps.setString(1, sheet);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal due = rs.getBigDecimal(3);
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getDate(2).toLocalDate() + " "
                            + (due == null ? "n/a" : due.setScale(2).toPlainString()));
                }
            }
        }
        return out;
    }

    /** One person's statement lines, oldest first. */
    static List<String> of(Connection c, String sheet, long person) throws SQLException {
        return bySheet(c, sheet).getOrDefault(person, List.of());
    }
}
