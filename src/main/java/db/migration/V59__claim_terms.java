package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.officefloor.hq.app.HolidayController;
import net.officefloor.hq.app.SettingsController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Each claim keeps the terms (business days) its due-by was fixed with, so the due-by can be
 * worked out again when a holiday is added. An existing claim gets the terms its person gets on
 * its date when those give its stored due-by over the sheet's holidays, or else the business days
 * from its date to its stored due-by.
 */
public class V59__claim_terms extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        try (PreparedStatement ps = c.prepareStatement("ALTER TABLE claim ADD COLUMN terms INT")) {
            ps.execute();
        }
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
        try (PreparedStatement up = c.prepareStatement("UPDATE claim SET terms = ? WHERE id = ?")) {
            for (Row r : rows) {
                Set<LocalDate> holidays = HolidayController.dates(c, r.sheet());
                int terms = SettingsController.termsFor(c, r.sheet(), r.personId(), r.date());
                if (!HolidayController.businessDaysAfter(holidays, r.date(), terms).equals(r.dueBy())) {
                    terms = 0;
                    for (LocalDate d = r.date().plusDays(1); !d.isAfter(r.dueBy()); d = d.plusDays(1)) {
                        if (HolidayController.isBusinessDay(holidays, d)) {
                            terms++;
                        }
                    }
                }
                up.setInt(1, terms);
                up.setLong(2, r.id());
                up.addBatch();
            }
            up.executeBatch();
        }
    }
}
