package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.officefloor.hq.app.HolidayController;
import net.officefloor.hq.app.SettingsController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Terms count business days. Every claim's due-by is worked out again as the terms-th business day
 * after its date (skipping Saturdays, Sundays and the sheet's holidays as they are now), with the
 * terms it was fixed with: the terms its person gets on its date when those give its stored
 * due-by (its date plus the terms, moved past holidays), or else its stored calendar days less the
 * holidays it was moved past.
 */
public class V53__business_day_terms extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        record Row(long id, String sheet, long personId, LocalDate date, LocalDate dueBy) {
        }
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, sheet_id, person_id, claim_date, due_by FROM claim WHERE due_by IS NOT NULL");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getDate(4).toLocalDate(),
                        rs.getDate(5).toLocalDate()));
            }
        }
        try (PreparedStatement up = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            for (Row r : rows) {
                Set<LocalDate> holidays = HolidayController.dates(c, r.sheet());
                int terms = SettingsController.termsFor(c, r.sheet(), r.personId(), r.date());
                if (!pastHolidays(holidays, r.date().plusDays(terms)).equals(r.dueBy())) {
                    terms = (int) ChronoUnit.DAYS.between(r.date(), r.dueBy());
                    // Back over the run of holidays it was moved past, to the first of them.
                    while (terms > 0 && holidays.contains(r.date().plusDays(terms - 1))) {
                        terms--;
                    }
                }
                up.setDate(1, Date.valueOf(HolidayController.businessDaysAfter(holidays, r.date(), terms)));
                up.setLong(2, r.id());
                up.addBatch();
            }
            up.executeBatch();
        }
    }

    private static LocalDate pastHolidays(Set<LocalDate> holidays, LocalDate date) {
        LocalDate d = date;
        while (holidays.contains(d)) {
            d = d.plusDays(1);
        }
        return d;
    }
}
