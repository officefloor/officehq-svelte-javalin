package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * A claim keeps the terms its due-by was fixed with, so that a holiday added later can work its
 * due-by out again. For an existing claim they are recovered from its stored due-by: the business
 * days from the day after its date to its due-by, skipping weekends and the holidays on its sheet.
 */
public class V59__claim_terms extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        try (Statement st = c.createStatement()) {
            st.execute("ALTER TABLE claim ADD COLUMN terms INT");
        }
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
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET terms = ? WHERE id = ?")) {
            for (Row r : rows) {
                Set<LocalDate> h = holidays.getOrDefault(r.sheet(), Set.of());
                int terms = 0;
                for (LocalDate d = r.date().plusDays(1); !d.isAfter(r.dueBy()); d = d.plusDays(1)) {
                    if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !h.contains(d)) {
                        terms++;
                    }
                }
                ps.setInt(1, terms);
                ps.setLong(2, r.id());
                ps.executeUpdate();
            }
        }
        try (Statement st = c.createStatement()) {
            st.execute("ALTER TABLE claim ALTER COLUMN terms SET NOT NULL");
        }
    }
}
