package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.officefloor.hq.app.Migrations;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Terms now count business days: every claim's due-by is worked out again as the terms-th business day
 * after its date (skipping Saturdays, Sundays and the sheet's holidays as they stand now), with the
 * terms it was fixed with (its person's, else its grade's, else the sheet's, in force on its date).
 * Its history rows carry the same due-by.
 */
public class V54__business_day_terms extends BaseJavaMigration {

    private record Row(long id, String sheet, long personId, LocalDate date) {
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sheet_id, person_id, claim_date FROM claim");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getDate(4).toLocalDate()));
            }
        }
        Map<String, Set<LocalDate>> holidays = new HashMap<>();
        try (PreparedStatement claim = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?");
             PreparedStatement history = c.prepareStatement("UPDATE claim_history SET due_by = ? WHERE claim_id = ?")) {
            for (Row r : rows) {
                Set<LocalDate> days = holidays.computeIfAbsent(r.sheet(), s -> Migrations.holidays(c, s));
                Date dueBy = Date.valueOf(Migrations.dueBy(c, r.sheet(), r.personId(), r.date(), days));
                claim.setDate(1, dueBy);
                claim.setLong(2, r.id());
                claim.executeUpdate();
                history.setDate(1, dueBy);
                history.setLong(2, r.id());
                history.executeUpdate();
            }
        }
    }
}
