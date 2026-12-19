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
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * The terms that fix a claim's due-by are now those in force on the day the claim was created (the
 * sheet's today then, the day of its first status-log entry; its date when it has none), not on its
 * date: the person's own terms, the terms of the grade they had that day and the sheet's, each looked
 * up on that day. Every claim already stored has its terms and due-by worked out again this way, over
 * the holidays now on its sheet.
 */
public class V102__claim_terms_on_created extends BaseJavaMigration {

    private static final int DEFAULT_TERMS = 14;

    private record Row(long id, String sheet, long personId, LocalDate date, LocalDate created) {
    }

    private record Grade(String grade, LocalDate from) {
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
        // sheet -> key -> from-date -> value
        Map<String, Map<String, NavigableMap<LocalDate, String>>> settings = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT sheet_id, setting_key, from_date, setting_value FROM sheet_setting "
                        + "WHERE setting_key = 'terms' OR setting_key LIKE 'terms-%'");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                settings.computeIfAbsent(rs.getString(1), k -> new HashMap<>())
                        .computeIfAbsent(rs.getString(2), k -> new TreeMap<>())
                        .put(rs.getDate(3).toLocalDate(), rs.getString(4));
            }
        }
        Map<Long, Integer> undated = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, terms FROM person WHERE terms IS NOT NULL");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                undated.put(rs.getLong(1), rs.getInt(2));
            }
        }
        Map<Long, NavigableMap<LocalDate, Integer>> dated = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT person_id, from_date, terms FROM person_terms");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                dated.computeIfAbsent(rs.getLong(1), k -> new TreeMap<>())
                        .put(rs.getDate(2).toLocalDate(), rs.getObject(3, Integer.class));
            }
        }
        Map<Long, List<Grade>> grades = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT person_id, grade, from_date FROM person_grade ORDER BY person_id, from_date IS NOT NULL, from_date");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Date from = rs.getDate(3);
                grades.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                        .add(new Grade(rs.getString(2), from == null ? null : from.toLocalDate()));
            }
        }
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT c.id, c.sheet_id, c.person_id, c.claim_date, "
                        + "(SELECT MIN(l.log_date) FROM claim_log l WHERE l.claim_id = c.id) FROM claim c");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                LocalDate date = rs.getDate(4).toLocalDate();
                Date created = rs.getDate(5);
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getLong(3), date,
                        created == null ? date : created.toLocalDate()));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE claim SET terms = ?, due_by = ? WHERE id = ?")) {
            for (Row row : rows) {
                int terms = termsFor(row, settings.getOrDefault(row.sheet(), Map.of()), undated.get(row.personId()),
                        dated.get(row.personId()), grades.getOrDefault(row.personId(), List.of()));
                ps.setInt(1, terms);
                ps.setDate(2, Date.valueOf(businessDaysAfter(holidays.getOrDefault(row.sheet(), Set.of()), row.date(), terms)));
                ps.setLong(3, row.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static int termsFor(Row row, Map<String, NavigableMap<LocalDate, String>> settings, Integer undated,
            NavigableMap<LocalDate, Integer> dated, List<Grade> grades) {
        LocalDate day = row.created();
        if (dated != null && dated.floorEntry(day) != null) {
            Integer own = dated.floorEntry(day).getValue();
            if (own != null) {
                return own;
            }
        } else if (undated != null) {
            return undated;
        }
        Grade best = null;
        for (Grade g : grades) {
            if (g.from() != null && g.from().isAfter(day)) {
                continue;
            }
            if (best == null || best.from() == null || (g.from() != null && g.from().isAfter(best.from()))) {
                best = g;
            }
        }
        String grade = best != null ? best.grade() : grades.isEmpty() ? null : grades.get(0).grade();
        String own = grade == null ? null : valueOn(settings.get("terms-" + grade), day);
        if (own != null) {
            return Integer.parseInt(own);
        }
        String sheet = valueOn(settings.get("terms"), day);
        return sheet == null ? DEFAULT_TERMS : Integer.parseInt(sheet);
    }

    private static String valueOn(NavigableMap<LocalDate, String> values, LocalDate day) {
        Map.Entry<LocalDate, String> e = values == null ? null : values.floorEntry(day);
        return e == null || e.getValue().isEmpty() ? null : e.getValue();
    }

    private static LocalDate businessDaysAfter(Set<LocalDate> holidays, LocalDate date, int terms) {
        LocalDate d = date;
        if (terms <= 0) {
            while (!business(holidays, d)) {
                d = d.plusDays(1);
            }
            return d;
        }
        for (int counted = 0; counted < terms;) {
            d = d.plusDays(1);
            if (business(holidays, d)) {
                counted++;
            }
        }
        return d;
    }

    private static boolean business(Set<LocalDate> holidays, LocalDate d) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(d);
    }
}
