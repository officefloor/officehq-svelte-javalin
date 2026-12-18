package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Terms now count business days: a claim's due-by is the terms-th business day after its date, skipping
 * every Saturday, Sunday and holiday on the sheet. Every claim already stored has its due-by worked out
 * again this way, with the terms it was fixed with (its stored due-by less its date, less the run of
 * holidays the due-by was moved past) and the holidays on its sheet now.
 */
public class V53__claim_due_by_business_days extends BaseJavaMigration {

    private record Row(long id, String sheet, LocalDate date, LocalDate dueBy) {
    }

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
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sheet_id, claim_date, due_by FROM claim");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate()));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            for (Row row : rows) {
                Set<LocalDate> days = holidays.getOrDefault(row.sheet(), Set.of());
                LocalDate fixed = row.dueBy();
                while (fixed.isAfter(row.date()) && days.contains(fixed.minusDays(1))) {
                    fixed = fixed.minusDays(1); // the due-by was moved past these holidays
                }
                int terms = (int) Math.max(0, ChronoUnit.DAYS.between(row.date(), fixed));
                ps.setDate(1, Date.valueOf(businessDaysAfter(days, row.date(), terms)));
                ps.setLong(2, row.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int terms) {
        LocalDate day = date;
        if (terms <= 0) {
            while (!isBusinessDay(holidays, day)) {
                day = day.plusDays(1);
            }
            return day;
        }
        for (int counted = 0; counted < terms;) {
            day = day.plusDays(1);
            if (isBusinessDay(holidays, day)) {
                counted++;
            }
        }
        return day;
    }

    private static boolean isBusinessDay(Set<LocalDate> holidays, LocalDate day) {
        return day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY
                && !holidays.contains(day);
    }
}
