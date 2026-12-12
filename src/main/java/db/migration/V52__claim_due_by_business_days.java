package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.officefloor.hq.app.HolidayController;
import net.officefloor.hq.app.SettingController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Terms count business days: every stored claim's due-by becomes the terms-th business day after its
 * date (skipping Saturdays, Sundays and the sheet's holidays as they stand now). The terms a claim was
 * fixed with are recovered from its stored due-by (its date plus its terms, moved past any holidays).
 */
public class V52__claim_due_by_business_days extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        Map<String, Set<LocalDate>> holidays = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT sheet_id, holiday_date FROM holiday");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                holidays.computeIfAbsent(rs.getString(1), k -> new HashSet<>()).add(rs.getDate(2).toLocalDate());
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sheet_id, claim_date, due_by, person_id FROM claim");
                ResultSet rs = ps.executeQuery();
                PreparedStatement up = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            while (rs.next()) {
                Set<LocalDate> sheetHolidays = holidays.getOrDefault(rs.getString(2), Set.of());
                LocalDate date = rs.getDate(3).toLocalDate();
                LocalDate dueBy = rs.getDate(4).toLocalDate();
                LocalDate unshifted = dueBy;
                while (unshifted.isAfter(date) && sheetHolidays.contains(unshifted.minusDays(1))) {
                    unshifted = unshifted.minusDays(1);
                }
                // Its due-by was its date plus its terms, moved past a run of holidays: its terms lie
                // between the start of that run and its due-by. The terms its person takes on its date
                // decide when they fall in that range; else the run is taken as moved past.
                int low = (int) Math.max(0, ChronoUnit.DAYS.between(date, unshifted));
                int high = (int) Math.max(0, ChronoUnit.DAYS.between(date, dueBy));
                int expected = SettingController.termsOnUndated(c, rs.getString(2), rs.getLong(5), date);
                int terms = expected >= low && expected <= high ? expected : low;
                up.setDate(1, Date.valueOf(HolidayController.businessDaysAfter(sheetHolidays, date, terms)));
                up.setLong(2, rs.getLong(1));
                up.executeUpdate();
            }
        }
    }
}
