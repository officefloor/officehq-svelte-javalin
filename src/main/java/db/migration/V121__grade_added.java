package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Grades can be added to a sheet: a code of one to three capital letters, after the built-in A, B and
 * C. The grades added are kept in {@code sheet_grade}, in the order they were added. Every grade column
 * (a person's grade, a rate's, their histories, the sheet's default grade) loses its A/B/C check and is
 * widened to three characters; the as-of triggers on those tables are re-created around the change
 * (see V84, V88).
 */
public class V121__grade_added extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        // Every table and column holding a grade.
        Map<String, List<String>> columns = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_SCHEMA = 'PUBLIC' AND COLUMN_NAME IN ('GRADE', 'DEFAULT_GRADE') "
                        + "AND IS_GENERATED = 'NEVER'");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                columns.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
            }
        }
        try (Statement s = c.createStatement()) {
            for (Map.Entry<String, List<String>> e : columns.entrySet()) {
                String table = e.getKey();
                for (String name : gradeChecks(c, table)) {
                    s.execute("ALTER TABLE \"" + table + "\" DROP CONSTRAINT \"" + name.replace("\"", "\"\"") + "\"");
                }
                Set<String> triggers = triggers(c, table);
                for (String t : triggers) {
                    s.execute("DROP TRIGGER \"" + t + "\"");
                }
                for (String column : e.getValue()) {
                    s.execute("ALTER TABLE \"" + table + "\" ALTER COLUMN \"" + column + "\" SET DATA TYPE VARCHAR(3)");
                }
                for (String t : triggers) {
                    s.execute("CREATE TRIGGER \"" + t + "\" AFTER INSERT, UPDATE, DELETE ON \"" + table
                            + "\" FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger'");
                }
            }
            s.execute("CREATE TABLE sheet_grade ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                    + "sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id), "
                    + "grade VARCHAR(3) NOT NULL, "
                    + "CONSTRAINT sheet_grade_unique UNIQUE (sheet_id, grade))");
        }
    }

    private static List<String> gradeChecks(Connection c, String table) throws Exception {
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cc.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc "
                        + "JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc ON tc.CONSTRAINT_SCHEMA = cc.CONSTRAINT_SCHEMA "
                        + "AND tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME "
                        + "WHERE tc.TABLE_NAME = ? AND UPPER(cc.CHECK_CLAUSE) LIKE '%GRADE%'")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    private static Set<String> triggers(Connection c, String table) throws Exception {
        Set<String> names = new LinkedHashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT TRIGGER_NAME FROM INFORMATION_SCHEMA.TRIGGERS WHERE EVENT_OBJECT_TABLE = ?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }
}
