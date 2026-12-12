package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Grades can be added: a sheet has A, B and C, then each grade added to it ({@code grade_added}),
 * in the order they were added. A grade is a code of one to three capital letters, so every column
 * holding a grade is widened to three characters and no longer limited to A, B or C. The grades are
 * not dated: a sheet shown as of an earlier date has every grade added to it since.
 */
public class V122__Grade_added extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String> drops = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT TABLE_NAME, CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE CONSTRAINT_TYPE = 'CHECK' AND TABLE_SCHEMA = CURRENT_SCHEMA "
                        + "AND TABLE_NAME IN ('PERSON', 'PERSON_GRADE', 'RATE')");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                drops.add("ALTER TABLE " + rs.getString(1) + " DROP CONSTRAINT \"" + rs.getString(2) + "\"");
            }
        }
        try (Statement s = c.createStatement()) {
            for (String sql : drops) {
                s.execute(sql);
            }
            s.execute("ALTER TABLE person ALTER COLUMN grade VARCHAR(3) NOT NULL");
            s.execute("ALTER TABLE person_grade ALTER COLUMN grade VARCHAR(3) NOT NULL");
            s.execute("ALTER TABLE rate ALTER COLUMN grade VARCHAR(3) NOT NULL");
            s.execute("ALTER TABLE rate_version ALTER COLUMN grade VARCHAR(3) NOT NULL");
            s.execute("ALTER TABLE grade_retired ALTER COLUMN grade VARCHAR(3) NOT NULL");
            s.execute("ALTER TABLE sheet ALTER COLUMN default_grade VARCHAR(3)");
            s.execute("CREATE TABLE grade_added ("
                    + "id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                    + "sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id), "
                    + "grade VARCHAR(3) NOT NULL, "
                    + "CONSTRAINT grade_added_once UNIQUE (sheet_id, grade))");
            // the columns changed: re-create the history triggers so they read the tables as they now are
            for (String t : List.of("sheet", "person", "person_grade", "rate", "grade_retired")) {
                s.execute("DROP TRIGGER IF EXISTS " + t + "_history");
                s.execute("CREATE TRIGGER " + t + "_history AFTER INSERT, UPDATE, DELETE ON " + t
                        + " FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger'");
            }
        }
    }
}
