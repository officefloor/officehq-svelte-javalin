package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Terms count business days: every claim already stored has its due-by worked out again as the
 * terms-th business day after its date, skipping Saturdays, Sundays and the holidays on its sheet
 * now. Each claim keeps the terms it was fixed with: the terms its person's own terms or grade give
 * on its date when they still lead to its stored due-by, else the calendar days from its date to
 * its due-by, less any run of holidays its due-by was moved past.
 */
public class V52__Claim_due_by_business_days extends BaseJavaMigration {

    private record Row(long id, String sheet, long personId, LocalDate date, LocalDate dueBy) {
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, sheet_id, person_id, claim_date, due_by FROM claim ORDER BY id");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getLong(3),
                        rs.getDate(4).toLocalDate(), rs.getDate(5).toLocalDate()));
            }
        }
        Map<String, Set<LocalDate>> holidays = new HashMap<>();
        try (PreparedStatement update = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            for (Row row : rows) {
                Set<LocalDate> days = holidays.get(row.sheet());
                if (days == null) {
                    days = HolidayController.dates(c, row.sheet());
                    holidays.put(row.sheet(), days);
                }
                int terms = termsFixedWith(c, row, days);
                LocalDate dueBy = HolidayController.businessDaysAfter(days, row.date(), terms);
                if (!dueBy.equals(row.dueBy())) {
                    update.setDate(1, Date.valueOf(dueBy));
                    update.setLong(2, row.id());
                    update.executeUpdate();
                }
            }
        }
    }

    private static int termsFixedWith(Connection c, Row row, Set<LocalDate> holidays) throws SQLException {
        Integer terms = currentTerms(c, row);
        if (terms != null && pastHolidays(holidays, row.date().plusDays(terms)).equals(row.dueBy())) {
            return terms;
        }
        LocalDate raw = row.dueBy();
        while (raw.isAfter(row.date()) && holidays.contains(raw.minusDays(1))) {
            raw = raw.minusDays(1);
        }
        return (int) Math.max(0, ChronoUnit.DAYS.between(row.date(), raw));
    }

    private static Integer currentTerms(Connection c, Row row) throws SQLException {
        String grade = null;
        Integer own = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + Grades.onSql("p", "?") + ", p.terms FROM person p WHERE p.id = ? AND p.sheet_id = ?")) {
            ps.setDate(1, Date.valueOf(row.date()));
            ps.setLong(2, row.personId());
            ps.setString(3, row.sheet());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                grade = rs.getString(1);
                own = rs.getObject(2, Integer.class);
            }
        }
        return own != null ? own : DatedSettings.of(c, row.sheet()).termsOf(grade, row.date());
    }

    private static LocalDate pastHolidays(Set<LocalDate> holidays, LocalDate date) {
        while (holidays.contains(date)) {
            date = date.plusDays(1);
        }
        return date;
    }
}
