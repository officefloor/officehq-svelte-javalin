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
import net.officefloor.hq.app.HolidayController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Terms count business days: a claim's due-by is the terms-th business day after its date, skipping
 * every Saturday, Sunday and holiday of the sheet. Every claim already on a sheet has its due-by
 * worked out again this way, with the terms it was fixed with and the sheet's holidays as they stand
 * now.
 *
 * <p>The terms a claim was fixed with are recovered from its stored due-by: it was its date plus
 * the terms, moved past any holidays it fell on. So the terms are the days from its date to its
 * due-by, less some of the holidays running up to the due-by; the fewest days taken off is the one
 * kept (no holiday was passed over).
 */
public class V54__business_day_terms extends BaseJavaMigration {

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
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                        rs.getDate(4).toLocalDate()));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            for (Row r : rows) {
                Set<LocalDate> sheetHolidays = holidays.getOrDefault(r.sheet(), Set.of());
                int terms = (int) Math.max(0, ChronoUnit.DAYS.between(r.date(), r.dueBy()));
                ps.setDate(1, Date.valueOf(HolidayController.addBusinessDays(sheetHolidays, r.date(), terms)));
                ps.setLong(2, r.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
}
