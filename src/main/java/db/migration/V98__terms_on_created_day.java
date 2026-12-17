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
import net.officefloor.hq.app.ClaimController;
import net.officefloor.hq.app.HolidayController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * The terms that fix a claim's due-by are now those in force on the day the claim was created (the
 * sheet's today then, the date of its first log line), not on the claim's date: the person's own
 * terms, the terms of the grade they had that day and the sheet's, each looked up on that day. Every
 * claim not SETTLED, VOID or DELETED has its terms and due-by worked out again this way, from its
 * date over the sheet's holidays now.
 */
public class V98__terms_on_created_day extends BaseJavaMigration {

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
        record Row(long id, String sheet, long personId, LocalDate date, LocalDate createdOn) {
        }
        List<Row> rows = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT cl.id, cl.sheet_id, cl.person_id, cl.claim_date,"
                        + " (SELECT l.log_date FROM claim_log l WHERE l.claim_id = cl.id ORDER BY l.id LIMIT 1)"
                        + " FROM claim cl WHERE cl.status NOT IN ('SETTLED', 'VOID', 'DELETED')")) {
            while (rs.next()) {
                if (rs.getDate(5) != null) {
                    rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getDate(4).toLocalDate(),
                            rs.getDate(5).toLocalDate()));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET terms = ?, due_by = ? WHERE id = ?")) {
            for (Row r : rows) {
                int terms = ClaimController.termsCreatedOn(c, r.sheet(), r.personId(), r.createdOn());
                LocalDate dueBy = HolidayController.businessDaysAfter(holidays.getOrDefault(r.sheet(), Set.of()), r.date(), terms);
                ps.setInt(1, terms);
                ps.setDate(2, Date.valueOf(dueBy));
                ps.setLong(3, r.id());
                ps.executeUpdate();
            }
        }
    }
}
