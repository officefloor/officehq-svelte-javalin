package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.officefloor.hq.app.HolidayController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Terms now count business days. Every claim's due-by is worked out again as the terms-th business
 * day after its date, skipping Saturdays, Sundays and the holidays on its sheet now, with the terms
 * it was fixed with. Those terms are recovered from the stored due-by: the days from the claim's
 * date to it, less the holidays it was moved past (the run of holidays just before it, down to the
 * day the terms gave).
 */
public class V53__business_day_terms extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        Map<String, Set<LocalDate>> holidays = new HashMap<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT sheet_id, holiday_date FROM sheet_holiday")) {
            while (rs.next()) {
                holidays.computeIfAbsent(rs.getString(1), k -> new HashSet<>()).add(rs.getDate(2).toLocalDate());
            }
        }
        record Row(long id, String sheet, LocalDate date, LocalDate dueBy) {
        }
        List<Row> rows = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT id, sheet_id, claim_date, due_by FROM claim")) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate()));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            for (Row r : rows) {
                Set<LocalDate> h = holidays.getOrDefault(r.sheet(), Set.of());
                long terms = java.time.temporal.ChronoUnit.DAYS.between(r.date(), r.dueBy());
                while (terms > 0 && h.contains(r.date().plusDays(terms - 1))) {
                    terms--;
                }
                LocalDate dueBy = HolidayController.businessDaysAfter(h, r.date(), (int) Math.max(0, terms));
                ps.setDate(1, Date.valueOf(dueBy));
                ps.setLong(2, r.id());
                ps.executeUpdate();
            }
        }
    }
}
