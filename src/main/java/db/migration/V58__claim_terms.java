package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.officefloor.hq.app.SettingController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Each claim keeps the terms (business days) its due-by was fixed with, so a holiday added later can
 * work its due-by out again. For a stored claim they are recovered from its due-by: at least the
 * business days from its date to its due-by over the sheet's holidays now, at most the weekdays (a
 * holiday added after it was fixed did not move it); the terms its person takes on its date decide
 * when they fall in that range, else the least.
 */
public class V58__claim_terms extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        try (Statement s = c.createStatement()) {
            s.execute("ALTER TABLE claim ADD COLUMN terms_days INT");
        }
        Map<String, Set<LocalDate>> holidays = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id, holiday_date FROM holiday");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                holidays.computeIfAbsent(rs.getString(1), k -> new HashSet<>()).add(rs.getDate(2).toLocalDate());
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sheet_id, claim_date, due_by, person_id FROM claim");
                ResultSet rs = ps.executeQuery();
                PreparedStatement up = c.prepareStatement("UPDATE claim SET terms_days = ? WHERE id = ?")) {
            while (rs.next()) {
                Set<LocalDate> sheetHolidays = holidays.getOrDefault(rs.getString(2), Set.of());
                LocalDate date = rs.getDate(3).toLocalDate();
                LocalDate dueBy = rs.getDate(4).toLocalDate();
                int low = 0;
                int high = 0;
                for (LocalDate d = date.plusDays(1); !d.isAfter(dueBy); d = d.plusDays(1)) {
                    java.time.DayOfWeek w = d.getDayOfWeek();
                    if (w != java.time.DayOfWeek.SATURDAY && w != java.time.DayOfWeek.SUNDAY) {
                        high++;
                        if (!sheetHolidays.contains(d)) {
                            low++;
                        }
                    }
                }
                int expected = SettingController.termsOnUndated(c, rs.getString(2), rs.getLong(5), date);
                up.setInt(1, expected >= low && expected <= high ? expected : low);
                up.setLong(2, rs.getLong(1));
                up.executeUpdate();
            }
        }
        try (Statement s = c.createStatement()) {
            s.execute("ALTER TABLE claim ALTER COLUMN terms_days SET NOT NULL");
        }
    }
}
