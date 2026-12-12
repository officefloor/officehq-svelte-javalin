package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.officefloor.hq.app.HolidayController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Each claim keeps the terms (business days) its due-by was fixed with, so its due-by can be worked
 * out again when a holiday is added. A claim already on a sheet has its terms recovered from its
 * date and due-by: the business days between them over the sheet's holidays as they stand now.
 */
public class V60__claim_terms extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        try (Statement st = c.createStatement()) {
            st.execute("ALTER TABLE claim ADD COLUMN terms INT");
        }
        Map<String, Set<LocalDate>> holidays = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id, holiday_date FROM holiday");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                holidays.computeIfAbsent(rs.getString(1), k -> new HashSet<>()).add(rs.getDate(2).toLocalDate());
            }
        }
        try (PreparedStatement sel = c.prepareStatement("SELECT id, sheet_id, claim_date, due_by FROM claim");
                PreparedStatement upd = c.prepareStatement("UPDATE claim SET terms = ? WHERE id = ?");
                ResultSet rs = sel.executeQuery()) {
            while (rs.next()) {
                Set<LocalDate> sheetHolidays = holidays.getOrDefault(rs.getString(2), Set.of());
                LocalDate d = rs.getDate(3).toLocalDate();
                LocalDate dueBy = rs.getDate(4).toLocalDate();
                int terms = 0;
                while (d.isBefore(dueBy)) {
                    d = d.plusDays(1);
                    if (HolidayController.isBusinessDay(sheetHolidays, d)) {
                        terms++;
                    }
                }
                upd.setInt(1, terms);
                upd.setLong(2, rs.getLong(1));
                upd.addBatch();
            }
            upd.executeBatch();
        }
    }
}
