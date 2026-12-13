package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.officefloor.hq.app.Holidays;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Terms count business days: every claim's due-by is worked out again as the terms-th business day
 * after its date (skipping Saturdays, Sundays and the sheet's holidays as they are now). The terms a
 * claim was fixed with are recovered from its stored due-by: its date plus the terms, moved past any
 * holiday to the next day that is not one; so the terms are the days from its date to the start of
 * the run of holidays (if any) just before its due-by.
 */
public class V53__business_day_terms extends BaseJavaMigration {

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
        record Row(long id, String sheet, LocalDate date, LocalDate dueBy) {
        }
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sheet_id, claim_date, due_by FROM claim");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate()));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            for (Row r : rows) {
                Set<LocalDate> sheetHolidays = holidays.getOrDefault(r.sheet(), Set.of());
                LocalDate start = r.dueBy();
                while (start.isAfter(r.date()) && sheetHolidays.contains(start.minusDays(1))) {
                    start = start.minusDays(1);
                }
                int terms = (int) Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(r.date(), start));
                ps.setDate(1, Date.valueOf(Holidays.businessDaysAfter(sheetHolidays, r.date(), terms)));
                ps.setLong(2, r.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
}
