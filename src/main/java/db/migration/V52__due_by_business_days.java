package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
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
 * Terms count business days. Every claim's due-by is worked out again as the terms-th business day after
 * its date (skipping Saturdays, Sundays and the sheet's holidays as they stand now), with the terms it was
 * fixed with: the calendar days from its date to its old due-by, less the run of holidays it was moved past.
 * The claim's versions follow, so the as-of views read the same due-by.
 */
public class V52__due_by_business_days extends BaseJavaMigration {

    private record Row(long id, LocalDate date, LocalDate dueBy) {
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
        Map<String, List<Row>> claims = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sheet_id, claim_date, due_by FROM claim");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                claims.computeIfAbsent(rs.getString(2), k -> new ArrayList<>())
                        .add(new Row(rs.getLong(1), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate()));
            }
        }
        try (PreparedStatement claim = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?");
                PreparedStatement version = c.prepareStatement("UPDATE claim_version SET due_by = ? WHERE claim_id = ?")) {
            for (Map.Entry<String, List<Row>> e : claims.entrySet()) {
                Set<LocalDate> days = holidays.getOrDefault(e.getKey(), Set.of());
                for (Row r : e.getValue()) {
                    // The old due-by was date + terms, moved past any holidays it fell on.
                    LocalDate fixed = r.dueBy();
                    while (fixed.isAfter(r.date()) && days.contains(fixed.minusDays(1))) {
                        fixed = fixed.minusDays(1);
                    }
                    long terms = Math.max(0, ChronoUnit.DAYS.between(r.date(), fixed));
                    LocalDate d = r.date();
                    for (long n = 0; n < terms; ) {
                        d = d.plusDays(1);
                        java.time.DayOfWeek w = d.getDayOfWeek();
                        if (w != java.time.DayOfWeek.SATURDAY && w != java.time.DayOfWeek.SUNDAY && !days.contains(d)) {
                            n++;
                        }
                    }
                    claim.setDate(1, Date.valueOf(d));
                    claim.setLong(2, r.id());
                    claim.executeUpdate();
                    version.setDate(1, Date.valueOf(d));
                    version.setLong(2, r.id());
                    version.executeUpdate();
                }
            }
        }
    }
}
