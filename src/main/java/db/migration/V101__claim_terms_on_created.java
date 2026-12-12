package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import net.officefloor.hq.app.HolidayController;
import net.officefloor.hq.app.SettingController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * A claim's due-by is fixed with the terms in force on the day it was created (the sheet's today then),
 * not on its date. The day a stored claim was created is the sheet's today of its first status-log line
 * (its date when it has none); every claim that is not SETTLED, VOID or DELETED takes the terms in force
 * that day, and its due-by is worked out again from its date over the sheet's holidays now.
 */
public class V101__claim_terms_on_created extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        Map<String, Set<LocalDate>> holidays = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cl.id, cl.sheet_id, cl.person_id, cl.claim_date, cl.terms_days, cl.due_by,"
                        + " (SELECT lg.log_date FROM claim_log lg WHERE lg.claim_id = cl.id ORDER BY lg.id LIMIT 1)"
                        + " FROM claim cl WHERE cl.status NOT IN ('SETTLED', 'VOID', 'DELETED')");
                ResultSet rs = ps.executeQuery();
                PreparedStatement up = c.prepareStatement("UPDATE claim SET terms_days = ?, due_by = ? WHERE id = ?")) {
            while (rs.next()) {
                String sheet = rs.getString(2);
                LocalDate date = rs.getDate(4).toLocalDate();
                Date logged = rs.getDate(7);
                LocalDate created = logged == null ? date : logged.toLocalDate();
                int terms = SettingController.termsOn(c, sheet, rs.getLong(3), created);
                Set<LocalDate> sheetHolidays = holidays.get(sheet);
                if (sheetHolidays == null) {
                    sheetHolidays = new java.util.HashSet<>();
                    try (PreparedStatement h = c.prepareStatement("SELECT holiday_date FROM holiday WHERE sheet_id = ?")) {
                        h.setString(1, sheet);
                        try (ResultSet hr = h.executeQuery()) {
                            while (hr.next()) {
                                sheetHolidays.add(hr.getDate(1).toLocalDate());
                            }
                        }
                    }
                    holidays.put(sheet, sheetHolidays);
                }
                LocalDate dueBy = HolidayController.businessDaysAfter(sheetHolidays, date, terms);
                if (terms != rs.getInt(5) || !dueBy.equals(rs.getDate(6).toLocalDate())) {
                    up.setInt(1, terms);
                    up.setDate(2, Date.valueOf(dueBy));
                    up.setLong(3, rs.getLong(1));
                    up.executeUpdate();
                }
            }
        }
    }
}
