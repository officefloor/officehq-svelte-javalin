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
 * A claim keeps the terms (in business days) its due-by was fixed with, so the due-by can be worked
 * out again when a holiday is added. A claim already stored is given the business days from its date
 * to its due-by, over the holidays on its sheet now.
 */
public class V59__claim_terms extends BaseJavaMigration {

    private record Row(long id, String sheet, LocalDate date, LocalDate dueBy) {
    }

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
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sheet_id, claim_date, due_by FROM claim");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate()));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET terms = ? WHERE id = ?")) {
            for (Row row : rows) {
                Set<LocalDate> days = holidays.getOrDefault(row.sheet(), Set.of());
                int terms = 0;
                for (LocalDate d = row.date().plusDays(1); !d.isAfter(row.dueBy()); d = d.plusDays(1)) {
                    if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY
                            && !days.contains(d)) {
                        terms++;
                    }
                }
                ps.setInt(1, terms);
                ps.setLong(2, row.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
}
