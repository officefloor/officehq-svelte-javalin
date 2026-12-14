package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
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
 * Terms count business days: every claim's due-by becomes the terms-th business day after its date,
 * counting from the day after it and skipping every Saturday, Sunday and holiday on its sheet as they
 * stand now. Its terms are those it was fixed with: the person's own terms, else the terms of the
 * person's grade in force on the claim's date (terms-&lt;grade&gt;), else the sheet's terms in force on
 * that date (14 before every from-date). Terms 0 leave the claim's date itself.
 */
public class V44__claim_due_by_business_days extends BaseJavaMigration {

    private static final String TERMS_SQL = "SELECT cl.id, cl.claim_date, COALESCE(p.terms,"
            + " (SELECT CAST(s.setting_value AS INT) FROM sheet_setting_dated s WHERE s.sheet_id = cl.sheet_id"
            + "  AND s.setting_key = 'terms-' || (SELECT g.grade FROM person_grade g WHERE g.person_id = cl.person_id"
            + "   AND (g.from_date IS NULL OR g.from_date <= cl.claim_date) ORDER BY g.from_date DESC NULLS LAST LIMIT 1)"
            + "  AND s.from_date <= cl.claim_date ORDER BY s.from_date DESC LIMIT 1),"
            + " (SELECT CAST(s.setting_value AS INT) FROM sheet_setting_dated s WHERE s.sheet_id = cl.sheet_id"
            + "  AND s.setting_key = 'terms' AND s.from_date <= cl.claim_date ORDER BY s.from_date DESC LIMIT 1),"
            + " 14), cl.sheet_id FROM claim cl JOIN person p ON p.id = cl.person_id";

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
        record Due(long id, LocalDate dueBy) {
        }
        List<Due> dues = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(TERMS_SQL); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Set<LocalDate> h = holidays.getOrDefault(rs.getString(4), Set.of());
                LocalDate d = rs.getDate(2).toLocalDate();
                for (int left = rs.getInt(3); left > 0;) {
                    d = d.plusDays(1);
                    DayOfWeek dow = d.getDayOfWeek();
                    if (dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY && !h.contains(d)) {
                        left--;
                    }
                }
                dues.add(new Due(rs.getLong(1), d));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET due_by = ? WHERE id = ?")) {
            for (Due due : dues) {
                ps.setDate(1, Date.valueOf(due.dueBy()));
                ps.setLong(2, due.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
}
